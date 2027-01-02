package com.wangzan101.mika.channel

import com.wangzan101.mika.R
import com.wangzan101.mika.core.agent.AttachmentLines
import com.wangzan101.mika.core.run.ChannelCommands
import com.wangzan101.mika.core.run.ChannelInput
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.i18n.tr
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 渠道收件箱里一条记下了、还没确认的消息。各渠道的存档共用这一种记录。 */
@Serializable
data class PendingChannelMessage(
    val messageId: String,
    val peer: ChannelPeer,
    val text: String,
    val replyToAskId: String? = null,
    /**
     * 只回一条提示([text] 就是提示),不起任务:图片没收下来、消息类型不支持([ChannelInbox.isUnsupported])。
     * 不能让任务带着缺了的附件开跑。存档里沿用旧字段名。
     */
    @SerialName("imageFailure") val noticeOnly: Boolean = false,
    /** Null identifies journal records written before image replies were marked explicitly. */
    val requireMatchingAsk: Boolean? = null,
    /**
     * 起任务的那条消息里还带着收不了的附件(图片和文件混在一条消息里,图片照常起任务):交出任务之前另回这一句。
     * 跟着这条记录一起落盘,重投时和任务一起重来。
     */
    val alsoNotice: String? = null,
) {
    /** 与 ChannelGateway 的停止指令判定一致，回复追问的文字不截断离线消息。 */
    internal fun stopsDirectMessages() =
        peer.group == null && !noticeOnly && replyToAskId == null && ChannelCommands.isStop(text)
}

/**
 * 归一后的一条入站消息。各渠道只把协议消息映射成它(谁发的、正文、带了什么),收不收、怎么登记由 [ChannelInbox.plan] 判断。
 */
data class InboundMessage(
    val messageId: String,
    val peer: ChannelPeer,
    /** 提示词正文:群里已去掉 @Mika,引用的文字已按渠道的写法拼进去。 */
    val text: String,
    /** 这条消息自己带了图。 */
    val ownImages: Boolean,
    /** 带了图片以外、Mika 收不了的附件(文件、语音、视频……)。 */
    val otherAttachments: Boolean,
    /** 自己没带图、引用(回复)的那条消息有图可带。 */
    val quotedImages: Boolean = false,
    /** 用户引用回复了某条消息(Slack 是在消息列里回复)。 */
    val quotesMessage: Boolean = false,
)

/** 一条入站消息怎么收,见 [ChannelInbox.plan]。 */
sealed interface InboundPlan {
    /** 直接登记这一条:只回提示的,或纯文字的任务。 */
    data class Journal(val entry: PendingChannelMessage) : InboundPlan
    /** 先把图收进工作区,收完用 [ChannelInbox.withImages] 得到要登记的那条;收不下来登记 [ChannelInbox.notice]。 */
    data class Images(val askId: String?, val alsoNotice: String?) : InboundPlan
}

/**
 * 远程渠道收消息的通用规则,微信、Telegram、Discord、Slack 都按这里走([plan]):
 * - 任务正在等用户回答时,新消息带上那个提问的编号,网关才会把它当作回答而不是新任务;
 * - 没引用回复的纯「停止」不带编号,让它停掉整条线;
 * - 带图的消息在收图前后提问换了,就只确认收下,不当回答;
 * - 图片收不下来、消息类型不支持([isUnsupported])的消息只回一条 [Delivery.Notice] 再确认,不起任务;
 * - 一条消息里图片和别的附件混在一起时,图片照常起任务,收不了的那几个另回一句提示([PendingChannelMessage.alsoNotice])。
 *
 * 各渠道只在确认了是已绑定的主人(或群聊开关让收的群里那一方)之后才把消息交到这里,别人的消息照旧在渠道里忽略。
 * 群里每个发言人各有一条线(见 ChannelPeer.group),提问编号、停止、取消都只在自己那条线上,碰不到别人的任务。
 */
