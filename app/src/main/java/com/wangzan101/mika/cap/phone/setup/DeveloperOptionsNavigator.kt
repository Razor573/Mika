package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.breadthFirst
import com.wangzan101.mika.cap.phone.setup.SettingsPageDriver.Step
import com.wangzan101.mika.settings.MikaPause
import kotlinx.coroutines.delay

/** Continues a phone setup explicitly started by the user in Mika. */
internal object DeveloperOptionsNavigator {
    private const val TIMEOUT_MS = 60_000L
    private const val WINDOW_DELAY_MS = 350L
    private const val TAP_DELAY_MS = 200L
    private const val SCROLL_DELAY_MS = 600L
    private const val MAX_SCROLLS = 6
    /** 翻到底还找不到要点的那一项,再看这么几次就算没成,交回手动,不干等到超时。 */
    private const val MAX_IDLE_CHECKS = 4

    private val aboutTitles = setOf(
        "About phone", "About device", "About tablet", "About emulated device",
        "关于手机", "关于本机", "关于设备", "关于平板电脑", "關於手機", "關於裝置",
    )
    private val developerTitles = setOf("Developer options", "开发者选项", "开发人员选项", "開發人員選項", "開發者選項")
    private val usbDebuggingTitles = setOf("USB debugging", "USB 调试", "USB 偵錯", "USB 除錯", "USB 調試")

    /** Package-pin the given intent to the system Settings app. Keep the wizard's manual fallback when resolution fails. */
    fun trustedSettingsIntent(context: Context, intent: Intent): Intent? {
        val pm = context.packageManager
        val settings = SettingsPageDriver.settingsPackage(pm) ?: return null
        val pinned = Intent(intent).setPackage(settings)
        return pinned.takeIf { SettingsPageDriver.systemPackageFor(pm, it, PackageManager.MATCH_DEFAULT_ONLY) == settings }
    }

    /** Turn on the USB debugging switch and wait for the user to confirm any Android dialog. */
    suspend fun enableUsbDebugging(context: Context, service: ScreenAccessibility, onConfirmation: (Boolean) -> Unit): Boolean {
        val driver = SettingsPageDriver.of(service, context.packageManager) ?: return false
        val titles = developerTitles + driver.strings("development_settings_title")
        val switchLabels = usbDebuggingTitles + driver.strings("enable_adb")
        var tapped = false
        var scrolls = 0
        return onSettingsPages(driver, context.packageName, onConfirmation = onConfirmation) { page ->
            if (!page.matchesHeading(titles)) return@onSettingsPages Step.Wait(WINDOW_DELAY_MS)
            val enabled = runCatching { DeveloperSettings.usbDebugging(context.contentResolver) }.getOrNull()
                ?: return@onSettingsPages Step.Wait(WINDOW_DELAY_MS)
            if (enabled) return@onSettingsPages Step.Done
            if (!tapped) {
                val toggle = page.findOffSwitch(switchLabels, exactLabel = true)
                if (toggle != null) {
                    tapped = true
                    activate(toggle, driver)
                } else if (scrolls < MAX_SCROLLS && page.scrollForward() == true) {
                    scrolls++
                    delay(SCROLL_DELAY_MS)
                }
            }
            Step.Wait(WINDOW_DELAY_MS)
        }
    }

    fun hasForegroundSettings(service: ScreenAccessibility): Boolean {
        if (MikaPause.get(service).paused() || ScreenAccessibility.instance.value !== service) return false
        val driver = SettingsPageDriver.of(service) ?: return false
        return driver.look()?.page != null
    }

    /** 配对成功回调可能先于系统弹窗收起，等设置页恢复焦点再返回 Mika。 */
    suspend fun awaitSettingsAfterPairing(service: ScreenAccessibility): Boolean {
        val driver = SettingsPageDriver.of(service) ?: return false
        return onSettingsPages(driver, service.packageName, timeoutMs = 2_000L, alreadyInSettings = true) { Step.Done }
    }

