package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Concurrency
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@Serializable
enum class HealthLevel(val wire: String) {
    Green("green"),
    Degraded("degraded"),
    Broken("broken"),
}

@Serializable
data class SubsystemHealth(
    val subsystem: String,
    val status: HealthLevel,
    val summary: String,
    val evidence: List<String> = emptyList(),
    val manualAction: String? = null,
)

@Serializable
data class HealthReport(
    val overall: HealthLevel,
    val generatedAtMs: Long,
    val paused: Boolean,
    val crashLoop: Boolean,
    val recentFailureCount24h: Int,
    val subsystems: List<SubsystemHealth>,
    val summary: String,
)

@Serializable
data class FailureRecord(
    val runId: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val outcome: String,
    val errorKind: String? = null,
    val failingStep: Int? = null,
    val failingTool: String? = null,
    val model: String? = null,
    val provider: String? = null,
    val subsystem: String,
    val origin: String? = null,
    val goalPreview: String,
    val errorDetail: String,
)

@Serializable
data class AuditCorrelation(
    val timestampMs: Long,
    val settingId: String,
    val settingName: String,
    val oldValue: String,
    val newValue: String,
    val outcome: String,
    val note: String = "",
)

@Serializable
data class RunDiagnosis(
    val runId: String,
    val goalPreview: String,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val outcome: String,
    val errorKind: String? = null,
    val model: String? = null,
    val provider: String? = null,
    val origin: String? = null,
    val stepsCompleted: Int = 0,
    val attempted: List<String> = emptyList(),
    val failurePoint: String,
    val errorDetails: List<String> = emptyList(),
    val relevantConfig: Map<String, String> = emptyMap(),
    val correlatedSettingsChanges: List<AuditCorrelation> = emptyList(),
    val relatedLogLines: List<String> = emptyList(),
    val causeClass: CauseClass,
    val confidence: EvidenceConfidence,
    val evidence: List<String> = emptyList(),
    val suggestedFix: String? = null,
    val manualAction: String? = null,
)

@Serializable
data class LogEntry(
    val source: String,
    val timestamp: String? = null,
    val level: String? = null,
    val line: String,
)

@Serializable
data class LogSearchResult(
    val query: String?,
    val windowHours: Int,
    val sourcesChecked: List<String>,
    val totalMatched: Int,
    val truncated: Boolean,
    val entries: List<LogEntry>,
)

@Serializable
data class ConnectionDiagnosis(
    val targetType: String,
    val targetId: String,
    val targetName: String,
    val enabled: Boolean,
    val state: String,
    val lastSuccessMs: Long? = null,
    val lastError: String? = null,
    val toolsCount: Int? = null,
    val causeClass: CauseClass,
    val confidence: EvidenceConfidence,
    val evidence: List<String> = emptyList(),
    val verifiedLive: Boolean = false,
    val settingsPathStatus: String? = null,
    val suggestedFix: String? = null,
    val manualAction: String? = null,
)

@Serializable
data class ConfigSnapshotEntry(
    val id: String,
    val name: String,
    val category: String,
    val value: String,
    val sensitivity: String,
    val effect: String,
)

@Serializable
data class ConfigSnapshotResult(
    val scope: String,
    val generatedAtMs: Long,
    val entries: List<ConfigSnapshotEntry>,
    val note: String? = null,
)

/**
 * Owner-only read-only self-debugging port (Phase 2 of issue #1472).
 *
 * Strictly read-only diagnostic queries plus live real-path connection verification.
 * All configuration mutations MUST go through Phase 1 [SelfConfig] / [SettingsRegistry].
 */
interface SelfDiag {
    /** Overall health check across all Mika subsystems. */
    suspend fun health(): HealthReport

    /** Recent failed or degraded runs, filterable by time window and subsystem. */
    suspend fun recentFailures(
        windowHours: Int = 24,
        subsystem: String? = null,
        limit: Int = 15,
    ): List<FailureRecord>

    /** Deep failure chain for [runId], or the most recent failed run when [runId] is null. */
    suspend fun diagnoseRun(runId: String? = null): RunDiagnosis?

    /** Bounded, redacted search over Mika's logs, crash records, and traces. */
    suspend fun searchLogs(
        query: String? = null,
        windowHours: Int = 24,
        limit: Int = 40,
        maxChars: Int = 8000,
    ): LogSearchResult

