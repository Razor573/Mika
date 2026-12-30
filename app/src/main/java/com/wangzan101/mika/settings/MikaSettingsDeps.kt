package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.about.ForkUpdateGuard
import com.wangzan101.mika.browser.SearchEngineStore
import com.wangzan101.mika.browser.UserBrowser
import com.wangzan101.mika.calls.CallSettings
import com.wangzan101.mika.cap.sandbox.RootfsInstaller
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxUsageReader
import com.wangzan101.mika.cap.sandbox.WorkspaceConversation
import com.wangzan101.mika.cap.sandbox.WorkspaceProject
import com.wangzan101.mika.capsule.CapsuleTileService
import com.wangzan101.mika.channel.ChannelConnectionState
import com.wangzan101.mika.channel.ChannelGroupPolicy
import com.wangzan101.mika.channel.ChannelLinkRuntime
import com.wangzan101.mika.chat.WorkspaceResolver
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.self.SettingsAuditSink
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.record.DetailedTraces
import com.wangzan101.mika.task.MikaPauseControl
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.ui.theme.LogoImage
import com.wangzan101.mika.ui.theme.SkinImage
import com.wangzan101.mika.voice.dictation.DictationSettings
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

/** Pause Mika status & one-way pause trigger (unpause is NEVER exposed). */
interface PauseSettingsPort {
    fun isPaused(): Boolean
    fun statusSummary(): String
    /** Pause Mika immediately; never unpauses. Returns false if persistence failed. */
    fun pauseFromChat(): Boolean
}

/** Scheduled tasks / plans port. */
interface SchedulesSettingsPort {
    fun list(): List<TriggerDefinition>
    fun setEnabled(id: String, enabled: Boolean): Boolean
    fun remove(id: String)
    fun canScheduleExactly(): Boolean
}

/** Inbound Computer Connection (MCP server on phone) port. */
interface McpInboundPort {
    fun networkEnabled(): Boolean
    fun setNetworkEnabled(on: Boolean)
    fun port(): Int
    fun setPort(port: Int)
    fun usbEnabled(): Boolean
    fun setUsbEnabled(on: Boolean)
    fun remoteMode(): String
    fun setRemoteMode(mode: String)
    fun relayPaired(): Boolean
    fun relayEnabled(): Boolean
    fun setRelayEnabled(on: Boolean)
    fun tailscaleSupported(): Boolean
    fun tailscaleEnabled(): Boolean
    fun setTailscaleEnabled(on: Boolean)
    fun tokenConfigured(): Boolean
}

/** Proactive notification reading port. */
interface ProactiveSettingsPort {
    fun enabled(): Boolean
    fun setEnabled(on: Boolean)
    fun notificationAccessGranted(): Boolean
    fun allowedApps(): Set<String>
    fun setAllowed(pkg: String, allowed: Boolean)
}

/** Messaging channel snapshot & mutation port. */
data class ChannelInfo(
    val id: String,
    val label: String,
    val bound: Boolean,
    val enabled: Boolean,
    val status: String,
    val supportsGroups: Boolean,
    val groupPolicy: ChannelGroupPolicy? = null,
)

interface ChannelsSettingsPort {
    fun list(): List<ChannelInfo>
    fun setEnabled(id: String, enabled: Boolean): Boolean
    fun unbind(id: String)
    fun updateGroupPolicy(id: String, transform: (ChannelGroupPolicy) -> ChannelGroupPolicy): Boolean
}

/** Memory & personal skills port. */
interface MemorySettingsPort {
    fun statusSummary(): String
    fun wipeAll()
}

/** Sandbox runtime port. */
interface SandboxSettingsPort {
    fun statusSummary(): String
    fun supported(): Boolean
    fun networkAllowed(): Boolean
    fun setNetworkAllowed(on: Boolean)
    fun clearWorkspaces(): Int
    fun resetRuntime()
}

/** Installed plugin summary & control port. */
data class PluginInfo(val id: String, val name: String, val version: String, val enabled: Boolean)

interface PluginsSettingsPort {
    fun list(): List<PluginInfo>
    fun setEnabled(id: String, enabled: Boolean): Boolean
    fun uninstall(id: String): Boolean
}