    /** Called after opening the system Settings page specified by [profile]. */
    suspend fun enable(
        context: Context,
        profile: DeveloperOptionsProfile,
        onConfirmation: (Boolean) -> Unit,
    ): Boolean {
        val service = ScreenAccessibility.instance.value ?: return false
        val driver = SettingsPageDriver.of(service, context.packageManager) ?: return false
        val settings = driver.settings
        val aboutLabels = aboutTitles + driver.strings("about_settings", "my_device_info", "device_info_settings")
        val developerLabels = developerTitles + driver.strings("development_settings_title")
        val targetLabels = profile.targetLabels + driver.strings(*profile.targetResourceNames.toTypedArray())
        val targetIds = profile.targetResourceNames.mapTo(mutableSetOf()) { "$settings:id/$it" }
        if (MikaPause.get(context).paused()) return false
        val resolver = context.contentResolver
        val mayScrollOn = if (profile.start == DeveloperOptionsStart.DeveloperOptions) developerLabels else aboutLabels
        var onIntermediatePage = false
        var openedIntermediate = false
        var targetActions = 0
        var scrolls = 0
        var idleChecks = 0

        return onSettingsPages(driver, context.packageName, onConfirmation = onConfirmation) { page ->
            val enabled = runCatching { DeveloperSettings.developerOptions(resolver) }.getOrNull()
                ?: return@onSettingsPages Step.GiveUp
            if (enabled) return@onSettingsPages Step.Done
            if (openedIntermediate && !onIntermediatePage && page.matchesHeading(profile.intermediateLabels)) {
                onIntermediatePage = true
                scrolls = 0
            }

            val inExpectedPage = page.matchesHeading(if (onIntermediatePage) profile.intermediateLabels else mayScrollOn)
            if (!inExpectedPage || (openedIntermediate && !onIntermediatePage)) return@onSettingsPages Step.Wait(WINDOW_DELAY_MS)

            if (profile.intermediateLabels.isNotEmpty() && !onIntermediatePage) {
                val entry = page.findRow(profile.intermediateLabels, emptySet(), bareLabel = true)
                if (entry != null) {
                    openedIntermediate = true
                    return@onSettingsPages if (activate(entry, driver)) Step.Wait(WINDOW_DELAY_MS) else Step.GiveUp
                }
            } else {
                val maxActions = if (profile.action == DeveloperOptionsAction.TapVersion) profile.maxVersionTaps else 1
                if (targetActions < maxActions) {
                    val target = when (profile.action) {
                        DeveloperOptionsAction.TapVersion -> page.findRow(targetLabels, targetIds, bareLabel = true)
                        DeveloperOptionsAction.EnableSwitch -> page.findOffSwitch(targetLabels)
                    }
                    if (target != null) {
                        targetActions++
                        return@onSettingsPages if (activate(target, driver)) Step.Wait(TAP_DELAY_MS) else Step.GiveUp
                    }
                }
            }

            // Once tapping has started, a missing node might be a credential or confirmation screen.
            // Wait for the actual setting instead of interacting with that screen.
            if (targetActions == 0 && scrolls < MAX_SCROLLS && page.scrollForward() == true) {
                scrolls++
                Step.Wait(SCROLL_DELAY_MS)
            } else if (targetActions == 0 && ++idleChecks >= MAX_IDLE_CHECKS) {
                Step.GiveUp
            } else {
                Step.Wait(WINDOW_DELAY_MS)
            }
        }
    }

    /**
     * 每轮看一眼前台,停在设置页上就交给 [step]。用户切去了别的 App 算没成(刚发起、设置还没出来时 Mika 自己在前台不算);
     * 系统确认框、输锁屏密码的页出现时只等着,并经 [onConfirmation] 请用户自己点。
     */
    private suspend fun onSettingsPages(
        driver: SettingsPageDriver,
        mika: String,
        timeoutMs: Long = TIMEOUT_MS,
        alreadyInSettings: Boolean = false,
        onConfirmation: (Boolean) -> Unit = {},
        step: suspend (SettingsPage) -> Step,
    ): Boolean {
        val settings = driver.settings
        var settingsSeen = alreadyInSettings
        return driver.poll(timeoutMs, WINDOW_DELAY_MS) {
            val frame = driver.look()
            if (frame != null && frame.packageName != settings && !frame.isSystemPrompt && (settingsSeen || frame.packageName != mika)) {
                return@poll Step.GiveUp
            }
            settingsSeen = settingsSeen || frame?.packageName == settings
            val page = frame?.page
            driver.report(onConfirmation, frame?.isSystemPrompt == true || frame?.packageName == settings && page == null)
            if (page == null) Step.Wait(WINDOW_DELAY_MS) else step(page)
        }
    }

    /** Some stock Settings layouts expose the label but omit ACTION_CLICK on the row. */
    private suspend fun activate(node: AccessibilityNodeInfo, driver: SettingsPageDriver): Boolean =
        node.isClickable && driver.click(node) || driver.tap(node)

    private fun SettingsPage.findOffSwitch(labels: Set<String>, exactLabel: Boolean = false): AccessibilityNodeInfo? = runCatching {
        val switches = nodes.filter { it.clickableIn(pkg) && it.isCheckable && !it.isChecked && it.className?.endsWith("Switch") == true }
        switches.filter { node ->
            val relatedLabel = node.parent?.breadthFirst(12)?.any { label ->
                label.packageName?.toString() == pkg && label.isVisibleToUser && !label.isCheckable && label.hasLabel(labels)
            } == true
            node.hasLabel(labels) || relatedLabel || !exactLabel && labels.any { node.contentDescription?.contains(it, ignoreCase = true) == true }
        }.singleOrNull()
    }.getOrNull()
}
