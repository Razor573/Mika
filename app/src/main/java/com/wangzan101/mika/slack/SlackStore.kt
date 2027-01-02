package com.wangzan101.mika.slack

import android.content.Context
import com.wangzan101.mika.channel.ChannelFiles
import com.wangzan101.mika.channel.ChannelGroups
import com.wangzan101.mika.channel.ChannelLedger
import com.wangzan101.mika.channel.PendingChannelMessage
import com.wangzan101.mika.core.cap.slack.SlackMessage
import com.wangzan101.mika.core.cap.slack.slackTsAfter
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File

@Serializable
data class SlackAccount(
    val botToken: String,
    val appToken: String,
    val botUserId: String,
    val botName: String,
    val teamId: String,
    val teamName: String = "",
    val ownerUserId: String,
    val dmChannelId: String,
    val enabled: Boolean = true,
)

@Serializable
internal data class SlackIncoming(val message: SlackMessage, val askId: String?)

internal data class SlackCatchUpState(
    val dmCursor: String?,
    val threadCursors: Map<String, String> = emptyMap(),
    val pendingThreads: Map<String, String> = emptyMap(),
    val lastDmThread: String? = null,
    val activeAskId: String? = null,
    val activeAskThreadTs: String? = null,
) {
    fun threadCursor(threadTs: String): String? = pendingThreads[threadTs] ?: threadCursors[threadTs]
    fun threadOldest(threadTs: String): String {
        val base = threadCursor(threadTs) ?: dmCursor ?: threadTs
        return if (slackTsAfter(threadTs, base)) threadTs else base
    }
    fun askThread(askId: String?): String? = if (askId != null && askId == activeAskId) activeAskThreadTs else null
}

@Serializable
private data class SlackState(
    /** 每个对话最近一条用户消息所在的消息列(thread_ts):回复挂在同一列下面;不在列里就为空。 */
    val recentThreads: Map<String, String> = emptyMap(),
    val dmStoppedThrough: String? = null,
    val pending: List<PendingChannelMessage> = emptyList(),
    val acknowledgedMessages: List<String> = emptyList(),
    val incoming: List<SlackIncoming> = emptyList(),
    /** Socket 事件和历史接口按 ts 去重。 */
    val seenTs: List<String> = emptyList(),
    /** conversations.history 只补主人的顶层私信,游标也只跟这些消息走。 */
    val dmHistoryCursor: String? = null,
    /** 已开始但尚未完整补收的顶层私信起点，实时消息只推进 dmHistoryCursor。 */
    val pendingHistoryFrom: String? = null,
    /** 只在补收未完成时保留私信标识，避免滚动去重记录淘汰后重复投递。 */
    val pendingHistorySeen: Set<String> = emptySet(),
    /** 私信里各个消息列收过的最大回复 ts:重连补收 replies 时只取这之后的,避免反复拉旧回复。 */
    val dmThreadCursors: Map<String, String> = emptyMap(),
    /** 补收未结束的消息列单独保留起点，实时回复只推进 dmThreadCursors。 */
    val pendingThreadFrom: Map<String, String> = emptyMap(),
    /** 每列的补收可单独失败。与起点一起保留已收回复，不能随顶层私信补完而丢掉。 */
    val pendingThreadSeen: Map<String, Set<String>> = emptyMap(),
    /** 私信里最近发出追问的编号和所在消息列(顶层追问记它自己的 ts),断线补收据此追回列里的回复。 */
    val activeAskId: String? = null,
    val activeAskThreadTs: String? = null,
) {
    fun ledger() = ChannelLedger(pending, acknowledgedMessages)
    fun with(ledger: ChannelLedger) = copy(pending = ledger.pending, acknowledgedMessages = ledger.acknowledged)
}

