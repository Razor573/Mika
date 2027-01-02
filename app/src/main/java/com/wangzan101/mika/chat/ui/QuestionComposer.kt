package com.wangzan101.mika.chat.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.frontdesk.DeskNeed
import com.wangzan101.mika.core.frontdesk.DeskQuestion
import com.wangzan101.mika.core.frontdesk.DeskTaskView
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 回答可能包含验证码。只在当前会话页面内暂存，绝不混入普通消息、引用、附件或可恢复草稿。 */
internal data class QuestionKey(val taskId: String, val question: DeskQuestion?, val need: DeskNeed?, val fallbackTime: Long?)
internal val DeskTaskView.questionKey get() = QuestionKey(taskId, question, need, updatedAt.takeIf { question == null })

internal class QuestionDrafts {
    var target by mutableStateOf<DeskTaskView?>(null)
    private val drafts = mutableStateMapOf<QuestionKey, String>()
    private val pending = mutableStateMapOf<QuestionKey, Boolean>()

    fun text(view: DeskTaskView) = drafts[view.questionKey].orEmpty()
    fun edit(view: DeskTaskView, value: String) { drafts[view.questionKey] = value }

    fun begin(view: DeskTaskView): Boolean {
        if (!view.isPendingQuestion() || pending.containsKey(view.questionKey)) return false
        pending[view.questionKey] = true
        return true
    }

    fun finish(view: DeskTaskView, accepted: Boolean) {
        pending.remove(view.questionKey)
        if (accepted) {
            drafts.remove(view.questionKey)
            if (target?.questionKey == view.questionKey) target = null
        }
    }

    fun prune(questions: List<DeskTaskView>) {
        val live = questions.mapTo(mutableSetOf()) { it.questionKey }
        drafts.keys.toList().filterNot { it in live || it == target?.questionKey }.forEach { drafts.remove(it) }
    }
}

internal class QuestionActions(
    val select: (DeskTaskView) -> Unit,
    val answer: (DeskTaskView, String) -> Unit,
    val focus: () -> Unit,
    val selected: QuestionKey?,
)

internal val LocalQuestionActions = compositionLocalOf<QuestionActions?> { null }

@Composable
internal fun questionActions(vm: ChatViewModel, id: String?, drafts: QuestionDrafts, focus: () -> Unit): QuestionActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return QuestionActions(
        select = { drafts.target = it; focus() },
        answer = { view, words ->
            if (id != null && words.isNotBlank() && drafts.begin(view)) {
                scope.launch {
                    val accepted = try {
                        vm.desking?.answerQuestion(id, view, words.trim()) == true
                    } catch (cancelled: CancellationException) {
                        drafts.finish(view, false)
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    drafts.finish(view, accepted)
                    if (!accepted && vm.ui.value.conversationId == id) {
                        Toast.makeText(context, R.string.desk_question_closed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        },
        focus = focus,
        selected = drafts.target?.questionKey,
    )
}

@Composable
internal fun AnswerTarget(
    label: String, stale: Boolean, onSwitch: (() -> Unit)?, onClose: (() -> Unit)?,
) {
    val c = MikaTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp)
            .background((if (stale) c.warnSoft else c.accentSoft).compositeOver(c.surface), MikaShapes.Chip)
            .padding(start = 12.dp, end = 4.dp).testTag("answer-target"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (stale) stringResource(R.string.desk_question_closed) else stringResource(R.string.desk_answering, label),
            Modifier.weight(1f).padding(vertical = 10.dp), style = MikaType.Caption,
            color = if (stale) c.warn else c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        if (onSwitch != null) Text(
            stringResource(R.string.desk_switch_question),
            Modifier.clip(MikaShapes.Chip).clickable(role = Role.Button, onClick = onSwitch).padding(vertical = 12.dp),
            style = MikaType.Caption, color = c.ink,
        )
        if (onClose != null) Icon(
            MikaIcons.Close, stringResource(R.string.cancel),
            Modifier.size(44.dp).testTag("answer-close").clip(MikaShapes.Pill).clickable(role = Role.Button, onClick = onClose).padding(12.dp),
            tint = c.ink2,
        )
    }
}

@Composable
internal fun QuestionSheet(questions: List<DeskTaskView>, actions: QuestionActions, onDismiss: () -> Unit) {
    ActionSheet(
        stringResource(R.string.desk_pending_questions),
        questions.map { view ->
            val label = listOfNotNull(view.title, view.need?.prompt).joinToString("\n")
            SheetAction(label, icon = if (actions.selected == view.questionKey) MikaIcons.Check else MikaIcons.Edit) {
                actions.select(view)
            }
        },
        onDismiss = onDismiss,
    )
}