    /**
     * Per-MCP-server, per-channel, and per-provider connection state & failure classification.
     * When [verify] is true, runs the real Settings connection verification path (e.g.
     * `McpServerStore.test` updating live Settings `health`, or `ProviderStore.listModels`).
     */
    suspend fun diagnoseConnection(
        targetType: String? = null,
        targetId: String? = null,
        verify: Boolean = false,
    ): List<ConnectionDiagnosis>

    /** Safe redacted configuration snapshot built from Phase 1 [SettingsRegistry] reads. */
    suspend fun configSnapshot(scope: String = "all"): ConfigSnapshotResult
}

const val DIAG_HEALTH = "diag_health"
const val DIAG_FAILURES = "diag_failures"
const val DIAG_RUN = "diag_run"
const val DIAG_LOGS = "diag_logs"
const val DIAG_CONNECTION = "diag_connection"
const val DIAG_CONFIG_SNAPSHOT = "diag_config_snapshot"

private fun diagPort(ctx: ToolContext): SelfDiag =
    ctx.config.selfDiag ?: error("self-debugging tools are not offered in this run")

private fun clean(s: String): String = Redactor.text(s)

private fun JsonObjectBuilder.putClean(key: String, value: String?) {
    if (value != null) put(key, clean(value))
}

/** Overall subsystem health check. Read-only, owner-only. */
internal object DiagHealth : AgentTool {
    override val verb = Verb.DiagHealth
    override val label = "检查运行健康状态"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfDiag != null

    override val def = ToolDef(
        DIAG_HEALTH,
        Prompts.tool(DIAG_HEALTH),
        emptyMap(),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val report = diagPort(ctx).health()
        return ok {
            put("overall", report.overall.wire)
            put("generated_at_ms", report.generatedAtMs)
            put("paused", report.paused)
            put("crash_loop", report.crashLoop)
            put("recent_failures_24h", report.recentFailureCount24h)
            put("summary", clean(report.summary))
            putJsonArray("subsystems") {
                report.subsystems.forEach { s ->
                    addJsonObject {
                        put("subsystem", s.subsystem)
                        put("status", s.status.wire)
                        put("summary", clean(s.summary))
                        if (s.evidence.isNotEmpty()) {
                            putJsonArray("evidence") { s.evidence.forEach { add(clean(it)) } }
                        }
                        s.manualAction?.let { put("manual_action", clean(it)) }
                    }
                }
            }
        }
    }
}

/** List recent failed or degraded runs. Read-only, owner-only. */
internal object DiagFailures : AgentTool {
    override val verb = Verb.DiagFailures
    override val label = "查看近期失败记录"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfDiag != null

    override val def = ToolDef(
        DIAG_FAILURES,
        Prompts.tool(DIAG_FAILURES),
        mapOf(
            "window_hours" to int("Look back window in hours (1-168, default 24).", min = 1, max = 168),
            "subsystem" to str("Optional subsystem filter (e.g. models, mcp, phone, channels, schedules, web, sandbox)."),
            "limit" to int("Maximum number of failures to return (1-50, default 15).", min = 1, max = 50),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val windowHours = a.int("window_hours", 1, 168) ?: 24
        val subsystem = a.str("subsystem")
        val limit = a.int("limit", 1, 50) ?: 15
        val rows = diagPort(ctx).recentFailures(windowHours, subsystem, limit)
        return ok {
            put("window_hours", windowHours)
            subsystem?.let { put("subsystem", it) }
            put("count", rows.size)
            putJsonArray("failures") {
                rows.forEach { r ->
                    addJsonObject {
                        put("run_id", r.runId)
                        put("started_at_ms", r.startedAtMs)
                        r.endedAtMs?.let { put("ended_at_ms", it) }
                        put("outcome", r.outcome)
                        putClean("error_kind", r.errorKind)
                        r.failingStep?.let { put("failing_step", it) }
                        putClean("failing_tool", r.failingTool)
                        putClean("model", r.model)
                        putClean("provider", r.provider)
                        put("subsystem", r.subsystem)
                        putClean("origin", r.origin)
                        put("goal", clean(r.goalPreview))
                        put("error", clean(r.errorDetail))
                    }
                }
            }
        }
    }
}

/** Deep failure-chain diagnosis for one run (or the latest failed run). Read-only, owner-only. */
internal object DiagRun : AgentTool {
    override val verb = Verb.DiagRun
    override val label = "诊断任务运行"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfDiag != null

