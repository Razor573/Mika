package com.wangzan101.mika.discord

import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.channel.ChannelGroupMentions
import com.wangzan101.mika.channel.ChannelInbox
import com.wangzan101.mika.channel.InboundMessage
import com.wangzan101.mika.channel.InboundPlan
import com.wangzan101.mika.channel.outboundImageName
import com.wangzan101.mika.channel.sendDelivery
import com.wangzan101.mika.channel.ChannelPlaceholders
import com.wangzan101.mika.channel.PendingChannelMessage
import com.wangzan101.mika.core.cap.discord.DiscordApi
import com.wangzan101.mika.core.cap.discord.DiscordMessage
import com.wangzan101.mika.core.run.ChannelPairing
import com.wangzan101.mika.core.run.Channel
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * Discord 机器人渠道:私信只收主人的;服务器频道里只收 @Mika 的消息,而且要群聊开关让收([DiscordStore.groups])。
 * 收件规则(提问编号、停止、图片收不下来)走共用的 [ChannelInbox],和微信、Telegram 一致。
 */
class DiscordChannel(
    private val api: DiscordApi,
    private val store: DiscordStore,
    private val images: DiscordImages,
    private val imageDownloadLimit: () -> Long,
    private val imageFailureText: () -> String,
    activeAsk: (String) -> Delivery.Ask? = { null },
    reportImageFailure: (suspend (ChannelPeer, Delivery.Notice) -> Unit)? = null,
) : Channel {

    override val id: String = ID
    override val supportsImages: Boolean = true
    override val confirms: Boolean = false
    @Volatile private var sink: ChannelInputSink? = null
    private val placeholders = ChannelPlaceholders<String>()
    private val inbox = ChannelInbox(ID, activeAsk) { peer, notice ->
        reportImageFailure?.invoke(peer, notice) ?: send(peer, notice)
    }

    override fun isAlive(peer: ChannelPeer): Boolean = store.accepts(peer)

    override fun start(sink: ChannelInputSink): AutoCloseable {
        this.sink = sink
        return AutoCloseable { if (this.sink === sink) this.sink = null }
    }

    override fun acknowledge(messageId: String) = store.acknowledge(messageId)

    override suspend fun send(peer: ChannelPeer, delivery: Delivery): SendOutcome = sendDelivery(
        delivery,
        account = { store.current()?.takeIf { store.accepts(peer) } },
        stillBound = { store.accepts(peer) },
        log = ::logSend,
        sendImage = { account, image ->
            if (!images.verify(peer, image)) {
                MikaLog.w(TAG, "Skipping unverified outbound Discord image: ${image.uri}")
                return@sendDelivery SendOutcome.Failed
            }
            // 本地读图出错:肯定没发出去
            val bytes = try { images.read(peer, image) } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                MikaLog.w(TAG, "Failed to read outbound Discord image", e)
                return@sendDelivery SendOutcome.Failed
            }
            // 和文字落在同一处:频道里那一轮的图片也引用 @Mika 的那条
            api.sendPhoto(account.botToken, targetOf(peer), bytes, outboundImageName(image), replyToMessageId = replyTo(peer))
            SendOutcome.Delivered
        },
        sendText = { account, text ->
            if (delivery is Delivery.Progress) runCatching { api.sendTyping(account.botToken, targetOf(peer)) }
            api.sendMessage(account.botToken, targetOf(peer), text.trim(), replyTo(peer))
        },
        afterText = { account, sentId ->
            placeholders.sent(delivery, sentId)
            placeholders.retire(delivery) { api.deleteMessage(account.botToken, targetOf(peer), it) }
        },
    )

    /** 回复引用哪条消息:群里那一轮是 @Mika 的那条,私信是对方最近一条。 */
    private fun replyTo(peer: ChannelPeer): String? = peer.replyReference ?: store.lastSource(peer)

    /** 诊断日志只记没发成的(带异常)。 */
    private fun logSend(message: String, error: Exception?) {
        if (error != null) MikaLog.w(TAG, "Discord $message", error)
    }

    /** 发到哪个 Discord 频道:群里那一轮回到那个服务器频道,私聊回到私信频道。 */
    private fun targetOf(peer: ChannelPeer): String = peer.group ?: peer.threadId

    /**
     * 网关收到的一条消息。没开始接收(还没登记到网关)时不处理,也不标记,留给重连后的补发。
     * 服务器频道里没 @Mika、或开关不让收的消息直接忽略:不落盘、不确认、不回话。
     */
    suspend fun handleIncoming(message: DiscordMessage) {
        val input = sink ?: return
        if (message.author.bot) return
        // 贴纸在 sticker_items 或旧字段 stickers 里，不能把「@Mika + 贴纸」当成只 @ 了一下。
        val stickers = message.stickerItems.isNotEmpty() || message.stickers.isNotEmpty()
        val peer: ChannelPeer
        val body: String
        if (message.guildId == null) {
            if (!store.isOwner(message.author.id, message.channelId)) return
            peer = ChannelPeer(ID, message.author.id, message.channelId)
            body = message.content.trim()
        } else {
            val account = store.current() ?: return
            body = ChannelGroupMentions.extractUserIdMention(message.content, account.botUserId) ?: return
            peer = store.groups.peer(ID, message.author.id, message.channelId)?.copy(replyReference = message.id) ?: return
            if (ChannelGroupMentions.isBareMention(body, hasAttachments = message.attachments.isNotEmpty() || stickers,
                    quotesMessage = message.referencedMessage != null)) return
        }
        if (!store.accepts(peer) || store.hasMessage(message.id)) return
        if (peer.group == null && store.alreadyStopped(message.id)) return

        if (ChannelPairing.isPairingCommand(body)) {
            store.acknowledge(message.id)
            return
        }
        store.rememberSource(peer, message.id)

        val ownImages = message.attachments.any { it.isImage() }
        val reference = message.referencedMessage
        val quoted = reference?.attachments.orEmpty()
        val quotedStickers = reference != null && (reference.stickers.isNotEmpty() || reference.stickerItems.isNotEmpty())
        val inbound = InboundMessage(
            message.id, peer, composePromptText(message, body),
            ownImages = ownImages,
            // 回复的那条带着收不了的附件(文件、语音……)时,附件进不了任务:这条消息自己没带图,就和它自己带了收不了的附件一样回提示,
            // 不丢下附件按那句话起任务(#1535 给微信修的同一形态)。自己带了图时图片本身就是内容,照常起任务
            otherAttachments = stickers || message.attachments.any { !it.isImage() } ||
                (!ownImages && (quotedStickers || quoted.any { !it.isImage() })),
            quotedImages = !ownImages && quoted.any { it.isImage() },
            quotesMessage = message.referencedMessage != null,
        )
        val pending = when (val plan = inbox.plan(inbound)) {
            is InboundPlan.Journal -> plan.entry
            is InboundPlan.Images -> try {
                val saved = images.saveIncoming(message, peer, imageDownloadLimit())
                if (saved.isEmpty()) throw IOException("No Discord image could be saved")
                inbox.withImages(inbound, plan, saved.map { it.workspacePath to it.bytes }) ?: run {
                    store.acknowledge(message.id)
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                inbox.notice(message.id, peer, imageFailureText())
            }
        }
        if (store.journal(pending)) dispatch(pending, input)
    }

    /**
     * 重连后补收离线期间漏掉的主人消息:取上次收过的那条之后的私信历史,
     * 走和实时消息同一个入口([handleIncoming]),按消息编号去重。
     */
    suspend fun catchUp() {
        sink ?: return
        val account = store.current()?.takeIf { it.enabled } ?: return
        val after = store.beginCatchUp(account) ?: return
        for (message in api.messagesAfter(account.botToken, account.dmChannelId, after)) {
            if (store.current() != account || sink == null) return
            handleIncoming(message)
        }
        store.completeCatchUp(account, after)
    }

    /** 连上(或续上)网关后,把上次没确认的消息再交一遍。 */
    suspend fun replayPending() {
        val input = sink ?: return
        for (pending in store.pending()) {
            if (!store.accepts(pending.peer)) {
                store.acknowledge(pending.messageId)
                continue
            }
            dispatch(pending, input)
        }
    }

    private suspend fun dispatch(pending: PendingChannelMessage, input: ChannelInputSink) =
        inbox.dispatch(pending, input, acknowledge = { store.acknowledge(pending.messageId) })

    /** 服务器频道里的 [body] 是去掉 @Mika 之后的那段。 */
    private fun composePromptText(message: DiscordMessage, body: String = message.content.trim()): String {
        val quoted = message.referencedMessage?.content?.trim()?.takeIf { it.isNotEmpty() } ?: return body
        return if (body.isEmpty()) quoted else "> $quoted\n\n$body"
    }

    companion object {
        const val ID = "discord"
        private const val TAG = "DiscordChannel"
    }
}
