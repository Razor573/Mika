package com.wangzan101.mika.workflow.ui

import androidx.activity.compose.BackHandler
import com.wangzan101.mika.ui.components.LoadingNote
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.ui.copyMessage
import com.wangzan101.mika.core.run.PauseFlag
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.CapabilityTag
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.NoticeBanner
import com.wangzan101.mika.ui.components.PageIntro
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.components.TagTone
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaSize
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.workflow.AttemptPhase
import com.wangzan101.mika.workflow.StepAttempt
import com.wangzan101.mika.workflow.WorkflowException
import com.wangzan101.mika.workflow.WorkflowPhase
import com.wangzan101.mika.workflow.WorkflowProblem
import com.wangzan101.mika.workflow.WorkflowRun
import com.wangzan101.mika.workflow.WorkflowRuntime
import com.wangzan101.mika.workflow.WorkflowStep
import com.wangzan101.mika.workflow.WorkflowStore
import com.wangzan101.mika.workflow.WorkflowTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private fun phaseLabel(phase: WorkflowPhase) = when (phase) {
    WorkflowPhase.Active -> R.string.workflow_running
    WorkflowPhase.Pausing -> R.string.workflow_pausing
    WorkflowPhase.Paused -> R.string.workflow_paused
    WorkflowPhase.Review -> R.string.workflow_review
    WorkflowPhase.Completed -> R.string.workflow_done
}

private fun phasePillTone(phase: WorkflowPhase) = when (phase) {
    WorkflowPhase.Active, WorkflowPhase.Pausing -> PillTone.Accent
    WorkflowPhase.Paused -> PillTone.Neutral
    WorkflowPhase.Review -> PillTone.Warn
    WorkflowPhase.Completed -> PillTone.Ok
}

private fun attemptLabel(phase: AttemptPhase?) = when (phase) {
    AttemptPhase.Done -> R.string.workflow_done
    AttemptPhase.Dispatching, AttemptPhase.Running -> R.string.workflow_running
    AttemptPhase.Review -> R.string.workflow_review
    null -> R.string.workflow_pending
}

private fun attemptPillTone(phase: AttemptPhase?) = when (phase) {
    AttemptPhase.Done -> PillTone.Ok
    AttemptPhase.Dispatching, AttemptPhase.Running -> PillTone.Accent
    AttemptPhase.Review -> PillTone.Warn
    null -> PillTone.Neutral
}

/** 步骤出问题的原因:界面上有对应文案就显示文案,否则原样显示存下来的原因。 */
@Composable
private fun stepProblem(problem: String): String {
    val known = when (problem) {
        "interrupted" -> R.string.workflow_interrupted
        "stopped" -> R.string.workflow_stopped
        "start_failed" -> R.string.workflow_start_failed
        PauseFlag.REASON -> R.string.workflow_stopped_paused
        "result_too_long" -> R.string.workflow_result_too_long
        else -> null
    }
    return if (known == null) problem else stringResource(known)
}

@Composable
private fun workflowError(problem: WorkflowProblem) = stringResource(when (problem) {
    WorkflowProblem.Invalid -> R.string.workflow_invalid
    WorkflowProblem.Full -> R.string.workflow_full
    WorkflowProblem.Changed -> R.string.workflow_changed
    WorkflowProblem.Busy -> R.string.workflow_busy
    WorkflowProblem.Read -> R.string.workflow_read_failed
    WorkflowProblem.Write -> R.string.recommendations_save_failed
    WorkflowProblem.ResultTooLong -> R.string.workflow_result_too_long
    WorkflowProblem.Paused -> R.string.pause_blocked_workflow
})

private fun blankWorkflowTemplate() = WorkflowTemplate(UUID.randomUUID().toString(), 0, "", listOf(
    WorkflowStep(title = "", instruction = ""), WorkflowStep(title = "", instruction = "")))

/** 待删除的条目:执行记录或任务模板。 */
private sealed interface DeleteTarget {
    data class Run(val item: WorkflowRun) : DeleteTarget
    data class Template(val item: WorkflowTemplate) : DeleteTarget
}

private fun formatWorkflowTime(at: Long) =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))