/** Root command status & one-way disable port (enabling requires interactive su grant). */
interface RootSettingsPort {
    fun suPresent(): Boolean
    fun commandsEnabled(): Boolean
    fun disableCommands()
}

/** Read-only Android system permissions summary. */
fun interface PermissionsReadPort {
    fun summary(): String
}

/** App language port. */
interface LanguageSettingsPort {
    fun current(): AppLanguage
    fun set(language: AppLanguage)
    fun takesEffectImmediately(): Boolean
}

/** Floating capsule Quick Settings tile port. */
interface CapsuleTilePort {
    fun isAvailable(): Boolean
    fun setAvailable(on: Boolean)
}

/** Updates & app version status port (update source URL & signing are NEVER exposed). */
interface UpdatesSettingsPort {
    fun statusSummary(): String
    fun mirrorsEnabled(): Boolean
    fun setMirrorsEnabled(on: Boolean)
}

/** Developer options port (read-only on release builds). */
interface DeveloperSettingsPort {
    val supportedBuild: Boolean
    fun deepLinks(): Boolean
    fun setDeepLinks(on: Boolean)
    fun detailedTraces(): Boolean
    fun setDetailedTraces(on: Boolean)
    fun traceLimitMiB(): Int
    fun setTraceLimitMiB(limitMiB: Int)
    fun visionGroundingVerified(): Boolean?
    fun setVisionGroundingVerified(verified: Boolean)
}

/** Background skin & custom logo reset port (picking images requires system photo picker). */
interface MediaSkinPort {
    fun hasBackgroundImage(): Boolean
    fun clearBackgroundImage()
    fun hasCustomLogo(): Boolean
    fun clearCustomLogo()
}

/**
 * Aggregated dependencies for building [MikaSettingsRegistry].
 * Every dependency is optional so JVM unit tests can exercise one or all domains cleanly,
 * while [fromApp] wires every live store and runtime in [MikaApp].
 */
