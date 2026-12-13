package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.usage.TokenBudgetLimits
import com.wangzan101.mika.i18n.trPlural
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * 设置 › 任务运行 › 用量和上限:每个任务的步数、定时任务时长、脚本时间、附件与工作区大小、Token 预算,
 * 以及要不要在对话里显示任务费用。值都由 [FeatureFlags] 存,下一个任务起生效。
 */
@Composable
fun UsageLimitsScreen(
    onBack: () -> Unit,
    stepLimit: Int? = null, onStepLimit: (Int?) -> Unit = {},
    triggerRunMinutes: Int? = null, onTriggerRunMinutes: (Int?) -> Unit = {},
    sandboxBudgetMinutes: Int = 30, onSandboxBudgetMinutes: (Int) -> Unit = {},
    attachmentMaxMb: Int = 200, onAttachmentMaxMb: (Int) -> Unit = {},
    workspaceMaxGb: Int = 4, onWorkspaceMaxGb: (Int) -> Unit = {},
    tokenBudget: Long? = null, onTokenBudget: (Long?) -> Unit = {},
    showTaskCost: Boolean = false, onShowTaskCost: (Boolean) -> Unit = {},
) {
    var editingLimit by remember { mutableStateOf(false) }
    var editingTriggerLimit by remember { mutableStateOf(false) }
    var customLimit by remember { mutableStateOf("") }
    var editingTokenBudget by remember { mutableStateOf(false) }
    var customTokenBudget by remember { mutableStateOf("") }
    PageScaffold(stringResource(R.string.settings_usage_limits), onBack) {
        GroupCard {
            ListRow(
                MikaIcons.Clock, stringResource(R.string.settings_step_limit), first = true,
                onClick = { customLimit = stepLimit?.takeIf { it !in STEP_LIMIT_PRESETS }?.toString().orEmpty(); editingLimit = true },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.STEP_LIMIT),
            ) {
                RowValue(stepLimit?.let { trPlural(R.plurals.chat_steps_n, it) } ?: stringResource(R.string.settings_step_limit_off))
                RowChevron()
            }
            ListRow(
                MikaIcons.Clock, stringResource(R.string.settings_trigger_run_limit),
                onClick = { editingTriggerLimit = true },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.TRIGGER_RUN_LIMIT),
            ) {
                RowValue(triggerRunMinutes?.let { trPlural(R.plurals.settings_trigger_run_minutes_n, it) } ?: stringResource(R.string.settings_step_limit_off))
                RowChevron()
            }
            TierSettingRow(R.string.settings_sandbox_budget, R.string.settings_sandbox_budget_sub, FeatureFlags.SANDBOX_BUDGET_MINUTES,
                R.plurals.settings_sandbox_budget_minutes_n, sandboxBudgetMinutes, onSandboxBudgetMinutes,
                Modifier.focusHighlightTarget(SettingsFocusKey.SANDBOX_BUDGET))
            ListRow(
                MikaIcons.Clock, stringResource(R.string.settings_task_token_budget),
                onClick = {
                    customTokenBudget = tokenBudget?.takeIf { it !in TokenBudgetLimits.PRESETS }?.toString().orEmpty()
                    editingTokenBudget = true
                },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.TOKEN_BUDGET),
            ) {
                RowValue(tokenBudget?.let(::tokenBudgetNumber) ?: stringResource(R.string.settings_token_budget_unlimited))
                RowChevron()
            }
            TierSettingRow(R.string.settings_attachment_file_limit, R.string.settings_attachment_file_limit_sub, FeatureFlags.ATTACHMENT_FILE_LIMIT_MB,
                R.plurals.settings_attachment_file_limit_mb_n, attachmentMaxMb, onAttachmentMaxMb,
                Modifier.focusHighlightTarget(SettingsFocusKey.ATTACHMENT_LIMIT))
            TierSettingRow(R.string.settings_workspace_size_limit, R.string.settings_workspace_size_limit_sub, FeatureFlags.WORKSPACE_LIMIT_GB,
                R.plurals.settings_workspace_size_limit_gb_n, workspaceMaxGb, onWorkspaceMaxGb,
                Modifier.focusHighlightTarget(SettingsFocusKey.WORKSPACE_LIMIT))
        }
        GroupCard {
            ListRow(
                null, stringResource(R.string.settings_show_task_cost), first = true,
                onClick = { onShowTaskCost(!showTaskCost) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.SHOW_TASK_COST),
            ) {
                MikaSwitch(showTaskCost, onShowTaskCost, Modifier.testTag("work-show-task-cost"))
            }
        }
        if (editingLimit) StepLimitDialog(
            current = stepLimit,
            custom = customLimit,
            onCustom = { customLimit = it.filter(Char::isDigit).take(3) },
            onPick = { onStepLimit(it); editingLimit = false },
            onDismiss = { editingLimit = false },
        )
        if (editingTriggerLimit) TriggerRunLimitDialog(
            current = triggerRunMinutes,
            onPick = { onTriggerRunMinutes(it); editingTriggerLimit = false },
            onDismiss = { editingTriggerLimit = false },
        )
        if (editingTokenBudget) TokenBudgetDialog(
            title = stringResource(R.string.settings_task_token_budget),
            description = stringResource(R.string.settings_task_token_budget_sub),
            current = tokenBudget,
            custom = customTokenBudget,
            onCustom = { customTokenBudget = it.filter(Char::isDigit).take(9) },
            onPick = { onTokenBudget(it); editingTokenBudget = false },
            onDismiss = { editingTokenBudget = false },
        )
    }
}

/** 步数上限的几个现成选项;别的数在输入框里填。 */
private val STEP_LIMIT_PRESETS = listOf(30, 60, 120, 240)

/** 定时任务最长运行时间:不限制或几档分钟数,选了就生效。 */
@Composable
private fun TriggerRunLimitDialog(current: Int?, onPick: (Int?) -> Unit, onDismiss: () -> Unit) {
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_trigger_run_limit)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_trigger_run_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                FeatureFlags.TRIGGER_RUN_MINUTES.forEach { m ->
                    RadioRow(trPlural(R.plurals.settings_trigger_run_minutes_n, m), selected = current == m, onClick = { onPick(m) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun StepLimitDialog(
    current: Int?,
    custom: String,
    onCustom: (String) -> Unit,
    onPick: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val customValue = custom.toIntOrNull()?.takeIf { it in 1..FeatureFlags.MAX_TASK_STEP_LIMIT }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_step_limit)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_step_limit_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.settings_step_limit_off), selected = current == null, onClick = { onPick(null) }, first = true)
                STEP_LIMIT_PRESETS.forEach { n ->
                    RadioRow(trPlural(R.plurals.chat_steps_n, n), selected = current == n, onClick = { onPick(n) })
                }
                MikaTextField(
                    value = custom, onValueChange = onCustom, singleLine = true,
                    label = { Text(stringResource(R.string.settings_step_limit_custom)) },
                    isError = custom.isNotEmpty() && customValue == null,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (custom.isNotEmpty() && customValue == null) {
                    Text(stringResource(R.string.settings_step_limit_invalid), Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { customValue?.let(onPick) }, enabled = customValue != null) {
                Text(stringResource(R.string.settings_step_limit_custom_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
