package com.wangzan101.mika.core.model.usage

import com.wangzan101.mika.core.agent.AgentLoop
import com.wangzan101.mika.core.agent.ModelRouter
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.BearerToken
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.PromptCaching
import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.model.VertexModel
import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunMetrics
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class VertexPricingTest {
    @Test fun matchesOfficialVertexEndpointsOnly() {
        assertEquals(VertexTariff, Tariffs.forEndpoint(VertexEndpoints.GLOBAL_HOST))
        assertEquals(VertexTariff, Tariffs.forEndpoint("https://aiplatform.googleapis.com/"))
        assertEquals(VertexTariff, Tariffs.forEndpoint("https://us-central1-aiplatform.googleapis.com"))
        assertEquals(VertexTariff, Tariffs.forEndpoint("https://europe-west4-aiplatform.googleapis.com/v1"))
        assertFalse(VertexTariff.isOfficialEndpoint("http://aiplatform.googleapis.com"))
        assertFalse(VertexTariff.isOfficialEndpoint("https://aiplatform.googleapis.com.example.test"))
        assertFalse(VertexTariff.isOfficialEndpoint("https://aiplatform.googleapis.com?proxy=1"))
        assertNull(Tariffs.forEndpoint("https://generativelanguage.googleapis.com"))
    }

    @Test fun calculatesHydrogenAndFlashIntroVsStandard2027Rates() = runTest {
        val priceBook = PriceBook(OkHttpClient())
        val table = checkNotNull(priceBook.table(VertexTariff.id))
        val tables = mapOf(VertexTariff.id to table)

        // gemini-4-hydrogen: $1.50/M miss, $7.50/M out, $0.075/M cached hit
        val hydrogenCost = RunCost()
        hydrogenCost.add(
            VertexTariff,
            "gemini-4-hydrogen",
            Instant.parse("2026-12-15T12:00:00Z"),
            Usage(inputTokens = 1_500_000, outputTokens = 1_000_000, cachedInputTokens = 500_000),
            httpAttempts = 1,
        )
        // hit: 0.5 * 0.075 = 0.0375; miss: 1.0 * 1.50 = 1.50; out: 1.0 * 7.50 = 7.50 -> total 9.0375 USD
        assertEquals(TaskCost("9.0375", "9.0375", partial = false, currency = "USD"), hydrogenCost.estimate(tables))

        // gemini-3.8-flash through 31 Dec 2026: $0.75/M miss, $3.75/M out, $0.075/M cached hit
        val flash2026 = RunCost()
        flash2026.add(
            VertexTariff,
            "gemini-3.8-flash",
            Instant.parse("2026-12-31T23:59:59Z"),
            Usage(inputTokens = 1_500_000, outputTokens = 1_000_000, cachedInputTokens = 500_000),
            httpAttempts = 1,
        )
        // hit: 0.0375; miss: 0.75; out: 3.75 -> total 4.5375 USD
        assertEquals(TaskCost("4.5375", "4.5375", partial = false, currency = "USD"), flash2026.estimate(tables))

        // gemini-3.8-flash from 1 Jan 2027: $1.50/M miss, $7.50/M out, $0.075/M cached hit
        val flash2027 = RunCost()
        flash2027.add(
            VertexTariff,
            "gemini-3.8-flash",
            Instant.parse("2027-01-01T00:00:00Z"),
            Usage(inputTokens = 1_500_000, outputTokens = 1_000_000, cachedInputTokens = 500_000),
            httpAttempts = 1,
        )
        assertEquals(TaskCost("9.0375", "9.0375", partial = false, currency = "USD"), flash2027.estimate(tables))
    }

    @Test fun endToEndVertexMainAndLightTaskRecordsUsdCostInRunLog() = runTest {
        MockWebServer().use { server ->
            server.start()
            // Step 1 (Main: gemini-4-hydrogen): tool call phone_observe
            server.enqueue(vertexToolReply("phone_observe", prompt = 200_000, cached = 100_000, output = 10_000))
            // Step 2 (Main: gemini-4-hydrogen): tool call phone_observe (same app seen once -> still main)
            server.enqueue(vertexToolReply("phone_observe", prompt = 200_000, cached = 100_000, output = 10_000))
            // Step 3 (Light: gemini-3.8-flash): clean step on same app -> routed to light
            server.enqueue(vertexToolReply("phone_observe", prompt = 200_000, cached = 100_000, output = 10_000))
            // Step 4 (Light tries to finish -> rejected -> Main answers)
            server.enqueue(vertexTextReply("light attempt", prompt = 100_000, cached = 0, output = 5_000))
            server.enqueue(vertexTextReply("final answer", prompt = 300_000, cached = 100_000, output = 20_000))

            val http = OkHttpClient()
            val caps = Capabilities(toolCalls = true, vision = true, contextTokens = 1_000_000, reasoning = true, promptCaching = PromptCaching.Implicit)
            val tariff = checkNotNull(Tariffs.forEndpoint(VertexEndpoints.GLOBAL_HOST))
            val sink = UsageSink { _, _ -> }

            val main = VertexModel(
                projectId = "test-proj",
                location = "global",
                token = BearerToken.fixed("ya29.vertex-token"),
                model = "gemini-4-hydrogen",
                capabilities = caps,
                http = http,
                baseUrl = server.url("/").toString(),
            ).metered(UsageSource("p-vertex", "Vertex AI", "gemini-4-hydrogen", UsagePurpose.Main, tariff), sink)

            val light = VertexModel(
                projectId = "test-proj",
                location = "global",
                token = BearerToken.fixed("ya29.vertex-token"),
                model = "gemini-3.8-flash",
                capabilities = caps,
                http = http,
                baseUrl = server.url("/").toString(),
            ).metered(UsageSource("p-vertex", "Vertex AI", "gemini-3.8-flash", UsagePurpose.Light, tariff), sink)

            val events = mutableListOf<RunEvent>()
            val runSink = object : RunSink {
                override fun event(e: RunEvent) { events += e }
            }
            val tally = RunUsageTally(cost = RunCost())

            val result = withContext(tally) {
                AgentLoop(
                    model = main,
                    tools = toolDispatcher(FakeScreen()),
                    basePrompt = "BASE",
                    sink = runSink,
                    flags = SpeedFlags(lightSteps = true),
                    router = ModelRouter(main, light),
                ).run("check screen")
            }

            assertTrue("Expected Succeeded but got $result", result is TaskState.Succeeded)

            val replies = events.filterIsInstance<RunEvent.ModelReply>()
            assertTrue("Main model should be recorded", replies.any { it.role == "main" && it.model == "gemini-4-hydrogen" })
            assertTrue("Light model should be recorded", replies.any { it.role == "light" && it.model == "gemini-3.8-flash" })

            // Verify HTTP requests hit Vertex endpoints for both Main and Light with Bearer + project header
            val paths = (1..server.requestCount).map {
                val req = server.takeRequest()
                assertEquals("Bearer ya29.vertex-token", req.getHeader("Authorization"))
                assertEquals("test-proj", req.getHeader("x-goog-user-project"))
                req.path.orEmpty()
            }
            assertTrue(paths.any { "/publishers/google/models/gemini-4-hydrogen:" in it })
            assertTrue(paths.any { "/publishers/google/models/gemini-3.8-flash:" in it })

            // Estimate cost through upstream PriceBook and record in RunEvent.ModelCalls
            val runCost = checkNotNull(tally.cost)
            assertEquals(setOf("vertex"), runCost.tariffsWithUsage())
            val priceBook = PriceBook(http)
            val tables = runCost.tariffsWithUsage().associateWith { id -> priceBook.table(id) }
            val estimated = checkNotNull(runCost.estimate(tables))
            assertEquals("USD", estimated.currency)
            assertFalse(estimated.partial)
            assertNotNull(estimated.min)
            assertEquals(estimated.min, estimated.max)
            assertTrue(estimated.min!!.toBigDecimal() > java.math.BigDecimal.ZERO)

            // Round-trip through run log JSON encoding and RunMetrics
            val modelCallsEvent = tally.event(atMs = 1000L, cost = estimated)
            val decoded = RunEvent.decode(RunEvent.encode(modelCallsEvent)) as RunEvent.ModelCalls
            assertEquals(estimated, decoded.cost)
            val logEvents = listOf(RunEvent.TaskStarted(0L, "check screen", "gemini-4-hydrogen")) + events + decoded
            val metrics = checkNotNull(RunMetrics.of(logEvents))
            assertEquals(estimated, metrics.cost)
        }
    }

    private fun vertexToolReply(toolName: String, prompt: Int, cached: Int, output: Int): MockResponse =
        MockResponse().setResponseCode(200).setBody(
            """
            {
              "candidates": [{
                "content": {"role": "model", "parts": [{"functionCall": {"name": "$toolName", "args": {}}, "thoughtSignature": "sig-1"}]},
                "finishReason": "STOP"
              }],
              "usageMetadata": {
                "promptTokenCount": $prompt,
                "cachedContentTokenCount": $cached,
                "candidatesTokenCount": $output
              }
            }
            """.trimIndent(),
        )

    private fun vertexTextReply(text: String, prompt: Int, cached: Int, output: Int): MockResponse =
        MockResponse().setResponseCode(200).setBody(
            """
            {
              "candidates": [{
                "content": {"role": "model", "parts": [{"text": "$text"}]},
                "finishReason": "STOP"
              }],
              "usageMetadata": {
                "promptTokenCount": $prompt,
                "cachedContentTokenCount": $cached,
                "candidatesTokenCount": $output
              }
            }
            """.trimIndent(),
        )
}
