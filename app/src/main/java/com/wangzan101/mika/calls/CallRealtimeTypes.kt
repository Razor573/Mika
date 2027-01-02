package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.RealtimeProtocol
import com.wangzan101.mika.core.frontdesk.DeskPersona
import java.io.IOException
import kotlinx.serialization.json.JsonObject

/** 实时通话两头的声音格式:送上去 16 kHz、收下来 24 kHz,单声道 s16le;各会话不另说就按这个。 */
object RealtimeAudioFormat {
    const val INPUT_SAMPLE_RATE = 16_000
    const val OUTPUT_SAMPLE_RATE = 24_000
    const val INPUT_CHUNK_BYTES = 640 // 20 ms of 16 kHz mono s16le.
}

/**
 * 连一条实时会话用的凭据。只装值,不知道哪一家怎么用:只填 [apiKey] 的是一把钥匙的服务,
 * 否则是 [appId] + [accessKey] 一对;怎么放进握手请求由各家的协议实现决定。
 */
class RealtimeCredentials(
    apiKey: String = "", appId: String = "", accessKey: String = "",
    internal val headers: Map<String, String> = emptyMap(),
) {
    internal val apiKey = apiKey.trim()
    internal val appId = appId.trim()
    internal val accessKey = accessKey.trim()
    internal val usesApiKey = this.apiKey.isNotEmpty()

    val valid: Boolean get() = if (usesApiKey) isHeaderValue(apiKey) else isHeaderValue(appId) && isHeaderValue(accessKey)

    private fun isHeaderValue(value: String): Boolean = value.isNotEmpty() && value.length <= 1024 &&
        value.all { it in '!'..'~' }

    override fun toString(): String = "RealtimeCredentials(redacted)"
}

/** The error text intentionally excludes credentials, response bodies, and transcripts. */
class RealtimeException internal constructor(val kind: Kind, val code: Long? = null) :
    IOException("Realtime voice: ${kind.name.lowercase()}${code?.let { " ($it)" }.orEmpty()}") {
    enum class Kind { AUTH, MODEL_UNAVAILABLE, RATE_LIMITED, TIMEOUT, NETWORK, PROTOCOL, PROVIDER, BACKPRESSURE }
}

sealed interface RealtimeEvent {
    /** PCM s16le, mono, 24 kHz. */
    data class Audio(val pcm: ByteArray, val itemId: String? = null, val contentIndex: Int = 0) : RealtimeEvent
    data object UserSpeaking : RealtimeEvent
    data class UserTranscript(
        val text: String,
        val isFinal: Boolean,
        /** Only a complete, non-blank provider final can authorize call control. */
        val isCompleteFinal: Boolean = isFinal,
        /** A late identified final is history, never control of the current speaking turn. */
        val isCurrentTurn: Boolean = true,
        /** Earlier captured instructions have not received a final or failure yet. */
        val hasUnresolvedPriorTurn: Boolean = false,
    ) : RealtimeEvent
    data object UserSpeechEnded : RealtimeEvent
    /** Provider observations only; these do not start, stop, or retry a turn. */
    data object InputAudioCommitted : RealtimeEvent
    data object UserTranscriptionEmpty : RealtimeEvent
    data object UserTranscriptionFailed : RealtimeEvent
    /** An earlier item failed after a new turn began; it does not end the current turn. */
    data object PriorUserTranscriptionFailed : RealtimeEvent
    data object AssistantAudioStarted : RealtimeEvent
    data object AssistantAudioEnded : RealtimeEvent
    data object AssistantInterrupted : RealtimeEvent
    data class AssistantTranscript(val delta: String) : RealtimeEvent
    data object AssistantTextEnded : RealtimeEvent
    /** Only an enabled, validated tool call can reach the phone bridge. */
    data class FunctionCall(val callId: String, val name: String, val arguments: JsonObject) : RealtimeEvent
    /** The provider cancelled these calls before their results were accepted. */
    data class ToolCallCancellation(val callIds: Set<String>) : RealtimeEvent
    data class Failed(val error: RealtimeException) : RealtimeEvent
    data object Closed : RealtimeEvent
}

/**
 * 一种实时会话能做什么。连接前从 [CallRealtimeProvider.capabilities] 读(提示词要按它写),连上以后会话自己也带着;
 * 调用方读这里,不按协议名、厂商名再判一遍。没声明的一律当不能。
 */
data class RealtimeCapabilities(
    /** 能把一条提示交给模型、让它用自己的话接着说([CallRealtimeSession.sendCue])。 */
    val cue: Boolean = false,
    /** 能把一条只当背景的提示加进上下文、不让模型为此开口([CallRealtimeSession.sendContext])。 */
    val context: Boolean = false,
    /** 代码拼好的一句话能原样念出来([CallRealtimeSession.sendGreeting] 照念,不是模型听了以后自己回一句)。 */
    val verbatimSpeech: Boolean = false,
    /** 能在当前语音连接上接收用户主动分享的 JPEG 帧。 */
    val camera: Boolean = false,
)

/** 一条实时对话会话(事件协议那一类)的配置;默认值是通话的默认服务。 */
data class RealtimeSessionConfig(
    val systemPrompt: String = "",
    val speaker: String = VolcRealtimeProtocol.DEFAULT_SPEAKER,
    val model: String = VolcRealtimeProtocol.MODEL,
    /** Tools are enabled only for an owned carrier call, never a briefing or connection test. */
    val enablePhoneDtmf: Boolean = false,
    /** 应用内语音通话:模型当前台,带前台的用户工具(派单、补充、回答、取消),[systemPrompt] 只放开场时的任务板。 */
    val agentTools: Boolean = false,
    val protocol: RealtimeProtocol = RealtimeProtocol.VolcDuplex,
    /** [agentTools] 时前台说明用的人格(称呼和人格层),和聊天里的前台同一套。 */
    val deskPersona: DeskPersona = DeskPersona(),
    /** [enablePhoneDtmf] 时电话工具说明用的语言,跟通话提示同一种;null 按中文(见 [CallPolicy.isChineseLanguage])。 */
    val languageTag: String? = null,
) {
    init {
        require(systemPrompt.length <= MAX_PROMPT_CHARS) { "Realtime system prompt is too long" }
        require(speaker.isNotBlank() && speaker.length <= 128) { "Invalid realtime speaker" }
        require(model.isNotBlank() && model.length <= 128 && model.all { it.code in 33..126 }) { "Invalid realtime model" }
    }

    private companion object {
        const val MAX_PROMPT_CHARS = 16_384
    }
}
