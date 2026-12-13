package com.wangzan101.mika.settings.ui

import android.app.ActivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.cap.web.WebProxy
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.capsule.CapsuleSetup
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.NetProxyStore
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.ProviderConnection
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.WebSearchConfig
import com.wangzan101.mika.settings.WebSearchSettings
import com.wangzan101.mika.settings.configFor
import com.wangzan101.mika.settings.notificationOverview
import com.wangzan101.mika.settings.setVisionGroundingVerified
import com.wangzan101.mika.ui.NavSlide
import com.wangzan101.mika.task.ParallelCapability
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.FocusTargetHost
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.LocalFocusTarget
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PageScrolls
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.channel.ChannelConnectionState
import com.wangzan101.mika.telegram.ui.TelegramEntryStatus
import com.wangzan101.mika.telegram.ui.TelegramSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wangzan101.mika.about.ui.AboutCopy
import com.wangzan101.mika.about.ui.TrailingValue
import com.wangzan101.mika.backup.ui.BackupScreen
import com.wangzan101.mika.calls.ui.CallSettingsScreen
import com.wangzan101.mika.capsule.ui.CapsuleEntriesScreen
import com.wangzan101.mika.capsule.ui.CapsuleScreen
import com.wangzan101.mika.capsule.ui.CapsuleSettingsCopy
import com.wangzan101.mika.chat.ui.AutoArchiveDialog
import com.wangzan101.mika.files.ui.DeviceDirectoriesScreen
import com.wangzan101.mika.mcp.ui.McpScreen
import com.wangzan101.mika.mcp.ui.McpServersScreen
import com.wangzan101.mika.memory.ui.Link
import com.wangzan101.mika.plugin.ui.PluginsScreen
import com.wangzan101.mika.selfcheck.ui.SelfCheckScreen
import com.wangzan101.mika.settings.ui.models.edit
import com.wangzan101.mika.settings.ui.models.refresh
import com.wangzan101.mika.task.ui.RecommendedTasksScreen
import com.wangzan101.mika.task.ui.RunStatsScreen
import com.wangzan101.mika.task.ui.SavedChecklistsScreen
import com.wangzan101.mika.ui.openInBrowser
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.memory.ui.MemorySummary
import com.wangzan101.mika.memory.ui.rememberMemorySummary
import com.wangzan101.mika.wechat.ui.WechatEntryStatus
import com.wangzan101.mika.wechat.ui.WechatSettingsScreen
import com.wangzan101.mika.workflow.ui.WorkflowsScreen

private const val SHIZUKU_SETUP_GUIDE_URL = "https://shizuku.rikka.app/guide/setup/"

/**
 * 设置页:总状态卡 + 常用 / 我的数据 / 其他。高级与其他只增加一层,各子页返回来时的页面。
 * 模型页由 [onOpenModels]、记忆页由 [onOpenMemory]、技能页由 [onOpenSkills]、关于页由 [onOpenAbout] 交给 Activity。
 * 修复动作由 [onFix] 交给 Activity 去做(请求权限、跳转系统设置)。
 */
