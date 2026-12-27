package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 同一种错,不管网关按四种对话协议里的哪一种接,都分到同一类([ModelHttp.commonError]):
 * 压缩、重试、换 Key 的行为不跟着协议变。
 */
class ChatErrorsAcrossProtocolsTest {
    private lateinit var server: MockWebServer
    private val caps = Capabilities(true, false, 32000, false)
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private fun models(): Map<String, StreamingChatModel> {
        val base = server.url("/").toString().trimEnd('/')
        return mapOf(
            "chat" to OpenAiCompatModel("$base/v1", "k", "m", caps, OkHttpClient()),
            "responses" to ResponsesModel("$base/v1", BearerToken.fixed("k"), "m", caps, OkHttpClient()),
            "anthropic" to AnthropicModel(base, "k", "m", caps, OkHttpClient()),
            "gemini" to GeminiModel(base, "k", "m", caps, OkHttpClient()),
        )
    }

    /** 每种协议各发一次(流式、非流式各一遍),都回同一个错;交回各自抛出的错误。 */
    private suspend fun errors(status: Int, body: String): Map<String, ModelError> = buildMap {
        for ((name, model) in models()) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            put(name, runCatching { model.complete("s", user, emptyList()) }.exceptionOrNull() as ModelError)
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            put("$name 流式", runCatching { model.completeStreaming("s", user, emptyList()) {} }.exceptionOrNull() as ModelError)
        }
    }

    private suspend inline fun <reified E : ModelError> assertAll(status: Int, body: String, check: (E) -> Unit = {}) {
        for ((name, error) in errors(status, body)) {
            assertTrue("$name: HTTP $status $body -> $error", error is E)
            check(error as E)
        }
    }

    @Test fun payloadTooLargeIsContextTooLong() = runTest {
        assertAll<ModelError.ContextTooLong>(413, "Request Entity Too Large")
    }

    @Test fun theUpstreamsOwnWordsForContextTooLongAreRecognized() = runTest {
        assertAll<ModelError.ContextTooLong>(400, """{"error":{"message":"prompt is too long: 210000 tokens > 200000 maximum"}}""")
        assertAll<ModelError.ContextTooLong>(400, """{"error":{"message":"This model's maximum context length is 8192 tokens"}}""")
    }

    @Test fun usedUpQuotaIsNotMistakenForABadKeyOrThrottling() = runTest {
        val quota = """{"error":{"message":"You exceeded your current quota","type":"insufficient_quota","code":"insufficient_quota"}}"""
        assertAll<ModelError.QuotaExceeded>(403, quota)
        assertAll<ModelError.QuotaExceeded>(429, quota)
        assertAll<ModelError.QuotaExceeded>(400, """{"error":{"message":"Your credit balance is too low to access the API"}}""")
        assertAll<ModelError.QuotaExceeded>(402, "{}")
    }

    @Test fun rateLimitWaitIsReadFromTheHeaderOrTheMessage() = runTest {
        assertAll<ModelError.RateLimited>(429, """{"error":{"message":"Rate limit reached. Please try again in 15s."}}""") {
            assertEquals(15_000L, it.retryAfterMs)
        }
        for ((name, model) in models()) {
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "3").setBody("{}"))
            val error = runCatching { model.complete("s", user, emptyList()) }.exceptionOrNull()
            assertEquals(name, 3_000L, (error as ModelError.RateLimited).retryAfterMs)
        }
    }

    @Test fun keyAndOverloadAndUnknownStatusesAgree() = runTest {
        assertAll<ModelError.Auth>(401, "{}")
        assertAll<ModelError.Auth>(403, "{}")
        assertAll<ModelError.ModelNotFound>(404, "{}")
        assertAll<ModelError.Server>(529, """{"error":{"type":"overloaded_error"}}""") { assertEquals(529, it.status) }
        assertAll<ModelError.Server>(400, """{"error":{"type":"overloaded_error","message":"Overloaded"}}""") { assertEquals(529, it.status) }
        assertAll<ModelError.Server>(503, "busy") { assertEquals(503, it.status) }
    }

    /** 上传文件的接口(转写、生图…)的 413 是文件太大,不是上下文过长。 */
    @Test fun payloadTooLargeOnAnUploadEndpointIsNotContextTooLong() {
        assertTrue(ModelHttp.openAiError(413, null, "too large", "m") is ModelError.Server)
        assertTrue(ModelHttp.chatError(413, null, "too large", "m") is ModelError.ContextTooLong)
    }

    /** 流里的错误帧按同一张代码表认:额度用完、限流等多久。 */
    @Test fun errorCodesInStreamFramesFollowTheSameTable() {
        assertTrue(ModelHttp.codeError("insufficient_quota") is ModelError.QuotaExceeded)
        assertEquals(2_000L, (ModelHttp.codeError("rate_limit_exceeded", "Please try again in 2s") as ModelError.RateLimited).retryAfterMs)
        assertEquals(529, (ModelHttp.codeError("overloaded_error") as ModelError.Server).status)
        assertEquals(null, ModelHttp.codeError("something_else"))
    }
}
