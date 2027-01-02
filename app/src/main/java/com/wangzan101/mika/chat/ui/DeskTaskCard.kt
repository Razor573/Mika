package com.wangzan101.mika.chat.ui

import com.wangzan101.mika.task.ui.labelRes
import com.wangzan101.mika.core.agent.TaskTodo
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.frontdesk.DeskStep
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import com.wangzan101.mika.core.frontdesk.deskLine
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

/** 卡片展开时最多列出最近这么多步,更早的收成一行「前面还有 N 步」,全程看「查看过程」。 */
private const val CARD_STEPS_SHOWN = 6

/**
 * 前台派出的每件事在发起它那一轮下面一张卡片(行 key 见 [deskCardKey]),画法见 [TaskCard]、[TaskDoneRow]。
 * 卡片按 [DeskTaskView] 画:步骤是任务实际做过的事(见 [deskActionSteps]),要你处理时问题和按钮在卡里([DeskNeedCard] 内嵌)。
 */
internal fun LazyListScope.deskTaskCards(
    cards: List<DeskTaskView>, highlightKey: String?, reduceMotion: Boolean, vm: ChatViewModel, onDetail: (String) -> Unit,
) {
    cards.forEach { view ->
        val key = deskCardKey(view.taskId)
        item(key) {
            JumpHighlight(highlightKey == key, reduceMotion) {
                if (view.inProgress) DeskTaskCard(view, key, reduceMotion, vm, onDetail)
                else TaskDoneRow(view.title, view.state, key, { onDetail(view.taskId) }, doubtful = view.doubtful)
            }
        }
    }
}

@Composable
private fun DeskTaskCard(view: DeskTaskView, key: String, reduceMotion: Boolean, vm: ChatViewModel, onDetail: (String) -> Unit) {
    val style = deskPhaseStyle(view)
    val needsYou = view.state == DeskTaskPhase.NeedsYou && view.need != null
    // 第二行只写此刻:要你处理写在等你做什么,排队写排第几,在做写最近做的那件事,还没做事写「正在准备」。
    // 不退回原话(上面的气泡就是它)。等手机座位时点这一句跳到占着手机的那个对话
    val line = when (view.state) {
        DeskTaskPhase.NeedsYou -> view.line ?: style.label
        DeskTaskPhase.Queued -> style.label
        else -> view.line
    }
    TaskCard(
        key, view.taskId, view.title, view.state, line, view.jumpTo?.let { to -> { vm.openConversation(to) } }, view.startedAt, view.actions,
        reduceMotion, todos = view.todos, onStop = { vm.cancelDeskTask(view.taskId) }, onDetail = { onDetail(view.taskId) },
        selected = LocalQuestionActions.current?.selected == view.questionKey,
        label = style.label,
        need = if (needsYou) ({ DeskNeedCard(view, needCardKey(view.taskId), { vm.answerDeskTask(view.taskId, it) }, { vm.cancelDeskTask(view.taskId) }, vm) }) else null,
    )
}

/**
 * 一件在办的任务的卡片(前台派出的、没经前台直接开跑的都是它):在做、排队时是状态点、名字、此刻这一句和用时,
 * 有步骤时点卡头展开最近几步。[line] 为 null 时写最近做的那一步,还没做事写「正在准备」;[onLine] 给了时这一句点得动。
 * 只有要你处理时带颜色:橙点、橙描边、橙字,[need] 是卡里内嵌的问题和按钮。底下「停止」「查看过程」;[onDetail] 为 null 时不给「查看过程」。
 */