@Composable
fun SettingsScreen(
    store: ProviderStore,
    status: SystemStatus,
    androidRelease: String,
    onFix: (Fix) -> Unit,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenMemory: (() -> Unit)? = null,
    onOpenSkills: (() -> Unit)? = null,
    onOpenFiles: () -> Unit = {},
    onOpenPlans: () -> Unit = {},
    /** 小应用列表页(设置「能力」里「小应用」一行)。 */
    onOpenMiniApps: () -> Unit = {},
    /** 任务运行里的「自主模式」:当前值和换它的办法。 */
    autonomous: Boolean = false,
    onAutonomous: (Boolean) -> Unit = {},
    /** 查到的新版本号;有它时「关于 Mika」一行写「x 可更新」带红点。 */
    updateVersion: String? = null,
    onOpenAbout: () -> Unit = {},
    /** 通话设置迁移后打开统一语音模型目录。 */
    onOpenVoiceCatalog: () -> Unit = {},
    /** 打开某次运行的过程(远程任务记录里点进去用)。 */
    onOpenRun: ((String) -> Unit)? = null,
    /** 外部 MCP server 设置(outbound);为空时不显示入口。 */
    mcpServers: com.wangzan101.mika.settings.McpServerStore? = null,
    /** 人格设置;为空时不显示入口。 */
    onOpenPersonas: (() -> Unit)? = null,
    /**
     * 别处要直接打开的子页(修复里的「去手机操作」、助手已暂停提示的「去暂停页」、侧栏的「常用任务」)。
     * 这样打开的页返回时回到原来的地方,不先退到设置首页;从它再点进去的下一层照常一层层返回。
     */
    openPage: SettingsPage? = null,
    onPageOpened: () -> Unit = {},
    /** 模型下的子页(用量、语音输入、朗读、通话方式、语音服务、图片/视频模型),由 Activity 路由打开。 */
    onOpenModelRoute: ((SettingsModelRoute) -> Unit)? = null,
    /** 打开流程某一步的执行对话(流程页的「查看执行对话」)。 */
    onOpenConversation: ((String) -> Unit)? = null,
) {
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    val groups by store.groups.collectAsState()
    // 开发者选项里的「看图定位已验证」跟着看图模型(看图用主模型时是主模型那条配置)
    val visionConfig = remember(configs, roles) { store.configFor(ModelRole.Vision) }
    var page by rememberSaveable { mutableStateOf(openPage ?: SettingsPage.Home) }
    // 直接打开的那一页:在它上面返回就离开设置
    var entry by rememberSaveable { mutableStateOf(openPage) }
    // 设置里跨分支跳到的那页和跳出的那页(见 SettingsJump);存成两个枚举,转屏后还在
    var jumpFrom by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var jumpTo by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    fun setJump(v: SettingsJump?) { jumpFrom = v?.from; jumpTo = v?.to }
    // 进子页时当前页离开组合,它自己记的滚动位置随之丢掉;有子页可进的几页在这里记,回来接着刚才的位置
    val pageScrolls = rememberSaveable(saver = PageScrolls.Saver) { PageScrolls() }
    val focusHost = remember { FocusTargetHost() }
    var explaining by remember { mutableStateOf<Problem?>(null) }
    // 「完全退出」先问一句:任务、胶囊和通知都会停
    var confirmingQuit by remember { mutableStateOf(false) }

    LaunchedEffect(openPage) {
        if (openPage != null) {
            focusHost.clear()
            page = openPage
            entry = openPage
            onPageOpened()
        }
    }

    fun fix(f: Fix) = when (f) {
        Fix.AddModel -> onOpenModels()
        Fix.OpenPhoneHelper -> { focusHost.clear(); page = SettingsPage.Helper }
        Fix.OpenPause -> { focusHost.clear(); page = SettingsPage.Pause }
        else -> onFix(f)
    }
    val onProblem: (Problem) -> Unit = { p -> StatusCopy.directFix(p)?.let(::fix) ?: run { explaining = p } }

    val context = LocalContext.current
    val recommendedTasks = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).recommendedTasks }
    val savedChecklists = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).savedChecklists }
    val workflows = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).workflows }
    val shellManager = remember { com.wangzan101.mika.cap.phone.PhoneServices.of(context).shellManager }
    val root = remember { shellManager.root }
    val rootState by root.state.collectAsState()
    LaunchedEffect(Unit) { root.refresh() }
    val wechat = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).wechat }
    val wechatState by wechat.state.collectAsState()
    val telegram = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).telegram }
    val telegramState by telegram.state.collectAsState()
    val discord = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).discord }
    val slack = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).slack }
    val mikaPaused by com.wangzan101.mika.settings.MikaPause.get(context).state.collectAsState()
    val flags = remember { FeatureFlags.get(context) }
    var splashSkip by remember { mutableStateOf(flags.splashSkip()) }
    var parallelMax by remember { mutableIntStateOf(flags.parallelMax()) }
    var keepScreenOn by remember { mutableStateOf(flags.keepScreenOn()) }
    val pocketPrefs = remember { context.getSharedPreferences(com.wangzan101.mika.pocket.PocketGuardManager.PREFS, 0) }
    var pocketGuard by remember { mutableStateOf(pocketPrefs.getBoolean(com.wangzan101.mika.pocket.PocketGuardManager.ENABLED, false)) }
    var pocketCompletionLock by remember { mutableStateOf(pocketPrefs.getBoolean(com.wangzan101.mika.pocket.PocketGuardManager.LOCK_ON_COMPLETION, false)) }
    var showTaskCost by remember { mutableStateOf(flags.showTaskCost()) }
    var muteTarget by remember { mutableStateOf(flags.muteTarget()) }
    var animationsOff by remember { mutableStateOf(flags.animationsOffInTasks()) }
    var operatingPace by remember { mutableStateOf(flags.operatingPace()) }
    var stepLimit by remember { mutableStateOf(flags.taskStepLimit()) }
    var triggerRunMinutes by remember { mutableStateOf(flags.triggerRunMinutes()) }
    var sandboxBudgetMinutes by remember { mutableStateOf(flags.sandboxBudgetMinutes()) }
    var attachmentMaxMb by remember { mutableStateOf(flags.attachmentMaxMb()) }
    var workspaceMaxGb by remember { mutableStateOf(flags.workspaceMaxGb()) }
    var tokenBudget by remember { mutableStateOf(flags.taskTokenBudget()) }
    var pipOperate by remember { mutableStateOf(flags.pipOperate()) }
    var externalSchedule by remember { mutableStateOf(flags.externalSchedule()) }
    var autoArchiveDays by remember { mutableStateOf(flags.autoArchiveDays()) }
    var editingAutoArchive by remember { mutableStateOf(false) }
    val capsuleMode by remember(flags) { flags.capsuleModeChanges() }.collectAsState(flags.capsuleMode())
    var capsuleIdleOpacity by remember { mutableStateOf(flags.capsuleIdleOpacity()) }
    var capsuleCardScale by remember { mutableStateOf(flags.capsuleCardScale()) }
    // 换语言时界面会重建,这里每次进来读一次即可
    val language = remember { AppLanguage.current(context) }
    var speed by remember { mutableStateOf(flags.speedFlags()) }
    val scope = rememberCoroutineScope()
    val sandboxStatus by remember { SandboxState.get(context) }.status.collectAsState()
    // 网络代理:只在这里改;读设置要解密、看浏览器支不支持要加载 WebView,都放到后台
    val proxies = remember { NetProxyStore.get(context) }
    var proxy by remember { mutableStateOf<String?>(null) }
    var browserProxy by remember { mutableStateOf<WebProxy.Mode?>(null) }
    var editingProxy by remember { mutableStateOf(false) }
    LaunchedEffect(proxy) {
        if (proxy == null) proxy = withContext(Dispatchers.IO) { proxies.get() }
        browserProxy = withContext(Dispatchers.IO) { WebProxy.mode() }
    }
    val searchSettings = remember { WebSearchSettings.get(context) }
    var webSearch by remember { mutableStateOf<WebSearchConfig?>(null) }
    LaunchedEffect(Unit) { webSearch = withContext(Dispatchers.IO) { searchSettings.get() } }
    // 网页搜索页改了就存:一次一条按先后写,打字时后一次不会被前一次盖掉
    val searchWrites = remember { Dispatchers.IO.limitedParallelism(1) }
    val deviceDirectories = remember { com.wangzan101.mika.settings.DeviceDirectoryStore.get(context) }
    val envVars = remember { com.wangzan101.mika.settings.EnvVarStore.get(context) }
    val mcp = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).mcp }
    val mcpServerList = mcpServers?.servers?.collectAsState()?.value
    val mcpNetworkOn by mcp.settings.enabled.collectAsState()
    val mcpUsbOn by mcp.usb.enabled.collectAsState()
    val mcpOn = mcpNetworkOn || mcpUsbOn
    val pluginRegistry = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).plugins }
    val pluginRecords by pluginRegistry.plugins.collectAsState()
    // 同时操作手机的任务数(手机座位):所有版本都有;设备能力按此刻算
    val parallel = ParallelSetting(
        parallelMax,
        ParallelCapability.detect(
            status.sdkInt, context.getSystemService(ActivityManager::class.java).isLowRamDevice, parallelMax,
        ),
    )
    // 开发者选项只在调试版和性能测试版里列出:发布版的各开关按评测结果统一定默认值。
    // 主动能力不在里面:入口在设置首页,每个版本都有,默认关着
    val showDeveloper = com.wangzan101.mika.record.DetailedTraces.supportedBuild
    // 顶栏返回按钮和系统返回键都回到上一层(见 parent()),不要在子页里另写一份;离开时丢掉还没用掉的定位请求
    val back: () -> Unit = {
        focusHost.clear()
        val from = page
        val jump = jumpFrom?.let { f -> jumpTo?.let { t -> SettingsJump(f, t) } }
        when (val to = page.backTo(entry, jump)) {
            null -> { entry = null; onBack() }
            else -> page = to
        }
        if (jump?.to == from) setJump(null)
    }

    if (page != SettingsPage.Home) BackHandler { back() }

    // 设置搜索:搜索框的字记在这里,从结果点进子页再回来还在;能力条件和下面各入口的显示条件一致
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val searchAvailable = buildSet {
        if (status.sdkInt >= Prerequisites.MIN_SDK) add(SettingsRequirement.Recovery)
        if (sandboxStatus !is SandboxStatus.Unsupported) add(SettingsRequirement.Sandbox)
        if (mcpServers != null) add(SettingsRequirement.McpServers)
        if (rootState.suPresent) add(SettingsRequirement.Root)
        if (showDeveloper) add(SettingsRequirement.Developer)
        if (onOpenPersonas != null) add(SettingsRequirement.Personas)
        if (onOpenMemory != null) add(SettingsRequirement.Memory)
        if (onOpenModelRoute != null) add(SettingsRequirement.ModelSubPages)
        if (status.sdkInt >= 36) add(SettingsRequirement.LiveTaskUpdates)
    }
    val openSearchResult: (SettingsDestination) -> Unit = { d ->
        // 每次跳转先丢掉上一次没用掉的定位请求,只有页内条目才发新的
        focusHost.clear()
        when (d) {
            is SettingsDestination.Page -> {
                d.item?.let(focusHost::request)
                if (d.page == SettingsPage.Home) {
                    searchQuery = ""
                } else {
                    page = d.page
                }
            }
            SettingsDestination.Models -> onOpenModels()
            is SettingsDestination.ModelRoute -> onOpenModelRoute?.invoke(d.route)
            SettingsDestination.Plans -> onOpenPlans()
            SettingsDestination.Files -> onOpenFiles()
            SettingsDestination.MiniApps -> onOpenMiniApps()
            SettingsDestination.Personas -> onOpenPersonas?.invoke()
            SettingsDestination.Memory -> onOpenMemory?.invoke()
            SettingsDestination.Skills -> onOpenSkills?.invoke()
            SettingsDestination.AutoArchive -> editingAutoArchive = true
            SettingsDestination.Proxy -> editingProxy = true
            SettingsDestination.Quit -> confirmingQuit = true
            SettingsDestination.About -> onOpenAbout()
        }
    }

    val visiblePage = when {
        !showDeveloper && (page == SettingsPage.Developer || page == SettingsPage.RunStats) -> SettingsPage.Home
        page == SettingsPage.Root && !rootState.suPresent -> SettingsPage.Advanced
        else -> page
    }
    CompositionLocalProvider(LocalFocusTarget provides focusHost) {
    NavSlide(visiblePage, depth = { it.depth() }) { currentPage ->
    when (currentPage) {
        SettingsPage.Home -> SettingsContent(
            status = status, androidRelease = androidRelease,
            mainModel = roles.main?.let { id -> configs.firstOrNull { it.id == id } }?.let(ProviderConnection::displayName)
                ?: roles.mainGroup?.let { id -> groups.firstOrNull { it.id == id }?.name },
            onBack = onBack, onProblem = onProblem, onOpenModels = onOpenModels,
            onOpenPhoneOps = { page = SettingsPage.PhoneOps },
            onOpenCalls = { page = SettingsPage.Calls },
            onOpenMessagingChannels = { page = SettingsPage.MessagingChannels },
            wechatState = wechatState,
            telegramState = telegramState,
            discord = discord,
            slack = slack,
            onOpenProactive = { page = SettingsPage.Proactive },
            readNotices = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).proactive.enabled }.collectAsState().value,
            onOpenAppAccess = { page = SettingsPage.AppAccess },
            computerAccess = mcpOn, onOpenComputerAccess = { page = SettingsPage.ComputerAccess },
            mcpServersCount = mcpServerList?.size, onOpenMcpServers = { page = SettingsPage.McpServers },
            memorySummary = rememberMemorySummary(remember { MemoryRuntime.of(context) }).value,
            onOpenMemory = onOpenMemory, onOpenSkills = onOpenSkills,
            onOpenDuringWork = { page = SettingsPage.DuringWork },
            capsuleMode = capsuleMode, onOpenCapsule = { page = SettingsPage.Capsule },
            onOpenNotifications = { page = SettingsPage.Notifications },
            language = language, onOpenLanguage = { page = SettingsPage.Language },
            autoArchiveDays = autoArchiveDays,
            onOpenAutoArchive = { editingAutoArchive = true },
            onOpenBackup = { page = SettingsPage.Backup },
            onOpenPause = { page = SettingsPage.Pause },
            mikaPaused = mikaPaused,
            onOpenPersonas = onOpenPersonas,
            onOpenAdvanced = { page = SettingsPage.Advanced },
            versionName = BuildConfig.VERSION_NAME, updateVersion = updateVersion, onOpenAbout = onOpenAbout,
            searchQuery = searchQuery, onSearchQuery = { searchQuery = it },
            searchAvailable = searchAvailable, onOpenSearchResult = openSearchResult,
            scrollState = pageScrolls.of(SettingsPage.Home),
        )
        SettingsPage.Advanced -> AdvancedSettingsContent(
            proxy = proxy, proxyNote = proxy?.let { NetProxyCopy.subtitle(it, browserProxy) }, onOpenProxy = { editingProxy = true },
            sandbox = sandboxStatus, onOpenSandbox = { page = SettingsPage.Sandbox },
            pluginsCount = pluginRecords.size, onOpenPlugins = { page = SettingsPage.Plugins },
            showSelfCheck = status.sdkInt >= Prerequisites.MIN_SDK, onOpenSelfCheck = { page = SettingsPage.SelfCheck },
            showRoot = rootState.suPresent, rootCommands = rootState.commands, onOpenRoot = { page = SettingsPage.Root },
            showDeveloper = showDeveloper, onOpenDeveloper = { page = SettingsPage.Developer },
            onBack = back,
            scrollState = pageScrolls.of(SettingsPage.Advanced),
        )
        SettingsPage.AppAccess -> AppAccessScreen(onBack = back)
        SettingsPage.MessagingChannels -> MessagingChannelsScreen(
            wechatState = wechatState,
            wechatBound = wechat.store.account() != null,
            onOpenWechat = { page = SettingsPage.Wechat },
            telegramState = telegramState,
            telegramBound = telegram.store.account() != null,
            onOpenTelegram = { page = SettingsPage.Telegram },
            discord = discord,
            onOpenDiscord = { page = SettingsPage.Discord },
            slack = slack,
            onOpenSlack = { page = SettingsPage.Slack },
            onBack = back,
            scrollState = pageScrolls.of(SettingsPage.MessagingChannels),
        )
        SettingsPage.Wechat -> WechatSettingsScreen(wechat, onBack = back)
        SettingsPage.Telegram -> TelegramSettingsScreen(telegram, onBack = back)
        SettingsPage.Discord -> com.wangzan101.mika.discord.ui.DiscordSettingsScreen(discord, onBack = back)
        SettingsPage.Slack -> com.wangzan101.mika.slack.ui.SlackSettingsScreen(slack, onBack = back)
        SettingsPage.PhoneOps -> PhoneOpsScreen(
            status, androidRelease, onProblem, onBack = back,
            onOpenHelper = { page = SettingsPage.Helper },
            onRefreshShizuku = { shellManager.refreshShizukuAsync() },
            splashSkip = splashSkip,
            onSplashSkip = { flags.setSplashSkip(it); splashSkip = it },
            folders = remember { deviceDirectories.directories().map { it.name } },
            onOpenFolders = { page = SettingsPage.DeviceDirectories },
            scrollState = pageScrolls.of(SettingsPage.PhoneOps),
        )
        SettingsPage.Helper -> {
            // 打开这一页时把「用电脑启动」的脚本备好(助手不在时带新口令),和设置向导一样
            LaunchedEffect(Unit) { shellManager.usbScript.refresh() }
            val usbCommand = remember { shellManager.usbScript.command() }
            HelperScreen(
                status, rootPresent = rootState.suPresent,
                usbCommand = usbCommand,
                onCopyUsbCommand = {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText(PhoneSetupCopy.USB_TITLE, usbCommand))
                    android.widget.Toast.makeText(context, PhoneSetupCopy.USB_COPIED, android.widget.Toast.LENGTH_SHORT).show()
                },
                onProblem = onProblem,
                onRepair = { onFix(Fix.RepairPhoneHelper) }, onUnpair = { onFix(Fix.UnpairPhoneHelper) },
                onGrantShizuku = {
                    if (!shellManager.shizuku.openGrantPermissionOrApp(context)) {
                        openInBrowser(context, SHIZUKU_SETUP_GUIDE_URL)
                    }
                },
                onOpenShizukuGuide = { openInBrowser(context, SHIZUKU_SETUP_GUIDE_URL) },
                onRefreshShizuku = { shellManager.refreshShizukuAsync() },
                onOpenRoot = { setJump(SettingsJump(SettingsPage.Helper, SettingsPage.Root)); page = SettingsPage.Root },
                onBack = back,
            )
        }
        SettingsPage.Calls -> CallSettingsScreen((context.applicationContext as com.wangzan101.mika.MikaApp).calls, onBack = back, onOpenVoiceCatalog = onOpenVoiceCatalog)
        SettingsPage.Notifications -> NotificationsScreen(status, onFix = ::fix, onBack = back)
        SettingsPage.DuringWork -> DuringWorkScreen(
            onBack = back,
            autonomous = autonomous, onAutonomous = onAutonomous,
            pocketGuard = pocketGuard, onPocketGuard = { pocketPrefs.edit().putBoolean(com.wangzan101.mika.pocket.PocketGuardManager.ENABLED, it).apply(); pocketGuard = it },
            pocketCompletionLock = pocketCompletionLock, onPocketCompletionLock = { pocketPrefs.edit().putBoolean(com.wangzan101.mika.pocket.PocketGuardManager.LOCK_ON_COMPLETION, it).apply(); pocketCompletionLock = it },
            onOpenUsageLimits = { page = SettingsPage.UsageLimits },
            onOpenAdvanced = { page = SettingsPage.DuringWorkAdvanced },
            deviceAccess = (context.applicationContext as com.wangzan101.mika.MikaApp).deviceAccess.settings,
            scrollState = pageScrolls.of(SettingsPage.DuringWork),
        )
        SettingsPage.DuringWorkAdvanced -> DuringWorkAdvancedScreen(
            keepScreenOn, onKeepScreenOn = { flags.setKeepScreenOn(it); keepScreenOn = it },
            muteTarget, onMuteTarget = { flags.setMuteTarget(it); muteTarget = it },
            parallel, onParallelMax = { flags.setParallelMax(it); parallelMax = it }, onBack = back,
            animationsOff = animationsOff, onAnimationsOff = { flags.setAnimationsOffInTasks(it); animationsOff = it },
            operatingPace = operatingPace, onOperatingPace = { flags.setOperatingPace(it); operatingPace = it },
            pipOperate = pipOperate, onPipOperate = { flags.setPipOperate(it); pipOperate = it },
            externalSchedule = externalSchedule, onExternalSchedule = { flags.setExternalSchedule(it); externalSchedule = it },
            onOpenAppPace = { page = SettingsPage.AppPace },
            scrollState = pageScrolls.of(SettingsPage.DuringWorkAdvanced),
        )
        SettingsPage.AppPace -> AppPaceScreen(operatingPace, flags, onBack = back)
        SettingsPage.UsageLimits -> UsageLimitsScreen(
            onBack = back,
            stepLimit = stepLimit, onStepLimit = { flags.setTaskStepLimit(it); stepLimit = it },
            triggerRunMinutes = triggerRunMinutes, onTriggerRunMinutes = { flags.setTriggerRunMinutes(it); triggerRunMinutes = it },
            sandboxBudgetMinutes = sandboxBudgetMinutes, onSandboxBudgetMinutes = { flags.setSandboxBudgetMinutes(it); sandboxBudgetMinutes = it },
            attachmentMaxMb = attachmentMaxMb, onAttachmentMaxMb = { flags.setAttachmentMaxMb(it); attachmentMaxMb = it },
            workspaceMaxGb = workspaceMaxGb, onWorkspaceMaxGb = { flags.setWorkspaceMaxGb(it); workspaceMaxGb = it },
            tokenBudget = tokenBudget, onTokenBudget = { flags.setTaskTokenBudget(it); tokenBudget = it },
            showTaskCost = showTaskCost, onShowTaskCost = { flags.setShowTaskCost(it); showTaskCost = it },
        )
        SettingsPage.Language -> LanguageScreen(language, onLanguage = { AppLanguage.set(context, it) }, onBack = back)
        SettingsPage.Recommendations -> RecommendedTasksScreen(recommendedTasks, onBack = back,
            onOpenChecklists = { page = SettingsPage.Checklists },
            onOpenWorkflows = { page = SettingsPage.Workflows })
        SettingsPage.Checklists -> SavedChecklistsScreen(savedChecklists, onBack = back)
        SettingsPage.Workflows -> WorkflowsScreen(workflows, onBack = back, onOpenConversation = onOpenConversation)
        SettingsPage.Capsule -> CapsuleScreen(
            capsuleMode, onMode = {
                flags.setCapsuleMode(it)
                if (CapsuleSetup.needsAccessibility(it, ScreenAccessibility.instance.value != null)) onFix(Fix.OpenAccessibility)
            }, onBack = back,
            idleOpacity = capsuleIdleOpacity,
            onIdleOpacity = { flags.setCapsuleIdleOpacity(it); capsuleIdleOpacity = it },
            cardScale = capsuleCardScale,
            onCardScale = { flags.setCapsuleCardScale(it); capsuleCardScale = it },
            onOpenEntries = { page = SettingsPage.CapsuleEntries },
        )
        SettingsPage.CapsuleEntries -> CapsuleEntriesScreen(onBack = back)
        SettingsPage.Plugins -> PluginsScreen(
            pluginRegistry, onBack = back,
            envVarCount = envVars.changes.collectAsState(envVars.all()).value.size,
            onOpenEnvVars = { page = SettingsPage.EnvVars },
        )
        SettingsPage.EnvVars -> EnvVarSettingsScreen(envVars, onBack = back)
        SettingsPage.WebSearch -> webSearch?.let { initial ->
            WebSearchScreen(
                initial,
                onSave = { config ->
                    webSearch = config
                    scope.launch(searchWrites) { searchSettings.set(config) }
                },
                onBack = back,
            )
        }
        SettingsPage.Sandbox -> SandboxScreen(onBack = back)
        SettingsPage.SelfCheck -> SelfCheckScreen(status, onBack = back)
        SettingsPage.ComputerAccess -> McpScreen(mcp, onBack = back, onOpenRun = onOpenRun)
        SettingsPage.McpServers -> mcpServers?.let { McpServersScreen(it, onBack = back) }
        SettingsPage.Root -> RootScreen(helperRow = status.sdkInt >= Prerequisites.MIN_SDK, onBack = back)
        SettingsPage.Developer -> DeveloperOptionsScreen(
            speed, onSpeed = { flags.setSpeed(it); speed = it }, onBack = back,
            grounding = visionConfig?.let { GroundingSetting(it.model, it.capabilities.groundingVerified) },
            onGrounding = { verified -> scope.launch { withContext(Dispatchers.IO) { store.setVisionGroundingVerified(verified) } } },
            onOpenRunStats = { page = SettingsPage.RunStats },
            onMiniAppSelfTest = {
                val miniApps = com.wangzan101.mika.miniapp.MiniApps.get(context)
                val fails = withContext(Dispatchers.IO) { miniApps.selfTest() } + miniApps.probeSelfTest()
                android.util.Log.i("MiniApps", "self-test: ${if (fails.isEmpty()) "passed" else fails.joinToString(" | ")}")
                fails
            },
            onInstallMiniAppSamples = {
                val miniApps = com.wangzan101.mika.miniapp.MiniApps.get(context)
                val ledger = withContext(Dispatchers.IO) { miniApps.installSamples() }
                context.startActivity(com.wangzan101.mika.miniapp.MiniAppActivity.intent(context, ledger))
            },
            scrollState = pageScrolls.of(SettingsPage.Developer),
        )
        SettingsPage.DeviceDirectories -> DeviceDirectoriesScreen(
            deviceDirectories,
            remember { com.wangzan101.mika.cap.phone.PhoneServices.of(context).hub },
            onBack = back,
        )
        SettingsPage.RunStats -> RunStatsScreen(remember { RunStore(context).metrics }, onBack = back)
        SettingsPage.Proactive -> com.wangzan101.mika.proactive.ProactiveScreen(onBack = back)
        SettingsPage.Backup -> BackupScreen(onBack = back)
        SettingsPage.Pause -> PauseScreen(onBack = back, onFix = ::fix, onQuit = { confirmingQuit = true })
    }
    }
    }

    if (editingProxy) NetProxyDialog(
        initial = proxy.orEmpty(),
        onDismiss = { editingProxy = false },
        onSave = { v ->
            scope.launch {
                withContext(Dispatchers.IO) { proxies.set(v) }
                proxy = v.trim()
                editingProxy = false
            }
        },
    )

    explaining?.let { p ->
        val e = StatusCopy.explain(p, androidRelease)
        MikaDialog(
            onDismissRequest = { explaining = null },
            title = { Text(e.title) },
            text = {
                Column {
                    Text(e.body)
                    e.secondaryAction?.let { (label, destination) ->
                        TextButton(onClick = {
                            explaining = null
                            fix(destination)
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = {
                if (e.action != null && e.fix != null) {
                    TextButton({ explaining = null; fix(e.fix) }) { Text(e.action) }
                } else {
                    TextButton({ explaining = null }) { Text(stringResource(R.string.ok_got_it)) }
                }
            },
            dismissButton = if (e.fix != null) ({ TextButton({ explaining = null }) { Text(stringResource(R.string.cancel)) } }) else null,
        )
    }

    if (confirmingQuit) {
        MikaDialog(
            onDismissRequest = { confirmingQuit = false },
            title = { Text(stringResource(R.string.quit_title)) },
            text = { Text(stringResource(R.string.quit_confirm_body)) },
            confirmButton = {
                TextButton({ confirmingQuit = false; com.wangzan101.mika.MikaQuit.quit(context) }) {
                    Text(stringResource(R.string.quit_confirm_action), color = MikaTheme.colors.bad)
                }
            },
            dismissButton = { TextButton({ confirmingQuit = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (editingAutoArchive) {
        AutoArchiveDialog(
            current = autoArchiveDays,
            onPick = { days ->
                flags.setAutoArchiveDays(days)
                autoArchiveDays = days
                editingAutoArchive = false
                // 选完马上按新设置跑一次,老对话立刻进归档
                (context.applicationContext as com.wangzan101.mika.MikaApp).autoArchiveNow()
            },
            onDismiss = { editingAutoArchive = false },
        )
    }
}

/** 不带状态的设置首页,便于测试。首页只列常用入口,高级能力统一从 [onOpenAdvanced] 进入。 */
@Composable
internal fun SettingsContent(
    status: SystemStatus,
    androidRelease: String,
    /** 当前主模型的名字;没有可用的主模型时为空。 */
    mainModel: String?,
    onBack: () -> Unit,
    onProblem: (Problem) -> Unit,
    onOpenModels: () -> Unit,
    onOpenPhoneOps: () -> Unit = {},
    onOpenCalls: () -> Unit = {},
    onOpenMessagingChannels: () -> Unit = {},
    wechatState: ChannelConnectionState = ChannelConnectionState.NeedsBinding,
    telegramState: ChannelConnectionState = ChannelConnectionState.NeedsBinding,
    discord: com.wangzan101.mika.discord.DiscordRuntime? = null,
    slack: com.wangzan101.mika.slack.SlackRuntime? = null,
    /** 「读取通知」的入口,在「能力」里;[readNotices] 开着没有写在那一行右边。 */
    onOpenProactive: () -> Unit = {},
    readNotices: Boolean = false,
    onOpenAppAccess: () -> Unit = {},
    /** 「连接电脑」开着没有,写在那一行右边;为空时不显示这一行。在「远程」里。 */
    computerAccess: Boolean? = null,
    onOpenComputerAccess: () -> Unit = {},
    /** 加了几个 MCP 服务器;为空时不显示这一行。在「能力」里。 */
    mcpServersCount: Int? = null,
    onOpenMcpServers: () -> Unit = {},
    /** 记忆和技能各几条、几条技能等你确认;为空(还没读出来)时行尾先不写。 */
    memorySummary: MemorySummary? = null,
    /** 记忆页(「数据与隐私」第一行)、技能页(「能力」最后一行)的入口;为空时不显示那一行。 */
    onOpenMemory: (() -> Unit)? = null,
    onOpenSkills: (() -> Unit)? = null,
    onOpenDuringWork: () -> Unit = {},
    /** 悬浮胶囊此刻的选择,写在「悬浮胶囊」一行的右边。 */
    capsuleMode: CapsuleMode = CapsuleMode.DEFAULT,
    onOpenCapsule: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    /** 此刻选的界面语言,写在「语言与外观」一行的右边。 */
    language: AppLanguage = AppLanguage.System,
    onOpenLanguage: () -> Unit = {},
    onOpenBackup: (() -> Unit)? = null,
    /** 「暂停 Mika」页的入口;暂停着时首页这一行写「已暂停」。 */
    onOpenPause: (() -> Unit)? = null,
    mikaPaused: Boolean = false,
    onOpenPersonas: (() -> Unit)? = null,
    onOpenAdvanced: () -> Unit = {},
    /** 网页搜索此刻的设置,写在「模型」组那一行右边;为空(还没读出来)时不显示这一行。 */
    versionName: String = "",
    updateVersion: String? = null,
    onOpenAbout: () -> Unit = {},
    /** 自动归档:多久没有新消息的对话自动归档;0 表示关闭。 */
    autoArchiveDays: Int = 0,
    onOpenAutoArchive: () -> Unit = {},
    /** 顶上搜索框里的字;非空时这一页换成搜索结果,返回键先清空它。状态由切页的一方持有,从结果点进子页再回来还在。 */
    searchQuery: String = "",
    onSearchQuery: (String) -> Unit = {},
    /** 此刻具备的能力:要某种能力的入口(见 [SettingsSearchIndex])在设置里不显示时,搜索里也不出现。 */
    searchAvailable: Set<SettingsRequirement> = emptySet(),
    onOpenSearchResult: (SettingsDestination) -> Unit = {},
    /** 这一页的滚动状态;切页的一方给进来,从子页回来才停得住。 */
    scrollState: ScrollState = rememberScrollState(),
) {
    val check = Prerequisites.check(status, hasMainModel = mainModel != null)
    if (searchQuery.isNotEmpty()) BackHandler { onSearchQuery("") }
    PageScaffold(stringResource(R.string.settings_title), onBack, scrollState = scrollState, viewportModifier = Modifier.imePadding()) {
        SettingsSearchBar(searchQuery, onSearchQuery)
        Spacer(Modifier.height(12.dp))
        if (searchQuery.isNotBlank()) {
            SettingsSearchResults(searchQuery, remember(searchAvailable) { SettingsSearchIndex.available(searchAvailable) }, onOpenSearchResult)
            return@PageScaffold
        }

        StatusSummary(check, onProblem)

        GroupLabel(stringResource(R.string.settings_model))
        GroupCard {
            ListRow(MikaIcons.Spark, stringResource(R.string.settings_model), first = true, onClick = onOpenModels) {
                RowValue(mainModel ?: stringResource(R.string.settings_not_set))
                RowChevron()
            }
            // 网页搜索的入口在「模型」页里(设置搜索照样能直接搜到)
        }

        // 侧栏放你打开来做事的入口(定时任务、小应用、文件……);Mika 在背后用、你偶尔来看和纠正的(记忆、技能、人格)在设置,见 docs/dev/ui.md「东西放哪」
        // 能力:Mika 能做什么——操作手机、能碰哪些 App、能读通知、能用 MCP 服务器的工具、学会的技能
        GroupLabel(stringResource(R.string.settings_capabilities))
        GroupCard {
            ListRow(MikaIcons.Phone, stringResource(R.string.settings_phone_ops), first = true, onClick = onOpenPhoneOps) {
                PhoneOpsPill(status)
                RowChevron()
            }
            ListRow(MikaIcons.Apps, stringResource(R.string.appaccess_title), onClick = onOpenAppAccess) { RowChevron() }
            ListRow(MikaIcons.Ripple, stringResource(R.string.proactive_title), onClick = onOpenProactive) {
                RowValue(stringResource(if (readNotices) R.string.state_on else R.string.state_off)); RowChevron()
            }
            mcpServersCount?.let { count ->
                ListRow(MikaIcons.Link, stringResource(R.string.mcp_servers_title), onClick = onOpenMcpServers) {
                    RowValue(stringResource(R.string.mcp_servers_count, count)); RowChevron()
                }
            }
            // 技能是 Mika 会做的事:有等你确认的写条数带红点,没有写有几个
            onOpenSkills?.let { open ->
                ListRow(MikaIcons.Wrench, stringResource(R.string.memory_skills), onClick = open, modifier = Modifier.testTag("settings-skills")) {
                    memorySummary?.let { s ->
                        if (s.pending > 0) TrailingValue(AboutCopy.CheckValue(pluralStringResource(R.plurals.settings_skills_pending, s.pending, s.pending), dot = true))
                        else RowValue(pluralStringResource(R.plurals.settings_skills_count, s.skills, s.skills))
                    }
                    RowChevron()
                }
            }
        }

        // 远程:在手机外面找 Mika——聊天软件里发任务、电脑上的 AI 把事交给手机
        GroupLabel(stringResource(R.string.settings_remote))
        GroupCard {
            ListRow(MikaIcons.Chats, stringResource(R.string.messaging_channels_title), first = true, onClick = onOpenMessagingChannels) {
                MessagingChannelsSummary(wechatState, telegramState, discord, slack)
                RowChevron()
            }
            computerAccess?.let { on ->
                ListRow(MikaIcons.Desktop, stringResource(R.string.mcp_title), onClick = onOpenComputerAccess) {
                    RowValue(stringResource(if (on) R.string.state_on else R.string.state_off)); RowChevron()
                }
            }
        }

        GroupLabel(stringResource(R.string.settings_preferences))
        GroupCard {
            ListRow(MikaIcons.Moon, stringResource(R.string.settings_during_work), first = true, onClick = onOpenDuringWork) { RowChevron() }
            ListRow(MikaIcons.Ring, CapsuleSettingsCopy.TITLE, onClick = onOpenCapsule) {
                RowValue(if (capsuleMode == CapsuleMode.Off) stringResource(R.string.state_turned_off) else CapsuleSettingsCopy.label(capsuleMode))
                RowChevron()
            }
            ListRow(MikaIcons.Globe, stringResource(R.string.settings_language_appearance), onClick = onOpenLanguage) {
                RowValue(languageLabel(language))
                RowChevron()
            }
            // 人格和语言、外观是一类:定 Mika 怎么表现的全局取值。行尾是现在在用的,主界面上没有别的地方显示它
            onOpenPersonas?.let { open ->
                val personas = (LocalContext.current.applicationContext as? com.wangzan101.mika.MikaApp)?.personas
                ListRow(MikaIcons.Person, stringResource(R.string.persona_title), onClick = open) {
                    if (personas != null) RowValue(personaSummaryValue(personas))
                    RowChevron()
                }
            }
            val (notifText, notifTone) = StatusCopy.notificationSummary(status.notificationOverview().summary)
            ListRow(MikaIcons.Bell, StatusCopy.NOTIFICATIONS, onClick = onOpenNotifications) {
                RowValue(notifText, notifTone)
                RowChevron()
            }
        }

        GroupLabel(stringResource(R.string.settings_data_privacy))
        GroupCard {
            // 记忆是 Mika 存下的关于你的东西:和备份、截图一样是你的数据
            onOpenMemory?.let { open ->
                ListRow(MikaIcons.Book, stringResource(R.string.memory_memory), first = true, onClick = open, modifier = Modifier.testTag("settings-memory")) {
                    memorySummary?.let { RowValue(pluralStringResource(R.plurals.settings_memory_count, it.memories, it.memories)) }
                    RowChevron()
                }
            }
            onOpenBackup?.let {
                ListRow(MikaIcons.Data, stringResource(R.string.backup_title), first = onOpenMemory == null, onClick = it) { RowChevron() }
            }
            ListRow(
                MikaIcons.Archive,
                stringResource(R.string.settings_auto_archive),
                first = onOpenBackup == null && onOpenMemory == null,
                onClick = onOpenAutoArchive,
            ) {
                RowValue(
                    if (autoArchiveDays <= 0) stringResource(R.string.state_off)
                    else pluralStringResource(R.plurals.settings_auto_archive_days, autoArchiveDays, autoArchiveDays),
                )
                RowChevron()
            }
            val runContext = LocalContext.current
            var keepScreens by remember { mutableStateOf(FeatureFlags.get(runContext).keepRunScreens()) }
            val setKeepScreens: (Boolean) -> Unit = { on ->
                keepScreens = on
                FeatureFlags.get(runContext).setKeepRunScreens(on)
                if (!on) Thread { RunStore(runContext).clearScreens() }.start()
            }
            ListRow(
                MikaIcons.PhotoCamera, stringResource(R.string.settings_keep_run_screens),
                onClick = { setKeepScreens(!keepScreens) },
            ) { MikaSwitch(keepScreens, setKeepScreens, Modifier.testTag("keep-run-screens")) }
        }

        GroupLabel(stringResource(R.string.settings_system))
        GroupCard {
            ListRow(MikaIcons.More, stringResource(R.string.settings_advanced), first = true, onClick = onOpenAdvanced) { RowChevron() }
            // 暂停是少用的总闸,放在高级和关于之间
            onOpenPause?.let {
                ListRow(MikaIcons.Pause, stringResource(R.string.pause_title), onClick = it) {
                    // 暂停着才上色:那时 Mika 什么都不做,要让人看见
                    RowValue(
                        stringResource(if (mikaPaused) R.string.pause_helper_paused else R.string.pause_state_active),
                        if (mikaPaused) ValueTone.Warn else ValueTone.Plain,
                    )
                    RowChevron()
                }
            }
            ListRow(MikaIcons.Info, stringResource(R.string.settings_about), onClick = onOpenAbout) {
                TrailingValue(AboutCopy.settingsValue(updateVersion, versionName))
                RowChevron()
            }
        }
    }
}

/**
 * 高级:只留真正高级的。扩展(插件、文件与计算环境、root)和其他(网络代理、兼容性自检、开发者选项)。
 * 用户平时会找的都放回它该在的页:网页搜索在首页模型组,保持在线的开关和文件夹在手机操作,环境变量在插件,完全退出在暂停 Mika。
 */
@Composable
fun AdvancedSettingsContent(
    onBack: () -> Unit,
    proxy: String? = null,
    proxyNote: String? = null,
    onOpenProxy: () -> Unit = {},
    sandbox: SandboxStatus? = null,
    onOpenSandbox: () -> Unit = {},
    pluginsCount: Int? = null,
    onOpenPlugins: () -> Unit = {},
    showSelfCheck: Boolean = true,
    onOpenSelfCheck: () -> Unit = {},
    showRoot: Boolean = false,
    rootCommands: Boolean = false,
    onOpenRoot: () -> Unit = {},
    showDeveloper: Boolean = false,
    onOpenDeveloper: () -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
) {
    PageScaffold(stringResource(R.string.settings_advanced), onBack, scrollState = scrollState) {
        val sandboxRow = sandbox?.takeIf { it !is SandboxStatus.Unsupported }
        if (pluginsCount != null || sandboxRow != null || showRoot) {
            GroupLabel(stringResource(R.string.settings_extensions))
            GroupCard {
                var first = true
                fun take(): Boolean = first.also { first = false }
                pluginsCount?.let {
                    ListRow(MikaIcons.Cube, stringResource(R.string.plugins_title), first = take(), onClick = onOpenPlugins) {
                        RowValue(trPlural(R.plurals.plugins_count, it)); RowChevron()
                    }
                }
                if (sandboxRow != null) {
                    ListRow(MikaIcons.Terminal, stringResource(R.string.settings_sandbox), first = take(), onClick = onOpenSandbox) {
                        RowValue(sandboxValue(sandboxRow)); RowChevron()
                    }
                }
                if (showRoot) {
                    ListRow(MikaIcons.Key, PhoneSetupCopy.ROOT_GROUP, PhoneSetupCopy.rootEntryLine(rootCommands), first = take(), onClick = onOpenRoot) {
                        RowChevron()
                    }
                }
            }
        }
        GroupLabel(stringResource(R.string.settings_advanced_other))
        GroupCard {
            var first = true
            fun take(): Boolean = first.also { first = false }
            proxy?.let {
                ListRow(MikaIcons.Cloud, NetProxyCopy.TITLE, proxyNote, first = take(), onClick = onOpenProxy) {
                    RowValue(NetProxyCopy.value(it)); RowChevron()
                }
            }
            if (showSelfCheck) {
                ListRow(MikaIcons.ListChecks, stringResource(R.string.selfcheck_title), first = take(), onClick = onOpenSelfCheck) { RowChevron() }
            }
            if (showDeveloper) {
                ListRow(MikaIcons.Code, stringResource(R.string.settings_developer), first = take(), onClick = onOpenDeveloper) { RowChevron() }
            }
        }
    }
}

/** 「手机操作」一行尾部的状态胶囊:无障碍和内置助手都就绪才是「可用」。 */
@Composable
private fun PhoneOpsPill(status: SystemStatus) {
    when {
        status.sdkInt < Prerequisites.MIN_SDK -> StatusPill(stringResource(R.string.pill_unsupported), PillTone.Neutral)
        status.builtinShell == BuiltinShellStatus.Running && status.accessibility == AccessibilityState.On -> StatusPill(stringResource(R.string.pill_available), PillTone.Ok)
        else -> StatusPill(stringResource(R.string.pill_needs_attention), PillTone.Warn)
    }
}

private fun sandboxValue(s: SandboxStatus): String = when (s) {
    is SandboxStatus.Ready -> tr(R.string.sandbox_ready)
    is SandboxStatus.Installing -> tr(R.string.sandbox_preparing)
    is SandboxStatus.Broken -> tr(R.string.pill_needs_attention)
    else -> tr(R.string.sandbox_not_prepared)
}

/**
 * 页面顶上的总状态:有要先处理的问题时显示第一个([Prerequisites.Check.headline]),带修复按钮;否则不显示。
 * 通知、焦点这类不挡任务的提醒不占这里:通知在偏好里的「通知」一行和通知页,焦点在手机操作页的「系统版本」一行。
 */
@Composable
private fun StatusSummary(check: Prerequisites.Check, onProblem: (Problem) -> Unit) {
    val problem = check.headline
    // 一切正常时不占位置:那张卡点不了,只是多一行字;有事要处理时才出现。
    if (problem != null) {
        val copy = StatusCopy.banner(problem)
        StateCard(
            MikaIcons.Exclaim, copy.title, copy.detail,
            if (problem in check.blockers) TileTone.Bad else TileTone.Warn,
            Modifier.testTag("settings-status"),
        ) {
            MikaButton(copy.link, { onProblem(problem) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
        }
    }
}
