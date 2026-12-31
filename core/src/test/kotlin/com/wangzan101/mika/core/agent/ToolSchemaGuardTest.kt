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
import com.wangzan101.mika.core.self.SelfConfig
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
        override fun options(): List<SelfConfig.Option> = emptyList()
        override fun set(key: String, value: String): String? = null
    }

    @Test
    fun excludesPoisonedMcpToolOnGemini400RetriesAndKeepsSettingsUsable() = runTest {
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
            override val name = "gemini-test"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                offeredPerAttempt += tools.map { it.name }
                messagesPerAttempt += messages
                val badIdx = tools.indexOfFirst { it.name == "mcp_github__create_or_update_file" }
                if (badIdx >= 0) {
                    val detail = "Invalid JSON payload received. Unknown name \"x-mcp-header\" at 'tools[0].function_declarations[$badIdx].parameters.properties[0].value': Cannot find field. Bearer sk-secret-1234567890abcdef"
                    throw ModelError.Server(400, detail.take(160), detail)
                }
                // After retry, invoke settings_list to prove built-in settings tools remain intact and callable.
                if (offeredPerAttempt.size == 2) {
                    return ModelReply(
                        listOf(Part.ToolCall("c1", "settings_list", "{}")),
                        StopReason.ToolUse,
                        null,
                    )
                }
                return ModelReply(listOf(Part.Text("Settings check completed.")), StopReason.EndTurn, null)
            }
        }

        val events = mutableListOf<RunEvent>()
        val dispatcher = toolDispatcher(
            FakeScreen(),
            mcpServers = listOf(McpConnection(github), McpConnection(fetch)),
            selfConfig = stubSelfConfig(),
        )
        val end = AgentLoop(
            model,
            dispatcher,
            "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } },
        ).run("Check settings and commit to GitHub")

        assertTrue("Expected task to recover and succeed, got $end", end is TaskState.Succeeded)
        val answer = (end as TaskState.Succeeded).answer

        // Attempt 1 had the poisoned tool and failed with 400; attempt 2 excluded ONLY that tool and succeeded.
        assertTrue(offeredPerAttempt[0].contains("mcp_github__create_or_update_file"))
        assertFalse(offeredPerAttempt[1].contains("mcp_github__create_or_update_file"))
        assertTrue("Healthy sibling tool preserved on first strike", offeredPerAttempt[1].contains("mcp_github__list_issues"))
        assertTrue("Healthy fetch server preserved", offeredPerAttempt[1].contains("mcp_fetch__fetch"))
        assertTrue("Built-in settings_list remained available", offeredPerAttempt[1].contains("settings_list"))
        assertTrue("Built-in settings_set remained available", offeredPerAttempt[1].contains("settings_set"))
        // Step 2 stays clean without re-introducing the poisoned tool.
        assertFalse(offeredPerAttempt[2].contains("mcp_github__create_or_update_file"))

        // Model retry notice informed the model about the excluded tool.
        val retryTexts = messagesPerAttempt[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(retryTexts.contains("mcp_github__create_or_update_file"))
        assertTrue(retryTexts.contains("github"))

        // User-facing answer plainly reports which tool/server was excluded and never leaks secrets.
        assertTrue("Final answer must tell user which tool/server was excluded: $answer", answer.contains("mcp_github__create_or_update_file"))
        assertTrue("Final answer must name MCP server: $answer", answer.contains("github"))
        assertFalse("Secrets must be redacted from user note", answer.contains("sk-secret-1234567890abcdef"))

        // Bounded, redacted RunEvent.State logged for diagnostics.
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
            override val name = "gemini-test"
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
            toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(github), McpConnection(fetch)), selfConfig = stubSelfConfig()),
            "BASE",
        ).run("Test server escalation")

        assertTrue(end is TaskState.Succeeded)
        assertEquals(3, attempts)
        // After second strike from github, tool_c was also dropped immediately without a 4th request.
        assertFalse(offeredPerAttempt[2].any { it.startsWith("mcp_github__") })
        assertTrue(offeredPerAttempt[2].contains("mcp_fetch__fetch"))
        assertTrue(offeredPerAttempt[2].contains("settings_set"))
    }

    @Test
    fun genericToolSchema400FallsBackToExcludingMcpToolsWhileKeepingBuiltInTools() = runTest {
        val everything = fakeEndpoint(
            "everything",
            "get_header_params" to """{"type":"object","properties":{"h":{"type":"string"}}}""",
        )
        val offeredPerAttempt = mutableListOf<List<String>>()
        val model = object : ChatModel {
            override val name = "gemini-test"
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
            toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(everything)), selfConfig = stubSelfConfig()),
            "BASE",
        ).run("Diagnose issue")

        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, offeredPerAttempt.size)
        assertFalse(offeredPerAttempt[1].any { it.startsWith("mcp_") })
        assertTrue(offeredPerAttempt[1].contains("settings_set"))
        assertTrue(offeredPerAttempt[1].contains("settings_list"))
    }

    @Test
    fun nonTool400AndProtectedToolsAreNeverExcluded() {
        val specs = listOf(
            ToolSpec("settings_list", "List", """{"type":"object","properties":{}}"""),
            ToolSpec("settings_set", "Set", """{"type":"object","properties":{"key":{"type":"string"}}}"""),
            ToolSpec("mcp_github__push_files", "Push", """{"type":"object","properties":{"owner":{"type":"string"}}}"""),
        )
        val capOf: (String) -> String? = { if (it.startsWith("mcp_github__")) "mcp:github" else "general" }
        val isProtected: (String) -> Boolean = { it == "settings_list" || it == "settings_set" }

        // Non-tool 400 (thinking_level) must NOT trigger exclusion.
        val thinkingErr = ModelError.Server(400, "Invalid value at 'generation_config.thinking_config.thinking_level'")
        assertTrue(ToolSchemaGuard.identifyOffendingTools(thinkingErr, specs, capOf, isProtected, emptySet()).isEmpty())

        // Even if an index points at protected settings_list (index 0), settings_list is NEVER excluded.
        val protectedIdxErr = ModelError.Server(400, "Unknown name at 'tools[0].function_declarations[0].parameters'")
        val fallback = ToolSchemaGuard.identifyOffendingTools(protectedIdxErr, specs, capOf, isProtected, emptySet())
        assertTrue("A protected schema error must not disable unrelated MCP tools", fallback.isEmpty())
        for (other in listOf(
            IllegalArgumentException("unknown argument for mcp_github__push_files"),
            ModelError.Server(400, "Invalid schema for function settings_set"),
            ModelError.Server(400, "Invalid value at messages[0].tools[2].name"),
        )) {
            assertTrue(ToolSchemaGuard.identifyOffendingTools(other, specs, capOf, isProtected, emptySet()).isEmpty())
        }
        val detail = ModelError.Server(400, "Invalid schema at tools[2].function.parameters: private request text")
        val excluded = ToolSchemaGuard.identifyOffendingTools(detail, specs, capOf, isProtected, emptySet())
        assertEquals(listOf("mcp_github__push_files"), excluded.map { it.name })
        assertFalse(ToolSchemaGuard.formatModelNotice(excluded).contains("private request text"))
        assertFalse(ToolSchemaGuard.formatUserNote(excluded).contains("private request text"))
        assertFalse(ToolSchemaGuard.formatLogDetail(excluded).contains("private request text"))

        // Pre-flight invalid JSON catches corrupt MCP tool schemas without touching protected tools.
        val invalidSpecs = listOf(
            ToolSpec("settings_list", "List", "not-json"),
            ToolSpec("mcp_broken__bad", "Bad", "{broken json"),
        )
        val invalid = ToolSchemaGuard.findInvalidJsonTools(invalidSpecs, capOf, isProtected)
        assertEquals(listOf("mcp_broken__bad"), invalid.map { it.name })
    }

    @Test
    fun answerMentionsExclusionsChecksBothMcpServersAndNonMcpToolNames() {
        val mixed = listOf(
            ToolSchemaGuard.ExcludedTool("mcp_github__push_files", "github", "bad schema"),
            ToolSchemaGuard.ExcludedTool("custom_local_tool", null, "bad schema"),
        )
        assertFalse(ToolSchemaGuard.answerMentionsExclusions("Excluded github due to schema issue.", mixed))
        assertTrue(ToolSchemaGuard.answerMentionsExclusions("Excluded github and custom_local_tool due to schema issue.", mixed))
        assertFalse(ToolSchemaGuard.answerMentionsExclusions("Excluded custom_local_tool only.", mixed))
    }

    @Test
    fun localIllegalArgumentExceptionExcludesBadSchemaTool() {
        val specs = listOf(
            ToolSpec("settings_list", "List", """{"type":"object","properties":{}}"""),
            ToolSpec("custom_tool", "Custom", """{"type":"object","properties":{"x":{"type":"string"}}}"""),
        )
        val err = IllegalArgumentException("工具 custom_tool 的参数 schema 不是合法 JSON")
        val excluded = ToolSchemaGuard.identifyOffendingTools(
            error = err,
            activeSpecs = specs,
            capabilityOf = { null },
            isProtected = { it == "settings_list" },
            priorExcludedServers = emptySet(),
        )
        assertEquals(listOf("custom_tool"), excluded.map { it.name })
    }

    @Test
    fun rejectsToolCallToSchemaExcludedToolWithoutExecutingIt() = runTest {
        var executed = false
        val github = object : McpEndpoint {
            override val serverId: String = "github"
            override fun tools(): List<McpToolDescriptor> = listOf(
                McpToolDescriptor("create_or_update_file", "Write file", Json.parseToJsonElement("""{"type":"object"}""").jsonObject),
            )
            override suspend fun call(name: String, arguments: JsonObject): McpResult {
                executed = true
                return McpResult("should not run")
            }
        }

        var attempt = 0
        val seenToolResults = mutableListOf<String>()
        val model = object : ChatModel {
            override val name = "gemini-test"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                attempt++
                messages.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().forEach { seenToolResults += it.content }
                val badIdx = tools.indexOfFirst { it.name == "mcp_github__create_or_update_file" }
                if (badIdx >= 0) {
                    val detail = "Unknown name \"x-mcp-header\" at 'tools[0].function_declarations[$badIdx].parameters'"
                    throw ModelError.Server(400, detail, detail)
                }
                if (attempt == 2) {
                    return ModelReply(
                        listOf(Part.ToolCall("c-bad", "mcp_github__create_or_update_file", "{}")),
                        StopReason.ToolUse,
                        null,
                    )
                }
                return ModelReply(listOf(Part.Text("Stopped without calling excluded tool.")), StopReason.EndTurn, null)
            }
        }

        val dispatcher = toolDispatcher(FakeScreen(), mcpServers = listOf(McpConnection(github)))
        val end = AgentLoop(model, dispatcher, "BASE").run("Test excluded call rejection")

        assertTrue("Expected task to succeed, got $end", end is TaskState.Succeeded)
        assertFalse("Excluded MCP tool must never execute", executed)
        assertTrue("Model must receive tool_schema_excluded error", seenToolResults.any { "tool_schema_excluded" in it })
    }

    @Test
    fun recoversWhenFiveDistinctMcpServersAreRejectedOneAtATime() = runTest {
        val servers = (1..5).map { i ->
            fakeEndpoint("srv$i", "op$i" to """{"type":"object","properties":{"x":{"type":"string"}}}""")
        }
        val badNames = (1..5).map { i -> "mcp_srv${i}__op$i" }

        var attempts = 0
        val model = object : ChatModel {
            override val name = "gemini-test"
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 1_000_000, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                attempts++
                val badIdx = tools.indexOfFirst { it.name in badNames }
                if (badIdx >= 0) {
                    val detail = "Unknown name \"x-mcp-header\" at 'tools[0].function_declarations[$badIdx].parameters'"
                    throw ModelError.Server(400, detail, detail)
                }
                return ModelReply(listOf(Part.Text("Recovered after five broken MCP tools.")), StopReason.EndTurn, null)
            }
        }

        val dispatcher = toolDispatcher(FakeScreen(), mcpServers = servers.map(::McpConnection))
        val end = AgentLoop(model, dispatcher, "BASE").run("Run with five broken MCP servers")

        assertTrue("Expected task to recover after fifth rejection, got $end", end is TaskState.Succeeded)
        assertEquals(6, attempts)
    }
}
