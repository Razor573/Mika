package com.wangzan101.mika.mcp.ui

import com.wangzan101.mika.i18n.ClockFormat
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.mcp.McpUsb
import com.wangzan101.mika.core.remote.RelayState
import com.wangzan101.mika.core.remote.RemoteActivity
import com.wangzan101.mika.device.ui.DeviceAccessSection
import com.wangzan101.mika.mcp.McpRuntime
import com.wangzan101.mika.mcp.McpServerState
import com.wangzan101.mika.memory.ui.Link
import com.wangzan101.mika.settings.McpSettings
import com.wangzan101.mika.settings.ui.RelaySection
import com.wangzan101.mika.settings.ui.SettingsFocusKey
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowActions
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.focusHighlightTarget
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 连接电脑页:顶上状态卡说清这是干什么的、连上没有,最大的按钮把一段指引复制给电脑上的 AI;
 * 「自己动手连」子页按「在电脑上用什么 × 手机怎么连电脑」给步骤;开关平铺在「允许电脑」,端口、令牌、通知、网关在「更多」。
 * 不把启用开关或监听端口当作电脑已连接。刷新仍只在本页,沿用两秒间隔。
 */
@Composable
fun McpScreen(runtime: McpRuntime, onBack: () -> Unit, onOpenRun: ((String) -> Unit)? = null) {
    val context = LocalContext.current
    var showLog by rememberSaveable { mutableStateOf(false) }
    if (showLog) {
        McpTaskLogScreen(runtime.taskLog, runtime::runIdFor, onOpenRun, onBack = { showLog = false })
        return
    }
    val enabled by runtime.settings.enabled.collectAsState()
    val usbOn by runtime.usb.enabled.collectAsState()
    val relayConfig by runtime.relaySettings.config.collectAsState()
    val relayState by runtime.relayState.collectAsState()
    val usbCommand = remember { runtime.usbCommand() }
    val state by runtime.state.collectAsState()
    val historyEnabled by runtime.settings.historyEnabled.collectAsState()
    val deviceConfig by runtime.device.settings.config.collectAsState()
    var addresses by remember { mutableStateOf<List<String>>(emptyList()) }
    var activity by remember { mutableStateOf(RemoteActivity()) }
    var token by remember { mutableStateOf<String?>(null) }
    var logCount by remember { mutableStateOf(0) }
    var confirmRegenerate by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // 电脑交来的任务有几条:开着这页时也会有新任务进来
        while (true) {
            logCount = withContext(Dispatchers.IO) { runCatching { runtime.taskLog.list().size }.getOrDefault(0) }
            delay(2_000)
        }
    }
    LaunchedEffect(enabled, usbOn, relayConfig.enabled, relayConfig.paired) {
        token = if (enabled || relayConfig.paired) withContext(Dispatchers.IO) { runCatching { runtime.settings.token() }.getOrNull() } else null
        if (!enabled) addresses = emptyList()
        if (!enabled && !usbOn && !relayConfig.enabled) { activity = RemoteActivity(); return@LaunchedEffect }
        while (true) {
            if (enabled) addresses = withContext(Dispatchers.IO) { McpRuntime.addresses() }
            activity = runtime.activity
            delay(2_000)
        }
    }
    ComputerAccessPage(
        ComputerAccessUi(state, enabled, usbOn, (state as? McpServerState.Listening)?.port ?: runtime.settings.port,
            activity, addresses, token, usbCommand, relayConfig.enabled, relayState, relayConfig.paired, logCount),
        onBack, runtime::setUsbEnabled, runtime::setEnabled,
        onPortChange = runtime::setPort,
        onCopy = { copy(context, it) }, onRegenerate = { confirmRegenerate = true },
        allowRows = {
            ListRow(
                MikaIcons.Clock, stringResource(R.string.mcp_history_title), stringResource(R.string.mcp_history_sub),
                onClick = { runtime.settings.setHistoryEnabled(!historyEnabled) },
                modifier = Modifier.focusHighlightTarget(SettingsFocusKey.MCP_HISTORY),
            ) {
                MikaSwitch(historyEnabled, runtime.settings::setHistoryEnabled, Modifier.testTag("computer-history"))
            }
            DeviceAccessSection(runtime.device.settings, embedded = true)
        },
        allowNote = if (deviceConfig.enabled) stringResource(R.string.device_access_foot) else null,
        // 常驻通知的显示交给系统的频道开关:关掉只是不显示,电脑连接照常可用(#957)
        onOpenNotification = {
            TaskService.ensureChannels(context)
            runCatching {
                context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, TaskService.CHANNEL_COMPUTER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        },
        relayGuide = { mcp -> RelaySection(runtime, mcp) { copy(context, it) } },
        onOpenLog = { showLog = true },
    )
    if (confirmRegenerate) MikaDialog(
        onDismissRequest = { confirmRegenerate = false },
        title = { Text(stringResource(R.string.mcp_regenerate_title)) },
        text = { Text(stringResource(R.string.mcp_regenerate_body)) },
        confirmButton = { TextButton({ confirmRegenerate = false; token = runtime.regenerateToken() }) { Text(stringResource(R.string.mcp_regenerate_confirm)) } },
        dismissButton = { TextButton({ confirmRegenerate = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** 一份只读页面快照。子页和选项不写入连接设置。 */
internal data class ComputerAccessUi(
    val server: McpServerState,
    val networkEnabled: Boolean,
    val usbEnabled: Boolean,
    val port: Int,
    val activity: RemoteActivity,
    val addresses: List<String>,
    val token: String?,
    val usbCommand: String,
    val relayEnabled: Boolean = false,
    val relayState: RelayState = RelayState.Off,
    val relayPaired: Boolean = false,
    /** 「电脑交来的任务」有几条;有才显示入口。 */
    val logCount: Int = 0,
)

/**
 * [allowRows] 接在「允许电脑」卡片里 USB、Wi-Fi 两行后面(历史记录、远程亮屏与解锁),[allowNote] 接在这张卡片的脚注后面。
 * 「自己动手连」是页内子页,不进设置导航;从「更多 › 远程网关」进去时预选外网网关。
 */
@Composable
internal fun ComputerAccessPage(
    ui: ComputerAccessUi,
    onBack: () -> Unit,
    onUsbEnabled: (Boolean) -> Unit,
    onNetworkEnabled: (Boolean) -> Unit,
    onPortChange: (Int) -> Unit,
    onCopy: (String) -> Unit,
    onRegenerate: () -> Unit,
    allowRows: @Composable () -> Unit = {},
    allowNote: String? = null,
    onOpenNotification: () -> Unit = {},
    relayGuide: (@Composable (Boolean) -> Unit)? = null,
    onOpenLog: (() -> Unit)? = null,
) {
    // 「自己动手连」子页:值是预选的连法(0 数据线、1 Wi-Fi、2 外网网关),-1 是没打开
    var manual by rememberSaveable { mutableStateOf(-1) }
    var editingPort by remember { mutableStateOf(false) }
    if (manual >= 0) {
        ManualConnectPage(ui, manual, onBack = { manual = -1 }, onNetworkEnabled, onCopy, relayGuide)
        return
    }
    val prompt = stringResource(R.string.mcp_cli_install_prompt)
    PageScaffold(stringResource(R.string.mcp_title), onBack) {
        val received = ConnectionStatus(ui, onCopyForAi = { onCopy(prompt) }, onOpenLog = onOpenLog, onFixPort = { editingPort = true })
        if (received) {
            GroupLabel(stringResource(R.string.mcp_again_group))
            GroupCard {
                ListRow(MikaIcons.Copy, stringResource(R.string.mcp_copy_for_ai), first = true, onClick = { onCopy(prompt) },
                    modifier = Modifier.testTag("computer-copy-ai"))
                ListRow(MikaIcons.Wrench, stringResource(R.string.mcp_manual), onClick = { manual = 0 },
                    modifier = Modifier.testTag("computer-manual")) { RowChevron() }
            }
        } else GroupCard {
            ListRow(MikaIcons.Wrench, stringResource(R.string.mcp_manual), stringResource(R.string.mcp_manual_sub), first = true,
                onClick = { manual = 0 }, modifier = Modifier.testTag("computer-manual")) { RowChevron() }
        }

        GroupLabel(stringResource(R.string.mcp_allow_group))
        val foot = listOfNotNull(
            if (ui.networkEnabled) stringResource(R.string.mcp_wifi_foot) else null,
            stringResource(R.string.mcp_allow_foot),
            allowNote,
        ).joinToString("\n")
        GroupCard(note = foot) {
            ListRow(MikaIcons.Usb, stringResource(R.string.mcp_usb_title), stringResource(R.string.mcp_usb_sub), first = true,
                onClick = { onUsbEnabled(!ui.usbEnabled) }) {
                MikaSwitch(ui.usbEnabled, onUsbEnabled, Modifier.testTag("mcp-usb"))
            }
            ListRow(MikaIcons.Wifi, stringResource(R.string.mcp_network_title), stringResource(R.string.mcp_wifi_sub),
                onClick = { onNetworkEnabled(!ui.networkEnabled) }) {
                MikaSwitch(ui.networkEnabled, onNetworkEnabled, Modifier.testTag("mcp-enabled"))
            }
            allowRows()
        }

        GroupLabel(stringResource(R.string.more))
        GroupCard {
            // 令牌只在经网络或网关连接时用得上;USB 的令牌由电脑上的启动命令自己拿
            val showToken = ui.networkEnabled || ui.relayEnabled
            if (showToken) {
                ListRow(MikaIcons.Key, stringResource(R.string.mcp_token), ui.token?.let { it.take(6) + "…" + it.takeLast(4) } ?: "…", first = true)
                RowActions {
                    MikaButton(stringResource(R.string.mcp_copy), { ui.token?.let(onCopy) }, size = ButtonSize.Small, enabled = ui.token != null)
                    MikaButton(stringResource(R.string.mcp_regenerate), onRegenerate, kind = ButtonKind.Tonal, size = ButtonSize.Small)
                }
            }
            // 端口被占时换一个;改动即重绑并按新端口重写电脑上的连接脚本
            ListRow(MikaIcons.Hash, stringResource(R.string.mcp_port_title), first = !showToken, onClick = { editingPort = true },
                modifier = Modifier.testTag("computer-port")) { RowValue(ui.port.toString()); RowChevron() }
            ListRow(MikaIcons.Bell, stringResource(R.string.mcp_notif_setting_title), onClick = onOpenNotification) { RowChevron() }
            if (relayGuide != null) ListRow(MikaIcons.Cloud, stringResource(R.string.mcp_relay_row), onClick = { manual = 2 },
                modifier = Modifier.testTag("computer-relay")) {
                RowValue(stringResource(when {
                    !ui.relayPaired -> R.string.relay_unpaired
                    ui.relayEnabled -> R.string.state_on
                    else -> R.string.state_off
                }))
                RowChevron()
            }
        }
    }
    if (editingPort) PortDialog(current = ui.port, onPick = { onPortChange(it); editingPort = false }, onDismiss = { editingPort = false })
}

/** 「自己动手连」:先回答在电脑上用什么、手机怎么连电脑,下面换成对应的步骤。选项只是看哪套步骤,不改连接设置。 */
@Composable
private fun ManualConnectPage(
    ui: ComputerAccessUi,
    initialVia: Int,
    onBack: () -> Unit,
    onNetworkEnabled: (Boolean) -> Unit,
    onCopy: (String) -> Unit,
    relayGuide: (@Composable (Boolean) -> Unit)?,
) {
    BackHandler(onBack = onBack)
    var use by rememberSaveable { mutableStateOf(0) }
    var via by rememberSaveable { mutableStateOf(initialVia) }
    PageScaffold(stringResource(R.string.mcp_manual), onBack) {
        GroupLabel(stringResource(R.string.mcp_manual_use))
        GroupCard {
            RadioRow(stringResource(R.string.mcp_manual_use_cli), use == 0, { use = 0 }, subtitle = stringResource(R.string.mcp_manual_use_cli_sub),
                first = true, modifier = Modifier.testTag("computer-cli"))
            RadioRow(stringResource(R.string.mcp_manual_use_mcp), use == 1, { use = 1 }, subtitle = stringResource(R.string.mcp_manual_use_mcp_sub),
                modifier = Modifier.testTag("computer-mcp"))
        }
        GroupLabel(stringResource(R.string.mcp_manual_via))
        GroupCard {
            RadioRow(stringResource(R.string.mcp_manual_via_usb), via == 0, { via = 0 }, subtitle = stringResource(R.string.mcp_manual_via_usb_sub),
                first = true, modifier = Modifier.testTag("computer-usb"))
            RadioRow(stringResource(R.string.mcp_manual_via_wifi), via == 1, { via = 1 }, subtitle = stringResource(R.string.mcp_manual_via_wifi_sub),
                modifier = Modifier.testTag("computer-network"))
            if (relayGuide != null) RadioRow(stringResource(R.string.mcp_manual_via_relay), via == 2, { via = 2 },
                subtitle = stringResource(R.string.mcp_manual_via_relay_sub), modifier = Modifier.testTag("computer-remote"))
        }
        GroupLabel(stringResource(R.string.mcp_manual_steps))
        if (use == 0) CliInstallGuide(onCopy)
        when {
            via == 2 -> relayGuide?.invoke(use == 1)
            via == 1 -> NetworkGuide(ui, mcp = use == 1, onNetworkEnabled, onCopy)
            use == 0 -> GuideStep(stringResource(R.string.mcp_cli_connect), stringResource(R.string.mcp_cli_connect_sub),
                stringResource(R.string.mcp_copy_command), { onCopy("mika connect") }, command = "mika connect")
            else -> McpUsbGuide(ui, onCopy)
        }
        FooterNote(stringResource(R.string.mcp_manual_done))
    }
}

/** 监听端口的编辑:默认 8765 一个快捷项,别的口在输入框里填(1024–65535)。 */
@Composable
private fun PortDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    var custom by remember { mutableStateOf(if (current != McpSettings.DEFAULT_PORT) current.toString() else "") }
    val value = custom.toIntOrNull()?.takeIf { it in McpSettings.PORT_RANGE }
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mcp_port_title)) },
        text = {
            Column {
                Text(stringResource(R.string.mcp_port_dialog_sub), Modifier.padding(bottom = 8.dp))
                RadioRow(stringResource(R.string.mcp_port_default, McpSettings.DEFAULT_PORT), selected = current == McpSettings.DEFAULT_PORT,
                    onClick = { onPick(McpSettings.DEFAULT_PORT) }, first = true)
                MikaTextField(
                    value = custom,
                    onValueChange = { custom = it.filter(Char::isDigit).take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.mcp_port_custom)) },
                    isError = custom.isNotEmpty() && value == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (custom.isNotEmpty() && value == null) {
                    Text(stringResource(R.string.mcp_port_invalid), Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton({ value?.let(onPick) }, enabled = value != null) { Text(stringResource(R.string.mcp_port_apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * 顶部状态卡,返回电脑这次是否已经发来过请求。没连上时带一句用途说明和「复制给电脑上的 AI」;
 * 起不来时带「换个端口」;电脑开过任务时底部一行进「电脑交来的任务」。
 */
@Composable
private fun ConnectionStatus(ui: ComputerAccessUi, onCopyForAi: () -> Unit, onOpenLog: (() -> Unit)?, onFixPort: () -> Unit): Boolean {
    val c = MikaTheme.colors
    val enabled = ui.networkEnabled || ui.usbEnabled || ui.relayEnabled
    val reachable = ui.server is McpServerState.Listening || ui.relayState == RelayState.Online
    val received = enabled && reachable && ui.activity.lastRequestAtMs != null
    val onlyRelay = ui.relayEnabled && !ui.networkEnabled && !ui.usbEnabled
    val failure = (ui.server as? McpServerState.Failed)?.takeIf { enabled && (!onlyRelay || ui.relayState == RelayState.Off) }
    val title = when {
        !enabled -> stringResource(R.string.mcp_access_off)
        failure != null -> stringResource(R.string.mcp_failed, failure.message)
        onlyRelay && ui.relayState == RelayState.Incompatible -> stringResource(R.string.relay_incompatible)
        onlyRelay && ui.relayState == RelayState.Unauthorized -> stringResource(R.string.relay_unauthorized)
        onlyRelay && ui.relayState == RelayState.Offline -> stringResource(R.string.relay_offline)
        onlyRelay && ui.relayState != RelayState.Online -> stringResource(R.string.relay_connecting)
        ui.server is McpServerState.Off && !onlyRelay -> stringResource(R.string.mcp_starting)
        received -> stringResource(R.string.mcp_connected)
        ui.logCount == 0 -> stringResource(R.string.mcp_never_connected)
        else -> stringResource(R.string.mcp_waiting)
    }
    val detail = when {
        received -> stringResource(R.string.mcp_last_request, clock(ui.activity.lastRequestAtMs!!))
        !enabled -> stringResource(R.string.mcp_access_off_sub)
        else -> null
    }
    val tone = when { failure != null -> TileTone.Bad; received -> TileTone.Ok; else -> TileTone.Neutral }
    val icon = when { received -> MikaIcons.Check; failure != null -> MikaIcons.Exclaim; !enabled -> MikaIcons.Power; else -> MikaIcons.Desktop }
    GroupCard(Modifier.testTag("computer-status")) {
        ListRow(icon, title, detail, first = true, tone = tone)
        if (failure != null) RowActions {
            MikaButton(stringResource(R.string.mcp_change_port), onFixPort, kind = ButtonKind.Tonal, size = ButtonSize.Small)
        }
        if (!received) {
            Text(stringResource(R.string.mcp_intro), Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                style = MikaType.Body, color = c.ink2)
            MikaButton(stringResource(R.string.mcp_copy_for_ai), onCopyForAi,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("computer-copy-ai"))
            Text(stringResource(R.string.mcp_copy_for_ai_hint), Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
                style = MikaType.Hint, color = c.ink3, textAlign = TextAlign.Center)
        }
        if (onOpenLog != null && ui.logCount > 0) ListRow(MikaIcons.ListChecks, stringResource(R.string.mcp_task_log_title),
            onClick = onOpenLog, modifier = Modifier.testTag("remote-task-log-open")) {
            RowValue(stringResource(R.string.mcp_task_log_count, ui.logCount)); RowChevron()
        }
    }
    return received
}

@Composable
private fun CliInstallGuide(onCopy: (String) -> Unit) {
    val install = stringResource(R.string.mcp_cli_install_prompt)
    GuideStep(stringResource(R.string.mcp_cli_install), stringResource(R.string.mcp_cli_install_sub),
        stringResource(R.string.mcp_copy_install), { onCopy(install) })
}

@Composable
private fun McpUsbGuide(ui: ComputerAccessUi, onCopy: (String) -> Unit) {
    GuideStep(stringResource(R.string.mcp_usb_start), stringResource(R.string.mcp_usb_start_sub),
        stringResource(R.string.mcp_copy_command), { onCopy(ui.usbCommand) }, command = ui.usbCommand)
    val forward = McpUsb.forward(ui.port)
    GuideStep(stringResource(R.string.mcp_usb_forward), stringResource(R.string.mcp_usb_forward_sub),
        stringResource(R.string.mcp_copy_command), { onCopy(forward) }, command = forward)
    val instructions = stringResource(R.string.mcp_usb_client_instructions, ui.port)
    GuideStep(stringResource(R.string.mcp_usb_client), stringResource(R.string.mcp_usb_client_sub),
        stringResource(R.string.mcp_copy_instructions), { onCopy(instructions) })
}

@Composable
private fun NetworkGuide(ui: ComputerAccessUi, mcp: Boolean, onNetworkEnabled: (Boolean) -> Unit, onCopy: (String) -> Unit) {
    var selectedAddress by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf(false) }
    if (!ui.networkEnabled) {
        GuideStep(stringResource(R.string.mcp_network_enable), networkScope(),
            stringResource(R.string.mcp_network_enable_action), { onNetworkEnabled(true) })
        return
    }
    val address = selectedAddress?.takeIf { it in ui.addresses } ?: ui.addresses.firstOrNull()
    GroupLabel(stringResource(if (mcp) R.string.mcp_network_address_step else R.string.mcp_address))
    GroupCard(note = stringResource(R.string.mcp_address_foot)) {
        if (ui.addresses.isEmpty()) ListRow(MikaIcons.Link, stringResource(R.string.mcp_no_address), first = true)
        ui.addresses.forEachIndexed { i, a ->
            RadioRow(if (mcp) McpRuntime.url(a, ui.port) else "http://$a:${ui.port}",
                a == address, { selectedAddress = a }, first = i == 0)
        }
    }
    if (!mcp) {
        val command = address?.let { "mika connect --url http://$it:${ui.port} --token-file /path/to/token" }
        GroupCard(note = stringResource(R.string.mcp_cli_connection_check)) {
            ListRow(MikaIcons.Code, stringResource(R.string.mcp_cli_connect), note = stringResource(R.string.mcp_cli_network_sub), first = true)
            command?.let { CommandText(it) }
            RowActions {
                MikaButton(stringResource(R.string.mcp_copy_command), { command?.let(onCopy) }, size = ButtonSize.Small,
                    enabled = command != null && ui.token != null && ui.server is McpServerState.Listening,
                    modifier = Modifier.testTag("computer-copy-cli-network"))
                MikaButton(stringResource(R.string.mcp_copy_token), { ui.token?.let(onCopy) }, kind = ButtonKind.Tonal,
                    size = ButtonSize.Small, enabled = ui.token != null)
            }
        }
        return
    }
    GroupCard(note = stringResource(R.string.mcp_network_verify)) {
        ListRow(MikaIcons.Code, stringResource(R.string.mcp_network_config_step), note = stringResource(R.string.mcp_network_config_sub), first = true)
        val canCopy = address != null && ui.token != null && ui.server is McpServerState.Listening
        RowActions {
            MikaButton(stringResource(R.string.mcp_copy_config), {
                if (canCopy) onCopy(McpRuntime.clientConfig(McpRuntime.url(address!!, ui.port), ui.token!!))
            }, size = ButtonSize.Small, enabled = canCopy, modifier = Modifier.testTag("computer-copy-config"))
            MikaButton(stringResource(if (preview) R.string.mcp_hide_preview else R.string.mcp_show_preview), { preview = !preview },
                kind = ButtonKind.Text, size = ButtonSize.Small)
        }
        if (preview) {
            // 预览只用占位符;真实令牌只在用户点击复制时进入剪贴板。
            val config = McpRuntime.clientConfig(address?.let { McpRuntime.url(it, ui.port) } ?: "<address>", "<token>")
            CommandText(config, Modifier.testTag("computer-config-preview"))
        }
    }
}

/** 打开网络访问处的说明:谁能连,加上明文 HTTP 的提醒(这条连接不做 TLS)。 */
@Composable
private fun networkScope(): String =
    stringResource(R.string.mcp_network_scope) + "\n" + stringResource(R.string.mcp_network_plaintext)

@Composable
private fun GuideStep(title: String, body: String, button: String, onClick: () -> Unit, command: String? = null) {
    GroupCard {
        ListRow(null, title, body, first = true)
        if (command != null) CommandText(command)
        RowActions { MikaButton(button, onClick, size = ButtonSize.Small) }
    }
}

@Composable
internal fun CommandText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        fontFamily = FontFamily.Monospace, style = MikaType.Body, color = MikaTheme.colors.ink)
}

private fun clock(ms: Long): String =
    ClockFormat.clock(ms, withSeconds = true)

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Mika", text))
    Toast.makeText(context, context.getString(R.string.mcp_copied), Toast.LENGTH_SHORT).show()
}
