package com.wangzan101.mika.cap.phone.setup

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.breadthFirst
import com.wangzan101.mika.cap.phone.a11y.selfAndAncestors
import com.wangzan101.mika.cap.phone.setup.SettingsPageDriver.Step
import com.wangzan101.mika.settings.MikaPause

/** 用户从 Mika 发起配对后，打开无线调试和配对窗口。系统 WLAN 提示由用户确认。 */
internal object WirelessPairingNavigator {
    private const val TIMEOUT_MS = 60_000L
    private const val CHECK_INTERVAL_MS = 400L
    private const val SWITCH_SETTLE_MS = 1_200L
    private const val SCROLL_INTERVAL_MS = 700L
    private const val MAX_SCROLLS = 10
    private const val MAX_ROW_NODES = 24
    private const val MAX_CLICK_ATTEMPTS = 2

    private val developerTitles = setOf("Developer options", "开发者选项", "开发人员选项", "開發人員選項", "開發者選項")
    private val wirelessTitles = setOf("Wireless debugging", "无线调试", "無線偵錯", "無線除錯", "無線調試")
    private val wirelessSwitchTitles = setOf("Enable wireless debugging", "Use wireless debugging", "启用无线调试", "啟用無線偵錯", "啟用無線調試")
    private val pairingTitles = setOf("Pair device with pairing code", "使用配对码配对设备", "输入配对码配对设备", "使用配對碼配對裝置")
    private val switchIds = setOf("android:id/switch_widget", "android:id/checkbox")

