package com.wangzan101.mika.task.ui

import com.wangzan101.mika.i18n.ClockFormat
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.ui.components.MikaDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wangzan101.mika.core.trigger.CONDITION_COOLDOWN
import com.wangzan101.mika.core.run.PauseFlag
import com.wangzan101.mika.core.trigger.CONDITION_NOT_MET
import com.wangzan101.mika.core.trigger.CONDITION_PLAN_DISABLED
import com.wangzan101.mika.core.trigger.CONDITION_PLAN_EDITED
import com.wangzan101.mika.core.trigger.ConditionNotify
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.TriggerSnapshot
import com.wangzan101.mika.core.trigger.TriggerWindow
import com.wangzan101.mika.core.trigger.TriggerWindowState
import com.wangzan101.mika.core.trigger.canToggle
import com.wangzan101.mika.core.trigger.toCopyPlanDraft
import com.wangzan101.mika.core.trigger.upcoming
import com.wangzan101.mika.task.ExactAlarmGuide
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.SegmentedControl
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.time.Instant
import com.wangzan101.mika.i18n.uiLocale
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.wangzan101.mika.chat.ui.draft
import com.wangzan101.mika.settings.ui.models.refresh

/**
 * 已保存的定时任务:分「进行中」「已停用」两段,每条三行(做什么、什么时候与下次、上次结果),右边开关。
 * 点一行升起操作面板，可查看执行记录。右上角可手动新建；保存后让调度器重新布置系统闹钟。
 */
