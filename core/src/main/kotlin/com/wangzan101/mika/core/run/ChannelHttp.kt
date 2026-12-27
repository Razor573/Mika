package com.wangzan101.mika.core.run

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 渠道接口出错算哪一类,四个渠道(微信、Telegram、Discord、Slack)共用:
 * - [CredentialRejected]:凭证被拒(撤销、作废、过期),重试不会好,要重新绑定;
 * - [RateLimited]:被限流,等服务端说的时间再发一次([ChannelHttp.retryRateLimited]);
 * - [Rejected]:服务端明确不收,重试也一样;
 * - [Retryable]:断网、超时、读响应出错、说不清的 HTTP 状态,稍后再试可能就好。
 */
enum class ChannelFailure { CredentialRejected, RateLimited, Rejected, Retryable }

/** 渠道接口抛的异常实现它,说明自己算哪一类;各渠道只写「怎么从响应读出错误码和等待时间」。 */
interface ChannelHttpError {
    val failure: ChannelFailure
    /** [ChannelFailure.RateLimited] 时等多久再发;各渠道按自己的上下限算好。 */
    val retryAfterMs: Long get() = 0L
}

/** 这个异常算哪一类;不是渠道接口抛的(普通 IO 异常等)按 [ChannelFailure.Retryable]。 */
fun channelFailureOf(e: Throwable): ChannelFailure = (e as? ChannelHttpError)?.failure ?: ChannelFailure.Retryable

/** 四个渠道协议客户端共用的 HTTP 出口:可取消地执行、被限流等一次重发、带上限读响应体。 */
object ChannelHttp {
    /**
     * 执行一次请求,[read] 在响应还开着时读它(在 OkHttp 的线程上)。调用协程取消时请求跟着取消(连接中、读响应体中都算),
     * 响应在每条路径上都会关掉;[read] 抛的异常原样交给调用方。
     */
    suspend fun <T> await(client: OkHttpClient, request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!continuation.isActive) return
                        try {
                            val result = read(it)
                            if (continuation.isActive) continuation.resume(result)
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        }
                    }
                }
            })
        }

    /**
     * 被限流([ChannelFailure.RateLimited])时按异常给的时间等一次、把同一个请求重发一次;别的错误、重发还被拒照旧抛。
     * 长回复分片连着发时不等的话第二条起整份回复记成发送失败。OkHttp 的 Call 不能提交两次,所以 [attempt] 每次新建请求。
     */
    suspend fun <T> retryRateLimited(attempt: suspend () -> T): T =
        try {
            attempt()
        } catch (e: IOException) {
            if (e !is ChannelHttpError || e.failure != ChannelFailure.RateLimited) throw e
            delay(e.retryAfterMs)
            attempt()
        }

    /** 读响应体,最多 [maxBytes] 字节;声明的长度或实际读到的超过上限就抛 [IOException]([what] 写进说明)。 */
    fun readAtMost(body: ResponseBody, maxBytes: Long, what: String): ByteArray {
        val declared = body.contentLength()
        if (declared > maxBytes) throw IOException("$what exceeds limit ($declared > $maxBytes)")
        return body.byteStream().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw IOException("$what exceeds limit ($total > $maxBytes)")
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }
}
