package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.RealtimeProtocol
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

/**
 * 实时对话事件协议的一种方言:握手请求怎么建、每种帧怎么编码、收到的帧里哪些说法是这一家独有的。
 * [RealtimeDialogueSession] 管轮次、回复归属、汇报和工具批次,只问这里,不看连的是哪一家;
 * 一条会话一个实例(方言可以带自己的状态,比如重采样器)。
 *
 * 编码函数里的 [eventId] 是会话的帧编号(每取一次加一):只有真要写进帧里的方言才取,编号的走法因此各家不同。
 */
internal interface RealtimeDialect {
    val capabilities: RealtimeCapabilities

    // ---- 限额与播放

    /** 一帧文字最多多少字符,超了当坏帧。 */
    val maxFrameChars: Int
    /** 一帧里的声音解码后最多多少字节,超了当坏帧。 */
    val maxAudioBytes: Int
    /** 待播声音的上限(见 [CallRealtimeSession.playbackBufferBytes])。 */
    val playbackBufferBytes: Int
    /** 服务端生成得比播放快:用户插话时要告诉它实际播到了哪([truncate])。 */
    val truncatesPlayback: Boolean

    // ---- 编码;返回 null 表示这一家不发这种帧

    /** socket 一打开就发的建会话帧。 */
    fun hello(eventId: () -> String): String?
    /** 收到 session.created 以后的配置帧;null 表示不用再配,会话直接可用。 */
    fun configure(eventId: () -> String): String?
    /** 送上去的声音要不要先换采样率;null 表示原样送,空数组表示这一小段还凑不出一个样本、先不发。 */
    fun resample(bytes: ByteArray, byteCount: Int): ByteArray?
    fun audio(eventId: String, bytes: ByteArray, byteCount: Int): String
    /** 原样念一句(开场白)。 */
    fun speak(text: String, eventId: () -> String): String
    /** 原样念一句汇报,[noticeId] 用来认出之后哪一段回复是它。 */
    fun notice(noticeId: String, text: String): String
    /** 交给模型一条提示、请它接着说的几帧;只在 [capabilities] 声明 cue 时调用。 */
    fun cue(noticeId: String, text: String): List<String>
    /** 只当背景的一条提示;只在 [capabilities] 声明 context 时调用。 */
    fun context(text: String): String
    /** 静音/取消静音;null 表示服务端不用知道,本地不送声音就行。 */
    fun mute(muted: Boolean, eventId: () -> String): String?
    /** 挂断前有没有告别帧:有就先发、等服务端确认会话结束再关 socket;没有就直接关 socket。 */
    val saysFarewell: Boolean
    /** 只在 [saysFarewell] 时调用。 */
    fun farewell(eventId: String): String
    /** 只在 [truncatesPlayback] 时调用。 */
    fun truncate(itemId: String, contentIndex: Int, playedMs: Int): String
    /** 一批工具结果的帧,按顺序发;[continueReply] 为 false 时(那段回复已经作废)不请模型接着说。 */
    fun toolResults(results: List<Pair<String, JsonObject>>, continueReply: Boolean, eventId: () -> String): List<String>

    // ---- 解码

    /** 把这一家自己的事件名换成会话认的那一套([VolcRealtimeProtocol] 里的常量)。 */
    fun eventType(wireType: String?): String?
    /** error 帧对应的失败;null 表示这个错误可以不理。 */
    fun error(frame: JsonObject): RealtimeException?
    /** 这一家独有的帧:解出来以后通过 [session] 告诉会话;每一帧都会先经过这里。 */
    fun decode(type: String?, frame: JsonObject, responseId: String?, session: RealtimeReplySignals)
    /** 一帧声音对应的事件(过长的拆开);null 表示这一帧不合规。 */
    fun audioEvents(frame: JsonObject, pcm: ByteArray): List<RealtimeEvent.Audio>?

    /**
     * 开始说话的通知常常不带编号,之后带编号的「已提交」或「转写开始」说的是同一轮:
     * true 时给正在进行的匿名轮补上编号,不当成新的一轮。
     */
    val namesTurnLate: Boolean
    /** 转写过程中的增量是不是整句的最新快照(可以直接显示);false 表示只有最后的 completed 才有可用的文字。 */
    val transcriptDeltasAreSnapshots: Boolean
    /** 每段回复的声音开始前有没有单独的「开始」事件;有的话,被打断以后要等到下一个「开始」才重新收声音。 */
    val announcesAudioStart: Boolean
    /** 声音播完的事件是不是就代表这段回复说完了;false 表示回复结束另有事件(经 [decode] 报告)。 */
    val audioDoneEndsReply: Boolean

    /** 一种方言的入口:连接前就能问的能力,和建连接、建实例的办法。 */
    interface Family {
        val capabilities: RealtimeCapabilities
        fun dialect(config: RealtimeSessionConfig): RealtimeDialect
        /** 握手请求和配好的方言;地址或凭据不合规在这里抛。 */
        fun open(endpoint: String, credentials: RealtimeCredentials, config: RealtimeSessionConfig): Opening
    }

    /** [minConnectTimeoutMs]:这条连接至少要等这么久才算超时(要现加载模型的自建服务)。 */
    class Opening(val request: Request, val dialect: RealtimeDialect, val minConnectTimeoutMs: Long = 0)

    companion object {
        /** 协议到方言只在这里对一次;没有专门方言的协议按默认的对话协议走。 */
        fun family(protocol: RealtimeProtocol): Family = when (protocol) {
            RealtimeProtocol.OpenAiRealtime -> OpenAiRealtimeDialect
            else -> VolcDuplexDialect
        }
    }
}

/** 方言从自己独有的帧里解出来的、关于「哪段回复怎么样了」的消息。 */
internal interface RealtimeReplySignals {
    /** 服务端把一段回复和之前交出去的一条汇报对上了。 */
    fun replyBound(noticeId: String?, responseId: String?)
    fun replyStarted(responseId: String?)
    /** 一段回复结束:[completed] 为 false 是被取消或没生成完。 */
    fun replyEnded(responseId: String?, completed: Boolean)
    fun replyCancelled(responseId: String?)
    /** 模型要调工具;[batch] 是 `{"items":[{call_id,name,arguments},…]}`。 */
    fun functionCalls(batch: JsonObject, responseId: String?)
    fun failed(error: RealtimeException)
}
