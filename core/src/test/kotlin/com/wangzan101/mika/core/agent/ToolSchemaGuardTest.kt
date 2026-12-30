package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.cap.mcp.McpConnection
import com.wangzan101.mika.core.cap.mcp.McpEndpoint
import com.wangzan101.mika.core.cap.mcp.McpResult
import com.wangzan101.mika.core.cap.mcp.McpToolDescriptor
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.self.CauseClass
import com.wangzan101.mika.core.self.ConfigSnapshotResult
import com.wangzan101.mika.core.self.ConnectionDiagnosis
import com.wangzan101.mika.core.self.EvidenceConfidence
import com.wangzan101.mika.core.self.FailureClassifier
import com.wangzan101.mika.core.self.FailureRecord
import com.wangzan101.mika.core.self.HealthLevel
import com.wangzan101.mika.core.self.HealthReport
import com.wangzan101.mika.core.self.LogSearchResult
import com.wangzan101.mika.core.self.RunDiagnosis
import com.wangzan101.mika.core.self.SelfConfig
import com.wangzan101.mika.core.self.SelfDiag
import com.wangzan101.mika.core.self.SettingSnapshot
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSchemaGuardTest {

    private fun fakeEndpoint(id: String, vararg tools: Pair<String, String>): McpEndpoint = object : McpEndpoint {
        override val serverId: String = id
        override fun tools(): List<McpToolDescriptor> = tools.map { (name, schema) ->
            McpToolDescriptor(name, "Tool $name", Json.parseToJsonElement(schema).jsonObject)
        }
        override suspend fun call(name: String, arguments: JsonObject): McpResult = McpResult("ok")
    }

    private fun stubSelfConfig(): SelfConfig = object : SelfConfig {
        override fun categories(): List<String> = emptyList()
        override fun list(category: String?): List<SettingSnapshot> = emptyList()
    }

    private fun stubSelfDiag(): SelfDiag = object : SelfDiag {
        override suspend fun health(): HealthReport =
            HealthReport(HealthLevel.Green, 0L, paused = false, crashLoop = false, recentFailureCount24h = 0, subsystems = emptyList(), summary = "ok")
        override suspend fun recentFailures(windowHours: Int, subsystem: String?, limit: Int): List<FailureRecord> = emptyList()
        override suspend fun diagnoseRun(runId: String?): RunDiagnosis? = null
        override suspend fun searchLogs(query: String?, windowHours: Int, limit: Int, maxChars: Int): LogSearchResult =
            LogSearchResult(query, windowHours, emptyList(), 0, false, emptyList())
        override suspend fun diagnoseConnection(targetType: String?, targetId: String?, verify: Boolean): List<ConnectionDiagnosis> = emptyList()
        override suspend fun configSnapshot(scope: String): ConfigSnapshotResult =
            ConfigSnapshotResult(scope, 0L, emptyList(), null)
    }

    @Test
    fun excludesPoisonedMcpToolOnVertex400RetriesAndKeepsDiagAndSettingsUsable() = runTest {
        val github = fakeEndpoint(
            "github",
            "create_or_update_file" to """{"type":"object","properties":{"owner":{"type":"string"}}}""",
            "list_issues" to """{"type":"object","properties":{"repo":{"type":"string"}}}""",
        )
        val fetch = fakeEndpoint(
            "fetch",
            "fetch" to """{"type":"object","properties":{"url":{"type":"string"}}}""",
        )

        val offeredPerAttempt = mutableListOf<List<String>>()
        val messagesPerAttempt = mutableListOf<List<Message>>()
        val model = object : ChatModel {
            override val name = "gemini-4-argon"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                offeredPerAttempt += tools.map { it.name }
                messagesPerAttempt += messages
                val badIdx = tools.indexOfFirst { it.name == "mcp_github__create_or_update_file" }
                if (badIdx >= 0) {
                    val detail = "Invalid JSON payload received. Unknown name \"x-mcp-header\" at 'tools[0].function_declarations[$badIdx].parameters.properties[0].value': Cannot find field. Bearer sk-secret-1234567890abcdef"
                    throw ModelError.Server(400, detail.take(160), detail)
                }
                // After retry, invoke diag_health to prove self-debugging tools are intact and callable!
                if (offeredPerAttempt.size == 2) {
                    return ModelReply(
                        listOf(Part.ToolCall("c1", "diag_health", "{}")),
                        StopReason.ToolUse,
                        null,
                    )
                }
                return ModelReply(listOf(Part.Text("Health check completed.")), StopReason.EndTurn, null)
            }
        }

        val events = mutableListOf<RunEvent>()
        val dispatcher = toolDispatcher(
            FakeScreen(),
            mcpServers = listOf(McpConnection(github), McpConnection(fetch)),
            selfConfig = stubSelfConfig(),
            selfDiag = stubSelfDiag(),
        )
        val end = AgentLoop(
            model,
            dispatcher,
            "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
        ).run("Check health and commit to GitHub")

        assertTrue("Expected task to recover and succeed, got $end", end is TaskState.Succeeded)
        val answer = (end as TaskState.Succeeded).answer

        // Attempt 1 had the poisoned tool and failed with 400; attempt 2 excluded ONLY that tool and succeeded!
        assertTrue(offeredPerAttempt[0].contains("mcp_github__create_or_update_file"))
        assertFalse(offeredPerAttempt[1].contains("mcp_github__create_or_update_file"))
        assertTrue("Healthy sibling tool preserved on first strike", offeredPerAttempt[1].contains("mcp_github__list_issues"))
        assertTrue("Healthy fetch server preserved", offeredPerAttempt[1].contains("mcp_fetch__fetch"))
        assertTrue("Self-debugging tool diag_health remained available", offeredPerAttempt[1].contains("diag_health"))
        assertTrue("Self-config tool settings_set remained available", offeredPerAttempt[1].contains("settings_set"))
        // Step 2 stays clean without re-introducing the poisoned tool
        assertFalse(offeredPerAttempt[2].contains("mcp_github__create_or_update_file"))

        // Model retry notice informed the model about the excluded tool
        val retryTexts = messagesPerAttempt[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(retryTexts.contains("mcp_github__create_or_update_file"))
        assertTrue(retryTexts.contains("github"))

        // User-facing answer plainly reports which tool/server was excluded and never leaks secrets
        assertTrue("Final answer must tell user which tool/server was excluded: $answer", answer.contains("mcp_github__create_or_update_file"))
        assertTrue("Final answer must name MCP server: $answer", answer.contains("github"))
        assertFalse("Secrets must be redacted from user note", answer.contains("sk-secret-1234567890abcdef"))

        // Bounded, redacted RunEvent.State logged for diagnostics
        val excludedEvents = events.filterIsInstance<RunEvent.State>().filter { it.name == ToolSchemaGuard.EVENT_KIND }
        assertEquals(1, excludedEvents.size)
        assertTrue(excludedEvents[0].detail.contains("server=github"))
        assertTrue(excludedEvents[0].detail.contains("mcp_github__create_or_update_file"))
        assertFalse(excludedEvents[0].detail.contains("sk-secret-1234567890abcdef"))
    }

    @Test
    fun secondStrikeFromSameMcpServerExcludesEntireServerWhilePreservingOtherServers() = runTest {
        val github = fakeEndpoint(
            "github",
            "tool_a" to """{"type":"object","properties":{"x":{"type":"string"}}}""",
            "tool_b" to """{"type":"object","properties":{"x":{"type":"string"}}}""",
            "tool_c" to """{"type":"object","properties":{"x":{"type":"string"}}}""",
        )
        val fetch = fakeEndpoint(
            "fetch",
            "fetch" to """{"type":"object","properties":{"url":{"type":"string"}}}""",
        )

        var attempts = 0
        val offeredPerAttempt = mutableListOf<List<String>>()
        val model = object : ChatModel {
            override val name = "gemini-4-argon"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                attempts++
                offeredPerAttempt += tools.map { it.name }
                val idxA = tools.indexOfFirst { it.name == "mcp_github__tool_a" }
                if (idxA >= 0) {
                    throw ModelError.Server(400, "Unknown name at 'tools[0].function_declarations[$idxA].parameters'")
                }
                val idxB = tools.indexOfFirst { it.name == "mcp_github__tool_b" }
                if (idxB >= 0) {
                    throw ModelError.Server(400, "Unknown name at 'tools[0].function_declarations[$idxB].parameters'")
                }
                return ModelReply(listOf(Part.Text("Recovered cleanly.")), StopReason.EndTurn, null)
            }
        }

        val end = AgentLoop(
            model,
            toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(github), McpConnection(fetch)), selfDiag = stubSelfDiag()),
            "BASE",
        ).run("Test server escalation")

        assertTrue(end is TaskState.Succeeded)
        assertEquals(3, attempts)
        // After second strike from github, tool_c was also dropped immediately without a 4th request!
        assertFalse(offeredPerAttempt[2].any { it.startsWith("mcp_github__") })
        assertTrue(offeredPerAttempt[2].contains("mcp_fetch__fetch"))
        assertTrue(offeredPerAttempt[2].contains("diag_health"))
    }

    @Test
    fun genericToolSchema400FallsBackToExcludingMcpToolsWhileKeepingBuiltInTools() = runTest {
        val everything = fakeEndpoint(
            "everything",
            "get_header_params" to """{"type":"object","properties":{"h":{"type":"string"}}}""",
        )
        val offeredPerAttempt = mutableListOf<List<String>>()
        val model = object : ChatModel {
            override val name = "gemini-4-argon"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                offeredPerAttempt += tools.map { it.name }
                if (tools.any { it.name.startsWith("mcp_") }) {
                    throw ModelError.Server(400, "Invalid JSON payload received: function_declarations schema is invalid")
                }
                return ModelReply(listOf(Part.Text("Excluded bad MCP tools and kept working.")), StopReason.EndTurn, null)
            }
        }

        val end = AgentLoop(
            model,
            toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(everything)), selfConfig = stubSelfConfig(), selfDiag = stubSelfDiag()),
            "BASE",
        ).run("Diagnose issue")

        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, offeredPerAttempt.size)
        assertFalse(offeredPerAttempt[1].any { it.startsWith("mcp_") })
        assertTrue(offeredPerAttempt[1].contains("settings_set"))
        assertTrue(offeredPerAttempt[1].contains("diag_health"))
    }

    @Test
    fun nonTool400AndProtectedToolsAreNeverExcluded() {
        val specs = listOf(
            ToolSpec("diag_health", "Health", """{"type":"object","properties":{}}"""),
            ToolSpec("settings_set", "Set", """{"type":"object","properties":{"key":{"type":"string"}}}"""),
            ToolSpec("mcp_github__push_files", "Push", """{"type":"object","properties":{"owner":{"type":"string"}}}"""),
        )
        val capOf: (String) -> String? = { if (it.startsWith("mcp_github__")) "mcp:github" else "general" }
        val isProtected: (String) -> Boolean = { it == "diag_health" || it == "settings_set" }

        // Non-tool 400 (thinking_level) must NOT trigger exclusion
        val thinkingErr = ModelError.Server(400, "Invalid value at 'generation_config.thinking_config.thinking_level'")
        assertTrue(ToolSchemaGuard.identifyOffendingTools(thinkingErr, specs, capOf, isProtected, emptySet()).isEmpty())

        // Even if an index points at protected diag_health (index 0), diag_health is NEVER excluded
        val protectedIdxErr = ModelError.Server(400, "Unknown name at 'tools[0].function_declarations[0].parameters'")
        val fallback = ToolSchemaGuard.identifyOffendingTools(protectedIdxErr, specs, capOf, isProtected, emptySet())
        assertFalse(fallback.any { it.name == "diag_health" || it.name == "settings_set" })

        // Pre-flight invalid JSON catches corrupt MCP tool schemas without touching protected tools
        val invalidSpecs = listOf(
            ToolSpec("diag_health", "Health", "not-json"),
            ToolSpec("mcp_broken__bad", "Bad", "{broken json"),
        )
        val invalid = ToolSchemaGuard.findInvalidJsonTools(invalidSpecs, capOf, isProtected)
        assertEquals(listOf("mcp_broken__bad"), invalid.map { it.name })
    }

    @Test
    fun failureClassifierRecognizesMissingRegistrationEndpointAndToolSchemaRejection() {
        val oauthClass = FailureClassifier.classify(
            "oauth_registration_unsupported: OAuth server metadata does not provide a registration_endpoint for dynamic client registration (RFC 7591).",
        )
        assertEquals(CauseClass.Authentication, oauthClass.cause)
        assertEquals(EvidenceConfidence.Confirmed, oauthClass.confidence)
        assertTrue(oauthClass.summary.contains("registration_endpoint"))
        assertTrue(oauthClass.manualAction.orEmpty().contains("token", ignoreCase = true))

        val schemaClass = FailureClassifier.classify(
            "Invalid JSON payload received. Unknown name \"x-mcp-header\" at 'tools[0].function_declarations[3].parameters': Cannot find field.",
        )
        assertEquals(CauseClass.Configuration, schemaClass.cause)
        assertEquals(EvidenceConfidence.Confirmed, schemaClass.confidence)
    }

    @Test
    fun answerMentionsExclusionsRequiresBothServerAndNonMcpToolsWhenBothExcluded() {
        val mixed = listOf(
            ToolSchemaGuard.ExcludedTool("mcp_github__push", serverId = "github", reason = "bad schema"),
            ToolSchemaGuard.ExcludedTool("plugin_custom_tool", serverId = null, reason = "bad schema"),
        )
        assertFalse(
            "Mentioning only MCP server must not hide missing non-MCP tool",
            ToolSchemaGuard.answerMentionsExclusions("Excluded incompatible tools from github due to schema.", mixed),
        )
        assertFalse(
            "Mentioning only non-MCP tool must not hide missing MCP server",
            ToolSchemaGuard.answerMentionsExclusions("Skipped plugin_custom_tool due to schema.", mixed),
        )
        assertTrue(
            "Mentioning both MCP server and non-MCP tool satisfies check",
            ToolSchemaGuard.answerMentionsExclusions(
                "Excluded incompatible tools from github and plugin_custom_tool due to schema.",
                mixed,
            ),
        )
    }
}
