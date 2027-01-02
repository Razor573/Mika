package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.frontdesk.DeskStep
import com.wangzan101.mika.core.frontdesk.DeskTaskPhase
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import dev.chrisbanes.haze.HazeState
import com.wangzan101.mika.ui.components.GlassSurface
import com.wangzan101.mika.ui.components.StepItem
import com.wangzan101.mika.ui.components.StepState as TimelineState
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType


/** 在办的几件按先后排:要你处理的在最前,再是在做的(最近动过的在前),排队的最后。 */
internal fun trayOrder(tasks: List<DeskTaskView>): List<DeskTaskView> =
    tasks.filter { it.inProgress }.sortedWith(
        compareBy<DeskTaskView> {
            when (it.state) {
                DeskTaskPhase.NeedsYou -> 0
                DeskTaskPhase.Running -> 1
                else -> 2
            }
        }.thenByDescending { it.updatedAt },
    )

/** 等用户的时间不显示成仍在执行的计时。 */
internal fun taskClockStart(phase: DeskTaskPhase, startedAt: Long?): Long? =
    startedAt?.takeIf { phase == DeskTaskPhase.Running }

/** 菜单只跟随打开时那次追问。接管、确认和已经答过的问题都走原来的卡片。 */
internal fun DeskTaskView.isPendingQuestion() =
    state == DeskTaskPhase.NeedsYou && need != null && need?.action == null

/**
 * 输入栏上方的一行玻璃提示:前台在办的事的卡片([deskTaskCards])滚出了屏幕时才出现,[hidden] 是这时看不到卡片的那几件。
 * 一件时显示状态、名字、当前步骤和运行用时,几件时显示「N 件在办 · M 件等你」。
 * 点击优先处理待回答的追问,也能回到原卡片。
 */
@Composable
internal fun DeskPill(hidden: List<DeskTaskView>, reduceMotion: Boolean, haze: HazeState?, onOpen: (String) -> Unit) {
    val active = trayOrder(hidden)
    if (active.isEmpty()) return
    val c = MikaTheme.colors
    val head = active.first()
    val waiting = active.count { it.state == DeskTaskPhase.NeedsYou }
    val clockStart = taskClockStart(head.state, head.startedAt).takeIf { active.size == 1 }
    val now = rememberNow(clockStart != null)
    Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
        GlassSurface(Modifier.testTag("desk-pill"), haze, MikaShapes.Pill) {
            Row(
                Modifier.clip(MikaShapes.Pill).clickable(role = Role.Button) { onOpen(head.taskId) }
                    .heightIn(min = 44.dp).padding(start = 14.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusDot(head.state, reduceMotion)
                val questions = active.count { it.isPendingQuestion() }
                if (questions > 1 && head.isPendingQuestion()) {
                    Text(stringResource(R.string.desk_pending_questions) + " · $questions",
                        Modifier.weight(1f, fill = false), style = TrayText, color = c.warn, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else if (active.size > 1) {
                    Text(stringResource(R.string.desk_pill_many, active.size), style = TrayText, fontWeight = FontWeight.Medium, color = c.ink, maxLines = 1)
                    if (waiting > 0) Text(stringResource(R.string.desk_pill_waiting, waiting), style = TrayText, color = c.warn, maxLines = 1)
                } else {
                    Text(
                        head.title, Modifier.weight(1f, fill = false).widthIn(max = 140.dp), style = TrayText, fontWeight = FontWeight.Medium, color = c.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        currentStep(head), Modifier.weight(1f, fill = false).widthIn(max = 150.dp), style = TrayText,
                        color = if (head.state == DeskTaskPhase.NeedsYou) c.warn else c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    clockStart?.let { Text(ChatCopy.clock((now - it).coerceAtLeast(0L)), style = ClockText, color = c.ink3, maxLines = 1) }
                }
                Icon(MikaIcons.Chevron, null, Modifier.size(14.dp), tint = c.ink3)
            }
        }
    }
}

/** 每秒走一下的此刻(有在计时的才走),卡片和提示上的用时跟着它算。 */
@Composable
internal fun rememberNow(ticking: Boolean): Long {
    val now by produceState(System.currentTimeMillis(), ticking) {
        while (ticking) {
            value = System.currentTimeMillis()
            kotlinx.coroutines.delay(1000)
        }
    }
    return now
}

internal val TrayText = MikaType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp)

/** 此刻这一步:任务报的这一句,没有就是记下的最后一步,再没有就是阶段名。 */
@Composable
internal fun currentStep(view: DeskTaskView): String =
    if (view.waitingUnlock) stringResource(R.string.chat_wait_unlock)
    else view.line ?: view.steps.lastOrNull()?.text ?: deskPhaseStyle(view).label

internal fun DeskStep.cardState(last: Boolean, waiting: Boolean): TimelineState = when {
    failed -> TimelineState.Failed
    !last -> TimelineState.Done
    waiting -> TimelineState.Paused
    else -> TimelineState.Current
}

/** 竖线上的一步:左边圆点(下面一截竖线连到下一步),中间这一步的话,右边从开始到这一步的用时。 */
@Composable
internal fun DeskStepRow(step: DeskStep, startedAt: Long?, first: Boolean, last: Boolean, waiting: Boolean) {
    val c = MikaTheme.colors
    val state = step.cardState(last, waiting)
    val ink = when (state) {
        TimelineState.Done -> c.ink2
        TimelineState.Current -> c.ink
        TimelineState.Paused -> c.warn
        TimelineState.Failed -> c.bad
    }
    StepItem(state, first, last, dotY = 12.dp) {
        Row(Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(step.text, Modifier.weight(1f), style = TrayText, color = ink)
            startedAt?.let {
                Text(ChatCopy.clock((step.atMs - it).coerceAtLeast(0L)), style = ClockText.copy(fontSize = 11.5.sp, lineHeight = 18.sp), color = c.ink3)
            }
        }
    }
}

/** 任务卡和输入栏上方提示最前面的状态点:在做时黑点外一圈往外扩散,要你处理时橙点带一圈呼吸,排队时灰点;关了动画时静止。 */
@Composable
internal fun StatusDot(phase: DeskTaskPhase, reduceMotion: Boolean) {
    val c = MikaTheme.colors
    val color = when (phase) {
        DeskTaskPhase.NeedsYou -> c.warnSolid
        DeskTaskPhase.Running -> c.accent
        else -> c.ink3
    }
    val t = if (reduceMotion || phase == DeskTaskPhase.Queued) 0f else {
        val spec = if (phase == DeskTaskPhase.Running) infiniteRepeatable<Float>(tween(1600, easing = LinearEasing))
        else infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse)
        rememberInfiniteTransition(label = "tray-dot").animateFloat(0f, 1f, spec, label = "tray-dot-t").value
    }
    Box(
        Modifier.size(8.dp).drawBehind {
            val r = size.minDimension / 2
            when {
                reduceMotion -> Unit
                phase == DeskTaskPhase.Running -> drawCircle(
                    color.copy(alpha = 0.7f * (1f - t)), radius = (r + 4.dp.toPx()) * (0.5f + 0.9f * t), style = Stroke(2.dp.toPx()),
                )
                phase == DeskTaskPhase.NeedsYou -> drawCircle(color.copy(alpha = 0.25f - 0.2f * t), radius = (r + 4.dp.toPx()) * (1f + 0.3f * t))
            }
        }.background(color, CircleShape),
    )
}
