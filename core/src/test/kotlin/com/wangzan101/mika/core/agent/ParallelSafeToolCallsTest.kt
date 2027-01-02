package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.device.access.AppAccessDenied
import com.wangzan101.mika.core.cap.web.FakeWebPort
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.search.WebFetch
import com.wangzan101.mika.core.search.WebFetchResult
import com.wangzan101.mika.core.search.WebPage
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.search.WebSearchHit
import com.wangzan101.mika.core.search.WebSearchResult
import com.wangzan101.mika.core.testing.answerReply
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private class ParallelSearch(private val searchBlock: suspend (String) -> WebSearchResult) : WebSearch {
    override suspend fun search(query: String, count: Int) = searchBlock(query)
}

private fun parallelReply(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)

private fun parallelCall(id: String, query: String) = Part.ToolCall(id, "web_search", """{"query":"$query"}""")

private fun Part.ToolResult.objectContent() = Json.parseToJsonElement(content).jsonObject

class ParallelSafeToolCallsTest {
    @Test fun independentFetchesShareOneRoundAndDoNotExpandTheBrowserOrChangeThePrefix() = runTest {
        val port = FakeWebPort()
        val fetcher = object : WebFetch {
            override suspend fun fetch(url: String): WebFetchResult {
                kotlinx.coroutines.delay(100)
                return WebFetchResult.Success(WebPage(url, url, "page", "body of $url"))
            }
        }
        val calls = (1..4).map { id -> Part.ToolCall("p$id", "web_fetch", """{"url":"https://example.com/$id"}""") }
        val model = FakeModel(parallelReply(*calls.toTypedArray()), answerReply("done"))
        val tools = toolDispatcher(FakeScreen(), web = port, webFetch = fetcher)
        val initial = tools.offeredNow()
        val hint = tools.promptSections(initial).single { "independent lookups" in it }
        assertTrue("web_fetch" in hint && "web_read_page" !in hint)
        val end = AgentLoop(model, tools, "BASE").run("read four pages")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(2, model.requests.size)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(calls.map { it.id }, results.map { it.callId })
        results.forEachIndexed { i, result ->
            assertTrue("body of https://example.com/" + (i + 1) in result.content)
        }
        assertEquals(initial, tools.offeredNow())
        assertTrue("web" !in tools.expanded)
    }

