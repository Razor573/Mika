package com.wangzan101.mika.wechat

import com.wangzan101.mika.channel.ChannelFiles
import com.wangzan101.mika.channel.ChannelLedger
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.cap.wechat.WechatAccount
import com.wangzan101.mika.settings.KeyCipher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

typealias PendingWechatMessage = com.wangzan101.mika.channel.PendingChannelMessage

@Serializable
data class SavedWechatImage(val path: String, val bytes: Long, val sha256: String) : WechatImageSource

@Serializable
private data class IndexedWechatMessage(val threadId: String, val messageId: String, val images: List<SavedWechatImage>)

@Serializable
private data class WechatState(
    val enabled: Boolean = false,
    val cursor: String = "",
    val threads: Map<String, String> = emptyMap(),
    val contextTokens: Map<String, String> = emptyMap(),
    val pending: List<PendingWechatMessage> = emptyList(),
    val recentSources: List<IndexedWechatMessage> = emptyList(),
    /** 按确认先后保留最近一段，游标回退或进程恢复时也不会再次登记同一消息。 */
    val acknowledgedMessages: List<String> = emptyList(),
) {
    fun ledger() = ChannelLedger(pending, acknowledgedMessages)
    fun with(ledger: ChannelLedger) = copy(pending = ledger.pending, acknowledgedMessages = ledger.acknowledged)
}

/** 凭证与运行状态分开保存：令牌加密，游标和未交任务的消息原子落盘。 */
class WechatStore(
    private val dir: File,
    private val cipher: KeyCipher,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val files = ChannelFiles(dir, cipher, json)
    @Volatile private var account: WechatAccount? = files.readAccount(WechatAccount.serializer())
    private var state = readState()

    @Synchronized fun account(): WechatAccount? = account

    @Synchronized fun saveAccount(value: WechatAccount) {
        val sameAccount = account?.let { it.ownerId == value.ownerId && it.botId == value.botId } == true
        if (!sameAccount) {
            // 先清旧账号的游标与账本；同账号重绑则保留原来的消息状态。
            state = WechatState()
            saveState()
        }
        files.writeAccount(WechatAccount.serializer(), value)
        account = value
    }

    @Synchronized fun clear() {
        account = null
        state = WechatState()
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

    /** 每次实际解锁前重验来源：只有已绑定的机主在自己的私聊线程里才行。 */
    @Synchronized fun canUnlock(peer: ChannelPeer?): Boolean {
        val current = account ?: return false
        return state.enabled && peer != null &&
            peer.channelId == WechatChannel.ID && peer.peerId == current.ownerId &&
            state.threads[current.ownerId] == peer.threadId
    }

    @Synchronized fun cursor() = state.cursor
    @Synchronized fun saveCursor(value: String, expectedAccount: WechatAccount? = null) {
        if (expectedAccount != null && (account != expectedAccount || !state.enabled)) return
        val next = state.copy(cursor = value)
        saveState(next)
        state = next
    }
    @Synchronized fun contextToken(peerId: String) = state.contextTokens[peerId]

    @Synchronized fun accepts(peer: ChannelPeer, expectedAccount: WechatAccount? = null): Boolean {
        val current = account ?: return false
        return (expectedAccount == null || expectedAccount == current) && state.enabled &&
            peer.channelId == WechatChannel.ID && peer.peerId == current.ownerId &&
            state.threads[peer.peerId] == peer.threadId
    }

    @Synchronized fun hasMessage(messageId: String) = state.ledger().has(messageId)

    @Synchronized fun rememberContext(peerId: String, token: String?, expectedAccount: WechatAccount? = null) {
        if (expectedAccount != null && (account != expectedAccount || !state.enabled || expectedAccount.ownerId != peerId)) return
        if (token.isNullOrBlank() || state.contextTokens[peerId] == token) return
        val next = state.copy(contextTokens = state.contextTokens + (peerId to token))
        saveState(next)
        state = next
    }

    @Synchronized fun peer(peerId: String): ChannelPeer {
        val thread = state.threads[peerId] ?: "wechat-${UUID.randomUUID()}".also {
            val next = state.copy(threads = state.threads + (peerId to it))
            saveState(next)
            state = next
        }
        return ChannelPeer(WechatChannel.ID, peerId, thread)
    }

    /** Resolve the private conversation and refresh its reply token under the same binding check. */
    @Synchronized fun messagePeer(expectedAccount: WechatAccount, token: String?): ChannelPeer? {
        if (account != expectedAccount || !state.enabled) return null
        val owner = expectedAccount.ownerId
        val thread = state.threads[owner] ?: "wechat-${UUID.randomUUID()}"
        val next = state.copy(threads = state.threads + (owner to thread),
            contextTokens = if (token.isNullOrBlank()) state.contextTokens else state.contextTokens + (owner to token))
        if (next != state) {
            saveState(next)
            state = next
        }
        return ChannelPeer(WechatChannel.ID, owner, thread)
    }

    /** 同一消息只入站一次；未确认的会在下次启动由 [pending] 补交。 */
    @Synchronized fun journal(entry: PendingWechatMessage, expectedAccount: WechatAccount? = null,
        sourceImages: List<SavedWechatImage>? = null): Boolean {
        if (expectedAccount != null && !accepts(entry.peer, expectedAccount)) return false
        if (hasMessage(entry.messageId)) return false
        val sources = if (sourceImages == null) state.recentSources else
            (state.recentSources + IndexedWechatMessage(entry.peer.threadId, entry.messageId, sourceImages))
                .takeLast(ChannelLedger.MAX_ACKNOWLEDGED)
        val next = state.copy(recentSources = sources).with(state.ledger().journal(entry))
        saveState(next)
        state = next
        return true
    }

    @Synchronized fun sourceImages(peer: ChannelPeer, account: WechatAccount, messageId: String): List<SavedWechatImage>? {
        if (!accepts(peer, account)) return null
        return state.recentSources.lastOrNull { it.threadId == peer.threadId && it.messageId == messageId }?.images
    }

    @Synchronized fun pending(): List<PendingWechatMessage> = state.pending

    @Synchronized fun acknowledge(messageId: String, expectedAccount: WechatAccount? = null) {
        if (expectedAccount != null && account != expectedAccount) return
        val ledger = state.ledger()
        if (ledger.settled(listOf(messageId))) return
        val next = state.with(ledger.acknowledge(listOf(messageId)))
        saveState(next)
        state = next
    }

    /** 机主结果推送的投递目标:已启用、有账号、机主的回复令牌与已有线程都在才返回;缺一项就没有可投递的出口,也不为此新建线程。 */
    @Synchronized fun boundOwnerPeer(): ChannelPeer? {
        val current = account ?: return null
        if (!state.enabled) return null
        if (state.contextTokens[current.ownerId].isNullOrBlank()) return null
        val thread = state.threads[current.ownerId] ?: return null
        return ChannelPeer(WechatChannel.ID, current.ownerId, thread)
    }

    private fun readState(): WechatState = runCatching {
        files.stateText()?.let { json.decodeFromString(WechatState.serializer(), it) }
    }.getOrNull() ?: WechatState()

    private fun saveState(value: WechatState = state) = files.writeState(WechatState.serializer(), value)
}
