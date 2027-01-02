package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.AskPort
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.Verb
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfDiagToolsTest {

    private fun testRegistry(auditOut: MutableList<SettingsAuditEntry> = mutableListOf()): SettingsRegistry {
        var effort = "medium"
        var paused = true
        var mcpCount = 2
        return SettingsRegistry(
            entriesProvider = {
                listOf(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "model.reasoning_effort.main",
                            name = "Main reasoning effort",
                            category = "models",
                            description = "Reasoning effort for main model",
                            type = SettingType.Enum,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.NextTask,
                            choices = listOf("low", "medium", "high"),
                        ),
                        read = { effort },
                        write = { n -> effort = n; SettingActionResult(effort) },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "mcp.server.clear_all",
                            name = "Clear all MCP servers",
                            category = "mcp",
                            description = "Remove all configured MCP servers",
                            type = SettingType.Action,
                            sensitivity = SettingSensitivity.Destructive,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { "$mcpCount servers" },
                        validate = { _, raw ->
                            if (raw.trim().equals("confirm", ignoreCase = true)) SettingValidation.Ok("confirm")
                            else SettingValidation.Invalid("Pass confirm")
                        },
                        confirmationSummary = { cur, _ -> "Remove $cur permanently." },
                        write = { mcpCount = 0; SettingActionResult("0 servers", skipReadBack = true) },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "mika.paused",
                            name = "Pause Mika",
                            category = "pause",
                            description = "Pause Mika (one-way; cannot unpause)",
                            type = SettingType.Boolean,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.Immediate,
                            choices = listOf("true"),
                        ),
                        read = { if (paused) "paused" else "active" },
                        validate = { _, raw ->
                            if (raw.trim().equals("false", ignoreCase = true)) {
                                SettingValidation.Blocked("Mika cannot unpause itself. Unpause manually in Settings > Pause Mika.")
                            } else SettingValidation.Ok("true")
                        },
                        write = { paused = true; SettingActionResult("paused") },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "security.root_command",
                            name = "Root commands",
                            category = "security",
                            description = "Hard-blocked root setting",
                            type = SettingType.Boolean,
                            sensitivity = SettingSensitivity.ReadOnly,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { "false" },
                        write = { SettingActionResult("false") },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "security.autonomous_mode",
                            name = "Autonomous mode",
                            category = "security",
                            description = "Hard-blocked autonomous setting",
                            type = SettingType.Boolean,
                            sensitivity = SettingSensitivity.ReadOnly,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { "false" },
                        write = { SettingActionResult("false") },
                    ),
                )
            },
            audit = { auditOut += it },
        )
    }

    private class FakeSelfDiag : SelfDiag {
        var liveProbes = 0

        override suspend fun health() = HealthReport(
            overall = HealthLevel.Broken,
            generatedAtMs = 1_700_000_000_000L,
            paused = false,
            crashLoop = false,
            recentFailureCount24h = 2,
            subsystems = listOf(
                SubsystemHealth("providers", HealthLevel.Green, "1 provider ready"),
                SubsystemHealth(
                    "mcp",
                    HealthLevel.Broken,
                    "1/2 enabled MCP servers failing with Bearer sk-secret-token-should-not-leak-9999",
                    evidence = listOf("everything: Unknown transport: /workspace api_key=raw_secret_val_42"),
                ),
            ),
            summary = "Broken subsystems: mcp.",
        )

        override suspend fun recentFailures(windowHours: Int, subsystem: String?, limit: Int) = listOf(
            FailureRecord(
                runId = "run-99",
                startedAtMs = 1_700_000_000_000L,
                endedAtMs = 1_700_000_010_000L,
                outcome = "failed",
                errorKind = "mcp",
                failingStep = 2,
                failingTool = "mcp_everything_echo",
                model = "gemini-2.5-pro",
                provider = "Gemini",
                subsystem = "mcp",
                origin = "chat",
                goalPreview = "Test MCP",
                errorDetail = "Unknown transport: /workspace Authorization: Bearer super-secret-jwt-1234567890",
            ),
        ).filter { subsystem == null || it.subsystem == subsystem }.take(limit)

        override suspend fun diagnoseRun(runId: String?) = if (runId == "missing") null else RunDiagnosis(
            runId = runId ?: "run-99",
            goalPreview = "Test MCP",
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_000_010_000L,
            outcome = "failed",
            errorKind = "mcp",
            model = "gemini-2.5-pro",
            provider = "Gemini",
            stepsCompleted = 2,
            attempted = listOf("step 1: diag_health", "step 2: mcp_everything_echo"),
            failurePoint = "step 2 · mcp_everything_echo",
            errorDetails = listOf("Unknown transport: /workspace postgresql://admin:hunter2@db.host/prod"),
            relevantConfig = mapOf("model.main" to "gemini-2.5-pro", "provider.key" to "key set"),
            correlatedSettingsChanges = listOf(
                AuditCorrelation(1_699_999_990_000L, "mcp.server.everything.command", "Everything command", "mcp-server-everything", "mcp-server-everything /workspace", "applied"),
            ),
            causeClass = CauseClass.LauncherOrEnv,
            confidence = EvidenceConfidence.Confirmed,
            evidence = listOf("Unknown transport: /workspace"),
            suggestedFix = "Remove /workspace argument via settings_set.",
        )

        // 运行时生成格式匹配的假凭据，源码中不存放完整密钥样本。
        private val slackToken = "xoxb-" + "dummy-1".repeat(3)
        private val googleKey = "AIzaSy" + "dummy-token".repeat(3)

        override suspend fun searchLogs(query: String?, windowHours: Int, limit: Int, maxChars: Int) = LogSearchResult(
            query = query,
            windowHours = windowHours,
            sourcesChecked = listOf("mika_ring_log", "crash_records"),
            totalMatched = 5,
            truncated = true,
            entries = listOf(
                LogEntry("mika_ring_log", "12-27 16:00:01.000", "E", "E/McpStore: failed $slackToken $googleKey"),
            ),
        )

        override suspend fun diagnoseConnection(targetType: String?, targetId: String?, verify: Boolean): List<ConnectionDiagnosis> {
            if (verify) liveProbes++
            return listOf(
                ConnectionDiagnosis(
                    targetType = "mcp",
                    targetId = "everything",
                    targetName = "Everything",
                    enabled = true,
                    state = "failed",
                    lastError = "MCP stdio server closed its output: Unknown transport: /workspace (Basic dXNlcjpwYXNzMTIzNDU=)",
                    causeClass = CauseClass.LauncherOrEnv,
                    confidence = EvidenceConfidence.Confirmed,
                    evidence = listOf("Settings shows: Connection failed"),
                    verifiedLive = verify,
                    settingsPathStatus = "Settings shows: Connection failed",
                ),
            )
        }

        override suspend fun configSnapshot(scope: String) = ConfigSnapshotResult(
            scope = scope,
            generatedAtMs = 1_700_000_000_000L,
            entries = listOf(
                ConfigSnapshotEntry("model.main", "Main model", "models", "gemini-2.5-pro", "normal", "next_task"),
                ConfigSnapshotEntry("provider.openai.api_key", "OpenAI API key", "credentials", "key set", "sensitive", "immediate"),
            ),
        )
    }

    @Test fun ownerOnlyGatingOmitsAllDiagToolsWhenSelfDiagIsNull() {
        val restricted = toolDispatcher(FakeScreen(), selfConfig = null, selfDiag = null)
        val names = restricted.definitions().map { it.name }.toSet()
        for (tool in listOf(DIAG_HEALTH, DIAG_FAILURES, DIAG_RUN, DIAG_LOGS, DIAG_CONNECTION, DIAG_CONFIG_SNAPSHOT)) {
            assertFalse("$tool must be omitted when selfDiag=null", tool in names)
        }

        val owner = toolDispatcher(FakeScreen(), selfConfig = testRegistry(), selfDiag = FakeSelfDiag())
        val ownerNames = owner.definitions().map { it.name }.toSet()
        for (tool in listOf(DIAG_HEALTH, DIAG_FAILURES, DIAG_RUN, DIAG_LOGS, DIAG_CONNECTION, DIAG_CONFIG_SNAPSHOT)) {
            assertTrue("$tool must be available for owner chat", tool in ownerNames)
        }
        assertEquals(Risk.Read, DiagHealth.risk)
        assertEquals(Risk.Read, DiagFailures.risk)
        assertEquals(Risk.Read, DiagRun.risk)
        assertEquals(Risk.Read, DiagLogs.risk)
        assertEquals(Risk.Read, DiagConnection.risk)
        assertEquals(Risk.Read, DiagConfigSnapshot.risk)
    }

    @Test fun allSixDiagToolsRedactSecretsAndReturnStructuredEvidence() = runBlocking {
        val d = toolDispatcher(FakeScreen(), selfConfig = testRegistry(), selfDiag = FakeSelfDiag())

        val healthRes = d.executeRead(Part.ToolCall("1", DIAG_HEALTH, "{}")).content.toString()
        assertTrue(healthRes.contains("\"overall\":\"broken\""))
        assertFalse("sk secret must be redacted", healthRes.contains("sk-secret-token"))
        assertFalse("raw api_key secret must be redacted", healthRes.contains("raw_secret_val_42"))

        val failRes = d.executeRead(Part.ToolCall("2", DIAG_FAILURES, """{"subsystem":"mcp"}""")).content.toString()
        assertTrue(failRes.contains("\"run_id\":\"run-99\""))
        assertFalse("Bearer token must be redacted", failRes.contains("super-secret-jwt-1234567890"))

        val runRes = d.executeRead(Part.ToolCall("3", DIAG_RUN, "{}")).content.toString()
        assertTrue(runRes.contains("\"cause_class\":\"launcher_or_env\""))
        assertTrue(runRes.contains("correlated_settings_changes"))
        assertFalse("DB password in URL must be redacted", runRes.contains("hunter2"))

        val notFound = d.executeRead(Part.ToolCall("3b", DIAG_RUN, """{"run_id":"missing"}""")).content.toString()
        assertTrue(notFound.contains("\"ok\":false"))

        val logRes = d.executeRead(Part.ToolCall("4", DIAG_LOGS, """{"query":"McpStore"}""")).content
        assertTrue(logRes.getValue("truncated").jsonPrimitive.boolean)
        val line = logRes.getValue("entries").jsonArray.single().jsonObject.getValue("line").jsonPrimitive.content
        assertEquals("E/McpStore: failed ${Redactor.MASK} ${Redactor.MASK}", line)
        val output = logRes.toString()
        assertFalse("Slack token must be redacted", output.contains("xoxb-"))
        assertFalse("Google key must be redacted", output.contains("AIza"))

        val connRes = d.executeRead(Part.ToolCall("5", DIAG_CONNECTION, """{"target_type":"mcp"}""")).content.toString()
        assertTrue(connRes.contains("\"cause_class\":\"launcher_or_env\""))
        assertFalse("Basic auth must be redacted", connRes.contains("dXNlcjpwYXNzMTIzNDU"))

        val snapRes = d.executeRead(Part.ToolCall("6", DIAG_CONFIG_SNAPSHOT, """{"scope":"credentials"}""")).content.toString()
        assertTrue(snapRes.contains("\"value\":\"key set\""))
    }

    @Test fun externalDiagnosticsCannotReadSettingsOrLaunchProcesses() = runBlocking {
        val spec = RunSpec(id = RunId("external"), goal = "status", threadId = "test", provenance = RunProvenance(RunOrigin.Mcp))
        for (config in listOf(null, WriteOnlySelfConfig(testRegistry()))) {
            val diag = FakeSelfDiag()
            val tools = toolDispatcher(FakeScreen(), runSpec = spec, selfConfig = config, selfDiag = diag)
            val names = tools.definitions().map { it.name }
            assertTrue(DIAG_HEALTH in names)
            assertFalse(DIAG_CONFIG_SNAPSHOT in names)
            val static = tools.executeRead(Part.ToolCall("status", DIAG_CONNECTION, "{}")).content
            assertTrue(static["ok"]!!.jsonPrimitive.boolean)
            val probe = tools.executeRead(Part.ToolCall("probe", DIAG_CONNECTION, """{"verify":true}""")).content
            assertTrue(probe.toString().contains("owner_required"))
            assertEquals(0, diag.liveProbes)
        }
    }

    @Test fun liveProbeRateLimitStopsRetryStormsAtThree() = runBlocking {
        val fakeDiag = FakeSelfDiag()
        val d = toolDispatcher(FakeScreen(), selfConfig = testRegistry(), selfDiag = fakeDiag)
        val args = """{"target_type":"mcp","target_id":"everything","verify":true}"""
        repeat(3) { i ->
            val res = d.executeRead(Part.ToolCall("p$i", DIAG_CONNECTION, args)).content
            assertTrue("probe ${i + 1} should succeed: $res", res["ok"]!!.jsonPrimitive.boolean)
        }
        val fourth = d.executeRead(Part.ToolCall("p4", DIAG_CONNECTION, args)).content.toString()
        for (alias in listOf("""{"target_id":"every","verify":true}""", """{"verify":true}""")) {
            val blocked = d.executeRead(Part.ToolCall("alias", DIAG_CONNECTION, alias)).content
            assertTrue(blocked.toString().contains("probe_limit_reached"))
        }
        assertTrue("4th probe must be rejected to prevent retry storm: $fourth", fourth.contains("probe_limit_reached"))
        assertEquals(3, fakeDiag.liveProbes)
    }

    @Test fun fixAttemptLimitStopsAfterThreeAttemptsPerSetting() = runBlocking {
        val d = toolDispatcher(FakeScreen(), selfConfig = testRegistry(), selfDiag = FakeSelfDiag())
        val values = listOf("low", "high", "medium", "low")
        for (i in 0..2) {
            val res = d.execute(
                Part.ToolCall("s$i", SETTINGS_SET, """{"id":"model.reasoning_effort.main","value":"${values[i]}"}"""),
                ActionPass(),
            ).content
            assertTrue("attempt ${i + 1} should succeed: $res", res["ok"]!!.jsonPrimitive.boolean)
        }
        val fourth = d.execute(
            Part.ToolCall("s3", SETTINGS_SET, """{"id":"model.reasoning_effort.main","value":"${values[3]}"}"""),
            ActionPass(),
        ).content.toString()
        assertTrue("4th attempt must be refused: $fourth", fourth.contains("fix_limit_reached"))
    }

    @Test fun destructiveFixStillRequiresExplicitConfirmationAndHardBlockedFixIsRefused() = runBlocking {
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = testRegistry(audit)
        val d = toolDispatcher(FakeScreen(), selfConfig = reg, selfDiag = FakeSelfDiag())

        // Hard-blocked fixes refused even as a "fix".
        for (blocked in listOf("mika.paused" to "false", "security.root_command" to "true", "security.autonomous_mode" to "true")) {
            val res = d.execute(
                Part.ToolCall("b-${blocked.first}", SETTINGS_SET, """{"id":"${blocked.first}","value":"${blocked.second}"}"""),
                ActionPass(),
            ).content.toString()
            assertTrue("${blocked.first} must be blocked: $res", res.contains("\"ok\":false") && res.contains("blocked"))
        }

        // Destructive fix declined -> not applied.
        d.ctx.ask = object : AskPort {
            override suspend fun awaitAnswer(prompt: String, options: List<String>?) = error("use phone confirmation")
            override suspend fun awaitOwnerAnswer(prompt: String, options: List<String>?) = "Cancel"
        }
        val declined = d.execute(
            Part.ToolCall("d1", SETTINGS_SET, """{"id":"mcp.server.clear_all","value":"confirm"}"""),
            ActionPass(),
        ).content.toString()
        assertTrue(declined.contains("confirmation_declined"))
        assertEquals("2 servers", reg.get("mcp.server.clear_all")!!.currentValue)

        // Destructive fix explicitly confirmed -> applied.
        d.ctx.ask = object : AskPort {
            override suspend fun awaitAnswer(prompt: String, options: List<String>?) = error("use phone confirmation")
            override suspend fun awaitOwnerAnswer(prompt: String, options: List<String>?) = "Confirm"
        }
        val confirmed = d.execute(
            Part.ToolCall("d2", SETTINGS_SET, """{"id":"mcp.server.clear_all","value":"confirm"}"""),
            ActionPass(),
        ).content.toString()
        assertTrue(confirmed.contains("\"ok\":true") && confirmed.contains("\"confirmed\":true"))
        assertEquals("0 servers", reg.get("mcp.server.clear_all")!!.currentValue)
    }

    @Test fun redactorProtectsPypiCachePathsAndSafeStatusWhileScrubbingRealSecrets() {
        val path = "/opt/mika/mcp-cache/pypi-mcp-server-fetch-2026.11.18/lib/python3.12/site-packages"
        assertEquals(path, Redactor.text(path))

        val safeStatus = "api_key: key missing, password=not set"
        assertEquals(safeStatus, Redactor.text(safeStatus))

        val leaked = "Authorization: Basic dXNlcjpwYXNzMTIzNDU= api_key=realSecretValue999 postgresql://u:p@host/db pypi-AgEIcHlwaS5vcmcCJD1234567890abcdef"
        val cleaned = Redactor.text(leaked)
        assertFalse(cleaned.contains("dXNlcjpwYXNzMTIzNDU"))
        assertFalse(cleaned.contains("realSecretValue999"))
        assertFalse(cleaned.contains("u:p@host"))
        assertFalse(cleaned.contains("pypi-AgEI"))

        val redactedResult = Redactor.result(Verb.DiagLogs, JsonObject(mapOf("line" to JsonPrimitive("Bearer secret-tok-99999999"))))
        assertFalse(redactedResult.toString().contains("secret-tok-99999999"))
    }

    @Test fun failureClassifierCoversAllRequiredFailureClasses() {
        assertEquals(CauseClass.Paused, FailureClassifier.classify("blocked", paused = true).cause)
        assertEquals(CauseClass.LauncherOrEnv, FailureClassifier.classify("Unknown transport: /workspace").cause)
        assertEquals(CauseClass.LauncherOrEnv, FailureClassifier.classify("ModuleNotFoundError: No module named 'mcp_server_fetch'").cause)
        assertEquals(CauseClass.Authentication, FailureClassifier.classify("HTTP 401 Unauthorized invalid_api_key").cause)
        assertEquals(CauseClass.Authentication, FailureClassifier.classify("", hasCredential = false).cause)
        assertEquals(CauseClass.Network, FailureClassifier.classify("java.net.ConnectException: Connection refused").cause)
        assertEquals(CauseClass.ServerDown, FailureClassifier.classify("HTTP 503 Service Unavailable").cause)
        assertEquals(CauseClass.Configuration, FailureClassifier.classify("HTTP 404 model not found").cause)
        assertEquals(CauseClass.Permission, FailureClassifier.classify("Accessibility service is off").cause)
        assertEquals(CauseClass.Timeout, FailureClassifier.classify("MCP stdio server did not answer initialize in time").cause)
        assertEquals(CauseClass.RateLimit, FailureClassifier.classify("HTTP 429 Too Many Requests").cause)
        assertEquals(CauseClass.Unknown, FailureClassifier.classify("something completely unexpected").cause)
    }

    @Test fun serverTextNeverEntersSystemHealthNotice() {
        val result = ProactiveHealthNotice().consumeNotice(listOf("mcp:untrusted-name" to "untrusted-response"))!!
        assertTrue(result.contains("MCP connection"))
        assertFalse(result.contains("untrusted"))
    }

    @Test fun proactiveHealthNoticeSurfacesOncePerBrokenFingerprintAndResetsWhenHealthy() {
        val notice = ProactiveHealthNotice()
        assertNull(notice.consumeNotice(emptyList()))
        val first = notice.consumeNotice(listOf("mcp:everything" to "connection failed"))
        assertNotNull(first)
        assertTrue(first!!.contains("do NOT modify any setting"))
        assertNull(notice.consumeNotice(listOf("mcp:everything" to "connection failed")))
        assertNull(notice.consumeNotice(emptyList()))
        assertNotNull(notice.consumeNotice(listOf("mcp:everything" to "connection failed")))
    }
}
