package com.wangzan101.mika.calls

import com.wangzan101.mika.core.frontdesk.DeskPersona
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

internal const val CAMERA_FRAME_BYTES = 16 * 1024

interface CallRealtimeSession : AutoCloseable {
    val events: Flow<RealtimeEvent>
    /** 这条会话能做什么;调用方读它,不按协议名再判一遍。 */
    val capabilities: RealtimeCapabilities get() = RealtimeCapabilities()
    val playbackTruncation: CallPlaybackTruncation? get() = null
    val inputSampleRate: Int get() = RealtimeAudioFormat.INPUT_SAMPLE_RATE
    val outputSampleRate: Int get() = RealtimeAudioFormat.OUTPUT_SAMPLE_RATE
    /** 待播音频上限;按实时生成的协议 20 秒够用,生成得比实时快的要放宽。 */
    val playbackBufferBytes: Int get() = CallPlaybackQueue.MAX_PENDING_BYTES
    val inputChunkBytes: Int get() = RealtimeAudioFormat.INPUT_CHUNK_BYTES
    fun sendPcm16(bytes: ByteArray, byteCount: Int = bytes.size): Boolean
    fun sendGreeting(text: String): Boolean
    fun sendCameraFrame(jpeg: ByteArray): Boolean = false
    fun setMuted(muted: Boolean): Boolean
    fun sendToolResult(callId: String, result: JsonObject): Boolean = false
    /** True when the provider has explicitly cancelled this call and a result must be dropped. */
    fun isToolCallCancelled(callId: String): Boolean = false
    /**
     * 后台任务来了消息:等手上这句说完、用户也没在说话时再说,不打断;说不了返回 false(调用方改走别的路)。
     * 收下的消息最后一定回一次 [ended]:说完了为 true;被插话打断、或没轮到说通话就断了为 false。
     */
    fun sendNotice(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false
    /**
     * 交给模型的一条提示(不是对方说的话,也不原样念):模型读了以后用自己的话接着说。排队、[ended] 的约定同 [sendNotice]。
     * 协议没有能让模型接着回话的文字输入时([RealtimeCapabilities.cue] 为 false)返回 false,调用方改走别的路。
     */
    fun sendCue(text: String, ended: (spoken: Boolean) -> Unit = {}): Boolean = false

    /** 只给模型当背景的一条提示:加进上下文,不让它为此开口;协议没有这种输入时([RealtimeCapabilities.context] 为 false)返回 false。 */
    fun sendContext(text: String): Boolean = false

    /** 会话要不要播放端回报真实播放进度([playbackPending]);按实时生成、不自己估播放进度的协议不要。 */
    val tracksPlayback: Boolean get() = false

    /** 播放端回报:最近一次清空之后送出的声音,还有 [ms] 毫秒没真正播出去(排在桥接队列、管道或播放轨里)。 */
    fun playbackPending(ms: Long) {}

    /** 接下来要说的这句话可以先准备(先合成好,说的时候不再等);协议自己生成声音的什么也不做。 */
    fun prepareSpeech(text: String) {}

    /** 用户打字说的话,当成一句话来回;不支持返回 false。 */
    fun sendUserText(text: String): Boolean = false
    override fun close()

    /** [close] 之后等连接真的收完尾(对端确认,或等不到被掐断);没有收尾过程的会话立刻返回。 */
    suspend fun awaitClosed() {}
}

interface CallRealtimeProvider {
    /** 用 [profile] 连出来的会话能做什么;连接前就要知道的(提示词按它写)从这里读,和连上以后会话自己声明的一致。 */
    fun capabilities(profile: CallVoiceProfile): RealtimeCapabilities = RealtimeCapabilities()

    /** Local validation only: invalid config must fail before an outgoing carrier call is placed. */
    fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean = false) {}

    suspend fun connect(
        profile: CallVoiceProfile,
        credentials: RealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean = false,
        /** 电话工具说明用的语言,跟 [systemPrompt] 同一种;null 按中文。 */
        languageTag: String? = null,
        /**
         * 应用内语音通话:模型当前台,带前台的用户工具,前台说明用这个人格;这时 [systemPrompt] 只放开场时的任务板。
         * null 是别的用途(运营商电话、交代任务、连接测试)。
         */
        desk: DeskPersona? = null,
    ): CallRealtimeSession
}

/** 实时对话事件协议(火山双工、OpenAI Realtime 及兼容服务)的连接实现:按档案里的协议选方言。 */
class ProfileRealtimeProvider : CallRealtimeProvider {
    private fun config(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean, languageTag: String? = null,
                       desk: DeskPersona? = null): RealtimeSessionConfig {
        return RealtimeSessionConfig(systemPrompt = systemPrompt, speaker = profile.speaker, model = profile.model, enablePhoneDtmf = enablePhoneDtmf,
            agentTools = desk != null, protocol = profile.protocol, deskPersona = desk ?: DeskPersona(), languageTag = languageTag)
    }

    override fun capabilities(profile: CallVoiceProfile): RealtimeCapabilities = RealtimeDialect.family(profile.protocol).capabilities

    override fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean) {
        config(profile, systemPrompt, enablePhoneDtmf)
    }

    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: RealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
        languageTag: String?,
        desk: DeskPersona?,
    ): CallRealtimeSession {
        return RealtimeDialogueClient(endpoint = profile.endpoint).connect(credentials, config(profile, systemPrompt, enablePhoneDtmf, languageTag, desk))
    }
}
