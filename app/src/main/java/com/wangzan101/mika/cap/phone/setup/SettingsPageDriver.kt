package com.wangzan101.mika.cap.phone.setup

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Rect
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.breadthFirst
import com.wangzan101.mika.cap.phone.a11y.injectClick
import com.wangzan101.mika.cap.phone.a11y.selfAndAncestors
import com.wangzan101.mika.device.SystemPackages
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 在系统设置里替用户点东西的共用部分:认设置 App、取它当前语言的原文、读前台这一页、找某一行、点、往下翻、按间隔一轮轮看。
 * 各个导航器([DeveloperOptionsNavigator]、[WirelessPairingNavigator])只写自己的步骤:这一页该点哪一项、点完等什么。
 * 读无障碍树是跨进程调用,[poll] 把整轮放在后台线程上;落点手势由 [ScreenAccessibility.taps] 自己回主线程发。
 */
internal class SettingsPageDriver(private val service: ScreenAccessibility, pm: PackageManager, val settings: String) {
    private val resources: Resources? by lazy { runCatching { pm.getResourcesForApplication(settings) }.getOrNull() }

    /** 设置 App 里这些资源名在当前系统语言下的原文;厂商删改了资源名就没有,调用方另有内置的常见译名。 */
    @SuppressLint("DiscouragedApi")
    fun strings(vararg names: String): List<String> = names.mapNotNull { name ->
        val resources = resources ?: return@mapNotNull null
        runCatching {
            val id = resources.getIdentifier(name, "string", settings)
            if (id == 0) null else resources.getString(id).trim().takeIf(String::isNotEmpty)
        }.getOrNull()
    }

    /** 主屏上有焦点的 App 窗口;最上面那个不是 App 窗口(通知栏、输入法)时没有。 */
    private fun focusedWindow(): AccessibilityWindowInfo? = runCatching {
        val window = service.windowsOn(Display.DEFAULT_DISPLAY)
            .filter { it.isActive || it.isFocused }
            .maxByOrNull { it.layer } ?: return@runCatching null
        window.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.isFocused }
    }.getOrNull()

    fun focusedWindowId(): Int? = focusedWindow()?.id

    /** 此刻的前台;读不到窗口或包名时为 null。 */
    fun look(): SettingsFrame? = runCatching {
        val window = focusedWindow() ?: return@runCatching null
        val root = window.root ?: return@runCatching null
        val pkg = root.packageName?.toString() ?: return@runCatching null
        val nodes = if (pkg != settings) emptyList() else runCatching {
            root.breadthFirst(MAX_NODES).filter { it.packageName?.toString() == settings && it.isVisibleToUser }.toList()
        }.getOrDefault(emptyList())
        SettingsFrame(settings, pkg, window.id, window.title?.toString(), root, nodes)
    }.getOrNull()

    /**
     * 先等 [intervalMs],然后一轮轮跑 [step] 直到它说完成或放弃;超过 [timeoutMs] 或无障碍服务换了、断了算没成。
     * 每轮之间等多久由 [step] 定([Step.Wait])。
     */
    suspend fun poll(timeoutMs: Long, intervalMs: Long, step: suspend () -> Step): Boolean = withContext(Dispatchers.Default) {
        val pause = MikaPause.get(service)
        withTimeoutOrNull(timeoutMs) {
            delay(intervalMs)
            while (!pause.paused() && ScreenAccessibility.instance.value === service) {
                when (val next = step()) {
                    Step.Done -> return@withTimeoutOrNull true
                    Step.GiveUp -> return@withTimeoutOrNull false
                    is Step.Wait -> delay(next.ms)
                }
            }
            false
        } ?: false
    }

    /** 告诉引导页现在是不是在等用户自己点系统的确认;回调改的是界面状态,回主线程调。 */
    suspend fun report(onConfirmation: (Boolean) -> Unit, waiting: Boolean) =
        withContext(Dispatchers.Main.immediate) { onConfirmation(waiting) }

    /** 按节点点。 */
    fun click(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.injectClick(Display.DEFAULT_DISPLAY) }.getOrDefault(false)

    /**
     * 按坐标点 [node] 露在窗口里的那一块(有的设置页给了文字却不给行 ACTION_CLICK)。
     * 点之前重新看一眼:还是同一个窗口、还是设置页、没被弹窗盖住、节点还在还可用,否则不点。
     */
    suspend fun tap(node: AccessibilityNodeInfo): Boolean {
        val bounds = runCatching {
            val frame = look() ?: return false
            if (frame.windowId != node.windowId || frame.page == null || !node.refresh() || !node.isVisibleToUser || !node.isEnabled) return false
            val rootBounds = Rect().also(frame.root::getBoundsInScreen)
            Rect().also(node::getBoundsInScreen).takeIf { it.intersect(rootBounds) && it.width() >= 2 && it.height() >= 2 }
        }.getOrNull() ?: return false
        return service.taps(Display.DEFAULT_DISPLAY, bounds.exactCenterX(), bounds.exactCenterY(), count = 1, holdMs = 50, gapMs = 0)
    }

    sealed interface Step {
        data object Done : Step
        data object GiveUp : Step
        class Wait(val ms: Long) : Step
    }

    companion object {
        private const val MAX_NODES = 400

        /** 系统弹确认框(允许调试、WLAN 提示)时前台所在的包。 */
        val systemPromptPackages = setOf("android", SystemPackages.SYSTEM_UI)

        fun of(service: ScreenAccessibility, pm: PackageManager = service.packageManager): SettingsPageDriver? =
            settingsPackage(pm)?.let { SettingsPageDriver(service, pm, it) }

        /** 系统自带的设置 App;只认系统应用,免得别的 App 接了设置意图被当成设置。 */
        fun settingsPackage(pm: PackageManager): String? =
            systemPackageFor(pm, Intent(Settings.ACTION_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY)

        /** [intent] 由哪个系统应用接;没有系统应用接时为 null。 */
        fun systemPackageFor(pm: PackageManager, intent: Intent, flags: Int = 0): String? = runCatching {
            pm.resolveActivity(intent, PackageManager.MATCH_SYSTEM_ONLY or flags)?.activityInfo?.packageName
        }.getOrNull()
    }
}

