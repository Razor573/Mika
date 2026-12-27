package com.wangzan101.mika.calls

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 连接骨架自己的规则:阶段、发送队列、事件背压、关闭看门狗。协议一概用假的,socket 也是假的。 */
class RealtimeSocketSessionTest {
    private class FakeSocket : WebSocket {
        val sent = mutableListOf<String>()
        val closeCodes = mutableListOf<Int>()
        var cancelled = 0
        var queue = 0L
        var accept = true
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun queueSize(): Long = queue
        override fun send(text: String): Boolean { if (accept) sent += text; return accept }
        override fun send(bytes: ByteString): Boolean = accept
        override fun close(code: Int, reason: String?): Boolean { closeCodes += code; return true }
        override fun cancel() { cancelled++ }
    }

    /** 最小的一种协议:开门发 hello,收到 ready 就绪,收到 bye 关 socket,别的文字原样交给上层;挂断时发 farewell。 */
    private class Probe(rules: RealtimeSocketRules) : RealtimeSocketSession(rules) {
        val socket = FakeSocket()
        var ended = 0
        override fun onOpened() { send("hello") }
        override fun onText(text: String) {
            when (text) {
                "ready" -> activate()
                "bye" -> closeSocket()
                "bad" -> invalidFrame()
                else -> publish(RealtimeEvent.AssistantTranscript(text))
            }
        }
        override fun onEnded() { ended++ }
        @Synchronized override fun sendPcm16(bytes: ByteArray, byteCount: Int): Boolean = phase == Phase.ACTIVE && send("pcm")
        override fun sendGreeting(text: String) = false
        override fun setMuted(muted: Boolean) = false
        @Synchronized override fun close() {
            stopDelivering()
            if (phase == Phase.ACTIVE) sayFarewell { "farewell" } else hangUp()
        }

