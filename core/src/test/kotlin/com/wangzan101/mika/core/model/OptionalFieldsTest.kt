package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 可有可无的字段被服务端点名拒绝时去掉再发、之后不带:四个对话适配器共用的规则。 */
class OptionalFieldsTest {
    private val ok = RawResponse(200, null, "{}")
    private fun fields(vararg names: String) = names.map { OptionalFields.Field(it) }

    /** 照 [replies] 依次回,记下每次不发的字段。 */
    private suspend fun run(optional: OptionalFields, sent: List<OptionalFields.Field>, vararg replies: RawResponse): Pair<RawResponse, List<Set<String>>> {
        val omitted = mutableListOf<Set<String>>()
        val queue = ArrayDeque(replies.toList())
        return optional.send(sent) { omit -> omitted += omit; queue.removeFirst() } to omitted
    }

    @Test fun namedFieldsAreDroppedOneByOneAndStayDropped() = runTest {
        val optional = OptionalFields()
        val (reply, omitted) = run(optional, fields("alpha", "beta", "gamma"),
            RawResponse(400, null, """{"error":{"message":"Unknown parameter: 'beta'"}}"""),
            RawResponse(422, null, """{"detail":"extra field alpha not permitted"}"""), ok)
        assertEquals(200, reply.status)
        assertEquals(listOf(emptySet(), setOf("beta"), setOf("alpha", "beta")), omitted)
        // 之后的请求一上来就不带
        assertEquals(listOf(setOf("alpha", "beta")), run(optional, fields("alpha", "beta", "gamma"), ok).second)
    }

    @Test fun errorParamAndRegisteredMarksNameAField() = runTest {
        val include = OptionalFields.Field("include", listOf("reasoning.encrypted_content"))
        assertEquals(listOf(emptySet(), setOf("include")),
            run(OptionalFields(), listOf(include), RawResponse(400, null, """{"error":{"param":"include","message":"no"}}"""), ok).second)
        assertEquals(listOf(emptySet(), setOf("include")),
            run(OptionalFields(), listOf(include), RawResponse(400, null, "reasoning.encrypted_content is not supported"), ok).second)
    }

    @Test fun otherFailuresAreReturnedAsTheyAre() = runTest {
        // 没带的字段被提到、别的状态码、没点任何字段的名:都不重发
        for (reply in listOf(RawResponse(400, null, "beta is wrong"), RawResponse(500, null, "alpha"), RawResponse(400, null, "bad request"))) {
            val (got, omitted) = run(OptionalFields(), fields("alpha"), reply)
            assertEquals(reply, got)
            assertEquals(listOf(emptySet<String>()), omitted)
        }
    }

    /** 原来没有这条路的 Gemini:回复上限超过模型上限被点名时去掉再发,之后不带。 */
    @Test fun geminiDropsARejectedOutputLimit() = runTest {
        val server = MockWebServer().also { it.start() }
        try {
            val model = GeminiModel(server.url("/").toString().trimEnd('/'), "k", "m", Capabilities(true, false, 32000, false, maxOutputTokens = 8000), OkHttpClient())
            val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
            val reply = """{"candidates":[{"content":{"parts":[{"text":"ok"}]},"finishReason":"STOP"}]}"""
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"maxOutputTokens value of 8000 but the supported range is from 1 to 4097","status":"INVALID_ARGUMENT"}}"""))
            server.enqueue(MockResponse().setBody(reply))
            server.enqueue(MockResponse().setBody(reply))
            model.complete("s", user, emptyList())
            model.complete("s", user, emptyList())
            fun sentLimit() = (Json.parseToJsonElement(server.takeRequest().body.readUtf8()) as JsonObject).toString().contains("maxOutputTokens")
            assertTrue(sentLimit())
            assertFalse(sentLimit())
            assertFalse(sentLimit())
        } finally { server.shutdown() }
    }
}
