package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.R
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.wangzan101.mika.settings.DeviceAccessSettings
import com.wangzan101.mika.ui.components.MikaSwitch
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.device.ui.DeviceAccessSection

/**
 * 设置 › 任务运行:只放要用户拿主意的——自主模式(默认关)、放在口袋里、锁屏时([deviceAccess] 非空时挂这一组,
 * 与「连接电脑」的远程开关互不影响,凭据编辑区共用)、进「用量和上限」子页的一行;
 * 怎么操作的那些(亮屏、静音、动画、节奏等)在最下面的「高级设置」里,见 [DuringWorkAdvancedScreen]。
 * [scrollState] 由切页的一方给进来,从子页回来才停在原来的位置。
 */
@Composable
fun DuringWorkScreen(
    onBack: () -> Unit,
    pocketGuard: Boolean = false, onPocketGuard: (Boolean) -> Unit = {},
    pocketCompletionLock: Boolean = false, onPocketCompletionLock: (Boolean) -> Unit = {},
    autonomous: Boolean = false, onAutonomous: (Boolean) -> Unit = {},
    onOpenUsageLimits: () -> Unit = {},
    onOpenAdvanced: () -> Unit = {},
    deviceAccess: DeviceAccessSettings? = null,
    scrollState: ScrollState = rememberScrollState(),
) {
    val context = LocalContext.current
    PageScaffold(stringResource(R.string.settings_during_work), onBack, scrollState = scrollState) {
        GroupLabel(AutonomyCopy.GROUP)
        GroupCard {
            ListRow(
                MikaIcons.Route, AutonomyCopy.TITLE, AutonomyCopy.SUBTITLE, first = true,
                onClick = { onAutonomous(!autonomous) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.AUTONOMOUS),
            ) {
                MikaSwitch(autonomous, onAutonomous, Modifier.testTag("work-autonomous"))
            }
        }
        // 放在口袋里:防误触和做完锁屏都靠距离、光线传感器
        GroupLabel(stringResource(R.string.settings_work_group_pocket))
        GroupCard {
            val pocketAvailable = remember { com.wangzan101.mika.pocket.PocketGuardManager.sensorsAvailable(context) }
            ListRow(
                MikaIcons.Shield, stringResource(R.string.pocket_guard_title),
                stringResource(if (pocketAvailable) R.string.pocket_guard_summary else R.string.pocket_guard_unavailable),
                first = true,
                onClick = { if (pocketAvailable || pocketGuard) onPocketGuard(!pocketGuard) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.POCKET_GUARD),
            ) {
                MikaSwitch(pocketGuard, onPocketGuard, Modifier.testTag("work-pocket-guard"), enabled = pocketAvailable || pocketGuard)
            }
            ListRow(
                MikaIcons.Lock, stringResource(R.string.pocket_completion_lock_title),
                stringResource(if (pocketAvailable) R.string.pocket_completion_lock_summary else R.string.pocket_guard_unavailable),
                onClick = { if (pocketAvailable || pocketCompletionLock) onPocketCompletionLock(!pocketCompletionLock) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.POCKET_COMPLETION_LOCK),
            ) {
                MikaSwitch(pocketCompletionLock, onPocketCompletionLock, Modifier.testTag("work-pocket-completion-lock"), enabled = pocketAvailable || pocketCompletionLock)
            }
        }
        // 锁屏时:运行本机任务的独立开关 + 共用的锁屏凭据编辑区(脚注说清与远程开关互不影响)
        deviceAccess?.let { DeviceAccessSection(it, localTasks = true) }
        GroupLabel(stringResource(R.string.settings_work_group_more))
        GroupCard {
            ListRow(
                MikaIcons.Chart, stringResource(R.string.settings_usage_limits),
                subtitle = stringResource(R.string.settings_usage_limits_sub), first = true,
                onClick = onOpenUsageLimits,
                modifier = Modifier.testTag("work-usage-limits"),
            ) { RowChevron() }
        }
        GroupCard {
            ListRow(
                MikaIcons.More, stringResource(R.string.models_advanced),
                subtitle = stringResource(R.string.settings_work_advanced_sub), first = true,
                onClick = onOpenAdvanced,
                modifier = Modifier.testTag("work-advanced"),
            ) { RowChevron() }
        }
    }
}

/**
 * 设置 › 任务运行 › 高级设置:不改也能正常用的那些。「操作时」放屏幕常亮、静音、关动画、小画面直接操作、
 * 同时操作手机的任务数([parallel] 是手机座位);下面是操作节奏:快(默认) / 标准 / 像人,选了下一个任务起生效;
 * 最后是外部脚本建定时的开关。
 */