@Composable
fun PlansScreen(context: Context, onBack: () -> Unit, onOpenConversation: (String) -> Unit) {
    BackHandler(onBack = onBack)
    var snapshot by remember { mutableStateOf(TriggerRuntime.snapshot(context)) }
    var creating by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<TriggerDefinition?>(null) }
    var copying by remember { mutableStateOf<TriggerDefinition?>(null) }
    var deleting by remember { mutableStateOf<TriggerDefinition?>(null) }
    var acting by remember { mutableStateOf<TriggerDefinition?>(null) }
    var viewingHistory by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var segment by rememberSaveable { mutableIntStateOf(0) }
    val deviceAccess = remember(context) {
        (context.applicationContext as? com.wangzan101.mika.MikaApp)?.deviceAccess?.settings
    }
    // 从系统设置回来时重读:刚开了权限,提示就该消失
    var exact by remember { mutableStateOf(TriggerRuntime.canScheduleExactly(context)) }
    LifecycleResumeEffect(Unit) {
        exact = TriggerRuntime.canScheduleExactly(context)
        snapshot = TriggerRuntime.snapshot(context)
        onPauseOrDispose {}
    }
    fun refresh() { snapshot = TriggerRuntime.snapshot(context) }
    // 任务服务在后台写回执行状态。计划到点时重读，之后跟进「执行中」和「结果待确认」的窗口。
    LaunchedEffect(Unit) {
        val runs = PlanRunsInFlight()
        while (true) {
            delay(PLAN_POLL_MS)
            if (runs.check(snapshot, System.currentTimeMillis())) refresh()
        }
    }
    fun act(block: () -> Unit = {}): Boolean =
        runCatching { block(); refresh(); error = null }
            .onFailure { error = it.message ?: tr(R.string.op_failed) }
            .isSuccess

    // 分三段见 [planSection]:有在途窗口的计划即便 enabled 已置 false（一次性计划被认领时）也算运行中。
    val nowMs = System.currentTimeMillis()
    val bySection = snapshot.triggers.sortedBy { it.nextAtMs }.groupBy { planSection(it, snapshot.windows, nowMs) }
    val running = bySection[PlanSection.Running].orEmpty()
    val completed = bySection[PlanSection.Completed].orEmpty()
    val stopped = bySection[PlanSection.Stopped].orEmpty()
    val shown = when (segment) {
        0 -> running
        2 -> completed
        else -> stopped
    }
    // 小应用数据来源的计划标「属于 <名字>」:名字按 miniappId 现查(改名后也对),查不到用 id
    val miniAppNames = remember(snapshot) { miniAppNames(context, snapshot.triggers) }
    val feedTitles = remember(snapshot) { feedPlanTitles(context, snapshot.triggers) }

    SubPage(
        tr(R.string.drawer_plans), onBack,
        right = {
            BarIconButton(MikaIcons.Plus, tr(R.string.plans_add), {
                creating = ConversationStore.shared(context).newConversation()
            })
        },
    ) {
        if (!exact) {
            StateCard(
                MikaIcons.Alarm, ExactAlarmGuide.TITLE, tr(R.string.plans_alarm_body),
                tone = TileTone.Warn,
            ) { MikaButton(tr(R.string.turn_on_go), { act { context.startActivity(TriggerRuntime.exactAlarmSettings(context)) } }, kind = ButtonKind.Primary, size = ButtonSize.Small) }
        }
        // 一个定时任务都没有时,三个「0」的分段没有意义,只留下面的空状态
        if (snapshot.triggers.isNotEmpty()) SegmentedControl(
            listOf(
                tr(R.string.plans_running_n, running.size),
                tr(R.string.plans_stopped_n, stopped.size),
                tr(R.string.plans_completed_n, completed.size),
            ),
            segment, { segment = it },
            tags = listOf("plans-segment-running", "plans-segment-stopped", "plans-segment-completed"),
        )
        error?.let { Text(it, Modifier.padding(top = 8.dp), style = MikaType.Caption, color = MikaTheme.colors.bad) }
        if (shown.isEmpty()) {
            GroupLabel("")
            EmptyNote(
                when {
                    snapshot.triggers.isEmpty() -> tr(R.string.plans_empty)
                    segment == 0 -> tr(R.string.plans_none_running)
                    segment == 2 -> tr(R.string.plans_none_completed)
                    else -> tr(R.string.plans_none_stopped)
                },
            )
        } else {
            GroupLabel(trPlural(R.plurals.settings_count_tasks, shown.size))
            GroupCard(note = tr(R.string.plans_footer)) {
                shown.forEachIndexed { i, plan ->
                    val last = latestPlanWindow(snapshot.windows, plan.id)
                    // 过期的一次性计划不能拨开(见 [canTogglePlan]):用户应改用「复制为新计划」重排时间。
                    val canToggleHere = canTogglePlan(plan, snapshot.windows, nowMs)
                    PlanRow(plan, feedTitles[plan.id] ?: plan.reminderText ?: plan.goal, last, first = i == 0, canToggle = canToggleHere,
                        miniApp = plan.miniappId?.let { miniAppNames[it] ?: it },
                        onClick = { acting = plan }, onToggle = { on -> act { TriggerRuntime.setEnabled(context, plan.id, on) } })
                }
            }
        }
        // 定时任务跑完后退出 Mika(#962):默认关,闹钟照排
        var exitAfter by remember { mutableStateOf(com.wangzan101.mika.settings.FeatureFlags.get(context).exitAfterScheduled()) }
        GroupLabel("")
        GroupCard {
            ListRow(null, tr(R.string.plans_exit_after_title), tr(R.string.plans_exit_after_sub), first = true) {
                MikaSwitch(exitAfter, { on ->
                    com.wangzan101.mika.settings.FeatureFlags.get(context).setExitAfterScheduled(on)
                    exitAfter = on
                })
            }
        }
        // 精确闹钟没开时顶上已有提示卡,这里只列电池和解锁
        if (deviceAccess != null) ScreenOffSetupCard(deviceAccess, showAlarm = false)
    }

    acting?.let { plan ->
        ActionSheet(
            feedTitles[plan.id] ?: plan.reminderText ?: plan.goal,
            listOf(
                SheetAction(tr(R.string.plans_open_chat)) { onOpenConversation(plan.threadId) },
                SheetAction(tr(R.string.plans_run_history)) {
                    if (act()) viewingHistory = plan.id
                },
                SheetAction(tr(R.string.plans_run_now)) {
                    if (act { TriggerRuntime.runNow(context, plan.id) }) {
                        Toast.makeText(context, tr(R.string.plans_started_toast), Toast.LENGTH_SHORT).show()
                    }
                },
                SheetAction(tr(R.string.plans_edit_time)) { editing = plan },
                SheetAction(tr(R.string.plans_copy)) { copying = plan },
                SheetAction(tr(R.string.confirm_delete), destructive = true) { deleting = plan },
            ),
            onDismiss = { acting = null },
        )
    }

    viewingHistory?.let { id ->
        PlanRunHistoryDialog(snapshot, id, onDismiss = { viewingHistory = null })
    }

    creating?.let { threadId ->
        PlanEditorDialog(
            original = null,
            newThreadId = threadId,
            onDismiss = { creating = null },
            onSave = { plan ->
                if (act { TriggerRuntime.schedule(context, plan) }) creating = null
            },
            deviceAccess = deviceAccess,
        )
    }

    copying?.let { plan ->
        val draft = remember(plan.id) { plan.toCopyPlanDraft(System.currentTimeMillis()) }
        PlanEditorDialog(
            original = null,
            newThreadId = plan.threadId,
            onDismiss = { copying = null },
            onSave = { copy ->
                if (act { TriggerRuntime.schedule(context, copy) }) {
                    segment = if (copy.enabled) 0 else 1
                    copying = null
                }
            },
            initialDraft = draft,
            deviceAccess = deviceAccess,
        )
    }

    editing?.let { plan ->
        PlanEditorDialog(
            original = plan,
            newThreadId = plan.threadId,
            onDismiss = { editing = null },
            onSave = { updated ->
                if (act { TriggerRuntime.schedule(context, updated, original = plan) }) editing = null
            },
            deviceAccess = deviceAccess,
        )
    }
    deleting?.let { plan ->
        MikaDialog(onDismissRequest = { deleting = null }, title = { Text(tr(R.string.plans_delete_title)) },
            text = { Text(feedTitles[plan.id] ?: plan.goal) },
            confirmButton = { TextButton(onClick = { act { TriggerRuntime.remove(context, plan.id) }; deleting = null }) {
                Text(tr(R.string.confirm_delete), color = MikaTheme.colors.bad)
            } }, dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr(R.string.cancel)) } })
    }
}

