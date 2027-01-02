package com.wangzan101.mika.voice.vendors

import com.wangzan101.mika.calls.CallRealtimeProvider
import com.wangzan101.mika.calls.CallRealtimeSession
import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.RealtimeCapabilities
import com.wangzan101.mika.calls.RealtimeCredentials
import com.wangzan101.mika.calls.RealtimeEvent
import com.wangzan101.mika.calls.RealtimeException
import com.wangzan101.mika.calls.RealtimeSocketRules
import com.wangzan101.mika.calls.RealtimeSocketSession
import com.wangzan101.mika.calls.VolcRealtimeProtocol
import com.wangzan101.mika.calls.VolcRealtimeProtocol.string
import com.wangzan101.mika.core.assembly.DeskToolIndex
import com.wangzan101.mika.core.frontdesk.DeskPersona
import com.wangzan101.mika.core.frontdesk.DeskPrompt
import com.wangzan101.mika.core.frontdesk.DeskToolSet
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.voice.model.RealtimeProtocol
import com.wangzan101.mika.voice.model.ResolvedVoiceModel
import com.wangzan101.mika.voice.model.adapters.ConfiguredRealtimeProvider
import com.wangzan101.mika.voice.model.adapters.RealtimeAdapter
import com.wangzan101.mika.voice.model.adapters.realtimeBinding
import com.wangzan101.mika.calls.CAMERA_FRAME_BYTES
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString

/**
 * Google Gemini Live (BidiGenerateContent): one WebSocket per call. Every frame — both directions —
 * is a JSON message; the server additionally frames its JSON replies as binary WebSocket frames,
 * so the receiver decodes both. The mic goes up as base64 s16le mono 16 kHz chunks inside
 * `realtimeInput.audio` (the API rejects raw binary client frames); the reply comes back as base64
 * 24 kHz PCM inside `serverContent.modelTurn`. The API key rides in the `key` query parameter, so
 * a blank key fails with [RealtimeException.Kind.AUTH] before the socket opens.
 */
internal object GeminiLiveProtocol {
    const val ENDPOINT = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val DEFAULT_VOICE = "Kore"

    /** The Live API speaks 24 kHz PCM out, like the Volc and OpenAI realtime protocols. */
    const val OUTPUT_RATE = 24_000
    const val MAX_FRAME_CHARS = 1024 * 1024
    // Live parts observed around 5.7 KB; the cap only rejects absurd frames, it is not a chunk size.
    const val MAX_AUDIO_BYTES = OUTPUT_RATE * 2 * 4 // Four seconds of audio in one part at most.

