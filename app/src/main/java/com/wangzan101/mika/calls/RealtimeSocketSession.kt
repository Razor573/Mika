package com.wangzan101.mika.calls

import com.wangzan101.mika.core.net.NetProxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * 各家在连接骨架上不一样的地方。骨架只有一份,差别都在这里写明;抽骨架时没有把它们统一成一个值,
 * 因为没法在真服务上验证哪一种差别是有意的。
 */
internal data class RealtimeSocketRules(
    /** 进了收尾(发了告别帧、或开始关 socket)以后最多再等对端这么久,到点直接断线。 */
    val closeTimeoutMs: Long,
    /**
     * 握手没完成对端就关了连接:true 一律算连接失败(哪怕关闭码是 1000);
     * false 只看关闭码,1000 当正常结束。
     */
    val closeDuringHandshakeFails: Boolean,
    /**
     * 对端先发起正常关闭时:true 会话立刻进收尾(不再收发,看门狗开始计时);
     * false 只回一个关闭帧,会话照常收发到 socket 真关上,不设看门狗。
     */
    val peerCloseStartsEnding: Boolean,
    /** 上层收得慢、事件缓冲满了:true 连已经缓冲的事件一起丢,只交出失败;false 缓冲里的照常交完再交失败。 */
    val dropBufferedOnBackpressure: Boolean,
    /** true 时 [RealtimeSocketSession.events] 只许收一次,第二个收集者直接报错。 */
    val singleCollector: Boolean,
)

/**
 * 一条 WebSocket 实时会话的连接骨架:连接阶段、发送队列上限、事件背压、关闭和关闭看门狗。
 * 各家协议继承它,只写握手和编解码([onOpened]、[onText]),用 [activate]、[send]、[publish] 和几个收尾动作驱动骨架。
 *
 * 所有回调和子类的公开方法都在同一把锁(会话对象自己)里跑;子类的公开方法要标 `@Synchronized`。
 */
