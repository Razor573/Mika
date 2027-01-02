package com.wangzan101.mika.discord

import android.content.Context
import com.wangzan101.mika.channel.ChannelFiles
import com.wangzan101.mika.channel.ChannelGroups
import com.wangzan101.mika.channel.ChannelLedger
import com.wangzan101.mika.channel.PendingChannelMessage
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
data class DiscordAccount(
    val botToken: String,
    val botUserId: String,
    val botUsername: String,
    val botDisplayName: String = "",
    val applicationId: String,
    val ownerUserId: String,
    val ownerUsername: String = "",
    val dmChannelId: String,
    val enabled: Boolean = true,
)

@Serializable
private data class DiscordState(
    /** 每个对话最近一条用户消息:回复时引用它,让回复挂在那条消息下面。 */
    val recentSources: Map<String, String> = emptyMap(),
    val dmStoppedThrough: String? = null,
    val pending: List<PendingChannelMessage> = emptyList(),
    val acknowledgedMessages: List<String> = emptyList(),
    val dmHistoryCursor: String? = null,
    val pendingHistoryFrom: String? = null,
    /** 只在补收未完成时保留私信标识，避免滚动去重记录淘汰后重复投递。 */
    val pendingHistorySeen: Set<String> = emptySet(),
) {
    fun ledger() = ChannelLedger(pending, acknowledgedMessages)
    fun with(ledger: ChannelLedger) = copy(pending = ledger.pending, acknowledgedMessages = ledger.acknowledged)
}

/** Discord 账号(加密)和收件箱记录(待处理 + 已确认的消息 id)。 */
class DiscordStore internal constructor(
    private val dir: File,
    private val cipher: KeyCipher,
) {
    constructor(context: Context) : this(File(context.filesDir, "discord"), KeystoreKeyCipher("mika-discord-account"))

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val files = ChannelFiles(dir, cipher, json)

    private val _account = MutableStateFlow(files.readAccount(DiscordAccount.serializer()))
    val account: StateFlow<DiscordAccount?> = _account.asStateFlow()

    private var state = readState()

    /** 群里 @Mika 的开关;主人是绑定的那个用户。 */
    val groups = ChannelGroups(File(dir, "group_policy.json")) { _account.value?.ownerUserId }

    @Synchronized fun current(): DiscordAccount? = _account.value

    /** 换了主人或机器人就从空收件箱重新开始;同一账号重新绑定保留未处理的消息。 */
    @Synchronized fun saveAccount(account: DiscordAccount) {
        val previous = _account.value
        if (previous == null || previous.ownerUserId != account.ownerUserId || previous.botUserId != account.botUserId) {
            writeState(DiscordState())
        }
        files.writeAccount(DiscordAccount.serializer(), account)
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
        if (!acc.enabled || peer.channelId != DiscordChannel.ID) return false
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
        messageId in state.pendingHistorySeen || state.ledger().has(messageId)

    @Synchronized fun rememberSource(peer: ChannelPeer, messageId: String) {
        writeState(state.copy(recentSources = state.recentSources + (peerKey(peer) to messageId)))
    }

    @Synchronized fun lastSource(peer: ChannelPeer): String? = state.recentSources[peerKey(peer)]

    /** 同一消息只入站一次;这一方现在不收、或这条已经记过时不记,返回 false。 */
    @Synchronized fun journal(entry: PendingChannelMessage): Boolean {
        if (!accepts(entry.peer) || hasMessage(entry.messageId)) return false
        val dmCursor = if (entry.peer.group == null) latestMessageId(state.dmHistoryCursor, entry.messageId) else state.dmHistoryCursor
        val seen = if (state.pendingHistoryFrom != null && entry.peer.group == null) {
            state.pendingHistorySeen + entry.messageId
        } else state.pendingHistorySeen
        writeState(state.copy(dmHistoryCursor = dmCursor, pendingHistorySeen = seen).with(state.ledger().journal(entry)))
        return true
    }

    @Synchronized fun pending(): List<PendingChannelMessage> = state.pending

    @Synchronized internal fun alreadyStopped(messageId: String): Boolean =
        state.dmStoppedThrough?.let { messageId.toULongOrNull() != null && MESSAGE_ORDER.compare(messageId, it) <= 0 } == true

    /** 未补完时从原位置重试，实时私信仍可推进已落盘的最大消息编号。 */
    @Synchronized fun catchUpCursor(): String? = state.pendingHistoryFrom ?: state.dmHistoryCursor

    @Synchronized internal fun beginCatchUp(account: DiscordAccount): String? {
        if (current() != account) return null
        val after = catchUpCursor() ?: return null
        if (state.pendingHistoryFrom == null) writeState(state.copy(pendingHistoryFrom = after))
        return after
    }

    @Synchronized internal fun completeCatchUp(account: DiscordAccount, after: String) {
        if (current() == account && state.pendingHistoryFrom == after) {
            writeState(state.copy(pendingHistoryFrom = null, pendingHistorySeen = emptySet()))
        }
    }

    @Synchronized fun acknowledge(messageId: String, privateMessage: Boolean = false) {
        val dmCursor = if (privateMessage) latestMessageId(state.dmHistoryCursor, messageId) else state.dmHistoryCursor
        val ledger = state.ledger()
        if (dmCursor == state.dmHistoryCursor && ledger.settled(listOf(messageId))) return
        // 和确认一起保存，进程重启后也不能重新启动停止指令之前的离线任务。
        val stopped = messageId.toULongOrNull() != null && state.pending.any { it.messageId == messageId && it.stopsDirectMessages() }
        val stop = if (stopped) latestMessageId(state.dmStoppedThrough, messageId) else state.dmStoppedThrough
        writeState(state.copy(dmHistoryCursor = dmCursor, dmStoppedThrough = stop).with(ledger.acknowledge(listOf(messageId))))
    }

    @Synchronized fun clear() {
        files.deleteAccount()
        files.deleteState()
        state = DiscordState()
        _account.value = null
    }

    private fun readState(): DiscordState = runCatching {
        val text = files.stateText() ?: return@runCatching DiscordState()
        val raw = json.parseToJsonElement(text).jsonObject
        val saved = json.decodeFromJsonElement(DiscordState.serializer(), raw)
        if ("dmHistoryCursor" in raw) return@runCatching saved
        val lastDm = _account.value?.let { saved.recentSources["${it.ownerUserId}:${it.dmChannelId}"] }
            ?.takeIf { it in saved.acknowledgedMessages }
        val privateIds = saved.pending.filter { it.peer.group == null }.map { it.messageId } + listOfNotNull(lastDm)
        // 较旧的确认记录没有来源;找不到已落盘的私信时,保留旧的补收起点,避免重放任务。
        saved.copy(dmHistoryCursor = privateIds.maxWithOrNull(MESSAGE_ORDER)
            ?: (saved.acknowledgedMessages + saved.pending.map { it.messageId }).maxWithOrNull(MESSAGE_ORDER))
    }.getOrElse { DiscordState() }

    private fun writeState(next: DiscordState) {
        files.writeState(DiscordState.serializer(), next)
        state = next
    }

    private fun latestMessageId(previous: String?, next: String): String =
        if (previous == null || MESSAGE_ORDER.compare(next, previous) > 0) next else previous

    private fun peerKey(peer: ChannelPeer) = "${peer.peerId}:${peer.threadId}"

    companion object {
        private val MESSAGE_ORDER = compareBy<String>({ it.length }, { it })
    }
}
