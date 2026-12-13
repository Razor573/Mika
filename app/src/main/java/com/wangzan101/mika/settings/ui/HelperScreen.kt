package com.wangzan101.mika.settings.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 设置 › 手机操作 › 连接方式(内置助手):连没连上、怎么连的都在这一页,从上往下按「平时用 → 特殊情况 → 很少用」排。
 * - 顶上状态:就绪写经哪条路连着;不就绪写原因,给和设置首页同一个修复按钮。
 * - 启动方式:无线调试一行写配对状态,点了重新配对。
 * - 其他启动方式:USB、Shizuku、root 三行常驻,右边写各自在这台手机上的状态。
 * 标题和右边的状态已经说清楚的,不再写副标题和脚注。
 *   Shizuku 不用选:装好并授权就优先用,用不了退回无线调试([ShellTransport.Auto])。root 没有时灰字说明,有时点了去 高级 › root。
 * - 「断开并收回授权」很少用:删掉配对、收回保持在线那几项授权,放最底下,先确认。
 */
@Composable
fun HelperScreen(
    status: SystemStatus,
    rootPresent: Boolean,
    usbCommand: String,
    onCopyUsbCommand: () -> Unit,
    onProblem: (Problem) -> Unit,
    onRepair: () -> Unit,
    onUnpair: () -> Unit,
    onGrantShizuku: () -> Unit,
    onOpenShizukuGuide: () -> Unit,
    onRefreshShizuku: () -> Unit,
    onOpenRoot: () -> Unit,
    onBack: () -> Unit,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onRefreshShizuku() }
    var usbOpen by rememberSaveable { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val helper = status.builtinShell
    PageScaffold(stringResource(R.string.phone_connection), onBack) {
        if (helper == BuiltinShellStatus.Running) {
            val via = helperChannel(status)
            StateCard(
                MikaIcons.Check, PhoneSetupCopy.statusValue(helper).first,
                via?.let { stringResource(R.string.phone_helper_via, it) }, TileTone.Ok, Modifier.testTag("helper-status"),
            )
        } else {
            // 不就绪:和设置首页顶上同一套说法和修复按钮
            val problem = Problem.PhoneHelper(helper)
            val copy = StatusCopy.banner(problem)
            StateCard(
                MikaIcons.Exclaim, copy.title, copy.detail,
                if (helper == BuiltinShellStatus.Paused || helper == BuiltinShellStatus.Connecting) TileTone.Neutral else TileTone.Bad,
                Modifier.testTag("helper-status"),
            ) {
                MikaButton(copy.link, { onProblem(problem) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            }
        }

        val paired = status.wirelessPaired ?: (helper != BuiltinShellStatus.NotPaired)
        GroupLabel(stringResource(R.string.phone_helper_group_wireless))
        GroupCard {
            // 点了就是重新配对:配对状态和重新配对是同一件事,不分两行
            ListRow(
                MikaIcons.Globe, stringResource(R.string.phone_transport_wireless), first = true, onClick = onRepair,
                modifier = Modifier.testTag("phone-wireless"),
            ) {
                RowValue(
                    when {
                        helper == BuiltinShellStatus.WirelessDebuggingOff -> stringResource(R.string.phone_wireless_off)
                        paired -> stringResource(R.string.phone_wireless_paired)
                        else -> stringResource(R.string.phone_wireless_not_paired)
                    },
                    // 助手经别的路(USB、Shizuku、root)连着时,没配对无线调试不算问题
                    if (paired || helper == BuiltinShellStatus.Running) ValueTone.Plain else ValueTone.Bad,
                )
                RowChevron()
            }
        }

        val shizuku = status.shizuku
        val installed = shizuku.installed || shizuku.running
        GroupLabel(stringResource(R.string.phone_helper_group_other))
        GroupCard {
            ListRow(
                MikaIcons.Desktop, stringResource(R.string.phone_start_usb), first = true,
                onClick = { usbOpen = !usbOpen }, modifier = Modifier.testTag("helper-start-usb"),
            ) { RowChevron() }
            if (usbOpen) {
                Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    UsbStartCard(status.helperRestart, usbCommand, onCopyUsbCommand)
                }
            }
            // Shizuku 在跑却没就绪(多半是没授权),才算出了问题
            val bad = !shizuku.ready && shizuku.running
            ListRow(
                MikaIcons.Shield, stringResource(R.string.phone_shizuku_group),
                tone = if (shizuku.ready) TileTone.Ok else if (bad) TileTone.Bad else TileTone.Neutral,
                // 要授权就授权、装了就打开它、没装就看教程
                onClick = if (installed) onGrantShizuku else onOpenShizukuGuide,
                modifier = Modifier.testTag("phone-shizuku-status").focusHighlightTarget(SettingsFocusKey.SHIZUKU),
            ) {
                RowValue(
                    stringResource(
                        when {
                            !installed -> R.string.phone_shizuku_not_installed
                            !shizuku.running -> R.string.phone_shizuku_not_running
                            !shizuku.permissionGranted -> R.string.phone_shizuku_perm_needed
                            else -> R.string.phone_shizuku_ready
                        }
                    ),
                    when {
                        shizuku.ready -> ValueTone.Ok
                        bad -> ValueTone.Bad
                        else -> ValueTone.Plain
                    },
                )
                RowChevron()
            }
            // root 常驻:没有的手机也看得到有这条路
            ListRow(
                MikaIcons.Key, PhoneSetupCopy.ROOT_GROUP,
                onClick = if (rootPresent) onOpenRoot else null, modifier = Modifier.testTag("helper-start-root"),
            ) {
                if (rootPresent) {
                    RowValue(PhoneSetupCopy.ROOT_AVAILABLE)
                    RowChevron()
                } else {
                    RowValue(stringResource(R.string.phone_root_none))
                }
            }
        }

        // 很少用、会断开:单独放最底下,点了先确认
        GroupCard(Modifier.padding(top = 20.dp, bottom = 12.dp)) {
            ListRow(
                null, stringResource(R.string.phone_unpair_wireless), first = true,
                titleColor = if (paired) MikaTheme.colors.bad else MikaTheme.colors.ink3,
                onClick = if (paired) ({ confirmUnpair = true }) else null,
                modifier = Modifier.testTag("helper-unpair"),
            )
        }
    }
    if (confirmUnpair) {
        MikaDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = {
                TextButton({ confirmUnpair = false; onUnpair() }) { Text(PhoneSetupCopy.UNPAIR_CONFIRM, color = MikaTheme.colors.bad) }
            },
            dismissButton = { TextButton({ confirmUnpair = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
