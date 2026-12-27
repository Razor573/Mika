package com.wangzan101.mika.channel

import com.wangzan101.mika.core.run.ChannelRejection
import com.wangzan101.mika.core.run.Delivery
import com.wangzan101.mika.core.run.SendOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** `Channel.send` 的共用骨架:四个渠道的结局口径在这里钉住。 */
class ChannelSenderTest {
    private class Rejected : IOException("no"), ChannelRejection

    private val sent = mutableListOf<String>()
    private val after = mutableListOf<String?>()
    private val logs = mutableListOf<String>()

    private suspend fun send(
        delivery: Delivery,
        account: String? = "acct",
        stillBound: Boolean = true,
        failure: Exception? = null,
    ) = sendDelivery(
        delivery,
        account = { account },
        stillBound = { stillBound },
        log = { message, _ -> logs += message },
        sendImage = { _, _ -> failure?.let { throw it }; SendOutcome.Delivered },
        sendText = { _, text -> failure?.let { throw it }; sent += text; "id-${sent.size}" },
        afterText = { _, id: String? -> after += id },
    )

    @Test fun textIsSentAndBlankTextIsSkippedButStillFinished() = runTest {
        assertEquals(SendOutcome.Delivered, send(Delivery.Result("r1", "t", "done")))
        assertEquals(SendOutcome.Delivered, send(Delivery.Result("r2", "t", "  \n")))
        assertEquals(listOf("done"), sent)
        assertEquals(listOf("id-1", null), after)
        assertTrue(logs.all { "Delivered" in it })
    }

    @Test fun nothingIsSentWhenNotBoundOrTheBindingChangedWhileQueued() = runTest {
        assertEquals(SendOutcome.Failed, send(Delivery.Notice("n1", "t", "hi"), account = null))
        assertEquals(SendOutcome.Failed, send(Delivery.Notice("n2", "t", "hi"), stillBound = false))
        assertEquals(SendOutcome.Failed, send(Delivery.Image("i1", "t", "content://media/1", "a.png", 1), stillBound = false))
        assertTrue(sent.isEmpty())
    }

    @Test fun serverRejectionFailsAndOtherIoErrorsAreUncertain() = runTest {
        assertEquals(SendOutcome.Failed, send(Delivery.Ask("a1", "t", "ask", Delivery.Ask.Kind.Input, "?"), failure = Rejected()))
        assertEquals(SendOutcome.Uncertain, send(Delivery.Progress("p1", "t", "..."), failure = IOException("offline")))
        assertEquals(SendOutcome.Uncertain, send(Delivery.Image("i1", "t", "content://media/1", "a.png", 1), failure = IOException("offline")))
        assertEquals(SendOutcome.Failed, send(Delivery.Result("r1", "t", "x"), failure = IllegalStateException("local")))
    }
}