@Composable
private fun PlanRunHistoryDialog(snapshot: TriggerSnapshot, planId: String, onDismiss: () -> Unit) {
    val windows = remember(snapshot, planId) { snapshot.recentWindows(planId, 10) }
    val is24Hour = systemUses24Hour()
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.plans_run_history)) },
        text = {
            if (windows.isEmpty()) {
                Text(tr(R.string.plans_never_run))
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    windows.forEachIndexed { index, window ->
                        ListRow(
                            icon = null,
                            title = formatPlanTime(window.claimedAtMs, is24Hour),
                            subtitle = windowLabel(window),
                            first = index == 0,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tr(R.string.ok_got_it)) } },
    )
}

@Composable
private fun PlanRow(plan: TriggerDefinition, title: String, last: TriggerWindow?, first: Boolean, canToggle: Boolean,
    miniApp: String?, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    val status = when (planRowStatus(plan, last)) {
        PlanRowStatus.Running -> tr(R.string.drawer_running)
        PlanRowStatus.RunningNow -> tr(R.string.plans_running_now)
        PlanRowStatus.Done -> tr(R.string.plans_done)
        PlanRowStatus.Checked -> tr(R.string.plans_checked)
        PlanRowStatus.Failed -> tr(R.string.step_failed)
        PlanRowStatus.ResultPending -> tr(R.string.plans_result_pending)
        PlanRowStatus.Paused -> tr(R.string.chat_paused)
    }
    val repeat = when {
        plan.calendarTime != null -> {
            val days = if (plan.calendarDays.isEmpty()) tr(R.string.plans_every_day) else plan.calendarDays.joinToString(tr(R.string.list_sep)) {
                if (it in 1..7) java.time.DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, uiLocale()) else "?"
            }
            "$days ${plan.calendarClocks().joinToString(tr(R.string.list_sep))} (${plan.calendarZone})"
        }
        plan.intervalMs != null -> trPlural(R.plurals.plans_every_minutes, (plan.intervalMs!! / 60_000).toInt())
        else -> tr(R.string.plans_once)
    }
    val is24Hour = systemUses24Hour()
    val nextMs = upcoming(plan, System.currentTimeMillis(), 1).firstOrNull() ?: plan.nextAtMs
    val when_ = if (plan.enabled) tr(R.string.plans_next, repeat, formatPlanTime(nextMs, is24Hour)) else "$repeat · $status"
    val subtitle = plan.conditionGoal?.let {
        tr(if (plan.notifyWhen == ConditionNotify.EachTimeMet) R.string.plans_condition_each else R.string.plans_condition, it, when_)
    } ?: when_
    val sourceSubtitle = listOfNotNull(planSourceLabel(plan.source), miniApp?.let { tr(R.string.miniapp_plan_belongs, it) }, subtitle)
        .joinToString(" · ")
    val c = MikaTheme.colors
    val detailColor = when {
        last?.state == TriggerWindowState.Delivered -> c.ok
        !plan.enabled && last?.state == TriggerWindowState.Failed -> c.bad
        !plan.enabled && last?.state == TriggerWindowState.Unknown -> c.warn
        else -> c.ink3
    }
    ListRow(
        null, title, sourceSubtitle, first = first,
        detail = last?.let { lastResult(plan, it, is24Hour) } ?: tr(R.string.plans_never_run),
        detailColor = detailColor,
        onClick = onClick,
    ) { MikaSwitch(plan.enabled, onToggle, enabled = canToggle) }
}