    override val def = ToolDef(
        DIAG_RUN,
        Prompts.tool(DIAG_RUN),
        mapOf(
            "run_id" to str("Specific run ID from diag_failures. Omit to diagnose the most recent failed or degraded run."),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runId = a.str("run_id")
        val diag = diagPort(ctx).diagnoseRun(runId)
            ?: return fail(
                "not_found",
                if (runId != null) "Run '$runId' was not found in recent run records."
                else "No recent failed or degraded runs were found.",
            )
        return ok {
            put("run_id", diag.runId)
            put("goal", clean(diag.goalPreview))
            put("started_at_ms", diag.startedAtMs)
            diag.endedAtMs?.let { put("ended_at_ms", it) }
            put("outcome", diag.outcome)
            putClean("error_kind", diag.errorKind)
            putClean("model", diag.model)
            putClean("provider", diag.provider)
            putClean("origin", diag.origin)
            put("steps_completed", diag.stepsCompleted)
            put("failure_point", clean(diag.failurePoint))
            put("cause_class", diag.causeClass.wire)
            put("confidence", diag.confidence.wire)
            putJsonArray("attempted") { diag.attempted.forEach { add(clean(it)) } }
            putJsonArray("error_details") { diag.errorDetails.forEach { add(clean(it)) } }
            putJsonObject("relevant_config") {
                diag.relevantConfig.forEach { (k, v) -> put(k, clean(v)) }
            }
            putJsonArray("correlated_settings_changes") {
                diag.correlatedSettingsChanges.forEach { c ->
                    addJsonObject {
                        put("timestamp_ms", c.timestampMs)
                        put("setting_id", c.settingId)
                        put("setting_name", clean(c.settingName))
                        put("old_value", clean(c.oldValue))
                        put("new_value", clean(c.newValue))
                        put("outcome", c.outcome)
                        if (c.note.isNotBlank()) put("note", clean(c.note))
                    }
                }
            }
            if (diag.relatedLogLines.isNotEmpty()) {
                putJsonArray("related_logs") { diag.relatedLogLines.forEach { add(clean(it)) } }
            }
            putJsonArray("evidence") { diag.evidence.forEach { add(clean(it)) } }
            putClean("suggested_fix", diag.suggestedFix)
            putClean("manual_action", diag.manualAction)
        }
    }
}

/** Bounded, redacted log & trace search. Read-only, owner-only. */
internal object DiagLogs : AgentTool {
    override val verb = Verb.DiagLogs
    override val label = "检索 Mika 日志"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfDiag != null

    override val def = ToolDef(
        DIAG_LOGS,
        Prompts.tool(DIAG_LOGS),
        mapOf(
            "query" to str("Optional keyword or error text to filter log/crash/trace entries (case-insensitive)."),
            "window_hours" to int("Look back window in hours (1-168, default 24).", min = 1, max = 168),
            "limit" to int("Maximum matching entries to return (1-80, default 40).", min = 1, max = 80),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val query = a.str("query")
        val windowHours = a.int("window_hours", 1, 168) ?: 24
        val limit = a.int("limit", 1, 80) ?: 40
        val res = diagPort(ctx).searchLogs(query, windowHours, limit, MAX_OUTPUT_CHARS)
        return ok {
            query?.let { put("query", it) }
            put("window_hours", res.windowHours)
            putJsonArray("sources_checked") { res.sourcesChecked.forEach { add(it) } }
            put("total_matched", res.totalMatched)
            put("returned", res.entries.size)
            put("truncated", res.truncated)
            putJsonArray("entries") {
                res.entries.forEach { e ->
                    addJsonObject {
                        put("source", e.source)
                        e.timestamp?.let { put("timestamp", it) }
                        e.level?.let { put("level", it) }
                        put("line", clean(e.line))
                    }
                }
            }
        }
    }

    private const val MAX_OUTPUT_CHARS = 8000
}

/** Per-MCP-server, per-channel, and per-provider connection diagnosis & real-path verification. Read-only, owner-only. */
internal object DiagConnection : AgentTool {
    override val verb = Verb.DiagConnection
    override val label = "诊断连接状态"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfDiag != null

