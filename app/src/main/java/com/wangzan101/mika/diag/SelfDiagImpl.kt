package com.wangzan101.mika.diag

import android.content.Context
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.model.ListFailure
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSummary
import com.wangzan101.mika.core.self.AuditCorrelation
import com.wangzan101.mika.core.self.CauseClass
import com.wangzan101.mika.core.self.ConfigSnapshotEntry
import com.wangzan101.mika.core.self.ConfigSnapshotResult
import com.wangzan101.mika.core.self.ConnectionDiagnosis
import com.wangzan101.mika.core.self.EvidenceConfidence
import com.wangzan101.mika.core.self.FailureClassifier
import com.wangzan101.mika.core.self.FailureRecord
import com.wangzan101.mika.core.self.HealthLevel
import com.wangzan101.mika.core.self.HealthReport
import com.wangzan101.mika.core.self.LogEntry
import com.wangzan101.mika.core.self.LogSearchResult
import com.wangzan101.mika.core.self.RunDiagnosis
import com.wangzan101.mika.core.self.SelfConfig
import com.wangzan101.mika.core.self.SelfDiag
import com.wangzan101.mika.core.self.SettingsAuditEntry
import com.wangzan101.mika.core.self.SubsystemHealth
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.record.RunRecordStore
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.ChannelInfo
import com.wangzan101.mika.settings.ChannelsSettingsPort
import com.wangzan101.mika.settings.DecisionHealthSnapshot
import com.wangzan101.mika.settings.DecisionSettings
import com.wangzan101.mika.settings.McpHealth
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.McpTestResult
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.MikaSettingsDeps
import com.wangzan101.mika.settings.PermissionLevel
import com.wangzan101.mika.settings.PermissionRow
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SettingsAuditLog
import com.wangzan101.mika.settings.SystemPermission
import com.wangzan101.mika.settings.SystemPermissions
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.SystemStatusMonitor
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.hasKey
import com.wangzan101.mika.settings.listModels
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.core.dictation.DictationAttemptRecord
import com.wangzan101.mika.core.dictation.DictationAttemptStore
import com.wangzan101.mika.voice.dictation.DictationController
import com.wangzan101.mika.voice.dictation.DictationHealthSnapshot
import java.io.File
import java.util.Locale

/** Read-only snapshot of phone accessibility, helper, pairing, and recovery state. */
data class PhoneHealthSnapshot(
    val accessibility: AccessibilityState = AccessibilityState.On,
    val helperStatus: BuiltinShellStatus = BuiltinShellStatus.Running,
    val wirelessPaired: Boolean = true,
    val wirelessDebugging: Boolean = true,
    val developerOptions: Boolean = true,
    val lastShellError: String? = null,
    val helperLaunchStage: String? = null,
)

/** Read-only storage, sandbox, and crash-loop snapshot. */
data class SystemStorageSnapshot(
    val freeBytes: Long = 2L shl 30,
    val sandboxStatus: SandboxStatus = SandboxStatus.Ready(network = true),
    val crashLoop: Boolean = false,
    val recentCrashes: List<CrashRecords.Entry> = emptyList(),
)

/** Read-only schedule snapshot including recent execution windows. */
data class ScheduleDiagSnapshot(
    val triggers: List<TriggerDefinition> = emptyList(),
    val windows: List<TriggerWindow> = emptyList(),
    val canScheduleExactly: Boolean = true,
)

/** Port for run record reading (real [RunRecordStore] in app, fake/temp in JVM unit tests). */
interface RunDiagPort {
    fun listSummaries(): List<RunSummary>
    fun summary(runId: String): RunSummary?
    fun events(runId: String): List<RunEvent>
    fun traceErrorSummary(runId: String): List<String> = emptyList()
}

/** Port for log & crash reading (real [MikaLog] + [CrashRecords] + [DetailedTraces] in app). */
interface LogDiagPort {
    fun readEntries(windowHours: Int): Pair<List<String>, List<LogEntry>>
}

/** Port for live provider connectivity verification (real [ProviderStore.listModels] in app). */
fun interface ProviderProbePort {
    suspend fun probe(provider: Provider): ModelListResult
}

/** Port for live MCP verification using the real Settings connection path ([McpServerStore.test]). */
interface McpDiagPort {
    fun servers(): List<McpServerConfig>
    fun health(): Map<String, McpHealth>
    fun hasSavedToken(id: String): Boolean
    fun hasOAuthTokens(id: String): Boolean
    fun packageAccepted(config: McpServerConfig): Boolean
    fun missingRequiredSecrets(config: McpServerConfig): List<String>
    suspend fun testViaSettingsPath(config: McpServerConfig): Result<McpTestResult>
}

/**
 * Aggregated read-only diagnostic dependencies for [SelfDiagImpl].
 * Every dependency is optional/injectable so JVM tests can simulate every failure class cleanly.
 */