/** 计划页的三段:运行中、已停止、已完成。 */
internal enum class PlanSection { Running, Stopped, Completed }

/** 副标题里的状态:运行中、执行中、已完成、已检查、失败、结果待确认、已暂停。 */
internal enum class PlanRowStatus { Running, RunningNow, Done, Checked, Failed, ResultPending, Paused }

/** 这一次已经派出、还没定下来:一次性计划被认领时 enabled 会被置 false,但这不算跑完。 */
private val RUN_IN_FLIGHT = setOf(TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched)

/**
 * 计划归哪一段。最近一次仍在途就算运行中，哪怕 enabled 已是 false（一次性计划到点被认领时就是这样）。
 * 已完成:单次计划(没有间隔、没有日历时间)关着、这次没在跑且时刻已过——跑完送达后调度器会把它删掉;
 * 已停止:其余关着的,包括用户手动暂停、还没到点的单次计划(它还能再打开)。
 */
internal fun planSection(plan: TriggerDefinition, windows: List<TriggerWindow>, nowMs: Long): PlanSection = when {
    plan.enabled || latestPlanWindow(windows, plan.id)?.state in RUN_IN_FLIGHT -> PlanSection.Running
    plan.intervalMs == null && plan.calendarTime == null && plan.nextAtMs <= nowMs -> PlanSection.Completed
    else -> PlanSection.Stopped
}

/** 行状态:开着的写运行中;关着但[last]这一次还在跑写执行中,不能写成已暂停;其余看上次结果。 */
internal fun planRowStatus(plan: TriggerDefinition, last: TriggerWindow?): PlanRowStatus = when {
    plan.enabled -> PlanRowStatus.Running
    last != null && last.state in RUN_IN_FLIGHT -> PlanRowStatus.RunningNow
    last?.state == TriggerWindowState.Delivered -> PlanRowStatus.Done
    last?.state == TriggerWindowState.Skipped -> PlanRowStatus.Checked
    last?.state == TriggerWindowState.Failed -> PlanRowStatus.Failed
    last?.state == TriggerWindowState.Unknown -> PlanRowStatus.ResultPending
    else -> PlanRowStatus.Paused
}

/** 最近窗口的比较:先按认领时间,再按到期时间,和 [TriggerSnapshot.recentWindows] 的排序一致。 */
private val LATEST_WINDOW_ORDER: Comparator<TriggerWindow> =
    compareBy<TriggerWindow> { it.claimedAtMs }.thenBy { it.dueAtMs }