/** 当前待处理步骤的标题:「完成这一步」和「重试这一步」两个弹窗里都先说明是第几步。 */
private fun WorkflowRun.currentStepTitle() = template.steps.getOrNull(completed)?.let { "${completed + 1}. ${it.title}" }

@Composable
internal fun WorkflowsScreen(runtime: WorkflowRuntime, onBack: () -> Unit, onOpenConversation: ((String) -> Unit)? = null, onUseResult: ((String) -> Unit)? = null) {
    val data by runtime.store.data.collectAsState()
    val loaded by runtime.store.loaded.collectAsState()
    val saveError by runtime.saveError.collectAsState()
    var selectedTemplate by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedRun by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<WorkflowProblem?>(null) }
    var starting by remember { mutableStateOf<WorkflowTemplate?>(null) }
    // 待删除的条目:执行记录或任务模板。两者删法不同,确认框里也各用一句说明
    var deleting by remember { mutableStateOf<DeleteTarget?>(null) }
    var resolving by remember { mutableStateOf<WorkflowRun?>(null) }
    var retrying by remember { mutableStateOf<WorkflowRun?>(null) }
    var viewing by remember { mutableStateOf<Pair<String, StepAttempt>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val c = MikaTheme.colors
    fun perform(onDone: () -> Unit = {}, block: () -> Unit) {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try { withContext(Dispatchers.IO) { block() }; onDone() }
            catch (e: WorkflowException) { error = e.problem }
            finally { busy = false }
        }
    }
    LaunchedEffect(runtime) {
        try { withContext(Dispatchers.IO) { runtime.store.load() } }
        catch (e: WorkflowException) { error = e.problem }
    }
    val template = data.templates.find { it.id == selectedTemplate }
    val run = data.runs.find { it.id == selectedRun }
    // 返回时顺手清掉上一操作留下的报错,免得它跟着出现在列表页
    val back = { error = null; if (run != null) selectedRun = null else if (template != null) selectedTemplate = null else onBack() }
    BackHandler(onBack = back)
    editor?.let { encoded ->
        val initial = remember(encoded) { Json.decodeFromString<WorkflowTemplate>(encoded) }
        WorkflowEditor(runtime.store, initial, onBack = { editor = null }, onSaved = { selectedTemplate = it; editor = null; error = null })
        return
    }
    PageScaffold(run?.template?.title ?: template?.title ?: stringResource(R.string.workflows_title), back) {
        error?.let { NoticeBanner(workflowError(it), Modifier.padding(bottom = 12.dp)) }
        if (!loaded) {
            if (error == null) LoadingNote(modifier = Modifier.testTag("workflow-loading"))
            else MikaButton(stringResource(R.string.retry), { perform { runtime.store.load() } },
                Modifier.fillMaxWidth().testTag("workflow-load-retry"), size = ButtonSize.Medium, enabled = !busy)
        } else if (run != null) {
            val progress = stringResource(R.string.workflow_progress, run.completed, run.template.steps.size)
            StateCard(
                icon = when (run.phase) {
                    WorkflowPhase.Completed -> MikaIcons.Check
                    WorkflowPhase.Review -> MikaIcons.Exclaim
                    WorkflowPhase.Paused, WorkflowPhase.Pausing -> MikaIcons.Clock
                    WorkflowPhase.Active -> MikaIcons.Route
                },
                title = stringResource(phaseLabel(run.phase)),
                subtitle = "$progress · ${formatWorkflowTime(run.createdAt)}",
                tone = when (run.phase) {
                    WorkflowPhase.Completed -> TileTone.Ok
                    WorkflowPhase.Review -> TileTone.Warn
                    WorkflowPhase.Paused, WorkflowPhase.Pausing -> TileTone.Neutral
                    WorkflowPhase.Active -> TileTone.Accent
                },
                modifier = Modifier.testTag("workflow-phase"),
            )
            if (saveError) {
                NoticeBanner(stringResource(R.string.workflow_result_save_failed), Modifier.padding(bottom = 12.dp))
                MikaButton(stringResource(R.string.retry), { perform { runtime.retrySave() } },
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-retry-save"),
                    size = ButtonSize.Medium, enabled = !busy)
            }
            when (run.phase) {
                WorkflowPhase.Active -> MikaButton(stringResource(R.string.workflow_pause), { perform { runtime.store.pause(run.id) } },
                    Modifier.fillMaxWidth().padding(bottom = 12.dp), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                WorkflowPhase.Paused -> MikaButton(stringResource(R.string.workflow_continue), { perform { runtime.resume(run.id) } },
                    Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-continue"), size = ButtonSize.Medium, enabled = !busy)
                WorkflowPhase.Review -> {
                    val current = run.current
                    val problem = current?.reviewProblem.orEmpty()
                    if (problem.isNotBlank()) {
                        NoticeBanner(stepProblem(problem), Modifier.padding(bottom = 12.dp))
                    }
                    PageIntro(stringResource(R.string.workflow_review_note))
                    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MikaButton(stringResource(R.string.workflow_mark_done), { resolving = run },
                            Modifier.fillMaxWidth().testTag("workflow-resolve"), size = ButtonSize.Medium, enabled = !busy)
                        if (onOpenConversation == null || current == null) {
                            MikaButton(stringResource(R.string.workflow_retry_step), { retrying = run },
                                Modifier.fillMaxWidth().testTag("workflow-retry"), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                        } else {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                MikaButton(stringResource(R.string.workflow_view_chat), { onOpenConversation(current.conversationId) },
                                    Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                                MikaButton(stringResource(R.string.workflow_retry_step), { retrying = run },
                                    Modifier.weight(1f).testTag("workflow-retry"), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                            }
                        }
                    }
                }
                WorkflowPhase.Completed -> {
                    GroupLabel(stringResource(R.string.workflow_result_label))
                    GroupCard {
                        SelectionContainer {
                            Text(run.result, Modifier.fillMaxWidth().padding(16.dp).testTag("workflow-final-result"),
                                style = MikaType.Body, color = c.ink)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MikaButton(stringResource(R.string.chat_copy), { copyMessage(context, run.result) },
                            Modifier.weight(1f), size = ButtonSize.Medium)
                        if (onUseResult != null) MikaButton(stringResource(R.string.workflow_use_result), { onUseResult(run.result) },
                            Modifier.weight(1f).testTag("workflow-use-result"), kind = ButtonKind.Secondary, size = ButtonSize.Medium)
                    }
                    data.templates.find { it.id == run.template.id }?.let { current ->
                        MikaButton(stringResource(R.string.workflow_run_again), { starting = current },
                            Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-run-again"),
                            kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                    }
                }
                WorkflowPhase.Pausing -> Unit
            }
            GroupLabel(stringResource(R.string.workflow_steps))
            GroupCard {
                run.template.steps.forEachIndexed { index, step ->
                    val attempts = run.attempts[index]
                    val latest = attempts.lastOrNull()
                    val stepTitle = "${index + 1}. ${step.title}"
                    ListRow(null, stepTitle, first = index == 0, onClick = latest?.let { { viewing = stepTitle to it } }) {
                        StatusPill(stringResource(attemptLabel(latest?.phase)), attemptPillTone(latest?.phase))
                        if (latest != null) RowChevron()
                    }
                    attempts.dropLast(1).forEachIndexed { n, previous ->
                        val attemptTitle = stringResource(R.string.workflow_previous_attempt, n + 1)
                        ListRow(null, attemptTitle, titleColor = c.ink2, onClick = { viewing = "$stepTitle · $attemptTitle" to previous }) {
                            StatusPill(stringResource(attemptLabel(previous.phase)), attemptPillTone(previous.phase))
                            RowChevron()
                        }
                    }
                }
            }
            if (run.phase !in listOf(WorkflowPhase.Active, WorkflowPhase.Pausing)) {
                GroupCard {
                    ListRow(MikaIcons.Trash, stringResource(R.string.workflow_delete_record_action), first = true,
                        titleColor = if (busy) c.ink3 else c.bad, tone = TileTone.Bad,
                        onClick = if (busy) null else ({ deleting = DeleteTarget.Run(run) }),
                        modifier = Modifier.testTag("workflow-delete-record"))
                }
            }
        } else if (template != null) {
            MikaButton(stringResource(R.string.workflow_start), { starting = template },
                Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-start"), size = ButtonSize.Medium, enabled = !busy)
            GroupLabel(stringResource(R.string.workflow_steps))
            GroupCard {
                template.steps.forEachIndexed { index, step ->
                    ListRow(null, "${index + 1}. ${step.title}", step.instruction, first = index == 0)
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MikaButton(stringResource(R.string.workflow_edit), { editor = Json.encodeToString(template) },
                    Modifier.weight(1f).testTag("workflow-edit"), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
                MikaButton(stringResource(R.string.workflow_duplicate),
                    { editor = Json.encodeToString(template.copy(id = UUID.randomUUID().toString(), revision = 0)) },
                    Modifier.weight(1f).testTag("workflow-duplicate"), kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy)
            }
            GroupCard {
                ListRow(MikaIcons.Trash, stringResource(R.string.recommendations_delete), first = true,
                    titleColor = if (busy) c.ink3 else c.bad, tone = TileTone.Bad,
                    onClick = if (busy) null else ({ deleting = DeleteTarget.Template(template) }),
                    modifier = Modifier.testTag("workflow-delete-template"))
            }
        } else if (data.templates.isEmpty() && data.runs.isEmpty()) {
            // 什么都没有时只有一条居中的引导和主操作,不放列表骨架
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp).testTag("workflow-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(MikaIcons.Route, null, Modifier.size(22.dp), tint = c.ink3)
                Text(stringResource(R.string.workflow_empty_title), style = MikaType.BodyStrong, color = c.ink, textAlign = TextAlign.Center)
                Text(stringResource(R.string.workflow_empty_body, WorkflowStore.MIN_STEPS, WorkflowStore.MAX_STEPS), style = MikaType.Caption, color = c.ink3, textAlign = TextAlign.Center)
                MikaButton(stringResource(R.string.workflow_new), { editor = Json.encodeToString(blankWorkflowTemplate()) },
                    Modifier.padding(top = 6.dp).testTag("workflow-new"), size = ButtonSize.Medium)
            }
        } else {
            MikaButton(stringResource(R.string.workflow_new), { editor = Json.encodeToString(blankWorkflowTemplate()) },
                Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-new"), size = ButtonSize.Medium)
            if (data.templates.isNotEmpty()) {
                GroupLabel(stringResource(R.string.workflow_saved_section))
                GroupCard {
                    data.templates.forEachIndexed { index, item ->
                        ListRow(null, item.title, stringResource(R.string.workflow_step_count, item.steps.size),
                            first = index == 0, titleMaxLines = 1, onClick = { selectedTemplate = item.id }) { RowChevron() }
                    }
                }
            } else {
                FooterNote(stringResource(R.string.workflow_no_templates_note))
            }
            if (data.runs.isNotEmpty()) {
                GroupLabel(stringResource(R.string.workflow_history))
                GroupCard {
                    data.runs.forEachIndexed { index, item ->
                        val progress = stringResource(R.string.workflow_progress, item.completed, item.template.steps.size)
                        ListRow(null, item.template.title, "$progress · ${formatWorkflowTime(item.createdAt)}",
                            first = index == 0, titleMaxLines = 1, onClick = { selectedRun = item.id }) {
                            StatusPill(stringResource(phaseLabel(item.phase)), phasePillTone(item.phase))
                            RowChevron()
                        }
                    }
                }
            }
        }
    }
    starting?.let { item ->
        WorkflowTextDialog(stringResource(R.string.workflow_start), item.title, stringResource(R.string.workflow_run_input), "", stringResource(R.string.workflow_start), allowEmpty = true,
            onDismiss = { starting = null }, onSave = { text ->
                val id = withContext(Dispatchers.IO) { runtime.start(item, text) }
                selectedRun = id; starting = null
            })
    }
    resolving?.let { item ->
        // 这一步已经不在了(记录刚被别处推进或删掉):收起弹窗,不留着一个永远不显示的状态
        val current = item.current ?: run { LaunchedEffect(item) { resolving = null }; return@let }
        WorkflowTextDialog(stringResource(R.string.workflow_mark_done), item.currentStepTitle(),
            stringResource(R.string.workflow_result_label), current.result, stringResource(R.string.workflow_continue),
            onDismiss = { resolving = null }, onSave = { text ->
                withContext(Dispatchers.IO) { runtime.resolve(item.id, current.id, text) }; resolving = null
            })
    }
    retrying?.let { item ->
        // 这一步已经不在了(记录刚被别处推进或删掉):收起弹窗,不留着一个永远不显示的状态
        val current = item.current ?: run { LaunchedEffect(item) { retrying = null }; return@let }
        val stepTitle = item.currentStepTitle()
        MikaDialog(onDismissRequest = { if (!busy) retrying = null }, title = { Text(stringResource(R.string.workflow_retry_step)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!stepTitle.isNullOrBlank()) Text(stepTitle, style = MikaType.BodyStrong, color = c.ink)
                Text(stringResource(R.string.workflow_retry_note))
            } },
            confirmButton = { TextButton({
                perform { runtime.resolve(item.id, current.id, null) }; retrying = null
            }, enabled = !busy, modifier = Modifier.testTag("workflow-retry-confirm")) { Text(stringResource(R.string.workflow_retry_step)) } },
            dismissButton = { TextButton({ retrying = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) } })
    }
    viewing?.let { (stepTitle, attempt) ->
        val problem = attempt.reviewProblem
        MikaDialog(onDismissRequest = { viewing = null }, title = { Text(stringResource(R.string.workflow_result_label)) },
            text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stepTitle, style = MikaType.BodyStrong, color = c.ink)
                if (attempt.manual) CapabilityTag(stringResource(R.string.workflow_manual_result), tone = TagTone.Accent)
                if (problem.isNotBlank()) Text(stepProblem(problem), style = MikaType.Caption, color = c.bad)
                if (attempt.result.isNotBlank()) SelectionContainer { Text(attempt.result, style = MikaType.Body, color = c.ink) }
                else if (problem.isBlank()) Text(stringResource(attemptLabel(attempt.phase)), style = MikaType.Caption, color = c.ink3)
                if (onOpenConversation != null) MikaButton(stringResource(R.string.workflow_view_chat),
                    { viewing = null; onOpenConversation(attempt.conversationId) },
                    Modifier.fillMaxWidth(), kind = ButtonKind.Tonal, size = ButtonSize.Medium)
            } }, confirmButton = { TextButton({ viewing = null }) { Text(stringResource(R.string.ok_got_it)) } })
    }
    deleting?.let { target ->
        val record = target is DeleteTarget.Run
        MikaDialog(onDismissRequest = { if (!busy) deleting = null },
            title = { Text(stringResource(if (record) R.string.workflow_delete_record else R.string.workflow_delete_template)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(when (target) {
                        is DeleteTarget.Run -> target.item.template.title
                        is DeleteTarget.Template -> target.item.title
                    }, style = MikaType.BodyStrong, color = c.ink)
                    Text(stringResource(if (record) R.string.workflow_delete_record_body else R.string.workflow_delete_template_body),
                        style = MikaType.Caption, color = c.ink3)
                }
            },
            confirmButton = { TextButton({
                // 删完就把选中项清掉,不然详情页会停在一条已经不存在的数据上
                when (target) {
                    is DeleteTarget.Run -> perform(onDone = { selectedRun = null }) { runtime.store.deleteRun(target.item.id) }
                    is DeleteTarget.Template -> perform(onDone = { selectedTemplate = null }) { runtime.store.deleteTemplate(target.item.id, target.item.revision) }
                }
                deleting = null
            }, enabled = !busy, modifier = Modifier.testTag("workflow-delete-confirm")) {
                Text(stringResource(R.string.recommendations_delete), color = c.bad)
            } },
            dismissButton = { TextButton({ deleting = null }, enabled = !busy) { Text(stringResource(R.string.cancel)) } })
    }
}

@Composable private fun WorkflowEditor(store: WorkflowStore, initial: WorkflowTemplate, onBack: () -> Unit, onSaved: (String) -> Unit) {
    var title by rememberSaveable(initial.id) { mutableStateOf(initial.title) }
    var encoded by rememberSaveable(initial.id) { mutableStateOf(Json.encodeToString(initial.steps)) }
    val steps = remember(encoded) { Json.decodeFromString<List<WorkflowStep>>(encoded) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<WorkflowProblem?>(null) }
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    fun change(next: List<WorkflowStep>) { encoded = Json.encodeToString(next); error = null }
    BackHandler { if (!busy) onBack() }
    PageScaffold(stringResource(if (initial.revision == 0) R.string.workflow_new else R.string.workflow_edit),
        { if (!busy) onBack() }, Modifier.imePadding()) {
        GroupCard {
            // 内边距给外层的 Column:输入框的 modifier 只作用在输入框本身,写在它上面标签会贴到卡片边上
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                MikaTextField(title, { title = it; error = null }, label = { Text(stringResource(R.string.recommendations_title_label)) }, singleLine = true,
                    enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("workflow-title"))
            }
        }
        steps.forEachIndexed { index, step ->
            key(step.id) {
                GroupLabel(stringResource(R.string.workflow_step_number, index + 1))
                GroupCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        MikaTextField(step.title, { value -> change(steps.map { if (it.id == step.id) it.copy(title = value) else it }) },
                            label = { Text(stringResource(R.string.workflow_step_name)) }, singleLine = true, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("workflow-step-title-$index"))
                        MikaTextField(step.instruction, { value -> change(steps.map { if (it.id == step.id) it.copy(instruction = value) else it }) },
                            label = { Text(stringResource(R.string.workflow_instruction)) }, minLines = 2, maxLines = 5, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("workflow-step-instruction-$index"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            BarIconButton(MikaIcons.Up, stringResource(R.string.workflow_move_up),
                                { change(steps.toMutableList().apply { add(index - 1, removeAt(index)) }) },
                                enabled = !busy && index > 0, modifier = Modifier.testTag("workflow-step-up-$index"),
                                tint = c.ink2, iconSize = MikaSize.SmallIcon)
                            BarIconButton(MikaIcons.Down, stringResource(R.string.workflow_move_down),
                                { change(steps.toMutableList().apply { add(index + 1, removeAt(index)) }) },
                                enabled = !busy && index < steps.lastIndex, modifier = Modifier.testTag("workflow-step-down-$index"),
                                tint = c.ink2, iconSize = MikaSize.SmallIcon)
                            BarIconButton(MikaIcons.Trash, stringResource(R.string.recommendations_delete),
                                { change(steps.filterNot { it.id == step.id }) },
                                enabled = !busy && steps.size > 2, modifier = Modifier.testTag("workflow-step-delete-$index"),
                                tint = c.bad, iconSize = MikaSize.SmallIcon)
                        }
                    }
                }
            }
        }
        MikaButton(stringResource(R.string.workflow_add_step), { change(steps + WorkflowStep(title = "", instruction = "")) },
            Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("workflow-add-step"),
            kind = ButtonKind.Secondary, size = ButtonSize.Medium, enabled = !busy && steps.size < WorkflowStore.MAX_STEPS)
        // 校验或保存失败时留在本页:草稿不动,只在按钮上方说明原因
        error?.let { NoticeBanner(workflowError(it), Modifier.padding(bottom = 12.dp)) }
        MikaButton(stringResource(R.string.save), {
            busy = true
            scope.launch {
                try { withContext(Dispatchers.IO) { store.saveTemplate(initial.id, initial.revision, title, steps) }; onSaved(initial.id) }
                catch (e: WorkflowException) { error = e.problem }
                finally { busy = false }
            }
        }, Modifier.fillMaxWidth().testTag("workflow-save"), enabled = !busy)
    }
}

@Composable private fun WorkflowTextDialog(title: String, subtitle: String?, label: String, initial: String, action: String, allowEmpty: Boolean = false,
    onDismiss: () -> Unit, onSave: suspend (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(initial) }
    var error by remember { mutableStateOf<WorkflowProblem?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    MikaDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MikaType.Caption, color = MikaTheme.colors.ink3)
            MikaTextField(value, { value = it; error = null }, label = { Text(label) }, minLines = 3, maxLines = 8,
                isError = error != null, supportingText = error?.let { problem -> { Text(workflowError(problem)) } },
                enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("workflow-dialog-input"))
        }
    }, confirmButton = { TextButton({
        busy = true
        scope.launch { try { onSave(value) } catch (e: WorkflowException) { error = e.problem } finally { busy = false } }
    }, enabled = !busy && (allowEmpty || value.isNotBlank()), modifier = Modifier.testTag("workflow-dialog-apply")) { Text(action) } },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
        properties = DialogProperties(dismissOnClickOutside = !busy))
}