data class MikaDiagDeps(
    val selfConfig: SelfConfig,
    val providers: ProviderStore? = null,
    val providerProbe: ProviderProbePort? = null,
    val mcp: McpDiagPort? = null,
    val channels: ChannelsSettingsPort? = null,
    val runs: RunDiagPort? = null,
    val logs: LogDiagPort? = null,
    val auditEntries: () -> List<SettingsAuditEntry> = { emptyList() },
    val isPaused: () -> Boolean = { false },
    val phoneHealth: () -> PhoneHealthSnapshot? = { null },
    val permissions: () -> List<PermissionRow> = { emptyList() },
    val schedules: () -> ScheduleDiagSnapshot = { ScheduleDiagSnapshot() },
    val storage: () -> SystemStorageSnapshot = { SystemStorageSnapshot() },
    val decision: (() -> DecisionHealthSnapshot)? = null,
    val dictation: (() -> DictationHealthSnapshot)? = null,
    val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        fun fromApp(context: Context, selfConfig: SelfConfig): MikaDiagDeps {
            val appCtx = context.applicationContext
            val app = appCtx as MikaApp
            val phone = PhoneServices.of(app)
            val settingsDeps = MikaSettingsDeps.fromApp(appCtx)
            return MikaDiagDeps(
                selfConfig = selfConfig,
                providers = app.providers,
                providerProbe = ProviderProbePort { p -> app.providers.listModels(p) },
                mcp = liveMcp(app.mcpServers),
                channels = settingsDeps.channels,
                runs = liveRuns(app),
                logs = liveLogs(app),
                auditEntries = { SettingsAuditLog.get(appCtx).recent(200) },
                isPaused = { MikaPause.get(appCtx).paused() },
                phoneHealth = { readPhoneHealth(app, phone) },
                permissions = { readPermissions(app, phone) },
                schedules = { readSchedules(appCtx) },
                storage = { readStorage(app) },
                decision = { DecisionSettings.get(appCtx).healthSnapshot() },
                dictation = { DictationController.shared(appCtx).healthSnapshot() },
            )
        }

        fun liveMcp(store: McpServerStore): McpDiagPort = object : McpDiagPort {
            override fun servers(): List<McpServerConfig> = store.servers.value
            override fun health(): Map<String, McpHealth> = store.health.value
            override fun hasSavedToken(id: String): Boolean = store.hasToken(id)
            override fun hasOAuthTokens(id: String): Boolean = store.oauthTokens(id) != null
            override fun packageAccepted(config: McpServerConfig): Boolean =
                config.presetSnapshot?.packageSpec?.let { store.packageAccepted(it) } ?: true

            override fun missingRequiredSecrets(config: McpServerConfig): List<String> {
                val snap = config.presetSnapshot ?: return emptyList()
                val saved = runCatching { store.secrets(config.id) }.getOrDefault(emptyMap())
                return snap.fields.filter { it.secret && it.required && saved[it.id].isNullOrBlank() }.map { it.id }
            }

            override suspend fun testViaSettingsPath(config: McpServerConfig): Result<McpTestResult> =
                store.test(config)
        }

        private fun liveRuns(app: MikaApp): RunDiagPort = object : RunDiagPort {
            override fun listSummaries(): List<RunSummary> = runCatching { app.runRecords.list() }.getOrDefault(emptyList())
            override fun summary(runId: String): RunSummary? = runCatching { app.runRecords.summary(runId) }.getOrNull()
            override fun events(runId: String): List<RunEvent> = runCatching { app.runRecords.events(runId) }.getOrDefault(emptyList())
            override fun traceErrorSummary(runId: String): List<String> = runCatching {
                val archive = app.detailedTraces.store.archive(runId) ?: return emptyList()
                archive.rows()
                    .filter { it.status.lowercase(Locale.ROOT) !in setOf("ok", "succeeded", "completed") }
                    .take(10)
                    .map { row ->
                        "trace span=${row.name} step=${row.step ?: "?"} attempt=${row.attempt ?: "?"} status=${row.status} (${row.durationMs}ms)"
                    }
            }.getOrDefault(emptyList())
        }

        private fun liveLogs(app: MikaApp): LogDiagPort = object : LogDiagPort {
            override fun readEntries(windowHours: Int): Pair<List<String>, List<LogEntry>> {
                val sources = mutableListOf<String>()
                val out = mutableListOf<LogEntry>()
                val seen = HashSet<String>()
                val cutoffMs = System.currentTimeMillis() - windowHours * 3_600_000L

                fun addEntry(source: String, line: String, ts: String? = null, level: String? = null) {
                    val clean = Redactor.text(line).trim()
                    if (clean.isEmpty()) return
                    val key = "$source|${clean.takeWhole(180)}"
                    if (seen.add(key)) out += LogEntry(source, ts, level, clean)
                }

                // 1. In-memory ring buffer (newest first after reversal).
                val ring = MikaLog.recent()
                if (ring.isNotEmpty()) {
                    sources += "mika_ring_log"
                    ring.asReversed().forEach { raw ->
                        val parsed = parseMikaLogLine(raw)
                        addEntry("mika_ring_log", raw, parsed.first, parsed.second)
                    }
                }

                // 2. Persisted log files (recent.log, previous.log, logcat.txt).
                MikaLog.files().forEach { file ->
                    val srcName = "log_file:${file.name}"
                    sources += srcName
                    runCatching {
                        file.readLines().takeLast(300).asReversed().forEach { raw ->
                            val parsed = parseMikaLogLine(raw)
                            addEntry(srcName, raw, parsed.first, parsed.second)
                        }
                    }
                }

                // 3. Crash & ANR / LowMemory records.
                val crashes = runCatching { CrashGuard.records(app).list() }.getOrDefault(emptyList())
                if (crashes.isNotEmpty()) {
                    sources += "crash_records"
                    crashes.filter { it.atMs >= cutoffMs }.forEach { entry ->
                        addEntry(
                            source = "crash_records",
                            line = "[${entry.kind.id}] process=${entry.process} ${entry.headline}",
                            ts = entry.atMs.toString(),
                            level = if (entry.kind == CrashRecords.Kind.LowMemory) "W" else "E",
                        )
                    }
                }

                // 4. Detailed traces (when enabled on debug/perf builds).
                runCatching {
                    val traceDir = File(app.noBackupFilesDir, "harness-traces")
                    val traceRunIds = traceDir.listFiles { f -> f.isDirectory }.orEmpty()
                        .sortedByDescending { it.lastModified() }
                        .take(10)
                        .map { it.name }
                    if (traceRunIds.isNotEmpty()) {
                        sources += "detailed_traces"
                        traceRunIds.forEach { traceRunId ->
                            val archive = app.detailedTraces.store.archive(traceRunId) ?: return@forEach
                            archive.rows()
                                .filter { it.status.lowercase(Locale.ROOT) !in setOf("ok", "succeeded", "completed") }
                                .take(5)
                                .forEach { row ->
                                    addEntry(
                                        source = "detailed_traces",
                                        line = "run=$traceRunId span=${row.name} step=${row.step ?: "?"} status=${row.status} (${row.durationMs}ms)",
                                        level = "W",
                                    )
                                }
                        }
                    }
                }

                return sources.distinct() to out
            }
        }

        private fun readPhoneHealth(app: MikaApp, phone: PhoneServices): PhoneHealthSnapshot? = runCatching {
            val status: SystemStatus = SystemStatusMonitor(app, phone.shellControl).status.value
            PhoneHealthSnapshot(
                accessibility = status.accessibility,
                helperStatus = status.builtinShell,
                wirelessPaired = status.wirelessPaired == true,
                wirelessDebugging = status.wirelessDebugging == true,
                developerOptions = status.developerOptions == true,
                lastShellError = phone.shellManager.engine.lastError,
                helperLaunchStage = phone.shellManager.lastHelperLaunchStage,
            )
        }.getOrNull()

        private fun readPermissions(app: MikaApp, phone: PhoneServices): List<PermissionRow> = runCatching {
            val status = SystemStatusMonitor(app, phone.shellControl).status.value
            SystemPermissions.read(app, status)
        }.getOrDefault(emptyList())

        private fun readSchedules(ctx: Context): ScheduleDiagSnapshot = runCatching {
            val snap = TriggerRuntime.snapshot(ctx)
            ScheduleDiagSnapshot(
                triggers = snap.triggers,
                windows = snap.windows,
                canScheduleExactly = TriggerRuntime.canScheduleExactly(ctx),
            )
        }.getOrDefault(ScheduleDiagSnapshot())

        private fun readStorage(app: MikaApp): SystemStorageSnapshot = SystemStorageSnapshot(
            freeBytes = runCatching { app.filesDir.usableSpace }.getOrDefault(0L),
            sandboxStatus = runCatching { app.sandboxState.status.value }.getOrDefault(SandboxStatus.NotInstalled),
            crashLoop = CrashGuard.crashLoop,
            recentCrashes = runCatching { CrashGuard.records(app).list() }.getOrDefault(emptyList()),
        )

        private fun parseMikaLogLine(line: String): Pair<String?, String?> {
            val match = MIKA_LOG_RE.find(line) ?: return null to null
            return match.groupValues[1] to match.groupValues[2]
        }

        private val MIKA_LOG_RE = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+([WEVDI])/""")
    }
}

/**
 * Phase 2 self-debugging implementation over Mika's real diagnostic stores and Phase 1 [SelfConfig].
 * Strictly read-only (plus explicit live Settings-path connection verification when requested).
 */
class SelfDiagImpl(private val deps: MikaDiagDeps) : SelfDiag {

    override suspend fun health(): HealthReport {
        val now = deps.clock()
        val paused = deps.isPaused()
        val subsystems = mutableListOf<SubsystemHealth>()

        // 1. Pause state
        subsystems += if (paused) {
            SubsystemHealth(
                subsystem = "pause",
                status = HealthLevel.Degraded,
                summary = "Mika is paused; phone automation, helper recovery, and scheduled tasks are halted.",
                evidence = listOf("mika.paused=true"),
                manualAction = "Unpause manually in Settings > Pause Mika when ready (Mika cannot unpause itself).",
            )
        } else {
            SubsystemHealth(
                subsystem = "pause",
                status = HealthLevel.Green,
                summary = "Active (not paused).",
                evidence = listOf("mika.paused=false"),
            )
        }

        // 2. Providers & active model roles (including Vertex AI)
        subsystems += checkProviders()

        // 2b. Independent decision model (opt-in)
        subsystems += checkDecisionModel(now)

        // 2c. Voice dictation & local model readiness
        subsystems += checkDictation(paused)

        // 3. Outbound MCP servers
        subsystems += checkMcp()

        // 4. Messaging channels
        subsystems += checkChannels()

        // 5. Accessibility & Helper
        val phone = deps.phoneHealth()
        subsystems += checkAccessibilityAndHelper(phone, paused)

        // 6. Pairing
        subsystems += checkPairing(phone)

        // 7. Permissions & Battery
        subsystems += checkPermissions()

        // 8. Scheduled tasks
        subsystems += checkSchedules(now, paused)

        // 9. Storage, Sandbox & Crashes
        val storage = deps.storage()
        subsystems += checkStorageAndCrashes(storage, now)

        // 10. Recent failures (last 24h)
        val failures24h = recentFailures(windowHours = 24, subsystem = null, limit = 50)
        subsystems += when {
            failures24h.isEmpty() -> SubsystemHealth(
                subsystem = "recent_failures",
                status = HealthLevel.Green,
                summary = "No failed or degraded runs in the last 24 hours.",
            )
            failures24h.size >= 3 -> SubsystemHealth(
                subsystem = "recent_failures",
                status = HealthLevel.Degraded,
                summary = "${failures24h.size} failed/degraded runs in the last 24h (latest: ${failures24h.first().runId}).",
                evidence = failures24h.take(3).map { "${it.runId}: ${it.outcome} (${it.subsystem}) — ${Redactor.text(it.errorDetail).takeWhole(120)}" },
            )
            else -> SubsystemHealth(
                subsystem = "recent_failures",
                status = HealthLevel.Degraded,
                summary = "${failures24h.size} failed/degraded run(s) in the last 24h (latest: ${failures24h.first().runId}).",
                evidence = failures24h.take(2).map { "${it.runId}: ${it.outcome} (${it.subsystem}) — ${Redactor.text(it.errorDetail).takeWhole(120)}" },
            )
        }

        val overall = when {
            storage.crashLoop || subsystems.any { it.status == HealthLevel.Broken } -> HealthLevel.Broken
            subsystems.any { it.status == HealthLevel.Degraded } -> HealthLevel.Degraded
            else -> HealthLevel.Green
        }
        val brokenNames = subsystems.filter { it.status == HealthLevel.Broken }.map { it.subsystem }
        val degradedNames = subsystems.filter { it.status == HealthLevel.Degraded }.map { it.subsystem }
        val summary = when (overall) {
            HealthLevel.Green -> "All ${subsystems.size} subsystems are green."
            HealthLevel.Degraded -> "Degraded subsystems: ${degradedNames.joinToString(", ")}."
            HealthLevel.Broken -> buildString {
                append("Broken subsystems: ${brokenNames.joinToString(", ")}.")
                if (degradedNames.isNotEmpty()) append(" Degraded: ${degradedNames.joinToString(", ")}.")
            }
        }
        return HealthReport(
            overall = overall,
            generatedAtMs = now,
            paused = paused,
            crashLoop = storage.crashLoop,
            recentFailureCount24h = failures24h.size,
            subsystems = subsystems,
            summary = summary,
        )
    }

    override suspend fun recentFailures(windowHours: Int, subsystem: String?, limit: Int): List<FailureRecord> {
        val now = deps.clock()
        val cutoff = now - windowHours.coerceIn(1, 168) * 3_600_000L
        val subFilter = subsystem?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val out = mutableListOf<FailureRecord>()

        val runPort = deps.runs
        if (runPort != null) {
            for (s in runPort.listSummaries()) {
                if (s.startedAtMs < cutoff) continue
                val failedOutcome = s.outcome in FAILURE_OUTCOMES || s.judged in DEGRADED_JUDGED
                val events = if (failedOutcome) runPort.events(s.id) else emptyList()
                val hasFailedTool = !failedOutcome && runPort.events(s.id).any { it is RunEvent.Activity && it.failed }
                if (!failedOutcome && !hasFailedTool) continue
                val ev = if (events.isNotEmpty()) events else runPort.events(s.id)
                val ended = ev.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
                val lastFailedAct = ev.filterIsInstance<RunEvent.Activity>().lastOrNull { it.failed }
                val lastFailedTool = ev.filterIsInstance<RunEvent.ToolResult>().lastOrNull { isToolResultError(it.resultJson) }
                val failingStep = lastFailedAct?.step ?: lastFailedTool?.step ?: s.steps.takeIf { it > 0 }
                val failingTool = lastFailedAct?.let { it.mcpConnector?.let { c -> "mcp:$c/${it.label}" } ?: it.label }
                    ?: lastFailedTool?.tool
                val errorDetail = Redactor.text(
                    ended?.answerOrReason?.takeIf { it.isNotBlank() }
                        ?: s.answerOrReason?.takeIf { it.isNotBlank() }
                        ?: lastFailedAct?.effect?.takeIf { it.isNotBlank() }
                        ?: lastFailedTool?.resultJson?.takeWhole(220)
                        ?: "Outcome: ${s.outcome ?: "unfinished"}",
                ).takeWhole(300)
                val providerName = resolveProviderName(s.model)
                val inferredSub = inferSubsystem(failingTool, lastFailedAct?.mcpConnector, s.origin, ended?.kind, errorDetail)
                if (subFilter != null && inferredSub != subFilter) continue
                out += FailureRecord(
                    runId = s.id,
                    startedAtMs = s.startedAtMs,
                    endedAtMs = s.endedAtMs,
                    outcome = s.outcome ?: if (hasFailedTool) "degraded" else "unfinished",
                    errorKind = ended?.kind,
                    failingStep = failingStep,
                    failingTool = failingTool,
                    model = s.model.takeIf { it.isNotBlank() },
                    provider = providerName,
                    subsystem = inferredSub,
                    origin = s.origin,
                    goalPreview = Redactor.text(s.goal).takeWhole(120),
                    errorDetail = errorDetail,
                )
            }
        }

        // Include scheduled trigger window failures that failed before a RunRecord was opened.
        if (subFilter == null || subFilter == "schedules") {
            val sched = deps.schedules()
            val triggerById = sched.triggers.associateBy { it.id }
            sched.windows
                .filter { it.dueAtMs >= cutoff && (it.state == TriggerWindowState.Failed || it.state == TriggerWindowState.Unknown) }
                .sortedByDescending { it.dueAtMs }
                .forEach { w ->
                    val trig = triggerById[w.triggerId]
                    val id = "schedule:${w.key}"
                    if (out.none { it.runId == id }) {
                        out += FailureRecord(
                            runId = id,
                            startedAtMs = w.dueAtMs,
                            endedAtMs = w.claimedAtMs,
                            outcome = w.state.name.lowercase(Locale.ROOT),
                            errorKind = "schedule_${w.state.name.lowercase(Locale.ROOT)}",
                            failingStep = null,
                            failingTool = null,
                            model = null,
                            provider = null,
                            subsystem = "schedules",
                            origin = "schedule",
                            goalPreview = Redactor.text(trig?.goal ?: w.triggerId).takeWhole(120),
                            errorDetail = Redactor.text(w.reason ?: "Scheduled task window ended in ${w.state.name}"),
                        )
                    }
                }
        }

        return out.sortedByDescending { it.startedAtMs }.take(limit.coerceIn(1, 50))
    }

    override suspend fun diagnoseRun(runId: String?): RunDiagnosis? {
        val runPort = deps.runs
        // Handle synthetic schedule:<windowKey> IDs cleanly too.
        val resolvedId = runId?.trim()?.takeIf { it.isNotEmpty() }
            ?: recentFailures(windowHours = 168, subsystem = null, limit = 1).firstOrNull()?.runId
            ?: return null

        if (resolvedId.startsWith("schedule:")) {
            return diagnoseScheduleFailure(resolvedId.removePrefix("schedule:"))
        }

        val summary = runPort?.summary(resolvedId) ?: return null
        val events = runPort.events(resolvedId)
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
        val failedActivities = events.filterIsInstance<RunEvent.Activity>().filter { it.failed }
        val failedTools = events.filterIsInstance<RunEvent.ToolResult>().filter { isToolResultError(it.resultJson) }

        val attempted = buildList {
            events.filterIsInstance<RunEvent.ModelReply>().takeLast(12).forEach { r ->
                val toolPart = r.tool?.let { "tool=$it" } ?: "reply"
                add("step ${r.step}: $toolPart (${r.model ?: summary.model})")
            }
            if (isEmpty()) {
                events.filterIsInstance<RunEvent.Activity>().takeLast(12).forEach { a ->
                    val status = if (a.failed) "FAILED:${a.effect ?: "err"}" else "ok"
                    add("step ${a.step}: ${a.label} [$status]")
                }
            }
        }

        val lastFailedAct = failedActivities.lastOrNull()
        val lastFailedTool = failedTools.lastOrNull()
        val failurePoint = when {
            lastFailedAct != null -> buildString {
                append("step ${lastFailedAct.step} · ${lastFailedAct.label}")
                lastFailedAct.mcpConnector?.let { append(" (mcp:$it)") }
                lastFailedAct.effect?.let { append(" — ${Redactor.text(it)}") }
            }
            lastFailedTool != null -> "step ${lastFailedTool.step} · ${lastFailedTool.tool}"
            ended != null -> "task_ended (${ended.outcome}${ended.kind?.let { "/$it" }.orEmpty()})"
            else -> "run did not finish (outcome=${summary.outcome ?: "unfinished"})"
        }

        val errorDetails = buildList {
            ended?.answerOrReason?.takeIf { it.isNotBlank() }?.let { add("TaskEnded: ${Redactor.text(it)}") }
            failedActivities.takeLast(3).forEach { a ->
                add("Activity step ${a.step} (${a.label}): ${Redactor.text(a.effect ?: "failed")}")
            }
            failedTools.takeLast(3).forEach { t ->
                add("ToolResult step ${t.step} (${t.tool}): ${Redactor.text(t.resultJson).takeWhole(260)}")
            }
            events.filterIsInstance<RunEvent.State>()
                .filter { it.name == "tool_schema_excluded" }
                .takeLast(3)
                .forEach { s -> add("State(tool_schema_excluded): ${Redactor.text(s.detail)}") }
            runPort.traceErrorSummary(resolvedId).forEach { add(Redactor.text(it)) }
        }.distinct()

        val combinedError = errorDetails.joinToString("\n").ifBlank { summary.answerOrReason.orEmpty() }
        val subsystem = inferSubsystem(
            lastFailedTool?.tool ?: lastFailedAct?.label,
            lastFailedAct?.mcpConnector,
            summary.origin,
            ended?.kind,
            combinedError,
        )
        val providerName = resolveProviderName(summary.model)
        val classification = FailureClassifier.classify(
            errorText = combinedError,
            errorKind = ended?.kind,
            subsystem = subsystem,
            paused = combinedError.isBlank() && deps.isPaused() && subsystem in setOf("phone", "schedules", "pause"),
        )

        // Relevant redacted config from Phase 1 settings registry.
        val relevantConfig = linkedMapOf<String, String>()
        listOf("model.main", "model.reasoning_effort.main", "mika.paused", "network.proxy", "credentials.status", "permissions.status")
            .forEach { key -> deps.selfConfig.get(key)?.let { relevantConfig[it.definition.id] = Redactor.text(it.currentValue) } }
        if (subsystem == "mcp") {
            deps.selfConfig.get("mcp.servers")?.let { relevantConfig["mcp.servers"] = Redactor.text(it.currentValue) }
        }

        // Correlate Phase 1 SettingsAuditLog changes within [startedAtMs - 24h, endedAtMs + 5m].
        val endMs = summary.endedAtMs ?: summary.startedAtMs
        val auditWindowStart = summary.startedAtMs - 24 * 3_600_000L
        val auditWindowEnd = endMs + 5 * 60_000L
        val correlated = deps.auditEntries()
            .filter { it.timestampMs in auditWindowStart..auditWindowEnd }
            .take(10)
            .map { e ->
                AuditCorrelation(
                    timestampMs = e.timestampMs,
                    settingId = e.settingId,
                    settingName = e.settingName,
                    oldValue = Redactor.text(e.oldValue),
                    newValue = Redactor.text(e.newValue),
                    outcome = e.outcome,
                    note = Redactor.text(e.note),
                )
            }

        // Pull related log lines matching runId, failing tool, or model.
        val logQuery = lastFailedTool?.tool ?: lastFailedAct?.mcpConnector ?: ended?.kind
        val relatedLogs = deps.logs?.let { lp ->
            val (_, entries) = lp.readEntries(windowHours = 24)
            entries.filter { e ->
                resolvedId in e.line ||
                    (logQuery != null && e.line.contains(logQuery, ignoreCase = true)) ||
                    (summary.model.isNotBlank() && e.line.contains(summary.model, ignoreCase = true))
            }.take(8).map { "${it.source}: ${Redactor.text(it.line).takeWhole(220)}" }
        }.orEmpty()

        val evidence = buildList {
            add("run_id=$resolvedId outcome=${summary.outcome ?: "unfinished"}${ended?.kind?.let { " kind=$it" }.orEmpty()} steps=${summary.steps}")
            if (summary.model.isNotBlank()) add("model=${summary.model}${providerName?.let { " provider=$it" }.orEmpty()}")
            errorDetails.take(3).forEach { add(it) }
            if (correlated.isNotEmpty()) {
                add("recent_config_changes=${correlated.size} (latest: ${correlated.first().settingId}: ${correlated.first().oldValue} -> ${correlated.first().newValue})")
            }
        }

        return RunDiagnosis(
            runId = resolvedId,
            goalPreview = Redactor.text(summary.goal).takeWhole(140),
            startedAtMs = summary.startedAtMs,
            endedAtMs = summary.endedAtMs,
            outcome = summary.outcome ?: "unfinished",
            errorKind = ended?.kind,
            model = summary.model.takeIf { it.isNotBlank() },
            provider = providerName,
            origin = summary.origin,
            stepsCompleted = summary.steps,
            attempted = attempted,
            failurePoint = failurePoint,
            errorDetails = errorDetails,
            relevantConfig = relevantConfig,
            correlatedSettingsChanges = correlated,
            relatedLogLines = relatedLogs,
            causeClass = classification.cause,
            confidence = classification.confidence,
            evidence = evidence,
            suggestedFix = classification.suggestedFix,
            manualAction = classification.manualAction,
        )
    }

    override suspend fun searchLogs(query: String?, windowHours: Int, limit: Int, maxChars: Int): LogSearchResult {
        val logPort = deps.logs
        val dictationAttempts = deps.dictation?.invoke()?.persistedAttempts.orEmpty()
        if (logPort == null && dictationAttempts.isEmpty()) {
            return LogSearchResult(query, windowHours, emptyList(), 0, false, emptyList())
        }
        val clampedWindow = windowHours.coerceIn(1, 168)
        val cutoffMs = deps.clock() - clampedWindow * 3_600_000L
        val (logSources, logEntries) = logPort?.readEntries(clampedWindow) ?: (emptyList<String>() to emptyList())
        val dictationEntries = dictationAttempts
            .filter { it.timestampMs >= cutoffMs }
            .take(DictationAttemptStore.DEFAULT_MAX_ENTRIES)
            .map { attempt ->
                LogEntry(
                    source = "dictation",
                    timestamp = attempt.timestampMs.toString(),
                    level = if (!attempt.error.isNullOrBlank() || !attempt.gateRejected.isNullOrBlank()) "W" else "I",
                    line = Redactor.text(formatDictationAttempt(attempt)).takeWhole(500),
                )
            }
        val sources = (logSources + if (dictationEntries.isNotEmpty()) listOf("dictation") else emptyList()).distinct()
        val all = dictationEntries + logEntries
        val tokens = query.orEmpty().trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val matched = if (tokens.isEmpty()) all else all.filter { entry ->
            val hay = "${entry.source} ${entry.line}".lowercase(Locale.ROOT)
            tokens.all { it in hay }
        }
        val cappedLimit = limit.coerceIn(1, 80)
        val cappedChars = maxChars.coerceIn(500, 16_000)
        val kept = mutableListOf<LogEntry>()
        var usedChars = 0
        var truncated = false
        for (entry in matched) {
            if (kept.size >= cappedLimit) {
                truncated = true
                break
            }
            val cleanLine = Redactor.text(entry.line).takeWhole(500)
            if (usedChars + cleanLine.length > cappedChars && kept.isNotEmpty()) {
                truncated = true
                break
            }
            kept += entry.copy(line = cleanLine)
            usedChars += cleanLine.length
        }
        return LogSearchResult(
            query = query?.takeIf { it.isNotBlank() },
            windowHours = windowHours,
            sourcesChecked = sources,
            totalMatched = matched.size,
            truncated = truncated,
            entries = kept,
        )
    }

    override suspend fun diagnoseConnection(
        targetType: String?,
        targetId: String?,
        verify: Boolean,
    ): List<ConnectionDiagnosis> {
        val results = mutableListOf<ConnectionDiagnosis>()
        val filter = targetId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        if (targetType == null || targetType == "mcp") {
            results += diagnoseMcpConnections(filter, verify)
        }
        if (targetType == null || targetType == "provider") {
            results += diagnoseProviderConnections(filter, verify)
        }
        if (targetType == null || targetType == "channel") {
            results += diagnoseChannelConnections(filter)
        }
        return results
    }

    override suspend fun configSnapshot(scope: String): ConfigSnapshotResult {
        val now = deps.clock()
        val normalized = scope.trim().lowercase(Locale.ROOT)
        val snapshots = if (normalized.isEmpty() || normalized == "all") {
            deps.selfConfig.list(null)
        } else {
            val wanted = normalized.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            wanted.flatMap { cat -> deps.selfConfig.list(cat) }.distinctBy { it.definition.id }
        }
        val entries = snapshots.map { snap ->
            ConfigSnapshotEntry(
                id = snap.definition.id,
                name = snap.definition.name,
                category = snap.definition.category,
                value = Redactor.text(snap.currentValue),
                sensitivity = snap.definition.sensitivity.wire,
                effect = snap.definition.effect.wire,
            )
        }
        return ConfigSnapshotResult(
            scope = normalized.ifEmpty { "all" },
            generatedAtMs = now,
            entries = entries,
            note = "Read from Phase 1 settings registry; secrets are redacted to presence status only.",
        )
    }

    // ---- Subsystem health helpers ----

    private fun checkProviders(): SubsystemHealth {
        val store = deps.providers ?: return SubsystemHealth("providers", HealthLevel.Green, "Provider store unavailable in test.")
        val providers = store.providers.value
        if (providers.isEmpty()) {
            return SubsystemHealth(
                subsystem = "providers",
                status = HealthLevel.Broken,
                summary = "No model providers configured.",
                evidence = listOf("providers.count=0"),
                manualAction = "Add a model provider via settings_set(providers.add) or Settings > Models.",
            )
        }
        val mainCfg = store.configFor(ModelRole.Main)
        val issues = mutableListOf<String>()
        val evidence = mutableListOf<String>()
        if (mainCfg == null) {
            issues += "No main model selected"
            evidence += "model.main=unset"
        } else {
            evidence += "model.main=${mainCfg.providerId}/${mainCfg.model}"
            val p = store.provider(mainCfg.providerId)
            if (p == null) {
                issues += "Main model references missing provider '${mainCfg.providerId}'"
            } else {
                providerConfigProblem(store, p)?.let { issues += "Main provider '${p.name}': $it" }
            }
        }
        val otherProblems = providers.filter { it.id != mainCfg?.providerId }.mapNotNull { p ->
            providerConfigProblem(store, p)?.let { "${p.name}: $it" }
        }
        evidence += "providers.connected=${providers.size}"
        return when {
            issues.isNotEmpty() -> SubsystemHealth(
                subsystem = "providers",
                status = HealthLevel.Broken,
                summary = issues.joinToString("; "),
                evidence = evidence + issues,
            )
            otherProblems.isNotEmpty() -> SubsystemHealth(
                subsystem = "providers",
                status = HealthLevel.Degraded,
                summary = "Main model ready, but secondary provider(s) have credential/config issues.",
                evidence = evidence + otherProblems,
            )
            else -> SubsystemHealth(
                subsystem = "providers",
                status = HealthLevel.Green,
                summary = "${providers.size} provider(s) ready; main=${mainCfg?.model}.",
                evidence = evidence,
            )
        }
    }

    private fun providerConfigProblem(store: ProviderStore, p: Provider): String? = when (p.kind) {
        ProviderConfig.Kind.Vertex -> when {
            !store.hasKey(p.id) -> "Vertex service account JSON missing (key missing)"
            p.projectId.isBlank() -> "Vertex projectId is blank"
            p.location.isBlank() -> "Vertex location is blank"
            else -> null
        }
        ProviderConfig.Kind.ChatGpt, ProviderConfig.Kind.Xai ->
            if (!store.hasKey(p.id)) "OAuth sign-in required" else null
        else ->
            if (!store.hasKey(p.id)) "API key missing (key missing)" else null
    }

    private fun checkDecisionModel(now: Long): SubsystemHealth {
        val snap = deps.decision?.invoke() ?: return SubsystemHealth(
            subsystem = "decision_model",
            status = HealthLevel.Green,
            summary = "Decision model disabled (opt-in).",
            evidence = listOf("decision.enabled=false"),
        )
        if (!snap.enabled) {
            return SubsystemHealth(
                subsystem = "decision_model",
                status = HealthLevel.Green,
                summary = "Decision model disabled (opt-in).",
                evidence = listOf("decision.enabled=false", "decision.model=${snap.model}"),
            )
        }
        val baseEvidence = buildList {
            add("decision.enabled=true")
            add("decision.protocol=${snap.protocol.name}")
            add("decision.model=${snap.model}")
            snap.fallbackModel?.let { add("decision.fallback=$it") }
            add("decision.hasKey=${snap.hasKey}")
        }
        if (!snap.hasKey) {
            return SubsystemHealth(
                subsystem = "decision_model",
                status = HealthLevel.Degraded,
                summary = "Decision model enabled (${snap.model}), but API key is missing.",
                evidence = baseEvidence,
                manualAction = "Configure a decision model API key or Gemini provider key in Settings > Decision model.",
            )
        }
        val fallbackAt = snap.lastFallbackAtMs
        if (fallbackAt != null && now - fallbackAt in 0..RECENT_DECISION_FALLBACK_WINDOW_MS) {
            val extra = buildList {
                addAll(baseEvidence)
                snap.lastError?.let { add("decision.lastError=${Redactor.text(it)}") }
                add("decision.lastFallbackAtMs=$fallbackAt")
            }
            return SubsystemHealth(
                subsystem = "decision_model",
                status = HealthLevel.Degraded,
                summary = "Decision model ${snap.model} recently fell back to ${snap.fallbackModel ?: "fallback"}.",
                evidence = extra,
            )
        }
        return SubsystemHealth(
            subsystem = "decision_model",
            status = HealthLevel.Green,
            summary = "Decision model enabled and ready (${snap.model}${snap.fallbackModel?.let { ", fallback=$it" }.orEmpty()}).",
            evidence = baseEvidence,
        )
    }

    private fun checkDictation(paused: Boolean): SubsystemHealth {
        val snap = deps.dictation?.invoke() ?: return SubsystemHealth(
            subsystem = "dictation",
            status = HealthLevel.Green,
            summary = "Dictation subsystem not configured in test.",
            evidence = listOf("dictation.available=false"),
        )
        val evidence = buildList {
            add("dictation.enabled=${snap.enabled}")
            add("dictation.inputMode=${snap.inputMode}")
            add("dictation.cloudProvider=${snap.cloudProvider}")
            add("dictation.cleanupProvider=${snap.cleanupProvider}")
            add("dictation.autoDetectLanguage=${snap.autoDetectLanguage}")
            add("dictation.selectedLanguages=${snap.selectedLanguages.joinToString(",")}")
            add("dictation.lightProviderMode=${snap.lightProviderMode}")
            add("dictation.hasGroqKey=${snap.hasGroqKey}")
            add("dictation.localSttInstalled=${snap.localSttInstalled}")
            add("dictation.localGemmaInstalled=${snap.localGemmaInstalled}")
            snap.lastTierUsed?.let { add("dictation.lastTierUsed=$it") }
            snap.lastError?.takeIf { it.isNotBlank() }?.let { add("dictation.lastError=${Redactor.text(it)}") }
            if (snap.recentAttempts.isNotEmpty()) {
                val formatted = snap.recentAttempts.joinToString("; ") { attempt ->
                    val status = if (attempt.ok) "ok" else "fail"
                    val cleanDetail = Redactor.text(attempt.detail).replace(Regex("\\s+"), " ").trim().takeWhole(120)
                    if (cleanDetail.isEmpty()) "${attempt.tier}:$status" else "${attempt.tier}:$status($cleanDetail)"
                }
                add("dictation.recent_attempts=$formatted")
            }
            if (snap.persistedAttempts.isNotEmpty()) {
                add("dictation.persisted_attempts.count=${snap.persistedAttempts.size}")
                snap.persistedAttempts.take(DictationAttemptStore.DEFAULT_MAX_ENTRIES).forEachIndexed { idx, record ->
                    add("dictation.attempt[$idx]=${formatDictationAttempt(record)}")
                }
            }
        }
        return when {
            paused || snap.paused -> SubsystemHealth(
                subsystem = "dictation",
                status = HealthLevel.Degraded,
                summary = "Dictation blocked while Mika is paused.",
                evidence = evidence,
                manualAction = "Unpause manually in Settings > Pause Mika when ready.",
            )
            !snap.enabled -> SubsystemHealth(
                subsystem = "dictation",
                status = HealthLevel.Green,
                summary = "Dictation is disabled.",
                evidence = evidence,
            )
            snap.cloudProvider == "groq" && !snap.hasGroqKey && !snap.localSttInstalled -> SubsystemHealth(
                subsystem = "dictation",
                status = HealthLevel.Degraded,
                summary = "Dictation cloud provider is Groq without an API key and no local STT pack installed.",
                evidence = evidence,
                manualAction = "Set dictation.groq_api_key, switch dictation.cloud_provider to vertex, or install a local STT pack.",
            )
            else -> SubsystemHealth(
                subsystem = "dictation",
                status = HealthLevel.Green,
                summary = "Dictation ready (mode=${snap.inputMode}, cloud=${snap.cloudProvider}, cleanup=${snap.cleanupProvider}).",
                evidence = evidence,
            )
        }
    }

    private fun formatDictationAttempt(record: DictationAttemptRecord): String = buildString {
        append("ts=").append(record.timestampMs)
        append(" tier=").append(record.tier)
        append(" lang=").append(record.detectedLanguage)
        append(" sttMs=").append(record.sttLatencyMs)
        append(" cleanupMs=").append(record.cleanupLatencyMs)
        append(" totalMs=").append(record.totalLatencyMs)
        append(" cleanup=").append(record.cleanupOutcome)
        record.gateRejected?.takeIf { it.isNotBlank() }?.let {
            append(" gate=").append(Redactor.text(it).replace(Regex("\\s+"), " ").trim().takeWhole(60))
        }
        record.error?.takeIf { it.isNotBlank() }?.let {
            append(" err=").append(Redactor.text(it).replace(Regex("\\s+"), " ").trim().takeWhole(120))
        }
        record.transcriptPreview?.takeIf { it.isNotBlank() }?.let {
            append(" preview=").append(Redactor.text(it).replace(Regex("\\s+"), " ").trim().takeWhole(80))
        }
    }

    private fun checkMcp(): SubsystemHealth {
        val mcp = deps.mcp ?: return SubsystemHealth("mcp", HealthLevel.Green, "No MCP server store.")
        val servers = mcp.servers()
        val enabled = servers.filter { it.enabled }
        if (enabled.isEmpty()) {
            return SubsystemHealth(
                subsystem = "mcp",
                status = HealthLevel.Green,
                summary = "${servers.size} configured, 0 enabled.",
                evidence = listOf("mcp.configured=${servers.size}", "mcp.enabled=0"),
            )
        }
        val health = mcp.health()
        val broken = mutableListOf<String>()
        val degraded = mutableListOf<String>()
        val okCount = enabled.count { health[it.id]?.ok == true }
        for (s in enabled) {
            val h = health[s.id]
            when {
                h != null && !h.ok -> broken += "${s.name}: ${Redactor.text(h.message ?: "connection failed")}"
                !mcp.packageAccepted(s) -> degraded += "${s.name}: package download consent required"
                mcp.missingRequiredSecrets(s).isNotEmpty() -> broken += "${s.name}: missing required secret field(s): ${mcp.missingRequiredSecrets(s).joinToString()}"
                s.auth == "oauth" && !mcp.hasOAuthTokens(s.id) -> broken += "${s.name}: OAuth sign-in required"
            }
        }
        return when {
            broken.isNotEmpty() -> SubsystemHealth(
                subsystem = "mcp",
                status = HealthLevel.Broken,
                summary = "${broken.size}/${enabled.size} enabled MCP server(s) failing.",
                evidence = broken,
            )
            degraded.isNotEmpty() -> SubsystemHealth(
                subsystem = "mcp",
                status = HealthLevel.Degraded,
                summary = "${degraded.size}/${enabled.size} enabled MCP server(s) need attention.",
                evidence = degraded,
            )
            else -> SubsystemHealth(
                subsystem = "mcp",
                status = HealthLevel.Green,
                summary = "${enabled.size} enabled MCP server(s) ($okCount verified healthy).",
                evidence = enabled.map { s ->
                    val h = health[s.id]
                    if (h?.ok == true) "${s.name}: connected (${h.tools.size} tools)" else "${s.name}: enabled (untested)"
                },
            )
        }
    }

    private fun checkChannels(): SubsystemHealth {
        val port = deps.channels ?: return SubsystemHealth("channels", HealthLevel.Green, "No channels configured.")
        val list: List<ChannelInfo> = port.list()
        val failed = list.filter { it.status.equals("Failed", ignoreCase = true) || it.status.startsWith("Failed", ignoreCase = true) }
        val connecting = list.filter { it.status.equals("Connecting", ignoreCase = true) }
        val connected = list.filter { it.status.equals("Connected", ignoreCase = true) }
        return when {
            failed.isNotEmpty() -> SubsystemHealth(
                subsystem = "channels",
                status = HealthLevel.Broken,
                summary = "Channel error on: ${failed.joinToString { it.label }}.",
                evidence = failed.map { "${it.id}: ${Redactor.text(it.status)}" },
            )
            connecting.isNotEmpty() -> SubsystemHealth(
                subsystem = "channels",
                status = HealthLevel.Degraded,
                summary = "Connecting: ${connecting.joinToString { it.label }}.",
                evidence = connecting.map { "${it.id}: ${it.status}" },
            )
            else -> SubsystemHealth(
                subsystem = "channels",
                status = HealthLevel.Green,
                summary = "${connected.size} channel(s) connected (${list.count { it.bound }} bound).",
                evidence = list.map { "${it.id}: ${it.status}" },
            )
        }
    }

    private fun checkAccessibilityAndHelper(phone: PhoneHealthSnapshot?, paused: Boolean): SubsystemHealth {
        if (phone == null) {
            return SubsystemHealth("accessibility_and_helper", HealthLevel.Green, "Phone status unavailable.")
        }
        val helperName = phone.helperStatus::class.simpleName ?: "Unknown"
        val evidence = buildList {
            add("accessibility=${phone.accessibility.name.lowercase(Locale.ROOT)}")
            add("helper=$helperName")
            phone.helperLaunchStage?.let { add("helper_stage=$it") }
            phone.lastShellError?.takeIf { it.isNotBlank() }?.let { add("last_shell_error=${Redactor.text(it).takeWhole(160)}") }
        }
        return when {
            paused -> SubsystemHealth(
                subsystem = "accessibility_and_helper",
                status = HealthLevel.Degraded,
                summary = "Paused (accessibility=${phone.accessibility.name.lowercase(Locale.ROOT)}, helper=$helperName).",
                evidence = evidence,
                manualAction = "Unpause manually in Settings > Pause Mika.",
            )
            phone.accessibility != AccessibilityState.On -> SubsystemHealth(
                subsystem = "accessibility_and_helper",
                status = HealthLevel.Broken,
                summary = "Accessibility service is ${phone.accessibility.name.lowercase(Locale.ROOT)}; phone screen reading and taps will fail.",
                evidence = evidence,
                manualAction = "Re-enable Mika Accessibility Service in Android Settings > Accessibility.",
            )
            phone.helperStatus != BuiltinShellStatus.Running -> SubsystemHealth(
                subsystem = "accessibility_and_helper",
                status = HealthLevel.Degraded,
                summary = "Accessibility is on, but builtin helper is $helperName.",
                evidence = evidence,
                manualAction = "Open Settings > Phone Operations to reconnect the helper.",
            )
            else -> SubsystemHealth(
                subsystem = "accessibility_and_helper",
                status = HealthLevel.Green,
                summary = "Accessibility on and builtin helper running.",
                evidence = evidence,
            )
        }
    }

    private fun checkPairing(phone: PhoneHealthSnapshot?): SubsystemHealth {
        if (phone == null) return SubsystemHealth("pairing", HealthLevel.Green, "Pairing status unavailable.")
        val evidence = listOf(
            "wireless_paired=${phone.wirelessPaired}",
            "wireless_debugging=${phone.wirelessDebugging}",
            "developer_options=${phone.developerOptions}",
        )
        return when {
            phone.wirelessPaired && phone.helperStatus == BuiltinShellStatus.Running -> SubsystemHealth(
                subsystem = "pairing",
                status = HealthLevel.Green,
                summary = "Wireless debugging paired and helper active.",
                evidence = evidence,
            )
            !phone.wirelessPaired && phone.helperStatus != BuiltinShellStatus.Running -> SubsystemHealth(
                subsystem = "pairing",
                status = HealthLevel.Degraded,
                summary = "Wireless debugging not paired (helper=${phone.helperStatus::class.simpleName}).",
                evidence = evidence,
                manualAction = "Pair wireless debugging in Settings > Phone Operations if helper is needed.",
            )
            else -> SubsystemHealth(
                subsystem = "pairing",
                status = HealthLevel.Green,
                summary = "Helper running (wireless_paired=${phone.wirelessPaired}).",
                evidence = evidence,
            )
        }
    }

    private fun checkPermissions(): SubsystemHealth {
        val rows = deps.permissions()
        if (rows.isEmpty()) return SubsystemHealth("permissions", HealthLevel.Green, "No permission issues reported.")
        val missing = rows.filter { it.missing }
        val partly = rows.filter { it.used && !it.missing && it.level == PermissionLevel.Partly }
        val evidence = rows.filter { it.used }.map { r ->
            val extra = if (r.lowered > 0) " (${r.lowered} lowered channel(s))" else ""
            "${r.permission.name.lowercase(Locale.ROOT)}=${r.level.name.lowercase(Locale.ROOT)}$extra"
        }
        return when {
            missing.isNotEmpty() -> SubsystemHealth(
                subsystem = "permissions",
                status = HealthLevel.Broken,
                summary = "Missing required permission(s): ${missing.joinToString { it.permission.name.lowercase(Locale.ROOT) }}.",
                evidence = evidence,
                manualAction = "Grant missing permissions in Settings > Permissions.",
            )
            partly.isNotEmpty() -> SubsystemHealth(
                subsystem = "permissions",
                status = HealthLevel.Degraded,
                summary = "Battery optimization is active (background tasks may be delayed).",
                evidence = evidence,
                manualAction = "Set Battery to Unrestricted in Settings > Permissions.",
            )
            else -> SubsystemHealth(
                subsystem = "permissions",
                status = HealthLevel.Green,
                summary = "All active permissions granted.",
                evidence = evidence,
            )
        }
    }

    private fun checkSchedules(now: Long, paused: Boolean): SubsystemHealth {
        val sched = deps.schedules()
        val enabled = sched.triggers.filter { it.enabled }
        val cutoff = now - 24 * 3_600_000L
        val recentFailed = sched.windows.filter { it.dueAtMs >= cutoff && it.state == TriggerWindowState.Failed }
        val evidence = buildList {
            add("schedules.total=${sched.triggers.size}")
            add("schedules.enabled=${enabled.size}")
            add("exact_alarm_granted=${sched.canScheduleExactly}")
            recentFailed.take(3).forEach { w ->
                add("failed_window=${w.key}: ${Redactor.text(w.reason ?: "failed")}")
            }
        }
        return when {
            enabled.isNotEmpty() && !sched.canScheduleExactly -> SubsystemHealth(
                subsystem = "schedules",
                status = HealthLevel.Degraded,
                summary = "${enabled.size} scheduled task(s) enabled, but Exact Alarm permission is off (runs may be delayed).",
                evidence = evidence,
                manualAction = "Enable Exact Alarms in Android Settings > Alarms & reminders.",
            )
            recentFailed.size >= 2 -> SubsystemHealth(
                subsystem = "schedules",
                status = HealthLevel.Broken,
                summary = "${recentFailed.size} scheduled task failures in the last 24h.",
                evidence = evidence,
            )
            recentFailed.isNotEmpty() -> SubsystemHealth(
                subsystem = "schedules",
                status = HealthLevel.Degraded,
                summary = "1 scheduled task failure in the last 24h.",
                evidence = evidence,
            )
            paused && enabled.isNotEmpty() -> SubsystemHealth(
                subsystem = "schedules",
                status = HealthLevel.Degraded,
                summary = "${enabled.size} scheduled task(s) paused while Mika is paused.",
                evidence = evidence,
            )
            else -> SubsystemHealth(
                subsystem = "schedules",
                status = HealthLevel.Green,
                summary = "${enabled.size}/${sched.triggers.size} scheduled task(s) enabled; no failures in 24h.",
                evidence = evidence,
            )
        }
    }

    private fun checkStorageAndCrashes(storage: SystemStorageSnapshot, now: Long): SubsystemHealth {
        val freeMiB = storage.freeBytes / (1024L * 1024L)
        val cutoff = now - 24 * 3_600_000L
        val recentCrashes = storage.recentCrashes.filter { it.atMs >= cutoff }
        val realCrashes = recentCrashes.filter { it.kind.countsAsLoop }
        val lowMem = recentCrashes.filter { it.kind == CrashRecords.Kind.LowMemory }
        val evidence = buildList {
            add("free_storage_mib=$freeMiB")
            add("sandbox=${storage.sandboxStatus::class.simpleName}")
            add("crash_loop=${storage.crashLoop}")
            if (realCrashes.isNotEmpty()) add("crashes_24h=${realCrashes.size} (latest: ${Redactor.text(realCrashes.first().headline).takeWhole(120)})")
            if (lowMem.isNotEmpty()) add("low_memory_kills_24h=${lowMem.size}")
        }
        return when {
            storage.crashLoop -> SubsystemHealth(
                subsystem = "storage_and_runtime",
                status = HealthLevel.Broken,
                summary = "Crash loop detected (background auto-start skipped on launch).",
                evidence = evidence,
            )
            storage.sandboxStatus is SandboxStatus.Broken -> SubsystemHealth(
                subsystem = "storage_and_runtime",
                status = HealthLevel.Broken,
                summary = "Linux sandbox is broken (${Redactor.text(storage.sandboxStatus.reason)}).",
                evidence = evidence,
            )
            freeMiB in 1 until 200 -> SubsystemHealth(
                subsystem = "storage_and_runtime",
                status = HealthLevel.Broken,
                summary = "Critically low storage ($freeMiB MiB free).",
                evidence = evidence,
                manualAction = "Free device storage or clear old sandbox workspaces.",
            )
            freeMiB in 200 until 1024 || realCrashes.isNotEmpty() || lowMem.isNotEmpty() -> SubsystemHealth(
                subsystem = "storage_and_runtime",
                status = HealthLevel.Degraded,
                summary = buildString {
                    append("${freeMiB} MiB free")
                    if (realCrashes.isNotEmpty()) append("; ${realCrashes.size} crash(es) in 24h")
                    if (lowMem.isNotEmpty()) append("; ${lowMem.size} low-memory kill(s) in 24h")
                },
                evidence = evidence,
            )
            else -> SubsystemHealth(
                subsystem = "storage_and_runtime",
                status = HealthLevel.Green,
                summary = "${freeMiB} MiB free; sandbox ${storage.sandboxStatus::class.simpleName}; no recent crashes.",
                evidence = evidence,
            )
        }
    }

    // ---- Connection diagnosis helpers ----

    private suspend fun diagnoseMcpConnections(filter: String?, verify: Boolean): List<ConnectionDiagnosis> {
        val mcp = deps.mcp ?: return emptyList()
        val matched = mcp.servers().filter { s ->
            filter == null ||
                s.id.equals(filter, ignoreCase = true) ||
                s.name.equals(filter, ignoreCase = true) ||
                s.presetId?.equals(filter, ignoreCase = true) == true ||
                s.name.lowercase(Locale.ROOT).contains(filter)
        }
        return matched.map { cfg ->
            val liveResult = if (verify) mcp.testViaSettingsPath(cfg) else null
            val health = mcp.health()[cfg.id]
            val missingSecrets = mcp.missingRequiredSecrets(cfg)
            val needsConsent = !mcp.packageAccepted(cfg)
            val oauthMissing = cfg.auth == "oauth" && !mcp.hasOAuthTokens(cfg.id)

            val lastError = Redactor.text(
                liveResult?.exceptionOrNull()?.message
                    ?: health?.takeIf { !it.ok }?.message
                    ?: when {
                        needsConsent -> "mcp_package_consent: package download not yet approved"
                        missingSecrets.isNotEmpty() -> "Missing required secret field(s): ${missingSecrets.joinToString()}"
                        oauthMissing -> "oauth_login_required"
                        else -> ""
                    },
            ).takeIf { it.isNotBlank() }

            val ok = liveResult?.isSuccess ?: (health?.ok == true)
            val toolsCount = liveResult?.getOrNull()?.tools?.size ?: health?.takeIf { it.ok }?.tools?.size
            val state = when {
                ok -> "connected"
                !cfg.enabled && liveResult == null -> "disabled"
                lastError != null -> "failed"
                else -> "untested"
            }
            val settingsPathStatus = when {
                health != null && health.ok -> "Settings shows: Connected (${health.tools.size} tools)"
                health != null && !health.ok -> "Settings shows: Connection failed: ${Redactor.text(health.message.orEmpty())}"
                !cfg.enabled -> "Settings shows: Off"
                else -> "Settings shows: On (not yet tested)"
            }
            val evidence = buildList {
                add("transport=${cfg.transport} auth=${cfg.auth} enabled=${cfg.enabled}")
                if (cfg.transport == "stdio") add("command=${Redactor.text(cfg.command)}") else add("url=${Redactor.text(cfg.url)}")
                cfg.presetId?.let { add("preset_id=$it") }
                add(settingsPathStatus)
                lastError?.let { add("error=$it") }
            }
            val cls = if (ok) {
                com.wangzan101.mika.core.self.Classification(CauseClass.Unknown, EvidenceConfidence.Confirmed, "Connected.")
            } else if (lastError != null) {
                FailureClassifier.classify(
                    errorText = lastError,
                    subsystem = "mcp",
                    hasCredential = if (missingSecrets.isNotEmpty() || oauthMissing) false else null,
                )
            } else {
                com.wangzan101.mika.core.self.Classification(
                    CauseClass.Unknown,
                    EvidenceConfidence.Unknown,
                    if (!cfg.enabled) "Server is disabled." else "Server has not been tested yet; run diag_connection(target_type=\"mcp\", verify=true).",
                )
            }
            ConnectionDiagnosis(
                targetType = "mcp",
                targetId = cfg.id,
                targetName = cfg.name,
                enabled = cfg.enabled,
                state = state,
                lastSuccessMs = health?.takeIf { it.ok }?.atMs,
                lastError = lastError,
                toolsCount = toolsCount,
                causeClass = cls.cause,
                confidence = cls.confidence,
                evidence = evidence,
                verifiedLive = verify,
                settingsPathStatus = settingsPathStatus,
                suggestedFix = if (ok) null else cls.suggestedFix,
                manualAction = if (ok) null else cls.manualAction,
            )
        }
    }

    private suspend fun diagnoseProviderConnections(filter: String?, verify: Boolean): List<ConnectionDiagnosis> {
        val store = deps.providers ?: return emptyList()
        val matched = store.providers.value.filter { p ->
            filter == null ||
                p.id.equals(filter, ignoreCase = true) ||
                p.name.equals(filter, ignoreCase = true) ||
                p.kind.name.equals(filter, ignoreCase = true) ||
                p.name.lowercase(Locale.ROOT).contains(filter)
        }
        return matched.map { p ->
            val hasCred = store.hasKey(p.id)
            val staticProblem = providerConfigProblem(store, p)
            val probeResult = if (verify && staticProblem == null) {
                deps.providerProbe?.probe(p)
            } else null

            val (state, lastErr, modelsCount, cls) = when {
                staticProblem != null -> Quad(
                    "misconfigured",
                    staticProblem,
                    null,
                    FailureClassifier.classify(
                        errorText = staticProblem,
                        subsystem = "models",
                        hasCredential = if (!hasCred) false else null,
                    ),
                )
                probeResult is ModelListResult.Ok -> Quad(
                    "connected",
                    null,
                    probeResult.models.size,
                    com.wangzan101.mika.core.self.Classification(CauseClass.Unknown, EvidenceConfidence.Confirmed, "Provider reachable (${probeResult.models.size} models)."),
                )
                probeResult is ModelListResult.Failed -> {
                    val (errText, errKind) = listFailureDetail(probeResult.reason)
                    Quad(
                        "failed",
                        errText,
                        null,
                        FailureClassifier.classify(errorText = errText, errorKind = errKind, subsystem = "models"),
                    )
                }
                else -> Quad(
                    "configured",
                    null,
                    p.models?.size,
                    com.wangzan101.mika.core.self.Classification(CauseClass.Unknown, EvidenceConfidence.Confirmed, "Credential set; run with verify=true to probe live connectivity."),
                )
            }
            val evidence = buildList {
                add("kind=${p.kind.name} credential=${if (hasCred) "set" else "missing"}")
                if (p.kind == ProviderConfig.Kind.Vertex) {
                    add("vertex_project=${p.projectId.ifBlank { "<missing>" }} vertex_location=${p.location.ifBlank { "<missing>" }}")
                } else if (p.baseUrl.isNotBlank()) {
                    add("base_url=${Redactor.text(p.baseUrl)}")
                }
                lastErr?.let { add("error=$it") }
            }
            ConnectionDiagnosis(
                targetType = "provider",
                targetId = p.id,
                targetName = p.name,
                enabled = true,
                state = state,
                lastSuccessMs = if (state == "connected") deps.clock() else null,
                lastError = lastErr,
                toolsCount = modelsCount,
                causeClass = cls.cause,
                confidence = cls.confidence,
                evidence = evidence,
                verifiedLive = verify && probeResult != null,
                settingsPathStatus = "Provider ${p.name}: $state",
                suggestedFix = if (state == "connected" || state == "configured") null else cls.suggestedFix,
                manualAction = if (state == "connected" || state == "configured") null else cls.manualAction,
            )
        }
    }

    private fun diagnoseChannelConnections(filter: String?): List<ConnectionDiagnosis> {
        val port = deps.channels ?: return emptyList()
        return port.list().filter { ch ->
            filter == null || ch.id.equals(filter, ignoreCase = true) || ch.label.equals(filter, ignoreCase = true)
        }.map { ch ->
            val failed = ch.status.startsWith("Failed", ignoreCase = true)
            val needsBind = ch.status.equals("NeedsBinding", ignoreCase = true)
            val ok = ch.status.equals("Connected", ignoreCase = true)
            val cls = when {
                ok -> com.wangzan101.mika.core.self.Classification(CauseClass.Unknown, EvidenceConfidence.Confirmed, "Connected.")
                needsBind -> FailureClassifier.classify("NeedsBinding", subsystem = "channels", hasCredential = false)
                failed -> FailureClassifier.classify(ch.status, subsystem = "channels")
                else -> com.wangzan101.mika.core.self.Classification(CauseClass.Unknown, EvidenceConfidence.Confirmed, "Channel is ${ch.status}.")
            }
            ConnectionDiagnosis(
                targetType = "channel",
                targetId = ch.id,
                targetName = ch.label,
                enabled = ch.enabled,
                state = ch.status.lowercase(Locale.ROOT),
                lastSuccessMs = null,
                lastError = if (failed) Redactor.text(ch.status) else null,
                toolsCount = null,
                causeClass = cls.cause,
                confidence = cls.confidence,
                evidence = listOf("bound=${ch.bound}", "enabled=${ch.enabled}", "state=${Redactor.text(ch.status)}"),
                verifiedLive = false,
                settingsPathStatus = "Channel ${ch.label}: ${ch.status}",
                suggestedFix = if (ok || ch.status == "Off") null else cls.suggestedFix,
                manualAction = if (ok || ch.status == "Off") null else cls.manualAction,
            )
        }
    }

    private fun diagnoseScheduleFailure(windowKey: String): RunDiagnosis? {
        val sched = deps.schedules()
        val window = sched.windows.firstOrNull { it.key == windowKey } ?: return null
        val trig = sched.triggers.firstOrNull { it.id == window.triggerId }
        val reason = Redactor.text(window.reason ?: "Scheduled task window ended in ${window.state.name}")
        val cls = FailureClassifier.classify(
            errorText = reason,
            subsystem = "schedules",
            paused = deps.isPaused() || "paused" in reason.lowercase(Locale.ROOT),
        )
        return RunDiagnosis(
            runId = "schedule:$windowKey",
            goalPreview = Redactor.text(trig?.goal ?: window.triggerId).takeWhole(140),
            startedAtMs = window.dueAtMs,
            endedAtMs = window.claimedAtMs,
            outcome = window.state.name.lowercase(Locale.ROOT),
            errorKind = "schedule_${window.state.name.lowercase(Locale.ROOT)}",
            origin = "schedule",
            failurePoint = "scheduled trigger dispatch (${trig?.id ?: window.triggerId})",
            errorDetails = listOf(reason),
            relevantConfig = buildMap {
                put("schedules.exact_alarm_permission", sched.canScheduleExactly.toString())
                put("mika.paused", deps.isPaused().toString())
            },
            correlatedSettingsChanges = deps.auditEntries()
                .filter { it.timestampMs in (window.dueAtMs - 24 * 3_600_000L)..(window.claimedAtMs + 5 * 60_000L) }
                .take(5)
                .map { AuditCorrelation(it.timestampMs, it.settingId, it.settingName, Redactor.text(it.oldValue), Redactor.text(it.newValue), it.outcome, Redactor.text(it.note)) },
            causeClass = cls.cause,
            confidence = cls.confidence,
            evidence = listOf("window=$windowKey state=${window.state.name}", "reason=$reason", "exact_alarm=${sched.canScheduleExactly}"),
            suggestedFix = cls.suggestedFix,
            manualAction = cls.manualAction,
        )
    }

    private fun resolveProviderName(modelId: String): String? {
        if (modelId.isBlank()) return null
        val store = deps.providers ?: return null
        val cfg = store.configs.value.firstOrNull { it.model == modelId }
        return cfg?.let { store.provider(it.providerId)?.name ?: it.name }
    }

    private fun listFailureDetail(reason: ListFailure): Pair<String, String> = when (reason) {
        ListFailure.Auth -> "key rejected (HTTP 401/403)" to "auth"
        ListFailure.IllegalKey -> "key rejected (illegal characters in API key)" to "auth"
        ListFailure.Quota -> "provider quota exceeded" to "rate_limit"
        ListFailure.RateLimited -> "provider rate limited (HTTP 429)" to "rate_limit"
        ListFailure.Network -> "network connection failed" to "network"
        ListFailure.ProxyUnreachable -> "proxy unreachable" to "network"
        ListFailure.ProxyAuth -> "proxy authentication rejected" to "authentication"
        ListFailure.BadUrl -> "invalid provider base URL" to "configuration"
        ListFailure.Server -> "provider server error (5xx)" to "server_down"
        ListFailure.NotSupported -> "provider does not expose model listing" to "configuration"
        ListFailure.BadResponse -> "provider returned an invalid response" to "server_down"
    }

    private fun inferSubsystem(tool: String?, mcpConnector: String?, origin: String?, errorKind: String?, errorText: String): String {
        val lowTool = tool.orEmpty().lowercase(Locale.ROOT)
        val lowErr = errorText.lowercase(Locale.ROOT)
        return when {
            mcpConnector != null || lowTool.startsWith("mcp") || "mcp " in lowErr -> "mcp"
            origin == "schedule" || "schedule" in lowErr -> "schedules"
            origin in setOf("wechat", "telegram", "discord", "slack") -> "channels"
            "sandbox" in lowTool || "run_command" in lowTool || "sandbox" in lowErr -> "sandbox"
            "web_" in lowTool || "browser" in lowTool -> "web"
            "phone" in lowTool || "tap" == lowTool || "accessibility" in lowErr || "无障碍" in errorText -> "phone"
            errorKind in setOf("auth", "network", "rate_limit", "model", "provider") ||
                "api key" in lowErr || "401" in lowErr || "429" in lowErr || "model" in lowErr -> "models"
            else -> "general"
        }
    }

    private fun isToolResultError(resultJson: String): Boolean =
        "\"ok\":false" in resultJson || "\"ok\": false" in resultJson || "\"error\"" in resultJson

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    companion object {
        private val FAILURE_OUTCOMES = setOf("failed", "error", "unverified", "unfinished")
        private val DEGRADED_JUDGED = setOf("partial", "not_possible")
        private const val RECENT_DECISION_FALLBACK_WINDOW_MS = 24 * 3_600_000L

        /**
         * Fast, zero-network broken-subsystem check used for minimal one-time proactive surfacing
         * in owner chat. Never triggers network calls, never modifies any setting.
         */
        fun quickBrokenSubsystems(app: MikaApp): List<Pair<String, String>> = buildList {
            if (CrashGuard.crashLoop) add("runtime" to "crash loop detected")
            val mainCfg = app.providers.configFor(ModelRole.Main)
            if (mainCfg != null && !app.providers.hasKey(mainCfg.providerId)) {
                add("providers" to "main model credential missing")
            }
            val health = app.mcpServers.health.value
            app.mcpServers.servers.value.filter { it.enabled }.forEach { s ->
                val h = health[s.id]
                if (h != null && !h.ok) {
                    add("mcp:${s.name}" to Redactor.text(h.message ?: "connection failed").takeWhole(80))
                }
            }
            listOf("wechat" to app.wechat, "telegram" to app.telegram, "discord" to app.discord, "slack" to app.slack)
                .forEach { (id, rt) ->
                    val st = rt.state.value
                    if (st is com.wangzan101.mika.channel.ChannelConnectionState.Failed) {
                        add("channel:$id" to Redactor.text(st.message).takeWhole(80))
                    }
                }
        }

        fun full(context: Context, selfConfig: SelfConfig): SelfDiagImpl =
            SelfDiagImpl(MikaDiagDeps.fromApp(context, selfConfig))
    }
}
