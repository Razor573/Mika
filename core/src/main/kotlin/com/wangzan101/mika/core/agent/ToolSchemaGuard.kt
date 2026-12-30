package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/**
 * Guards model requests against poisoned or invalid tool declarations (most commonly third-party MCP tools)
 * so a single bad schema can never brick Mika on step 0:
 * - Pre-validates tool JSON schemas before sending.
 * - Parses provider HTTP 400/422 tool-declaration rejections (Vertex/Gemini function_declarations[i],
 *   OpenAI/Anthropic tools[i] / tools.i, explicit tool names, or generic tool-schema rejections).
 * - Excludes the offending tool (or escalates to the offending MCP server on a second strike from the same server)
 *   while NEVER excluding core self-configuration, self-debugging, or termination tools.
 * - Formats bounded, secret-redacted diagnostic log details, model notices, and plain user-facing summaries.
 */
internal object ToolSchemaGuard {
    const val EVENT_KIND = "tool_schema_excluded"
    const val MAX_SCHEMA_RETRIES = 4

    /** Core diagnostic, self-configuration, and completion verbs that must remain usable even under MCP failure. */
    val PROTECTED_VERBS: Set<Verb> = setOf(
        Verb.SettingsList,
        Verb.SettingsSearch,
        Verb.SettingsGet,
        Verb.SettingsSet,
        Verb.DiagHealth,
        Verb.DiagFailures,
        Verb.DiagRun,
        Verb.DiagLogs,
        Verb.DiagConnection,
        Verb.DiagConfigSnapshot,
        Verb.EndNotDone,
    )