/** 确认框的按钮和标题、输锁屏密码的页:出现时停手,等用户自己点完、输完。 */
private val modalIds = setOf("alertTitle", "button1", "button2", "password_entry", "pinEntry", "lockPattern", "lockPatternView", "lock_password")

/** 一轮看到的前台窗口:[nodes] 是设置 App 里看得见的节点,前台不是设置时为空。 */
internal class SettingsFrame(
    private val settings: String,
    val packageName: String,
    val windowId: Int,
    val title: String?,
    val root: AccessibilityNodeInfo,
    val nodes: List<AccessibilityNodeInfo>,
) {
    val isSystemPrompt: Boolean get() = packageName in SettingsPageDriver.systemPromptPackages

    /** 设置页和确认框在同一个窗口里(部分厂商这么放),或者是输锁屏密码的页。 */
    val modal: Boolean = nodes.any { it.isPassword || it.viewIdResourceName?.substringAfterLast('/') in modalIds }

    /** 可以去找、去点的设置页;前台不是设置、没读到内容、或被确认框盖着时没有。 */
    val page: SettingsPage? = if (nodes.isEmpty() || modal) null else SettingsPage(settings, title, nodes)
}

/** 设置里能操作的一页。 */
internal class SettingsPage(val pkg: String, val title: String?, val nodes: List<AccessibilityNodeInfo>) {
    /** 这一页是不是 [labels] 里的某一页:窗口标题对上,或者页里有一处不能点的同名文字(页眉)。 */
    fun matchesHeading(labels: Set<String>): Boolean = runCatching {
        title.isLabel(labels) || nodes.any { node ->
            node.hasLabel(labels) && node.selfAndAncestors(3).none { it.isClickable || it.isCheckable }
        }
    }.getOrDefault(false)

    /**
     * 文字是 [labels] 之一或资源名在 [ids] 里的那一行:取它往上三层内第一个能点的;一页里对上两行就不认。
     * [isToggle] 说哪些节点算开关(开关不当成行);[bareLabel] 为真时,行不给点击动作就退回文字本身,由调用方按坐标点。
     */
    fun findRow(
        labels: Set<String>,
        ids: Set<String>,
        isToggle: (AccessibilityNodeInfo) -> Boolean = { it.isCheckable },
        bareLabel: Boolean = false,
    ): AccessibilityNodeInfo? = runCatching {
        nodes.asSequence()
            .filter { it.isEnabled && !isToggle(it) && (it.hasLabel(labels) || it.viewIdResourceName in ids) }
            .mapNotNull { node ->
                node.selfAndAncestors(3).firstOrNull { it.clickableIn(pkg) && !isToggle(it) }
                    ?: node.takeIf { bareLabel && it.className == "android.widget.TextView" && it.hasLabel(labels) }
            }
            .distinct().take(2).toList().singleOrNull()
    }.getOrNull()

    /** 页里唯一一处写着 [labels] 的文字。 */
    fun findLabel(labels: Set<String>): AccessibilityNodeInfo? =
        nodes.singleOrNull { it.className == "android.widget.TextView" && it.isEnabled && it.hasLabel(labels) }

    /** 把列表往下翻一屏:翻了为 true,列表不肯翻为 false,这一页没有能往下翻的列表为 null。 */
    fun scrollForward(): Boolean? = runCatching {
        nodes.firstOrNull { node ->
            node.isEnabled && node.isScrollable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
        }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }.getOrNull()
}

internal fun AccessibilityNodeInfo.clickableIn(pkg: String): Boolean =
    packageName?.toString() == pkg && isVisibleToUser && isEnabled && isClickable

/** 节点的文字或朗读说明就是 [labels] 之一(去掉首尾空白,不分大小写)。 */
internal fun AccessibilityNodeInfo.hasLabel(labels: Set<String>): Boolean = text.isLabel(labels) || contentDescription.isLabel(labels)

internal fun CharSequence?.isLabel(labels: Set<String>): Boolean = this != null && labels.any { it.equals(trim().toString(), ignoreCase = true) }
