package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.settings.ui.SettingsDestination.ModelRoute
import com.wangzan101.mika.settings.ui.SettingsDestination.Page

/**
 * 设置搜索能找到的页面和页内条目。顺序就是同分时的先后,按设置首页从上到下、再到各级子页排。
 *
 * 加了新的设置子页([SettingsPage]),在这里登记一条,或者在 [unindexedPages] 写明为什么不登记;
 * `SettingsSearchIndexTest` 会核对两边。条目的标题、所在位置和同义选项都用设置里本来的字符串资源,
 * 所以 13 种界面语言自动跟上,不另写关键词。
 */
internal object SettingsSearchIndex {
    private val MODEL = R.string.settings_model
    private val CAPABILITIES = R.string.settings_capabilities
    private val REMOTE = R.string.settings_remote
    private val PREFERENCES = R.string.settings_preferences
    private val DATA = R.string.settings_data_privacy
    private val SYSTEM = R.string.settings_system
    private val ADVANCED = R.string.settings_advanced
    /** 侧栏功能列表里的功能不在设置里,搜索照样能找到,位置写「侧栏」。 */
    private val SIDEBAR = R.string.settings_path_sidebar

    private fun pageItem(
        page: SettingsPage,
        key: String,
        title: Int,
        path: List<Int>,
        requires: SettingsRequirement? = null,
        aliases: List<Int> = emptyList(),
    ) = SettingsSearchEntry(key, Page(page, key), title, path, requires, aliases)

    private fun modelRoute(
        id: String,
        route: SettingsModelRoute,
        title: Int,
        path: List<Int> = listOf(MODEL),
    ) = SettingsSearchEntry(id, ModelRoute(route), title, path, SettingsRequirement.ModelSubPages)