    override val def = ToolDef(
        DIAG_CONNECTION,
        Prompts.tool(DIAG_CONNECTION),
        mapOf(
            "target_type" to str("Optional filter: mcp, provider, or channel. Omit to inspect all."),
            "target_id" to str("Optional specific server/provider/channel ID or name."),
            "verify" to bool("When true, runs the real live connection check path (same path Settings UI shows) to refresh connection state. Respects probe rate limit (max 3 per target per run)."),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val targetType = a.str("target_type")?.lowercase()
        if (targetType != null && targetType !in setOf("mcp", "provider", "channel", "all")) {
            return fail("invalid_target_type", "target_type must be one of: mcp, provider, channel, all.")
        }
        val effectiveType = targetType?.takeIf { it != "all" }
        val targetId = a.str("target_id")
        val verify = a.bool("verify", false)
        if (verify) {
            val run = ctx.config.runSpec
            if (run != null && !OriginAccessPolicy().resolve(run, conditionCheck = false).isOwner) {
                return fail("owner_required", "Only the owner can start live connection checks. Use verify=false to read status.")
            }
            val probeKey = "${effectiveType ?: "all"}:${targetId ?: "*"}"
            when (val decision = ctx.fixTracker.recordProbeAttempt(probeKey)) {
                is AttemptDecision.LimitReached -> return fail("probe_limit_reached", decision.message)
                is AttemptDecision.Allowed -> Unit
            }
        }
        val items = diagPort(ctx).diagnoseConnection(effectiveType, targetId, verify)
        return ok {
            effectiveType?.let { put("target_type", it) }
            targetId?.let { put("target_id", it) }
            put("verified_live", items.isNotEmpty() && items.all { it.verifiedLive })
            put("count", items.size)
            putJsonArray("connections") {
                items.forEach { c ->
                    addJsonObject {
                        put("target_type", c.targetType)
                        put("target_id", c.targetId)
                        put("target_name", clean(c.targetName))
                        put("enabled", c.enabled)
                        put("state", c.state)
                        c.lastSuccessMs?.let { put("last_success_ms", it) }
                        putClean("last_error", c.lastError)
                        c.toolsCount?.let { put("tools_count", it) }
                        put("cause_class", c.causeClass.wire)
                        put("confidence", c.confidence.wire)
                        put("verified_live", c.verifiedLive)
                        putClean("settings_path_status", c.settingsPathStatus)
                        if (c.evidence.isNotEmpty()) {
                            putJsonArray("evidence") { c.evidence.forEach { add(clean(it)) } }
                        }
                        putClean("suggested_fix", c.suggestedFix)
                        putClean("manual_action", c.manualAction)
                    }
                }
            }
        }
    }
}

/** Safe redacted configuration snapshot built from Phase 1 settings registry reads. Read-only, owner-only. */
internal object DiagConfigSnapshot : AgentTool {
    override val verb = Verb.DiagConfigSnapshot
    override val label = "读取配置快照"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) =
        ctx.config.selfDiag != null && ctx.config.selfConfig != null && ctx.config.selfConfig !is WriteOnlySelfConfig

    override val def = ToolDef(
        DIAG_CONFIG_SNAPSHOT,
        Prompts.tool(DIAG_CONFIG_SNAPSHOT),
        mapOf(
            "scope" to str("Category or domain to snapshot (e.g. models, credentials, mcp, channels, schedules, phone, pause, sandbox, network, all). Default: all."),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val scope = a.str("scope")?.takeIf { it.isNotBlank() } ?: "all"
        val snap = diagPort(ctx).configSnapshot(scope)
        return ok {
            put("scope", snap.scope)
            put("generated_at_ms", snap.generatedAtMs)
            put("count", snap.entries.size)
            putClean("note", snap.note)
            putJsonArray("settings") {
                snap.entries.forEach { e ->
                    addJsonObject {
                        put("id", e.id)
                        put("name", clean(e.name))
                        put("category", e.category)
                        put("value", clean(e.value))
                        put("sensitivity", e.sensitivity)
                        put("effect", e.effect)
                    }
                }
            }
        }
    }
}