@Composable
internal fun TaskCard(
    key: String, stateKey: String, title: String, phase: DeskTaskPhase, line: String?, onLine: (() -> Unit)?,
    startedAt: Long?, steps: List<DeskStep>, reduceMotion: Boolean,
    onStop: () -> Unit, onDetail: (() -> Unit)?, need: (@Composable () -> Unit)?, selected: Boolean = false,
    passive: Boolean = false, label: String? = null, todos: List<TaskTodo>,
) {
    val c = MikaTheme.colors
    val waiting = phase == DeskTaskPhase.NeedsYou
    val expandable = todos.isNotEmpty() || steps.isNotEmpty()
    // 首次收到待办时展示进度；只有过程步骤时默认收起。
    var expanded by rememberSaveable(stateKey, todos.isNotEmpty()) { mutableStateOf(todos.isNotEmpty()) }
    val clockStart = taskClockStart(phase, startedAt)
    val now = rememberNow(clockStart != null)
    val style = if (passive) DeskPhaseStyle(stringResource(R.string.chat_paused), c.ink2, c.fill, c.ink3)
        else deskPhaseStyle(phase)
    val edge = when {
        selected -> c.accent
        need != null && !passive -> c.warnSolid.copy(alpha = 0.58f)
        else -> c.ink.copy(alpha = 0.13f)
    }
    val shape = MikaShapes.Card
    Column(
        Modifier.fillMaxWidth().padding(bottom = ReplyGap).testTag(key)
            .background(c.surface, shape)
            .border(if (selected) 2.dp else 1.dp, edge, shape)
            .clip(shape),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(
                    enabled = expandable,
                    role = Role.Button,
                    onClickLabel = stringResource(if (expanded) R.string.desk_tray_collapse else R.string.desk_tray_expand),
                ) { expanded = !expanded }
                .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, Modifier.weight(1f), style = MikaType.BodyStrong, color = c.ink,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(
                        Modifier.widthIn(max = 134.dp).background(if (selected) c.accentSoft else style.bg, MikaShapes.Chip)
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusDot(when {
                            selected -> DeskTaskPhase.Running
                            passive -> DeskTaskPhase.Queued
                            else -> phase
                        }, reduceMotion)
                        Text(label ?: style.label, style = MikaType.Caption, color = if (waiting && !passive && !selected) c.warn else c.ink)
                    }
                }
                val current = line?.takeIf { it.isNotBlank() } ?: steps.lastOrNull()?.text ?: stringResource(R.string.desk_card_preparing)
                if (need == null && current != (label ?: style.label) && current != title) Text(
                    current, Modifier.then(onLine?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier),
                    style = MikaType.Body, color = if (waiting) c.warn else c.ink2, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (expandable || clockStart != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (todos.isNotEmpty()) {
                            Text("${todos.count { it.done }}/${todos.size}", style = TrayText, color = c.ink2)
                        }
                        if (steps.isNotEmpty()) {
                            Text(pluralStringResource(R.plurals.timeline_total_steps, steps.size, steps.size), style = TrayText, color = c.ink2)
                        }
                        if (expandable) {
                            Icon(MikaIcons.Chevron, null, Modifier.size(15.dp).rotate(if (expanded) -90f else 90f), tint = c.ink2)
                        }
                        clockStart?.let { Text(ChatCopy.clock((now - it).coerceAtLeast(0L)), style = ClockText, color = c.ink2, maxLines = 1) }
                    }
                }
            }
        }
        if (need != null) {
            Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
                CompositionLocalProvider(LocalNeedInline provides true) { need() }
            }
        }
        if (expanded && todos.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp)) {
                for (todo in todos) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(todo.status.labelRes()), style = TrayText,
                            color = if (todo.status == TaskTodo.Status.InProgress) c.accent else c.ink2)
                        Text(todo.text, style = TrayText, color = if (todo.done) c.ink3 else c.ink)
                    }
                }
            }
        }
        if (expanded && steps.isNotEmpty()) {
            val earlier = (steps.size - CARD_STEPS_SHOWN).coerceAtLeast(0)
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 6.dp)) {
                if (earlier > 0) {
                    Text(
                        stringResource(R.string.desk_card_earlier, earlier), Modifier.padding(start = 18.dp, bottom = 2.dp),
                        style = MikaType.Hint, color = c.ink3,
                    )
                }
                val shown = steps.takeLast(CARD_STEPS_SHOWN)
                shown.forEachIndexed { i, step ->
                    DeskStepRow(step, startedAt, first = i == 0, last = i == shown.lastIndex, waiting = waiting)
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.hair)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                stringResource(if (phase == DeskTaskPhase.Queued) R.string.desk_cancel_queue else R.string.desk_need_stop),
                Modifier.clip(MikaShapes.Pill).clickable(role = Role.Button, onClick = onStop).padding(vertical = 13.dp),
                style = TrayText, fontWeight = FontWeight.Medium, color = c.ink2,
            )
            if (onDetail != null) Text(
                stringResource(R.string.desk_card_detail),
                Modifier.clip(MikaShapes.Pill).clickable(role = Role.Button, onClick = onDetail).padding(vertical = 13.dp),
                style = TrayText, fontWeight = FontWeight.Medium, color = c.ink2,
            )
        }
    }
}

/** 办完的一件收成灰色一行:✓/✕ 名字 · 结局,右边「查看过程」;步数、用时在过程页里看,长名字也不会把结局挤掉。 */
@Composable
internal fun TaskDoneRow(title: String, phase: DeskTaskPhase, key: String, onDetail: (() -> Unit)?, doubtful: Boolean = false) {
    val c = MikaTheme.colors
    val style = if (doubtful) DeskPhaseStyle(stringResource(R.string.plans_result_pending), c.warn, c.warnSoft, c.warn)
        else deskPhaseStyle(phase)
    val ok = phase == DeskTaskPhase.Done && !doubtful
    Row(
        Modifier.fillMaxWidth().padding(start = 2.dp, bottom = ReplyGap - 4.dp).testTag(key)
            .clip(MikaShapes.Chip).then(onDetail?.let { Modifier.clickable(role = Role.Button, onClick = it) } ?: Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(22.dp).background(style.bg, CircleShape), contentAlignment = Alignment.Center) {
            val icon = when {
                ok -> MikaIcons.Check
                doubtful || phase == DeskTaskPhase.Failed -> MikaIcons.Exclaim
                else -> MikaIcons.Stop
            }
            Icon(icon, null, Modifier.size(13.dp), tint = style.fg)
        }
        // 名字太长时只截名字,「· 结局」总在
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false), style = TrayText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(" · ${style.label}", style = TrayText, color = style.fg, maxLines = 1)
        }
        if (onDetail != null) Text(stringResource(R.string.desk_card_detail), style = TrayText, color = c.ink2, maxLines = 1)
    }
}

/**
 * 任务实际做过的事列成卡片上的几步:用聊天页一问一答同一套说法([ChatReduce.rows],也是运行过程页的工具说法),
 * 每步带这一步开始的时间。没做过事为空。
 */
internal fun deskActionSteps(
    activities: List<RunEvent.Activity>, toolLabel: (String) -> String, appLabel: (String) -> String,
): List<DeskStep> {
    if (activities.isEmpty()) return emptyList()
    val startedAt = activities.groupBy { it.step }.mapValues { (_, list) -> list.first().atMs }
    val ex = Exchange("", emptyList(), ExchangeStatus.Working, live = true, activities = activities)
    // ToolLabels 不认识的工具会原样返回内部名字。
    val rows = ChatReduce.rows(ex, { name -> toolLabel(name).takeUnless { it == name } ?: tr(R.string.confirm_other) }, appLabel)
    return rows.mapNotNull { row ->
        val failed = row.subtitle.isNotBlank()
        val text = if (failed) "${row.title} · ${row.subtitle}" else row.title
        deskLine(text)?.let { DeskStep(it, startedAt[row.step] ?: 0L, failed, row.step) }
    }
}
