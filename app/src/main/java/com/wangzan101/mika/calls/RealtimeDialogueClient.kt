package com.wangzan101.mika.calls

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.calls.VolcRealtimeProtocol.string
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** Opens one session and never retries it automatically. */
class RealtimeDialogueClient internal constructor(
    http: OkHttpClient,
    private val endpoint: String,
    private val connectTimeoutMs: Long = 10_000,
    private val closeTimeoutMs: Long = 3_000,
    private val noticeMatchTimeoutMs: Long = 15_000,
) {
    constructor(endpoint: String) : this(RealtimeSocketSession.defaultHttp, endpoint)

    private val client = RealtimeSocketSession.client(http)

    /** Returns after the session is created and, when the protocol configures it separately, the update is acknowledged. */
    suspend fun connect(
        credentials: RealtimeCredentials,
        config: RealtimeSessionConfig = RealtimeSessionConfig(),
    ): RealtimeDialogueSession {
        val opening = RealtimeDialect.family(config.protocol).open(endpoint, credentials, config)
        val session = RealtimeDialogueSession(config, opening.dialect, closeTimeoutMs, noticeMatchTimeoutMs)
        return RealtimeSocketSession.open(client, opening.request, session, maxOf(connectTimeoutMs, opening.minConnectTimeoutMs))
    }
}

/**
 * 实时对话事件协议的一条会话:谁在说话、哪段回复还算数、汇报念完没有、工具调用一批一批地回。
 * 连接骨架在 [RealtimeSocketSession],各家帧的写法和独有的事件在 [RealtimeDialect]。
 */