    suspend fun openPairing(
        context: Context,
        layout: WirelessSetupLayout,
        onConfirmation: (Boolean) -> Unit,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (MikaPause.get(context).paused()) return false
        val service = ScreenAccessibility.instance.value ?: return false
        val pm = context.packageManager
        val driver = SettingsPageDriver.of(service, pm) ?: return false
        val settings = driver.settings
        // 设置 App 里得有开发者选项这一页。
        SettingsPageDriver.systemPackageFor(pm, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).setPackage(settings)) ?: return false
        val developerLabels = developerTitles + driver.strings("development_settings_title")
        val wirelessLabels = wirelessTitles + driver.strings("enable_adb_wireless", "adb_wireless_settings")
        val switchLabels = wirelessLabels + wirelessSwitchTitles + driver.strings("wireless_debugging_main_switch_title")
        val pairingLabels = pairingTitles + driver.strings("adb_pair_method_code_title")
        var settingsSeen = false
        var wirelessAttempts = 0
        var wirelessSwitchTapped = false
        var switchWindow: Int? = null
        var pairingRowVisible = false
        var pairingAttempts = 0
        var scrolls = 0
        return driver.poll(TIMEOUT_MS, CHECK_INTERVAL_MS) {
            val frame = driver.look()
            if (settingsSeen && frame != null && frame.packageName != settings && !frame.isSystemPrompt) return@poll Step.GiveUp
            if (frame?.packageName == settings) settingsSeen = true
            // 部分厂商把确认框和设置页放进同一窗口。等用户点完再继续找配对入口。
            driver.report(
                onConfirmation,
                frame?.modal == true || frame?.isSystemPrompt == true || settingsSeen && wirelessSwitchTapped && frame?.nodes.isNullOrEmpty(),
            )
            val page = frame?.page
            if (page == null) {
                pairingRowVisible = false
                switchWindow = null
                return@poll Step.Wait(CHECK_INTERVAL_MS)
            }

            val developerPage = page.matchesHeading(developerLabels)
            val wirelessPage = !developerPage && page.matchesHeading(wirelessLabels)
            val enabled = runCatching { DeveloperSettings.wirelessDebugging(context.contentResolver) }.getOrNull()
            val wirelessRow = if (developerPage) page.findRow(wirelessLabels, setOf("$settings:id/toggle_adb_wireless"), ::isSwitch) else null
            val wirelessLabel = if (developerPage) page.findLabel(wirelessLabels) else null
            val listSwitch = layout == WirelessSetupLayout.DeveloperOptionsSwitch && developerPage
            if (!wirelessSwitchTapped && enabled == false) {
                val toggle = when {
                    listSwitch -> findListSwitch(wirelessRow, wirelessLabel, settings, switchLabels)
                    wirelessPage -> findOffSwitch(page.nodes.asSequence(), switchLabels, allowUnlabelled = layout != WirelessSetupLayout.Standard)
                    else -> null
                }
                if (toggle != null) {
                    if (switchWindow != toggle.windowId) {
                        switchWindow = toggle.windowId
                        return@poll Step.Wait(SWITCH_SETTLE_MS)
                    }
                    wirelessSwitchTapped = true
                    val tapped = tapWirelessSwitch(driver, toggle)
                    Log.i("MikaPairing", "automatic wireless debugging switch tap accepted=$tapped")
                    return@poll Step.Wait(CHECK_INTERVAL_MS)
                }
                switchWindow = null
            }

            val pairingRow = if (wirelessPage && enabled == true) {
                page.findRow(pairingLabels, setOf("$settings:id/adb_pair_method_code_pref"), ::isSwitch) ?: page.findLabel(pairingLabels)
            } else {
                null
            }
            // 开关变化期间设置页可能先刷新再弹出 WLAN 确认框。等配对入口稳定后再点。
            if (pairingRow != null && pairingRowVisible) {
                if (driver.click(pairingRow) || driver.tap(pairingRow)) return@poll Step.Done
                if (++pairingAttempts == MAX_CLICK_ATTEMPTS) return@poll Step.GiveUp
            }
            pairingRowVisible = pairingRow != null

            if (wirelessAttempts < MAX_CLICK_ATTEMPTS && developerPage) {
                if (wirelessRow != null || wirelessLabel != null) {
                    if (!listSwitch || enabled == true) {
                        wirelessAttempts++
                        val opened = if (wirelessRow?.hasSeparateSwitch(settings, wirelessLabels) == true) {
                            driver.click(wirelessRow)
                        } else if (layout != WirelessSetupLayout.Standard) {
                            wirelessLabel != null && driver.tap(wirelessLabel)
                        } else false
                        if (opened) wirelessAttempts = MAX_CLICK_ATTEMPTS
                    }
                } else if (scrolls < MAX_SCROLLS) {
                    val scrolled = page.scrollForward()
                    if (scrolled != null) {
                        scrolls++
                        if (!scrolled) scrolls = MAX_SCROLLS
                        return@poll Step.Wait(SCROLL_INTERVAL_MS)
                    }
                }
            }
            Step.Wait(CHECK_INTERVAL_MS)
        }
    }

    private fun findOffSwitch(nodes: Sequence<AccessibilityNodeInfo>, titles: Set<String>, allowUnlabelled: Boolean): AccessibilityNodeInfo? = runCatching {
        val switches = nodes.filter {
            it.isVisibleToUser && it.isEnabled && it.isCheckable && !it.isChecked &&
                (it.className?.endsWith("Switch") == true || it.viewIdResourceName in switchIds)
        }.toList()
        val labelled = switches.filter { it.hasLabel(titles) || it.viewIdResourceName in switchIds }
        if (labelled.isEmpty() && allowUnlabelled) switches.singleOrNull() else labelled.singleOrNull()
    }.getOrNull()

    private fun findListSwitch(
        row: AccessibilityNodeInfo?,
        label: AccessibilityNodeInfo?,
        settings: String,
        titles: Set<String>,
    ): AccessibilityNodeInfo? {
        val own = row?.let { findOffSwitch(it.breadthFirst(MAX_ROW_NODES), titles, allowUnlabelled = true) }
        if (own != null) return own
        val anchor = label ?: return null
        val bounds = Rect().also(anchor::getBoundsInScreen)
        val adjacent = anchor.selfAndAncestors(2).last().breadthFirst(MAX_ROW_NODES).filter {
            it.packageName?.toString() == settings && Rect().also(it::getBoundsInScreen).exactCenterY() in bounds.top.toFloat()..bounds.bottom.toFloat()
        }
        return findOffSwitch(adjacent, titles, allowUnlabelled = false)
    }

    private suspend fun tapWirelessSwitch(driver: SettingsPageDriver, toggle: AccessibilityNodeInfo): Boolean {
        if (driver.focusedWindowId() != toggle.windowId || !toggle.refresh() || toggle.isChecked || !toggle.isEnabled) return false
        val settings = driver.settings
        // OriginOS routes touch through the switch's visible child, even when the row advertises ACTION_CLICK.
        val touchTarget = toggle.breadthFirst(MAX_ROW_NODES).singleOrNull {
            it.packageName?.toString() == settings && it.viewIdResourceName == "$settings:id/switch_btn" &&
                it.isVisibleToUser && it.isEnabled
        }
        if (touchTarget != null) return driver.tap(touchTarget)
        return driver.click(toggle) || driver.tap(toggle)
    }

    // OriginOS exposes the separate Wireless debugging switch as a clickable checkbox container.
    private fun isSwitch(node: AccessibilityNodeInfo): Boolean =
        node.isCheckable || node.className?.endsWith("Switch") == true || node.viewIdResourceName in switchIds

    private fun AccessibilityNodeInfo.hasSeparateSwitch(settings: String, titles: Set<String>): Boolean = runCatching {
        breadthFirst(MAX_ROW_NODES).drop(1).any {
            it.packageName?.toString() == settings && it.isVisibleToUser && isSwitch(it) && it.isClickable &&
                (it.hasLabel(titles) || it.viewIdResourceName in switchIds)
        }
    }.getOrDefault(false)
}
