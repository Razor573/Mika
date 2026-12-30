package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.self.SettingsAuditEntry
import com.wangzan101.mika.core.self.SettingsAuditOutcome
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings › Advanced › Settings change log.
 * Shows local history of chat self-configuration changes (timestamp, setting, old -> new, outcome).
 * Secrets are never stored or displayed.
 */
@Composable
fun ConfigAuditScreen(
    onBack: () -> Unit,
    scrollState: ScrollState = rememberScrollState(),
) {
    val context = LocalContext.current
    val auditLog = remember { (context.applicationContext as MikaApp).configAuditLog }
    val entries by auditLog.entries.collectAsState()
    var confirmingClear by remember { mutableStateOf(false) }

    PageScaffold(stringResource(R.string.config_audit_title), onBack, scrollState = scrollState) {
        Text(
            text = stringResource(R.string.config_audit_sub),
            style = MikaType.Caption,
            color = MikaTheme.colors.ink2,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
        )
        if (entries.isEmpty()) {
            EmptyNote(stringResource(R.string.config_audit_empty))
        } else {
            GroupLabel(stringResource(R.string.config_audit_recent, entries.size))
            GroupCard {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(color = MikaTheme.colors.hair, thickness = 0.5.dp)
                    }
                    ConfigAuditRow(entry)
                }
            }
            GroupCard(Modifier.padding(top = 12.dp)) {
                ListRow(
                    icon = null,
                    title = stringResource(R.string.config_audit_clear),
                    first = true,
                    titleColor = MikaTheme.colors.bad,
                    onClick = { confirmingClear = true },
                )
            }
        }
    }

    if (confirmingClear) {
        MikaDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text(stringResource(R.string.config_audit_clear_title)) },
            text = { Text(stringResource(R.string.config_audit_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    auditLog.clear()
                    confirmingClear = false
                }) {
                    Text(stringResource(R.string.config_audit_clear), color = MikaTheme.colors.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun ConfigAuditRow(entry: SettingsAuditEntry) {
    val colors = MikaTheme.colors
    val timestamp = remember(entry.timestampMs) {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
    }
    val (pillLabel, pillTone) = when (entry.outcome) {
        SettingsAuditOutcome.Applied.wire -> stringResource(R.string.config_audit_applied) to PillTone.Ok
        SettingsAuditOutcome.ConfirmedAndApplied.wire -> stringResource(R.string.config_audit_confirmed) to PillTone.Ok
        SettingsAuditOutcome.DeniedConfirmation.wire -> stringResource(R.string.config_audit_denied) to PillTone.Warn
        SettingsAuditOutcome.BlockedGuardrail.wire -> stringResource(R.string.config_audit_blocked) to PillTone.Warn
        SettingsAuditOutcome.RejectedValidation.wire -> stringResource(R.string.config_audit_rejected) to PillTone.Neutral
        else -> entry.outcome to PillTone.Neutral
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = entry.settingName,
                style = MikaType.Body,
                color = colors.ink,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            StatusPill(pillLabel, pillTone)
        }
        Text(
            text = "${entry.settingId} · $timestamp",
            style = MikaType.Caption,
            color = colors.ink2,
        )
        Text(
            text = "${entry.oldValue} → ${entry.newValue}",
            style = MikaType.Caption,
            color = colors.ink,
        )
        if (entry.note.isNotBlank()) {
            Text(
                text = entry.note,
                style = MikaType.Caption,
                color = colors.ink2,
            )
        }
    }
}
