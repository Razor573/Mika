package com.wangzan101.mika.settings

import android.content.SharedPreferences
import com.wangzan101.mika.calls.CallSettings
import com.wangzan101.mika.channel.ChannelGroupPolicy
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.self.SettingEffect
import com.wangzan101.mika.core.self.SettingSensitivity
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.task.allowsSelfConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SelfConfigImplTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
        override fun decrypt(data: ByteArray): ByteArray = data.copyOf()
    }

    @Test fun removeProviderRequiresUniqueName() {
        val fx = fullFixture()
        fun add(name: String, host: String) = fx.providers.connect(
            name = name, kind = ProviderConfig.Kind.OpenAiResponses, baseUrl = host,
            apiKey = "test", models = listOf(ListedModel("m")),
        )
        val first = add("智谱", "https://a.example/v1")
        val second = add("火山引擎", "https://b.example/v1")
        fx.config.apply("providers.remove", "通义", confirmed = true)
        assertNotNull(fx.providers.provider(first.id))
        assertTrue(fx.config.apply("providers.remove", "火山") is SettingWriteOutcome.Invalid)
        assertNotNull(fx.providers.provider(second.id))
        fx.config.apply("providers.remove", "火山引擎", confirmed = true)
        assertNull(fx.providers.provider(second.id))
        assertNotNull(fx.providers.provider(first.id))
    }

    @Test fun destructiveProviderActionsNeverGuessFromSlugsKindsOrSubstrings() {
        val fx = fullFixture()
        val saved = fx.providers.connect(
            name = "甲AI", kind = ProviderConfig.Kind.ChatGpt, baseUrl = "https://a.example/v1",
            apiKey = null, models = listOf(ListedModel("m")), nickname = "私人账号",
        )
        for (action in listOf("providers.remove", "providers.sign_out")) {
            for (ref in listOf("乙AI", "甲", "AI", "ChatGpt", "私人")) {
                assertTrue("$action $ref", fx.config.apply(action, ref) is SettingWriteOutcome.Invalid)
            }
            assertTrue(fx.config.apply(action, "私人账号") is SettingWriteOutcome.ConfirmationRequired)
            assertTrue(fx.config.apply(action, saved.id) is SettingWriteOutcome.ConfirmationRequired)
        }
        assertNotNull(fx.providers.provider(saved.id))
    }

    @Test fun ambiguousFullNameOrNicknameNeedsAnId() {
        val fx = fullFixture()
        fx.providers.connect("Second", ProviderConfig.Kind.Gemini, "https://other.example/v1",
            "test", listOf(ListedModel("m")), nickname = "OpenAI")
        assertTrue(fx.config.apply("providers.remove", "openai") is SettingWriteOutcome.Invalid)
        assertTrue(fx.config.apply("providers.remove", fx.openAi.id) is SettingWriteOutcome.ConfirmationRequired)
    }

    @Test fun nonUniqueAndLossyKeyAliasesCannotTargetAnotherProvider() {
        val fx = fullFixture()
        fun add(name: String, host: String) = fx.providers.connect(
            name, ProviderConfig.Kind.OpenAiResponses, "https://$host.example/v1", "test", emptyList(),
        )
        val mixed = add("甲AI", "a")
        add("中文", "b")
        add("OpenAI!", "c")
        for (key in listOf("api_key.ai", "key.", "api_key.openai")) assertNull(fx.config.get(key))
        assertNotNull(fx.config.get("provider.${mixed.id}.key"))
        assertNotNull(fx.config.get("api_key.gemini"))
    }

    private fun fullFixture(
        supportedDevBuild: Boolean = true,
        toolCalls: Boolean = true,
        onProbe: () -> Unit = {},
    ): Fixture {
        val dir = tmp.newFolder()
        val cipher = PlainCipher()
        val prefs = MemPrefs()
        val flags = FeatureFlags(prefs)
        val providers = ProviderStore(File(dir, "providers"), cipher, modelFactory = { cfg, _, _, _ ->
            object : ChatModel {
                override val name = cfg.model
                override val capabilities = cfg.capabilities
                override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                    onProbe()
                    return if (toolCalls) ModelReply(listOf(Part.ToolCall("c1", "get_time", "{}")), StopReason.ToolUse, null)
                    else ModelReply(listOf(Part.Text("hi")), StopReason.EndTurn, null)
                }
            }
        })
        val openAi = providers.connect(
            name = "OpenAI",
            kind = ProviderConfig.Kind.OpenAiResponses,
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-openai-initial-secret-1234567890",
            models = listOf(ListedModel("gpt-5"), ListedModel("gpt-4o-mini")),
        )
        val gemini = providers.connect(
            name = "Gemini",
            kind = ProviderConfig.Kind.Gemini,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIzaSyGeminiInitialSecretKey012345678901",
            models = listOf(ListedModel("gemini-2.5-pro"), ListedModel("gemini-2.5-flash")),
        )
        providers.use(ModelRole.Main, openAi.id, "gpt-5", Capabilities(toolCalls = true, vision = true, contextTokens = 128_000, reasoning = true))

        val decision = DecisionSettings(File(dir, "decision"), cipher)
        val imageModels = ImageModelSettings(MemPrefs(), cipher)
        val videoSettings = VideoSettings(MemPrefs(), cipher)
        val voiceSettings = VoiceSettings(MemPrefs())
        val callSettings = CallSettings(MemPrefs(), cipher)
        val mcpServers = McpServerStore(File(dir, "mcp"), cipher)
        val originAccess = OriginAccessStore(MemPrefs())
        val approvals = ApprovalStore(File(dir, "approvals.json"))
        val approvalControl = ApprovalControl(approvals)
        val appAccess = AppAccessStore(File(dir, "app-access.json"))
        val deviceAccess = DeviceAccessSettings(File(dir, "device-access"), cipher)
        val deviceDirs = DeviceDirectoryStore(MemPrefs())
        val personas = PersonaStore(File(dir, "personas"))
        val webSearch = WebSearchSettings(MemPrefs(), cipher)
        val browserSearch = com.wangzan101.mika.browser.SearchEngineStore(File(dir, "browser"))
        val netProxy = NetProxyStore(File(dir, "proxy"), cipher)
        val envVars = EnvVarStore(File(dir, "env"))
        val auditLog = SettingsAuditLog(File(dir, "audit"))

        val triggers = mutableListOf(
            TriggerDefinition(id = "t1", threadId = "c1", goal = "Morning digest", nextAtMs = 1_800_000_000_000L, enabled = true),
            TriggerDefinition(id = "t2", threadId = "c2", goal = "Price check", nextAtMs = 1_800_000_100_000L, enabled = true),
        )
        val schedulesPort = object : SchedulesSettingsPort {
            override fun list() = triggers.toList()
            override fun setEnabled(id: String, enabled: Boolean): Boolean {
                val i = triggers.indexOfFirst { it.id == id }
                if (i < 0) return false
                triggers[i] = triggers[i].copy(enabled = enabled)
                return true
            }
            override fun remove(id: String) { triggers.removeAll { it.id == id } }
            override fun canScheduleExactly() = true
        }

        var inboundNet = false
        var inboundPort = 8765
        var inboundUsb = false
        var inboundMode = TailscaleSettings.TAILSCALE
        var relayOn = false
        var tsOn = false
        val mcpInbound = object : McpInboundPort {
            override fun networkEnabled() = inboundNet
            override fun setNetworkEnabled(on: Boolean) { inboundNet = on }
            override fun port() = inboundPort
            override fun setPort(port: Int) { inboundPort = port }
            override fun usbEnabled() = inboundUsb
            override fun setUsbEnabled(on: Boolean) { inboundUsb = on }
            override fun remoteMode() = inboundMode
            override fun setRemoteMode(mode: String) { inboundMode = mode }
            override fun relayPaired() = true
            override fun relayEnabled() = relayOn
            override fun setRelayEnabled(on: Boolean) { relayOn = on }
            override fun tailscaleSupported() = true
            override fun tailscaleEnabled() = tsOn
            override fun setTailscaleEnabled(on: Boolean) { tsOn = on }
            override fun tokenConfigured() = true
        }

        var proactiveOn = false
        val allowedNoticeApps = mutableSetOf("com.example.chat")
        val proactivePort = object : ProactiveSettingsPort {
            override fun enabled() = proactiveOn
            override fun setEnabled(on: Boolean) { proactiveOn = on }
            override fun notificationAccessGranted() = true
            override fun allowedApps() = allowedNoticeApps.toSet()
            override fun setAllowed(pkg: String, allowed: Boolean) {
                if (allowed) allowedNoticeApps += pkg else allowedNoticeApps -= pkg
            }
        }

        var tgBound = true
        var tgEnabled = true
        var tgPolicy = ChannelGroupPolicy()
        val channelsPort = object : ChannelsSettingsPort {
            override fun list() = listOf(
                ChannelInfo("telegram", "Telegram", tgBound, tgEnabled, if (tgEnabled) "Connected" else "Off", true, tgPolicy),
            )
            override fun setEnabled(id: String, enabled: Boolean): Boolean {
                if (id != "telegram" || (enabled && !tgBound)) return false
                tgEnabled = enabled; return true
            }
            override fun unbind(id: String) { if (id == "telegram") { tgBound = false; tgEnabled = false } }
            override fun updateGroupPolicy(id: String, transform: (ChannelGroupPolicy) -> ChannelGroupPolicy): Boolean {
                if (id != "telegram") return false
                tgPolicy = transform(tgPolicy); return true
            }
        }

        var memoryWiped = false
        val memoryPort = object : MemorySettingsPort {
            override fun statusSummary() = if (memoryWiped) "always_on (memories=0, personal_skills=0, task_memories=0)" else "always_on (memories=3, personal_skills=1, task_memories=2)"
            override fun wipeAll() { memoryWiped = true }
        }

        var sandboxNet = false
        var workspacesCleared = 0
        var sandboxReset = false
        val sandboxPort = object : SandboxSettingsPort {
            override fun statusSummary() = "ready"
            override fun supported() = true
            override fun networkAllowed() = sandboxNet
            override fun setNetworkAllowed(on: Boolean) { sandboxNet = on }
            override fun clearWorkspaces(): Int { workspacesCleared = 2; return 2 }
            override fun resetRuntime() { sandboxReset = true }
        }

        val pluginList = mutableListOf(PluginInfo("p.demo", "Demo Plugin", "1.0.0", true))
        val pluginsPort = object : PluginsSettingsPort {
            override fun list() = pluginList.toList()
            override fun setEnabled(id: String, enabled: Boolean): Boolean {
                val i = pluginList.indexOfFirst { it.id == id }
                if (i < 0) return false
                pluginList[i] = pluginList[i].copy(enabled = enabled); return true
            }
            override fun uninstall(id: String) = pluginList.removeAll { it.id == id }
        }

        var rootOn = true
        val rootPort = object : RootSettingsPort {
            override fun suPresent() = true
            override fun commandsEnabled() = rootOn
            override fun disableCommands() { rootOn = false }
        }

        var lang = AppLanguage.System
        val langPort = object : LanguageSettingsPort {
            override fun current() = lang
            override fun set(language: AppLanguage) { lang = language }
            override fun takesEffectImmediately() = true
        }

        var tileOn = false
        val tilePort = object : CapsuleTilePort {
            override fun isAvailable() = tileOn
            override fun setAvailable(on: Boolean) { tileOn = on }
        }

        var bgSet = true
        var logoSet = true
        val skinPort = object : MediaSkinPort {
            override fun hasBackgroundImage() = bgSet
            override fun clearBackgroundImage() { bgSet = false }
            override fun hasCustomLogo() = logoSet
            override fun clearCustomLogo() { logoSet = false }
        }

        var mirrorsOn = true
        val updatesPort = object : UpdatesSettingsPort {
            override fun statusSummary() = "version=0.1.75 (76), latest_checked=up_to_date_or_unchecked, auto_update=enabled"
            override fun mirrorsEnabled() = mirrorsOn
            override fun setMirrorsEnabled(on: Boolean) { mirrorsOn = on }
        }

        var devDeepLinks = false
        var devTraces = false
        var devLimit = 50
        var devGrounding = false
        val devPort = object : DeveloperSettingsPort {
            override val supportedBuild = supportedDevBuild
            override fun deepLinks() = devDeepLinks
            override fun setDeepLinks(on: Boolean) { devDeepLinks = on }
            override fun detailedTraces() = devTraces
            override fun setDetailedTraces(on: Boolean) { devTraces = on }
            override fun traceLimitMiB() = devLimit
            override fun setTraceLimitMiB(limitMiB: Int) { devLimit = limitMiB }
            override fun visionGroundingVerified() = devGrounding
            override fun setVisionGroundingVerified(verified: Boolean) { devGrounding = verified }
        }

        val deps = MikaSettingsDeps(
            flags = flags,
            providers = providers,
            decision = decision,
            imageModels = imageModels,
            videoSettings = videoSettings,
            voiceSettings = voiceSettings,
            callSettings = callSettings,
            mcpServers = mcpServers,
            mcpInbound = mcpInbound,
            originAccess = originAccess,
            schedules = schedulesPort,
            pause = null,
            approvals = approvals,
            approvalControl = approvalControl,
            appAccess = appAccess,
            deviceAccess = deviceAccess,
            deviceDirectories = deviceDirs,
            root = rootPort,
            permissions = PermissionsReadPort { "accessibility=on, helper=running, notifications=true" },
            proactive = proactivePort,
            channels = channelsPort,
            memory = memoryPort,
            personas = personas,
            webSearch = webSearch,
            browserSearch = browserSearch,
            netProxy = netProxy,
            sandbox = sandboxPort,
            plugins = pluginsPort,
            envVars = envVars,
            language = langPort,
            capsuleTile = tilePort,
            mediaSkin = skinPort,
            updates = updatesPort,
            developer = devPort,
            audit = auditLog,
        )
        return Fixture(
            config = SelfConfigImpl(deps, clock = { 1_700_000_000_000L }),
            providers = providers,
            openAi = openAi,
            gemini = gemini,
            mcpServers = mcpServers,
            auditLog = auditLog,
            auditDir = File(dir, "audit"),
            flags = flags,
            approvals = approvals,
            appAccess = appAccess,
            netProxy = netProxy,
            envVars = envVars,
            isMemoryWiped = { memoryWiped },
            isSandboxReset = { sandboxReset },
        )
    }

    private data class Fixture(
        val config: SelfConfigImpl,
        val providers: ProviderStore,
        val openAi: Provider,
        val gemini: Provider,
        val mcpServers: McpServerStore,
        val auditLog: SettingsAuditLog,
        val auditDir: File,
        val flags: FeatureFlags,
        val approvals: ApprovalStore,
        val appAccess: AppAccessStore,
        val netProxy: NetProxyStore,
        val envVars: EnvVarStore,
        val isMemoryWiped: () -> Boolean,
        val isSandboxReset: () -> Boolean,
    )

    @Test fun invalidLightFallbackKeepsExistingChain() {
        val fx = fullFixture()
        fx.config.apply("model.light", "Gemini/gemini-2.5-pro")
        val key = "model.fallbacks.light"
        fx.config.apply(key, "OpenAI/gpt-4o-mini")
        val before = fx.providers.roles.value.fallbacks(ModelRole.Light)
        assertEquals(1, before.size)
        assertTrue(fx.config.apply(key, "Gemini/gemini-2.5-pro") is SettingWriteOutcome.Invalid)
        assertEquals(before, fx.providers.roles.value.fallbacks(ModelRole.Light))
    }

    @Test fun emptyArrayClearsFallbacksAndInvalidInputDoesNot() {
        val fx = fullFixture()
        val key = "model.fallbacks.light"
        assertTrue(fx.config.apply(key, "Gemini/gemini-2.5-pro") is SettingWriteOutcome.Applied)
        val before = fx.providers.roles.value
        for (value in listOf("[null]", "[1]", "[{}]", "[", ",", "OpenAI/gpt-4o-mini,OpenAI/gpt-4o-mini")) {
            assertTrue(value, fx.config.apply(key, value) is SettingWriteOutcome.Invalid)
            assertEquals(before, fx.providers.roles.value)
        }
        assertTrue(fx.config.apply(key, "[ ]") is SettingWriteOutcome.Applied)
        assertTrue(fx.providers.roles.value.fallbacks(ModelRole.Light).isEmpty())
    }

    @Test fun replacingTheChainPreservesOrderAndModelPunctuation() {
        val fx = fullFixture()
        val model = "vendor/name;v2|large"
        val custom = fx.providers.connect("Custom", ProviderConfig.Kind.OpenAiResponses,
            "https://custom.example/v1", "test", listOf(ListedModel(model)))
        val key = "model.fallbacks.main"
        val list = """["Gemini/gemini-2.5-pro", "Custom/$model"]"""
        assertTrue(fx.config.apply(key, list) is SettingWriteOutcome.Applied)
        val chain = fx.providers.roles.value.fallbacks(ModelRole.Main).map { fx.providers.configById(it)!! }
        assertEquals(listOf("gemini-2.5-pro", model), chain.map { it.model })
        assertEquals(custom.id, chain.last().providerId)
        assertTrue(fx.config.apply(key, "none") is SettingWriteOutcome.Applied)
        assertTrue(fx.providers.roles.value.fallbacks(ModelRole.Main).isEmpty())
        assertNotNull(fx.providers.configFor(ModelRole.Main))
    }

    @Test fun failedFallbackSaveKeepsRolesAndConfigsIntact() {
        val fx = fullFixture()
        val key = "model.fallbacks.main"
        assertTrue(fx.config.apply(key, "Gemini/gemini-2.5-pro") is SettingWriteOutcome.Applied)
        val roles = fx.providers.roles.value
        val configs = fx.providers.configs.value
        val file = fx.providers.configFile
        check(file.delete() && file.mkdir())
        assertTrue(fx.config.apply(key, "OpenAI/gpt-4o-mini") is SettingWriteOutcome.Blocked)
        assertEquals(roles, fx.providers.roles.value)
        assertEquals(configs, fx.providers.configs.value)
    }

    @Test fun everyRegisteredSettingIsReadableAndNeverLeaksSecrets() {
        val fx = fullFixture()
        val all = fx.config.list()
        assertTrue("Expected comprehensive registry (got ${all.size})", all.size >= 70)
        // Unique IDs
        assertEquals(all.size, all.map { it.definition.id }.toSet().size)
        for (snap in all) {
            val def = snap.definition
            assertTrue("Blank name for ${def.id}", def.name.isNotBlank())
            assertTrue("Blank category for ${def.id}", def.category.isNotBlank())
            assertTrue("Blank description for ${def.id}", def.description.isNotBlank())
            val got = fx.config.get(def.id)
            assertNotNull("get(${def.id}) returned null", got)
            assertFalse("OpenAI key leaked in ${def.id}", snap.currentValue.contains("sk-openai-initial"))
            assertFalse("Gemini key leaked in ${def.id}", snap.currentValue.contains("AIzaSyGeminiInitial"))
        }
        val ids = all.map { it.definition.id }
        assertTrue(ids.none { it.contains("applicationId", ignoreCase = true) })
        assertTrue(ids.none { it.contains("signing", ignoreCase = true) })
        assertTrue(ids.none { it.contains("update_source", ignoreCase = true) })
        assertTrue(ids.none { it.contains("pricing", ignoreCase = true) })
    }

    @Test fun lateProbeDoesNotReplaceANewerMainSelection() {
        lateinit var fx: Fixture
        fx = fullFixture(onProbe = {
            check(fx.providers.use(ModelRole.Main, fx.openAi.id, "gpt-4o-mini", Capabilities(true, false, 128_000, false)))
        })
        val result = fx.config.apply("model.main", "Gemini/gemini-2.5-pro")
        assertEquals("gpt-4o-mini", fx.providers.configFor(ModelRole.Main)?.model)
        assertFalse("gemini-2.5-pro" in fx.providers.provider(fx.gemini.id)!!.verifiedModels)
        assertTrue(result is SettingWriteOutcome.Invalid)
    }

    @Test fun blockingToolReplyAfterTheDeadlineIsRejected() {
        assertFalse(mainModelProbePassed(timeoutMs = 10L) {
            Thread.sleep(30L)
            ProbeResult.ToolCalled
        })
    }

    @Test fun lateProbeCannotVerifyAChangedProvider() {
        lateinit var fx: Fixture
        fx = fullFixture(onProbe = { fx.providers.markTyped(fx.gemini.id, "another-model") })
        val before = fx.providers.configFor(ModelRole.Main)
        val result = fx.config.apply("model.main", "Gemini/gemini-2.5-pro")
        assertTrue(result is SettingWriteOutcome.Invalid)
        assertEquals(before, fx.providers.configFor(ModelRole.Main))
        assertFalse("gemini-2.5-pro" in fx.providers.provider(fx.gemini.id)!!.verifiedModels)
    }

    @Test fun mainModelRejectsTextOnlyReply() {
        val fx = fullFixture(toolCalls = false)
        val before = fx.providers.configFor(ModelRole.Main)
        fx.config.apply("model.main", "Gemini/gemini-2.5-pro")
        assertEquals(before, fx.providers.configFor(ModelRole.Main))
    }

    @Test fun openAiAndGeminiModelsReasoningAndProviderLifecycleWorkEndToEnd() {
        val fx = fullFixture()
        val switchGemini = fx.config.apply("model.main", "Gemini/gemini-2.5-pro")
        assertTrue("Expected Applied, got $switchGemini", switchGemini is SettingWriteOutcome.Applied)
        switchGemini as SettingWriteOutcome.Applied
        assertTrue(switchGemini.oldDisplay.contains("gpt-5"))
        assertTrue(switchGemini.newDisplay.contains("gemini-2.5-pro"))
        val mainCfg = fx.providers.configFor(ModelRole.Main)!!
        assertEquals(ProviderConfig.Kind.Gemini, mainCfg.kind)

        // Add a brand-new provider via providers.add (secret never echoed)
        val newApiKey = "sk-added-provider-secret-999999"
        val addPayload = """{"name":"OpenAI Staging","kind":"openai_compat","baseUrl":"https://staging.example.com/v1","apiKey":"$newApiKey","models":["gpt-4o-mini"]}"""
        val addRes = fx.config.apply("providers.add", addPayload)
        assertTrue("Expected Applied, got $addRes", addRes is SettingWriteOutcome.Applied)
        assertFalse(addRes.toString().contains(newApiKey))
        assertNotNull(fx.providers.providers.value.firstOrNull { it.name == "OpenAI Staging" })

        // Non-existent model rejected with no change
        val badModel = fx.config.apply("model.main", "Gemini/nonexistent-model-999")
        assertTrue(badModel is SettingWriteOutcome.Invalid)
        assertEquals("gemini-2.5-pro", fx.providers.configFor(ModelRole.Main)!!.model)

        // Remove provider requires destructive confirmation
        val rmUnconfirmed = fx.config.apply("providers.remove", fx.openAi.id, confirmed = false)
        assertTrue(rmUnconfirmed is SettingWriteOutcome.ConfirmationRequired)
        assertNotNull(fx.providers.provider(fx.openAi.id))

        val rmConfirmed = fx.config.apply("providers.remove", fx.openAi.id, confirmed = true)
        assertTrue(rmConfirmed is SettingWriteOutcome.Applied)
        assertNull(fx.providers.provider(fx.openAi.id))
    }

    @Test fun invalidContextDoesNotResetStoredTimeout() {
        val config = fullFixture().config
        val key = "model.context.main"
        assertTrue(config.apply(key, """{"readTimeoutSeconds":180}""") is SettingWriteOutcome.Applied)
        for (value in listOf("\"abc\"", "true", "1.5", "{}", "[]")) {
            assertTrue(config.apply(key, """{"readTimeoutSeconds":$value}""") is SettingWriteOutcome.Invalid)
            assertTrue(config.get(key)!!.currentValue.contains("180"))
        }
        assertTrue(config.apply(key, """{"readTimeoutSeconds":null}""") is SettingWriteOutcome.Applied)
        assertFalse(config.get(key)!!.currentValue.contains("180"))
    }

    @Test fun apiKeysProxyAndEnvSecretsNeverLeakIntoReturnsOrAuditFile() {
        val fx = fullFixture()
        val secretKey = "sk-rotated-openai-top-secret-xyz987"
        val out = fx.config.apply("provider.${fx.openAi.id}.key", secretKey)
        assertTrue(out is SettingWriteOutcome.Applied)
        out as SettingWriteOutcome.Applied
        assertEquals("key replaced", out.newDisplay)
        assertFalse(out.toString().contains(secretKey))
        assertFalse(out.toString().contains("xyz987"))

        // Clearing key requires confirmation
        val clearAsk = fx.config.apply("provider.${fx.openAi.id}.key", "clear", confirmed = false)
        assertTrue(clearAsk is SettingWriteOutcome.ConfirmationRequired)
        assertTrue(fx.providers.hasKey(fx.openAi.id))

        // Proxy with credentials never leaks password
        val proxySet = fx.config.apply("network.proxy", "http://alice:supersecretpass99@proxy.example.com:8080")
        assertTrue(proxySet is SettingWriteOutcome.Applied)
        proxySet as SettingWriteOutcome.Applied
        assertFalse(proxySet.newDisplay.contains("supersecretpass99"))
        assertFalse(fx.config.get("network.proxy")!!.currentValue.contains("supersecretpass99"))

        // Env var never leaks value
        val envSet = fx.config.apply("env_vars.set", """{"key":"MY_SECRET_TOKEN","value":"env-secret-value-777"}""")
        assertTrue(envSet is SettingWriteOutcome.Applied)
        assertFalse(envSet.toString().contains("env-secret-value-777"))
        assertFalse(fx.config.get("env_vars.list")!!.currentValue.contains("env-secret-value-777"))

        // Verify persisted audit file on disk contains ZERO secrets
        val auditFile = File(fx.auditDir, SettingsAuditLog.FILE_NAME)
        assertTrue(auditFile.isFile)
        val rawAudit = auditFile.readText()
        assertFalse(rawAudit.contains(secretKey))
        assertFalse(rawAudit.contains("supersecretpass99"))
        assertFalse(rawAudit.contains("env-secret-value-777"))
    }

    @Test fun mediaModelNamesPreserveNamespace() {
        val config = fullFixture().config
        val backend = com.wangzan101.mika.core.model.VideoBackends.all.first().id
        config.apply("model.image", "OpenAI/black-forest-labs/FLUX.1-dev/openai-images")
        assertTrue(config.get("model.image")!!.currentValue.contains("black-forest-labs/FLUX.1-dev"))
        config.apply("model.video", "OpenAI/Wan-AI/Wan2.1-T2V-14B/$backend")
        assertTrue(config.get("model.video")!!.currentValue.contains("Wan-AI/Wan2.1-T2V-14B"))
    }

    @Test fun mediaModelTyposCannotBecomePartOfTheModelName() {
        val config = fullFixture().config
        for ((key, bad) in listOf("model.image" to "openai-imagse", "model.video" to "openai-videos-typo")) {
            val before = config.get(key)!!.currentValue
            for (value in listOf("OpenAI/flux/$bad", "OpenAI/vendor/flux/$bad", "OpenAI//flux", "OpenAI/flux|suffix")) {
                assertTrue(value, config.apply(key, value) is SettingWriteOutcome.Invalid)
                assertEquals(before, config.get(key)!!.currentValue)
            }
        }
    }

    @Test fun explicitModelSyntaxPreservesSlashesAndProtocolLikeSuffixes() {
        val config = fullFixture().config
        val backend = com.wangzan101.mika.core.model.VideoBackends.all.first().id
        for ((key, model) in listOf("model.image" to "vendor/openai-images", "model.video" to "vendor/$backend")) {
            assertTrue(key, config.apply(key, "OpenAI:$model") is SettingWriteOutcome.Applied)
            assertTrue(config.get(key)!!.currentValue.contains(model))
        }
    }

    @Test fun defaultMediaOptionsAndChatModelPathsRoundTrip() {
        val fx = fullFixture()
        for (key in listOf("model.image", "model.video")) {
            assertTrue(fx.config.apply(key, "OpenAI/plain") is SettingWriteOutcome.Applied)
            assertTrue(fx.config.apply(key, "OpenAI:vendor/name") is SettingWriteOutcome.Applied)
            assertTrue(fx.config.get(key)!!.currentValue.contains("vendor/name"))
            assertTrue(fx.config.apply(key, "off") is SettingWriteOutcome.Applied)
            assertEquals("off", fx.config.get(key)!!.currentValue)
        }
        assertTrue(fx.config.apply("model.image", "OpenAI:组织/模型🌙") is SettingWriteOutcome.Applied)
        assertTrue(fx.config.get("model.image")!!.currentValue.contains("组织/模型🌙"))
        val p = fx.providers.connect("Router", ProviderConfig.Kind.OpenAiResponses,
            "https://router.example/v1", "test", listOf(ListedModel("vendor/model:free")))
        assertTrue(fx.config.apply("model.light", "${p.id}:vendor/model:free") is SettingWriteOutcome.Applied)
        assertEquals("vendor/model:free", fx.providers.configFor(ModelRole.Light)?.model)
    }

    @Test fun capsuleShortcutsValidateAndReadBackWithoutInventingSavedTasks() {
        val fx = fullFixture()
        val key = "capsule.shortcuts"
        assertTrue(fx.config.apply(key, "settings, Talk") is SettingWriteOutcome.Applied)
        assertEquals("Settings,Talk", fx.config.get(key)!!.currentValue)
        for (bad in listOf("", "Talk,talk", "Talk,Type,Teach,Settings,Favorites", "Saved:made-up", "MiniApp:missing")) {
            assertTrue(fx.config.apply(key, bad) is SettingWriteOutcome.Invalid)
            assertEquals("Settings,Talk", fx.config.get(key)!!.currentValue)
        }
    }

    @Test fun deletingMcpServerRequiresCompleteReferenceAndDoesNotShowEndpoint() {
        val fx = fullFixture()
        val added = fx.config.apply("mcp.server.add",
            """{"name":"Work GitHub","url":"https://mcp.example.com/private-path","transport":"streamable-http"}""")
        assertTrue(added is SettingWriteOutcome.Applied)
        assertTrue(fx.config.apply("mcp.server.remove", "GitHub", confirmed = true) is SettingWriteOutcome.Invalid)
        val ask = fx.config.apply("mcp.server.remove", "Work GitHub")
        assertTrue(ask is SettingWriteOutcome.ConfirmationRequired)
        assertFalse(ask.toString().contains("private-path"))
        assertEquals(1, fx.mcpServers.servers.value.size)
    }

    @Test fun mcpServerLifecycleAddEditToggleTokenAndDestructiveRemove() {
        val fx = fullFixture()
        val mcpSecret = "mcp-bearer-secret-token-5555"
        val added = fx.config.apply(
            "mcp.server.add",
            """{"name":"GitHub","url":"https://mcp.example.com/sse","transport":"streamable-http","token":"$mcpSecret","timeoutSec":45}""",
        )
        assertTrue("Expected Applied, got $added", added is SettingWriteOutcome.Applied)
        assertFalse(added.toString().contains(mcpSecret))
        assertEquals(1, fx.mcpServers.servers.value.size)
        val server = fx.mcpServers.servers.value.first()
        assertTrue(fx.mcpServers.hasToken(server.id))

        val listJson = fx.config.get("mcp.servers")!!.currentValue
        assertTrue(listJson.contains("GitHub"))
        assertFalse(listJson.contains(mcpSecret))

        val disable = fx.config.apply("mcp.server.${server.id}.enabled", "false")
        assertTrue(disable is SettingWriteOutcome.Applied)
        assertFalse(fx.mcpServers.servers.value.first().enabled)

        val edit = fx.config.apply("mcp.server.${server.id}.config", """{"timeoutSec":90,"name":"GitHub Prod"}""")
        assertTrue(edit is SettingWriteOutcome.Applied)
        assertEquals(90, fx.mcpServers.servers.value.first().timeoutSec)
        assertEquals("GitHub Prod", fx.mcpServers.servers.value.first().name)

        val rmBlocked = fx.config.apply("mcp.server.remove", server.id, confirmed = false)
        assertTrue(rmBlocked is SettingWriteOutcome.ConfirmationRequired)
        assertEquals(1, fx.mcpServers.servers.value.size)

        val rmConfirmed = fx.config.apply("mcp.server.remove", server.id, confirmed = true)
        assertTrue(rmConfirmed is SettingWriteOutcome.Applied)
        assertTrue(fx.mcpServers.servers.value.isEmpty())
    }

    @Test fun mcpServerConfigRedactsUrlsCommandsAndSensitiveAuditFailures() {
        val fx = fullFixture()
        val added = fx.config.apply(
            "mcp.server.add",
            """{"name":"CredMcp","url":"https://mcp.example.com/sse?api_key=sk-urlsecret1234567890abcdef","transport":"streamable-http","timeoutSec":45}""",
        )
        assertTrue("Expected Applied, got $added", added is SettingWriteOutcome.Applied)
        val server = fx.mcpServers.servers.value.first()

        val listJson = fx.config.get("mcp.servers")!!.currentValue
        assertFalse("mcp.servers must redact URL credentials", listJson.contains("sk-urlsecret1234567890abcdef"))

        val cfgSnap = fx.config.get("mcp.server.${server.id}.config")!!
        assertEquals(SettingSensitivity.Sensitive, cfgSnap.definition.sensitivity)
        assertFalse("mcp.server.<id>.config must redact URL credentials", cfgSnap.currentValue.contains("sk-urlsecret1234567890abcdef"))

        val badPatch = """{"url":"ftp://invalid","headers":{"Authorization":"Bearer header-secret-99999999"}}"""
        val invalid = fx.config.apply("mcp.server.${server.id}.config", badPatch)
        assertTrue(invalid is SettingWriteOutcome.Invalid)
        val rawAudit = File(fx.auditDir, SettingsAuditLog.FILE_NAME).readText()
        assertFalse("Audit log must never record raw headers on config validation failure", rawAudit.contains("header-secret-99999999"))
    }

    @Test fun safetyGuardrailsAndDestructiveConfirmationsAreEnforced() {
        val fx = fullFixture()

        val tighten = fx.config.apply("phone.autonomous_mode", "false")
        assertTrue(tighten is SettingWriteOutcome.Applied)
        assertFalse(fx.approvals.autonomous.value)

        val weaken = fx.config.apply("phone.autonomous_mode", "true", confirmed = true)
        assertTrue(weaken is SettingWriteOutcome.Blocked)
        assertFalse(fx.approvals.autonomous.value)

        assertTrue(fx.config.apply("phone.root_commands", "false") is SettingWriteOutcome.Applied)
        assertTrue(fx.config.apply("phone.root_commands", "true", confirmed = true) is SettingWriteOutcome.Blocked)

        assertTrue(fx.config.apply("phone.lock_screen_credential", "1234", confirmed = true) is SettingWriteOutcome.Blocked)

        assertTrue(fx.config.apply("memory.clear_all", "clear", confirmed = false) is SettingWriteOutcome.ConfirmationRequired)
        assertFalse(fx.isMemoryWiped())
        assertTrue(fx.config.apply("memory.clear_all", "clear", confirmed = true) is SettingWriteOutcome.Applied)
        assertTrue(fx.isMemoryWiped())

        assertTrue(fx.config.apply("sandbox.reset_runtime", "reset", confirmed = false) is SettingWriteOutcome.ConfirmationRequired)
        assertFalse(fx.isSandboxReset())
        assertTrue(fx.config.apply("sandbox.reset_runtime", "reset", confirmed = true) is SettingWriteOutcome.Applied)
        assertTrue(fx.isSandboxReset())

        assertTrue(fx.config.apply("proactive.enabled", "true", confirmed = false) is SettingWriteOutcome.ConfirmationRequired)
        assertTrue(fx.config.apply("proactive.enabled", "true", confirmed = true) is SettingWriteOutcome.Applied)
        assertTrue(fx.config.apply("proactive.enabled", "false", confirmed = false) is SettingWriteOutcome.ConfirmationRequired)

        assertTrue(fx.config.apply("phone.app_access.block", "com.bank.app") is SettingWriteOutcome.Applied)
        assertTrue("com.bank.app" in fx.appAccess.current().blocked)
        assertTrue(fx.config.apply("phone.app_access.unblock", "com.bank.app", confirmed = false) is SettingWriteOutcome.ConfirmationRequired)
        assertTrue("com.bank.app" in fx.appAccess.current().blocked)
        assertTrue(fx.config.apply("phone.app_access.unblock", "com.bank.app", confirmed = true) is SettingWriteOutcome.Applied)
        assertFalse("com.bank.app" in fx.appAccess.current().blocked)

        val schedOff = fx.config.apply("schedules.enabled", "false")
        assertTrue(schedOff is SettingWriteOutcome.Applied)
        assertTrue(fx.config.get("schedules.enabled")!!.currentValue.startsWith("false"))

        val releaseFx = fullFixture(supportedDevBuild = false)
        assertTrue(releaseFx.config.apply("developer.detailed_traces", "true", confirmed = true) is SettingWriteOutcome.Blocked)
    }

    @Test fun togglesLegacyAliasesValidationAndAuditReloadWork() {
        val fx = fullFixture()
        assertNull(fx.config.set("appearance", "dark"))
        assertEquals(ThemeMode.Dark, fx.flags.themeMode())
        assertNull(fx.config.set("accent_color", "teal"))
        assertEquals(ThemeAccent.Teal, fx.flags.themeAccent())
        assertNull(fx.config.set("operating_pace", "human"))
        assertEquals("human", fx.config.get("phone.operating_pace")!!.currentValue)
        assertNull(fx.config.set("capsule", "off"))
        assertEquals("off", fx.config.get("capsule.mode")!!.currentValue)

        assertTrue(fx.config.apply("voice.speed", "9.9") is SettingWriteOutcome.Invalid)
        assertTrue(fx.config.apply("voice.speed", "1.5") is SettingWriteOutcome.Applied)
        assertTrue(fx.config.apply("mcp.inbound.port", "80") is SettingWriteOutcome.Invalid)
        assertTrue(fx.config.apply("mcp.inbound.port", "9000") is SettingWriteOutcome.Applied)
        assertTrue(fx.config.apply("appearance.skin_scrim", "10") is SettingWriteOutcome.Invalid)
        assertTrue(fx.config.apply("appearance.skin_scrim", "82") is SettingWriteOutcome.Applied)

        val langRes = fx.config.apply("language.app_language", "zh-Hans")
        assertTrue(langRes is SettingWriteOutcome.Applied)
        assertEquals(SettingEffect.Immediate, (langRes as SettingWriteOutcome.Applied).effect)
        assertTrue(fx.config.apply("language.app_language", "klingon") is SettingWriteOutcome.Invalid)

        val reloaded = SettingsAuditLog(fx.auditDir)
        assertTrue(reloaded.recent(50).isNotEmpty())
        assertTrue(reloaded.forSetting("appearance.theme_mode").isNotEmpty())
    }

    @Test fun allowsSelfConfigGateRestrictsToOwnerInteractiveTasks() {
        val ownerUi = RunSpec(RunId("r1"), "g", "t1", provenance = RunProvenance(RunOrigin.Ui))
        val ownerChannel = RunSpec(RunId("r2"), "g", "t2", provenance = RunProvenance(RunOrigin.Channel))
        val guestChannel = RunSpec(RunId("r3"), "g", "t3", provenance = RunProvenance(RunOrigin.Channel, groupChat = true))
        val child = RunSpec(RunId("r4"), "g", "t4", provenance = RunProvenance(RunOrigin.Child, ownerParent = true))
        val mcp = RunSpec(RunId("r5"), "g", "t5", provenance = RunProvenance(RunOrigin.Mcp))
        val mcpReachable = RunSpec(RunId("r5b"), "g", "t5b", provenance = RunProvenance(RunOrigin.Mcp, Attendance.Reachable))
        val readOnly = RunSpec(RunId("r6"), "g", "t6", readOnly = true, provenance = RunProvenance(RunOrigin.Ui))
        val trigger = RunSpec(RunId("r7"), "g", "t7", provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        val unattendedUi = RunSpec(RunId("r8"), "g", "t8", provenance = RunProvenance(RunOrigin.Ui, Attendance.Unattended))

        assertTrue(allowsSelfConfig(ownerUi, conditionCheck = false))
        assertTrue(allowsSelfConfig(ownerChannel, conditionCheck = false))
        assertFalse(allowsSelfConfig(ownerUi, conditionCheck = true))
        assertFalse(allowsSelfConfig(guestChannel, conditionCheck = false))
        assertFalse(allowsSelfConfig(child, conditionCheck = false))
        assertFalse(allowsSelfConfig(mcp, conditionCheck = false))
        assertFalse(allowsSelfConfig(mcpReachable, conditionCheck = false))
        assertFalse(allowsSelfConfig(readOnly, conditionCheck = false))
        assertFalse(allowsSelfConfig(trigger, conditionCheck = false))
        assertFalse(allowsSelfConfig(unattendedUi, conditionCheck = false))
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
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                for ((k, v) in pending) if (v == null) map.remove(k) else map[k] = v
            }
        }
    }
}
