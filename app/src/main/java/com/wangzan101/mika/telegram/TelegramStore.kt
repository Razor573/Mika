package com.wangzan101.mika.telegram

import com.wangzan101.mika.channel.ChannelFiles
import com.wangzan101.mika.channel.ChannelGroups
import com.wangzan101.mika.channel.ChannelLedger
import com.wangzan101.mika.core.cap.telegram.TelegramAccount
import com.wangzan101.mika.core.cap.telegram.TelegramUpdate
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

typealias PendingTelegramMessage = com.wangzan101.mika.channel.PendingChannelMessage

@Serializable
data class SavedTelegramImage(val path: String, val bytes: Long, val sha256: String) : TelegramImageSource

@Serializable
private data class IndexedTelegramMessage(val threadId: String, val messageId: String, val images: List<SavedTelegramImage>)

@Serializable
private data class TelegramState(
    val enabled: Boolean = false,
    val offset: Long = 0L,
    val threads: Map<String, String> = emptyMap(),
    val pending: List<PendingTelegramMessage> = emptyList(),
    val recentSources: List<IndexedTelegramMessage> = emptyList(),
    val acknowledgedMessages: List<String> = emptyList(),
    val bufferedAlbumUpdates: List<TelegramUpdate> = emptyList(),
    /** 群里每个发言人最近一条消息所在的话题(话题群);回复要落回那个话题。键是「发言人:对话」。 */
    val topics: Map<String, Long> = emptyMap(),
) {
    fun ledger() = ChannelLedger(pending, acknowledgedMessages)
    fun with(ledger: ChannelLedger) = copy(pending = ledger.pending, acknowledgedMessages = ledger.acknowledged)
}

/**
 * Separates encrypted Telegram bot credentials from durable channel state (`offset`,
 * active thread and pending inbox journal).
 */