/** Slack 账号(加密)和收件箱记录(待处理 + 已确认的事件 id)。 */
class SlackStore internal constructor(
    private val dir: File,
    private val cipher: KeyCipher,
) {
    constructor(context: Context) : this(File(context.filesDir, "slack"), KeystoreKeyCipher("mika-slack-account"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val files = ChannelFiles(dir, cipher, json)

    private val _account = MutableStateFlow(files.readAccount(SlackAccount.serializer()))
    val account: StateFlow<SlackAccount?> = _account.asStateFlow()

    private var state = readState()

    /** 群里 @Mika 的开关;主人是绑定的那个用户。 */
    val groups = ChannelGroups(File(dir, "group_policy.json")) { _account.value?.ownerUserId }

    @Synchronized fun current(): SlackAccount? = _account.value

    /** 换了主人或应用就从空收件箱重新开始;同一账号重新绑定保留未处理的消息。 */
    @Synchronized fun saveAccount(account: SlackAccount) {
        val previous = _account.value
        if (previous == null || previous.ownerUserId != account.ownerUserId || previous.botUserId != account.botUserId) {
            writeState(SlackState())
        }
        files.writeAccount(SlackAccount.serializer(), account)
        _account.value = account
    }

    @Synchronized fun setEnabled(enabled: Boolean) {
        val current = _account.value ?: return
        if (current.enabled != enabled) saveAccount(current.copy(enabled = enabled))
    }

    @Synchronized fun isOwner(userId: String, channelId: String): Boolean {
        val acc = _account.value ?: return false
        return acc.ownerUserId == userId && acc.dmChannelId == channelId
    }

    /** 已绑定、打开着,且是主人的私信对话,或群聊开关还让收的群里那一方。 */
    @Synchronized fun accepts(peer: ChannelPeer): Boolean {
        val acc = _account.value ?: return false
        if (!acc.enabled || peer.channelId != SlackChannel.ID) return false
        return if (peer.group != null) {
            groups.accepts(peer)
        } else {
            isOwner(peer.peerId, peer.threadId)
        }
    }

    /** 只有已绑定的主人在自己的私信对话里才行，群里的消息不算。 */
    @Synchronized fun canUnlock(peer: ChannelPeer?): Boolean {
        if (peer == null || peer.group != null || !accepts(peer)) return false
        return isOwner(peer.peerId, peer.threadId)
    }

    @Synchronized fun hasMessage(messageId: String): Boolean =
        state.ledger().has(messageId) || state.incoming.any { it.message.eventId == messageId }

    /** 接到事件时先写快照。Socket 确认后重启也能从这里继续下载和投递。 */
    @Synchronized internal fun stage(incoming: SlackIncoming, peer: ChannelPeer, account: SlackAccount): Boolean {
        if (current() != account || !accepts(peer) || hasMessage(incoming.message.eventId)) return false
        val ts = incoming.message.ts
        val dm = peer.group == null && ts.isNotBlank()
        val thread = incoming.message.threadTs?.takeIf { dm && it.isNotBlank() && it != ts }
        if (ts in state.seenTs || (dm && ts in state.pendingHistorySeen) ||
            (thread != null && ts in state.pendingThreadSeen[thread].orEmpty())) return false
        val seen = if (ts.isBlank()) state.seenTs else (state.seenTs + ts).takeLast(ChannelLedger.MAX_ACKNOWLEDGED)
        val previous = state.dmHistoryCursor
        val dmCursor = if (dm && thread == null && (previous == null || slackTsAfter(ts, previous))) ts else previous
        // 拉取顶层历史时，实时回复可能先于父消息到达，等补收完才知道哪些列还要重试。
        val catchingUp = state.pendingHistoryFrom != null
        // 先记住补收起点，再推进实时游标。顶层历史失败时，父消息可能要到重试才出现。
        val pendingThreads = if (thread != null && catchingUp && thread !in state.pendingThreadFrom) {
            state.pendingThreadFrom + (thread to catchUpState(account).threadOldest(thread))
        } else state.pendingThreadFrom
        val threadSeen = if (thread != null && (catchingUp || thread in state.pendingThreadFrom)) {
            state.pendingThreadSeen + (thread to (state.pendingThreadSeen[thread].orEmpty() + ts))
        } else state.pendingThreadSeen
        writeState(
            state.copy(
                incoming = state.incoming + incoming,
                seenTs = seen,
                pendingHistorySeen = if (catchingUp && dm && thread == null) {
                    state.pendingHistorySeen + ts
                } else state.pendingHistorySeen,
                dmHistoryCursor = dmCursor,
                dmThreadCursors = if (thread == null) state.dmThreadCursors else putThreadCursor(state.dmThreadCursors, thread, ts),
                pendingThreadFrom = pendingThreads,
                pendingThreadSeen = threadSeen,
            ),
        )
        return true
    }

    /** 离线补收从这条之后开始;还没收过消息(刚配对)时为空,不补。 */
    @Synchronized internal fun catchUpCursor(): String? = state.pendingHistoryFrom ?: state.dmHistoryCursor

    /** 先存起点再接 Socket，失败、取消或进程重启时从同一位置补收。 */
    @Synchronized internal fun beginCatchUp(account: SlackAccount, askId: String? = null): SlackCatchUpState {
        val snapshot = catchUpState(account)
        if (current() != account) return snapshot
        val tracked = listOfNotNull(snapshot.lastDmThread, snapshot.askThread(askId))
        val pending = state.pendingThreadFrom + tracked.associateWith(snapshot::threadOldest)
        if (snapshot.dmCursor != state.pendingHistoryFrom || pending != state.pendingThreadFrom) {
            writeState(state.copy(pendingHistoryFrom = snapshot.dmCursor, pendingThreadFrom = pending))
        }
        return snapshot.copy(pendingThreads = pending)
    }

    /** 本轮从历史中新发现的消息列，也在发请求前保存起点。 */
    @Synchronized internal fun beginThreadCatchUp(account: SlackAccount, threadTs: String, from: String) {
        if (current() != account || threadTs in state.pendingThreadFrom) return
        writeState(state.copy(pendingThreadFrom = state.pendingThreadFrom + (threadTs to from)))
    }

    @Synchronized internal fun completeThreadCatchUp(account: SlackAccount, completed: Map<String, String>) {
        if (current() != account || completed.isEmpty()) return
        val pending = state.pendingThreadFrom.filterNot { (thread, from) -> completed[thread] == from }
        if (pending != state.pendingThreadFrom) {
            val finished = state.pendingThreadFrom.keys - pending.keys
            writeState(state.copy(pendingThreadFrom = pending, pendingThreadSeen = state.pendingThreadSeen - finished))
        }
    }

    @Synchronized internal fun completeCatchUp(account: SlackAccount, from: String?) {
        if (from != null && current() == account && state.pendingHistoryFrom == from) {
            writeState(state.copy(
                pendingHistoryFrom = null,
                pendingHistorySeen = emptySet(),
                pendingThreadSeen = state.pendingThreadSeen.filterKeys { it in state.pendingThreadFrom },
            ))
        }
    }

    /** 重连前拍下补收起点(顶层游标、各消息列游标、最近私信列和当前追问列),避免刚连上时的实时事件盖掉漏收窗口。 */
    @Synchronized internal fun catchUpState(account: SlackAccount? = _account.value): SlackCatchUpState {
        val lastThread = account?.let { state.recentThreads[peerKey(ChannelPeer(SlackChannel.ID, it.ownerUserId, it.dmChannelId))] }
        return SlackCatchUpState(
            dmCursor = catchUpCursor(),
            threadCursors = state.dmThreadCursors,
            pendingThreads = state.pendingThreadFrom,
            lastDmThread = lastThread,
            activeAskId = state.activeAskId,
            activeAskThreadTs = state.activeAskThreadTs,
        )
    }

    /** 记下私信追问所在的父消息 ts(在列里发追问记列父 ts,顶层追问记它自己的 ts)。 */
    @Synchronized internal fun recordDmAskThread(askId: String, threadTs: String, account: SlackAccount) {
        if (current() != account || askId.isBlank() || threadTs.isBlank()) return
        if (state.activeAskId == askId && state.activeAskThreadTs == threadTs) return
        writeState(state.copy(activeAskId = askId, activeAskThreadTs = threadTs))
    }

    @Synchronized internal fun askThread(askId: String?): String? =
        if (askId != null && askId == state.activeAskId) state.activeAskThreadTs else null

    /** Slack 明确报消息列已不存在(原消息被删)时清掉失效引用与列游标,避免每次重连重复请求或残留无效键。 */
    @Synchronized internal fun clearStaleThread(threadTs: String, account: SlackAccount) {
        if (current() != account || threadTs.isBlank()) return
        val key = peerKey(ChannelPeer(SlackChannel.ID, account.ownerUserId, account.dmChannelId))
        val nextRecent = if (state.recentThreads[key] == threadTs) state.recentThreads - key else state.recentThreads
        val nextCursors = if (threadTs in state.dmThreadCursors) state.dmThreadCursors - threadTs else state.dmThreadCursors
        val clearAsk = state.activeAskThreadTs == threadTs
        if (nextRecent == state.recentThreads && nextCursors == state.dmThreadCursors && !clearAsk) return
        writeState(
            state.copy(
                recentThreads = nextRecent,
                dmThreadCursors = nextCursors,
                activeAskId = if (clearAsk) null else state.activeAskId,
                activeAskThreadTs = if (clearAsk) null else state.activeAskThreadTs,
            ),
        )
    }

    @Synchronized internal fun incoming(): List<SlackIncoming> = state.incoming

    /** 同一次写盘把原始事件换成已准备好的消息，重启时可以继续投递。 */
    @Synchronized internal fun prepare(incoming: SlackIncoming, pending: PendingChannelMessage, account: SlackAccount): Boolean {
        if (current() != account || !accepts(pending.peer) || incoming !in state.incoming) return false
        val key = peerKey(pending.peer)
        // 频道里的回复挂在 @Mika 那条消息的消息列里,不刷屏
        val threadTs = incoming.message.threadTs ?: incoming.message.ts.takeIf { pending.peer.group != null && it.isNotBlank() }
        val threads = if (threadTs.isNullOrBlank()) state.recentThreads - key else state.recentThreads + (key to threadTs)
        val ts = incoming.message.ts
        val stop = if (pending.stopsDirectMessages() && slackTsAfter(ts, state.dmStoppedThrough.orEmpty())) ts else state.dmStoppedThrough
        writeState(state.copy(incoming = state.incoming - incoming, recentThreads = threads, dmStoppedThrough = stop)
            .with(state.ledger().journal(pending)))
        return true
    }

    @Synchronized internal fun alreadyStopped(ts: String): Boolean =
        state.dmStoppedThrough?.let { ts.toBigDecimalOrNull() != null && !slackTsAfter(ts, it) } == true

    @Synchronized fun lastThread(peer: ChannelPeer): String? = state.recentThreads[peerKey(peer)]

    @Synchronized fun pending(): List<PendingChannelMessage> = state.pending

    @Synchronized internal fun discard(incoming: SlackIncoming, account: SlackAccount) {
        if (current() == account && incoming in state.incoming) acknowledge(incoming.message.eventId)
    }

    @Synchronized fun acknowledge(messageId: String) {
        val ledger = state.ledger()
        if (ledger.settled(listOf(messageId)) && state.incoming.none { it.message.eventId == messageId }) return
        writeState(
            state.copy(incoming = state.incoming.filterNot { it.message.eventId == messageId })
                .with(ledger.acknowledge(listOf(messageId))),
        )
    }

    @Synchronized fun clear() {
        files.deleteAccount()
        files.deleteState()
        state = SlackState()
        _account.value = null
    }

    private fun readState(): SlackState = runCatching {
        val text = files.stateText() ?: return@runCatching SlackState()
        val raw = json.parseToJsonElement(text).jsonObject
        val saved = json.decodeFromJsonElement(SlackState.serializer(), raw)
        if ("dmHistoryCursor" in raw) return@runCatching saved
        val dm = saved.incoming.map { it.message }.filter {
            it.channelId == _account.value?.dmChannelId && (it.threadTs == null || it.threadTs == it.ts) && it.ts.isNotBlank()
        }.map { it.ts }.reduceOrNull { a, b -> if (slackTsAfter(b, a)) b else a }
        // 旧账本已处理的 ts 没存来源,沿用原来的补收起点,避免重放历史任务。
        saved.copy(dmHistoryCursor = dm ?: saved.seenTs.reduceOrNull { a, b -> if (slackTsAfter(b, a)) b else a })
    }.getOrElse { SlackState() }

    private fun writeState(next: SlackState) {
        files.writeState(SlackState.serializer(), next)
        state = next
    }

    private fun putThreadCursor(current: Map<String, String>, threadTs: String, ts: String): Map<String, String> {
        val prev = current[threadTs]
        if (prev != null && !slackTsAfter(ts, prev)) return current
        val updated = current + (threadTs to ts)
        if (updated.size <= MAX_THREAD_CURSORS) return updated
        return updated.entries
            .sortedBy { it.value.toBigDecimalOrNull() }
            .takeLast(MAX_THREAD_CURSORS)
            .associate { it.key to it.value }
    }

    private fun peerKey(peer: ChannelPeer) = "${peer.peerId}:${peer.threadId}"

    companion object {
        private const val MAX_THREAD_CURSORS = 64
    }
}
