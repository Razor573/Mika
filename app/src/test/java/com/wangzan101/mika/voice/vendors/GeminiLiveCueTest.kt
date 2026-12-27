package com.wangzan101.mika.voice.vendors

import com.wangzan101.mika.calls.RealtimeEvent
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

/**
 * 通话静默到点前那句「还在不在」交给会话的 sendCue。Gemini Live 的提示走 realtimeInput.text:模型读了用自己的话说。
 * 协议不给文字输入编号,回话按先后认——发出去之后模型先开口、再说完的那一轮算说完。
 */
class GeminiLiveCueTest {
    private class RecordingWebSocket : WebSocket {
        private val request = Request.Builder().url("https://example.test/live").build()
        val sent = CopyOnWriteArrayList<String>()

        override fun request() = request
        override fun queueSize() = 0L
        override fun send(text: String): Boolean = sent.add(text)
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
    }

    private val pcm = Base64.getEncoder().encodeToString(ByteArray(32))

    /** 模型开口:一段声音加一句回复转写。 */
    private fun speech() = """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000",""" +
        """"data":"$pcm"}}]},"outputTranscription":{"text":"Are you still there?"}}}"""
    private val done = """{"serverContent":{"turnComplete":true}}"""
    private val cut = """{"serverContent":{"interrupted":true}}"""

    /** 一路已就绪的会话:有人收着事件(通道只有 32 格,没人收会判背压),套接字只记就绪之后发出去的帧。 */
    private class Live {
        val session = GeminiLiveSession("gemini-3.8-live", "Kore", "sys", emptyList())
        val socket = RecordingWebSocket()
        val events = CopyOnWriteArrayList<RealtimeEvent>()

        suspend fun open(collector: kotlinx.coroutines.CoroutineScope) {
            val response = Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1).code(101).message("").build()
            collector.launch { session.events.collect { events += it } }
            session.listener.onOpen(socket, response)
            session.listener.onMessage(socket, """{"setupComplete":{}}""")
            socket.sent.clear()
        }

        fun hear(frame: String) = session.listener.onMessage(socket, frame)

        /** 发出去的文字输入(去掉开场白之类)。 */
        fun liveTexts(): List<String> = socket.sent
            .map { Json.parseToJsonElement(it).jsonObject }
            .filter { "realtimeInput" in it }
            .map { it["realtimeInput"]!!.jsonObject["text"]!!.jsonPrimitive.content }
    }

    @Test fun cueGoesOutAsLiveTextAndEndsOnceTheReplyCompletes() = runBlocking {
        val live = Live().also { it.open(this) }
        try {
            val ended = mutableListOf<Boolean>()
            assertTrue(live.session.sendCue("Ask if the user is still there.") { ended += it })
            assertEquals(listOf("Ask if the user is still there."), live.liveTexts())
            live.hear(speech())
            assertNull("还在说,没结束", ended.firstOrNull())
            live.hear(done)
            assertEquals(listOf(true), ended)
        } finally {
            live.session.close()
        }
    }

    @Test fun cueSentWhileTheModelSpeaksWaitsForThatReplyToEnd() = runBlocking {
        val live = Live().also { it.open(this) }
        try {
            live.hear(speech()) // 模型正在说的话
            val ended = mutableListOf<Boolean>()
            assertTrue(live.session.sendCue("Ask.") { ended += it })
            live.hear(done) // 手上这句说完了:文字输入没打断它,这一轮不是对提示的回话
            assertTrue(ended.isEmpty())
            live.hear(speech())
            live.hear(done)
            assertEquals(listOf(true), ended)
        } finally {
            live.session.close()
        }
    }

    @Test fun replyCutByTheUserEndsTheCueAsNotSpokenOnce() = runBlocking {
        val live = Live().also { it.open(this) }
        try {
            val ended = mutableListOf<Boolean>()
            assertTrue(live.session.sendCue("Ask.") { ended += it })
            live.hear(speech())
            live.hear(cut)
            assertEquals(listOf(false), ended)
            live.hear(done) // 被打断的一轮随后也补一次 turnComplete,不再回第二次
            live.hear(speech())
            live.hear(done)
            assertEquals(listOf(false), ended)
        } finally {
            live.session.close()
        }
    }

    @Test fun endingTheCallEndsThePendingCueAsNotSpoken() = runBlocking {
        val live = Live().also { it.open(this) }
        val ended = mutableListOf<Boolean>()
        assertTrue(live.session.sendCue("Ask.") { ended += it })
        live.session.close()
        assertEquals(listOf(false), ended)
    }

    @Test fun cueIsRefusedBeforeTheSessionIsReady() {
        val session = GeminiLiveSession("gemini-3.8-live", "Kore", "sys", emptyList())
        assertFalse(session.sendCue("Ask.") { throw AssertionError("没发出去就不该回") })
        session.close()
    }
}
