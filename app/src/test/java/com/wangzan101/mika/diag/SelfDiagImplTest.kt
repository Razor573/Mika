package com.wangzan101.mika.diag

import com.wangzan101.mika.core.cap.mcp.McpCatalog
import com.wangzan101.mika.core.cap.mcp.McpCopy
import com.wangzan101.mika.core.cap.mcp.McpPackageSpec
import com.wangzan101.mika.core.cap.mcp.McpPreset
import com.wangzan101.mika.core.cap.mcp.McpStdioLauncher
import com.wangzan101.mika.core.cap.mcp.McpStdioProcess
import com.wangzan101.mika.core.cap.sandbox.CommandResult
import com.wangzan101.mika.core.cap.sandbox.SandboxPort
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.learn.knowledge.ScriptEntry
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListFailure
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelListResult
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.decision.DecisionConfig
import com.wangzan101.mika.core.model.decision.DecisionProtocol
import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSummary
import com.wangzan101.mika.core.self.CauseClass
import com.wangzan101.mika.core.self.EvidenceConfidence
import com.wangzan101.mika.core.self.HealthLevel
import com.wangzan101.mika.core.self.LogEntry
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.core.workspace.WorkspaceFileGate
import com.wangzan101.mika.mcp.McpPackageManager
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.DecisionHealthSnapshot
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.settings.MikaSettingsDeps
import com.wangzan101.mika.settings.PauseSettingsPort
import com.wangzan101.mika.settings.PermissionLevel
import com.wangzan101.mika.settings.PermissionRow
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SelfConfigImpl
import com.wangzan101.mika.settings.SettingsAuditLog
import com.wangzan101.mika.settings.SystemPermission
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.task.allowsSelfConfig
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * End-to-end JVM unit & simulated-failure tests for Phase 2 self-debugging ([SelfDiagImpl]):
 * covers all 9 required failure scenarios, real Settings-path MCP verification,
 * Phase 1 audit correlation, hard-blocked pause refusal, secret redaction, and owner-only gating.
 */
class SelfDiagImplTest {

