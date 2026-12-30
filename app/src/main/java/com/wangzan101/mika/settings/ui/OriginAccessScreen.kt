package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.self.AccessCapability
import com.wangzan101.mika.core.self.AccessOrigin
import com.wangzan101.mika.settings.OriginAccessStore
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.theme.MikaIcons

/**
 * Settings › Origin access.
 *
 * Lets the device owner configure capability toggles per non-owner origin
 * (External MCP, Unattended triggers, Non-owner / group chats, Read-only runs)
 * while showing the permanent hard safety limits that cannot be relaxed.
 */
@Composable
fun OriginAccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { OriginAccessStore.get(context) }
    val policy by store.state.collectAsState()

    PageScaffold(stringResource(R.string.origin_access_title), onBack) {
        FooterNote(stringResource(R.string.origin_access_sub))

        AccessOrigin.entries.forEach { origin ->
            val capSet = policy.capabilitiesFor(origin)
            GroupLabel(stringResource(originTitleRes(origin)))
            GroupCard {
                AccessCapability.entries.forEachIndexed { index, capability ->
                    val enabled = capSet.isEnabled(capability)
                    ListRow(
                        icon = null,
                        title = stringResource(capabilityTitleRes(capability)),
                        first = index == 0,
                        modifier = Modifier.testTag("access-${origin.id}-${capability.id}"),
                        onClick = { store.setEnabled(origin, capability, !enabled) },
                    ) {
                        MikaSwitch(
                            checked = enabled,
                            onCheckedChange = { store.setEnabled(origin, capability, it) },
                        )
                    }
                }
            }
            FooterNote(stringResource(originDescRes(origin)))
        }

        GroupLabel(stringResource(R.string.origin_access_hard_limits_title))
        GroupCard {
            ListRow(MikaIcons.Pause, stringResource(R.string.origin_access_limit_pause), first = true)
            ListRow(MikaIcons.Shield, stringResource(R.string.origin_access_limit_safety))
            ListRow(MikaIcons.Check, stringResource(R.string.origin_access_limit_confirm))
            ListRow(MikaIcons.Key, stringResource(R.string.origin_access_limit_secrets))
            ListRow(MikaIcons.Link, stringResource(R.string.origin_access_limit_token))
            ListRow(MikaIcons.Info, stringResource(R.string.origin_access_limit_owner_only))
        }

        Spacer(Modifier.height(12.dp))
        MikaButton(
            text = stringResource(R.string.origin_access_reset),
            onClick = { store.resetDefaults() },
            modifier = Modifier.fillMaxWidth().testTag("origin-access-reset"),
            kind = ButtonKind.Tonal,
        )
    }
}

private fun originTitleRes(origin: AccessOrigin): Int = when (origin) {
    AccessOrigin.ExternalMcp -> R.string.origin_access_origin_external_mcp
    AccessOrigin.Trigger -> R.string.origin_access_origin_trigger
    AccessOrigin.GuestChat -> R.string.origin_access_origin_guest_chat
    AccessOrigin.ReadOnly -> R.string.origin_access_origin_read_only
}

private fun originDescRes(origin: AccessOrigin): Int = when (origin) {
    AccessOrigin.ExternalMcp -> R.string.origin_access_origin_external_mcp_desc
    AccessOrigin.Trigger -> R.string.origin_access_origin_trigger_desc
    AccessOrigin.GuestChat -> R.string.origin_access_origin_guest_chat_desc
    AccessOrigin.ReadOnly -> R.string.origin_access_origin_read_only_desc
}

private fun capabilityTitleRes(capability: AccessCapability): Int = when (capability) {
    AccessCapability.NormalTasks -> R.string.origin_access_cap_normal_tasks
    AccessCapability.PhoneControl -> R.string.origin_access_cap_phone_control
    AccessCapability.SettingsRead -> R.string.origin_access_cap_settings_read
    AccessCapability.SettingsWrite -> R.string.origin_access_cap_settings_write
    AccessCapability.DiagnosticsRead -> R.string.origin_access_cap_diagnostics_read
    AccessCapability.FileAccess -> R.string.origin_access_cap_file_access
}
