package com.wangzan101.mika.core.run

import com.wangzan101.mika.core.cap.discord.DiscordApiException
import com.wangzan101.mika.core.cap.discord.DiscordAuthException
import com.wangzan101.mika.core.cap.slack.SlackApiException
import com.wangzan101.mika.core.cap.slack.SlackAuthException
import com.wangzan101.mika.core.cap.slack.SlackRateLimitException
import com.wangzan101.mika.core.cap.telegram.TelegramApiException
import com.wangzan101.mika.core.cap.telegram.TelegramHttpException
import com.wangzan101.mika.core.cap.wechat.WechatApiException
import com.wangzan101.mika.core.cap.wechat.WechatHttpException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChannelHttpTest {
    private class Limited(override val retryAfterMs: Long) : IOException("limited"), ChannelHttpError {
        override val failure get() = ChannelFailure.RateLimited
    }

    @Test fun rateLimitedRequestWaitsTheGivenTimeAndIsSentOnceMore() = runTest {
        var calls = 0
        val result = ChannelHttp.retryRateLimited { if (++calls == 1) throw Limited(3_000) else "ok" }
        assertEquals("ok", result)
        assertEquals(2, calls)
        assertEquals(3_000L, currentTime)
    }

    @Test fun secondRateLimitAndOtherErrorsAreNotRetried() = runTest {
        var calls = 0
        val second = Limited(10)
        val thrown = runCatching { ChannelHttp.retryRateLimited<String> { if (++calls == 1) throw Limited(10) else throw second } }
        assertSame(second, thrown.exceptionOrNull())
        assertEquals(2, calls)

        calls = 0
        assertTrue(runCatching { ChannelHttp.retryRateLimited<String> { calls++; throw IOException("offline") } }.isFailure)
        assertEquals(1, calls)
    }

    /** 各渠道的接口异常自报分类;凭证被拒、限流、发送结局都从这一个分类和 ChannelRejection 读,不各写一套。 */
    @Test fun everyChannelReportsTheSameFailureClasses() {
        val credential = listOf(TelegramApiException(401, "x"), TelegramApiException(404, "x"), TelegramHttpException(401),
            TelegramHttpException(404), DiscordAuthException("x"), SlackAuthException("invalid_auth", "x"),
            WechatHttpException(401), WechatHttpException(403))
        credential.forEach { assertEquals(it.toString(), ChannelFailure.CredentialRejected, channelFailureOf(it)) }

        val limited = listOf(TelegramApiException(429, "x", 3), DiscordApiException(429, message = "x", retryAfterMs = 500),
            SlackRateLimitException("", 4))
        limited.forEach { assertEquals(it.toString(), ChannelFailure.RateLimited, channelFailureOf(it)) }
        assertEquals(listOf(3_000L, 500L, 4_000L), limited.map { (it as ChannelHttpError).retryAfterMs })
        assertEquals(2_000L, SlackRateLimitException("", null).retryAfterMs)
        assertEquals(15_000L, SlackRateLimitException("", 999).retryAfterMs)

        listOf(TelegramApiException(400, "x"), DiscordApiException(403, message = "x"), SlackApiException("channel_not_found", "x"),
            WechatApiException(-1, "x")).forEach {
            assertEquals(ChannelFailure.Rejected, channelFailureOf(it))
            assertEquals(SendOutcome.Failed, sendOutcomeOf(it))
        }
        listOf(TelegramHttpException(502), TelegramHttpException(429), WechatHttpException(500), IOException("offline")).forEach {
            assertEquals(ChannelFailure.Retryable, channelFailureOf(it))
            assertEquals(SendOutcome.Uncertain, sendOutcomeOf(it))
        }
    }

    @Test fun bodyOverTheLimitIsRefusedWhetherDeclaredOrNot() {
        assertEquals(5, ChannelHttp.readAtMost(ByteArray(5).toResponseBody(), 5, "file").size)
        assertThrows(IOException::class.java) { ChannelHttp.readAtMost(ByteArray(6).toResponseBody(), 5, "file") }
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setChunkedBody("x".repeat(64), 8))
            val thrown = runCatching {
                runBlocking {
                    ChannelHttp.await(OkHttpClient(), Request.Builder().url(server.url("/")).build()) {
                        ChannelHttp.readAtMost(it.body!!, 10, "file")
                    }
                }
            }
            assertTrue(thrown.exceptionOrNull() is IOException)
        } finally { server.shutdown() }
    }

    @Test fun cancellingTheCallerCancelsTheRequest() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val job = async(Dispatchers.IO, CoroutineStart.UNDISPATCHED) {
                ChannelHttp.await(OkHttpClient(), Request.Builder().url(server.url("/")).build()) { it.code }
            }
            server.takeRequest()
            withTimeout(5_000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
        } finally { server.shutdown() }
    }
}