    data class ExcludedTool(
        val name: String,
        val serverId: String?,
        val reason: String,
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val GEMINI_DECL_INDEX = Regex("""(?:function_declarations|functionDeclarations)\[(\d+)]""")
    private val GENERIC_TOOL_INDEX = Regex("""\btools(?:\[(\d+)]|\.(\d+))\.(?:function|input_schema|parameters|name|description|schema)\b""")
    private val BARE_TOOL_INDEX = Regex("""\btools\[(\d+)]""")
    private val LOCAL_BAD_JSON_TOOL = Regex("""工具\s+(\S+)\s+的参数\s+schema""")

    private val NON_TOOL_ERROR_MARKERS = listOf(
        "thinking_level",
        "thinking_config",
        "generation_config",
        "safety_settings",
        "api key not valid",
        "api_key_invalid",
        "contents[",
        "messages[",
        "system_instruction",
        "systeminstruction",
    )

    /** Pre-flight JSON validation: catches corrupt non-JSON / non-object tool schemas before calling any adapter. */
    fun findInvalidJsonTools(
        specs: List<ToolSpec>,
        capabilityOf: (String) -> String?,
        isProtected: (String) -> Boolean,
    ): List<ExcludedTool> {
        val out = mutableListOf<ExcludedTool>()
        for (spec in specs) {
            if (isProtected(spec.name)) continue
            val parsed = runCatching { json.parseToJsonElement(spec.parametersJsonSchema) }.getOrNull()
            if (parsed !is JsonObject) {
                out += ExcludedTool(
                    name = spec.name,
                    serverId = mcpServerId(spec.name, capabilityOf(spec.name)),
                    reason = "invalid JSON schema",
                )
            }
        }
        return out
    }

    /**
     * Identifies tool(s) to exclude after a local schema serialization error or provider HTTP 400/422 rejection.
     * Returns empty list when the error is unrelated to tool declarations (so normal error handling proceeds).
     */
    fun identifyOffendingTools(
        error: Throwable,
        activeSpecs: List<ToolSpec>,
        capabilityOf: (String) -> String?,
        isProtected: (String) -> Boolean,
        priorExcludedServers: Set<String>,
    ): List<ExcludedTool> {
        if (activeSpecs.isEmpty()) return emptyList()

        // Local adapter IllegalArgumentException (e.g. GeminiCodec.toolJson / ChatAdapter.schemaOf)
        if (error is IllegalArgumentException) {
            val raw = scrubReason(error.message.orEmpty())
            val named = LOCAL_BAD_JSON_TOOL.find(raw)?.groupValues?.getOrNull(1)
            val target = named?.let { n -> activeSpecs.firstOrNull { it.name == n } }
                ?: activeSpecs.firstOrNull { !isProtected(it.name) && it.name in raw }
            if (target != null && !isProtected(target.name)) {
                return listOf(ExcludedTool(target.name, mcpServerId(target.name, capabilityOf(target.name)), raw))
            }
            return emptyList()
        }

        if (error !is ModelError.Server || error.status !in setOf(400, 422)) return emptyList()
        val rawDetail = error.diagnosticDetail?.takeIf { it.isNotBlank() }
            ?: error.detail?.takeIf { it.isNotBlank() }
            ?: error.message.orEmpty()
        if (rawDetail.isBlank()) return emptyList()

        val low = rawDetail.lowercase(Locale.ROOT)
        if (!looksLikeToolDeclarationError(low)) return emptyList()
        val reason = scrubReason(rawDetail)

        // 1. Exact declaration index in Vertex/Gemini (`function_declarations[N]` / `functionDeclarations[N]`)
        //    or OpenAI/Anthropic (`tools[N].function...` / `tools.N.input_schema...`).
        val indexed = extractToolIndex(rawDetail)?.let { activeSpecs.getOrNull(it) }
        if (indexed != null && !isProtected(indexed.name)) {
            return expandForTarget(indexed, activeSpecs, capabilityOf, isProtected, priorExcludedServers, reason)
        }

        // 2. Explicit tool name cited inside the error body (prefer longest / MCP names first).
        val byName = activeSpecs
            .filterNot { isProtected(it.name) }
            .sortedByDescending { it.name.length }
            .firstOrNull { spec -> containsIdentifier(rawDetail, spec.name) }
        if (byName != null) {
            return expandForTarget(byName, activeSpecs, capabilityOf, isProtected, priorExcludedServers, reason)
        }

        // 3. Generic tool-declaration rejection without a specific index or name: drop MCP tools as a safe fallback
        //    while preserving all built-in tools (including settings_* and diag_*).
        val mcpTools = activeSpecs.filter { spec ->
            !isProtected(spec.name) && isMcpTool(spec.name, capabilityOf(spec.name))
        }
        if (mcpTools.isNotEmpty()) {
            return mcpTools.map { spec ->
                ExcludedTool(spec.name, mcpServerId(spec.name, capabilityOf(spec.name)), reason)
            }
        }
        return emptyList()
    }

    /**
     * Excludes the single offending tool on first failure; if that same MCP server triggers a second
     * schema rejection in the same run, excludes all remaining tools from that server to avoid N retries.
     */
    private fun expandForTarget(
        target: ToolSpec,
        activeSpecs: List<ToolSpec>,
        capabilityOf: (String) -> String?,
        isProtected: (String) -> Boolean,
        priorExcludedServers: Set<String>,
        reason: String,
    ): List<ExcludedTool> {
        val cap = capabilityOf(target.name)
        val serverId = mcpServerId(target.name, cap)
        if (serverId != null && serverId in priorExcludedServers) {
            val sameServer = activeSpecs.filter { spec ->
                !isProtected(spec.name) && mcpServerId(spec.name, capabilityOf(spec.name)) == serverId
            }
            if (sameServer.isNotEmpty()) {
                return sameServer.map { ExcludedTool(it.name, serverId, reason) }
            }
        }
        return listOf(ExcludedTool(target.name, serverId, reason))
    }

    internal fun extractToolIndex(detail: String): Int? {
        GEMINI_DECL_INDEX.find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        GENERIC_TOOL_INDEX.find(detail)?.let { match ->
            val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }
            raw.toIntOrNull()?.let { return it }
        }
        // Only fall back to bare `tools[N]` when this is NOT a Gemini `tools[0].function_declarations[...]` wrapper.
        if (!detail.contains("function_declarations", ignoreCase = true) &&
            !detail.contains("functionDeclarations", ignoreCase = true)
        ) {
            BARE_TOOL_INDEX.find(detail)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun looksLikeToolDeclarationError(low: String): Boolean {
        val hasExplicitToolPath =
            "function_declarations" in low ||
                "functiondeclarations" in low ||
                "input_schema" in low ||
                "invalid_function_parameters" in low ||
                GENERIC_TOOL_INDEX.containsMatchIn(low) ||
                BARE_TOOL_INDEX.containsMatchIn(low)
        if (hasExplicitToolPath) return true

        if (NON_TOOL_ERROR_MARKERS.any { it in low }) return false

        val mentionsSchema = "schema" in low || "parameters" in low || "properties" in low
        val mentionsRejection = "unknown name" in low ||
            "cannot find field" in low ||
            "invalid json payload" in low ||
            "invalid schema" in low ||
            "unsupported" in low ||
            "invalid value" in low ||
            "missing field" in low
        val mentionsTool = "tool" in low || "function" in low
        return mentionsSchema && mentionsRejection && mentionsTool
    }

    private fun containsIdentifier(text: String, name: String): Boolean {
        if (name.length < 3 || name !in text) return false
        var start = text.indexOf(name)
        while (start >= 0) {
            val beforeOk = start == 0 || !isIdentChar(text[start - 1])
            val end = start + name.length
            val afterOk = end == text.length || !isIdentChar(text[end])
            if (beforeOk && afterOk) return true
            start = text.indexOf(name, start + 1)
        }
        return false
    }

    private fun isIdentChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private fun isMcpTool(toolName: String, capability: String?): Boolean =
        capability?.startsWith("mcp:") == true || toolName.startsWith("mcp_")

    internal fun mcpServerId(toolName: String, capability: String?): String? {
        if (capability != null && capability.startsWith("mcp:")) {
            return capability.removePrefix("mcp:").takeIf { it.isNotBlank() }
        }
        if (toolName.startsWith("mcp_")) {
            val rest = toolName.removePrefix("mcp_")
            val sep = rest.indexOf("__")
            if (sep > 0) return rest.substring(0, sep)
        }
        return null
    }

    private fun scrubReason(raw: String): String =
        Redactor.text(raw).replace(Regex("\\s+"), " ").trim().takeWhole(220)

    /** Bounded, secret-redacted diagnostic summary for RunEvent.State("tool_schema_excluded", ...). */
    fun formatLogDetail(exclusions: List<ExcludedTool>): String {
        val grouped = exclusions.groupBy { it.serverId }
        val targets = grouped.entries.joinToString("; ") { (server, items) ->
            val names = items.take(4).joinToString(",") { it.name } +
                if (items.size > 4) ",+${items.size - 4} more" else ""
            if (server != null) "server=$server tools=[$names]" else "tools=[$names]"
        }
        val reason = exclusions.firstOrNull()?.reason.orEmpty()
        return RunEvent.clip(Redactor.text("$targets | reason=$reason"))
    }

    /** Runtime notice injected into the retried model request so Mika knows immediately what was excluded. */
    fun formatModelNotice(exclusions: List<ExcludedTool>): String {
        val summary = describeExclusions(exclusions)
        return "[System notice — tool schema compatibility fallback] Excluded tool(s) for this request because the model provider rejected their schema: $summary. " +
            "Do not call the excluded tool(s); tell the user plainly which tool/server was excluded and why. " +
            "Built-in self-debugging (diag_*) and settings (settings_*) tools remain available if you need to inspect or disable the server."
    }

    /** Plain user-facing note appended to the final answer when the model did not already report the exclusion. */
    fun formatUserNote(exclusions: List<ExcludedTool>): String {
        val summary = describeExclusions(exclusions)
        return "Note: Excluded incompatible tool(s) from this request so the task could proceed: $summary."
    }

    /** Returns true if the final answer already mentions every excluded server (or tool) so we avoid duplicate notices. */
    fun answerMentionsExclusions(answer: String, exclusions: List<ExcludedTool>): Boolean {
        if (exclusions.isEmpty()) return true
        val low = answer.lowercase(Locale.ROOT)
        val servers = exclusions.mapNotNull { it.serverId }.distinct()
        val nonMcpTools = exclusions.filter { it.serverId == null }.map { it.name }.distinct()
        val serversOk = if (servers.isNotEmpty()) {
            servers.all { it.lowercase(Locale.ROOT) in low } &&
                ("exclud" in low || "skip" in low || "schema" in low || "兼容" in low || "排除" in low)
        } else {
            true
        }
        val nonMcpOk = nonMcpTools.all { it.lowercase(Locale.ROOT) in low }
        return serversOk && nonMcpOk
    }

    private fun describeExclusions(exclusions: List<ExcludedTool>): String {
        val grouped = exclusions.groupBy { it.serverId }
        val parts = grouped.entries.map { (server, items) ->
            val shown = items.take(5).joinToString(", ") { it.name } +
                if (items.size > 5) " (+${items.size - 5} more)" else ""
            val label = if (server != null) "MCP server '$server' ($shown)" else shown
            val reason = items.first().reason
            "$label — $reason"
        }
        return Redactor.text(parts.joinToString("; ")).takeWhole(480)
    }
}