class ChannelInbox(
    private val channelId: String,
    private val activeAsk: (String) -> Delivery.Ask?,
    private val reportNotice: suspend (ChannelPeer, Delivery.Notice) -> Unit,
) {
    /** 这条线上正在等用户输入的提问编号;确认类提问不算(远程渠道不做确认)。 */
    fun inputAskId(threadId: String): String? =
        activeAsk(threadId)?.takeIf { it.kind == Delivery.Ask.Kind.Input }?.askId

    /** 纯文字消息该带的提问编号。[quotesMessage]:用户是不是引用回复了某条消息。 */
    fun textReplyTo(askId: String?, text: String, quotesMessage: Boolean): String? =
        askId.takeUnless { !quotesMessage && ChannelCommands.isStop(text) }

    /**
     * Mika 收不了的消息:带了文件、语音、视频这类不是图片的附件,或者既没字也没图(贴纸、位置……)。
     * [text] 是渠道拼好的提示词正文(含引用);[hasImages] 带不带图片(引用里的图也算,只用来判断有没有内容);
     * [otherAttachments] 带不带别的附件。
     */
    fun isUnsupported(text: String, hasImages: Boolean, otherAttachments: Boolean): Boolean =
        otherAttachments || (text.isBlank() && !hasImages)

    /** 不支持的消息回给主人的那句话,按 App 当前语言。 */
    fun unsupportedText(): String = tr(R.string.channel_unsupported_message)

    /**
     * [plan] 用的判定:[unsupported] 为真时整条只回提示、不起任务;
     * 否则 [alsoNotice] 是交出任务之前要另回的那句:图片和别的附件混在一条里时,不让收不了的那几个把图片一起拖下水,
     * 图片照常起任务(同 Telegram 相册里混着视频)。
     *
     * 能放过收不了的附件的只有这条消息自己带的图([ownImages]);引用里的图([quotedImages])只在这条消息本来就能起任务时
     * 作为上下文带进去:回复一条带图的消息、自己只发了个文件,整条仍只回提示,不拿引用里的图起一个用户没要的任务。
     */
    fun verdict(text: String, ownImages: Boolean, otherAttachments: Boolean, quotedImages: Boolean = false): Pair<Boolean, String?> =
        if (ownImages) false to if (otherAttachments) unsupportedText() else null
        else isUnsupported(text, hasImages = quotedImages, otherAttachments) to null

    /**
     * 这条消息怎么收,四个渠道同一个判定:收不了的整条只回提示;没图的按文字登记;有图(自己的,或引用里的)先收图。
     * [askId] 是接到消息那一刻这条线上在等的提问(Slack 是落盘事件时记下的)。
     */
    fun plan(message: InboundMessage, askId: String? = inputAskId(message.peer.threadId)): InboundPlan {
        val (unsupported, alsoNotice) = verdict(message.text, message.ownImages, message.otherAttachments, message.quotedImages)
        return when {
            unsupported -> InboundPlan.Journal(notice(message.messageId, message.peer, unsupportedText()))
            message.ownImages || message.quotedImages -> InboundPlan.Images(askId, alsoNotice)
            else -> InboundPlan.Journal(textEntry(message, askId))
        }
    }

    /** 只回一句 [text]、不起任务的那条记录。 */
    fun notice(messageId: String, peer: ChannelPeer, text: String) =
        PendingChannelMessage(messageId, peer, text, noticeOnly = true)

    /** 纯文字的那条记录:提问开着时带上提问编号,没引用消息的整句「停止」不带。 */
    fun textEntry(message: InboundMessage, askId: String?) = PendingChannelMessage(
        message.messageId, message.peer, message.text,
        replyToAskId = textReplyTo(askId, message.text, message.quotesMessage),
        requireMatchingAsk = false,
    )

    /**
     * 图收好了([files]:工作区路径和字节数),得到带附件行的那条记录。
     * 收图期间提问换了时为 null:这条不再是那个提问的回答,渠道只确认收下,不登记。
     */
    fun withImages(message: InboundMessage, plan: InboundPlan.Images, files: List<Pair<String, Long>>): PendingChannelMessage? {
        if (plan.askId != null && inputAskId(message.peer.threadId) != plan.askId) return null
        return PendingChannelMessage(
            message.messageId, message.peer, AttachmentLines.composeBytes(message.text, files),
            replyToAskId = plan.askId,
            requireMatchingAsk = plan.askId != null,
            alsoNotice = plan.alsoNotice,
        )
    }

    suspend fun dispatch(
        pending: PendingChannelMessage,
        sink: ChannelInputSink,
        acknowledge: () -> Unit,
        requireMatchingAsk: Boolean = pending.requireMatchingAsk ?: false,
    ) {
        if (pending.noticeOnly) {
            val notice = Delivery.Notice(
                "$channelId:notice:${pending.peer.threadId}:${pending.messageId}",
                pending.peer.threadId,
                pending.text,
            )
            reportNotice(pending.peer, notice)
            acknowledge()
        } else {
            // 先回那句提示再交任务,和只回提示的那条路顺序一样
            pending.alsoNotice?.let {
                reportNotice(pending.peer, Delivery.Notice(
                    "$channelId:notice:${pending.peer.threadId}:${pending.messageId}:attachments", pending.peer.threadId, it,
                ))
            }
            sink.receive(ChannelInput.Text(pending.peer, pending.messageId, pending.text, pending.replyToAskId, requireMatchingAsk))
        }
    }
}