        fun open() = listener.onOpen(socket, Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1)
            .code(101).message("test").build())
        fun text(text: String) = listener.onMessage(socket, text)
        fun ready() { attach(socket); open(); text("ready") }
        fun drain(): List<RealtimeEvent> = runBlocking { withTimeout(2_000) { events.toList() } }
    }

    private fun rules(
        closeTimeoutMs: Long = 50,
        closeDuringHandshakeFails: Boolean = true,
        peerCloseStartsEnding: Boolean = true,
        dropBufferedOnBackpressure: Boolean = true,
        singleCollector: Boolean = true,
    ) = RealtimeSocketRules(closeTimeoutMs, closeDuringHandshakeFails, peerCloseStartsEnding, dropBufferedOnBackpressure, singleCollector)

    private fun failure(events: List<RealtimeEvent>) = (events.last() as RealtimeEvent.Failed).error

    @Test fun nothingIsSentOrDeliveredBeforeTheHandshakeCompletes() = runBlocking {
        val probe = Probe(rules())
        probe.attach(probe.socket)
        assertFalse(probe.sendPcm16(ByteArray(2)))
        assertNull(withTimeoutOrNull(50) { probe.awaitReady() })
        probe.open()
        assertEquals(listOf("hello"), probe.socket.sent)
        probe.text("too early")
        assertFalse(probe.sendPcm16(ByteArray(2)))
        probe.text("ready")
        withTimeout(1_000) { probe.awaitReady() }
        assertTrue(probe.sendPcm16(ByteArray(2)))
        probe.text("now")
        probe.listener.onClosed(probe.socket, 1000, "")
        probe.text("after the end")
        assertEquals(listOf(RealtimeEvent.AssistantTranscript("now"), RealtimeEvent.Closed), probe.drain())
        assertEquals(1, probe.ended)
    }

    @Test fun aSocketAttachedAfterTheSessionEndedIsCancelled() {
        val probe = Probe(rules())
        probe.close()
        probe.attach(probe.socket)
        assertEquals(1, probe.socket.cancelled)
    }

    @Test fun aFullSendQueueEndsTheSessionAsBackpressureAndARefusedSendAsNetwork() {
        val full = Probe(rules()).apply { ready() }
        full.socket.queue = 32 * 1024L
        assertFalse(full.sendPcm16(ByteArray(2)))
        assertEquals(RealtimeException.Kind.BACKPRESSURE, failure(full.drain()).kind)
        assertEquals(1, full.socket.cancelled)
        assertEquals(listOf("hello"), full.socket.sent)

        val refused = Probe(rules()).apply { ready() }
        refused.socket.accept = false
        assertFalse(refused.sendPcm16(ByteArray(2)))
        assertEquals(RealtimeException.Kind.NETWORK, failure(refused.drain()).kind)
        assertEquals(1, refused.socket.cancelled)
    }

    @Test fun aSlowCollectorEndsTheSessionAndTheRuleDecidesWhatHappensToBufferedEvents() {
        val dropping = Probe(rules(dropBufferedOnBackpressure = true)).apply { ready() }
        repeat(40) { dropping.text("e$it") }
        val dropped = dropping.drain()
        assertEquals(1, dropped.size)
        assertEquals(RealtimeException.Kind.BACKPRESSURE, failure(dropped).kind)
        assertEquals(1, dropping.socket.cancelled)

        val keeping = Probe(rules(dropBufferedOnBackpressure = false)).apply { ready() }
        repeat(40) { keeping.text("e$it") }
        val kept = keeping.drain()
        assertEquals(33, kept.size) // 缓冲的 32 个照常交完,再交失败
        assertEquals(RealtimeEvent.AssistantTranscript("e31"), kept[31])
        assertEquals(RealtimeException.Kind.BACKPRESSURE, failure(kept).kind)
    }

    @Test fun theWatchdogCutsTheSocketWhenThePeerNeverAnswersTheFarewell() = runBlocking {
        val probe = Probe(rules(closeTimeoutMs = 50)).apply { ready() }
        probe.text("buffered before hanging up")
        probe.close()
        assertEquals("farewell", probe.socket.sent.last())
        assertEquals(0, probe.socket.cancelled)
        assertFalse(probe.sendPcm16(ByteArray(2)))
        withTimeout(2_000) { probe.awaitClosed() }
        assertEquals(1, probe.socket.cancelled)
        // 本端挂断以后,缓冲里的事件不再交给上层
        assertEquals(listOf(RealtimeEvent.Closed), probe.drain())
    }

    @Test fun anAnsweredFarewellClosesTheSocketWithoutTheWatchdogCuttingIt() = runBlocking {
        val probe = Probe(rules(closeTimeoutMs = 50)).apply { ready() }
        probe.close()
        probe.text("bye")
        assertEquals(listOf(1000), probe.socket.closeCodes)
        probe.listener.onClosed(probe.socket, 1000, "")
        withTimeout(2_000) { probe.awaitClosed() }
        Thread.sleep(150)
        assertEquals(0, probe.socket.cancelled)
        assertEquals(listOf(RealtimeEvent.Closed), probe.drain())
    }

    @Test fun anErrorAfterHangingUpIsReportedAsAnOrdinaryEnd() {
        val probe = Probe(rules()).apply { ready() }
        probe.close()
        probe.listener.onFailure(probe.socket, java.io.IOException("reset"), null)
        assertEquals(listOf(RealtimeEvent.Closed), probe.drain())

        val live = Probe(rules()).apply { ready() }
        live.listener.onFailure(live.socket, java.io.IOException("reset"), null)
        assertEquals(RealtimeException.Kind.NETWORK, failure(live.drain()).kind)
    }

    @Test fun aPeerCloseDuringTheHandshakeFollowsTheRule() {
        val strict = Probe(rules(closeDuringHandshakeFails = true))
        strict.attach(strict.socket); strict.open()
        strict.listener.onClosing(strict.socket, 1000, "")
        assertEquals(1000L, failure(strict.drain()).code)
        assertEquals(1, strict.socket.cancelled)

        val lenient = Probe(rules(closeDuringHandshakeFails = false))
        lenient.attach(lenient.socket); lenient.open()
        lenient.listener.onClosing(lenient.socket, 1000, "")
        assertEquals(listOf(1000), lenient.socket.closeCodes)
        lenient.listener.onClosed(lenient.socket, 1000, "")
        assertEquals(listOf(RealtimeEvent.Closed), lenient.drain())
    }

    @Test fun aPeerCloseWhileActiveStartsEndingOnlyWhenTheRuleSaysSo() = runBlocking {
        val ending = Probe(rules(closeTimeoutMs = 50, peerCloseStartsEnding = true)).apply { ready() }
        ending.listener.onClosing(ending.socket, 1000, "")
        assertEquals(listOf(1000), ending.socket.closeCodes)
        assertFalse(ending.sendPcm16(ByteArray(2)))
        withTimeout(2_000) { ending.awaitClosed() } // 对端没把 socket 关上,看门狗到点断线
        assertEquals(1, ending.socket.cancelled)

        val staying = Probe(rules(closeTimeoutMs = 50, peerCloseStartsEnding = false)).apply { ready() }
        staying.listener.onClosing(staying.socket, 1000, "")
        assertEquals(listOf(1000), staying.socket.closeCodes)
        assertTrue(staying.sendPcm16(ByteArray(2)))
        assertNull(withTimeoutOrNull(200) { staying.awaitClosed() })
        assertEquals(0, staying.socket.cancelled)
        staying.listener.onClosed(staying.socket, 1000, "")
        withTimeout(2_000) { staying.awaitClosed() }

        val abnormal = Probe(rules()).apply { ready() }
        abnormal.listener.onClosing(abnormal.socket, 1011, "")
        assertEquals(1011L, failure(abnormal.drain()).code)
    }

    @Test fun aBadFrameIsAProtocolFailureOnlyWhileHandshakingOrActive() {
        val probe = Probe(rules()).apply { ready() }
        probe.listener.onMessage(probe.socket, ByteString.of(1))
        assertEquals(RealtimeException.Kind.PROTOCOL, failure(probe.drain()).kind)

        val closing = Probe(rules()).apply { ready() }
        closing.close()
        closing.text("bad")
        closing.listener.onClosed(closing.socket, 1000, "")
        assertEquals(listOf(RealtimeEvent.Closed), closing.drain())
    }

    @Test fun theSingleCollectorRuleRejectsASecondCollector() {
        val single = Probe(rules(singleCollector = true)).apply { ready() }
        single.listener.onClosed(single.socket, 1000, "")
        single.drain()
        assertTrue(runCatching { single.drain() }.exceptionOrNull() is IllegalStateException)

        val shared = Probe(rules(singleCollector = false)).apply { ready() }
        shared.listener.onClosed(shared.socket, 1000, "")
        shared.drain()
        assertEquals(listOf(RealtimeEvent.Closed), shared.drain())
    }
}