    /**
     * Sent right after the socket opens; only fields the Live API documents go in here.
     * [toolSpecs] are the desk tools in Volc/OpenAI shape ({type,function,name,description,parameters});
     * the Live API wants them as `setup.tools[].functionDeclarations` without the `type` wrapper.
     */
    fun setup(model: String, systemPrompt: String, voice: String, toolSpecs: List<JsonObject> = emptyList()): String = buildJsonObject {
        putJsonObject("setup") {
            put("model", "models/$model")
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                if (voice.isNotBlank()) putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") {
                        putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                    }
                }
            }
            if (toolSpecs.isNotEmpty()) putJsonArray("tools") {
                add(buildJsonObject {
                    putJsonArray("functionDeclarations") {
                        toolSpecs.forEach { spec -> add(declaration(spec)) }
                    }
                })
            }
            // Without these, serverContent.inputTranscription/outputTranscription never arrive and
            // the call UI has no captions. Empty objects = defaults (auto language detection).
            putJsonObject("inputAudioTranscription") { }
            putJsonObject("outputAudioTranscription") { }
            if (systemPrompt.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", systemPrompt) }) }
            }
        }
    }.toString()

    fun tools(phoneCall: Boolean, languageTag: String?): List<JsonObject> =
        if (phoneCall) VolcRealtimeProtocol.phoneCallTools(languageTag).map { it as JsonObject } else DeskTools.specs(DeskToolSet.User)

    /**
     * Volc-shaped spec ({type,function,name,description,parameters}) to a Live API
     * FunctionDeclaration. The `type` wrapper goes away and the strict parameters Schema only keeps
     * keys it knows — the server 1007-closes the socket on unknown ones (additionalProperties).
     */
    private fun declaration(spec: JsonObject): JsonObject = buildJsonObject {
        spec.forEach { (key, value) ->
            when {
                key == "type" -> Unit
                key == "parameters" -> (value as? JsonObject)?.let { params ->
                    putJsonObject("parameters") {
                        params.forEach { (pkey, pvalue) ->
                            if (pkey in PARAMETER_KEYS) put(pkey, pvalue)
                        }
                    }
                }
                else -> put(key, value)
            }
        }
    }

    private val PARAMETER_KEYS = setOf(
        "type", "properties", "required", "description", "items", "enum", "format",
    )

    /** Typed words into the live session; the model answers them like it would spoken words. */
    fun userText(text: String): String = buildJsonObject {
        putJsonObject("realtimeInput") { put("text", text) }
    }.toString()

    /** Mic audio as a base64 blob; the live API rejects raw binary WS frames from the client. */
    fun userAudio(pcm: ByteArray, byteCount: Int): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("audio") {
                put("mimeType", "audio/pcm;rate=16000")
                put("data", Base64.getEncoder().encodeToString(pcm.copyOf(byteCount)))
            }
        }
    }.toString()

    // https://ai.google.dev/gemini-api/docs/live-guide#send-video
    fun userVideo(jpeg: ByteArray): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("video") {
                put("mimeType", "image/jpeg")
                put("data", Base64.getEncoder().encodeToString(jpeg))
            }
        }
    }.toString()

    fun parse(text: String): JsonObject? {
        if (text.length > MAX_FRAME_CHARS) return null
        return try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** One `functionCall` part ({id?, name, args}); null when the part carries no usable call. */
    fun functionCall(part: JsonObject?): JsonObject? =
        (part?.get("functionCall") as? JsonObject)?.takeIf { it.string("name") != null }

    /** Reads the ids from a server `toolCallCancellation` frame. */
    fun toolCallCancellation(frame: JsonObject): List<String>? {
        val cancellation = frame["toolCallCancellation"] as? JsonObject ?: return null
        val ids = cancellation["ids"] as? JsonArray ?: return emptyList()
        return ids.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
    }

    /** The client's half of a tool call: {toolResponse:{functionResponses:[{id?,name,response}]}}. */
    fun toolResponse(callId: String, name: String, result: JsonObject): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                add(buildJsonObject {
                    put("id", callId)
                    put("name", name)
                    put("response", result)
                })
            }
        }
    }.toString()

    /** One `inlineData` part: decoded PCM when it is audio, null for anything else. */
    fun audio(inline: JsonObject): ByteArray? {
        if (!inline.string("mimeType").orEmpty().startsWith("audio/pcm")) return null
        val data = inline.string("data") ?: return null
        if (data.length > (MAX_AUDIO_BYTES + 2) / 3 * 4) return null
        return try {
            Base64.getDecoder().decode(data).takeIf { it.size in 1..MAX_AUDIO_BYTES && it.size % 2 == 0 }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Opens one BidiGenerateContent session and never retries it automatically. */
class GeminiLiveRealtimeClient internal constructor(
    http: OkHttpClient,
    private val connectTimeoutMs: Long = 10_000,
) : CallRealtimeProvider {
    constructor() : this(RealtimeSocketSession.defaultHttp)

    private val client = RealtimeSocketSession.client(http)

    override fun capabilities(profile: CallVoiceProfile): RealtimeCapabilities = GeminiLiveSession.CAPABILITIES

    // The tools ride the setup frame as function declarations: a carrier phone call gets the keypad and
    // phone desk tools, an in-app call the user's desk tools, the same split as the other realtime paths.
    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: RealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
        languageTag: String?,
        desk: DeskPersona?,
    ): CallRealtimeSession {
        val apiKey = credentials.apiKey
        if (apiKey.isBlank()) throw RealtimeException(RealtimeException.Kind.AUTH)
        val rawEndpoint = profile.endpoint.trim().ifBlank { GeminiLiveProtocol.ENDPOINT }
        // OkHttp's HttpUrl parses http/https only; its WebSocket client upgrades an https URL to
        // wss internally (verified: HttpUrl.parse("wss://…") is null, https gives a 101 switch).
        val endpoint = when {
            rawEndpoint.startsWith("wss://") -> "https://" + rawEndpoint.removePrefix("wss://")
            rawEndpoint.startsWith("ws://") -> "http://" + rawEndpoint.removePrefix("ws://")
            else -> rawEndpoint
        }
        val url = (endpoint.toHttpUrlOrNull() ?: throw RealtimeException(RealtimeException.Kind.PROVIDER))
            .newBuilder().addQueryParameter("key", apiKey).build()
        // 应用内通话:模型当前台,前台说明在前,开场时的任务板(若有)接在后面。
        val prompt = if (desk == null) systemPrompt else listOf(
            DeskPrompt.user(spoken = true, persona = desk, toolIndex = DeskToolIndex.text),
            systemPrompt,
        ).filter { it.isNotBlank() }.joinToString("\n\n")
        val session = GeminiLiveSession(profile.model, profile.speaker, prompt,
            GeminiLiveProtocol.tools(enablePhoneDtmf, languageTag))
        return RealtimeSocketSession.open(client, Request.Builder().url(url).build(), session, connectTimeoutMs)
    }
}

/**
 * One live session. Mic PCM goes up as base64 `realtimeInput.audio` frames; everything the server
 * says arrives as JSON (often framed as binary WebSocket messages): `setupComplete` readies the
 * session, `serverContent` carries the model turn (audio, transcripts, interruption and turn
 * completion), and an `error` frame or a bad close fails the session.
 */
internal class GeminiLiveSession(
    private val model: String,
    private val speaker: String,
    private val systemPrompt: String,
    private val tools: List<JsonObject>,
) : RealtimeSocketSession(RULES) {
    override val capabilities get() = CAPABILITIES
    @Volatile private var muted = false
    private val userTurn = GeminiLiveUserTurn(::publish)
    private var audioActive = false
    /** Outstanding tool calls: call id to tool name, so [sendToolResult] can name the response. */
    private val pendingToolCalls = mutableMapOf<String, String>()
    private val cancelledToolCalls = mutableSetOf<String>()
    private var toolCallCounter = 0
    /** 合成的 callId 的前缀,每次连接一个新值:通话重试会新建会话,而安全闸按 callId 认重放、跨重试不重置(同 CascadeVoiceSession 的 sessionTag)。 */
    private val callIdTag = java.util.UUID.randomUUID().toString().takeWhole(8)
    /** 发出去、还没等到回话的提示,按先后排:协议不给文字输入编号,只能按顺序认哪一轮是它的回话。 */
    private class PendingCue(val ended: (spoken: Boolean) -> Unit, tail: Boolean) {
        /** 发出去时模型正在出声:文字输入不打断它,先等这一轮收尾,之后开口的才是对提示的回话。 */
        var tail = tail
        /** 对它的回话已经开口。 */
        var answering = false
    }
    private val cues = ArrayDeque<PendingCue>()

    override fun onOpened() {
        send(GeminiLiveProtocol.setup(model, systemPrompt, speaker, tools))
    }

    // Verified against the live API: the server frames every JSON message as a BINARY frame.
    override fun onBinary(bytes: ByteString) = onText(bytes.utf8())

    /**
     * Accepts raw 16 kHz mono PCM16 LE. Verified against the live API: raw binary WS frames are
     * rejected ("Invalid JSON payload"), so each chunk rides as a base64 `realtimeInput.audio`
     * blob inside a JSON frame.
     */
    @Synchronized override fun sendPcm16(bytes: ByteArray, byteCount: Int): Boolean {
        if (phase != Phase.ACTIVE || byteCount !in 2..VolcRealtimeProtocol.MAX_INPUT_BYTES ||
            byteCount > bytes.size || byteCount % 2 != 0) return false
        if (muted) return true // Drop frames while muted; keep the caller's cadence.
        return send(GeminiLiveProtocol.userAudio(bytes, byteCount))
    }

    @Synchronized override fun sendCameraFrame(jpeg: ByteArray): Boolean {
        if (phase != Phase.ACTIVE || muted || jpeg.isEmpty() || jpeg.size > CAMERA_FRAME_BYTES) return false
        return tryVideo(GeminiLiveProtocol.userVideo(jpeg))
    }

    /**
     * The Live API has no read-aloud channel: the greeting, the farewell and typed words all go in
     * as live text and the model answers them in its own voice.
     */
    @Synchronized override fun sendGreeting(text: String): Boolean = sendText(text)

    @Synchronized override fun sendUserText(text: String): Boolean = sendText(text)

    /**
     * 交给模型的提示走和打字同一条路:文字输入不打断模型正在说的话,模型读了用自己的话接着说。没有照念的通道,
     * 所以 [sendNotice] 仍返回 false。协议不给文字输入编号,回话按先后认:发出去之后(模型手上这句收尾之后)先开口、
     * 再说完的那一轮算说完。
     */
    @Synchronized override fun sendCue(text: String, ended: (spoken: Boolean) -> Unit): Boolean {
        if (!sendText(text)) return false
        cues.addLast(PendingCue(ended, tail = audioActive))
        return true
    }

    private fun sendText(text: String): Boolean {
        if (phase != Phase.ACTIVE || text.isBlank() || text.length > MAX_TEXT_CHARS) return false
        userTurn.onTyped()
        return send(GeminiLiveProtocol.userText(text))
    }

    @Synchronized override fun setMuted(muted: Boolean): Boolean {
        if (phase != Phase.ACTIVE) return false
        this.muted = muted
        return true
    }

    /** The protocol has no goodbye frame: cancel the socket and settle the session. */
    @Synchronized override fun close() = hangUp()

    override fun onText(text: String) {
        val frame = GeminiLiveProtocol.parse(text) ?: return // Unparsable text is ignored, not fatal.
        if (phase != Phase.ACTIVE) {
            when {
                frame.containsKey("setupComplete") -> activate()
                frame["error"] != null -> abort(errorOf(frame))
            }
            return
        }
        val error = frame["error"] as? JsonObject
        if (error != null) {
            abort(errorOf(frame))
            return
        }
        GeminiLiveProtocol.toolCallCancellation(frame)?.let { handleToolCallCancellation(it); return }
        // Function calls can arrive as their own top-level frame too, not only inside modelTurn.
        (frame["toolCall"] as? JsonObject)?.let { handleToolCallFrame(it); return }
        val content = frame["serverContent"] as? JsonObject ?: return
        handleServerContent(content)
    }

    /** {functionCalls:[{id?,name,args},…]} — one event per call. */
    private fun handleToolCallFrame(toolCall: JsonObject) {
        ((toolCall["functionCalls"] as? JsonArray).orEmpty()).forEach { element ->
            emitFunctionCall(element as? JsonObject)
        }
    }

    /** Drops cancelled calls before their execution side can send a stale response. */
    private fun handleToolCallCancellation(callIds: List<String>) {
        val cancelled = callIds.toCollection(LinkedHashSet())
        cancelledToolCalls += cancelled
        cancelled.forEach { pendingToolCalls.remove(it) }
        if (cancelled.isNotEmpty()) publish(RealtimeEvent.ToolCallCancellation(cancelled))
    }

    /** Registers one model tool call and publishes it; the id rides back with the response. */
    private fun emitFunctionCall(call: JsonObject?) {
        val name = call?.string("name") ?: return
        userTurn.onToolCall()
        val id = call.string("id") ?: "gemini-$callIdTag-%d".format(++toolCallCounter)
        pendingToolCalls[id] = name
        publish(RealtimeEvent.FunctionCall(id, name, (call["args"] as? JsonObject) ?: JsonObject(emptyMap())))
    }

    /** One tool result per call id, in the Live API's toolResponse shape. */
    @Synchronized override fun sendToolResult(callId: String, result: JsonObject): Boolean {
        if (callId in cancelledToolCalls) return false
        val name = pendingToolCalls[callId] ?: return false
        if (result.toString().length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        pendingToolCalls.remove(callId)
        return send(GeminiLiveProtocol.toolResponse(callId, name, result))
    }

    @Synchronized override fun isToolCallCancelled(callId: String): Boolean = callId in cancelledToolCalls

    private fun handleServerContent(content: JsonObject) {
        // Transcripts ride inside objects: interimInputTranscription updates while the user talks,
        // inputTranscription finalizes each spoken chunk, outputTranscription mirrors the model.
        // They go first: a frame may carry the user's words together with the reply to them.
        transcriptOf(content, "interimInputTranscription")?.let(userTurn::onInterim)
        transcriptOf(content, "inputTranscription")?.let(userTurn::onChunk)
        // modelTurn audio: base64 PCM16 at 24 kHz; the first chunk of a turn opens the audio lane.
        val parts = ((content["modelTurn"] as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
        for (element in parts) {
            val part = element as? JsonObject ?: continue
            (part["inlineData"] as? JsonObject)?.let { inline ->
                val pcm = GeminiLiveProtocol.audio(inline) ?: return@let
                userTurn.onModelOutput()
                onModelSpeech()
                if (!audioActive) {
                    audioActive = true
                    publish(RealtimeEvent.AssistantAudioStarted)
                }
                publish(RealtimeEvent.Audio(pcm))
            }
            GeminiLiveProtocol.functionCall(part)?.let { emitFunctionCall(it) }
        }
        transcriptOf(content, "outputTranscription")?.takeIf { it.isNotEmpty() }?.let {
            userTurn.onModelOutput()
            onModelSpeech()
            publish(RealtimeEvent.AssistantTranscript(it))
        }
        if ((content["interrupted"] as? JsonPrimitive)?.booleanOrNull == true) {
            audioActive = false
            publish(RealtimeEvent.AssistantInterrupted)
            userTurn.onInterrupted()
            onReplyCut()
        }
        if ((content["turnComplete"] as? JsonPrimitive)?.booleanOrNull == true) {
            userTurn.onTurnComplete()
            publish(RealtimeEvent.AssistantTextEnded)
            if (audioActive) {
                audioActive = false
                publish(RealtimeEvent.AssistantAudioEnded)
            }
            onTurnEnded()
        }
    }

    /** 模型出声了:已经在等回话的提示,这一轮就是它的回话。 */
    private fun onModelSpeech() {
        cues.forEach { if (!it.tail) it.answering = true }
    }

    /** 这一轮收尾了:在回话中的提示算说完;只是等着模型手上那句收尾的,现在等到了。 */
    private fun onTurnEnded() {
        cues.toList().forEach { if (it.answering) finishCue(it, true) else it.tail = false }
    }

    /** 用户插话:正在回的提示算没说完;等着上一轮收尾的现在等到了(随后那次 turnComplete 不再结算它)。 */
    private fun onReplyCut() {
        cues.toList().forEach { if (it.answering) finishCue(it, false) else it.tail = false }
    }

    /** 会话结束:还没等到回话的提示都算没说出去。 */
    override fun onEnded() {
        while (cues.isNotEmpty()) finishCue(cues.first(), false)
    }

    private fun finishCue(cue: PendingCue, spoken: Boolean) {
        if (!cues.remove(cue)) return
        cue.ended(spoken)
    }

    /** Reads `{text: ...}` off a nested transcription object; null when absent or not text. */
    private fun transcriptOf(content: JsonObject, key: String): String? =
        (content[key] as? JsonObject)?.string("text")

    private fun errorOf(frame: JsonObject): RealtimeException {
        val code = VolcRealtimeProtocol.errorCode(frame)
        val kind = when (code) {
            401L, 403L -> RealtimeException.Kind.AUTH
            429L -> RealtimeException.Kind.RATE_LIMITED
            else -> RealtimeException.Kind.PROVIDER
        }
        return RealtimeException(kind, code)
    }

    internal companion object {
        /** 能交给模型的文字只有一种:当成用户说的话,模型听了用自己的话回,提示([sendCue])走的就是它;没有照念、没有背景输入。 */
        val CAPABILITIES = RealtimeCapabilities(cue = true, camera = true)

        /**
         * 这条协议在连接骨架上的做法(抽骨架前就是这样,原样保留):没有告别过程,close() 直接断线,看门狗用不上;
         * 握手时对端按 1000 关闭当正常结束;对端先关时只回关闭帧、照常收发到 socket 真关上;
         * 上层收得慢时缓冲里的事件照常交完;不限制收集者个数。
         */
        val RULES = RealtimeSocketRules(
            closeTimeoutMs = 3_000,
            closeDuringHandshakeFails = false,
            peerCloseStartsEnding = false,
            dropBufferedOnBackpressure = false,
            singleCollector = false,
        )

        private const val MAX_TEXT_CHARS = 1024
    }
}

/**
 * The user's side of one Live turn. The API has no "user started / finished speaking" events and sends the
 * transcript in chunks with no ordering guarantee against the reply, so both are derived here: the first chunk
 * opens the turn, and the first model output or tool call closes it with everything heard so far, because a tool
 * call is only allowed against the current turn's final transcript.
 */
internal class GeminiLiveUserTurn(private val publish: (RealtimeEvent) -> Unit) {
    private val heard = StringBuilder()
    private var open = false
    private var closed = false
    private var awaitingWords = false
    private var replying = false
    /** Typed words drive this turn; nothing spoken needs to back its tool calls. */
    private var typed = false
    /** Typed while the model was still replying: they drive the next turn. */
    private var typedNext = false
    private var interrupted = false

    fun onTyped() { if (replying) typedNext = true else typed = true }

    /** Words still being recognized: shown, never kept. */
    fun onInterim(text: String) {
        if (text.isBlank() || closed) return
        begin()
        publish(RealtimeEvent.UserTranscript((heard.toString() + text).takeWhole(MAX_CHARS), isFinal = false))
    }

    /** One recognized piece of the sentence; the pieces add up to the whole. */
    fun onChunk(text: String) {
        if (text.isEmpty()) return
        heard.append(text.takeWhole(MAX_CHARS - heard.length))
        if (closed || heard.isBlank()) return
        begin()
        if (awaitingWords) close()
        else publish(RealtimeEvent.UserTranscript(heard.toString(), isFinal = false))
    }

    fun onModelOutput() {
        replying = true
        if (closed) return
        if (heard.isNotBlank()) { close(); return }
        // A reply to typed words has no spoken ones to wait for; whatever is heard now cuts in on it.
        if (typed) { closed = true; return }
        // The words are late: take them when they come, without announcing a speaker over the reply.
        open = true
        awaitingWords = true
    }

    /** The call may outrun the words behind it: open the turn so the call waits for them. */
    fun onToolCall() {
        if (closed || typed) return
        if (heard.isNotBlank()) { close(); return }
        begin()
        awaitingWords = true
    }

    /** The user cut in. Pieces that arrived after the last turn closed already belong to the new one. */
    fun onInterrupted() {
        interrupted = true
        val carried = if (closed) heard.toString() else ""
        reset()
        if (typed) return
        begin()
        if (carried.isNotBlank()) onChunk(carried)
    }

    fun onTurnComplete() {
        // This ends the reply that was cut off; the user's new turn is still running.
        if (interrupted) { interrupted = false; return }
        // Late or unanswered words are history: the turn they belong to is over.
        if (heard.isNotBlank()) publish(RealtimeEvent.UserTranscript(heard.toString(), isFinal = true, isCurrentTurn = false))
        reset()
    }

    private fun begin() {
        if (open) return
        open = true
        publish(RealtimeEvent.UserSpeaking)
    }

    private fun close() {
        if (closed) return
        closed = true
        awaitingWords = false
        val text = heard.toString()
        heard.setLength(0)
        publish(RealtimeEvent.UserSpeechEnded)
        publish(RealtimeEvent.UserTranscript(text, isFinal = true))
    }

    private fun reset() {
        heard.setLength(0)
        open = false
        closed = false
        awaitingWords = false
        replying = false
        typed = typedNext
        typedNext = false
    }

    private companion object {
        const val MAX_CHARS = 16_384
    }
}

/** Routes a Gemini Live catalog model to [GeminiLiveRealtimeClient]; the account key rides in the URL. */
class GeminiLiveRealtimeAdapter(
    private val delegate: CallRealtimeProvider = GeminiLiveRealtimeClient(),
) : RealtimeAdapter {
    override val protocol = RealtimeProtocol.GeminiLive
    override val provider get() = delegate
    override fun create(model: ResolvedVoiceModel): CallRealtimeProvider =
        ConfiguredRealtimeProvider(model, model.realtimeBinding(protocol), delegate)
}
