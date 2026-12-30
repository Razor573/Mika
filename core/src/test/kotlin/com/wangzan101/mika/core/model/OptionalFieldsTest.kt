package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 可有可无的字段被服务端点名拒绝时去掉再发、之后不带:四个对话适配器共用的规则。 */
class OptionalFieldsTest {
    private val ok = RawResponse(200, null, "{}")
    private val vague = RawResponse(422, null, """{"error":{"message":"字段不受支持或格式错误，请检查请求参数。","param":""}}""")
    private fun unexplained(r: RawResponse) = "context" !in r.body
    private fun fields(vararg names: String) = names.map { OptionalFields.Field(it) }

    /** 照 [replies] 依次回,记下每次不发的字段。 */
    private suspend fun run(optional: OptionalFields, sent: List<OptionalFields.Field>, vararg replies: RawResponse): Pair<RawResponse, List<Set<String>>> {
        val omitted = mutableListOf<Set<String>>()
        val queue = ArrayDeque(replies.toList())
        return optional.send(sent, ::unexplained) { omit -> omitted += omit; queue.removeFirst() } to omitted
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
        // 别的状态码、点了别的参数的名、适配器认得出原因的(上下文超长等):都不重发
        val tooLong = RawResponse(400, null, "maximum context length exceeded")
        for (reply in listOf(RawResponse(500, null, "alpha"), RawResponse(400, null, """{"error":{"param":"tools[0]","message":"no"}}"""), tooLong)) {
            val (got, omitted) = run(OptionalFields(), fields("alpha"), reply)
            assertSame(reply, got)
            assertEquals(listOf(emptySet<String>()), omitted)
        }
    }

    /** 没点名:全去掉再试,成了就用这次的回复;之后每次请求试着加回一个,只有真不认的那个一直不带。 */
    @Test fun unnamedRejectionFindsTheFieldAndKeepsTheOthers() = runTest {
        val optional = OptionalFields()
        val sent = fields("alpha", "beta", "gamma")
        val log = mutableListOf<Set<String>>()
        suspend fun ask() = optional.send(sent, ::unexplained) { omit -> log += omit; if ("beta" in omit) ok else vague }.status
        repeat(4) { assertEquals(200, ask()) }
        assertEquals(listOf(
            emptySet(), setOf("alpha", "beta", "gamma"),
            setOf("beta", "gamma"),
            setOf("gamma"), setOf("beta", "gamma"),
            setOf("beta"),
        ), log)
        ask()
        assertEquals(setOf("beta"), log.last())
    }

    /** 去掉后仍失败(不管这次报什么):返回最初的报错,只多发一次,不把字段记成被拒。 */
    @Test fun unnamedRejectionThatStillFailsKeepsTheFirstErrorAndTheFields() = runTest {
        for (second in listOf(RawResponse(400, null, "another"), RawResponse(500, null, "down"))) {
            val optional = OptionalFields()
            val (got, omitted) = run(optional, fields("alpha", "beta"), vague, second)
            assertSame(vague, got)
            assertEquals(listOf(emptySet(), setOf("alpha", "beta")), omitted)
            assertEquals(listOf(emptySet<String>()), run(optional, fields("alpha", "beta"), ok).second)
            // 带着它们成功过,之后没点名的报错就不怪它们
            assertEquals(1, run(optional, fields("alpha", "beta"), vague).second.size)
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
