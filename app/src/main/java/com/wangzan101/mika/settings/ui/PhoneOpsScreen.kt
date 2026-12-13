package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.ui.components.MikaSwitch
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.padding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.wangzan101.mika.core.device.shell.HelperRestart
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.memory.ui.Link

/**
 * 设置 › 手机操作:用户要管的只有三件事——能不能操作这台手机(不能就修好)、Mika 能读哪些文件夹、要不要替你跳过开屏广告。
 * - 顶上一张状态卡:无障碍、内置助手、系统版本合在一起说,就绪写经哪条路连着;有问题写哪里坏了,给和设置首页同一个修复按钮。
 * - 「连接方式」([HelperScreen]):启动方式和断开,出问题时才要进去。
 * 保持在线那几项(替我打开无障碍、不受省电限制、重启后自动恢复、自动打开无线调试)一直开着,不给开关;
 * 手机数据的权限连上后自动补齐,也不占一行。
 */
@Composable
fun PhoneOpsScreen(
    status: SystemStatus,
    androidRelease: String,
    onProblem: (Problem) -> Unit,
    onBack: () -> Unit,
    /** 连接方式页:状态、无线调试、其他启动方式、断开都在那页。 */
    onOpenHelper: () -> Unit = {},
    onRefreshShizuku: () -> Unit = {},
    /** 「自动跳过开屏广告」:你自己打开 App 时 Mika 经无障碍替你点跳过;为空时不显示。 */
    splashSkip: Boolean = true,
    onSplashSkip: ((Boolean) -> Unit)? = null,
    /** Mika 能读的文件夹(名字);为空时不显示这一行。 */
    folders: List<String>? = null,
    onOpenFolders: () -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onRefreshShizuku() }
    val check = Prerequisites.check(status, hasMainModel = true)
    PageScaffold(stringResource(R.string.settings_phone_ops), onBack, scrollState = scrollState) {
        val modern = status.sdkInt >= Prerequisites.MIN_SDK
        PhoneOpsStatusCard(status, check.problems, onProblem)
        GroupCard(Modifier.padding(top = 8.dp)) {
            // 安卓 12 以下手机操作不可用(状态卡已说明),不列连接方式
            if (modern) {
                val helper = status.builtinShell
                val (hText, hTone) = PhoneSetupCopy.statusValue(helper)
                val via = if (helper == BuiltinShellStatus.Running) helperChannel(status) else null
                ListRow(
                    MikaIcons.Link, stringResource(R.string.phone_connection),
                    if (helper is BuiltinShellStatus.Failed) PhoneSetupCopy.failure(helper.reason).title else via,
                    first = true,
                    tone = if (hTone == ValueTone.Bad) TileTone.Bad else TileTone.Neutral,
                    onClick = onOpenHelper,
                    modifier = Modifier.testTag("phone-helper"),
                ) {
                    RowValue(hText, hTone)
                    RowChevron()
                }
            }
            folders?.let { names ->
                ListRow(
                    MikaIcons.Folder, stringResource(R.string.device_dirs_entry),
                    names.joinToString(stringResource(R.string.phone_data_list_separator)).ifEmpty { null },
                    first = !modern,
                    onClick = onOpenFolders, modifier = Modifier.testTag("phone-folders"),
                ) { RowChevron() }
            }
        }
        if (modern) {
            onSplashSkip?.let { change ->
                GroupLabel(stringResource(R.string.phone_ops_group_during))
                GroupCard {
                    val label = stringResource(R.string.settings_splash_skip)
                    ListRow(
                        MikaIcons.TouchControl, label, stringResource(R.string.settings_splash_skip_sub), first = true,
                        onClick = { change(!splashSkip) },
                        modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SPLASH_SKIP),
                    ) {
                        MikaSwitch(splashSkip, change, Modifier.semantics { contentDescription = label })
                    }
                }
            }
        }
    }
}

/**
 * 手机操作页顶上的状态卡:先说挡住操作手机的问题(系统太旧、内置助手、无障碍),再说只是提醒的(切 App 可能抢焦点);
 * 都没有就写「可以操作这台手机」和经哪条路连着。说法和修复按钮与设置首页顶上同一套([StatusCopy.banner])。
 */
@Composable
private fun PhoneOpsStatusCard(status: SystemStatus, problems: List<Problem>, onProblem: (Problem) -> Unit) {
    val problem = problems.firstOrNull { it is Problem.SystemTooOld || it is Problem.PhoneHelper || it is Problem.Accessibility }
        ?: problems.firstOrNull { it == Problem.FocusMayLeak }
    if (problem == null) {
        val via = if (status.builtinShell == BuiltinShellStatus.Running) helperChannel(status) else null
        StateCard(
            MikaIcons.Check, stringResource(R.string.phone_ops_ready),
            via?.let { stringResource(R.string.phone_helper_via, it) }, TileTone.Ok, Modifier.testTag("phone-ops-status"),
        )
        return
    }
    val copy = StatusCopy.banner(problem)
    val calm = problem == Problem.FocusMayLeak ||
        (problem as? Problem.PhoneHelper)?.status.let { it == BuiltinShellStatus.Paused || it == BuiltinShellStatus.Connecting }
    StateCard(
        MikaIcons.Exclaim, copy.title, copy.detail, if (calm) TileTone.Neutral else TileTone.Bad,
        Modifier.testTag("phone-ops-status"),
    ) {
        MikaButton(copy.link, { onProblem(problem) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
    }
}

/** 内置助手此刻经哪条路连着(手机操作页和连接方式页共用):Shizuku 就绪就走它,否则看它是怎么起的;说不准就不写。 */
@Composable
internal fun helperChannel(status: SystemStatus): String? = when {
    status.shizuku.ready -> stringResource(R.string.phone_transport_shizuku)
    status.helperRestart == HelperRestart.Wireless -> stringResource(R.string.phone_transport_wireless)
    status.helperRestart == HelperRestart.UsbCommand || status.helperRestart == HelperRestart.LocalPort -> stringResource(R.string.phone_via_usb)
    else -> null
}
