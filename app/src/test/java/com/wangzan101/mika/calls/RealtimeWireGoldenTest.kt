package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.RealtimeProtocol
import com.wangzan101.mika.voice.vendors.GeminiLiveProtocol
import com.wangzan101.mika.voice.vendors.GeminiLiveSession
import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 三家实时协议的线上对照:同一份脚本喂给会话,把它发出去的帧、对 socket 的操作、交给上层的事件按顺序录下来,
 * 和 `src/test/resources/realtime-wire/golden.txt` 逐字比较。金样是抽出 [RealtimeSocketSession] 之前录的,
 * 之后改连接骨架或编解码,线上行为(帧内容、字段顺序、关闭顺序)一变这里就红。
 * 确实要改线上行为时删掉金样文件再跑一次,会按当前行为重录(那一次仍然报失败,提醒核对差异)。
 */
class RealtimeWireGoldenTest {
    private class Tape {
        private val lines = mutableListOf<String>()
        @Synchronized fun add(line: String) { lines += line }
        @Synchronized fun text(): String = lines.joinToString("\n")
    }

    private class Socket(private val tape: Tape) : WebSocket {
        val raw = mutableListOf<String>()
        var queue = 0L
        var accept = true
        var closes = true
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun queueSize(): Long = queue
        override fun send(text: String): Boolean {
            raw += text
            tape.add("> " + mask(text) + if (accept) "" else "  [send refused]")
            return accept
        }
        override fun send(bytes: ByteString): Boolean { tape.add("> binary ${bytes.size}"); return accept }
        override fun close(code: Int, reason: String?): Boolean { tape.add("socket.close($code) = $closes"); return closes }
        override fun cancel() { tape.add("socket.cancel()") }
    }

