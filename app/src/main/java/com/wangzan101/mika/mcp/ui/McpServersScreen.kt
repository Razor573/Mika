package com.wangzan101.mika.mcp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.settings.McpServerConfig
import com.wangzan101.mika.settings.McpServerStore
import com.wangzan101.mika.ui.NavSlide
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.rememberPageStates
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.launch

private data class McpDest(
    val route: McpRoute,
    val serverId: String? = null,
    val customFrom: McpRoute = McpRoute.List,
)

/** 设置 › MCP 服务器:连接外部 MCP server(outbound),和「连接电脑」的 inbound 设置分开。 */
@Composable
fun McpServersScreen(store: McpServerStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val connector = remember { McpConnectorState(store, store.catalog, scope) }
    val servers by store.servers.collectAsState()
    val lastKnown = remember { mutableStateMapOf<String, McpServerConfig>() }
    SideEffect { servers.forEach { lastKnown[it.id] = it } }

    var dest by remember { mutableStateOf(McpDest(McpRoute.List)) }
    val pageStates = rememberPageStates()

    // 系统返回键和顶栏返回按钮走同一条路:逐级回到上一层,到了列表才离开这一页
    val back: () -> Unit = {
        if (dest.route == McpRoute.Connect) connector.cancel()
        val effectiveCustomFrom = if (dest.serverId != null) McpRoute.Manage else dest.customFrom
        val prev = dest.route.up(effectiveCustomFrom)
        if (prev != null) {
            dest = when (prev) {
                McpRoute.Manage -> McpDest(McpRoute.Manage, serverId = dest.serverId)
                McpRoute.Custom -> McpDest(McpRoute.Custom, serverId = dest.serverId, customFrom = dest.customFrom)
                else -> McpDest(prev)
            }
        } else {
            onBack()
        }
    }
    BackHandler(onBack = back)

    NavSlide(
        targetState = dest,
        depth = { it.route.depth(if (it.serverId != null) McpRoute.Manage else it.customFrom) },
        states = pageStates,
        pageKey = { "${it.route.name}:${it.serverId ?: ""}" },
    ) { currentDest ->
        when (currentDest.route) {
            McpRoute.List -> McpServerList(
                store = store,
                onBrowseCatalog = { dest = McpDest(McpRoute.Catalog) },
                onCustomServer = { dest = McpDest(McpRoute.Custom, serverId = null, customFrom = McpRoute.List) },
                onEdit = { cfg -> dest = McpDest(McpRoute.Manage, serverId = cfg.id) },
                onBack = back,
            )
            McpRoute.Catalog -> McpCatalogScreen(
                catalog = store.catalog,
                addedPresetIds = servers.mapNotNull { it.presetId }.toSet(),
                onOpenPreset = { id -> connector.openPreset(id); dest = McpDest(McpRoute.Connect) },
                onCustomServer = { dest = McpDest(McpRoute.Custom, serverId = null, customFrom = McpRoute.Catalog) },
                onBack = back,
            )
            McpRoute.Connect -> McpConnectScreen(
                connector = connector,
                onDone = { connector.close(); dest = McpDest(McpRoute.List) },
                onBack = back,
            )
            McpRoute.Manage -> {
                val cfg = servers.firstOrNull { it.id == currentDest.serverId } ?: lastKnown[currentDest.serverId]
                if (cfg != null) {
                    McpServerManageScreen(
                        store = store,
                        connector = connector,
                        config = cfg,
                        onEdit = { dest = McpDest(McpRoute.Custom, serverId = cfg.id, customFrom = McpRoute.Manage) },
                        onDeleted = { dest = McpDest(McpRoute.List) },
                        onBack = back,
                    )
                }
            }
            McpRoute.Custom -> {
                val initial = currentDest.serverId?.let { id ->
                    servers.firstOrNull { it.id == id } ?: lastKnown[id]
                }
                McpCustomServerScreen(
                    store = store,
                    initial = initial,
                    onSaved = {
                        dest = if (currentDest.serverId == null) {
                            McpDest(McpRoute.List)
                        } else {
                            McpDest(McpRoute.Manage, serverId = currentDest.serverId)
                        }
                    },
                    onDeleted = if (initial != null) {
                        { dest = McpDest(McpRoute.List) }
                    } else null,
                    onBack = back,
                )
            }
        }
    }
}

@Composable
private fun McpServerList(
    store: McpServerStore,
    onBrowseCatalog: () -> Unit,
    onCustomServer: () -> Unit,
    onEdit: (McpServerConfig) -> Unit,
    onBack: () -> Unit,
) {
    val servers by store.servers.collectAsState()
    val health by store.health.collectAsState()
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val logos = remember(context) { McpLogos.load(context) }
    val c = MikaTheme.colors

    PageScaffold(stringResource(R.string.mcp_servers_title), onBack) {
        if (servers.isEmpty()) {
            StateCard(
                MikaIcons.Link,
                stringResource(R.string.mcp_servers_empty),
                stringResource(R.string.mcp_servers_empty_sub),
            )
            AddRows(onBrowseCatalog, onCustomServer)
        } else {
            GroupLabel(stringResource(R.string.mcp_servers_count, servers.size))
            GroupCard {
                servers.forEachIndexed { i, server ->
                    val state = health[server.id]
                    val address = if (server.transport == "stdio") server.command else server.url
                    val (icon, brandTile) = mcpServerIcon(server, logos)
                    val (detail, detailColor) = when {
                        refreshing && server.enabled -> stringResource(R.string.mcp_servers_testing) to c.ink3
                        state != null && !state.ok -> stringResource(R.string.mcp_servers_status_fail, state.message.orEmpty()) to c.bad
                        !server.enabled -> stringResource(R.string.state_off) to c.ink3
                        state?.ok == true -> stringResource(R.string.mcp_servers_status_ok, state.tools.size) to c.ok
                        else -> null to Color.Unspecified
                    }
                    ListRow(
                        icon = icon,
                        title = server.name,
                        subtitle = address.ifBlank { null },
                        first = i == 0,
                        brandTile = brandTile,
                        detail = detail,
                        detailColor = detailColor,
                        onClick = { onEdit(server) },
                        titleMaxLines = 1,
                    ) {
                        MikaSwitch(server.enabled, { on -> store.setEnabled(server.id, on) })
                        RowChevron()
                    }
                }
            }
            val anyEnabled = servers.any { it.enabled }
            AddRows(onBrowseCatalog, onCustomServer) {
                ListRow(
                    null, stringResource(if (refreshing) R.string.mcp_servers_testing else R.string.mcp_servers_refresh_all),
                    onClick = if (!refreshing && anyEnabled) ({
                        refreshing = true
                        scope.launch {
                            try {
                                store.testAll()
                            } finally {
                                refreshing = false
                            }
                        }
                    }) else null,
                    titleColor = if (!refreshing && anyEnabled) Color.Unspecified else c.ink3,
                )
            }
        }
    }
}

/** 添加入口:浏览服务目录、自定义服务器,两行普通的入口;有服务器时 [extra] 接在后面(全部重新测试)。 */
@Composable
private fun AddRows(onBrowseCatalog: () -> Unit, onCustomServer: () -> Unit, extra: @Composable () -> Unit = {}) {
    GroupCard(Modifier.padding(top = 12.dp)) {
        ListRow(null, stringResource(R.string.mcp_catalog_browse), first = true, onClick = onBrowseCatalog) { RowChevron() }
        ListRow(null, stringResource(R.string.mcp_catalog_custom_server), onClick = onCustomServer) { RowChevron() }
        extra()
    }
}
