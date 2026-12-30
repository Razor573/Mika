package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 网关不认某个可选字段、报错里又不说是哪个(#1616):四个对话适配器都照样完成请求(见 [OptionalFields])。 */
class UnnamedRejectionTest {
    private lateinit var server: MockWebServer
    private val bodies = mutableListOf<String>()

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private val caps = Capabilities(true, false, 128000, false, maxOutputTokens = 8000)
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
    private val tools = listOf(ToolSpec("get_time", "d", """{"type":"object"}"""))
    private fun base() = server.url("/v1").toString().trimEnd('/')
    private fun events(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

    /** 请求里有 [field] 就回不点名的 422,没有就回 [ok]。 */
    private fun rejecting(field: String, ok: (body: String) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8().also { bodies += it }
                return if (field in body) MockResponse().setResponseCode(422)
                    .setBody("""{"error":{"message":"字段不受支持或格式错误，请检查请求参数。","param":null}}""") else ok(body)
            }
        }
    }

    private suspend fun ask(m: StreamingChatModel, stream: Boolean) = withContext(SingleToolCall()) {
        if (stream) m.completeStreaming("s", user, tools) {} else m.complete("s", user, tools)
    }

    @Test fun chatCompletionsWorksWithAndWithoutStreamingAndKeepsTheUsefulFields() = runTest {
        for (stream in listOf(false, true)) {
            bodies.clear()
            rejecting("prompt_cache_key") { body ->
                if ("\"stream\":true" in body) events("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                else MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}""")
            }
            val m = OpenAiCompatModel(base(), "sk", "m", caps, OkHttpClient(), promptCacheKey = "conv")
            repeat(5) { assertEquals(listOf(Part.Text("ok")), ask(m, stream).parts) }
            assertFalse("prompt_cache_key" in bodies.last())
            for (kept in listOfNotNull("max_tokens", "parallel_tool_calls", "stream_options".takeIf { stream })) assertTrue(kept, kept in bodies.last())
            assertEquals("只有第一次和试着加回它的那次多发一个请求", 7, bodies.size)
        }
    }

    @Test fun theOtherProtocolsRecoverToo() = runTest {
        rejecting("prompt_cache_key") { events("data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\"}}\n\n") }
        ask(ResponsesModel(base(), BearerToken.fixed("k"), "m", caps, OkHttpClient(), promptCacheKey = "conv"), true)
        rejecting("disable_parallel_tool_use") { MockResponse().setBody("""{"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn"}""") }
        ask(AnthropicModel(base(), "k", "m", caps, OkHttpClient()), false)
        rejecting("maxOutputTokens") { MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}""") }
        ask(GeminiModel(base(), "k", "m", caps, OkHttpClient()), false)
        assertEquals(6, bodies.size)
    }

    /** 认得出原因的 400 原样报,不重发;400 说不支持 stream 的直接改走非流式,不先去掉字段再流一次。 */
    @Test fun explainedErrorsAndTheStreamFallbackAreUntouched() = runTest {
        val m = OpenAiCompatModel(base(), "sk", "m", caps, OkHttpClient(), promptCacheKey = "conv")
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"This model's maximum context length is 16384 tokens."}}"""))
        assertTrue(runCatching { ask(m, true) }.exceptionOrNull() is ModelError.ContextTooLong)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(400).setBody("stream is not supported"))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}"""))
        assertEquals(listOf(Part.Text("ok")), ask(m, true).parts)
        assertEquals(3, server.requestCount)
        repeat(2) { server.takeRequest() }
        val fallback = server.takeRequest().body.readUtf8()
        assertTrue("\"stream\":false" in fallback && "prompt_cache_key" in fallback)
    }
}