/**
 * 计划最近的一次窗口:优先在途窗口,其余按认领时间、再按到期时间取最新(和 [TriggerSnapshot.recentWindows] 一致)。
 * 在途窗口正常就是最近认领的一次(一次没收尾不会认领新的一次),手动执行结束得早、原时段之后才被认领时也会选它;
 * 但一条比最近记录还早的未收尾记录不能盖住之后才结束的窗口,否则分段、行状态和轮询会互相矛盾。
 * 不能按到期时间选:原时段的到期时间更早,会选到已结束的手动执行窗口。
 */
internal fun latestPlanWindow(windows: List<TriggerWindow>, planId: String): TriggerWindow? {
    val mine = windows.filter { it.triggerId == planId }
    val latest = mine.maxWithOrNull(LATEST_WINDOW_ORDER) ?: return null
    return mine.filter { it.state in RUN_IN_FLIGHT && it.claimedAtMs >= latest.claimedAtMs }
        .maxWithOrNull(LATEST_WINDOW_ORDER) ?: latest
}

/**
 * 开关能不能拨。已停用、一次性(没有间隔和日历时间)且 nextAt 已过的计划一律不能重新打开:
 * 它可能因为手动执行还在「运行中」,或上次失败/跳过留在「已完成」;打开会按过期的 nextAt 重排闹钟而误触发。
 * 其余交给 [canToggle],循环计划和未到点计划保持原行为。
 */
internal fun canTogglePlan(plan: TriggerDefinition, windows: List<TriggerWindow>, nowMs: Long): Boolean =
    if (!plan.enabled && plan.intervalMs == null && plan.calendarTime == null && plan.nextAtMs <= nowMs) false
    else plan.canToggle(windows)

/** 列表里的时间:日期用界面语言的中等格式,钟点跟系统的 12/24 小时制。 */
internal fun formatPlanTime(ms: Long, use24Hour: Boolean): String {
    val zdt = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(uiLocale()).format(zdt)
    return "$date ${ClockFormat.formatTime(zdt.toLocalTime(), use24Hour, uiLocale())}"
}

/** 列表里用到的小应用 id → 名字;没有小应用的计划时不去读登记,读不出来就都用 id。 */
private fun miniAppNames(context: Context, plans: List<TriggerDefinition>): Map<String, String> {
    if (plans.none { it.miniappId != null }) return emptyMap()
    return runCatching { com.wangzan101.mika.miniapp.MiniApps.get(context).store.list().associate { it.id to it.name } }
        .getOrDefault(emptyMap())
}

/**
 * 数据来源排的计划 id → 给人看的标题（数据来源自己的名字，见 [com.wangzan101.mika.core.miniapp.Feeds.planTitle]）；
 * 计划的 goal 是给无人在场的 Run 的，带着固定收尾和小应用 id。没有这类计划时不读清单，读不出来的就不在表里、照旧显示 goal。
 */
private fun feedPlanTitles(context: Context, plans: List<TriggerDefinition>): Map<String, String> {
    val feedPlans = plans.filter { it.miniappId != null && it.miniappFeed != null }
    if (feedPlans.isEmpty()) return emptyMap()
    val store = runCatching { com.wangzan101.mika.miniapp.MiniApps.get(context).store }.getOrNull() ?: return emptyMap()
    val manifests = feedPlans.mapNotNull { it.miniappId }.distinct().associateWith { id -> runCatching { store.manifest(id) }.getOrNull() }
    return feedPlans.mapNotNull { plan ->
        com.wangzan101.mika.core.miniapp.Feeds.planTitle(plan, manifests[plan.miniappId])?.let { plan.id to it }
    }.toMap()
}