data class MikaSettingsDeps(
    val flags: FeatureFlags? = null,
    val providers: ProviderStore? = null,
    val decision: DecisionSettings? = null,
    val imageModels: ImageModelSettings? = null,
    val videoSettings: VideoSettings? = null,
    val voiceSettings: VoiceSettings? = null,
    val voiceCatalog: VoiceCatalogStore? = null,
    val callSettings: CallSettings? = null,
    val dictation: DictationSettings? = null,
    val localModels: LocalModelStore? = null,
    val mcpServers: McpServerStore? = null,
    val mcpInbound: McpInboundPort? = null,
    val originAccess: OriginAccessStore? = null,
    val schedules: SchedulesSettingsPort? = null,
    val pause: PauseSettingsPort? = null,
    val approvals: ApprovalStore? = null,
    val approvalControl: ApprovalControl? = null,
    val appAccess: AppAccessStore? = null,
    val deviceAccess: DeviceAccessSettings? = null,
    val deviceDirectories: DeviceDirectoryStore? = null,
    val root: RootSettingsPort? = null,
    val permissions: PermissionsReadPort? = null,
    val proactive: ProactiveSettingsPort? = null,
    val channels: ChannelsSettingsPort? = null,
    val memory: MemorySettingsPort? = null,
    val personas: PersonaStore? = null,
    val webSearch: WebSearchSettings? = null,
    val browserSearch: SearchEngineStore? = null,
    val netProxy: NetProxyStore? = null,
    val sandbox: SandboxSettingsPort? = null,
    val plugins: PluginsSettingsPort? = null,
    val envVars: EnvVarStore? = null,
    val language: LanguageSettingsPort? = null,
    val capsuleTile: CapsuleTilePort? = null,
    val mediaSkin: MediaSkinPort? = null,
    val updates: UpdatesSettingsPort? = null,
    val developer: DeveloperSettingsPort? = null,
    val audit: SettingsAuditSink? = null,
) {
    companion object {
        fun fromApp(context: Context, currentRunKey: String? = null): MikaSettingsDeps {
            val appCtx = context.applicationContext
            val app = appCtx as MikaApp
            val flags = FeatureFlags.get(appCtx)
            val providers = app.providers
            val audit = SettingsAuditLog.get(appCtx)

            return MikaSettingsDeps(
                flags = flags,
                providers = providers,
                decision = DecisionSettings.get(appCtx),
                imageModels = ImageModelSettings.get(appCtx),
                videoSettings = VideoSettings.get(appCtx),
                voiceSettings = app.voiceSettings,
                voiceCatalog = runCatching { VoiceModelEnvironment.get(appCtx).catalog }.getOrNull(),
                callSettings = app.calls.settings,
                dictation = DictationSettings.get(appCtx),
                localModels = LocalModelStore.get(appCtx),
                mcpServers = app.mcpServers,
                mcpInbound = liveMcpInbound(app),
                originAccess = OriginAccessStore.get(appCtx),
                schedules = liveSchedules(appCtx),
                pause = livePause(app, currentRunKey),
                approvals = app.approvals,
                approvalControl = app.approvalControl,
                appAccess = app.appAccess,
                deviceAccess = app.deviceAccess.settings,
                deviceDirectories = DeviceDirectoryStore.get(appCtx),
                root = liveRoot(app),
                permissions = livePermissions(appCtx),
                proactive = liveProactive(app, flags),
                channels = liveChannels(app),
                memory = liveMemory(app),
                personas = app.personas,
                webSearch = WebSearchSettings.get(appCtx),
                browserSearch = UserBrowser.existing()?.searchEngine ?: SearchEngineStore(File(appCtx.filesDir, "web")),
                netProxy = NetProxyStore.get(appCtx),
                sandbox = liveSandbox(app),
                plugins = livePlugins(app),
                envVars = EnvVarStore.get(appCtx),
                language = liveLanguage(appCtx),
                capsuleTile = liveCapsuleTile(appCtx),
                mediaSkin = liveMediaSkin(appCtx, flags),
                updates = liveUpdates(app),
                developer = liveDeveloper(app, flags, providers),
                audit = audit,
            )
        }

        private fun livePause(app: MikaApp, currentRunKey: String?): PauseSettingsPort = object : PauseSettingsPort {
            override fun isPaused(): Boolean = MikaPause.get(app).paused()

            override fun statusSummary(): String {
                val paused = isPaused()
                val status = runCatching { SystemStatusMonitor(app, app.phone.shellControl).status.value }.getOrNull()
                val a11y = when (status?.accessibility) {
                    AccessibilityState.On -> "on"
                    AccessibilityState.Off -> "off"
                    else -> "unknown"
                }
                val helper = status?.builtinShell?.let { it::class.simpleName?.lowercase() } ?: "unknown"
                return if (paused) {
                    "paused (accessibility=$a11y, helper=$helper; unpausing is manual only in Settings > Pause Mika)"
                } else {
                    "active (not paused; accessibility=$a11y, helper=$helper)"
                }
            }

            override fun pauseFromChat(): Boolean {
                val persisted = MikaPause.get(app).set(true)
                if (!persisted) return false
                // Immediately stop pairing, follow-up queue, and all OTHER tasks; let the current chat run finish
                // reporting the pause result cleanly before running full MikaPauseControl.pause().
                runCatching { app.phone.pairing.end() }
                runCatching { app.followUpQueue.clear() }
                runCatching {
                    app.taskState.runs.value
                        .filter { it.key != currentRunKey }
                        .forEach { TaskService.cancel(app, it.key) }
                }
                app.appScope.launch(Dispatchers.Default) {
                    if (currentRunKey != null) {
                        repeat(30) {
                            if (app.taskState.runs.value.none { it.key == currentRunKey }) return@repeat
                            delay(100)
                        }
                    }
                    runCatching { MikaPauseControl.create(app).pause() }
                }
                return true
            }
        }

        private fun liveSchedules(ctx: Context): SchedulesSettingsPort = object : SchedulesSettingsPort {
            override fun list(): List<TriggerDefinition> = TriggerRuntime.list(ctx)
            override fun setEnabled(id: String, enabled: Boolean): Boolean = TriggerRuntime.setEnabled(ctx, id, enabled)
            override fun remove(id: String) = TriggerRuntime.remove(ctx, id)
            override fun canScheduleExactly(): Boolean = TriggerRuntime.canScheduleExactly(ctx)
        }

        private fun liveMcpInbound(app: MikaApp): McpInboundPort = object : McpInboundPort {
            override fun networkEnabled(): Boolean = app.mcp.settings.enabled.value
            override fun setNetworkEnabled(on: Boolean) = app.mcp.setEnabled(on)
            override fun port(): Int = app.mcp.settings.port
            override fun setPort(port: Int) = app.mcp.setPort(port)
            override fun usbEnabled(): Boolean = app.mcp.usb.enabled.value
            override fun setUsbEnabled(on: Boolean) = app.mcp.setUsbEnabled(on)
            override fun remoteMode(): String = app.mcp.remoteMode
            override fun setRemoteMode(mode: String) {
                app.mcp.setRemoteMode(mode.lowercase())
            }
            override fun relayPaired(): Boolean = app.mcp.relaySettings.config.value.paired
            override fun relayEnabled(): Boolean = app.mcp.relaySettings.config.value.enabled
            override fun setRelayEnabled(on: Boolean) = app.mcp.setRelayEnabled(on)
            override fun tailscaleSupported(): Boolean = app.mcp.tailscale != null
            override fun tailscaleEnabled(): Boolean = app.mcp.tailscaleSettings.config.value.on
            override fun setTailscaleEnabled(on: Boolean) = app.mcp.setTailscaleEnabled(on)
            override fun tokenConfigured(): Boolean = runCatching { app.mcp.settings.token().isNotBlank() }.getOrDefault(false)
        }

        private fun liveProactive(app: MikaApp, flags: FeatureFlags): ProactiveSettingsPort = object : ProactiveSettingsPort {
            override fun enabled(): Boolean = flags.proactive()
            override fun setEnabled(on: Boolean) = app.proactive.setEnabled(on)
            override fun notificationAccessGranted(): Boolean =
                runCatching { app.proactive.authorized() }.getOrDefault(false)
            override fun allowedApps(): Set<String> = app.proactive.allowed.current()
            override fun setAllowed(pkg: String, allowed: Boolean) {
                app.proactive.allowed.setAllowed(pkg, allowed)
            }
        }

        private fun liveChannels(app: MikaApp): ChannelsSettingsPort = object : ChannelsSettingsPort {
            private fun runtime(id: String): ChannelLinkRuntime? = when (id.lowercase()) {
                "wechat" -> app.wechat
                "telegram" -> app.telegram
                "discord" -> app.discord
                "slack" -> app.slack
                else -> null
            }

            private fun supportsGroups(id: String): Boolean = id.lowercase() in setOf("telegram", "discord", "slack")

            private fun groupPolicy(id: String): ChannelGroupPolicy? = when (id.lowercase()) {
                "telegram" -> app.telegram.groupPolicy.value
                "discord" -> app.discord.groupPolicy.value
                "slack" -> app.slack.groupPolicy.value
                else -> null
            }

            private fun isChannelBound(id: String): Boolean = when (id.lowercase()) {
                "wechat" -> app.wechat.store.account() != null
                "telegram" -> app.telegram.store.account() != null
                else -> runtime(id)?.state?.value !is ChannelConnectionState.NeedsBinding
            }

            override fun list(): List<ChannelInfo> = listOf(
                "wechat" to "WeChat",
                "telegram" to "Telegram",
                "discord" to "Discord",
                "slack" to "Slack",
            ).map { (id, label) ->
                val rt = runtime(id)!!
                val st = rt.state.value
                val bound = isChannelBound(id)
                val enabled = bound && st !is ChannelConnectionState.Off && st !is ChannelConnectionState.NeedsBinding
                val statusText = when (st) {
                    is ChannelConnectionState.Failed -> "Failed: ${com.wangzan101.mika.core.run.record.Redactor.text(st.message)}"
                    else -> st::class.simpleName ?: "Unknown"
                }
                ChannelInfo(
                    id = id,
                    label = label,
                    bound = bound,
                    enabled = enabled,
                    status = statusText,
                    supportsGroups = supportsGroups(id),
                    groupPolicy = groupPolicy(id),
                )
            }

            override fun setEnabled(id: String, enabled: Boolean): Boolean {
                val rt = runtime(id) ?: return false
                if (enabled && !isChannelBound(id)) return false
                rt.setEnabled(enabled)
                return true
            }

            override fun unbind(id: String) {
                runtime(id)?.unbind()
            }

            override fun updateGroupPolicy(id: String, transform: (ChannelGroupPolicy) -> ChannelGroupPolicy): Boolean {
                return when (id.lowercase()) {
                    "telegram" -> { app.telegram.setGroupPolicy(transform(app.telegram.groupPolicy.value)); true }
                    "discord" -> { app.discord.setGroupPolicy(transform(app.discord.groupPolicy.value)); true }
                    "slack" -> { app.slack.setGroupPolicy(transform(app.slack.groupPolicy.value)); true }
                    else -> false
                }
            }
        }

        private fun liveMemory(app: MikaApp): MemorySettingsPort = object : MemorySettingsPort {
            override fun statusSummary(): String {
                val rt: MemoryRuntime = app.memory
                val memCount = runCatching { rt.store().items.value.size }.getOrDefault(0)
                val skillCount = runCatching { rt.skills().list().size }.getOrDefault(0)
                val taskCount = runCatching { rt.taskMemory().items.value.size }.getOrDefault(0)
                return "always_on (memories=$memCount, personal_skills=$skillCount, task_memories=$taskCount)"
            }

            override fun wipeAll() {
                app.memory.wipeAll()
            }
        }

        private fun liveSandbox(app: MikaApp): SandboxSettingsPort = object : SandboxSettingsPort {
            private val state get() = app.sandboxState
            override fun supported(): Boolean = state.status.value !is SandboxStatus.Unsupported
            override fun statusSummary(): String = when (val s = state.status.value) {
                is SandboxStatus.Ready -> "ready"
                is SandboxStatus.Installing -> "installing"
                is SandboxStatus.NotInstalled -> "not_installed"
                is SandboxStatus.Broken -> "broken (${s.reason})"
                is SandboxStatus.Unsupported -> "unsupported"
            }
            override fun networkAllowed(): Boolean = state.networkAllowed
            override fun setNetworkAllowed(on: Boolean) {
                state.networkAllowed = on
                if (on) RuntimePreparer.ensure(app, retryFailed = true)
            }
            override fun clearWorkspaces(): Int {
                val reader = SandboxUsageReader(
                    SandboxDirs(app),
                    { app.conversations.list(includeArchived = true).map { WorkspaceConversation(it.id, it.title, it.projectId) } },
                    { app.taskState.activeConversations.value },
                    { app.projects.projects.value.map { WorkspaceProject(it.id, it.name) } },
                    WorkspaceResolver.resolver(app),
                )
                return runBlocking(Dispatchers.IO) {
                    val before = reader.read().workspaces.size
                    reader.clearAll()
                    val after = reader.read().workspaces.size
                    (before - after).coerceAtLeast(0)
                }
            }
            override fun resetRuntime() {
                runBlocking(Dispatchers.IO) {
                    RootfsInstaller.create(app).reset()
                }
                RuntimePreparer.ensure(app, retryFailed = true)
            }
        }

        private fun livePlugins(app: MikaApp): PluginsSettingsPort = object : PluginsSettingsPort {
            override fun list(): List<PluginInfo> = app.plugins.plugins.value.map { r ->
                PluginInfo(r.id, r.name, r.version, r.enabled)
            }
            override fun setEnabled(id: String, enabled: Boolean): Boolean {
                if (app.plugins.plugins.value.none { it.id == id }) return false
                app.plugins.setEnabled(id, enabled)
                return true
            }
            override fun uninstall(id: String): Boolean {
                if (app.plugins.plugins.value.none { it.id == id }) return false
                app.plugins.uninstall(id)
                return true
            }
        }

        private fun liveRoot(app: MikaApp): RootSettingsPort = object : RootSettingsPort {
            override fun suPresent(): Boolean = app.phone.shellManager.root.state.value.suPresent
            override fun commandsEnabled(): Boolean = app.phone.shellManager.root.state.value.commands
            override fun disableCommands() = app.phone.shellManager.root.setCommands(false)
        }

        private fun livePermissions(ctx: Context): PermissionsReadPort = PermissionsReadPort {
            val app = ctx.applicationContext as MikaApp
            val s = runCatching { SystemStatusMonitor(app, app.phone.shellControl).status.value }.getOrNull()
                ?: return@PermissionsReadPort "unavailable"
            val notifAccess = runCatching { app.proactive.authorized() }.getOrDefault(false)
            val exactAlarm = TriggerRuntime.canScheduleExactly(ctx)
            val helper = s.builtinShell::class.simpleName?.lowercase() ?: "unknown"
            "accessibility=${s.accessibility.name.lowercase()}, helper=$helper, " +
                "notifications=${s.notificationsAllowed}, wireless_debugging=${s.wirelessDebugging}, " +
                "exact_alarms=$exactAlarm, notification_listener=$notifAccess"
        }

        private fun liveLanguage(ctx: Context): LanguageSettingsPort = object : LanguageSettingsPort {
            override fun current(): AppLanguage = AppLanguage.current(ctx)
            override fun set(language: AppLanguage) = AppLanguage.set(ctx, language)
            override fun takesEffectImmediately(): Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        }

        private fun liveCapsuleTile(ctx: Context): CapsuleTilePort = object : CapsuleTilePort {
            override fun isAvailable(): Boolean = CapsuleTileService.isAvailable(ctx)
            override fun setAvailable(on: Boolean) = CapsuleTileService.setAvailable(ctx, on)
        }

        private fun liveMediaSkin(ctx: Context, flags: FeatureFlags): MediaSkinPort = object : MediaSkinPort {
            override fun hasBackgroundImage(): Boolean = flags.skin().version != 0L
            override fun clearBackgroundImage() = SkinImage.clear(ctx)
            override fun hasCustomLogo(): Boolean = flags.logoVersion() != 0L
            override fun clearCustomLogo() = LogoImage.clear(ctx)
        }

        private fun liveUpdates(app: MikaApp): UpdatesSettingsPort = object : UpdatesSettingsPort {
            override fun statusSummary(): String {
                val found = app.updates.state.value.update?.version ?: app.updates.state.value.latest?.version
                val autoNote = if (ForkUpdateGuard.AUTO_UPDATE_ENABLED) "enabled" else "disabled (fork build)"
                return "version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), " +
                    "latest_checked=${found ?: "up_to_date_or_unchecked"}, auto_update=$autoNote"
            }
            override fun mirrorsEnabled(): Boolean = app.updateMirrors.snapshot().enabled
            override fun setMirrorsEnabled(on: Boolean) {
                app.updateMirrors.setEnabled(on)
            }
        }

        private fun liveDeveloper(app: MikaApp, flags: FeatureFlags, providers: ProviderStore): DeveloperSettingsPort =
            object : DeveloperSettingsPort {
                override val supportedBuild: Boolean = DetailedTraces.supportedBuild
                override fun deepLinks(): Boolean = flags.speedFlags().deepLinks
                override fun setDeepLinks(on: Boolean) = flags.setSpeed(SpeedFlags(deepLinks = on))
                override fun detailedTraces(): Boolean = app.detailedTraces.enabled
                override fun setDetailedTraces(on: Boolean) = app.detailedTraces.setEnabled(on)
                override fun traceLimitMiB(): Int = app.detailedTraces.limitMiB
                override fun setTraceLimitMiB(limitMiB: Int) = app.detailedTraces.setLimitMiB(limitMiB)
                override fun visionGroundingVerified(): Boolean? =
                    providers.configFor(com.wangzan101.mika.core.model.ModelRole.Vision)?.capabilities?.groundingVerified
                override fun setVisionGroundingVerified(verified: Boolean) =
                    providers.setVisionGroundingVerified(verified)
            }
    }
}