    private class Rig(val tape: Tape, val socket: Socket, val session: CallRealtimeSession, val listener: WebSocketListener) {
        private var collector: Job? = null
        fun collect() {
            collector = CoroutineScope(Dispatchers.Unconfined).launch {
                runCatching { session.events.collect { tape.add("< " + describe(it)) } }
                    .onFailure { tape.add("< events threw ${it::class.simpleName}") }
                tape.add("< (events complete)")
            }
        }
        fun open() = listener.onOpen(socket, Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1)
            .code(101).message("test").build())
        fun recv(json: String) { tape.add("recv " + json); listener.onMessage(socket, json) }
        fun recvBinary(json: String) { tape.add("recv binary " + json); listener.onMessage(socket, json.encodeUtf8()) }
        fun peerClosing(code: Int) { tape.add("peer closing $code"); listener.onClosing(socket, code, "") }
        fun peerClosed(code: Int) { tape.add("peer closed $code"); listener.onClosed(socket, code, "") }
        fun failure(code: Int?) {
            tape.add("socket failure $code")
            val response = code?.let { Response.Builder().request(socket.request()).protocol(Protocol.HTTP_1_1).code(it).message("x").body("".toResponseBody()).build() }
            listener.onFailure(socket, java.io.IOException("x"), response)
        }
        fun call(name: String, result: Any?) = tape.add("$name = $result")
        fun pcm(bytes: Int = 640) = call("sendPcm16($bytes)", session.sendPcm16(ByteArray(bytes) { (it * 7).toByte() }))
        fun close() { tape.add("close()"); session.close() }
        fun waitMs(ms: Long) { Thread.sleep(ms); tape.add("(waited)") }
        fun lastSent(): JsonObject = Json.parseToJsonElement(socket.raw.last()).jsonObject
    }

    private fun scenario(out: StringBuilder, name: String, session: CallRealtimeSession, listener: WebSocketListener,
                         attach: (WebSocket) -> Unit, collectFirst: Boolean = true, script: Rig.() -> Unit) {
        val tape = Tape()
        val socket = Socket(tape)
        val rig = Rig(tape, socket, session, listener)
        attach(socket)
        if (collectFirst) rig.collect()
        rig.script()
        out.append("## ").append(name).append('\n').append(tape.text()).append("\n\n")
    }

    private fun volc(out: StringBuilder, name: String, openAi: Boolean, collectFirst: Boolean = true,
                     config: RealtimeSessionConfig = RealtimeSessionConfig(systemPrompt = "通话规则", enablePhoneDtmf = true,
                         protocol = if (openAi) RealtimeProtocol.OpenAiRealtime else RealtimeProtocol.VolcDuplex),
                     script: Rig.() -> Unit) {
        val session = RealtimeDialogueSession(config, closeTimeoutMs = 60L)
        scenario(out, (if (openAi) "openai / " else "volc / ") + name, session, session.listener, session::attach, collectFirst, script)
    }

    private fun gemini(out: StringBuilder, name: String, collectFirst: Boolean = true, script: Rig.() -> Unit) {
        val session = GeminiLiveSession("gemini-live", "Kore", "通话规则", GeminiLiveProtocol.tools(phoneCall = true, languageTag = null))
        scenario(out, "gemini / $name", session, session.listener, session::attach, collectFirst, script)
    }

    private fun Rig.dialogueReady(openAi: Boolean) {
        open()
        recv("""{"type":"session.created"}""")
        recv("""{"type":"session.updated"}""")
    }

    private fun Rig.geminiReady() {
        open()
        recvBinary("""{"setupComplete":{}}""")
    }

    private val b64 = Base64.getEncoder().encodeToString(ByteArray(8) { it.toByte() })

    private fun record(): String {
        val out = StringBuilder()

        volc(out, "whole call", openAi = false) {
            dialogueReady(false)
            pcm()
            pcm(641)
            call("setMuted(true)", session.setMuted(true))
            pcm()
            call("setMuted(false)", session.setMuted(false))
            call("sendGreeting", session.sendGreeting("你好，我是助理。"))
            call("sendNotice", session.sendNotice("任务完成了。") { tape.add("notice ended spoken=$it") })
            val notice = lastSent().getValue("event_id").jsonPrimitive.content
            call("sendCue", session.sendCue("提示") { tape.add("cue ended spoken=$it") })
            call("sendContext", session.sendContext("背景"))
            call("sendUserText", session.sendUserText("打字"))
            listener.onMessage(socket, """{"type":"response.output_audio.started","response_id":"r1","event_id":"$notice"}""")
            tape.add("recv audio.started r1 bound to the notice")
            recv("""{"type":"response.output_audio.delta","response_id":"r1","delta":"$b64"}""")
            recv("""{"type":"response.output_text.delta","response_id":"r1","delta":"好"}""")
            recv("""{"type":"response.output_text.done","response_id":"r1"}""")
            recv("""{"type":"response.output_audio.done","response_id":"r1"}""")
            recv("""{"type":"response.function_call_arguments.done","response_id":"r2","items":[{"call_id":"c1","name":"send_dtmf","arguments":"{\"digits\":\"1#\"}"},{"call_id":"c2","name":"nope","arguments":"{}"}]}""")
            call("sendToolResult(c1)", session.sendToolResult("c1", buildJsonObject { put("ok", true) }))
            call("sendToolResult(c1) again", session.sendToolResult("c1", buildJsonObject { put("ok", true) }))
            recv("""{"type":"conversation.item.input_audio_transcription.started","item_id":"u1"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","text":"转人工"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","text":"转人工。"}""")
            recv("""{"type":"response.output_audio.started","response_id":"r3"}""")
            recv("""{"type":"response.output_audio.delta","response_id":"r3","delta":"$b64"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.started"}""")
            recv("""{"type":"response.output_audio.delta","response_id":"r3","delta":"$b64"}""")
            recv("""{"type":"response.output_audio.delta","response_id":"r4","delta":"$b64"}""")
            recv("""{"type":"response.canceled","response_id":"r3"}""")
            recv("""{"type":"input_audio_buffer.committed","item_id":"u2"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.delta","text":"喂"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.failed"}""")
            recv("""{"type":"response.created","response":{"id":"r9"}}""")
            recv("""{"type":"response.done","response":{"id":"r9","status":"failed"}}""")
            close()
            pcm()
            recv("""{"type":"session.closed"}""")
            peerClosed(1000)
        }

        volc(out, "whole call", openAi = true) {
            dialogueReady(true)
            pcm()
            pcm(641)
            call("setMuted(true)", session.setMuted(true))
            pcm()
            call("setMuted(false)", session.setMuted(false))
            pcm(2)
            call("sendGreeting", session.sendGreeting("你好，我是助理。"))
            call("sendNotice", session.sendNotice("任务完成了。") { tape.add("notice ended spoken=$it") })
            val notice = lastSent().getValue("response").jsonObject.getValue("metadata").jsonObject.getValue("mika_notice_id").jsonPrimitive.content
            listener.onMessage(socket, """{"type":"response.created","response":{"id":"r1","metadata":{"mika_notice_id":"$notice"}}}""")
            tape.add("recv response.created r1 bound to the notice")
            recv("""{"type":"response.output_audio.delta","response_id":"r1","item_id":"i1","content_index":0,"delta":"$b64"}""")
            recv("""{"type":"response.output_audio_transcript.delta","response_id":"r1","delta":"好"}""")
            recv("""{"type":"response.output_audio_transcript.done","response_id":"r1"}""")
            recv("""{"type":"response.output_audio.done","response_id":"r1"}""")
            recv("""{"type":"response.done","response":{"id":"r1","status":"completed","output":[{"type":"message"},{"type":"function_call","call_id":"c1","name":"send_dtmf","arguments":"{\"digits\":\"1#\"}"}]}}""")
            call("sendToolResult(c1)", session.sendToolResult("c1", buildJsonObject { put("ok", true) }))
            call("sendCue", session.sendCue("提示") { tape.add("cue ended spoken=$it") })
            call("sendContext", session.sendContext("背景"))
            call("sendUserText", session.sendUserText("打字"))
            recv("""{"type":"response.function_call_arguments.done","response_id":"r1","items":[{"call_id":"c7","name":"send_dtmf","arguments":"{\"digits\":\"1\"}"}]}""")
            recv("""{"type":"input_audio_buffer.speech_started"}""")
            recv("""{"type":"input_audio_buffer.committed","item_id":"u1"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"u1","delta":"转"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"u1","transcript":"转人工。"}""")
            recv("""{"type":"response.created","response":{"id":"r2"}}""")
            recv("""{"type":"response.output_audio.delta","response_id":"r2","item_id":"i2","content_index":0,"delta":"$b64"}""")
            recv("""{"type":"response.output_audio.started","response_id":"r2"}""")
            recv("""{"type":"input_audio_buffer.speech_started","item_id":"u2"}""")
            call("playbackTruncation.interrupt(2)", session.playbackTruncation?.interrupt(2))
            recv("""{"type":"response.output_audio.delta","response_id":"r2","item_id":"i2","content_index":0,"delta":"$b64"}""")
            recv("""{"type":"error","error":{"code":"invalid_item_id"}}""")
            recv("""{"type":"response.done","response":{"id":"r2","status":"cancelled"}}""")
            recv("""{"type":"conversation.item.input_audio_transcription.started","item_id":"u2"}""")
            recv("""{"type":"conversation.item.input_audio_transcription.failed","item_id":"u2"}""")
            recv("""{"type":"response.created","response":{"id":"r3"}}""")
            recv("""{"type":"response.output_audio.delta","response_id":"r3","item_id":"","content_index":0,"delta":"$b64"}""")
        }

        gemini(out, "whole call") {
            geminiReady()
            pcm()
            pcm(641)
            call("setMuted(true)", session.setMuted(true))
            pcm()
            call("setMuted(false)", session.setMuted(false))
            call("sendGreeting", session.sendGreeting("你好，我是助理。"))
            call("sendUserText", session.sendUserText("打字"))
            call("sendNotice", session.sendNotice("汇报"))
            call("sendCue", session.sendCue("提示"))
            call("sendContext", session.sendContext("背景"))
            recv("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$b64"}}]},"outputTranscription":{"text":"好"}}}""")
            recv("""{"serverContent":{"turnComplete":true}}""")
            recvBinary("""{"serverContent":{"interimInputTranscription":{"text":"帮"}}}""")
            recv("""{"serverContent":{"inputTranscription":{"text":"帮我订位"}}}""")
            recv("""{"toolCall":{"functionCalls":[{"id":"g1","name":"send_dtmf","args":{"digits":"1"}},{"id":"g2","name":"ask_owner","args":{}}]}}""")
            call("sendToolResult(g1)", session.sendToolResult("g1", buildJsonObject { put("ok", true) }))
            recv("""{"toolCallCancellation":{"ids":["g2"]}}""")
            call("isToolCallCancelled(g2)", session.isToolCallCancelled("g2"))
            call("sendToolResult(g2)", session.sendToolResult("g2", buildJsonObject { put("ok", true) }))
            recv("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":"$b64"}},{"functionCall":{"id":"g3","name":"send_dtmf","args":{}}}]}}}""")
            recv("""{"serverContent":{"interrupted":true}}""")
            recv("not json")
            recv("""{"serverContent":{"turnComplete":true}}""")
            close()
            pcm()
            peerClosed(1000)
        }

        // 连接骨架:各家在同一种情况下的做法各录一份
        val lifecycles: List<Pair<String, Rig.(ready: Rig.() -> Unit) -> Unit>> = listOf(
            "close before the socket opens" to { _ -> close(); open() },
            "close during the handshake" to { _ -> open(); close(); waitMs(200) },
            "close twice, peer never answers" to { ready -> ready(); close(); close(); pcm(); waitMs(200) },
            "close when the socket refuses to close" to { ready -> ready(); socket.closes = false; close() },
            "peer closes 1000 during the handshake" to { _ -> open(); peerClosing(1000); peerClosed(1000) },
            "peer closes 1000 while active, then goes silent" to { ready -> ready(); peerClosing(1000); pcm(); waitMs(200) },
            "peer closes 1000 while active" to { ready -> ready(); peerClosing(1000); peerClosed(1000) },
            "peer closes 1001 while active" to { ready -> ready(); peerClosing(1001); peerClosed(1001) },
            "socket closed 1000 while active" to { ready -> ready(); peerClosed(1000) },
            "socket closed 1006 while active" to { ready -> ready(); peerClosed(1006) },
            "socket closed 1000 during the handshake" to { _ -> open(); peerClosed(1000) },
            "peer closes 1001 after close()" to { ready -> ready(); close(); peerClosing(1001); peerClosed(1001) },
            "upgrade refused 401" to { _ -> failure(401) },
            "upgrade refused 429" to { _ -> failure(429) },
            "upgrade refused 500" to { _ -> failure(500) },
            "network failure while active" to { ready -> ready(); failure(null) },
            "network failure after close()" to { ready -> ready(); close(); failure(null) },
            "send refused" to { ready -> ready(); socket.accept = false; pcm(); pcm() },
            "send queue full" to { ready -> ready(); socket.queue = 32 * 1024L; pcm() },
            "binary frame while active" to { ready -> ready(); listener.onMessage(socket, ByteString.of(1, 2, 3)); tape.add("recv binary 010203") },
            "unparsable text while active" to { ready -> ready(); recv("not json") },
            "unparsable text during the handshake" to { _ -> open(); recv("not json") },
            "error frame during the handshake" to { _ -> open(); recv("""{"type":"error","error":{"code":401}}""") },
            "error frame while active" to { ready -> ready(); recv("""{"type":"error","error":{"code":"429"}}""") },
            "second open" to { ready -> ready(); open(); pcm() },
            "muted before ready" to { _ -> open(); call("setMuted(true)", session.setMuted(true)); pcm() },
        )
        for ((name, script) in lifecycles) {
            volc(out, name, openAi = false) { script { dialogueReady(false) } }
            volc(out, name, openAi = true) { script { dialogueReady(true) } }
            gemini(out, name) { script { geminiReady() } }
        }

        // 上层收得慢:事件缓冲满了以后各家怎么收场(先灌满,再开始收)
        val flood: Rig.(frame: String) -> Unit = { frame ->
            repeat(40) { listener.onMessage(socket, frame) }
            tape.add("recv 40 audio frames with nobody collecting")
            collect()
        }
        volc(out, "collector falls behind", openAi = false, collectFirst = false) {
            dialogueReady(false); flood("""{"type":"response.output_audio.delta","delta":"$b64"}""")
        }
        volc(out, "collector falls behind", openAi = true, collectFirst = false) {
            dialogueReady(true); flood("""{"type":"response.output_audio.delta","item_id":"i","content_index":0,"delta":"$b64"}""")
        }
        gemini(out, "collector falls behind", collectFirst = false) {
            geminiReady(); flood("""{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":"$b64"}}]}}}""")
        }
        for (openAi in listOf(false, true)) volc(out, "second collector", openAi) { dialogueReady(openAi); collect(); close() }
        gemini(out, "second collector") { geminiReady(); collect(); close() }

        // 不带工具的会话(交代任务、连接测试)握手少一步
        for (openAi in listOf(false, true)) volc(out, "no tools", openAi,
            config = RealtimeSessionConfig(protocol = if (openAi) RealtimeProtocol.OpenAiRealtime else RealtimeProtocol.VolcDuplex)) {
            open()
            recv("""{"type":"session.created"}""")
            pcm()
            recv("""{"type":"session.updated"}""")
            pcm()
            recv("""{"type":"response.function_call_arguments.done","items":[{"call_id":"c1","name":"send_dtmf","arguments":"{}"}]}""")
        }
        return out.toString().trimEnd() + "\n"
    }

    @Test fun wireBehaviourMatchesTheRecordedGolden() {
        val golden = File("src/test/resources/realtime-wire/golden.txt")
        val actual = record()
        if (!golden.exists()) {
            golden.parentFile.mkdirs()
            golden.writeText(actual)
            throw AssertionError("Recorded ${golden.path} from the current behaviour; review it and run again.")
        }
        assertEquals(golden.readText(), actual)
    }

    private companion object {
        val NOTICE_ID = Regex("mika_notice_[0-9a-f-]{36}")

        /** 帧原样录;只把每次都不同的汇报编号和整段工具说明(别处改措辞不该让这里红)换成占位。 */
        fun mask(frame: String): String {
            val parsed = runCatching { Json.parseToJsonElement(frame) }.getOrNull() ?: return frame
            return NOTICE_ID.replace(strip(parsed).toString(), "mika_notice_#")
        }

        private fun strip(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> JsonObject(element.mapValues { (key, value) ->
                if (key == "tools" && value is JsonArray) JsonPrimitive("<${toolNames(value)}>") else strip(value)
            })
            is JsonArray -> JsonArray(element.map(::strip))
            else -> element
        }

        private fun toolNames(tools: JsonArray): String = tools.joinToString(",") { tool ->
            val item = tool as JsonObject
            (item["functionDeclarations"] as? JsonArray)?.let { "functionDeclarations:" + toolNames(it) }
                ?: (item["name"] as? JsonPrimitive)?.content ?: "?"
        }

        fun describe(event: RealtimeEvent): String = when (event) {
            is RealtimeEvent.Audio -> "Audio(${event.pcm.size} bytes, item=${event.itemId}, index=${event.contentIndex})"
            is RealtimeEvent.Failed -> "Failed(${event.error.kind}, code=${event.error.code})"
            else -> event.toString()
        }
    }
}
