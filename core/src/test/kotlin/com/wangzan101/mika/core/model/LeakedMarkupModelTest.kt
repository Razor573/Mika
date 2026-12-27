package com.wangzan101.mika.core.model

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 端到端:模型把工具调用标记写在正文里(而不是协议的工具调用通道)时,不管走四种协议里的哪一种,
 * 适配器交出的都是还原好的工具调用,流式预览和最终正文里都不出现标记本身。
 */
class LeakedMarkupModelTest {
    private lateinit var server: MockWebServer
    private val caps = Capabilities(true, false, 32000, false)
    private val user = listOf(Message(Role.User, listOf(Part.Text("hi")), Author.User))
    private val tools = listOf(ToolSpec("phone_observe", "d", """{"type":"object"}"""))

    @Before fun setUp() { server = MockWebServer().also { it.start() } }
    @After fun tearDown() { server.shutdown() }

    private val leaked = "<｜｜DSML｜｜ calls>" +
        "<｜｜DSML｜｜ invoke name=\"phone_observe\">" +
        "<｜｜DSML｜｜ parameter name=\"scope\" string=\"true\">screen</｜｜DSML｜｜ parameter>" +
        "</｜｜DSML｜｜ invoke></｜｜DSML｜｜ calls>"

    /** 一种协议:怎么建适配器,整份回复长什么样,流式的各帧长什么样([chunks] 是一段段正文)。 */
    private class Protocol(
        val name: String,
        val model: (base: String) -> StreamingChatModel,
        val whole: (text: String) -> String,
        val frames: (chunks: List<String>) -> List<String>,
    )

    private fun text(t: String) = buildJsonObject { put("type", "text"); put("text", t) }
    private fun outputText(t: String) = buildJsonObject {
        put("type", "message")
        putJsonArray("content") { add(buildJsonObject { put("type", "output_text"); put("text", t) }) }
    }
    private fun candidate(t: String, finish: String?) = buildJsonObject {
        putJsonArray("candidates") {
            add(buildJsonObject {
                putJsonObject("content") { putJsonArray("parts") { add(buildJsonObject { put("text", t) }) } }
                finish?.let { put("finishReason", it) }
            })
        }
        if (finish != null) putJsonObject("usageMetadata") { put("promptTokenCount", 1) }
    }

    private val protocols = listOf(
        Protocol("chat", { OpenAiCompatModel("$it/v1", "k", "m", caps, OkHttpClient()) },
            { t -> buildJsonObject {
                putJsonArray("choices") { add(buildJsonObject { put("finish_reason", "stop"); putJsonObject("message") { put("content", t) } }) }
            }.toString() },
            { chunks -> chunks.map { t ->
                buildJsonObject { putJsonArray("choices") { add(buildJsonObject { putJsonObject("delta") { put("content", t) } }) } }.toString()
            } + "[DONE]" }),
        Protocol("responses", { ResponsesModel("$it/v1", BearerToken.fixed("k"), "m", caps, OkHttpClient()) },
            { t -> buildJsonObject { put("status", "completed"); putJsonArray("output") { add(outputText(t)) } }.toString() },
            { chunks -> chunks.map { t -> buildJsonObject { put("type", "response.output_text.delta"); put("delta", t) }.toString() } +
                buildJsonObject {
                    put("type", "response.completed")
                    putJsonObject("response") { putJsonArray("output") { add(outputText(chunks.joinToString(""))) } }
                }.toString() }),
        Protocol("anthropic", { AnthropicModel(it, "k", "m", caps, OkHttpClient()) },
            { t -> buildJsonObject { putJsonArray("content") { add(text(t)) }; put("stop_reason", "end_turn") }.toString() },
            { chunks -> listOf(buildJsonObject { put("type", "content_block_start"); put("index", 0); put("content_block", text("")) }.toString()) +
                chunks.map { t ->
                    buildJsonObject {
                        put("type", "content_block_delta"); put("index", 0)
                        putJsonObject("delta") { put("type", "text_delta"); put("text", t) }
                    }.toString()
                } + """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""" + """{"type":"message_stop"}""" }),
        Protocol("gemini", { GeminiModel(it, "k", "m", caps, OkHttpClient()) },
            { t -> candidate(t, "STOP").toString() },
            { chunks -> chunks.dropLast(1).map { candidate(it, null).toString() } + candidate(chunks.last(), "STOP").toString() }),
    )

    private fun base() = server.url("/").toString().trimEnd('/')

    private fun assertRecovered(protocol: String, reply: ModelReply, expectedText: String) {
        val call = reply.parts.filterIsInstance<Part.ToolCall>().single()
        assertEquals(protocol, "phone_observe", call.name)
        assertEquals(protocol, "screen", (kotlinx.serialization.json.Json.parseToJsonElement(call.argsJson) as JsonObject)["scope"].toString().trim('"'))
        assertEquals(protocol, StopReason.ToolUse, reply.stopReason)
        assertEquals(protocol, expectedText, reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
    }

    @Test fun wholeReplyWithLeakedMarkupBecomesAToolCallOnEveryProtocol() = runTest {
        for (p in protocols) {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(p.whole("我先看一眼$leaked")))
            assertRecovered(p.name, p.model(base()).complete("s", user, tools), "我先看一眼")
        }
    }

    @Test fun streamingNeverShowsMarkupAndRecoversTheCallOnEveryProtocol() = runTest {
        val chunks = listOf(
            "我先",
            "查一下<｜｜DSML｜｜ invoke name=\"phone_observe\">",
            "<｜｜DSML｜｜ parameter name=\"scope\" string=\"true\">screen</｜｜DSML｜｜ parameter>",
            "</｜｜DSML｜｜ invoke>",
        )
        for (p in protocols) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody(p.frames(chunks).joinToString("") { "data: $it\n\n" }))
            val updates = mutableListOf<String>()
            val reply = p.model(base()).completeStreaming("s", user, tools, updates::add)
            assertTrue(p.name, updates.isNotEmpty() && updates.none { it.contains("DSML") || it.contains("invoke") })
            assertRecovered(p.name, reply, "我先查一下")
        }
    }
}
