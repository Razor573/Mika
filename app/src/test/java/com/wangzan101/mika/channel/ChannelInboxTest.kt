package com.wangzan101.mika.channel

import com.wangzan101.mika.core.run.ChannelInput
import com.wangzan101.mika.core.run.ChannelInputSink
import com.wangzan101.mika.core.run.ChannelPeer
import com.wangzan101.mika.core.run.Delivery
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 所有远程渠道共用的收件规则。 */
class ChannelInboxTest {
    @get:Rule
    val texts = com.wangzan101.mika.i18n.ChineseTexts()

    private val peer = ChannelPeer("any", "owner", "thread")
    private val notices = mutableListOf<Delivery.Notice>()
    private fun inbox(ask: Delivery.Ask?) = ChannelInbox("any", { ask }) { _, notice -> notices += notice }

    @Test fun onlyInputAsksTakeReplies() {
        assertEquals("a1", inbox(Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Input, "?")).inputAskId("thread"))
        assertNull(inbox(Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Confirm, "?")).inputAskId("thread"))
        assertNull(inbox(null).inputAskId("thread"))
    }

    @Test fun bareStopStopsTheThreadInsteadOfAnswering() {
        val inbox = inbox(null)
        assertNull(inbox.textReplyTo("a1", "stop", quotesMessage = false))
        assertEquals("a1", inbox.textReplyTo("a1", "stop", quotesMessage = true))
        assertEquals("a1", inbox.textReplyTo("a1", "the blue one", quotesMessage = false))
    }

    @Test fun noticeOnlyBecomesNoticeAndIsAcknowledgedWithoutInput() = runTest {
        val received = mutableListOf<ChannelInput>()
        var acked = 0
        inbox(null).dispatch(PendingChannelMessage("m1", peer, "images failed", noticeOnly = true),
            ChannelInputSink { received += it }, acknowledge = { acked++ })
        assertTrue(received.isEmpty())
        assertEquals(1, acked)
        assertEquals("any:notice:thread:m1", notices.single().id)

        inbox(null).dispatch(PendingChannelMessage("m2", peer, "hi", replyToAskId = "a1", requireMatchingAsk = true),
            ChannelInputSink { received += it }, acknowledge = { acked++ })
        assertEquals(ChannelInput.Text(peer, "m2", "hi", "a1", true), received.single())
        assertEquals(1, acked)
    }

    /** 能放过收不了的附件的只有这条消息自己的图;引用里的图只算「有内容」,不让一个文件起任务。 */
    @Test fun onlyOwnImagesExcuseOtherAttachments() {
        val inbox = inbox(null)
        val notice = inbox.unsupportedText()
        assertEquals(false to notice, inbox.verdict("look", ownImages = true, otherAttachments = true))
        assertEquals(false to null, inbox.verdict("", ownImages = true, otherAttachments = false))
        assertEquals(true to null, inbox.verdict("summarize", ownImages = false, otherAttachments = true, quotedImages = true))
        assertEquals(true to null, inbox.verdict("summarize", ownImages = false, otherAttachments = true))
        assertEquals(false to null, inbox.verdict("what is it", ownImages = false, otherAttachments = false, quotedImages = true))
        assertEquals(false to null, inbox.verdict("", ownImages = false, otherAttachments = false, quotedImages = true))
        assertEquals(true to null, inbox.verdict("", ownImages = false, otherAttachments = false))
        assertFalse(inbox.verdict("hi", ownImages = false, otherAttachments = false).first)
    }

    /** 四个渠道同一个判定:收不了的只回提示;没图的按文字登记;有图(自己的或引用里的)先收图,混着的别的附件另回一句。 */
    @Test fun planDecidesHowEveryChannelTakesAMessage() {
        val ask = Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Input, "?")
        val inbox = inbox(ask)
        fun message(text: String, own: Boolean = false, other: Boolean = false, quoted: Boolean = false, quotes: Boolean = false) =
            InboundMessage("m1", peer, text, ownImages = own, otherAttachments = other, quotedImages = quoted, quotesMessage = quotes)

        assertEquals(InboundPlan.Journal(PendingChannelMessage("m1", peer, inbox.unsupportedText(), noticeOnly = true)),
            inbox.plan(message("summarize", other = true)))
        assertEquals(InboundPlan.Journal(PendingChannelMessage("m1", peer, inbox.unsupportedText(), noticeOnly = true)),
            inbox.plan(message("")))
        assertEquals(InboundPlan.Journal(PendingChannelMessage("m1", peer, "the blue one", replyToAskId = "a1", requireMatchingAsk = false)),
            inbox.plan(message("the blue one")))
        assertEquals(InboundPlan.Journal(PendingChannelMessage("m1", peer, "stop", replyToAskId = null, requireMatchingAsk = false)),
            inbox.plan(message("stop")))
        assertEquals(InboundPlan.Images("a1", null), inbox.plan(message("", own = true)))
        assertEquals(InboundPlan.Images("a1", inbox.unsupportedText()), inbox.plan(message("look", own = true, other = true)))
        assertEquals(InboundPlan.Images("a1", null), inbox.plan(message("what is it", quoted = true, quotes = true)))
        assertEquals(InboundPlan.Images(null, null), inbox.plan(message("look", own = true), askId = null))
    }

    @Test fun imagesBecomeAttachmentLinesUnlessTheAskChangedMeanwhile() {
        var ask: Delivery.Ask? = Delivery.Ask("d", "thread", "a1", Delivery.Ask.Kind.Input, "?")
        val inbox = ChannelInbox("any", { ask }) { _, _ -> }
        val message = InboundMessage("m1", peer, "this one", ownImages = true, otherAttachments = false)
        val plan = inbox.plan(message) as InboundPlan.Images

        val entry = inbox.withImages(message, plan, listOf("/workspace/inbox/a.png" to 10L))!!
        assertTrue(entry.text.startsWith("this one\n") && "/workspace/inbox/a.png" in entry.text)
        assertEquals("a1", entry.replyToAskId)
        assertEquals(true, entry.requireMatchingAsk)

        ask = Delivery.Ask("d2", "thread", "a2", Delivery.Ask.Kind.Input, "?")
        assertNull(inbox.withImages(message, plan, listOf("/workspace/inbox/a.png" to 10L)))
    }
}