abstract class RealtimeSocketSession internal constructor(
    private val rules: RealtimeSocketRules,
) : CallRealtimeSession {
    /**
     * CONNECTING 等 socket 打开 → HANDSHAKING 协议握手 → ACTIVE 可以收发 →
     * ENDING_SESSION 发了告别帧、等对端确认 → ENDING_SOCKET 在关 socket → ENDED。
     */
    protected enum class Phase { CONNECTING, HANDSHAKING, ACTIVE, ENDING_SESSION, ENDING_SOCKET, ENDED }

    protected var phase = Phase.CONNECTING
        private set
    private var socket: WebSocket? = null
    private var closeWatchdog: Job? = null
    private val ready = CompletableDeferred<Unit>()
    private val closed = CompletableDeferred<Unit>()
    private val output = Channel<RealtimeEvent>(EVENT_BUFFER)
    private val collecting = AtomicBoolean(false)
    /** 之后缓冲里的事件都不再交给上层(本端已挂断,或背压时按规则丢弃)。 */
    @Volatile protected var discardPending = false
        private set
    private var terminal: RealtimeEvent = RealtimeEvent.Closed

    /** Keep the collector responsive; overflowing the buffer ends the session. */
    final override val events: Flow<RealtimeEvent> = flow {
        if (rules.singleCollector) check(collecting.compareAndSet(false, true)) { "Realtime events have one consumer" }
        for (event in output) {
            if (discardPending || !deliverable(event)) continue
            onDeliver(event)
            emit(event)
        }
        emit(terminal)
    }

    internal val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = opened(webSocket)
        override fun onMessage(webSocket: WebSocket, text: String) = received(text)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = received(bytes)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = closing(webSocket, code)
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = socketClosed(code)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            response?.close()
            val kind = when (code) {
                401, 403 -> RealtimeException.Kind.AUTH
                429 -> RealtimeException.Kind.RATE_LIMITED
                null -> RealtimeException.Kind.NETWORK
                else -> RealtimeException.Kind.PROVIDER
            }
            abort(RealtimeException(kind, code?.toLong()))
        }
    }

    // ---- 子类写的部分(都在锁里调用)

    /** socket 刚打开,阶段已是 HANDSHAKING:发协议的第一帧(没有就什么也不做)。 */
    protected abstract fun onOpened()

    /** 收到一帧文字;会话还没结束才会调到。握手完成时调 [activate]。 */
    protected abstract fun onText(text: String)

    /** 收到一帧二进制;默认当成坏帧。 */
    protected open fun onBinary(bytes: ByteString) = invalidFrame()

    /** 事件交给上层之前再问一次还该不该交(在收集者的线程上,不在锁里)。 */
    protected open fun deliverable(event: RealtimeEvent): Boolean = true

    /** 事件即将交给上层。 */
    protected open fun onDeliver(event: RealtimeEvent) {}

    /** 会话刚结束(阶段已是 ENDED,socket 还没断):收拾子类自己挂着的东西。 */
    protected open fun onEnded() {}

    // ---- 连接

    internal suspend fun awaitReady() = ready.await()

    /** 等连接真的收完尾:对端确认了,或看门狗到点断了线。 */
    override suspend fun awaitClosed() = closed.await()

    @Synchronized internal fun attach(webSocket: WebSocket) {
        if (phase == Phase.ENDED) webSocket.cancel() else socket = webSocket
    }

    @Synchronized private fun opened(webSocket: WebSocket) {
        if (phase != Phase.CONNECTING) { webSocket.cancel(); return }
        socket = webSocket
        phase = Phase.HANDSHAKING
        onOpened()
    }

    @Synchronized private fun received(text: String) {
        if (phase == Phase.ENDED) return
        onText(text)
    }

    @Synchronized private fun received(bytes: ByteString) {
        if (phase == Phase.ENDED) return
        onBinary(bytes)
    }

    /** 握手完成:可以收发了,[awaitReady] 返回。 */
    protected fun activate() {
        phase = Phase.ACTIVE
        ready.complete(Unit)
    }

    // ---- 发送和事件

    /** 可丢的相机帧不排队等重发,给语音留出余量。拥塞不触发整通电话的错误处理。 */
    protected fun tryVideo(frame: String): Boolean {
        val connection = socket ?: return false
        return phase == Phase.ACTIVE && connection.queueSize() + frame.length <= MAX_SEND_QUEUE_BYTES * 3 / 4 &&
            connection.send(frame)
    }

    /** 发一帧。socket 的待发队列超过上限算背压,发不出去算断线,两种都结束会话并返回 false。 */
    protected fun send(frame: String): Boolean {
        val connection = socket
        if (connection != null && connection.queueSize() + frame.length <= MAX_SEND_QUEUE_BYTES && connection.send(frame)) return true
        val kind = if (connection != null && connection.queueSize() + frame.length > MAX_SEND_QUEUE_BYTES) {
            RealtimeException.Kind.BACKPRESSURE
        } else RealtimeException.Kind.NETWORK
        abort(RealtimeException(kind))
        return false
    }

    /** 交一个事件给上层;只在 ACTIVE 时交。缓冲满了(上层收得慢)就结束会话,不把过时的声音留着以后补放。 */
    protected fun publish(event: RealtimeEvent) {
        if (phase == Phase.ACTIVE && output.trySend(event).isFailure) {
            end(RealtimeException(RealtimeException.Kind.BACKPRESSURE), cancelSocket = true, dropMedia = rules.dropBufferedOnBackpressure)
        }
    }

    /** 握手中或通话中收到看不懂的帧:按协议错误结束;别的阶段不理。 */
    protected fun invalidFrame() {
        if (phase == Phase.HANDSHAKING || phase == Phase.ACTIVE) abort(RealtimeException(RealtimeException.Kind.PROTOCOL))
    }

    // ---- 收尾

    /** 出错了,立刻断线。本端已经挂断以后出的错不算错,按正常结束交给上层。 */
    @Synchronized internal fun abort(error: RealtimeException) {
        end(if (discardPending) null else error, cancelSocket = true)
    }

    /** 本端挂断的第一步:从现在起缓冲里的事件不再交给上层。 */
    protected fun stopDelivering() {
        discardPending = true
    }

    /** 协议有告别帧的:[farewell] 发出去以后等对端确认(子类收到确认再调 [closeSocket]),看门狗兜底。 */
    protected fun sayFarewell(farewell: () -> String) {
        phase = Phase.ENDING_SESSION
        if (send(farewell())) armCloseWatchdog()
    }

    /** 走 WebSocket 的关闭握手,看门狗兜底;socket 已经关不了就直接断线结束。 */
    protected fun closeSocket() {
        phase = Phase.ENDING_SOCKET
        if (socket?.close(1000, null) == true) armCloseWatchdog() else end(null, cancelSocket = true)
    }

    /** 不等对端,立刻断线,按正常结束。 */
    protected fun hangUp() = end(null, cancelSocket = true)

    @Synchronized private fun closing(webSocket: WebSocket, code: Int) {
        if (phase == Phase.ENDED) return
        val handshaking = phase == Phase.CONNECTING || phase == Phase.HANDSHAKING
        if ((rules.closeDuringHandshakeFails && handshaking) || (!discardPending && code != 1000)) {
            abort(RealtimeException(RealtimeException.Kind.NETWORK, code.toLong()))
            return
        }
        if (rules.peerCloseStartsEnding) {
            phase = Phase.ENDING_SOCKET
            armCloseWatchdog()
        }
        webSocket.close(1000, null)
    }

    @Synchronized private fun socketClosed(code: Int) {
        val handshaking = phase == Phase.CONNECTING || phase == Phase.HANDSHAKING
        val expected = phase == Phase.ENDING_SOCKET || phase == Phase.ENDING_SESSION ||
            (code == 1000 && (phase == Phase.ACTIVE || (handshaking && !rules.closeDuringHandshakeFails)))
        end(if (expected) null else RealtimeException(RealtimeException.Kind.NETWORK, code.toLong()))
    }

    private fun armCloseWatchdog() {
        if (closeWatchdog != null) return
        closeWatchdog = background.launch {
            delay(rules.closeTimeoutMs)
            synchronized(this@RealtimeSocketSession) { end(null, cancelSocket = true) }
        }
    }

    private fun end(error: RealtimeException?, cancelSocket: Boolean = false, dropMedia: Boolean = false) {
        if (phase == Phase.ENDED) return
        phase = Phase.ENDED
        closeWatchdog?.cancel()
        onEnded()
        val connection = socket
        socket = null
        if (cancelSocket) connection?.cancel()
        if (dropMedia) discardPending = true
        terminal = error?.let(RealtimeEvent::Failed) ?: RealtimeEvent.Closed
        output.close()
        ready.completeExceptionally(error ?: RealtimeException(RealtimeException.Kind.NETWORK))
        closed.complete(Unit)
    }

    /** 看门狗和子类的定时收拾用的作用域;不属于哪一通电话。 */
    protected val background: CoroutineScope get() = cleanupScope

    internal companion object {
        private const val EVENT_BUFFER = 32
        private const val MAX_SEND_QUEUE_BYTES = 32 * 1024 // Well below OkHttp's 16 MiB default WebSocket queue.
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** 实时会话共用的连接参数:10 秒连上,15 秒一次 ping;和别的连服务商的请求一样走设置 › 网络代理。 */
        val defaultHttp: OkHttpClient = NetProxy.shared.client(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS),
        )

        /** 一条会话一条连接:不跟重定向,连不上不自动重试。 */
        fun client(http: OkHttpClient): OkHttpClient = http.newBuilder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).build()

        /** 开 socket 并等握手完成;[timeoutMs] 内没完成、中途出错或被取消,都先把会话断掉再抛。 */
        suspend fun <S : RealtimeSocketSession> open(client: OkHttpClient, request: Request, session: S, timeoutMs: Long): S {
            try {
                session.attach(client.newWebSocket(request, session.listener))
                return withTimeoutOrNull(timeoutMs) { session.awaitReady(); session }
                    ?: throw RealtimeException(RealtimeException.Kind.TIMEOUT)
            } catch (error: CancellationException) {
                session.abort(RealtimeException(RealtimeException.Kind.NETWORK))
                throw error
            } catch (error: Exception) {
                val safe = (error as? RealtimeException) ?: RealtimeException(RealtimeException.Kind.NETWORK)
                session.abort(safe)
                throw safe
            }
        }
    }
}