    @get:Rule val tmp = TemporaryFolder()

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(data: ByteArray) = data.reversedArray()
    }

    private class FakeSandboxPort : SandboxPort {
        override fun status() = SandboxStatus.Ready(network = true)
        override fun networkAllowed() = true
        override suspend fun run(
            workspace: String,
            argv: List<String>,
            cwd: String?,
            timeoutMs: Long,
            onProgress: (String) -> Unit,
        ): CommandResult = CommandResult(exitCode = 0, timedOut = false, killedBySystem = false, output = "", durationMs = 1L, droppedBytes = 0L, network = true)
        override fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File? = null
        override fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>? = null
        override suspend fun share(file: File, name: String, download: Boolean): String = ""
        override fun freeBytes(): Long = 1L shl 30
        override fun workspaceBytes(workspace: String): Long = 0L
        override fun saveOutput(workspace: String, text: String): String = ""
        override fun scriptManifest(skillPath: String): List<ScriptEntry> = emptyList()
        override val tree: SandboxTree get() = error("unused")
        override val files: WorkspaceFileGate get() = error("unused")
    }

    private fun healthyStdioProcess(toolName: String = "echo"): McpStdioProcess {
        val toClient = PipedOutputStream()
        val fromServer = PipedInputStream(toClient)
        val buf = StringBuilder()
        val stdin = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                buf.append(String(b, off, len))
                while (true) {
                    val nl = buf.indexOf("\n")
                    if (nl < 0) break
                    val line = buf.substring(0, nl).trim()
                    buf.delete(0, nl + 1)
                    val id = Regex(""""id"\s*:\s*(\d+)""").find(line)?.groupValues?.get(1)?.toInt() ?: continue
                    val reply = when {
                        "\"initialize\"" in line -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"test","version":"1"}}}"""
                        "\"tools/list\"" in line -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"$toolName","description":"demo","inputSchema":{"type":"object"}}]}}"""
                        else -> """{"jsonrpc":"2.0","id":$id,"result":{}}"""
                    }
                    toClient.write((reply + "\n").toByteArray())
                    toClient.flush()
                }
            }
        }
        return object : McpStdioProcess {
            override val stdin = stdin
            override val stdout = fromServer
            override val stderr = "".byteInputStream()
            override fun close() { runCatching { toClient.close() } }
        }
    }

    private fun failingStdioProcess(stderrMsg: String): McpStdioProcess = object : McpStdioProcess {
        override val stdin = ByteArrayOutputStream()
        override val stdout = ByteArray(0).inputStream()
        override val stderr = stderrMsg.toByteArray().inputStream()
        override fun close() {}
    }

    private fun buildSelfConfig(
        providers: ProviderStore? = null,
        mcp: McpServerStore? = null,
        pausedInitially: Boolean = false,
        audit: SettingsAuditLog,
    ): SelfConfigImpl {
        var pauseState = pausedInitially
        val pausePort = object : PauseSettingsPort {
            override fun isPaused() = pauseState
            override fun statusSummary() = if (pauseState) "paused" else "active (not paused)"
            override fun pauseFromChat(): Boolean { pauseState = true; return true }
        }
        val deps = MikaSettingsDeps(
            providers = providers,
            mcpServers = mcp,
            pause = pausePort,
            audit = audit,
        )
        return SelfConfigImpl(deps)
    }

    @Test fun simulatedFailures_providerAuthAndMissingKeys() = runBlocking {
        val audit = SettingsAuditLog(File(tmp.root, "audit1"))
        val providers = ProviderStore(File(tmp.root, "providers1"), PlainCipher())
        val openai = providers.connect(
            name = "OpenAI",
            kind = ProviderConfig.Kind.OpenAiResponses,
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-expired-key-12345678901234567890",
            models = listOf(ListedModel("gpt-4o")),
        )
        val vertex = providers.connect(
            name = "Vertex AI",
            kind = ProviderConfig.Kind.Vertex,
            baseUrl = VertexEndpoints.GLOBAL_HOST,
            apiKey = "", // missing SA JSON!
            models = listOf(ListedModel("gemini-2.5-pro")),
            projectId = "my-proj",
            location = "us-central1",
        )
        providers.use(ModelRole.Main, openai.id, "gpt-4o", Capabilities(toolCalls = true, vision = true, contextTokens = 128_000, reasoning = true))

        val selfConfig = buildSelfConfig(providers = providers, audit = audit)
        val diag = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = selfConfig,
                providers = providers,
                providerProbe = ProviderProbePort { ModelListResult.Failed(ListFailure.Auth) },
                auditEntries = { audit.recent() },
            ),
        )

        // 1. Live provider auth failure (expired/rejected key) -> Authentication, never echoes key.
        val openaiConn = diag.diagnoseConnection("provider", openai.id, verify = true).single()
        assertEquals("failed", openaiConn.state)
        assertEquals(CauseClass.Authentication, openaiConn.causeClass)
        assertTrue(openaiConn.lastError.orEmpty().contains("key rejected"))
        assertFalse("raw API key must never appear", openaiConn.toString().contains("sk-expired-key"))

        // 2. Missing key (Vertex SA missing) -> Authentication, reports "key missing".
        val vertexConn = diag.diagnoseConnection("provider", vertex.id, verify = false).single()
        assertEquals("misconfigured", vertexConn.state)
        assertEquals(CauseClass.Authentication, vertexConn.causeClass)
        assertTrue(vertexConn.lastError.orEmpty().contains("key missing"))
    }

    @Test fun simulatedFailures_mcpUnreachableMisconfigLauncherArgAndMissingPythonPathWithRealSettingsVerification() = runBlocking {
        val audit = SettingsAuditLog(File(tmp.root, "audit2"))
        val evPreset = McpPreset(
            id = "everything", name = "Everything", summary = McpCopy(mapOf("en" to "Everything")),
            category = "files", transport = "stdio", auth = "none",
            command = listOf("mcp-server-everything", "/workspace"),
            packageSpec = McpPackageSpec("npm", "@modelcontextprotocol/server-everything", "2.3.1", "https://www.npmjs.com/package/@modelcontextprotocol/server-everything"),
            officialSource = "https://www.npmjs.com/package/@modelcontextprotocol/server-everything",
        )
        val fetchPreset = McpPreset(
            id = "fetch", name = "Fetch", summary = McpCopy(mapOf("en" to "Fetch")),
            category = "web", transport = "stdio", auth = "none",
            command = listOf("mcp-server-fetch"),
            packageSpec = McpPackageSpec("pypi", "mcp-server-fetch", "2026.11.18", "https://pypi.org/project/mcp-server-fetch/"),
            officialSource = "https://pypi.org/project/mcp-server-fetch/",
        )
        val catalog = McpCatalog(McpCatalog.CurrentFormatVersion, listOf(evPreset, fetchPreset))

        var simulateBrokenEverything = true
        var simulateBrokenFetch = true
        val launcher = McpStdioLauncher { _, argv, env ->
            when {
                argv.any { "everything" in it } -> {
                    assertFalse("sanitizer must strip /workspace", argv.contains("/workspace"))
                    if (simulateBrokenEverything) failingStdioProcess("Unknown transport: /workspace\n")
                    else healthyStdioProcess("echo")
                }
                argv.any { "fetch" in it } -> {
                    assertTrue("Fetch launch must set PYTHONPATH", env["PYTHONPATH"]?.contains("site-packages") == true)
                    if (simulateBrokenFetch) failingStdioProcess("ModuleNotFoundError: No module named 'mcp_server_fetch'\n")
                    else healthyStdioProcess("fetch")
                }
                else -> failingStdioProcess("Connection refused")
            }
        }

        val mcpStore = McpServerStore(
            File(tmp.root, "mcp"),
            PlainCipher(),
            OkHttpClient(),
            stdio = launcher,
            catalog = catalog,
            packageProvisioner = McpPackageManager(FakeSandboxPort()),
        )
        val evCfg = mcpStore.presetConfig("everything", emptyMap()).getOrThrow()
        val fetchCfg = mcpStore.presetConfig("fetch", emptyMap()).getOrThrow()
        val downCfg = McpServerConfig(id = "remote-down", name = "RemoteDown", transport = "http", url = "https://127.0.0.1:1/mcp", enabled = true)
        mcpStore.add(evCfg).getOrThrow()
        mcpStore.add(fetchCfg).getOrThrow()
        mcpStore.add(downCfg).getOrThrow()
        mcpStore.acceptPackage(evPreset.packageSpec!!)
        mcpStore.acceptPackage(fetchPreset.packageSpec!!)

        val selfConfig = buildSelfConfig(mcp = mcpStore, audit = audit)
        val diag = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = selfConfig,
                mcp = MikaDiagDeps.liveMcp(mcpStore),
                auditEntries = { audit.recent() },
            ),
        )

        // 3. MCP launcher argument bug (Everything) -> LauncherOrEnv, Settings shows failed!
        val evBefore = diag.diagnoseConnection("mcp", evCfg.id, verify = true).single()
        assertEquals("failed", evBefore.state)
        assertEquals(CauseClass.LauncherOrEnv, evBefore.causeClass)
        assertTrue(evBefore.lastError.orEmpty().contains("Unknown transport: /workspace"))
        assertTrue(evBefore.settingsPathStatus.orEmpty().contains("Connection failed"))

        // 4. MCP missing package path (Fetch) -> LauncherOrEnv, Settings shows failed!
        val fetchBefore = diag.diagnoseConnection("mcp", fetchCfg.id, verify = true).single()
        assertEquals("failed", fetchBefore.state)
        assertEquals(CauseClass.LauncherOrEnv, fetchBefore.causeClass)
        assertTrue(fetchBefore.lastError.orEmpty().contains("ModuleNotFoundError"))

        // 5. MCP unreachable remote server -> Network!
        val downBefore = diag.diagnoseConnection("mcp", downCfg.id, verify = true).single()
        assertEquals("failed", downBefore.state)
        assertEquals("downBefore.lastError=${downBefore.lastError}", CauseClass.Network, downBefore.causeClass)

        val healthBefore = diag.health()
        assertEquals(HealthLevel.Broken, healthBefore.overall)
        assertEquals(HealthLevel.Broken, healthBefore.subsystems.first { it.subsystem == "mcp" }.status)

        // Fix via Phase 1 settings registry and verify through the REAL Settings path!
        simulateBrokenEverything = false
        simulateBrokenFetch = false
        val fixEv = selfConfig.apply("mcp.server.${evCfg.id}.config", """{"command":"mcp-server-everything stdio"}""", confirmed = false)
        assertTrue("fix must apply through Phase 1 registry: $fixEv", fixEv is SettingWriteOutcome.Applied)
        assertEquals(1, audit.recent().size)

        val evAfter = diag.diagnoseConnection("mcp", evCfg.id, verify = true).single()
        assertEquals("connected", evAfter.state)
        assertEquals(1, evAfter.toolsCount)
        assertTrue("must verify via real Settings health flow", evAfter.settingsPathStatus.orEmpty().contains("Settings shows: Connected (1 tools)"))
        assertTrue("McpServerStore.health must match Settings state", mcpStore.health.value[evCfg.id]?.ok == true)

        val fetchAfter = diag.diagnoseConnection("mcp", fetchCfg.id, verify = true).single()
        assertEquals("connected", fetchAfter.state)
        assertTrue(mcpStore.health.value[fetchCfg.id]?.ok == true)
    }

    @Test fun simulatedFailures_accessibilityOffPausedStateScheduleFailureAndAuditCorrelation() = runBlocking {
        val now = 1_700_000_000_000L
        val audit = SettingsAuditLog(File(tmp.root, "audit3"))
        val selfConfig = buildSelfConfig(pausedInitially = true, audit = audit)
        val pauseAttempt = selfConfig.apply("mika.paused", "false", confirmed = false)
        assertTrue("hard-blocked unpause must be refused", pauseAttempt is SettingWriteOutcome.Blocked)

        val fakeRuns = object : RunDiagPort {
            private val s1 = RunSummary(
                id = "run-a11y",
                goal = "Open Settings and check Wi-Fi",
                startedAtMs = now - 60_000L,
                endedAtMs = now - 50_000L,
                steps = 1,
                outcome = "failed",
                answerOrReason = "Accessibility service is off",
                model = "gemini-2.5-pro",
                origin = "chat",
            )
            override fun listSummaries() = listOf(s1)
            override fun summary(runId: String) = if (runId == s1.id) s1 else null
            override fun events(runId: String) = listOf(
                RunEvent.Activity(atMs = now - 55_000L, step = 1, kind = "phone", label = "phone_tap", effect = "Accessibility service is off", failed = true),
                RunEvent.TaskEnded(atMs = now - 50_000L, outcome = "failed", answerOrReason = "Accessibility service is off", kind = "permission"),
            )
        }
        val fakeLogs = object : LogDiagPort {
            override fun readEntries(windowHours: Int) = listOf("mika_ring_log") to listOf(
                LogEntry("mika_ring_log", "12-27 16:00:00.000", "E", "run-a11y Accessibility off; token=Bearer leaked-secret-token-99999"),
            )
        }
        val fakeSchedules = ScheduleDiagSnapshot(
            triggers = listOf(TriggerDefinition(id = "trig-1", threadId = "c1", goal = "Morning brief", nextAtMs = now + 3_600_000L, enabled = true)),
            windows = listOf(
                TriggerWindow(
                    triggerId = "trig-1",
                    dueAtMs = now - 30_000L,
                    claimedAtMs = now - 29_000L,
                    state = TriggerWindowState.Failed,
                    reason = "Mika is paused",
                ),
            ),
            canScheduleExactly = false,
        )
        val diag = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = selfConfig,
                runs = fakeRuns,
                logs = fakeLogs,
                auditEntries = { audit.recent() },
                isPaused = { true },
                phoneHealth = { PhoneHealthSnapshot(accessibility = AccessibilityState.Off, helperStatus = BuiltinShellStatus.Paused) },
                permissions = { listOf(PermissionRow(SystemPermission.Accessibility, PermissionLevel.Off, used = true)) },
                schedules = { fakeSchedules },
                clock = { now },
            ),
        )

        // 6 & 7. Accessibility off + Paused state reflected cleanly in health check.
        val health = diag.health()
        assertEquals(HealthLevel.Broken, health.overall)
        assertTrue(health.paused)
        assertEquals(HealthLevel.Degraded, health.subsystems.first { it.subsystem == "pause" }.status)
        assertEquals(HealthLevel.Broken, health.subsystems.first { it.subsystem == "permissions" }.status)

        // Accessibility failure run diagnosed as Permission.
        val a11yDiag = diag.diagnoseRun("run-a11y")
        assertNotNull(a11yDiag)
        assertEquals(CauseClass.Permission, a11yDiag!!.causeClass)
        assertEquals(EvidenceConfidence.Confirmed, a11yDiag.confidence)
        assertFalse("related logs must redact Bearer token", a11yDiag.relatedLogLines.joinToString().contains("leaked-secret-token"))

        // 8. Scheduled task failure appears in recentFailures(schedules) and diagnoses as Paused!
        val schedFailures = diag.recentFailures(windowHours = 24, subsystem = "schedules")
        assertEquals(1, schedFailures.size)
        val schedDiag = diag.diagnoseRun(schedFailures.single().runId)
        assertNotNull(schedDiag)
        assertEquals(CauseClass.Paused, schedDiag!!.causeClass)
        assertTrue(schedDiag.manualAction.orEmpty().contains("Pause Mika"))

        // Log search is bounded and secret-redacted.
        val logs = diag.searchLogs("run-a11y", windowHours = 24, limit = 10, maxChars = 4000)
        assertEquals(1, logs.entries.size)
        assertFalse(logs.entries.single().line.contains("leaked-secret-token"))
    }

    @Test fun ownerOnlyRuntimeGateBlocksNonOwnerChildRemoteMcpReadOnlyAndConditionCheck() {
        val owner = RunSpec(RunId("r1"), "check health", "c1", emptyList(), RunProvenance(RunOrigin.Ui))
        assertTrue(allowsSelfConfig(owner, conditionCheck = false))
        assertFalse(allowsSelfConfig(owner, conditionCheck = true))
        assertFalse(allowsSelfConfig(owner.copy(readOnly = true), conditionCheck = false))
        assertFalse(allowsSelfConfig(owner.copy(guest = true), conditionCheck = false))
        assertFalse(allowsSelfConfig(owner.copy(provenance = RunProvenance(RunOrigin.Child)), conditionCheck = false))
        assertFalse(allowsSelfConfig(owner.copy(provenance = RunProvenance(RunOrigin.Mcp)), conditionCheck = false))
        assertFalse(allowsSelfConfig(owner.copy(guest = true, provenance = RunProvenance(RunOrigin.Channel)), conditionCheck = false))
    }

    @Test fun diagHealthReportsDecisionModelSubsystemStates() = runBlocking {
        val now = 1_750_000_000_000L
        val audit = SettingsAuditLog(tmp.newFolder("audit-decision"))
        val selfConfig = SelfConfigImpl(MikaSettingsDeps(auditLog = audit))

        fun checkHealth(snapshot: DecisionHealthSnapshot) = runBlocking {
            SelfDiagImpl(
                MikaDiagDeps(
                    selfConfig = selfConfig,
                    decision = { snapshot },
                    clock = { now },
                ),
            ).health()
        }

        // 1. Disabled -> Green and never degrades overall health
        val disabled = checkHealth(
            DecisionHealthSnapshot(
                enabled = false,
                model = DecisionConfig.GOOGLE_MODEL,
                protocol = DecisionProtocol.Google,
                hasKey = false,
                fallbackModel = DecisionConfig.GOOGLE_LEGACY_MODEL,
            ),
        )
        assertEquals(HealthLevel.Green, disabled.overall)
        assertEquals(HealthLevel.Green, disabled.subsystems.first { it.subsystem == "decision_model" }.status)

        // 2. Enabled + key + healthy -> Green
        val healthy = checkHealth(
            DecisionHealthSnapshot(
                enabled = true,
                model = DecisionConfig.GOOGLE_MODEL,
                protocol = DecisionProtocol.Google,
                hasKey = true,
                fallbackModel = DecisionConfig.GOOGLE_LEGACY_MODEL,
            ),
        )
        assertEquals(HealthLevel.Green, healthy.overall)
        assertEquals(HealthLevel.Green, healthy.subsystems.first { it.subsystem == "decision_model" }.status)

        // 3. Enabled + missing key -> Degraded
        val missingKey = checkHealth(
            DecisionHealthSnapshot(
                enabled = true,
                model = DecisionConfig.GOOGLE_MODEL,
                protocol = DecisionProtocol.Google,
                hasKey = false,
                fallbackModel = DecisionConfig.GOOGLE_LEGACY_MODEL,
            ),
        )
        assertEquals(HealthLevel.Degraded, missingKey.overall)
        val missingSub = missingKey.subsystems.first { it.subsystem == "decision_model" }
        assertEquals(HealthLevel.Degraded, missingSub.status)
        assertTrue(missingSub.evidence.contains("decision.hasKey=false"))

        // 4. Enabled + recent fallback to Decision 1 -> Degraded
        val recentFallback = checkHealth(
            DecisionHealthSnapshot(
                enabled = true,
                model = DecisionConfig.GOOGLE_MODEL,
                protocol = DecisionProtocol.Google,
                hasKey = true,
                fallbackModel = DecisionConfig.GOOGLE_LEGACY_MODEL,
                lastError = "HTTP 503",
                lastFallbackAtMs = now - 60_000L,
            ),
        )
        assertEquals(HealthLevel.Degraded, recentFallback.overall)
        val fbSub = recentFallback.subsystems.first { it.subsystem == "decision_model" }
        assertEquals(HealthLevel.Degraded, fbSub.status)
        assertTrue(fbSub.summary.contains("gemini-decision-1"))
        assertTrue(fbSub.evidence.any { "decision.lastError=HTTP 503" in it })
    }
}