    @Test fun aLargeReadBatchIsBoundedAndKeepsEveryResultInOrder() = runTest {
        var running = 0
        var peak = 0
        val search = ParallelSearch { query ->
            peak = maxOf(peak, ++running)
            kotlinx.coroutines.delay(100)
            running--
            WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "text")))
        }
        val ids = (1..9).map { "q$it" }
        val model = FakeModel(parallelReply(*ids.map { parallelCall(it, it) }.toTypedArray()), answerReply("done"))
        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE").run("search")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(4, peak)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(ids, results.map { it.callId })
        assertTrue(results.none { it.isError })
        assertEquals(2, model.requests.size)
    }

    @Test fun parallelReadsRunTogetherAndReturnInModelOrder() = runTest {
        val started = AtomicInteger()
        val bothStarted = CompletableDeferred<Unit>()
        val search = ParallelSearch { query ->
            if (started.incrementAndGet() == 2) bothStarted.complete(Unit)
            bothStarted.await()
            WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "snippet $query")))
        }
        val model = FakeModel(
            parallelReply(parallelCall("a", "first"), parallelCall("b", "second")),
            answerReply("done"),
        )

        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE").run("search")

        assertTrue("$end", end is TaskState.Succeeded)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("a", "b"), results.map { it.callId })
        assertTrue(results[0].objectContent().toString().contains("first"))
        assertTrue(results[1].objectContent().toString().contains("second"))
    }

    @Test fun oneParallelReadFailureDoesNotCancelItsSiblings() = runTest {
        val search = ParallelSearch { query ->
            if (query == "bad") WebSearchResult.Failure("offline", "unavailable")
            else WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "snippet")))
        }
        val model = FakeModel(
            parallelReply(parallelCall("a", "bad"), parallelCall("b", "good")),
            answerReply("done"),
        )

        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE").run("search")

        assertTrue("$end", end is TaskState.Succeeded)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("a", "b"), results.map { it.callId })
        assertEquals("offline", results[0].objectContent().getValue("error").jsonPrimitive.content)
        assertEquals("true", results[1].objectContent().getValue("ok").jsonPrimitive.content)
    }

    @Test fun appAccessDeniedBecomesAStructuredResultWithoutCancellingSiblings() = runTest {
        val search = ParallelSearch { query ->
            if (query == "blocked") throw AppAccessDenied("app_blocked", "com.example.blocked")
            WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "snippet")))
        }
        val model = FakeModel(
            parallelReply(parallelCall("a", "blocked"), parallelCall("b", "good")),
            answerReply("done"),
        )

        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE").run("search")

        assertTrue("$end", end is TaskState.Succeeded)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals("app_blocked", results[0].objectContent().getValue("error").jsonPrimitive.content)
        assertEquals("false", results[0].objectContent().getValue("retryable").jsonPrimitive.content)
        assertEquals("true", results[1].objectContent().getValue("ok").jsonPrimitive.content)
    }

    @Test fun taskProgressStaysPairedBeforeParallelReadResults() = runTest {
        val search = ParallelSearch { query ->
            WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "snippet")))
        }
        val model = FakeModel(
            parallelReply(
                Part.ToolCall("progress", "task_progress", """{"criteria":["find results"]}"""),
                parallelCall("a", "first"),
                parallelCall("b", "second"),
            ),
            answerReply("done"),
        )

        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE").run("search")

        assertTrue("$end", end is TaskState.Succeeded)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("progress", "a", "b"), results.map { it.callId })
        assertTrue(results[0].content.contains("\"ok\":true"))
        assertTrue(results[1].objectContent().toString().contains("first"))
        assertTrue(results[2].objectContent().toString().contains("second"))
    }

    @Test fun cancellingParallelReadsCancelsTheWholeBatch() = runTest {
        val started = CompletableDeferred<Unit>()
        val search = ParallelSearch {
            started.complete(Unit)
            awaitCancellation()
        }
        val model = FakeModel(parallelReply(parallelCall("a", "first"), parallelCall("b", "second")))
        val loop = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE")
        val running = async { loop.run("search") }
        withTimeout(1000) { started.await() }

        loop.cancel()

        assertEquals(TaskState.Cancelled, running.await())
    }

    @Test fun mixedReplyExecutesOnlyItsSerialBoundaryAndPairsEveryResult() = runTest {
        val screen = FakeScreen()
        val search = ParallelSearch { error("read must not run beside a serial action") }
        val model = FakeModel(
            parallelReply(Part.ToolCall("tap", "phone_tap", """{"x":500,"y":500}"""), parallelCall("read", "later")),
            // 点完没重读就回答,会先被提醒读一次结果,再答一次才收尾
            answerReply("done"),
            answerReply("done"),
        )
        val end = AgentLoop(model, toolDispatcher(screen, webSearch = search), "BASE").run("tap")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(listOf("tapXY 540 1201"), screen.calls)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("tap", "read"), results.map { it.callId })
        assertEquals("parallel_tool_call_skipped", results[1].objectContent().getValue("error").jsonPrimitive.content)
    }

    @Test fun parallelReadBeforeSerialToolKeepsTheSerialBoundary() = runTest {
        val screen = FakeScreen()
        val search = ParallelSearch { query ->
            WebSearchResult.Success(listOf(WebSearchHit(query, "https://example.com/$query", "snippet")))
        }
        val model = FakeModel(
            parallelReply(parallelCall("read", "first"), Part.ToolCall("tap", "phone_tap", """{"x":500,"y":500}""")),
            answerReply("done"),
        )

        val end = AgentLoop(model, toolDispatcher(screen, webSearch = search), "BASE").run("search")

        assertTrue("$end", end is TaskState.Succeeded)
        assertTrue(screen.calls.isEmpty())
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("read", "tap"), results.map { it.callId })
        assertTrue(results[0].objectContent().toString().contains("first"))
        assertEquals("parallel_tool_call_skipped", results[1].objectContent().getValue("error").jsonPrimitive.content)
    }

    @Test fun truncatedReplySkipsAllReadsAndKeepsProgressReporting() = runTest {
        val search = ParallelSearch { error("truncated calls must not execute") }
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(
            ModelReply(listOf(parallelCall("a", "first"), parallelCall("b", "second")), StopReason.MaxTokens, null),
            answerReply("done"),
        )
        val end = AgentLoop(model, toolDispatcher(FakeScreen(), webSearch = search), "BASE", sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("search")
        assertTrue("$end", end is TaskState.Succeeded)
        val results = model.requests[1].last().parts.filterIsInstance<Part.ToolResult>()
        assertEquals(listOf("a", "b"), results.map { it.callId })
        assertTrue(results.all { it.objectContent().getValue("error").jsonPrimitive.content == ReplyCalls.TRUNCATED_CALL })
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == ReplyCalls.TRUNCATED_CALL })
        assertTrue(events.filterIsInstance<RunEvent.ModelReply>().isNotEmpty())
    }
}