class TelegramStore(
    private val dir: File,
    private val cipher: KeyCipher,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val files = ChannelFiles(dir, cipher, json)
    @Volatile private var account: TelegramAccount? = files.readAccount(TelegramAccount.serializer())
    /** 群里 @Mika 的开关;主人是绑定的那个 Telegram 用户。 */
    val groups = ChannelGroups(File(dir, "group_policy.json")) { account?.ownerUserId?.toString() }
    private var state = readState()

    @Synchronized fun account(): TelegramAccount? = account

    @Synchronized fun saveAccount(value: TelegramAccount, initialOffset: Long? = null) {
        val sameAccount = account?.let { it.ownerUserId == value.ownerUserId && it.botId == value.botId } == true
        if (!sameAccount) {
            state = TelegramState(offset = initialOffset ?: 0L)
            saveState()
        } else if (initialOffset != null && initialOffset > state.offset) {
            state = state.copy(offset = initialOffset)
            saveState()
        }
        files.writeAccount(TelegramAccount.serializer(), value)
        account = value
    }

    @Synchronized fun clear() {
        account = null
        state = TelegramState()
        files.deleteAccount()
        saveState()
    }

    @Synchronized fun enabled() = state.enabled

    @Synchronized fun setEnabled(value: Boolean) {
        val next = state.copy(enabled = value)
        // 关闭时先在内存里生效，落盘失败也立刻停止接收和解锁
        if (!value) state = next
        saveState(next)
        state = next
    }

    /** 只有已绑定的机主在自己的私聊线程里才行，群消息不算。 */
    @Synchronized fun canUnlock(peer: ChannelPeer?): Boolean {
        val current = account ?: return false
        val ownerId = current.ownerUserId.toString()
        return state.enabled && peer != null && peer.group == null &&
            peer.channelId == TelegramChannel.ID && peer.peerId == ownerId &&
            state.threads[ownerId] == peer.threadId
    }

    @Synchronized fun offset(): Long = state.offset

    @Synchronized internal fun bufferedAlbumUpdates(): List<TelegramUpdate> = state.bufferedAlbumUpdates

    /** 相册跨页时先把已收到的部分和 offset 一起落盘，再向 Telegram 确认这一页。 */
    @Synchronized internal fun savePoll(offset: Long, albums: List<TelegramUpdate>, expectedAccount: TelegramAccount) {
        if (account != expectedAccount || !state.enabled) return
        val next = state.copy(offset = maxOf(state.offset, offset), bufferedAlbumUpdates = albums)
        if (next == state) return
        saveState(next)
        state = next
    }

    @Synchronized fun accepts(peer: ChannelPeer, expectedAccount: TelegramAccount? = null): Boolean {
        val current = account ?: return false
        val ownerId = current.ownerUserId.toString()
        if ((expectedAccount != null && expectedAccount != current) || !state.enabled || peer.channelId != TelegramChannel.ID) {
            return false
        }
        return if (peer.group != null) {
            groups.accepts(peer)
        } else {
            peer.peerId == ownerId && state.threads[ownerId] == peer.threadId
        }
    }

    @Synchronized fun hasMessage(messageId: String) = state.ledger().has(messageId)

    @Synchronized fun messagePeer(expectedAccount: TelegramAccount): ChannelPeer? {
        if (account != expectedAccount || !state.enabled) return null
        val owner = expectedAccount.ownerUserId.toString()
        val thread = state.threads[owner] ?: "telegram-${UUID.randomUUID()}".also {
            val next = state.copy(threads = state.threads + (owner to it))
            saveState(next)
            state = next
        }
        return ChannelPeer(TelegramChannel.ID, owner, thread)
    }

    @Synchronized fun journal(
        entry: PendingTelegramMessage,
        expectedAccount: TelegramAccount? = null,
        sourceImages: List<SavedTelegramImage>? = null,
        // 同一个相册里其余几条的编号:和这一条一起记成已处理,更新重发时不会再各起一个任务
        alsoHandled: List<String> = emptyList(),
    ): Boolean {
        if (expectedAccount != null && !accepts(entry.peer, expectedAccount)) return false
        if (hasMessage(entry.messageId)) return false
        val sources = if (sourceImages == null) state.recentSources else {
            (state.recentSources + IndexedTelegramMessage(entry.peer.threadId, entry.messageId, sourceImages))
                .takeLast(ChannelLedger.MAX_ACKNOWLEDGED)
        }
        // 只有真正收下的新消息才更新默认话题，重复投递不能把它切回旧话题。
        val topics = entry.peer.replyReference?.let { ref ->
            val key = peerKey(entry.peer)
            val topic = ref.toLongOrNull()
            if (topic == null) state.topics - key else state.topics + (key to topic)
        } ?: state.topics
        val next = state.copy(recentSources = sources, topics = topics).with(state.ledger().journal(entry, alsoHandled))
        saveState(next)
        state = next
        return true
    }

    @Synchronized fun sourceImages(peer: ChannelPeer, expectedAccount: TelegramAccount, messageId: String): List<SavedTelegramImage>? {
        if (!accepts(peer, expectedAccount)) return null
        return state.recentSources.lastOrNull { it.threadId == peer.threadId && it.messageId == messageId }?.images
    }

    /** 这一方最近一条消息所在的话题(话题群);不是话题群、或还没收过时为 null。 */
    @Synchronized fun lastTopic(peer: ChannelPeer): Long? = state.topics[peerKey(peer)]

    @Synchronized fun pending(): List<PendingTelegramMessage> = state.pending

    @Synchronized fun acknowledge(
        messageId: String,
        expectedAccount: TelegramAccount? = null,
        alsoHandled: List<String> = emptyList(),
    ) {
        if (expectedAccount != null && account != expectedAccount) return
        val ids = listOf(messageId) + alsoHandled
        val ledger = state.ledger()
        if (ledger.settled(ids)) return
        val next = state.with(ledger.acknowledge(ids))
        saveState(next)
        state = next
    }

    private fun peerKey(peer: ChannelPeer) = "${peer.peerId}:${peer.threadId}"

    private fun readState(): TelegramState = runCatching {
        files.stateText()?.let { json.decodeFromString(TelegramState.serializer(), it) }
    }.getOrNull() ?: TelegramState()

    private fun saveState(value: TelegramState = state) = files.writeState(TelegramState.serializer(), value)
}
