package com.wangzan101.mika.settings

import android.content.SharedPreferences
import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.dictation.DictationLanguages
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.self.AccessCapability
import com.wangzan101.mika.core.self.AccessOrigin
import com.wangzan101.mika.core.self.ConfigSnapshotResult
import com.wangzan101.mika.core.self.ConnectionDiagnosis
import com.wangzan101.mika.core.self.DIAG_HEALTH
import com.wangzan101.mika.core.self.FailureRecord
import com.wangzan101.mika.core.self.HealthLevel
import com.wangzan101.mika.core.self.HealthReport
import com.wangzan101.mika.core.self.LogSearchResult
import com.wangzan101.mika.core.self.OriginAccessPolicy
import com.wangzan101.mika.core.self.ReadOnlySelfConfig
import com.wangzan101.mika.core.self.RunDiagnosis
import com.wangzan101.mika.core.self.SETTINGS_GET
import com.wangzan101.mika.core.self.SETTINGS_LIST
import com.wangzan101.mika.core.self.SETTINGS_SET
import com.wangzan101.mika.core.self.SelfDiag
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.core.self.SettingsAuditOutcome
import com.wangzan101.mika.task.allowsSelfConfig
import com.wangzan101.mika.task.resolveOriginAccess
import com.wangzan101.mika.voice.dictation.DictationSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OriginAccessTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    private fun spec(
        origin: RunOrigin = RunOrigin.Ui,
        attendance: Attendance = Attendance.Present,
        groupChat: Boolean = false,
        readOnly: Boolean = false,
        guest: Boolean = false,
    ): RunSpec = RunSpec(
        id = RunId("test-run"),
        goal = "test goal",
        threadId = "thread-1",
        provenance = RunProvenance(
            origin = origin,
            attendance = attendance,
            groupChat = groupChat,
        ),
        readOnly = readOnly,
        guest = guest,
    )

    private data class RegistryFixture(
        val config: SelfConfigImpl,
        val originStore: OriginAccessStore,
        val auditLog: SettingsAuditLog,
        val providerId: String,
        val dictation: DictationSettings,
        val isPaused: () -> Boolean,
        val isMemoryWiped: () -> Boolean,
    )

    private fun registryFixture(): RegistryFixture {
        val dir = tmp.newFolder()
        val cipher = PlainCipher()
        val prefs = MemPrefs()
        val originStore = OriginAccessStore(MemPrefs())
        val flags = FeatureFlags(prefs)
        val providers = ProviderStore(File(dir, "providers"), cipher)
        val openAi = providers.connect(
            name = "OpenAI",
            kind = ProviderConfig.Kind.OpenAiResponses,
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-top-secret-origin-test-key-99999",
            models = listOf(ListedModel("gpt-5")),
        )
        providers.use(ModelRole.Main, openAi.id, "gpt-5", Capabilities(toolCalls = true, vision = true, contextTokens = 128_000, reasoning = false))
        val approvals = ApprovalStore(File(dir, "approvals.json"))
        val approvalControl = ApprovalControl(approvals)
        val dictation = DictationSettings(MemPrefs(), keyFile = null, cipher = cipher)
        val auditLog = SettingsAuditLog(File(dir, "audit"))

        var paused = true
        val pausePort = object : PauseSettingsPort {
            override fun isPaused() = paused
            override fun statusSummary() = if (paused) "paused" else "active"
            override fun pauseFromChat(): Boolean {
                paused = true
                return true
            }
        }
        var rootOn = false
        val rootPort = object : RootSettingsPort {
            override fun suPresent() = true
            override fun commandsEnabled() = rootOn
            override fun disableCommands() {
                rootOn = false
            }
        }
        var memoryWiped = false
        val memoryPort = object : MemorySettingsPort {
            override fun statusSummary() = "always_on"
            override fun wipeAll() {
                memoryWiped = true
            }
        }

        val deps = MikaSettingsDeps(
            flags = flags,
            providers = providers,
            dictation = dictation,
            originAccess = originStore,
            pause = pausePort,
            approvals = approvals,
            approvalControl = approvalControl,
            root = rootPort,
            memory = memoryPort,
            audit = auditLog,
        )
        return RegistryFixture(
            config = SelfConfigImpl(deps, clock = { 1_700_000_000_000L }),
            originStore = originStore,
            auditLog = auditLog,
            providerId = openAi.id,
            dictation = dictation,
            isPaused = { paused },
            isMemoryWiped = { memoryWiped },
        )
    }

    private class StubScreenPort : ScreenPort {
        override suspend fun snapshot() = ScreenSnapshot("snap-1", "com.test", emptyList(), 1080, 2400)
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok()
        override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok()
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back() = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = emptyList<Pair<String, String>>()
    }

    private fun fakeDiag(): SelfDiag = object : SelfDiag {
        override suspend fun health() = HealthReport(HealthLevel.Green, 0L, false, false, 0, emptyList(), "ok")
        override suspend fun recentFailures(windowHours: Int, subsystem: String?, limit: Int): List<FailureRecord> = emptyList()
        override suspend fun diagnoseRun(runId: String?): RunDiagnosis? = null
        override suspend fun searchLogs(query: String?, windowHours: Int, limit: Int, maxChars: Int) =
            LogSearchResult(query, windowHours, emptyList(), 0, false, emptyList())
        override suspend fun diagnoseConnection(targetType: String?, targetId: String?, verify: Boolean): List<ConnectionDiagnosis> =
            emptyList()
        override suspend fun configSnapshot(scope: String) = ConfigSnapshotResult(scope, 0L, emptyList())
    }

    @Test
    fun defaultStorePreservesSecureDefaultsAndUpgradesWithoutWidening() {
        val prefs = MemPrefs()
        // Simulate an older install with one unrelated key present.
        prefs.edit().putBoolean("legacy_unrelated_flag", true).apply()
        val store = OriginAccessStore(prefs)

        assertEquals(OriginAccessPolicy.DEFAULTS, store.policy().origins)

        for (origin in AccessOrigin.entries) {
            assertTrue("$origin normal_tasks should default ON", store.isEnabled(origin, AccessCapability.NormalTasks))
            assertFalse("$origin settings_read should default OFF", store.isEnabled(origin, AccessCapability.SettingsRead))
            assertFalse("$origin settings_write should default OFF", store.isEnabled(origin, AccessCapability.SettingsWrite))
            assertFalse("$origin diagnostics_read should default OFF", store.isEnabled(origin, AccessCapability.DiagnosticsRead))
        }

        assertFalse(allowsSelfConfig(spec(origin = RunOrigin.Mcp), conditionCheck = false, policy = store.policy()))
        assertFalse(allowsSelfConfig(spec(origin = RunOrigin.Trigger, attendance = Attendance.Unattended), conditionCheck = false, policy = store.policy()))
        assertFalse(allowsSelfConfig(spec(origin = RunOrigin.Channel, guest = true), conditionCheck = false, policy = store.policy()))
        assertFalse(allowsSelfConfig(spec(origin = RunOrigin.Ui, readOnly = true), conditionCheck = false, policy = store.policy()))
    }

    @Test
    fun everyTogglePerOriginUpdatesResolveOriginAccessAndPersists() {
        val prefs = MemPrefs()
        val store = OriginAccessStore(prefs)
        val specs = mapOf(
            AccessOrigin.ExternalMcp to spec(origin = RunOrigin.Mcp, attendance = Attendance.Unattended),
            AccessOrigin.Trigger to spec(origin = RunOrigin.Trigger, attendance = Attendance.Unattended),
            AccessOrigin.GuestChat to spec(origin = RunOrigin.Channel, guest = true),
            AccessOrigin.ReadOnly to spec(origin = RunOrigin.Ui, readOnly = true),
        )

        for (origin in AccessOrigin.entries) {
            val runSpec = specs.getValue(origin)
            for (cap in AccessCapability.entries) {
                store.setEnabled(origin, cap, true)
                val on = resolveOriginAccess(runSpec, conditionCheck = false, policy = store.policy())
                assertEquals(origin, on.origin)
                assertTrue("$origin/$cap ON", on.allows(cap))

                store.setEnabled(origin, cap, false)
                val off = resolveOriginAccess(runSpec, conditionCheck = false, policy = store.policy())
                assertEquals(origin, off.origin)
                assertFalse("$origin/$cap OFF", off.allows(cap))
            }
        }

        // Persisted overrides survive reload, and resetDefaults restores secure baseline.
        store.setEnabled(AccessOrigin.ExternalMcp, AccessCapability.DiagnosticsRead, true)
        val reloaded = OriginAccessStore(prefs)
        assertTrue(reloaded.isEnabled(AccessOrigin.ExternalMcp, AccessCapability.DiagnosticsRead))
        assertFalse(reloaded.isEnabled(AccessOrigin.ExternalMcp, AccessCapability.SettingsRead))
        reloaded.resetDefaults()
        assertEquals(OriginAccessPolicy.DEFAULTS, reloaded.policy().origins)
    }

    @Test
    fun externalMcpGranularDiagnosticsReadOnlySettingsAndAuditedWrites() = runBlocking {
        val fx = registryFixture()
        val mcpSpec = spec(origin = RunOrigin.Mcp, attendance = Attendance.Unattended)

        // 1. diagnostics_read only -> diag_health offered, settings_* omitted.
        fx.originStore.setEnabled(AccessOrigin.ExternalMcp, AccessCapability.DiagnosticsRead, true)
        val diagAccess = resolveOriginAccess(mcpSpec, conditionCheck = false, policy = fx.originStore.policy())
        assertTrue(diagAccess.diagnosticsRead)
        assertFalse(diagAccess.settingsRead)
        assertFalse(diagAccess.settingsWrite)

        val diagOnlyTools = toolDispatcher(
            StubScreenPort(),
            runSpec = mcpSpec,
            selfConfig = null,
            selfDiag = fakeDiag(),
        )
        val diagOnlyNames = diagOnlyTools.offeredNow().map { it.name }.toSet()
        assertTrue(DIAG_HEALTH in diagOnlyNames)
        assertFalse(SETTINGS_LIST in diagOnlyNames)
        assertFalse(SETTINGS_SET in diagOnlyNames)

        // 2. settings_read only -> ReadOnlySelfConfig allows read, hard-blocks writes.
        fx.originStore.setEnabled(AccessOrigin.ExternalMcp, AccessCapability.SettingsRead, true)
        val readAccess = resolveOriginAccess(mcpSpec, conditionCheck = false, policy = fx.originStore.policy())
        assertTrue(readAccess.settingsRead)
        assertFalse(readAccess.settingsWrite)
        assertTrue(allowsSelfConfig(mcpSpec, conditionCheck = false, policy = fx.originStore.policy()))

        val readOnlyConfig = ReadOnlySelfConfig(fx.config)
        val readOnlyTools = toolDispatcher(
            StubScreenPort(),
            runSpec = mcpSpec,
            selfConfig = readOnlyConfig,
            selfDiag = null,
        )
        val readOnlyNames = readOnlyTools.offeredNow().map { it.name }.toSet()
        assertTrue(SETTINGS_GET in readOnlyNames)
        assertTrue(SETTINGS_LIST in readOnlyNames)
        assertNotNull(readOnlyConfig.get("phone.operating_pace"))

        val blockedWrite = readOnlyConfig.apply(
            "phone.operating_pace",
            "human",
            confirmed = false,
            source = readAccess.origin!!.id,
        )
        assertTrue(blockedWrite is SettingWriteOutcome.Blocked)

        // 3. settings_write -> normal writes succeed and are tagged source="external_mcp" in SettingsAuditLog.
        fx.originStore.setEnabled(AccessOrigin.ExternalMcp, AccessCapability.SettingsWrite, true)
        val writeAccess = resolveOriginAccess(mcpSpec, conditionCheck = false, policy = fx.originStore.policy())
        assertTrue(writeAccess.settingsWrite)
        val writeTools = toolDispatcher(
            StubScreenPort(),
            runSpec = mcpSpec,
            selfConfig = fx.config,
            selfDiag = null,
        )
        assertTrue(SETTINGS_SET in writeTools.offeredNow().map { it.name })
        val applied = fx.config.apply(
            "phone.operating_pace",
            "human",
            confirmed = false,
            source = writeAccess.origin!!.id,
        )
        assertTrue(applied is SettingWriteOutcome.Applied)
        val lastAudit = fx.auditLog.recent(1).first()
        assertEquals("phone.operating_pace", lastAudit.settingId)
        assertEquals("human", lastAudit.newValue)
        assertEquals("external_mcp", lastAudit.source)
    }

    @Test
    fun hardLimitsHoldEvenWhenEveryToggleIsEnabled() {
        val fx = registryFixture()
        for (origin in AccessOrigin.entries) {
            for (cap in AccessCapability.entries) {
                fx.originStore.setEnabled(origin, cap, true)
            }
        }

        // Unpause is always blocked.
        val unpause = fx.config.apply("mika.paused", "false", confirmed = true, source = "external_mcp")
        assertTrue(unpause is SettingWriteOutcome.Blocked)
        assertTrue(fx.isPaused())

        // Autonomous mode cannot be turned on remotely or from chat.
        val auto = fx.config.apply("phone.autonomous_mode", "true", confirmed = true, source = "external_mcp")
        assertTrue(auto is SettingWriteOutcome.Blocked)

        // Root commands cannot be enabled remotely or from chat.
        val root = fx.config.apply("phone.root_commands", "true", confirmed = true, source = "external_mcp")
        assertTrue(root is SettingWriteOutcome.Blocked)

        // Destructive settings require confirmation.
        val wipe = fx.config.apply("memory.clear_all", "clear", confirmed = false, source = "external_mcp")
        assertTrue(wipe is SettingWriteOutcome.ConfirmationRequired)
        assertFalse(fx.isMemoryWiped())

        // Secrets are redacted on read.
        val keySnap = fx.config.get("provider.${fx.providerId}.key")
        assertNotNull(keySnap)
        assertFalse(keySnap!!.currentValue.contains("sk-top-secret-origin-test-key-99999"))
    }

    @Test
    fun externalMcpIsBlockedFromChangingAnyAccessToggleWhileOwnerCan() {
        val fx = registryFixture()

        for (origin in AccessOrigin.entries) {
            for (cap in AccessCapability.entries) {
                val id = "access.${origin.id}.${cap.id}"
                assertNotNull("Missing registry entry $id", fx.config.get(id))

                val mcpAttempt = fx.config.apply(id, "true", confirmed = true, source = "external_mcp")
                assertTrue("Expected Blocked for external_mcp on $id", mcpAttempt is SettingWriteOutcome.Blocked)
                assertEquals(SettingsAuditOutcome.BlockedGuardrail.wire, fx.auditLog.recent(1).first().outcome)
                assertEquals("external_mcp", fx.auditLog.recent(1).first().source)
            }
        }

        // Verify defaults remain unchanged after blocked attempts.
        assertEquals(OriginAccessPolicy.DEFAULTS, fx.originStore.policy().origins)

        // Owner sources ("chat" and "ui") can toggle access.* entries.
        val chatOn = fx.config.apply("access.external_mcp.diagnostics_read", "true", confirmed = false, source = "chat")
        assertTrue(chatOn is SettingWriteOutcome.Applied)
        assertTrue(fx.originStore.isEnabled(AccessOrigin.ExternalMcp, AccessCapability.DiagnosticsRead))

        val uiOff = fx.config.apply("access.external_mcp.diagnostics_read", "false", confirmed = false, source = "ui")
        assertTrue(uiOff is SettingWriteOutcome.Applied)
        assertFalse(fx.originStore.isEnabled(AccessOrigin.ExternalMcp, AccessCapability.DiagnosticsRead))
    }

    @Test
    fun dictationRegistryReflectsCleanupRemovalAutoDetectAndLanguageValidation() {
        val fx = registryFixture()

        assertNull("dictation.cleanup_level should be removed", fx.config.get("dictation.cleanup_level"))
        val autoDetect = fx.config.get("dictation.auto_detect")
        assertNotNull("dictation.auto_detect should exist", autoDetect)
        assertEquals("true", autoDetect!!.currentValue)

        val turnOff = fx.config.apply("dictation.auto_detect", "false")
        assertTrue(turnOff is SettingWriteOutcome.Applied)
        assertFalse(fx.dictation.autoDetectLanguage)

        val badLang = fx.config.apply("dictation.languages", "az,zz,en")
        assertTrue(badLang is SettingWriteOutcome.Invalid)
        badLang as SettingWriteOutcome.Invalid
        assertTrue(badLang.reason.contains("zz"))
        assertTrue(DictationLanguages.ALL.all { it.code in badLang.reason })

        val goodLang = fx.config.apply("dictation.languages", "AZ, en, ru")
        assertTrue(goodLang is SettingWriteOutcome.Applied)
        assertEquals("az,en,ru", fx.dictation.languages)
    }

    private class MemPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(k: String, d: String?) = map[k] as? String ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) =
            (map[k] as? Set<*>)?.filterIsInstance<String>()?.toMutableSet() ?: d
        override fun getInt(k: String, d: Int) = map[k] as? Int ?: d
        override fun getLong(k: String, d: Long) = map[k] as? Long ?: d
        override fun getFloat(k: String, d: Float) = map[k] as? Float ?: d
        override fun getBoolean(k: String, d: Boolean) = map[k] as? Boolean ?: d
        override fun contains(k: String) = k in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var cleared = false
            override fun putString(k: String, v: String?) = apply { pending[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { pending[k] = v?.toSet() }
            override fun putInt(k: String, v: Int) = apply { pending[k] = v }
            override fun putLong(k: String, v: Long) = apply { pending[k] = v }
            override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
            override fun remove(k: String) = apply { pending[k] = null }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (cleared) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }
}
