package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.device.shell.HelperRestart
import com.wangzan101.mika.ChineseUi
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import com.wangzan101.mika.core.search.WebSearchProvider
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.core.device.shell.ShizukuPlatformState
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.WebSearchConfig
import com.wangzan101.mika.task.ParallelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import org.junit.runner.RunWith
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.capsule.ui.CapsuleScreen
import com.wangzan101.mika.ui.awaitOne
import com.wangzan101.mika.ui.clickInDialog

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val ready = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)

    private fun home(
        status: SystemStatus = ready,
        mainModel: String? = "DeepSeek",
        onProblem: (Problem) -> Unit = {},
        opened: MutableList<String> = mutableListOf(),
    ) {
        compose.setContent {
            SettingsContent(
                status = status, androidRelease = "14", mainModel = mainModel, onBack = {}, onProblem = onProblem,
                onOpenModels = { opened += "models" }, onOpenPhoneOps = { opened += "phone" }, onOpenDuringWork = { opened += "work" },
                onOpenMessagingChannels = { opened += "messaging" }, onOpenProactive = { opened += "proactive" },
                capsuleMode = CapsuleMode.DuringTasks, onOpenCapsule = { opened += "capsule" }, onOpenNotifications = { opened += "notifications" },
                onOpenLanguage = { opened += "language" }, onOpenAppAccess = { opened += "access" },
                computerAccess = false, onOpenComputerAccess = { opened += "computer" },
                mcpServersCount = 0, onOpenMcpServers = { opened += "mcp" },
                memorySummary = com.wangzan101.mika.memory.ui.MemorySummary(memories = 12, skills = 3, pending = 2),
                onOpenMemory = { opened += "memory" }, onOpenSkills = { opened += "skills" },
                onOpenAdvanced = { opened += "advanced" },
                versionName = "0.1.0", onOpenAbout = { opened += "about" },
            )
        }
    }

    /** 页面是一整列滚动内容:先把这一行滚进视口再断言或点击。 */
    private fun scrollTo(text: String) {
        compose.awaitOne(text).performScrollTo()
        compose.waitForIdle()
    }

    /** 首页的行:组名和行名可能同字(「模型」),行总在组名下面,取最后一个。 */
    private fun homeRow(text: String) = compose.onAllNodesWithText(text).onLast().performScrollTo()

    @Test
    fun homeShowsGroupsStatusAndValues() {
        home()
        // 一切正常时顶上不放状态卡
        compose.onNodeWithTag("settings-status").assertDoesNotExist()
        for (g in listOf("模型", "能力", "远程", "偏好", "数据与隐私", "系统")) {
            compose.onAllNodesWithText(g).onFirst().performScrollTo().assertIsDisplayed()
        }
        // 首页只显示模型、手机操作、通知和版本等常用状态。
        for (v in listOf("DeepSeek", "可用", "正常", "0.1.0")) {
            scrollTo(v)
            compose.onNodeWithText(v).assertIsDisplayed()
        }
    }

    @Test
    fun homeOmitsStaticEntrySubtitles() {
        compose.setContent {
            SettingsContent(
                status = ready, androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {}, onOpenModels = {},
                onOpenCalls = {}, onOpenMessagingChannels = {}, onOpenProactive = {}, onOpenAppAccess = {},
                onOpenDuringWork = {}, capsuleMode = CapsuleMode.Always, onOpenCapsule = {}, onOpenNotifications = {},
                onOpenBackup = {}, onOpenPersonas = {}, onOpenAdvanced = {},
                versionName = "0.1.0", onOpenAbout = {}, autoArchiveDays = 7, onOpenAutoArchive = {},
            )
        }
        val staticCopy = listOf(
            "模型已配置 · 手机操作可用",
            "模型、服务商与 Token 用量",
            "实时语音 · 运营商电话",
            "在微信里给 Mika 安排任务",
            "读取所选 App 的通知",
            "自主模式、操作节奏、步数上限与声音",
            "用别的 App 时，在屏幕上看任务进展",
            "选择 Mika 和你说话的方式",
            "什么时候弹出、去系统里改",
            "把个人助手设为 Mika 首屏",
            "记忆、技能、操作路线与网站登录",
            "把全部数据导出成一个 ZIP 文件，或从 ZIP 恢复",
            "太久没有新消息的对话自动收进归档",
            "管理常用任务的名称和内容",
            "按应用设置禁用和屏幕分享许可",
            "默认关闭 · 本机可信配置",
            "扩展、网络、运行环境与维护",
        )
        for (text in staticCopy) compose.onAllNodesWithText(text).assertCountEquals(0)
        for (value in listOf("DeepSeek", "可用", "正常", "7 天", "0.1.0")) {
            scrollTo(value)
            compose.onNodeWithText(value).assertIsDisplayed()
        }
    }

    @Test
    fun homeRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        home(opened = opened)
        // 首页:能力、远程、偏好、数据与隐私、系统;定时任务、文件这些打开来做事的在侧栏
        // 技能在「能力」末尾(MCP 服务器后面),记忆是「数据与隐私」第一行;连接电脑在「远程」里接在消息渠道后面
        for (t in listOf("模型", "手机操作", "应用访问", "读取通知", "MCP 服务器", "技能", "消息渠道", "连接电脑", "任务运行", "悬浮胶囊", "语言与外观", "通知", "记忆", "高级", "关于 Mika")) {
            homeRow(t).performClick()
        }
        assertEquals(listOf("models", "phone", "access", "proactive", "mcp", "skills", "messaging", "computer", "work", "capsule", "language", "notifications", "memory", "advanced", "about"), opened)
        // 有等你确认的技能时行尾写条数,记忆写有几条
        compose.onNodeWithText("2 条待确认").assertExists()
        compose.onNodeWithText("12 条").assertExists()
        for (t in listOf("定时任务", "文件", "小应用", "记忆与技能", "常用任务")) compose.onAllNodesWithText(t).assertCountEquals(0)
    }

    /** 高级只留两组:扩展(插件、文件与计算环境)和其他(网络代理、兼容性自检、开发者选项),各行打开原来的子页。 */
    @Test
    fun advancedRowsOpenTheirPages() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AdvancedSettingsContent(
                onBack = {}, proxy = "", onOpenProxy = { opened += "proxy" },
                sandbox = SandboxStatus.Ready(network = false), onOpenSandbox = { opened += "sandbox" },
                onOpenSelfCheck = { opened += "selfcheck" },
                pluginsCount = 0, onOpenPlugins = { opened += "plugins" },
                showDeveloper = true, onOpenDeveloper = { opened += "dev" },
            )
        }
        for (t in listOf("恢复与修复", "环境变量", "网页搜索", "完全退出 Mika", "手机目录")) compose.onAllNodesWithText(t).assertCountEquals(0)
        for (t in listOf("插件", "文件与计算环境", "网络代理", "兼容性自检", "开发者选项")) {
            scrollTo(t)
            compose.onNodeWithText(t).performClick()
        }
        assertEquals(listOf("plugins", "sandbox", "proxy", "selfcheck", "dev"), opened)
    }

    /** 发布版的高级与其他里没有开发者选项。 */
    @Test
    fun developerRowHiddenInRelease() {
        compose.setContent { AdvancedSettingsContent(onBack = {}, showDeveloper = false) }
        compose.onAllNodesWithText("开发者选项").assertCountEquals(0)
    }

    /** 有问题时状态卡变成提示,按钮把问题交给 onProblem。 */
    @Test
    fun statusCardTurnsIntoFixPrompt() {
        val clicked = mutableListOf<Problem>()
        home(
            SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true),
            onProblem = { clicked += it },
        )
        compose.onNodeWithText("无线调试关着").assertIsDisplayed()
        compose.onAllNodesWithText("一切就绪").assertCountEquals(0)
        compose.onNodeWithText("需要处理").assertIsDisplayed()
        compose.awaitOne("去打开").performClick()
        assertEquals(listOf<Problem>(Problem.PhoneHelper(BuiltinShellStatus.WirelessDebuggingOff)), clicked)
    }

    @Test
    fun noModelAndOldSystem() {
        home(SystemStatus(30, BuiltinShellStatus.Running, AccessibilityState.EnabledNotRunning, notificationsAllowed = false), mainModel = null)
        compose.onNodeWithText("手机操作不可用").assertIsDisplayed()
        compose.onNodeWithText("未设置").assertIsDisplayed()
        compose.onNodeWithText("不支持").assertIsDisplayed()
    }

    /** 连接方式页:顶上状态,无线调试一行写配对状态、点了重新配对。 */
    @Test
    fun helperPageShowsStatusAndRepairsFromWirelessRow() {
        var repaired = 0
        compose.setContent {
            HelperScreen(
                SystemStatus(34, BuiltinShellStatus.WirelessDebuggingOff, AccessibilityState.On, notificationsAllowed = true), rootPresent = false, usbCommand = "", onCopyUsbCommand = {},
                onProblem = {}, onRepair = { repaired++ }, onUnpair = {},
                onGrantShizuku = {}, onOpenShizukuGuide = {}, onRefreshShizuku = {}, onOpenRoot = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("helper-status").assertIsDisplayed()
        compose.onAllNodesWithText("无线调试已关").assertCountEquals(1)
        compose.onNodeWithTag("phone-wireless").performScrollTo().performClick()
        assertEquals(1, repaired)
    }

    /** 通知页:总开关允许、一个频道被调低、进度被关时,各行显示状态,点各行交给 onFix。 */
    @Test
    fun notificationsPageShowsChannelsAndOpensThem() {
        val fixes = mutableListOf<Fix>()
        compose.setContent {
            NotificationsScreen(
                ready.copy(attentionImportance = 4, resultImportance = 2, progressImportance = 0), onFix = { fixes += it }, onBack = {},
            )
        }
        compose.onNodeWithTag("notif-allow-switch").assertIsOn()
        compose.onNodeWithText("需要你接管、确认、回答时").assertIsDisplayed()
        compose.onNodeWithText("会弹出").assertIsDisplayed()
        compose.onNodeWithText("只进通知栏").assertIsDisplayed()
        compose.onNodeWithText("已关闭").assertIsDisplayed()
        compose.onNodeWithText(StatusCopy.NOTIF_FOOTER).assertExists()
        compose.onNodeWithText("实时任务通知").assertDoesNotExist()
        compose.onNodeWithText("需要你处理").performClick()
        compose.onNodeWithText("任务结果").performClick()
        compose.onNodeWithText("任务进度").performClick()
        assertEquals(listOf(Fix.OpenAttentionChannel, Fix.OpenResultChannel, Fix.OpenProgressChannel), fixes)
    }

    @Test
    fun notificationsPageOpensLiveUpdatesOnAndroid16() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(sdkInt = 36), onFix = { fixes += it }, onBack = {}) }
        compose.onNodeWithText("实时任务通知").performScrollTo().performClick()
        assertEquals(listOf(Fix.OpenLiveTaskSettings), fixes)
    }

    /** 总开关关着:给「去打开」,三个频道都显示已关闭。 */
    @Test
    fun notificationsPageWhenAppOff() {
        val fixes = mutableListOf<Fix>()
        compose.setContent { NotificationsScreen(ready.copy(notificationsAllowed = false), onFix = { fixes += it }, onBack = {}) }
        // 关着时只留「允许通知」开关:三类通知和免打扰都用不上,不摆出来;点开关去授权
        compose.onNodeWithTag("notif-allow-switch").assertIsOff()
        compose.onAllNodesWithText("需要你处理").assertCountEquals(0)
        compose.onAllNodesWithTag("scheduled-quiet-switch").assertCountEquals(0)
        compose.onNodeWithTag("notif-allow-switch").performClick()
        assertEquals(listOf(Fix.AllowNotifications), fixes)
    }

    @Test
    fun unpairAsksFirst() {
        var unpaired = 0
        compose.setContent {
            HelperScreen(
                ready, rootPresent = false, usbCommand = "", onCopyUsbCommand = {},
                onProblem = {}, onRepair = {}, onUnpair = { unpaired++ },
                onGrantShizuku = {}, onOpenShizukuGuide = {}, onRefreshShizuku = {}, onOpenRoot = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("helper-unpair").performScrollTo().performClick()
        assertEquals(0, unpaired)
        compose.clickInDialog(PhoneSetupCopy.UNPAIR_CONFIRM)
        assertEquals(1, unpaired)
    }

    /** 任务运行页必有的「同时操作手机的任务」一行:不测它的用例给默认的 2 个座位。 */
    private val seats get() = ParallelSetting(2, ParallelCapability.detect(34, lowRam = false, userMax = 2))

    /** 设备不支持同时操作手机时:这一行灰掉,写明原因,不给加减。 */
    @Test
    fun parallelDisabledShowsReason() {
        compose.setContent {
            DuringWorkAdvancedScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(2, ParallelCapability.detect(33, lowRam = false, userMax = 2)),
                onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithText("同时操作手机").assertIsDisplayed()
        compose.onNodeWithText("同时操作手机需要安卓 14 或更新的系统").assertIsDisplayed()
        compose.onNodeWithText("1 个").assertIsDisplayed()
        compose.onNodeWithText("+").assertDoesNotExist()
    }

    @Test
    fun parallelMaxAdjustable() {
        val picked = mutableListOf<Int>()
        var max by mutableStateOf(2)
        compose.setContent {
            DuringWorkAdvancedScreen(
                keepScreenOn = true, onKeepScreenOn = {}, muteTarget = true, onMuteTarget = {},
                parallel = ParallelSetting(max, ParallelCapability.detect(34, lowRam = false, userMax = max)),
                onParallelMax = { max = it; picked += it }, onBack = {},
            )
        }
        compose.onNodeWithText("屏幕保持常亮").assertIsDisplayed()
        compose.onNodeWithText("2 个").assertIsDisplayed()
        compose.onNodeWithText("+").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("3 个").assertIsDisplayed()
        compose.onNodeWithText("−").performClick()
        assertEquals(listOf(3, 2), picked)
    }

    /** 「干活时」两项默认开着,用户可以关:点了开关回调新值。 */
    @Test
    fun duringWorkTogglesCanBeTurnedOff() {
        val changes = mutableListOf<String>()
        compose.setContent {
            DuringWorkAdvancedScreen(
                keepScreenOn = true, onKeepScreenOn = { changes += "screen:$it" },
                muteTarget = true, onMuteTarget = { changes += "mute:$it" },
                parallel = seats, onParallelMax = {}, onBack = {},
            )
        }
        compose.onNodeWithTag("work-keep-screen-on").performClick()
        compose.onNodeWithTag("work-mute-target").performClick()
        assertEquals(listOf("screen:false", "mute:false"), changes)
    }

    /** 干活时 › 操作节奏:快(默认)、标准、像人三选一,点了回调新值。 */
    @Test
    fun operatingPaceIsOneChoiceOfThree() {
        val picked = mutableListOf<OperatingPace>()
        compose.setContent {
            DuringWorkAdvancedScreen(true, {}, true, {}, parallel = seats, onParallelMax = {}, onBack = {}, onOperatingPace = { picked += it })
        }
        // 操作节奏在口袋一组下面,先滚进视口
        compose.onNodeWithText("操作节奏").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("快（默认）").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("标准").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("像人").performScrollTo().performClick()
        compose.onNodeWithText("快（默认）").performScrollTo().performClick()
        assertEquals(listOf(OperatingPace.HUMAN, OperatingPace.FAST), picked)
    }

    /** 首页「悬浮胶囊」一行写着当前的选择。 */
    @Test
    fun capsuleRowShowsCurrentChoice() {
        compose.setContent {
            SettingsContent(status = ready, androidRelease = "14", mainModel = "m", onBack = {}, onProblem = {}, onOpenModels = {}, capsuleMode = CapsuleMode.Always)
        }
        compose.awaitOne("一直显示").assertIsDisplayed()
    }

    /** 悬浮胶囊子页三选一,选了回调新值;关掉后样式设置收起来。 */
    @Test
    fun capsulePageOffersThreeChoices() {
        var mode by mutableStateOf(CapsuleMode.DuringTasks)
        val picked = mutableListOf<CapsuleMode>()
        compose.setContent { CapsuleScreen(mode, onMode = { picked += it; mode = it }, onBack = {}) }
        compose.awaitOne("有任务时显示").assertIsDisplayed()
        compose.onNodeWithText("关闭").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("贴边自动隐藏").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("全屏时隐藏胶囊").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("允许添加到快捷设置").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("几秒没碰后的显示程度", substring = true).assertDoesNotExist()
        compose.onNodeWithText("前台应用铺满屏幕", substring = true).assertDoesNotExist()
        // 脚注在三个选项下面,矮屏或大字号时要滚一下才看得到
        compose.onNodeWithText("胶囊不见了", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("一直显示").performScrollTo().performClick()
        compose.onNodeWithText("关闭").performScrollTo().performClick()
        assertEquals(listOf(CapsuleMode.Always, CapsuleMode.Off), picked)
        // 关着时样式和行为设置都收起来,只留「不用胶囊也能叫出 Mika」
        compose.onNodeWithText("贴边自动隐藏").assertDoesNotExist()
        compose.onNodeWithTag("capsule-idle-opacity").assertDoesNotExist()
        compose.onNodeWithText("不用胶囊也能叫出 Mika").performScrollTo().assertIsDisplayed()
    }

    /** 「全部清除」先问一句;确认后清空,条数变成 0、按钮消失;取消则不动。 */
    @Test
    fun clearRoutesAsksThenEmpties() {
        val route = com.wangzan101.mika.core.learn.replay.Route(
            id = "r", template = "去京东签到", slots = 0, packages = emptyList(), appVersions = emptyMap(), steps = emptyList(), lastUsedMs = 0L,
        )
        var routes by mutableStateOf(List(3) { route.copy(id = "r$it") })
        var cleared = 0
        compose.setContent { RoutesScreen(routes, onClear = { cleared++; routes = emptyList() }, onBack = {}) }
        compose.onNodeWithText("已记住的操作路线").assertIsDisplayed()
        compose.onNodeWithText("3 条", substring = true).assertIsDisplayed()
        compose.onNodeWithText("全部清除").performClick()
        compose.clickInDialog("取消")
        assertEquals(0, cleared)
        compose.onNodeWithText("全部清除").performClick()
        compose.awaitOne("清除全部已记住的操作路线？", inDialog = true).assertIsDisplayed()
        compose.clickInDialog("清除")
        assertEquals(1, cleared)
        compose.onNodeWithText("0 条", substring = true).assertIsDisplayed()
        compose.onNodeWithText("全部清除").assertDoesNotExist()
    }

    /** 停用的路线在列表里看得见、写着停用,可以重新启用;删一条只删这一条,先问一句。 */
    @Test
    fun routesShowDisabledAndAllowDeleteAndRestore() {
        val route = com.wangzan101.mika.core.learn.replay.Route(
            id = "r", template = "去京东签到", slots = 0, packages = emptyList(), appVersions = emptyMap(), steps = emptyList(), lastUsedMs = 0L,
        )
        var routes by mutableStateOf(listOf(route.copy(id = "a", template = "路线甲"), route.copy(id = "b", template = "路线乙", disabled = true)))
        val deleted = mutableListOf<String>()
        val restored = mutableListOf<String>()
        compose.setContent {
            RoutesScreen(routes, onClear = {}, onBack = {},
                onDelete = { r -> deleted += r.id; routes = routes.filterNot { it.id == r.id } },
                onRestore = { r -> restored += r.id; routes = routes.map { if (it.id == r.id) it.copy(disabled = false) else it } })
        }
        compose.onNodeWithText("路线乙").assertIsDisplayed()
        compose.onNodeWithText("多次对不上，已自动停用。重新启用前不会自己照着做。").assertIsDisplayed()
        // 点一条打开操作面板;停用的那条才有「重新启用」
        compose.onNodeWithText("路线乙").performClick()
        compose.awaitOne("重新启用").performClick()
        compose.runOnIdle { assertEquals(listOf("b"), restored) }
        // 面板随手势收起后再点下一条
        compose.waitUntil(5_000) { compose.onAllNodesWithText("删除").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("路线甲").performClick()
        compose.awaitOne("删除").assertIsDisplayed()
        compose.onNodeWithText("重新启用").assertDoesNotExist()
        // 删一条:先问,取消不动;确认后只少这一条
        compose.onNodeWithText("删除").performClick()
        compose.awaitOne("删除这条路线？", inDialog = true).assertIsDisplayed()
        compose.clickInDialog("取消")
        compose.runOnIdle { assertTrue(deleted.isEmpty()) }
        compose.onNodeWithText("路线乙").performClick()
        compose.awaitOne("删除").performClick()
        compose.clickInDialog("删除")
        compose.runOnIdle { assertEquals(listOf("b"), deleted) }
        compose.onNodeWithText("路线乙").assertDoesNotExist()
        compose.onNodeWithText("1 条", substring = true).assertIsDisplayed()
    }

    /** 开发者选项:速度、实验两组开关,点一下打开对应那一项。 */
    @Test
    fun developerOptionsHasTwoGroupsAndToggles() {
        val changed = mutableListOf<SpeedFlags>()
        var flags by mutableStateOf(SpeedFlags.OFF)
        compose.setContent { DeveloperOptionsScreen(flags, onSpeed = { flags = it; changed += it }, onBack = {}) }
        compose.onNodeWithText("速度").assertIsDisplayed()
        for (t in listOf("先读元素，必要时看图", "操作后带回屏幕变化", "有把握时连做几步", "直接打开要去的页面", "简单步骤交给轻量模型")) {
            scrollTo(t)
            compose.onNodeWithText(t).assertIsDisplayed()
        }
        scrollTo("实验")
        compose.onNodeWithText("实验").assertIsDisplayed()
        scrollTo("照着上次的做法做")
        compose.onNodeWithText("照着上次的做法做").performClick()
        assertEquals(listOf(SpeedFlags(replay = true)), changed)
        compose.onAllNodesWithText("不同对话同时进行").assertCountEquals(0)
    }

    /** 「自主模式」在任务运行最前面,默认关;点开关或整行都切换。 */
    @Test
    fun autonomousSwitchComesFirstAndToggles() {
        val toggled = mutableListOf<Boolean>()
        var on by mutableStateOf(false)
        compose.setContent {
            DuringWorkScreen(onBack = {}, autonomous = on, onAutonomous = { toggled += it; on = it })
        }
        compose.onNodeWithText(AutonomyCopy.GROUP).assertIsDisplayed()
        compose.onNodeWithText(AutonomyCopy.TITLE).assertIsDisplayed()
        compose.onNodeWithTag("work-autonomous").assertIsOff().performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOn()
        compose.onNodeWithText(AutonomyCopy.TITLE).performClick()
        compose.onNodeWithTag("work-autonomous").assertIsOff()
        assertEquals(listOf(true, false), toggled)
    }

    /** 「看图定位已验证」挪到开发者选项:有看图模型才出现,点了切换。 */
    @Test
    fun groundingSwitchShowsOnlyWithVisionModel() {
        val toggled = mutableListOf<Boolean>()
        var grounding by mutableStateOf<GroundingSetting?>(null)
        compose.setContent {
            DeveloperOptionsScreen(SpeedFlags.OFF, onSpeed = {}, onBack = {}, grounding = grounding, onGrounding = { toggled += it })
        }
        compose.onNodeWithText(GroundingCopy.TITLE).assertDoesNotExist()
        grounding = GroundingSetting("qwen-vl-max", verified = false)
        scrollTo(GroundingCopy.TITLE)
        compose.onNodeWithText(GroundingCopy.TITLE).performClick()
        assertEquals(listOf(true), toggled)
    }

    private class Calls { var reset = 0; val network = mutableListOf<Boolean>() }

    private fun advanced(status: SandboxStatus, network: Boolean = false, isolationIssue: Boolean = false): Calls {
        val c = Calls()
        compose.setContent {
            Column {
                AdvancedSection(
                    status = status, networkAllowed = network, isolationIssue = isolationIssue,
                    onNetworkChange = { c.network += it }, onReset = { c.reset++ },
                )
            }
        }
        return c
    }

    @Test
    fun unsupportedHidesAdvanced() {
        advanced(SandboxStatus.Unsupported("此设备不支持（需要 arm64）"))
        compose.onAllNodesWithText(SandboxCopy.NETWORK_TITLE).assertCountEquals(0)
        compose.onAllNodesWithText("重置运行环境").assertCountEquals(0)
    }

    @Test
    fun advancedHasNoInstallOrSandboxWording() {
        advanced(SandboxStatus.NotInstalled)
        compose.onNodeWithText(SandboxCopy.NETWORK_TITLE).assertIsDisplayed()
        compose.onNodeWithText("重置运行环境").assertIsDisplayed()
        for (t in listOf("沙箱", "安装沙箱", "软件源", "清空工作区")) compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
    }

    @Test
    fun resetAsksFirst() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithText("重置运行环境").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText(SandboxCopy.RESET_BODY).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, c.reset)
        compose.onNodeWithText("重置运行环境").performClick()
        compose.onNodeWithText("重置").performClick()
        assertEquals(1, c.reset)
    }

    @Test
    fun isolationIssueShown() {
        advanced(SandboxStatus.Ready(network = true), network = true, isolationIssue = true)
        compose.onNodeWithText(SandboxCopy.NETWORK_SUBTITLE).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.ISOLATION_UNAVAILABLE).assertIsDisplayed()
    }

    @Test
    fun networkToggleReportsChange() {
        val c = advanced(SandboxStatus.Ready(network = false))
        compose.onNodeWithTag("sandbox-network").performClick()
        assertTrue(c.network == listOf(true))
    }

    /** 已用空间:每个对话的工作区一行,点了弹出能做的事;有任务在跑的写明不能清、没有清理;清理先确认,确认后才回调。 */
    @Test
    fun usageClearsAWorkspaceOnlyAfterConfirming() {
        val usage = com.wangzan101.mika.cap.sandbox.SandboxUsage(
            runtime = 300L shl 20, skills = 2L shl 20,
            workspaces = listOf(
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-a", "a", "查快递", 5L shl 20, busy = true),
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-b", "b", "整理表格", 1L shl 20, busy = false),
                com.wangzan101.mika.cap.sandbox.WorkspaceUsage("c-gone", null, null, 1024, busy = false),
            ),
        )
        val cleared = mutableListOf<String>()
        var all = 0
        compose.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AdvancedSection(
                    status = SandboxStatus.Ready(network = false), networkAllowed = false, isolationIssue = false,
                    onNetworkChange = {}, onReset = {}, usage = usage,
                    onClearWorkspace = { cleared += it.dirName }, onClearAll = { all++ },
                )
            }
        }
        compose.onNodeWithText(SandboxCopy.USAGE_TITLE).assertExists()
        compose.onNodeWithText("已删除的对话").assertExists()
        compose.onNodeWithText("这个对话有任务在跑，暂时不能清理").assertExists()
        compose.onNodeWithText("查快递").performScrollTo().performClick()
        compose.onAllNodesWithText(SandboxCopy.CLEAR).assertCountEquals(0)
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("整理表格").performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.clearBody(usage.workspaces[1])).assertIsDisplayed()
        assertEquals(emptyList<String>(), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(listOf("c-b"), cleared)
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL).performScrollTo().performClick()
        compose.onNodeWithText(SandboxCopy.CLEAR_ALL_BODY).assertIsDisplayed()
        compose.onNodeWithText(SandboxCopy.CLEAR).performClick()
        assertEquals(1, all)
    }

    /** 连接方式页的 Shizuku:状态一行点了按情况授权或看教程;不再有选启动方式的开关(装好就自动优先用);root 常驻。 */
    @Test
    fun helperPageShizukuRowHasNoTransportSwitches() {
        var statusState by mutableStateOf(
            ready.copy(
                shizuku = ShizukuPlatformState(installed = false, running = false, permissionGranted = false),
                wirelessPaired = false,
            ),
        )
        var grants = 0
        var guides = 0
        var refreshes = 0
        compose.setContent {
            HelperScreen(
                status = statusState, rootPresent = false, usbCommand = "adb shell sh /x", onCopyUsbCommand = {},
                onProblem = {}, onRepair = {}, onUnpair = {},
                onGrantShizuku = { grants++ },
                onOpenShizukuGuide = { guides++ },
                onRefreshShizuku = { refreshes++ },
                onOpenRoot = {}, onBack = {},
            )
        }
        compose.onNodeWithText("连接方式").assertExists()
        compose.onNodeWithText("未安装", substring = true).assertExists()
        compose.onNodeWithTag("phone-shizuku-status").performScrollTo().performClick()
        assertEquals(1, guides)
        compose.onNodeWithTag("helper-start-root").performScrollTo().assertExists()

        statusState = statusState.copy(shizuku = ShizukuPlatformState(installed = true, running = true, permissionGranted = false))
        compose.onAllNodesWithTag("helper-start-prefer").assertCountEquals(0)
        compose.onAllNodesWithTag("helper-start-only").assertCountEquals(0)
        compose.onNodeWithText("运行中 · 待授权", substring = true).assertExists()
        compose.onNodeWithTag("phone-shizuku-status").performScrollTo().performClick()
        assertEquals(1, grants)
        assertTrue(refreshes >= 1)

        compose.onNodeWithTag("helper-start-usb").performScrollTo().performClick()
        compose.onNodeWithText("adb shell sh /x").assertExists()
        compose.onNodeWithText("断开并收回授权").performScrollTo().assertExists()
    }

    /** 手机操作:术语副标题、修复连接的目录说明删掉;系统版本没问题时不占一行。 */
    @Test
    fun phoneOpsOmitsRedundantSubtitles() {
        compose.setContent { PhoneOpsScreen(ready, "14", onProblem = {}, onBack = {}) }
        compose.onAllNodesWithText("读取和操作", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("换了手机设置", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("满足").assertCountEquals(0)
        compose.onAllNodesWithText("安卓 14").assertCountEquals(0)
    }

    /** 手机操作页:顶上一张状态卡,下面连接方式、文件夹、跳过开屏广告;无障碍、手机数据、高级设置、保持在线都不再占行。 */
    @Test
    fun phoneOpsShowsStatusCardConnectionAndFolders() {
        var opened = 0
        var status by mutableStateOf(ready)
        compose.setContent {
            PhoneOpsScreen(
                status, "14", onProblem = { opened += 100 }, onBack = {}, onOpenHelper = { opened++ },
                splashSkip = true, onSplashSkip = {}, folders = listOf("Download"), onOpenFolders = { opened += 10 },
            )
        }
        compose.onNodeWithText("可以操作这台手机").assertIsDisplayed()
        for (gone in listOf("无障碍服务", "手机数据", "高级设置", "保持在线", "替我打开无障碍")) {
            compose.onAllNodesWithText(gone).assertCountEquals(0)
        }
        compose.onAllNodesWithTag("phone-shizuku-status").assertCountEquals(0)
        compose.onNodeWithText("连接方式").performClick()
        compose.onNodeWithTag("phone-folders").performClick()
        compose.onNodeWithText("自动跳过开屏广告").assertExists()
        assertEquals(11, opened)
        // 无障碍没开:状态卡写问题,按钮交给 onProblem
        status = ready.copy(accessibility = AccessibilityState.Off)
        compose.onAllNodesWithText("可以操作这台手机").assertCountEquals(0)
        compose.onNodeWithTag("phone-ops-status").assertIsDisplayed()
    }

    /** 用量和上限:直白开关与费用说明的副标题删掉;4 个上限值仍显示(在行尾)。 */
    @Test
    fun usageLimitsOmitsRedundantSubtitles() {
        compose.setContent {
            UsageLimitsScreen(onBack = {}, stepLimit = null, triggerRunMinutes = null, sandboxBudgetMinutes = 30, tokenBudget = null)
        }
        compose.onAllNodesWithText("按人民币估算", substring = true).assertCountEquals(0)
        // 4 个上限值仍显示:步数/定时/Token 是「不限制」,沙箱是「30 分钟」
        compose.onAllNodesWithText("不限制").assertCountEquals(3)
        compose.onNodeWithText("30 分钟").performScrollTo().assertIsDisplayed()
    }

    /** 任务运行:上限都收进「更多 › 用量和上限」,点那一行进子页;「操作自己的界面 / 改自己的设置」两个开关没有了。 */
    @Test
    fun duringWorkMovesLimitsToASubPageAndDropsSelfSwitches() {
        var opened = 0
        compose.setContent {
            DuringWorkScreen(onBack = {}, onOpenUsageLimits = { opened++ }, onOpenAdvanced = { opened += 10 })
        }
        for (t in listOf("屏幕不熄灭", "不出声", "在小窗里点")) {
            compose.onAllNodesWithText(t, substring = true).assertCountEquals(0)
        }
        compose.onAllNodesWithText("允许 Mika 操作自己的界面").assertCountEquals(0)
        compose.onAllNodesWithText("允许 Mika 改自己的设置").assertCountEquals(0)
        compose.onAllNodesWithText("每个任务的步数上限").assertCountEquals(0)
        // 怎么操作的那些收进了本页的「高级设置」,第一层不再有
        compose.onAllNodesWithText("屏幕保持常亮").assertCountEquals(0)
        compose.onAllNodesWithText("操作节奏").assertCountEquals(0)
        compose.onNodeWithText("步数、时长、Token、文件大小").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("work-usage-limits").performClick()
        compose.onNodeWithTag("work-advanced").performScrollTo().performClick()
        assertEquals(11, opened)
    }

    /** 通知:总开关与免打扰的复述说明删掉,频道触发时机保留。 */
    @Test
    fun notificationsOmitsRedundantSubtitles() {
        compose.setContent { NotificationsScreen(ready, onFix = {}, onBack = {}) }
        compose.onAllNodesWithText("允许 Mika 发通知").assertCountEquals(0)
        compose.onAllNodesWithText("静默显示在通知栏", substring = true).assertCountEquals(0)
        compose.onNodeWithText("需要你接管、确认、回答时").assertIsDisplayed()
    }

    /** 悬浮胶囊:两条滑杆说明删掉,三模式差异说明保留。 */
    @Test
    fun capsuleOmitsSliderDetails() {
        compose.setContent { CapsuleScreen(CapsuleMode.DuringTasks, onMode = {}, onBack = {}) }
        compose.onAllNodesWithText("几秒没碰后", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("整体缩放", substring = true).assertCountEquals(0)
        compose.onNodeWithText("有任务时显示").assertIsDisplayed()
    }

    /** 网页搜索的入口收进了「模型」页,设置首页不再有这一行。 */
    @Test
    fun webSearchRowIsNotOnHome() {
        compose.setContent {
            SettingsContent(status = ready, androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {}, onOpenModels = {})
        }
        compose.onNodeWithText("网页搜索").assertDoesNotExist()
    }

    /** 网页搜索子页:关着只有开关;开了列出服务商。缺必填的密钥时写明、不存,填上就存。 */
    @Test
    fun webSearchPageSavesOnlyWhatIsComplete() {
        val saved = mutableListOf<WebSearchConfig>()
        compose.setContent { WebSearchScreen(WebSearchConfig(), onSave = { saved += it }, onBack = {}) }
        compose.onAllNodesWithText("Jina").assertCountEquals(0)
        compose.onNodeWithTag("web-search-enabled").performClick()
        compose.waitForIdle()
        assertEquals(true, saved.last().enabled)
        compose.onNodeWithTag("web-search-provider-jina").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Jina 需要 API 密钥才能使用。").performScrollTo().assertIsDisplayed()
        assertEquals(WebSearchProvider.You, saved.last().provider)
        compose.onNodeWithTag("web-search-key").performScrollTo().performTextInput("k1")
        compose.waitForIdle()
        assertEquals(WebSearchProvider.Jina, saved.last().provider)
        assertEquals("k1", saved.last().current.apiKey)
    }
}