class RealtimeDialogueSession internal constructor(
    private val config: RealtimeSessionConfig,
    private val dialect: RealtimeDialect,
    closeTimeoutMs: Long,
    private val noticeMatchTimeoutMs: Long = 15_000,
) : RealtimeSocketSession(RealtimeSocketRules(
    closeTimeoutMs = closeTimeoutMs,
    closeDuringHandshakeFails = true,
    peerCloseStartsEnding = true,
    dropBufferedOnBackpressure = true,
    singleCollector = true,
)) {
    internal constructor(config: RealtimeSessionConfig, closeTimeoutMs: Long, noticeMatchTimeoutMs: Long = 15_000) :
        this(config, RealtimeDialect.family(config.protocol).dialect(config), closeTimeoutMs, noticeMatchTimeoutMs)

    /** 握手的第二步:会话建好了,配置帧发出去还没确认。 */
    private var configuring = false
    private var sequence = 0L
    override val capabilities get() = dialect.capabilities
    override val playbackTruncation = if (dialect.truncatesPlayback) CallPlaybackTruncation(::truncateAudio) else null
    override val playbackBufferBytes = dialect.playbackBufferBytes
    private var muted = false
    private class ToolBatch(val ids: List<String>)
    private class ToolCall(val batch: ToolBatch, val responseId: String?) {
        var result: JsonObject? = null
        var sent = false
    }
    // Never evict IDs: eviction would allow an old delivery to press the keys twice.
    private val toolCalls = LinkedHashMap<String, ToolCall>()
    private var currentUserItem: String? = null
    private var userText = StringBuilder()
    private var userTextTruncated = false
    private var userTurnActive = false
    /** An anonymous turn was displaced before its final; settled once the turn after it settles. */
    private var unresolvedAnonymousTurn = false
    private class UserItemState {
        val text = StringBuilder()
        var truncated = false
        var started = false
        var ended = false
        var finalEmitted = false
        /** A later turn already settled; this one no longer holds back authorization. */
        var superseded = false
        val pending get() = !ended && !superseded && (started || text.isNotBlank())
    }
    private val userItems = LinkedHashMap<String, UserItemState>()
    private var audioActive = false
    private var audioId: String? = null
    private val retiredResponseIds = LinkedHashSet<String>()
    private var lastResponseId: String? = null
    private var waitForAudioStart = false

    override fun deliverable(event: RealtimeEvent): Boolean = event !is RealtimeEvent.FunctionCall || canDeliverFunctionCall(event)

    override fun onDeliver(event: RealtimeEvent) { playbackTruncation?.observe(event) }

    override fun onOpened() {
        dialect.hello(::nextId)?.let(::send)
    }

    /** Accepts raw 16 kHz mono PCM16 LE in real time, preferably exactly 640 bytes per 20 ms. */
    @Synchronized override fun sendPcm16(bytes: ByteArray, byteCount: Int): Boolean {
        if (phase != Phase.ACTIVE || muted || byteCount !in 2..VolcRealtimeProtocol.MAX_INPUT_BYTES ||
            byteCount > bytes.size || byteCount % 2 != 0) return false
        val converted = dialect.resample(bytes, byteCount)
        if (converted != null && converted.isEmpty()) return true
        return send(dialect.audio(nextId(), converted ?: bytes, converted?.size ?: byteCount))
    }

    @Synchronized private fun truncateAudio(itemId: String, contentIndex: Int, playedMs: Int): Boolean =
        phase == Phase.ACTIVE && send(dialect.truncate(itemId, contentIndex, playedMs))

    /** Call after phone audio is ready; no greeting is sent by connect(). */
    @Synchronized override fun sendGreeting(text: String): Boolean {
        if (phase != Phase.ACTIVE || text.isBlank() || text.length > 1024) return false
        return send(dialect.speak(text, ::nextId))
    }

    /**
     * 前台的汇报:代码拼好的一句话原样念出(和开场白同一条路),排队由服务端管。
     * 交出去之后开播的那段回复播完才算说完;在那之前用户开口、回复被取消或通话断了,都算没说完。
     */
    @Synchronized override fun sendNotice(text: String, ended: (spoken: Boolean) -> Unit): Boolean {
        if (phase != Phase.ACTIVE || text.isBlank() || text.length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        val id = "mika_notice_${UUID.randomUUID()}"
        val sent = send(dialect.notice(id, text))
        if (sent) trackNotice(id, ended)
        return sent
    }

    /**
     * 给模型的提示,由它转述;说没说完和汇报一样跟踪。协议没有让模型接着回话的文字输入时
     * ([RealtimeCapabilities.cue] 为 false)返回 false,电话前台据此改让模型再请示去取回复。
     */
    @Synchronized override fun sendCue(text: String, ended: (spoken: Boolean) -> Unit): Boolean {
        if (!capabilities.cue || phase != Phase.ACTIVE || text.isBlank() || text.length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        val id = "mika_notice_${UUID.randomUUID()}"
        if (!dialect.cue(id, text).all(::send)) return false
        trackNotice(id, ended)
        return true
    }

    /** 只当背景的提示,不请模型开口;协议没有这种输入时([RealtimeCapabilities.context] 为 false)返回 false。 */
    @Synchronized override fun sendContext(text: String): Boolean {
        if (!capabilities.context || phase != Phase.ACTIVE || text.isBlank() || text.length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        return send(dialect.context(text))
    }

    /** 未确认播完的汇报;只认服务端明确关联的回复,不把下一段音频猜成自己的。 */
    private class PendingNotice(val id: String, val ended: (Boolean) -> Unit) {
        var responseId: String? = null
        var playing = false
        var timeout: Job? = null
        var lastProgressNanos = System.nanoTime()
    }
    private val notices = ArrayDeque<PendingNotice>()

    private fun trackNotice(id: String, ended: (Boolean) -> Unit) {
        val pending = PendingNotice(id, ended)
        notices.addLast(pending)
        // 可选关联字段缺失、或关联后一直不开播时,交回上层写回会话,不堵住后续汇报。
        pending.timeout = background.launch {
            while (true) {
                delay(noticeMatchTimeoutMs)
                synchronized(this@RealtimeDialogueSession) {
                    if (pending !in notices) return@launch
                    if ((System.nanoTime() - pending.lastProgressNanos) / 1_000_000 >= noticeMatchTimeoutMs) {
                        finishNotice(pending, false)
                        return@launch
                    }
                }
            }
        }
    }

    private fun bindNotice(requestId: String?, responseId: String?) {
        if (requestId == null || responseId == null) return
        val pending = notices.firstOrNull { it.id == requestId } ?: return
        if (pending.responseId != null && pending.responseId != responseId) return
        pending.responseId = responseId
        if (audioActive && audioId == responseId) noticeAudioStarted(responseId)
    }

    private fun noticeAudioStarted(responseId: String?) {
        if (responseId == null) return
        notices.firstOrNull { it.responseId == responseId }?.let {
            it.playing = true
            it.lastProgressNanos = System.nanoTime()
        }
    }

    private fun noticeResponseDone(responseId: String?, completed: Boolean) {
        if (responseId == null) return
        val pending = notices.firstOrNull { it.responseId == responseId } ?: return
        finishNotice(pending, completed && pending.playing)
    }

    private fun finishNotice(pending: PendingNotice, spoken: Boolean) {
        if (!notices.remove(pending)) return
        pending.timeout?.cancel()
        pending.ended(spoken)
    }

    /** 用户开口、回复被取消、通话断了:交出去的汇报都算没说完。 */
    private fun cutNotices() {
        while (notices.isNotEmpty()) finishNotice(notices.first(), false)
    }

    @Synchronized override fun setMuted(muted: Boolean): Boolean {
        if (phase != Phase.ACTIVE) return false
        if (this.muted == muted) return true
        return (dialect.mute(muted, ::nextId)?.let(::send) ?: true).also { if (it) this.muted = muted }
    }

    /** Once per call ID. A provider batch is returned together after all its tools finish. */
    @Synchronized override fun sendToolResult(callId: String, result: JsonObject): Boolean {
        if (phase != Phase.ACTIVE || !(config.enablePhoneDtmf || config.agentTools) ||
            result.toString().length > VolcRealtimeProtocol.MAX_TOOL_RESULT_CHARS) return false
        val call = toolCalls[callId] ?: return false
        if (call.result != null || call.sent) return false
        call.result = result
        return flushToolBatch(call.batch)
    }

    /**
     * Stops local media immediately. A protocol with a farewell frame sends it and waits briefly for
     * session.closed before closing the socket; one without goes straight to the socket close.
     */
    @Synchronized override fun close() {
        if (phase == Phase.ENDED) return
        stopDelivering()
        // 没有告别帧的协议在任何阶段都直接关 socket(重复 close() 也一样)。
        if (!dialect.saysFarewell) { closeSocket(); return }
        when (phase) {
            Phase.ACTIVE, Phase.HANDSHAKING -> sayFarewell { dialect.farewell(nextId()) }
            Phase.CONNECTING -> hangUp()
            Phase.ENDING_SESSION, Phase.ENDING_SOCKET, Phase.ENDED -> Unit
        }
    }

    override fun onText(text: String) {
        if (phase == Phase.ENDING_SOCKET) return
        val frame = VolcRealtimeProtocol.parse(text, dialect.maxFrameChars)
        if (frame == null) { invalidFrame(); return }
        val type = dialect.eventType(frame.string("type"))
        when (type) {
            VolcRealtimeProtocol.SESSION_CREATED -> if (phase == Phase.HANDSHAKING && !configuring) {
                val configure = dialect.configure(::nextId)
                if (configure != null) {
                    configuring = true
                    send(configure)
                } else {
                    activate()
                }
            }
            VolcRealtimeProtocol.SESSION_UPDATED -> if (phase == Phase.HANDSHAKING && configuring) {
                // Only one update is outstanding. event_id may identify the server event itself.
                activate()
            }
            VolcRealtimeProtocol.SESSION_CLOSED -> {
                if (phase == Phase.HANDSHAKING) {
                    abort(RealtimeException(RealtimeException.Kind.PROVIDER))
                } else {
                    closeSocket()
                }
            }
            VolcRealtimeProtocol.ERROR -> abort(dialect.error(frame) ?: return)
        }
        if (phase != Phase.ACTIVE) return
        val responseId = frame.string("response_id")?.takeIf { it.isNotBlank() }
        dialect.decode(type, frame, responseId, replySignals)
        if (phase != Phase.ACTIVE) return
        when (type) {
            VolcRealtimeProtocol.INPUT_AUDIO_COMMITTED -> {
                // LocalAI sends speech_started without item_id; the committed item names that same turn.
                val itemId = frame.string("item_id")?.takeIf { it.isNotBlank() }
                if (dialect.namesTurnLate && itemId != null && itemId !in userItems && currentUserItem == null && userTurnActive) {
                    val item = userItem(itemId)
                    item.started = true
                    item.text.append(userText)
                    item.truncated = userTextTruncated
                    currentUserItem = itemId
                    userText = item.text
                }
                publish(RealtimeEvent.InputAudioCommitted)
            }
            VolcRealtimeProtocol.USER_STARTED -> {
                val itemId = frame.string("item_id")?.takeIf { it.isNotBlank() }
                val item = itemId?.let(::userItem)
                if (item?.ended == true || item?.started == true) return
                item?.started = true
                if (currentUserItem == null && userTurnActive) {
                    if (dialect.namesTurnLate && item != null) {
                        // speech_started (often without item_id) and the transcription start
                        // are two starts of the same turn; the identified one just names it (like committed).
                        item.text.append(userText)
                        item.truncated = userTextTruncated
                        currentUserItem = itemId
                        userText = item.text
                        return
                    }
                    // An anonymous partial cannot be recovered by item identity once replaced. It holds back
                    // authorization until the turn after it settles (see settlePriorTurns), not for the session.
                    unresolvedAnonymousTurn = true
                }
                currentUserItem = itemId
                userText = item?.text ?: StringBuilder()
                userTextTruncated = item?.truncated ?: false
                userTurnActive = true
                interruptAudio()
                publish(RealtimeEvent.UserSpeaking)
            }
            VolcRealtimeProtocol.USER_DELTA -> {
                if (!dialect.transcriptDeltasAreSnapshots) return // Completed transcription carries the authoritative text.
                val itemId = frame.string("item_id")?.takeIf { it.isNotBlank() }
                val isNewItem = itemId != null && itemId !in userItems
                val item = itemId?.let(::userItem)
                if (item?.ended == true) return
                val snapshot = asrText(frame) ?: return
                if (isNewItem) {
                    // Adopt an explicitly new ID, including a current anonymous turn. Known parked
                    // items can keep accumulating history but must never reclaim the current lane.
                    if (currentUserItem == null && userTurnActive && userText.isNotEmpty()) {
                        item!!.text.append(userText)
                        item.truncated = userTextTruncated
                    }
                    currentUserItem = itemId
                    userText = item!!.text
                }
                val text = item?.text ?: userText
                // The protocol replaces the owner question for each ASR delta
                // (setQuestion) while appending assistant text (appendAnswer). ASR
                // events are full, revisable snapshots despite the event's "delta" name.
                // Never infer this by text overlap: genuine repeated words must survive.
                text.setLength(0)
                text.append(snapshot, 0, minOf(MAX_TRANSCRIPT_CHARS, snapshot.length))
                val truncated = snapshot.length > MAX_TRANSCRIPT_CHARS
                item?.truncated = truncated
                // Unidentified events retain the legacy in-order current lane; never guess an ID by delay.
                if (itemId == null || itemId == currentUserItem) {
                    userTurnActive = true
                    userTextTruncated = truncated
                    publish(RealtimeEvent.UserTranscript(text.toString(), isFinal = false))
                }
            }
            VolcRealtimeProtocol.USER_COMPLETED -> {
                val itemId = frame.string("item_id")?.takeIf { it.isNotBlank() }
                val item = itemId?.let(::userItem)
                if (item?.finalEmitted == true) return
                val isCurrent = itemId == null || itemId == currentUserItem
                val explicitFinal = asrText(frame)?.takeIf { it.isNotBlank() }
                val hasFinalText = ASR_TEXT_FIELDS.any { frame.string(it) != null }
                val transcript = explicitFinal ?: (item?.text ?: userText).toString()
                if (transcript.isNotBlank()) publish(RealtimeEvent.UserTranscript(
                    transcript.takeWhole(MAX_TRANSCRIPT_CHARS),
                    isFinal = true,
                    // A payload-free completed event finalizes the latest full snapshot.
                    // Explicitly blank results and truncated snapshots cannot authorize.
                    isCompleteFinal = if (explicitFinal != null) explicitFinal.length <= MAX_TRANSCRIPT_CHARS
                        else !hasFinalText && !(item?.truncated ?: userTextTruncated),
                    isCurrentTurn = isCurrent,
                    hasUnresolvedPriorTurn = unresolvedAnonymousTurn || userItems.any { (id, prior) ->
                        id != (itemId ?: currentUserItem) && prior.pending
                    },
                ))
                (item ?: currentUserItem?.let(userItems::get))?.let {
                    it.ended = true
                    it.finalEmitted = transcript.isNotBlank()
                    it.text.clear()
                }
                if (isCurrent) {
                    settlePriorTurns()
                    finishCurrentUser()
                    publish(RealtimeEvent.UserSpeechEnded)
                    if (transcript.isBlank()) publish(RealtimeEvent.UserTranscriptionEmpty)
                }
            }
            VolcRealtimeProtocol.USER_FAILED -> {
                val itemId = frame.string("item_id")?.takeIf { it.isNotBlank() }
                val item = itemId?.let(::userItem)
                if (item?.ended == true) return
                (item ?: currentUserItem?.let(userItems::get))?.let { it.ended = true }
                if (itemId == null || itemId == currentUserItem) {
                    settlePriorTurns()
                    finishCurrentUser()
                    publish(RealtimeEvent.UserSpeechEnded)
                    publish(RealtimeEvent.UserTranscriptionFailed)
                } else {
                    publish(RealtimeEvent.PriorUserTranscriptionFailed)
                }
            }
            VolcRealtimeProtocol.TEXT_DELTA -> if (!isRetiredResponse(responseId)) frame.string("delta")?.takeIf { it.isNotEmpty() }?.let {
                acceptResponseIdentity(responseId)
                publish(RealtimeEvent.AssistantTranscript(it))
            }
            VolcRealtimeProtocol.TEXT_DONE -> if (!isRetiredResponse(responseId)) {
                acceptResponseIdentity(responseId)
                publish(RealtimeEvent.AssistantTextEnded)
            }
            VolcRealtimeProtocol.AUDIO_STARTED -> if (!isRetiredResponse(responseId)) {
                acceptResponseIdentity(responseId)
                if (responseId != null && audioId != null && responseId != audioId) retireResponse(audioId)
                waitForAudioStart = false
                if (!audioActive || (responseId != null && responseId != audioId)) {
                    audioId = responseId
                    audioActive = true
                    noticeAudioStarted(responseId)
                    publish(RealtimeEvent.AssistantAudioStarted)
                }
            }
            VolcRealtimeProtocol.AUDIO_DELTA -> {
                if ((waitForAudioStart && dialect.announcesAudioStart) || isRetiredResponse(responseId)) return
                val pcm = VolcRealtimeProtocol.pcm(frame, dialect.maxAudioBytes)
                    ?: run { invalidFrame(); return }
                if (pcm.isEmpty()) return
                acceptResponseIdentity(responseId)
                if (!audioActive) {
                    audioActive = true
                    publish(RealtimeEvent.AssistantAudioStarted)
                }
                if (responseId != null) {
                    if (audioId != null && responseId != audioId) retireResponse(audioId)
                    audioId = responseId
                }
                noticeAudioStarted(responseId)
                val audio = dialect.audioEvents(frame, pcm) ?: run { invalidFrame(); return }
                audio.forEach(::publish)
            }
            VolcRealtimeProtocol.AUDIO_DONE -> if (!isRetiredResponse(responseId)) {
                // 匿名结束仍按原规则处理播放,但不能证明某条汇报已经播完。
                if (dialect.audioDoneEndsReply) noticeResponseDone(responseId, completed = true)
                if (audioActive && (responseId == null || responseId == audioId || audioId == null)) {
                    audioActive = false
                    audioId = null
                    publish(RealtimeEvent.AssistantAudioEnded)
                }
            }
            VolcRealtimeProtocol.CANCELED -> {
                // A late cancellation for an older response must not flush the replacement.
                val currentId = audioId
                if (responseId != null && (isRetiredResponse(responseId) ||
                        (currentId != null && responseId != currentId))) return
                interruptAudio()
                publish(RealtimeEvent.AssistantInterrupted)
            }
        }
    }

    /** 方言从自己独有的帧里解出来的消息,落到会话的状态上。 */
    private val replySignals = object : RealtimeReplySignals {
        override fun replyBound(noticeId: String?, responseId: String?) = bindNotice(noticeId, responseId)
        override fun replyStarted(responseId: String?) = acceptResponseIdentity(responseId)
        override fun replyEnded(responseId: String?, completed: Boolean) = noticeResponseDone(responseId, completed)
        override fun replyCancelled(responseId: String?) {
            if (!isRetiredResponse(responseId) && (lastResponseId == null || lastResponseId == responseId)) {
                interruptAudio()
                publish(RealtimeEvent.AssistantInterrupted)
            }
        }
        override fun functionCalls(batch: JsonObject, responseId: String?) = receiveFunctionCalls(batch, responseId)
        override fun failed(error: RealtimeException) = abort(error)
    }

    private fun receiveFunctionCalls(frame: JsonObject, responseId: String?) {
        if (!config.enablePhoneDtmf && !config.agentTools) { invalidFrame(); return }
        val items = frame["items"] as? JsonArray
        if (items == null || items.size !in 1..VolcRealtimeProtocol.MAX_FUNCTION_BATCH) {
            invalidFrame(); return
        }
        // Validate the complete envelope before publishing anything that can press a key.
        val parsed = items.map { element ->
            val item = element as? JsonObject ?: run { invalidFrame(); return }
            val id = item.string("call_id") ?: run { invalidFrame(); return }
            if (!VolcRealtimeProtocol.validCallId(id)) { invalidFrame(); return }
            id to item
        }
        if (parsed.groupBy { it.first }.values.any { group -> group.map { it.second }.distinct().size > 1 }) {
            invalidFrame(); return
        }
        val newCalls = parsed.distinctBy { it.first }.filter { it.first !in toolCalls }
        if (toolCalls.size + newCalls.size > VolcRealtimeProtocol.MAX_FUNCTION_CALLS) {
            invalidFrame(); return
        }
        if (newCalls.isEmpty()) return // At-most-once, including failed or still-running calls.
        val batch = ToolBatch(newCalls.map { it.first })
        newCalls.forEach { (id, _) -> toolCalls[id] = ToolCall(batch, responseId) }
        val stale = isRetiredResponse(responseId)
        if (!stale) acceptResponseIdentity(responseId)
        for ((id, item) in newCalls) {
            val name = item.string("name")
            val rawArguments = item.string("arguments")
            val arguments = if (rawArguments != null &&
                rawArguments.length <= VolcRealtimeProtocol.maxArgumentCharsFor(name)) {
                try { Json.parseToJsonElement(rawArguments) as? JsonObject } catch (_: IllegalArgumentException) { null }
            } else null
            val error = when {
                stale -> "stale_response"
                name == VolcRealtimeProtocol.DTMF_FUNCTION && config.enablePhoneDtmf ->
                    if (arguments == null || !VolcRealtimeProtocol.validDtmfArguments(arguments)) "invalid_arguments" else null
                name in VolcRealtimeProtocol.phoneDeskToolNames && config.enablePhoneDtmf ->
                    if (arguments == null || !VolcRealtimeProtocol.validDeskArguments(name!!, arguments)) "invalid_arguments" else null
                name in VolcRealtimeProtocol.deskToolNames && config.agentTools ->
                    if (arguments == null || !VolcRealtimeProtocol.validDeskArguments(name!!, arguments)) "invalid_arguments" else null
                else -> "unsupported_tool"
            }
            if (error != null) {
                toolCalls.getValue(id).result = buildJsonObject { put("ok", false); put("error", error) }
            } else {
                publish(RealtimeEvent.FunctionCall(id, name!!, arguments!!))
                if (phase != Phase.ACTIVE) return
            }
        }
        flushToolBatch(batch)
    }

    @Synchronized private fun canDeliverFunctionCall(event: RealtimeEvent.FunctionCall): Boolean {
        if (phase != Phase.ACTIVE) return false
        val call = toolCalls[event.callId] ?: return false
        if (call.sent || call.result != null) return false
        if (!isRetiredResponse(call.responseId)) return true
        // A queued call may become stale while its consumer is handling earlier audio.
        call.result = buildJsonObject { put("ok", false); put("error", "stale_response") }
        flushToolBatch(call.batch)
        return false
    }

    private fun flushToolBatch(batch: ToolBatch): Boolean {
        val calls = batch.ids.map { toolCalls.getValue(it) }
        if (calls.any { it.sent }) return false
        if (calls.any { it.result == null }) return true
        val results = batch.ids.map { it to toolCalls.getValue(it).result!! }
        val sent = dialect.toolResults(results, continueReply = !isRetiredResponse(calls.first().responseId), ::nextId).all(::send)
        if (sent) calls.forEach { it.sent = true; it.result = null }
        return sent
    }

    private fun userItem(id: String): UserItemState {
        userItems[id]?.let { return it }
        if (userItems.size >= MAX_TRACKED_USER_ITEMS) {
            val oldest = userItems.keys.firstOrNull { it != currentUserItem } ?: userItems.keys.first()
            userItems.remove(oldest)?.let { evicted ->
                if (evicted.pending) unresolvedAnonymousTurn = true
            }
        }
        return UserItemState().also { userItems[id] = it }
    }

    /**
     * The current turn settled (final or failure): earlier turns still without a final have held back this
     * one turn already; from now on they are history (a late final arrives as not-current), so they stop
     * blocking later turns. Unsettled-prior is judged per turn, never latched for the whole session.
     */
    private fun settlePriorTurns() {
        unresolvedAnonymousTurn = false
        for (item in userItems.values) if (!item.ended) item.superseded = true
    }

    private fun finishCurrentUser() {
        currentUserItem = null
        userText = StringBuilder()
        userTextTruncated = false
        userTurnActive = false
    }

    // Field priority when extracting ASR text: first non-empty field in ASR_TEXT_FIELDS wins.
    private fun asrText(frame: JsonObject): String? = ASR_TEXT_FIELDS.firstNotNullOfOrNull { key ->
        frame.string(key)?.takeIf { it.isNotEmpty() }
    }

    private fun isRetiredResponse(id: String?): Boolean = id != null && id in retiredResponseIds

    private fun acceptResponseIdentity(id: String?) {
        if (id == null) return
        if (lastResponseId != null && id != lastResponseId) retireResponse(lastResponseId)
        lastResponseId = id
    }

    private fun retireResponse(id: String?) {
        if (id == null) return
        noticeResponseDone(id, completed = false)
        retiredResponseIds.add(id)
        if (retiredResponseIds.size > MAX_RETIRED_RESPONSES) retiredResponseIds.remove(retiredResponseIds.first())
    }

    private fun interruptAudio() {
        cutNotices()
        // Text can arrive before synthesis starts. Retire that observed identity too.
        retireResponse(lastResponseId)
        lastResponseId = null
        if (!audioActive) return
        retireResponse(audioId)
        audioActive = false
        audioId = null
        waitForAudioStart = true
    }

    private fun nextId() = "mika_${++sequence}"

    override fun onEnded() = cutNotices()

    private companion object {
        val ASR_TEXT_FIELDS = listOf("text", "delta", "transcript", "content")
        const val MAX_TRANSCRIPT_CHARS = 16_384
        const val MAX_TRACKED_USER_ITEMS = 64
        const val MAX_RETIRED_RESPONSES = 64
    }
}