@Composable
fun DuringWorkAdvancedScreen(
    keepScreenOn: Boolean, onKeepScreenOn: (Boolean) -> Unit,
    muteTarget: Boolean, onMuteTarget: (Boolean) -> Unit,
    parallel: ParallelSetting, onParallelMax: (Int) -> Unit, onBack: () -> Unit,
    animationsOff: Boolean = false, onAnimationsOff: (Boolean) -> Unit = {},
    operatingPace: OperatingPace = OperatingPace.DEFAULT, onOperatingPace: (OperatingPace) -> Unit = {},
    onOpenAppPace: () -> Unit = {},
    pipOperate: Boolean = true, onPipOperate: (Boolean) -> Unit = {},
    externalSchedule: Boolean = false, onExternalSchedule: (Boolean) -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
) {
    PageScaffold(stringResource(R.string.models_advanced), onBack, scrollState = scrollState) {
        GroupLabel(stringResource(R.string.settings_work_group_operating))
        GroupCard {
            ListRow(
                MikaIcons.Sun, stringResource(R.string.settings_keep_on), first = true,
                onClick = { onKeepScreenOn(!keepScreenOn) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.KEEP_SCREEN_ON),
            ) {
                MikaSwitch(keepScreenOn, onKeepScreenOn, Modifier.testTag("work-keep-screen-on"))
            }
            ListRow(
                MikaIcons.Mute, stringResource(R.string.settings_mute),
                onClick = { onMuteTarget(!muteTarget) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.MUTE_TARGET),
            ) {
                MikaSwitch(muteTarget, onMuteTarget, Modifier.testTag("work-mute-target"))
            }
            ListRow(
                MikaIcons.Spark, stringResource(R.string.settings_animations_off),
                stringResource(R.string.settings_animations_off_summary),
                onClick = { onAnimationsOff(!animationsOff) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.ANIMATIONS_OFF),
            ) {
                MikaSwitch(animationsOff, onAnimationsOff, Modifier.testTag("work-animations-off"))
            }
            // 在对话里的小窗直接操作虚拟屏(点/滑/返回);默认开
            ListRow(
                MikaIcons.TouchControl, stringResource(R.string.settings_pip_operate),
                stringResource(R.string.settings_pip_operate_sub),
                onClick = { onPipOperate(!pipOperate) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.PIP_OPERATE),
            ) {
                MikaSwitch(pipOperate, onPipOperate, Modifier.testTag("work-pip-operate"))
            }
            ParallelRow(parallel, onParallelMax, Modifier.focusHighlightTarget(SettingsFocusKey.PARALLEL_TASKS))
        }
        GroupLabel(stringResource(R.string.settings_pace))
        GroupCard {
            Column(Modifier.fillMaxWidth().focusHighlightTarget(SettingsFocusKey.OPERATING_PACE)) {
                OperatingPace.entries.forEachIndexed { i, p ->
                    RadioRow(paceLabel(p), selected = p == operatingPace, onClick = { onOperatingPace(p) }, subtitle = paceDetail(p), first = i == 0)
                }
            }
            // 按应用覆盖:单个 App 单独设快慢,没设的跟着上面选的全局档
            ListRow(
                null, stringResource(R.string.settings_pace_per_app), stringResource(R.string.settings_pace_per_app_sub),
                onClick = onOpenAppPace,
            ) { RowChevron() }
        }
        GroupLabel(stringResource(R.string.settings_advanced_other))
        GroupCard {
            // 允许外部脚本经广播建定时任务;默认关,开着时仍受每分钟限流并标记来源
            ListRow(
                MikaIcons.Code, stringResource(R.string.settings_external_schedule),
                stringResource(R.string.settings_external_schedule_sub), first = true,
                onClick = { onExternalSchedule(!externalSchedule) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.EXTERNAL_SCHEDULE),
            ) {
                MikaSwitch(externalSchedule, onExternalSchedule, Modifier.testTag("work-external-schedule"))
            }
        }
        FooterNote(stringResource(R.string.models_advanced_note))
    }
}

@Composable
private fun paceLabel(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast
        OperatingPace.STANDARD -> R.string.settings_pace_standard
        OperatingPace.HUMAN -> R.string.settings_pace_human
    },
)

@Composable
private fun paceDetail(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast_detail
        OperatingPace.STANDARD -> R.string.settings_pace_standard_detail
        OperatingPace.HUMAN -> R.string.settings_pace_human_detail
    },
)

/** 同时进行几个任务:设备不支持时灰掉、写明原因,上限固定为 1。 */
@Composable
private fun ParallelRow(p: ParallelSetting, onMax: (Int) -> Unit, modifier: Modifier = Modifier) {
    val supported = p.limit.reason == null
    ListRow(
        MikaIcons.Phone, stringResource(R.string.settings_parallel), p.limit.reason,
        titleColor = if (supported) MikaTheme.colors.ink else MikaTheme.colors.ink3,
        modifier = modifier,
    ) {
        if (!supported) {
            RowValue(trPlural(R.plurals.settings_count_tasks, 1))
            return@ListRow
        }
        StepButton("−", enabled = p.max > 1, tag = "work-parallel-minus") { onMax(p.max - 1) }
        Text(
            trPlural(R.plurals.settings_count_tasks, p.max), Modifier.padding(horizontal = 4.dp),
            style = MikaType.Value, color = MikaTheme.colors.ink,
        )
        StepButton("+", enabled = p.max < 3, tag = "work-parallel-plus") { onMax(p.max + 1) }
    }
}

/** 加减一格的灰底圆按钮;到头时图形变淡。 */
@Composable
private fun StepButton(sign: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val c = MikaTheme.colors
    Box(
        Modifier.size(28.dp).clip(CircleShape).background(c.neutralSoft)
            .clickable(enabled = enabled, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(sign, style = MikaType.Title, color = if (enabled) c.ink else c.ink3)
    }
}

// ---------- 悬浮胶囊 ----------