    val entries: List<SettingsSearchEntry> = listOf(
        SettingsSearchEntry("models", SettingsDestination.Models, MODEL),
        modelRoute("usage", SettingsModelRoute.Usage, R.string.usage_title),
        modelRoute("voice_stt", SettingsModelRoute.Speech, R.string.voice_hub_stt, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("voice_tts", SettingsModelRoute.Voice, R.string.voice_hub_tts, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("call_mode", SettingsModelRoute.CallMode, R.string.voice_hub_call_mode, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("voice_services", SettingsModelRoute.VoiceServices, R.string.voice_hub_services, listOf(MODEL, R.string.voice_hub_group)),
        modelRoute("image_model", SettingsModelRoute.Image, R.string.role_image),
        modelRoute("video_model", SettingsModelRoute.Video, R.string.role_video),
        SettingsSearchEntry("web_search", Page(SettingsPage.WebSearch), R.string.web_search_title, listOf(MODEL)),

        SettingsSearchEntry("phone_ops", Page(SettingsPage.PhoneOps), R.string.settings_phone_ops, listOf(CAPABILITIES)),
        pageItem(SettingsPage.PhoneOps, SettingsFocusKey.ACCESSIBILITY, R.string.settings_a11y, listOf(CAPABILITIES, R.string.settings_phone_ops)),
        SettingsSearchEntry(
            "helper", Page(SettingsPage.Helper), R.string.phone_connection, listOf(CAPABILITIES, R.string.settings_phone_ops),
            SettingsRequirement.Recovery,
            aliases = listOf(R.string.selfcheck_check_helper, R.string.phone_transport_wireless, R.string.phone_start_usb, R.string.phone_unpair_wireless, R.string.phone_helper_group_other),
        ),
        pageItem(SettingsPage.Helper, SettingsFocusKey.SHIZUKU, R.string.phone_shizuku_group, listOf(CAPABILITIES, R.string.settings_phone_ops, R.string.phone_connection), SettingsRequirement.Recovery),
        pageItem(SettingsPage.PhoneOps, SettingsFocusKey.SPLASH_SKIP, R.string.settings_splash_skip, listOf(CAPABILITIES, R.string.settings_phone_ops)),
        SettingsSearchEntry("device_directories", Page(SettingsPage.DeviceDirectories), R.string.device_dirs_entry, listOf(CAPABILITIES, R.string.settings_phone_ops)),
        SettingsSearchEntry("app_access", Page(SettingsPage.AppAccess), R.string.appaccess_title, listOf(CAPABILITIES)),
        SettingsSearchEntry("proactive", Page(SettingsPage.Proactive), R.string.proactive_title, listOf(CAPABILITIES)),
        SettingsSearchEntry("proactive_apps", Page(SettingsPage.Proactive), R.string.proactive_apps_title, listOf(CAPABILITIES, R.string.proactive_title)),
        SettingsSearchEntry("proactive_ask_notices", Page(SettingsPage.Proactive), R.string.proactive_ask_notices, listOf(CAPABILITIES, R.string.proactive_title)),
        SettingsSearchEntry("proactive_carry", Page(SettingsPage.Proactive), R.string.proactive_carry, listOf(CAPABILITIES, R.string.proactive_title)),
        SettingsSearchEntry("messaging_channels", Page(SettingsPage.MessagingChannels), R.string.messaging_channels_title, listOf(REMOTE)),
        SettingsSearchEntry("wechat", Page(SettingsPage.Wechat), R.string.wechat_title, listOf(REMOTE, R.string.messaging_channels_title)),
        SettingsSearchEntry("telegram", Page(SettingsPage.Telegram), R.string.telegram_title, listOf(REMOTE, R.string.messaging_channels_title)),
        SettingsSearchEntry("discord", Page(SettingsPage.Discord), R.string.discord_title, listOf(REMOTE, R.string.messaging_channels_title)),
        SettingsSearchEntry("slack", Page(SettingsPage.Slack), R.string.slack_title, listOf(REMOTE, R.string.messaging_channels_title)),

        SettingsSearchEntry("during_work", Page(SettingsPage.DuringWork), R.string.settings_during_work, listOf(PREFERENCES)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.AUTONOMOUS, R.string.dev_autonomy, listOf(PREFERENCES, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.KEEP_SCREEN_ON, R.string.settings_keep_on, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.PIP_OPERATE, R.string.settings_pip_operate, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.MUTE_TARGET, R.string.settings_mute, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.ANIMATIONS_OFF, R.string.settings_animations_off, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.PARALLEL_TASKS, R.string.settings_parallel, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.POCKET_GUARD, R.string.pocket_guard_title, listOf(PREFERENCES, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.POCKET_COMPLETION_LOCK, R.string.pocket_completion_lock_title, listOf(PREFERENCES, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.OPERATING_PACE, R.string.settings_pace, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        SettingsSearchEntry("during_work_advanced", Page(SettingsPage.DuringWorkAdvanced), R.string.models_advanced, listOf(PREFERENCES, R.string.settings_during_work)),
        SettingsSearchEntry("app_pace", Page(SettingsPage.AppPace), R.string.settings_pace_per_app, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.LOCK_SCREEN_TASKS, R.string.device_local_title, listOf(PREFERENCES, R.string.settings_during_work)),
        pageItem(SettingsPage.DuringWork, SettingsFocusKey.LOCK_SCREEN_CREDENTIAL, R.string.device_access_credential, listOf(PREFERENCES, R.string.settings_during_work)),
        SettingsSearchEntry("usage_limits", Page(SettingsPage.UsageLimits), R.string.settings_usage_limits, listOf(PREFERENCES, R.string.settings_during_work)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.STEP_LIMIT, R.string.settings_step_limit, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.TRIGGER_RUN_LIMIT, R.string.settings_trigger_run_limit, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.SANDBOX_BUDGET, R.string.settings_sandbox_budget, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.ATTACHMENT_LIMIT, R.string.settings_attachment_file_limit, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.WORKSPACE_LIMIT, R.string.settings_workspace_size_limit, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.TOKEN_BUDGET, R.string.settings_task_token_budget, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.UsageLimits, SettingsFocusKey.SHOW_TASK_COST, R.string.settings_show_task_cost, listOf(PREFERENCES, R.string.settings_during_work, R.string.settings_usage_limits)),
        pageItem(SettingsPage.DuringWorkAdvanced, SettingsFocusKey.EXTERNAL_SCHEDULE, R.string.settings_external_schedule, listOf(PREFERENCES, R.string.settings_during_work, R.string.models_advanced)),

        SettingsSearchEntry("capsule", Page(SettingsPage.Capsule), R.string.capsule_settings_title, listOf(PREFERENCES)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_IDLE_OPACITY, R.string.capsule_idle_opacity, listOf(PREFERENCES, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_CARD_SIZE, R.string.capsule_card_size, listOf(PREFERENCES, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_AT_EDGE, R.string.capsule_hide_at_edge, listOf(PREFERENCES, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_FULLSCREEN, R.string.capsule_hide_fullscreen, listOf(PREFERENCES, R.string.capsule_settings_title)),
        pageItem(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_QUICK_SETTINGS, R.string.capsule_tile_enabled, listOf(PREFERENCES, R.string.capsule_settings_title)),
        SettingsSearchEntry("capsule_entries", Page(SettingsPage.CapsuleEntries), R.string.capsule_entries_title, listOf(PREFERENCES, R.string.capsule_settings_title)),
        pageItem(SettingsPage.CapsuleEntries, SettingsFocusKey.CAPSULE_HOLD_TO_TALK, R.string.capsule_entries_hold_to_talk, listOf(PREFERENCES, R.string.capsule_settings_title, R.string.capsule_entries_title)),

        SettingsSearchEntry("language", Page(SettingsPage.Language), R.string.settings_language_appearance, listOf(PREFERENCES)),
        pageItem(
            SettingsPage.Language,
            SettingsFocusKey.APPEARANCE,
            R.string.appearance_group,
            listOf(PREFERENCES, R.string.settings_language_appearance),
            aliases = listOf(R.string.appearance_light, R.string.appearance_dark),
        ),
        pageItem(SettingsPage.Language, SettingsFocusKey.ACCENT_COLOR, R.string.accent_group, listOf(PREFERENCES, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.BACKGROUND_SKIN, R.string.skin_group, listOf(PREFERENCES, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.CUSTOM_LOGO, R.string.logo_group, listOf(PREFERENCES, R.string.settings_language_appearance)),
        pageItem(SettingsPage.Language, SettingsFocusKey.APP_LANGUAGE, R.string.language_title, listOf(PREFERENCES, R.string.settings_language_appearance)),

        SettingsSearchEntry("personas", SettingsDestination.Personas, R.string.persona_title, listOf(PREFERENCES), SettingsRequirement.Personas),
        SettingsSearchEntry("notifications", Page(SettingsPage.Notifications), R.string.notifications_title, listOf(PREFERENCES)),
        pageItem(SettingsPage.Notifications, SettingsFocusKey.SCHEDULED_QUIET, R.string.settings_scheduled_quiet, listOf(PREFERENCES, R.string.notifications_title)),
        pageItem(SettingsPage.Notifications, SettingsFocusKey.LIVE_TASK_UPDATES, R.string.settings_live_task_updates, listOf(PREFERENCES, R.string.notifications_title), SettingsRequirement.LiveTaskUpdates),

        SettingsSearchEntry("backup", Page(SettingsPage.Backup), R.string.backup_title, listOf(DATA)),
        SettingsSearchEntry("auto_archive", SettingsDestination.AutoArchive, R.string.settings_auto_archive, listOf(DATA)),

        SettingsSearchEntry("advanced", Page(SettingsPage.Advanced), ADVANCED, listOf(SYSTEM)),
        SettingsSearchEntry("pause", Page(SettingsPage.Pause), R.string.pause_title, listOf(SYSTEM)),
        SettingsSearchEntry("quit", SettingsDestination.Quit, R.string.quit_title, listOf(SYSTEM, R.string.pause_title)),
        SettingsSearchEntry("computer_access", Page(SettingsPage.ComputerAccess), R.string.mcp_title, listOf(REMOTE)),
        pageItem(SettingsPage.ComputerAccess, SettingsFocusKey.MCP_HISTORY, R.string.mcp_history_title, listOf(REMOTE, R.string.mcp_title)),
        pageItem(SettingsPage.ComputerAccess, SettingsFocusKey.REMOTE_DEVICE_ACCESS, R.string.device_access_title, listOf(REMOTE, R.string.mcp_title)),
        SettingsSearchEntry("mcp_servers", Page(SettingsPage.McpServers), R.string.mcp_servers_title, listOf(CAPABILITIES), SettingsRequirement.McpServers),
        SettingsSearchEntry("skills", SettingsDestination.Skills, R.string.memory_skills, listOf(CAPABILITIES), SettingsRequirement.Memory),
        SettingsSearchEntry("memory", SettingsDestination.Memory, R.string.memory_memory, listOf(DATA), SettingsRequirement.Memory),
        SettingsSearchEntry("plugins", Page(SettingsPage.Plugins), R.string.plugins_title, listOf(ADVANCED, R.string.settings_extensions)),
        SettingsSearchEntry("root", Page(SettingsPage.Root), R.string.phone_root_group, listOf(ADVANCED, R.string.settings_extensions), SettingsRequirement.Root),
        SettingsSearchEntry("env_vars", Page(SettingsPage.EnvVars), R.string.env_vars_title, listOf(ADVANCED, R.string.settings_extensions, R.string.plugins_title)),
        SettingsSearchEntry("proxy", SettingsDestination.Proxy, R.string.net_proxy, listOf(ADVANCED, R.string.settings_advanced_other)),
        SettingsSearchEntry("sandbox", Page(SettingsPage.Sandbox), R.string.settings_sandbox, listOf(ADVANCED, R.string.settings_extensions), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_NETWORK, R.string.sandbox_network, listOf(ADVANCED, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_USAGE, R.string.sandbox_usage, listOf(ADVANCED, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        pageItem(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_RESET, R.string.sandbox_reset, listOf(ADVANCED, R.string.settings_sandbox), SettingsRequirement.Sandbox),
        SettingsSearchEntry("self_check", Page(SettingsPage.SelfCheck), R.string.selfcheck_title, listOf(ADVANCED, R.string.settings_advanced_other), SettingsRequirement.Recovery),
        SettingsSearchEntry("developer", Page(SettingsPage.Developer), R.string.settings_developer, listOf(ADVANCED, R.string.settings_advanced_other), SettingsRequirement.Developer),
        SettingsSearchEntry("run_stats", Page(SettingsPage.RunStats), R.string.metrics_title, listOf(ADVANCED, R.string.settings_developer), SettingsRequirement.Developer),

        SettingsSearchEntry("about", SettingsDestination.About, R.string.settings_about, listOf(SYSTEM)),

        // 侧栏功能列表里的功能,和侧栏默认顺序一样
        SettingsSearchEntry("plans", SettingsDestination.Plans, R.string.drawer_plans, listOf(SIDEBAR)),
        SettingsSearchEntry("miniapps", SettingsDestination.MiniApps, R.string.miniapp_flag_title, listOf(SIDEBAR)),
        SettingsSearchEntry("files", SettingsDestination.Files, R.string.file_library_title, listOf(SIDEBAR)),
        SettingsSearchEntry("recommendations", Page(SettingsPage.Recommendations), R.string.recommendations_title, listOf(SIDEBAR)),
        SettingsSearchEntry("checklists", Page(SettingsPage.Checklists), R.string.checklists_title, listOf(SIDEBAR, R.string.recommendations_title)),
        SettingsSearchEntry("workflows", Page(SettingsPage.Workflows), R.string.workflows_title, listOf(SIDEBAR, R.string.recommendations_title)),
    )

    /** 设置里有、但不进搜索的子页,和不登记的原因。 */
    val unindexedPages: Map<SettingsPage, String> = mapOf(
        SettingsPage.Home to "设置首页本身,搜索框就在这一页",
        SettingsPage.Calls to "设置首页已没有这一行,通话设置从「实时语音」进入;搜索不另开一条到不了的旧路",
    )

    /** 在 [have] 这些能力下设置里看得到的条目。 */
    fun available(have: Set<SettingsRequirement>): List<SettingsSearchEntry> =
        entries.filter { e -> e.requires.let { it == null || it in have } }

    /** 按当前界面语言取字([text] 由字符串资源编号取字)。 */
    fun resolve(entries: List<SettingsSearchEntry>, text: (Int) -> String): List<SettingsSearchItem> =
        entries.map { e ->
            SettingsSearchItem(e, text(e.title), e.path.joinToString(PATH_SEPARATOR) { text(it) }, e.aliases.map(text))
        }

    private const val PATH_SEPARATOR = " › "
}