/** 计划是谁建的,列表里标出来源好追溯。 */
private fun planSourceLabel(source: TriggerSource): String = when (source) {
    TriggerSource.User -> tr(R.string.plans_source_user)
    TriggerSource.Model -> tr(R.string.plans_source_model)
    TriggerSource.External -> tr(R.string.plans_source_external)
}
/** 上次结果:时间、结果;那次检查记下了值时一起显示(检查失败、结果未知的那一次没有值,不拿更早的充数)。 */
private fun lastResult(plan: TriggerDefinition, w: TriggerWindow, use24Hour: Boolean): String {
    val value = plan.lastValue?.takeIf { w.state in setOf(TriggerWindowState.Skipped, TriggerWindowState.ActionDispatched, TriggerWindowState.Delivered) }
    return if (value != null) tr(R.string.plans_last_value, formatPlanTime(w.dueAtMs, use24Hour), windowLabel(w), value)
    else tr(R.string.plans_last, formatPlanTime(w.dueAtMs, use24Hour), windowLabel(w))
}

private fun windowLabel(w: TriggerWindow): String = when (w.state) {
    TriggerWindowState.Delivered -> tr(R.string.plans_delivered)
    TriggerWindowState.Skipped -> when (w.reason) {
        CONDITION_NOT_MET -> tr(R.string.plans_not_met)
        CONDITION_COOLDOWN -> tr(R.string.plans_cooldown)
        CONDITION_PLAN_EDITED -> tr(R.string.trace_cancelled)
        CONDITION_PLAN_DISABLED -> tr(R.string.trace_cancelled)
        PauseFlag.REASON -> tr(R.string.plans_skipped_paused)
        else -> tr(R.string.plans_unchanged)
    }
    TriggerWindowState.Failed -> failedReason(w)?.let { tr(R.string.plans_failed_reason, it) } ?: tr(R.string.step_failed)
    TriggerWindowState.Unknown -> tr(R.string.plans_result_pending)
    TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched -> tr(R.string.plans_running_now)
}

/** 没成功的那一次记下的原因（设计稿 §17：计划页显示失败原因），压成一行；没记、只有空白或不是失败时为 null，照旧只写「没成功」。 */
internal fun failedReason(w: TriggerWindow): String? =
    w.reason?.takeIf { w.state == TriggerWindowState.Failed }?.trim()?.replace(Regex("\\s*\\n\\s*"), " ")?.ifBlank { null }

/**
 * 已启用计划到点且进入可执行窗口时重读。计划的最近一次（和列表的「上次」同一次）还没有定下来时也接着重读。
 * 只有送达、跳过、失败不会再变（和 `TriggerStore.mark` 一样）。
 * 「结果待确认」有两种：任务服务在结果存下后先停了，判完结局几秒内就改成送达或失败，要接着重读；
 * 派发前进程重启、派发出错记的那种永远定不下来。分不出是哪种，就从页面头一次看到它待确认算起，最多再重读 [pendingMaxMs]，过了当它定下了。
 */
internal class PlanRunsInFlight(private val pendingMaxMs: Long = PENDING_POLL_MAX_MS) {
    private val pendingSince = mutableMapOf<String, Long>()

    fun check(snapshot: TriggerSnapshot, nowMs: Long): Boolean {
        val latest = snapshot.windows.groupBy { it.triggerId }.mapNotNull { (planId, ws) -> latestPlanWindow(ws, planId) }
        val pending = latest.filter { it.state == TriggerWindowState.Unknown }.map { it.key }.toSet()
        pendingSince.keys.retainAll(pending)
        return latest.any { w ->
            when (w.state) {
                in SETTLED -> false
                TriggerWindowState.Unknown -> nowMs - pendingSince.getOrPut(w.key) { nowMs } < pendingMaxMs
                else -> true
            }
        } || snapshot.triggers.any { it.enabled && it.nextAtMs <= nowMs && it.executionAtOrAfter(nowMs) <= nowMs }
    }
}

private val SETTLED = setOf(TriggerWindowState.Delivered, TriggerWindowState.Skipped, TriggerWindowState.Failed)

/** 「结果待确认」最多跟着重读这么久：判结局（可能要再问一次模型）一般远用不了这么久。 */
private const val PENDING_POLL_MAX_MS = 3 * 60_000L

/** 有计划在跑时重读的间隔。 */
private const val PLAN_POLL_MS = 2_000L
