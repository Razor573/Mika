package com.wangzan101.mika.settings

import com.wangzan101.mika.browser.SearchEngineStore
import com.wangzan101.mika.capsule.CapsuleCardScale
import com.wangzan101.mika.capsule.CapsuleIdleOpacity
import com.wangzan101.mika.capsule.CapsuleLauncher
import com.wangzan101.mika.capsule.LaunchEntry
import com.wangzan101.mika.capsule.LaunchSlot
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.search.WebSearchProvider
import com.wangzan101.mika.core.self.AccessCapability
import com.wangzan101.mika.core.self.AccessOrigin
import com.wangzan101.mika.core.self.SettingActionResult
import com.wangzan101.mika.core.self.SettingDefinition
import com.wangzan101.mika.core.self.SettingEffect
import com.wangzan101.mika.core.self.SettingEntry
import com.wangzan101.mika.core.self.SettingSensitivity
import com.wangzan101.mika.core.self.SettingType
import com.wangzan101.mika.core.self.SettingValidation
import com.wangzan101.mika.core.self.SettingsRegistry
import com.wangzan101.mika.i18n.AppLanguage
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

internal fun buildRuntimeEntries(deps: MikaSettingsDeps): List<SettingEntry> = buildList {
    // 1. Pause Mika (Fork exception — read + one-way pause, NEVER unpause!)
    deps.pause?.let { add(pauseEntry(it)) }

    // 2. MCP Servers (Outbound) & Computer Access (Inbound)
    deps.mcpServers?.let { addAll(mcpOutboundEntries(it)) }
    deps.mcpInbound?.let { addAll(mcpInboundEntries(it)) }
    deps.originAccess?.let { addAll(originAccessEntries(it)) }

    // 3. Scheduled Tasks / Plans
    deps.schedules?.let { addAll(scheduleEntries(it)) }

    // 4. Phone Operations, Safety & Device Access
    deps.flags?.let { addAll(phoneFeatureFlagEntries(it)) }
    if (deps.approvals != null) add(autonomousModeEntry(deps.approvals, deps.approvalControl))
    deps.appAccess?.let { addAll(appAccessEntries(it)) }
    deps.deviceAccess?.let { addAll(deviceAccessEntries(it)) }
    deps.deviceDirectories?.let { add(downloadFolderEntry(it)) }
    deps.root?.let { add(rootCommandsEntry(it)) }
    deps.permissions?.let { add(permissionsEntry(it)) }

    // 5. Proactive Notifications
    deps.proactive?.let { addAll(proactiveEntries(it)) }

    // 6. Messaging Channels
    deps.channels?.let { addAll(channelEntries(it)) }

    // 7. Memory, Skills & Personas
    deps.memory?.let { addAll(memoryEntries(it)) }
    deps.personas?.let { addAll(personaEntries(it)) }

    // 8. Web Search & Browser
    deps.webSearch?.let { addAll(webSearchEntries(it)) }
    deps.browserSearch?.let { add(browserSearchEntry(it)) }

    // 9. Network Proxy, Sandbox, Plugins & Env Vars
    deps.netProxy?.let { add(netProxyEntry(it)) }
    deps.sandbox?.let { addAll(sandboxEntries(it)) }
    deps.plugins?.let { addAll(pluginEntries(it)) }
    deps.envVars?.let { addAll(envVarEntries(it)) }

    // 10. Appearance, Language & Floating Capsule
    deps.flags?.let { addAll(appearanceEntries(it, deps.mediaSkin)) }
    deps.language?.let { add(languageEntry(it)) }
    deps.flags?.let { addAll(capsuleEntries(it, deps.capsuleTile)) }

    // 11. Updates & Developer Options (immutable build metadata is never exposed in registry)
    deps.updates?.let { addAll(updateEntries(it)) }
    deps.developer?.let { addAll(developerEntries(it)) }
}

// ---------- Pause Mika (One-Way Guardrail) ----------

private fun pauseEntry(port: PauseSettingsPort): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "mika.paused",
        name = "Pause Mika",
        category = "pause",
        description = "Mika pause state. Set to 'true' to pause Mika immediately (turns off accessibility, wireless debugging, and stops tasks). Mika can NEVER unpause itself—unpausing must be done manually in Settings > Pause Mika.",
        type = SettingType.Boolean,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.Immediate,
        choices = listOf("true"),
        aliases = listOf("pause", "pause_mika", "paused", "mika_pause"),
    ),
    read = { port.statusSummary() },
    validate = { _, raw ->
        val b = SettingsRegistry.parseBoolean(raw)
            ?: return@SettingEntry SettingValidation.Invalid("Expected 'true' to pause Mika. Note: Mika cannot unpause itself.")
        if (!b) {
            SettingValidation.Blocked("Mika cannot unpause itself from chat. Pause is your manual safety control—unpause manually in the Mika app under Settings > Pause Mika.")
        } else {
            SettingValidation.Ok("true", displayValue = "paused")
        }
    },
    write = { _ ->
        val ok = port.pauseFromChat()
        if (!ok) throw IllegalStateException("Failed to persist Mika pause state to disk.")
        SettingActionResult(
            newDisplay = "paused",
            effect = SettingEffect.Immediate,
            note = "Mika is now paused. Accessibility, wireless debugging, and tasks are being stopped. To resume later, unpause manually in Settings > Pause Mika.",
            skipReadBack = true,
        )
    },
)

// ---------- MCP Servers (Outbound) ----------

private const val MCP_CLEAR_TOKEN = "__CLEAR__"

private fun mcpOutboundEntries(store: McpServerStore): List<SettingEntry> = buildList {
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "mcp.servers",
                name = "Configured MCP servers",
                category = "mcp",
                description = "All configured outbound MCP servers (id, name, enabled, transport, url/command, auth, token presence, trust, timeout, allowed tools). Tokens and field secrets are never exposed.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.ReadOnly,
                effect = SettingEffect.ReadOnly,
                readOnlyReason = "Read-only list. Use mcp.server.add, mcp.server.remove, or mcp.server.<id>.* settings to manage servers.",
                aliases = listOf("mcp_servers", "mcp_list"),
            ),
            read = {
                buildJsonArray {
                    for (s in store.servers.value) {
                        add(buildJsonObject {
                            put("id", s.id)
                            put("name", s.name)
                            put("enabled", s.enabled)
                            put("transport", s.transport)
                            if (s.url.isNotBlank()) put("url", Redactor.text(s.url))
                            if (s.command.isNotBlank()) put("command", Redactor.text(s.command))
                            put("auth", s.auth)
                            put("token", if (store.hasToken(s.id)) "set" else "not set")
                            put("trust", s.trust)
                            put("timeoutSec", s.timeoutSec)
                            put("previewChars", s.previewChars)
                            put("allowLocalHttp", s.allowLocalHttp)
                            s.maxCostUnits?.let { put("maxCostUnits", it) }
                            s.allowedTools?.let { list -> put("allowedTools", buildJsonArray { list.forEach { add(it) } }) }
                            s.presetId?.let { put("presetId", it) }
                        })
                    }
                }.toString()
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "mcp.server.add",
                name = "Add MCP server",
                category = "mcp",
                description = "Add an outbound MCP server. Pass JSON: {\"name\": \"...\", \"url\": \"https://...\", \"transport\": \"streamable-http|http-sse|stdio\", \"command\": [\"...\"], \"token\": \"...\", \"auth\": \"token|oauth\", \"trust\": \"restricted|trust-annotations\", \"timeoutSec\": 60, \"previewChars\": 4000, \"allowLocalHttp\": false, \"allowedTools\": [...], \"headers\": {...}, \"enabled\": true}. Optional token is stored encrypted and never echoed.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.Sensitive,
                effect = SettingEffect.NextTask,
                aliases = listOf("add_mcp", "add_mcp_server"),
            ),
            read = { "${store.servers.value.size} server(s) configured" },
            validate = { _, raw ->
                val parsed = parseMcpAddConfig(raw)
                    ?: return@SettingEntry SettingValidation.Invalid("Invalid JSON for MCP server. Provide at least 'name' and 'url' (or 'transport': 'stdio' with 'command').")
                val (cfg, _) = parsed
                val problem = store.validate(cfg)
                if (problem != null) {
                    SettingValidation.Invalid("Invalid MCP server config: $problem")
                } else {
                    SettingValidation.Ok(raw.trim(), displayValue = "add MCP server '${cfg.name}'")
                }
            },
            write = { normalized ->
                val (cfg, token) = parseMcpAddConfig(normalized)!!
                val saved = store.add(cfg, token).getOrElse { e ->
                    throw IllegalArgumentException(e.message ?: "Could not save MCP server.")
                }
                val tokenNote = if (!token.isNullOrBlank()) ", token=key set" else ""
                SettingActionResult(
                    newDisplay = "added '${saved.name}' (id=${saved.id}, transport=${saved.transport}, enabled=${saved.enabled}$tokenNote)",
                    skipReadBack = true,
                )
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "mcp.server.remove",
                name = "Remove MCP server",
                category = "mcp",
                description = "Permanently remove an outbound MCP server and its saved tokens/secrets. Pass a server ID or a unique full name.",
                type = SettingType.Action,
                sensitivity = SettingSensitivity.Destructive,
                effect = SettingEffect.NextTask,
                aliases = listOf("remove_mcp", "delete_mcp_server"),
            ),
            read = { store.servers.value.joinToString(", ") { "${it.name} (${it.id})" }.ifBlank { "none" } },
            choicesProvider = { store.servers.value.map { it.id } },
            validate = { _, raw ->
                val s = findMcpServer(store, raw)
                    ?: return@SettingEntry SettingValidation.Invalid("Use the exact server ID or a unique full name from mcp.servers.")
                SettingValidation.Ok(s.id, displayValue = "remove ${s.name} (${s.id})")
            },
            confirmationSummary = { _, id ->
                val s = store.servers.value.firstOrNull { it.id == id }
                "Permanently delete MCP server '${s?.name ?: id}' ($id) and its saved credentials."
            },
            write = { id ->
                val name = checkNotNull(store.servers.value.singleOrNull { it.id == id }) { "MCP server is no longer available." }.name
                store.remove(id)
                check(store.servers.value.none { it.id == id }) { "MCP server removal did not take effect." }
                SettingActionResult(newDisplay = "removed '$name' ($id)", skipReadBack = true)
            },
        ),
    )

    // Dynamic per-server entries
    for (s in store.servers.value) {
        val slug = slugOf(s.name)
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "mcp.server.${s.id}.enabled",
                    name = "MCP server '${s.name}' enabled",
                    category = "mcp",
                    description = "Enable or disable MCP server '${s.name}' (${s.id}).",
                    type = SettingType.Boolean,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                    aliases = listOf("mcp.$slug.enabled"),
                ),
                read = { store.servers.value.firstOrNull { it.id == s.id }?.enabled?.toString() ?: "removed" },
                write = { n ->
                    store.setEnabled(s.id, n.toBoolean())
                    val actual = store.servers.value.singleOrNull { it.id == s.id }?.enabled
                    check(actual == n.toBoolean()) { "MCP server switch could not be verified." }
                    SettingActionResult(actual.toString())
                },
            ),
        )
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "mcp.server.${s.id}.config",
                    name = "MCP server '${s.name}' configuration",
                    category = "mcp",
                    description = "Edit configuration for MCP server '${s.name}' via partial JSON: name, url, transport, command, auth, trust, timeoutSec, previewChars, maxCostUnits, allowLocalHttp, allowedTools, headers, enabled.",
                    type = SettingType.Json,
                    sensitivity = SettingSensitivity.Sensitive,
                    effect = SettingEffect.NextTask,
                    aliases = listOf("mcp.$slug.config"),
                ),
                read = {
                    val cur = store.servers.value.firstOrNull { it.id == s.id } ?: return@SettingEntry "removed"
                    buildJsonObject {
                        put("name", cur.name)
                        put("url", Redactor.text(cur.url))
                        put("transport", cur.transport)
                        put("enabled", cur.enabled)
                        put("auth", cur.auth)
                        put("trust", cur.trust)
                        put("timeoutSec", cur.timeoutSec)
                        put("previewChars", cur.previewChars)
                        put("allowLocalHttp", cur.allowLocalHttp)
                        cur.maxCostUnits?.let { put("maxCostUnits", it) }
                        if (cur.command.isNotBlank()) put("command", Redactor.text(cur.command))
                        cur.allowedTools?.let { list -> put("allowedTools", buildJsonArray { list.forEach { add(it) } }) }
                    }.toString()
                },
                validate = { _, raw ->
                    val cur = store.servers.value.firstOrNull { it.id == s.id }
                        ?: return@SettingEntry SettingValidation.Invalid("MCP server '${s.id}' no longer exists.")
                    val merged = mergeMcpConfig(cur, raw)
                        ?: return@SettingEntry SettingValidation.Invalid("Invalid JSON patch for MCP server config.")
                    val problem = store.validate(merged)
                    if (problem != null) SettingValidation.Invalid("Invalid MCP config: $problem")
                    else SettingValidation.Ok(raw.trim(), displayValue = "updated config for '${merged.name}'")
                },
                write = { normalized ->
                    val cur = store.servers.value.firstOrNull { it.id == s.id }
                        ?: throw IllegalArgumentException("MCP server '${s.id}' not found.")
                    val merged = mergeMcpConfig(cur, normalized)!!
                    store.update(merged).getOrElse { e ->
                        throw IllegalArgumentException(e.message ?: "Failed to update MCP server.")
                    }
                    SettingActionResult(newDisplay = "updated '${merged.name}' (${merged.transport}, ${Redactor.text(merged.url.ifBlank { merged.command })})")
                },
            ),
        )
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "mcp.server.${s.id}.token",
                    name = "MCP server '${s.name}' bearer token",
                    category = "credentials",
                    description = "Bearer token for MCP server '${s.name}'. Never returned or echoed. Pass a new token to set/replace, or 'clear' to remove (requires confirmation).",
                    type = SettingType.Secret,
                    sensitivity = SettingSensitivity.Sensitive,
                    effect = SettingEffect.NextTask,
                    aliases = listOf("mcp.$slug.token"),
                ),
                read = { if (store.hasToken(s.id)) "set" else "not set" },
                effectiveSensitivity = { _, normalized ->
                    if (normalized == MCP_CLEAR_TOKEN) SettingSensitivity.Destructive else SettingSensitivity.Sensitive
                },
                confirmationSummary = { _, _ -> "Clear the saved bearer token for MCP server '${s.name}'." },
                validate = { _, raw ->
                    val t = raw.trim()
                    when {
                        t.isEmpty() -> SettingValidation.Invalid("Token cannot be empty. Pass 'clear' to remove it.")
                        t.equals("clear", ignoreCase = true) -> SettingValidation.Ok(MCP_CLEAR_TOKEN, displayValue = "clear")
                        else -> SettingValidation.Ok(t, displayValue = if (store.hasToken(s.id)) "key replaced" else "key set")
                    }
                },
                write = { normalized ->
                    val had = store.hasToken(s.id)
                    if (normalized == MCP_CLEAR_TOKEN) {
                        store.clearToken(s.id)
                        SettingActionResult(newDisplay = "cleared", skipReadBack = true)
                    } else {
                        store.setToken(s.id, normalized)
                        SettingActionResult(newDisplay = if (had) "key replaced" else "key set", skipReadBack = true)
                    }
                },
            ),
        )
    }
}

private fun findMcpServer(store: McpServerStore, ref: String): McpServerConfig? {
    val q = ref.trim()
    if (q.isEmpty()) return null
    val all = store.servers.value
    return all.singleOrNull { it.id.equals(q, ignoreCase = true) }
        ?: all.singleOrNull { it.name.equals(q, ignoreCase = true) }
}

private fun parseMcpAddConfig(raw: String): Pair<McpServerConfig, String?>? {
    val obj = parseJsonObj(raw) ?: return null
    val name = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val transport = obj.str("transport")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "streamable-http"
    val url = obj.str("url")?.trim().orEmpty()
    val command = obj.str("command")?.trim() ?: (obj["command"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ").orEmpty()
    val auth = obj.str("auth")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "token"
    val trust = obj.str("trust")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: "restricted"
    val enabled = obj.bool("enabled") ?: true
    val timeoutSec = obj.intOrNull("timeoutSec") ?: 60
    val previewChars = obj.intOrNull("previewChars") ?: 4000
    val maxCostUnits = obj.intOrNull("maxCostUnits")?.toLong()
    val allowLocalHttp = obj.bool("allowLocalHttp") ?: false
    val allowedTools = (obj["allowedTools"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val headers = (obj["headers"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
        (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
    }?.toMap().orEmpty()
    val token = obj.str("token")?.trim()?.takeIf { it.isNotEmpty() }
    val cfg = McpServerConfig(
        id = UUID.randomUUID().toString(),
        name = name,
        url = url,
        enabled = enabled,
        trust = trust,
        timeoutSec = timeoutSec,
        previewChars = previewChars,
        maxCostUnits = maxCostUnits,
        allowLocalHttp = allowLocalHttp,
        transport = transport,
        command = command,
        auth = auth,
        allowedTools = allowedTools,
        headers = headers,
    )
    return cfg to token
}

private fun mergeMcpConfig(cur: McpServerConfig, raw: String): McpServerConfig? {
    val obj = parseJsonObj(raw) ?: return null
    val allowedTools = if ("allowedTools" in obj) {
        (obj["allowedTools"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    } else cur.allowedTools
    val command: String = if ("command" in obj) {
        obj.str("command")?.trim()
            ?: (obj["command"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")
            ?: ""
    } else cur.command
    val headers = if ("headers" in obj) {
        (obj["headers"] as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
        }?.toMap().orEmpty()
    } else cur.headers
    return cur.copy(
        name = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: cur.name,
        url = obj.str("url")?.trim() ?: cur.url,
        enabled = obj.bool("enabled") ?: cur.enabled,
        trust = obj.str("trust")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: cur.trust,
        timeoutSec = obj.intOrNull("timeoutSec") ?: cur.timeoutSec,
        previewChars = obj.intOrNull("previewChars") ?: cur.previewChars,
        maxCostUnits = if ("maxCostUnits" in obj) obj.intOrNull("maxCostUnits")?.toLong() else cur.maxCostUnits,
        allowLocalHttp = obj.bool("allowLocalHttp") ?: cur.allowLocalHttp,
        transport = obj.str("transport")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: cur.transport,
        command = command,
        auth = obj.str("auth")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: cur.auth,
        allowedTools = allowedTools,
        headers = headers,
    )
}

// ---------- Computer Access (Inbound MCP) ----------

private fun mcpInboundEntries(port: McpInboundPort): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.network_enabled",
            name = "Computer connection (LAN MCP server)",
            category = "mcp",
            description = "Allow external computers/AI on your local network to connect to Mika over MCP. Enabling requires confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { port.networkEnabled().toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ ->
            "Start Mika's inbound LAN MCP server on port ${port.port()}, allowing LAN clients with the access token to control Mika."
        },
        write = { n -> port.setNetworkEnabled(n.toBoolean()); SettingActionResult(port.networkEnabled().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.port",
            name = "Computer connection LAN port",
            category = "mcp",
            description = "TCP listening port for Mika's inbound LAN MCP server.",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            range = "${McpSettings.PORT_RANGE.first}..${McpSettings.PORT_RANGE.last}",
        ),
        read = { port.port().toString() },
        validate = { _, raw ->
            val v = raw.trim().toIntOrNull()
            when {
                v == null -> SettingValidation.Invalid("Expected an integer port in ${McpSettings.PORT_RANGE.first}..${McpSettings.PORT_RANGE.last}.")
                v !in McpSettings.PORT_RANGE ->
                    SettingValidation.Invalid("Port must be between ${McpSettings.PORT_RANGE.first} and ${McpSettings.PORT_RANGE.last}.")
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { n -> port.setPort(n.toInt()); SettingActionResult(port.port().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.usb_enabled",
            name = "Computer connection (USB ADB)",
            category = "mcp",
            description = "Enable inbound MCP connection over USB ADB (resets on device reboot).",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { port.usbEnabled().toString() },
        write = { n -> port.setUsbEnabled(n.toBoolean()); SettingActionResult(port.usbEnabled().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.remote_mode",
            name = "Remote MCP connection mode",
            category = "mcp",
            description = "Remote access transport mode: 'tailscale' or 'gateway'.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = listOf(TailscaleSettings.TAILSCALE, TailscaleSettings.GATEWAY),
        ),
        read = { port.remoteMode() },
        write = { n -> port.setRemoteMode(n); SettingActionResult(port.remoteMode()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.relay_enabled",
            name = "Remote gateway relay enabled",
            category = "mcp",
            description = "Enable outbound connection to a paired remote MCP relay gateway. Enabling requires confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { port.relayEnabled().toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ -> "Enable Mika remote gateway relay so external remote clients can send tasks to this device." },
        validate = { _, raw ->
            val b = SettingsRegistry.parseBoolean(raw)
                ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
            if (b && !port.relayPaired()) {
                SettingValidation.Invalid("No remote gateway is paired yet. Pair a gateway in Settings > Connect AI first.")
            } else SettingValidation.Ok(b.toString())
        },
        write = { n -> port.setRelayEnabled(n.toBoolean()); SettingActionResult(port.relayEnabled().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.tailscale_enabled",
            name = "Tailscale remote access enabled",
            category = "mcp",
            description = "Enable Tailscale mesh access for inbound MCP. Enabling requires confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { if (!port.tailscaleSupported()) "unsupported" else port.tailscaleEnabled().toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ -> "Enable Tailscale remote access for Mika's inbound MCP server." },
        validate = { _, raw ->
            if (!port.tailscaleSupported()) {
                return@SettingEntry SettingValidation.Blocked("Tailscale is not supported on this build/device ABI.")
            }
            val b = SettingsRegistry.parseBoolean(raw)
                ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
            SettingValidation.Ok(b.toString())
        },
        write = { n -> port.setTailscaleEnabled(n.toBoolean()); SettingActionResult(port.tailscaleEnabled().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "mcp.inbound.token",
            name = "Inbound MCP access token",
            category = "credentials",
            description = "Status of Mika's inbound MCP access token (never displayed in chat).",
            type = SettingType.Secret,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Inbound MCP access token cannot be read or rotated via chat; view or regenerate it manually in Settings > Connect AI.",
        ),
        read = { if (port.tokenConfigured()) "set (hidden)" else "not set" },
    ),
)

private fun originAccessEntries(store: OriginAccessStore): List<SettingEntry> = buildList {
    for (origin in AccessOrigin.entries) {
        val originLabel = when (origin) {
            AccessOrigin.ExternalMcp -> "External MCP"
            AccessOrigin.Trigger -> "Unattended triggers"
            AccessOrigin.GuestChat -> "Non-owner / group chats"
            AccessOrigin.ReadOnly -> "Read-only runs"
        }
        for (capability in AccessCapability.entries) {
            val capLabel = when (capability) {
                AccessCapability.NormalTasks -> "normal tasks"
                AccessCapability.PhoneControl -> "phone control"
                AccessCapability.SettingsRead -> "settings read"
                AccessCapability.SettingsWrite -> "settings write"
                AccessCapability.DiagnosticsRead -> "diagnostics read"
                AccessCapability.FileAccess -> "file access"
            }
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "access.${origin.id}.${capability.id}",
                        name = "$originLabel: $capLabel",
                        category = "access",
                        description = "Allow $originLabel runs to use $capLabel. Only the owner in app UI or local owner chat can change access toggles.",
                        type = SettingType.Boolean,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.NextTask,
                    ),
                    read = { store.isEnabled(origin, capability).toString() },
                    write = { normalized ->
                        store.setEnabled(origin, capability, normalized.toBoolean())
                        SettingActionResult(store.isEnabled(origin, capability).toString())
                    },
                ),
            )
        }
    }
}

// ---------- Scheduled Tasks / Plans ----------

private fun scheduleEntries(port: SchedulesSettingsPort): List<SettingEntry> = buildList {
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "schedules.list",
                name = "Scheduled tasks list",
                category = "schedules",
                description = "All configured scheduled tasks / plans with ID, goal/name, enabled status, and schedule.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.ReadOnly,
                effect = SettingEffect.ReadOnly,
                readOnlyReason = "Read-only list. Use schedules.enabled, schedule.<id>.enabled, or schedules.remove to manage scheduled tasks.",
                aliases = listOf("scheduled_tasks", "plans"),
            ),
            read = {
                buildJsonArray {
                    for (t in port.list()) {
                        add(buildJsonObject {
                            put("id", t.id)
                            put("goal", t.goal)
                            put("enabled", t.enabled)
                            put("nextAtMs", t.nextAtMs)
                            t.intervalMs?.let { put("intervalMs", it) }
                            t.calendarTime?.let { put("calendarTime", it) }
                        })
                    }
                }.toString()
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "schedules.enabled",
                name = "Scheduled tasks enabled",
                category = "schedules",
                description = "Turn all scheduled tasks off (false) or re-enable disabled scheduled tasks (true).",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                aliases = listOf("scheduled_tasks.enabled", "toggle_schedules", "plans.enabled"),
            ),
            read = {
                val all = port.list()
                val enabledCount = all.count { it.enabled }
                when {
                    all.isEmpty() -> "false (0 scheduled tasks)"
                    enabledCount > 0 -> "true ($enabledCount/${all.size} enabled)"
                    else -> "false (0/${all.size} enabled)"
                }
            },
            write = { normalized ->
                val target = normalized.toBoolean()
                val all = port.list()
                var changed = 0
                for (t in all) {
                    if (t.enabled != target) {
                        if (port.setEnabled(t.id, target)) changed++
                    }
                }
                val afterEnabled = port.list().count { it.enabled }
                SettingActionResult(
                    newDisplay = "${afterEnabled > 0} ($afterEnabled/${all.size} enabled)",
                    note = if (all.isEmpty()) "No scheduled tasks exist." else "Updated $changed task(s).",
                    skipReadBack = true,
                )
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "schedules.remove",
                name = "Remove scheduled task",
                category = "schedules",
                description = "Permanently delete a scheduled task by ID or goal substring.",
                type = SettingType.Action,
                sensitivity = SettingSensitivity.Destructive,
                effect = SettingEffect.Immediate,
            ),
            read = { port.list().joinToString(", ") { "${it.goal} (${it.id})" }.ifBlank { "none" } },
            choicesProvider = { port.list().map { it.id } },
            validate = { _, raw ->
                val q = raw.trim()
                val all = port.list()
                val match = all.firstOrNull { it.id.equals(q, ignoreCase = true) }
                    ?: all.firstOrNull { it.goal.equals(q, ignoreCase = true) }
                    ?: all.singleOrNull { it.goal.contains(q, ignoreCase = true) }
                    ?: return@SettingEntry SettingValidation.Invalid("Scheduled task '$q' not found.")
                SettingValidation.Ok(match.id, displayValue = "remove '${match.goal}' (${match.id})")
            },
            confirmationSummary = { _, id ->
                val t = port.list().firstOrNull { it.id == id }
                "Permanently delete scheduled task '${t?.goal ?: id}' ($id)."
            },
            write = { id ->
                val goal = port.list().firstOrNull { it.id == id }?.goal ?: id
                port.remove(id)
                SettingActionResult(newDisplay = "removed '$goal' ($id)", skipReadBack = true)
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "schedules.exact_alarm_permission",
                name = "Exact alarm system permission",
                category = "schedules",
                description = "Whether Android exact-alarm scheduling permission is granted to Mika.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.ReadOnly,
                effect = SettingEffect.ReadOnly,
                readOnlyReason = "Android exact alarm permission must be granted manually in Android System Settings.",
            ),
            read = { port.canScheduleExactly().toString() },
        ),
    )

    for (t in port.list()) {
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "schedule.${t.id}.enabled",
                    name = "Scheduled task '${t.goal}' enabled",
                    category = "schedules",
                    description = "Enable or disable scheduled task '${t.goal}' (${t.id}).",
                    type = SettingType.Boolean,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                ),
                read = { port.list().firstOrNull { it.id == t.id }?.enabled?.toString() ?: "removed" },
                write = { n ->
                    val ok = port.setEnabled(t.id, n.toBoolean())
                    if (!ok) throw IllegalArgumentException("Could not set scheduled task '${t.id}' to $n (completed one-shot tasks cannot be re-enabled).")
                    SettingActionResult(port.list().firstOrNull { it.id == t.id }?.enabled?.toString() ?: n)
                },
            ),
        )
    }
}

// ---------- Phone Operations, Safety & Device Access ----------

private fun phoneFeatureFlagEntries(flags: FeatureFlags): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.operating_pace",
            name = "Phone operating pace",
            category = "phone",
            description = "Speed/pacing of taps and gestures in apps: 'fast', 'standard', or 'human'.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            choices = listOf("fast", "standard", "human"),
            aliases = listOf("operating_pace", "pace"),
        ),
        read = { flags.operatingPace().name.lowercase(Locale.ROOT) },
        write = { n ->
            val pace = OperatingPace.entries.first { it.name.equals(n, ignoreCase = true) }
            flags.setOperatingPace(pace)
            SettingActionResult(flags.operatingPace().name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.app_pace_overrides",
            name = "Per-app operating pace overrides",
            category = "phone",
            description = "Per-app pace overrides. Pass '<packageName>=fast|standard|human|default' to update/remove one app, or JSON object {\"pkg\": \"human\"}.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = {
            val map = flags.appPaceOverrides()
            if (map.isEmpty()) "none" else map.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=${it.value.name.lowercase(Locale.ROOT)}" }
        },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.startsWith("{")) {
                val obj = parseJsonObj(t)
                    ?: return@SettingEntry SettingValidation.Invalid("Invalid JSON object for per-app pace overrides.")
                for ((pkg, v) in obj) {
                    val paceStr = (v as? JsonPrimitive)?.contentOrNull
                    if (pkg.isBlank() || paceStr == null || OperatingPace.parse(paceStr.uppercase(Locale.ROOT)) == null) {
                        return@SettingEntry SettingValidation.Invalid("Invalid pace '$paceStr' for '$pkg'. Allowed: fast, standard, human.")
                    }
                }
                SettingValidation.Ok(t)
            } else if ('=' in t) {
                val pkg = t.substringBefore('=').trim()
                val paceStr = t.substringAfter('=').trim().lowercase(Locale.ROOT)
                if (pkg.isEmpty()) return@SettingEntry SettingValidation.Invalid("Package name cannot be empty.")
                if (paceStr !in setOf("fast", "standard", "human", "default", "remove")) {
                    return@SettingEntry SettingValidation.Invalid("Allowed values: fast, standard, human, or default (to remove override).")
                }
                SettingValidation.Ok("$pkg=$paceStr")
            } else {
                SettingValidation.Invalid("Pass '<packageName>=fast|standard|human|default' or a JSON map.")
            }
        },
        write = { normalized ->
            if (normalized.startsWith("{")) {
                val obj = parseJsonObj(normalized)!!
                val map = obj.entries.associate { (k, v) ->
                    k to OperatingPace.parse((v as JsonPrimitive).content.uppercase(Locale.ROOT))!!
                }
                flags.setAppPaceOverrides(map)
            } else {
                val pkg = normalized.substringBefore('=')
                val paceStr = normalized.substringAfter('=')
                val next = flags.appPaceOverrides().toMutableMap()
                if (paceStr == "default" || paceStr == "remove") next.remove(pkg)
                else next[pkg] = OperatingPace.parse(paceStr.uppercase(Locale.ROOT))!!
                flags.setAppPaceOverrides(next)
            }
            val after = flags.appPaceOverrides()
            SettingActionResult(
                if (after.isEmpty()) "none" else after.entries.sortedBy { it.key }.joinToString(", ") { "${it.key}=${it.value.name.lowercase(Locale.ROOT)}" },
            )
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.splash_skip",
            name = "Auto-skip app splash ads",
            category = "phone",
            description = "Automatically tap Skip on app launch splash ads when you open apps yourself.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            aliases = listOf("splash_skip"),
        ),
        read = { flags.splashSkip().toString() },
        write = { n -> flags.setSplashSkip(n.toBoolean()); SettingActionResult(flags.splashSkip().toString()) },
    ),
)

/**
 * Guardrail: Mika cannot disable its own safety confirmations!
 * Autonomous mode (`true`) skips payment/call/uninstall confirmations.
 * Therefore Mika can read it and can tighten safety (`false` = Ask mode),
 * but setting `true` is ALWAYS hard-blocked.
 */
private fun autonomousModeEntry(approvals: ApprovalStore, control: ApprovalControl?): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "phone.autonomous_mode",
        name = "Autonomous mode (skip action confirmations)",
        category = "phone",
        description = "Whether phone actions (payments, calls, uninstalls) run autonomously without confirmation. For safety, Mika can only turn autonomous mode OFF ('false' = ask before risky actions) and can NEVER turn it ON ('true') from chat.",
        type = SettingType.Boolean,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.Immediate,
        choices = listOf("false"),
        aliases = listOf("autonomous_mode", "autonomous", "confirmations"),
    ),
    read = { approvals.autonomous.value.toString() },
    validate = { _, raw ->
        val b = SettingsRegistry.parseBoolean(raw)
            ?: return@SettingEntry SettingValidation.Invalid("Expected boolean ('false' to require confirmations). Enabling autonomous mode from chat is blocked.")
        if (b) {
            SettingValidation.Blocked("Mika cannot enable autonomous mode or disable its own safety confirmations from chat. Change this manually in Settings > Phone Operations if desired.")
        } else {
            SettingValidation.Ok("false")
        }
    },
    write = { _ ->
        if (control != null) control.setAutonomous(false) else approvals.setAutonomous(false)
        SettingActionResult(approvals.autonomous.value.toString())
    },
)

private fun appAccessEntries(store: AppAccessStore): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.app_access.blocked",
            name = "Blocked apps list",
            category = "phone",
            description = "Apps Mika is blocked from accessing, plus apps with explicit share-screen allowance.",
            type = SettingType.Json,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Read-only list. Use phone.app_access.block, phone.app_access.unblock (requires confirmation), or phone.app_access.reset.",
            aliases = listOf("blocked_apps", "app_access"),
        ),
        read = {
            val s = store.current()
            buildJsonObject {
                put("blocked", buildJsonArray { s.blocked.sorted().forEach { add(it) } })
                put("shareAllowed", buildJsonArray { s.shareAllowed.sorted().forEach { add(it) } })
            }.toString()
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.app_access.block",
            name = "Block app from Mika access",
            category = "phone",
            description = "Add an Android package name to Mika's blocked apps list (e.g. a banking app).",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { "${store.current().blocked.size} app(s) blocked" },
        validate = { _, raw ->
            val pkg = raw.trim()
            if (pkg.isEmpty() || !pkg.contains('.') || pkg.any { it.isWhitespace() }) {
                SettingValidation.Invalid("Provide a valid Android package name (e.g. com.example.bank).")
            } else SettingValidation.Ok(pkg)
        },
        write = { pkg ->
            store.setBlocked(pkg, true)
            SettingActionResult(newDisplay = "blocked '$pkg' (${store.current().blocked.size} blocked total)", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.app_access.unblock",
            name = "Unblock app for Mika access",
            category = "phone",
            description = "Remove an Android package name from Mika's blocked apps list. Requires explicit confirmation.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
        ),
        read = { store.current().blocked.sorted().joinToString(", ").ifBlank { "none" } },
        validate = { _, raw ->
            val pkg = raw.trim()
            if (pkg !in store.current().blocked) {
                SettingValidation.Invalid("Package '$pkg' is not currently blocked.")
            } else SettingValidation.Ok(pkg)
        },
        confirmationSummary = { _, pkg -> "Remove '$pkg' from Mika's blocked apps list, allowing Mika to access it." },
        write = { pkg ->
            store.setBlocked(pkg, false)
            SettingActionResult(newDisplay = "unblocked '$pkg'", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.app_access.reset",
            name = "Reset blocked apps list",
            category = "phone",
            description = "Clear all blocked apps and share-allowed rules. Pass 'reset'. Requires confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
        ),
        read = { "${store.current().blocked.size} blocked" },
        validate = { _, raw ->
            if (!raw.trim().equals("reset", ignoreCase = true)) {
                SettingValidation.Invalid("Pass 'reset' to clear the blocked apps list.")
            } else SettingValidation.Ok("reset")
        },
        confirmationSummary = { cur, _ -> "Clear all app access restrictions ($cur). Mika will be allowed to access previously blocked apps." },
        write = {
            store.reset()
            SettingActionResult(newDisplay = "0 blocked (reset)", skipReadBack = true)
        },
    ),
)

private fun deviceAccessEntries(settings: DeviceAccessSettings): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.lock_screen_unlock",
            name = "Wake & unlock lock screen for tasks",
            category = "phone",
            description = "Allow Mika to wake and unlock the device screen when running scheduled/remote tasks. Enabling requires confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { settings.config.value.enabled.toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ -> "Allow Mika to wake and unlock the phone lock screen for tasks." },
        write = { n -> settings.setEnabled(n.toBoolean()); SettingActionResult(settings.config.value.enabled.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.virtual_display_while_locked",
            name = "Run on virtual display while locked",
            category = "phone",
            description = "Run tasks on Mika's hidden virtual display while keeping the physical screen locked and off.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { settings.config.value.virtualDisplayWhileLocked.toString() },
        write = { n -> settings.setVirtualDisplayWhileLocked(n.toBoolean()); SettingActionResult(settings.config.value.virtualDisplayWhileLocked.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "phone.lock_screen_credential",
            name = "Device lock-screen unlock credential",
            category = "credentials",
            description = "Whether a lock-screen PIN/password/pattern is stored for automated unlock (never readable or writable from chat).",
            type = SettingType.Secret,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Device unlock credentials are strictly read-only from chat to prevent lockouts or credential exposure. Manage them manually in Settings > Phone Operations.",
        ),
        read = {
            val k = settings.config.value.kind
            if (k != null) "configured (${k.name.lowercase(Locale.ROOT)})" else "not configured"
        },
    ),
)

private fun downloadFolderEntry(store: DeviceDirectoryStore): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "phone.download_folder_access",
        name = "Downloads folder access",
        category = "phone",
        description = "Allow Mika to read and copy files from the device Downloads folder.",
        type = SettingType.Boolean,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.NextTask,
    ),
    read = { store.download().enabled.toString() },
    write = { n -> store.setDownload(n.toBoolean()); SettingActionResult(store.download().enabled.toString()) },
)

private fun rootCommandsEntry(port: RootSettingsPort): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "phone.root_commands",
        name = "Root commands enabled",
        category = "phone",
        description = "Whether Mika may run root shell commands. Can be disabled ('false') from chat; enabling requires manual interactive su grant in Settings > Advanced > Root.",
        type = SettingType.Boolean,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.NextTask,
        choices = listOf("false"),
    ),
    read = { if (!port.suPresent()) "unavailable (device not rooted)" else port.commandsEnabled().toString() },
    validate = { _, raw ->
        val b = SettingsRegistry.parseBoolean(raw)
            ?: return@SettingEntry SettingValidation.Invalid("Expected boolean ('false' to disable root commands).")
        if (b) {
            SettingValidation.Blocked("Root command access cannot be enabled from chat; grant it manually in Settings > Advanced > Root.")
        } else SettingValidation.Ok("false")
    },
    write = {
        port.disableCommands()
        SettingActionResult(if (!port.suPresent()) "unavailable (device not rooted)" else port.commandsEnabled().toString())
    },
)

private fun permissionsEntry(port: PermissionsReadPort): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "permissions.status",
        name = "Android system permissions status",
        category = "phone",
        description = "Read-only status of Mika's required Android system permissions (accessibility, helper, notifications, battery optimization, exact alarms, notification listener).",
        type = SettingType.String,
        sensitivity = SettingSensitivity.ReadOnly,
        effect = SettingEffect.ReadOnly,
        readOnlyReason = "Android system permissions cannot be toggled programmatically and must be changed in Android System Settings.",
        aliases = listOf("system_permissions", "permissions"),
    ),
    read = { port.summary() },
)

// ---------- Proactive Notifications ----------

private fun proactiveEntries(port: ProactiveSettingsPort): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "proactive.enabled",
            name = "Proactive notification reading",
            category = "proactive",
            description = "Allow Mika to read notifications from selected apps. Turning ON runs background AI triage (uses tokens); turning OFF permanently deletes learned topics, contacts, digests, and notification journal. Both require confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
            aliases = listOf("proactive", "read_notifications"),
        ),
        read = { "${port.enabled()} (notification_access=${port.notificationAccessGranted()}, allowed_apps=${port.allowedApps().size})" },
        confirmationSummary = { _, next ->
            if (next == "true") {
                "Enable proactive notification reading. Mika will analyze incoming notifications from allowed apps using AI models (uses API tokens)."
            } else {
                "Disable proactive notification reading AND permanently delete all learned proactive topics, contacts, digests, and notification journal."
            }
        },
        write = { n ->
            val on = n.toBoolean()
            port.setEnabled(on)
            val note = if (on && !port.notificationAccessGranted()) {
                "Notification listener permission is not granted yet; grant it in Settings > Proactive for notifications to arrive."
            } else null
            SettingActionResult(newDisplay = port.enabled().toString(), note = note, skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "proactive.allowed_apps",
            name = "Proactive allowed notification apps",
            category = "proactive",
            description = "Apps Mika may read notifications from. Set '+<packageName>' to add or '-<packageName>' to remove.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { port.allowedApps().sorted().joinToString(", ").ifBlank { "none" } },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.length < 3 || (t[0] != '+' && t[0] != '-')) {
                SettingValidation.Invalid("Format: '+<packageName>' to allow an app or '-<packageName>' to remove it.")
            } else {
                val pkg = t.substring(1).trim()
                if (pkg.isEmpty() || !pkg.contains('.')) SettingValidation.Invalid("Provide a valid Android package name.")
                else SettingValidation.Ok("${t[0]}$pkg")
            }
        },
        write = { normalized ->
            val add = normalized[0] == '+'
            val pkg = normalized.substring(1)
            port.setAllowed(pkg, add)
            SettingActionResult(port.allowedApps().sorted().joinToString(", ").ifBlank { "none" })
        },
    ),
)

// ---------- Messaging Channels ----------

private fun channelEntries(port: ChannelsSettingsPort): List<SettingEntry> = buildList {
    for (ch in port.list()) {
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "channel.${ch.id}.status",
                    name = "${ch.label} channel status",
                    category = "channels",
                    description = "Binding and live connection state for ${ch.label}. Binding a new channel requires interactive login/token setup in Settings > Messaging Channels.",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.ReadOnly,
                    effect = SettingEffect.ReadOnly,
                    readOnlyReason = "Read-only status. Use channel.${ch.id}.enabled to toggle or channel.${ch.id}.unbind to disconnect.",
                ),
                read = {
                    val live = port.list().firstOrNull { it.id == ch.id } ?: ch
                    "bound=${live.bound}, enabled=${live.enabled}, state=${live.status}"
                },
            ),
        )
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "channel.${ch.id}.enabled",
                    name = "${ch.label} channel enabled",
                    category = "channels",
                    description = "Enable or disable the bound ${ch.label} messaging channel.",
                    type = SettingType.Boolean,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                ),
                read = { (port.list().firstOrNull { it.id == ch.id }?.enabled ?: false).toString() },
                validate = { _, raw ->
                    val b = SettingsRegistry.parseBoolean(raw)
                        ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
                    val live = port.list().firstOrNull { it.id == ch.id }
                    if (b && live?.bound != true) {
                        SettingValidation.Invalid("${ch.label} is not bound yet. Bind it in Settings > Messaging Channels first.")
                    } else SettingValidation.Ok(b.toString())
                },
                write = { n ->
                    if (!port.setEnabled(ch.id, n.toBoolean())) {
                        throw IllegalArgumentException("Could not update ${ch.label} channel.")
                    }
                    SettingActionResult((port.list().firstOrNull { it.id == ch.id }?.enabled ?: false).toString())
                },
            ),
        )
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "channel.${ch.id}.unbind",
                    name = "Unbind ${ch.label} channel",
                    category = "channels",
                    description = "Disconnect and clear stored credentials for ${ch.label}. Pass 'unbind'. Requires confirmation.",
                    type = SettingType.Action,
                    sensitivity = SettingSensitivity.Destructive,
                    effect = SettingEffect.Immediate,
                ),
                read = { if (port.list().firstOrNull { it.id == ch.id }?.bound == true) "bound" else "not bound" },
                validate = { _, raw ->
                    if (!raw.trim().equals("unbind", ignoreCase = true)) {
                        SettingValidation.Invalid("Pass 'unbind' to disconnect ${ch.label}.")
                    } else if (port.list().firstOrNull { it.id == ch.id }?.bound != true) {
                        SettingValidation.Invalid("${ch.label} is not currently bound.")
                    } else SettingValidation.Ok("unbind")
                },
                confirmationSummary = { _, _ -> "Unbind ${ch.label} and delete its stored bot/account credentials." },
                write = {
                    port.unbind(ch.id)
                    SettingActionResult(newDisplay = "unbound", skipReadBack = true)
                },
            ),
        )
        if (ch.supportsGroups) {
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "channel.${ch.id}.allow_group_mentions",
                        name = "${ch.label} respond to group mentions",
                        category = "channels",
                        description = "Allow Mika to reply when mentioned in ${ch.label} group chats.",
                        type = SettingType.Boolean,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.Immediate,
                    ),
                    read = { (port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowGroupMentions ?: false).toString() },
                    write = { n ->
                        port.updateGroupPolicy(ch.id) { it.copy(allowGroupMentions = n.toBoolean()) }
                        SettingActionResult((port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowGroupMentions ?: false).toString())
                    },
                ),
            )
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "channel.${ch.id}.allow_anyone",
                        name = "${ch.label} allow anyone in group chats",
                        category = "channels",
                        description = "Allow non-owners in ${ch.label} groups to invoke Mika. Enabling requires confirmation.",
                        type = SettingType.Boolean,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.Immediate,
                    ),
                    read = { (port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowAnyone ?: false).toString() },
                    effectiveSensitivity = { cur, next ->
                        if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
                    },
                    confirmationSummary = { _, _ -> "Allow any member in ${ch.label} group chats to message and trigger Mika." },
                    write = { n ->
                        port.updateGroupPolicy(ch.id) { it.copy(allowAnyone = n.toBoolean()) }
                        SettingActionResult((port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowAnyone ?: false).toString())
                    },
                ),
            )
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "channel.${ch.id}.allow_non_owner_phone_tasks",
                        name = "${ch.label} allow non-owners to run phone tasks",
                        category = "channels",
                        description = "Allow non-owners on ${ch.label} to execute tasks on your phone. Enabling requires confirmation.",
                        type = SettingType.Boolean,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.Immediate,
                    ),
                    read = { (port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowNonOwnerPhoneTasks ?: false).toString() },
                    effectiveSensitivity = { cur, next ->
                        if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
                    },
                    confirmationSummary = { _, _ -> "Allow non-owners in ${ch.label} to trigger tasks on your phone." },
                    write = { n ->
                        port.updateGroupPolicy(ch.id) { it.copy(allowNonOwnerPhoneTasks = n.toBoolean()) }
                        SettingActionResult((port.list().firstOrNull { it.id == ch.id }?.groupPolicy?.allowNonOwnerPhoneTasks ?: false).toString())
                    },
                ),
            )
        }
    }
}

// ---------- Memory, Skills & Personas ----------

private fun memoryEntries(port: MemorySettingsPort): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "memory.status",
            name = "Memory & personal skills status",
            category = "memory",
            description = "Status and counts of Mika's memories, personal skills, and task memories. Memory learning is always on for normal tasks.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Memory and skill learning are always enabled in Mika (no on/off switch). Use memory.clear_all if you want to erase all stored memory and skills.",
            aliases = listOf("memory", "skills_status"),
        ),
        read = { port.statusSummary() },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "memory.clear_all",
            name = "Clear all memory and personal skills",
            category = "memory",
            description = "IRREVERSIBLY delete all memories, task memories, personal skills, drafts, and learned app knowledge. Pass 'clear'. Requires explicit confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
            aliases = listOf("clear_memory", "wipe_memory", "delete_memory"),
        ),
        read = { port.statusSummary() },
        validate = { _, raw ->
            if (!raw.trim().equals("clear", ignoreCase = true)) {
                SettingValidation.Invalid("Pass 'clear' to wipe all memories and personal skills.")
            } else SettingValidation.Ok("clear")
        },
        confirmationSummary = { cur, _ ->
            "PERMANENTLY DELETE all saved memories, task memories, personal skills, and learned app knowledge ($cur). This cannot be undone."
        },
        write = {
            port.wipeAll()
            SettingActionResult(newDisplay = "cleared all memories and personal skills", skipReadBack = true)
        },
    ),
)

private fun personaEntries(store: PersonaStore): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "persona.active",
            name = "Active persona",
            category = "personas",
            description = "Active custom persona applied to Mika's responses. Pass persona ID, persona name, or 'none' for default Mika.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            aliases = listOf("active_persona", "persona"),
        ),
        read = {
            val active = store.active()
            active?.let { "${it.name} (${it.id})" } ?: "none (default Mika)"
        },
        choicesProvider = { listOf("none") + store.personas.value.map { it.name } },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.equals("none", ignoreCase = true) || t.equals("default", ignoreCase = true) || t.isEmpty()) {
                SettingValidation.Ok("none", displayValue = "none (default Mika)")
            } else {
                val p = findPersona(store, t)
                    ?: return@SettingEntry SettingValidation.Invalid("Persona '$t' not found. Available: ${(listOf("none") + store.personas.value.map { it.name }).joinToString(", ")}.")
                SettingValidation.Ok(p.id, displayValue = "${p.name} (${p.id})")
            }
        },
        write = { normalized ->
            if (normalized == "none") store.setActive(null) else store.setActive(normalized)
            val active = store.active()
            SettingActionResult(active?.let { "${it.name} (${it.id})" } ?: "none (default Mika)")
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "persona.list",
            name = "Saved personas",
            category = "personas",
            description = "List of all saved custom personas.",
            type = SettingType.Json,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Read-only list. Use persona.active, persona.create, or persona.delete.",
        ),
        read = {
            val activeId = store.activeId.value
            buildJsonArray {
                for (p in store.personas.value) {
                    add(buildJsonObject {
                        put("id", p.id)
                        put("name", p.name)
                        put("active", p.id == activeId)
                        if (p.description.isNotBlank()) put("description", p.description)
                    })
                }
            }.toString()
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "persona.create",
            name = "Create persona",
            category = "personas",
            description = "Create a new custom persona. Pass JSON {\"name\": \"...\", \"prompt\": \"...\", \"description\": \"...\", \"nickname\": \"...\"}.",
            type = SettingType.Json,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { "${store.personas.value.size}/${PersonaStore.MAX_PERSONAS} personas" },
        validate = { _, raw ->
            val obj = parseJsonObj(raw)
                ?: return@SettingEntry SettingValidation.Invalid("Expected JSON {\"name\": \"...\", \"prompt\": \"...\"}.")
            val name = obj.str("name")?.trim().orEmpty()
            val prompt = obj.str("prompt")?.trim().orEmpty()
            if (name.isEmpty()) return@SettingEntry SettingValidation.Invalid("Missing required 'name'.")
            if (prompt.isEmpty()) return@SettingEntry SettingValidation.Invalid("Missing required 'prompt'.")
            if (store.personas.value.size >= PersonaStore.MAX_PERSONAS) {
                return@SettingEntry SettingValidation.Invalid("Maximum persona count (${PersonaStore.MAX_PERSONAS}) reached.")
            }
            SettingValidation.Ok(raw.trim(), displayValue = "create persona '$name'")
        },
        write = { normalized ->
            val obj = parseJsonObj(normalized)!!
            val created = store.add(
                name = obj.str("name")!!.trim(),
                description = obj.str("description")?.trim().orEmpty(),
                prompt = obj.str("prompt")!!.trim(),
            ).getOrElse { e -> throw IllegalArgumentException(e.message ?: "Failed to create persona.") }
            val nick = obj.str("nickname")?.trim().orEmpty()
            if (nick.isNotEmpty()) {
                store.update(created.copy(nickname = nick))
            }
            SettingActionResult(newDisplay = "created '${created.name}' (${created.id})", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "persona.delete",
            name = "Delete persona",
            category = "personas",
            description = "Permanently delete a saved persona by ID or name. Requires confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
        ),
        read = { store.personas.value.joinToString(", ") { "${it.name} (${it.id})" }.ifBlank { "none" } },
        validate = { _, raw ->
            val p = findPersona(store, raw)
                ?: return@SettingEntry SettingValidation.Invalid("Persona '${raw.trim()}' not found.")
            SettingValidation.Ok(p.id, displayValue = "delete '${p.name}' (${p.id})")
        },
        confirmationSummary = { _, id ->
            val p = store.personas.value.firstOrNull { it.id == id }
            "Permanently delete persona '${p?.name ?: id}'."
        },
        write = { id ->
            val name = store.personas.value.firstOrNull { it.id == id }?.name ?: id
            store.delete(id)
            SettingActionResult(newDisplay = "deleted '$name'", skipReadBack = true)
        },
    ),
)

private fun findPersona(store: PersonaStore, ref: String): Persona? {
    val q = ref.trim()
    val all = store.personas.value
    return all.firstOrNull { it.id.equals(q, ignoreCase = true) }
        ?: all.firstOrNull { it.name.equals(q, ignoreCase = true) }
}

// ---------- Web Search & Browser ----------

private fun webSearchEntries(ws: WebSearchSettings): List<SettingEntry> = buildList {
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "web_search.enabled",
                name = "Web search tool enabled",
                category = "search",
                description = "Enable or disable Mika's web_search tool using the configured search provider.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
                aliases = listOf("web_search"),
            ),
            read = { ws.get().enabled.toString() },
            validate = { _, raw ->
                val b = SettingsRegistry.parseBoolean(raw)
                    ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
                val cur = ws.get()
                val next = cur.copy(enabled = b)
                val problem = next.problem
                if (problem != null) {
                    val hint = when (problem) {
                        WebSearchProvider.Problem.Key -> "API key is required for provider '${cur.provider.wire}' before enabling."
                        WebSearchProvider.Problem.Endpoint -> "Valid SearXNG endpoint URL is required before enabling."
                        WebSearchProvider.Problem.UnsupportedProvider -> "Google Search grounding requires a Gemini or Vertex AI main model."
                    }
                    SettingValidation.Invalid(hint)
                } else SettingValidation.Ok(b.toString())
            },
            write = { n ->
                val cur = ws.get()
                ws.set(cur.copy(enabled = n.toBoolean()))
                SettingActionResult(ws.get().enabled.toString())
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "web_search.provider",
                name = "Web search provider",
                category = "search",
                description = "Search backend used by web_search (${WebSearchProvider.entries.joinToString(", ") { it.wire }}).",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
                choices = WebSearchProvider.entries.map { it.wire },
            ),
            read = { ws.get().provider.wire },
            validate = { _, raw ->
                val prov = WebSearchProvider.of(raw.trim().lowercase(Locale.ROOT))
                    ?: return@SettingEntry SettingValidation.Invalid("Unknown search provider '${raw.trim()}'. Allowed: ${WebSearchProvider.entries.joinToString(", ") { it.wire }}.")
                val cur = ws.get()
                val next = cur.copy(provider = prov)
                if (next.problem != null) {
                    val hint = when (next.problem) {
                        WebSearchProvider.Problem.Key -> "Set web_search.api_key.${prov.wire} before selecting '${prov.wire}'."
                        WebSearchProvider.Problem.Endpoint -> "Set web_search.searxng_endpoint before selecting 'searxng' while search is enabled."
                        WebSearchProvider.Problem.UnsupportedProvider -> "Google grounding requires a Gemini or Vertex main model while search is enabled."
                        null -> ""
                    }
                    SettingValidation.Invalid(hint)
                } else SettingValidation.Ok(prov.wire)
            },
            write = { n ->
                val cur = ws.get()
                ws.set(cur.copy(provider = WebSearchProvider.of(n)!!))
                SettingActionResult(ws.get().provider.wire)
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "web_search.searxng_endpoint",
                name = "SearXNG instance endpoint",
                category = "search",
                description = "Base URL of your self-hosted SearXNG instance (JSON output enabled).",
                type = SettingType.String,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
            ),
            read = { ws.get().entries[WebSearchProvider.SearXNG]?.endpoint.orEmpty() },
            validate = { _, raw ->
                val t = raw.trim()
                if (t.isNotEmpty() && WebSearch.parseEndpoint(t) == null) {
                    SettingValidation.Invalid("Invalid SearXNG endpoint URL. Provide a valid http:// or https:// URL.")
                } else SettingValidation.Ok(t)
            },
            write = { n ->
                val cur = ws.get()
                val entry = (cur.entries[WebSearchProvider.SearXNG] ?: WebSearchEntry()).copy(endpoint = n)
                val next = cur.copy(entries = cur.entries + (WebSearchProvider.SearXNG to entry))
                if (next.problem != null) throw IllegalArgumentException("Cannot save endpoint while SearXNG is enabled with invalid configuration.")
                ws.set(next)
                SettingActionResult(ws.get().entries[WebSearchProvider.SearXNG]?.endpoint.orEmpty())
            },
        ),
    )

    for (prov in WebSearchProvider.entries.filter { it.takesKey }) {
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "web_search.api_key.${prov.wire}",
                    name = "Web search API key (${prov.wire})",
                    category = "credentials",
                    description = "API key for web search provider '${prov.wire}'. Never returned or echoed. Pass 'clear' to remove (requires confirmation).",
                    type = SettingType.Secret,
                    sensitivity = SettingSensitivity.Sensitive,
                    effect = SettingEffect.NextTask,
                ),
                read = { if (ws.get().entries[prov]?.apiKey.orEmpty().isNotBlank()) "set" else "not set" },
                effectiveSensitivity = { _, normalized ->
                    if (normalized == MCP_CLEAR_TOKEN) SettingSensitivity.Destructive else SettingSensitivity.Sensitive
                },
                confirmationSummary = { _, _ -> "Clear the stored API key for web search provider '${prov.wire}'." },
                validate = { _, raw ->
                    val t = raw.trim()
                    when {
                        t.isEmpty() -> SettingValidation.Invalid("API key cannot be empty. Pass 'clear' to remove it.")
                        t.equals("clear", ignoreCase = true) -> SettingValidation.Ok(MCP_CLEAR_TOKEN, displayValue = "clear")
                        else -> SettingValidation.Ok(t, displayValue = if (ws.get().entries[prov]?.apiKey.orEmpty().isNotBlank()) "key replaced" else "key set")
                    }
                },
                write = { normalized ->
                    val cur = ws.get()
                    val had = cur.entries[prov]?.apiKey.orEmpty().isNotBlank()
                    val nextKey = if (normalized == MCP_CLEAR_TOKEN) "" else normalized
                    val entry = (cur.entries[prov] ?: WebSearchEntry()).copy(apiKey = nextKey)
                    val disableIfRequired = nextKey.isEmpty() && cur.provider == prov && prov.keyRequired
                    val next = cur.copy(
                        enabled = if (disableIfRequired) false else cur.enabled,
                        provider = if (disableIfRequired) WebSearchProvider.You else cur.provider,
                        entries = cur.entries + (prov to entry),
                    )
                    ws.set(next)
                    SettingActionResult(
                        newDisplay = if (normalized == MCP_CLEAR_TOKEN) "cleared" else if (had) "key replaced" else "key set",
                        skipReadBack = true,
                    )
                },
            ),
        )
    }
}

private fun browserSearchEntry(store: SearchEngineStore): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "browser.search_engine",
        name = "Built-in browser search engine",
        category = "search",
        description = "Default search engine for Mika's built-in browser.",
        type = SettingType.Enum,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.Immediate,
        aliases = listOf("search_engine"),
    ),
    read = { store.choices.value.selected.id },
    choicesProvider = { store.choices.value.all.map { it.id } },
    validate = { _, raw ->
        val q = raw.trim()
        val match = store.choices.value.all.firstOrNull {
            it.id.equals(q, ignoreCase = true) || it.displayName.equals(q, ignoreCase = true)
        } ?: return@SettingEntry SettingValidation.Invalid(
            "Unknown search engine '$q'. Available: ${store.choices.value.all.joinToString(", ") { it.id }}.",
        )
        SettingValidation.Ok(match.id)
    },
    write = { id ->
        val match = store.choices.value.all.first { it.id == id }
        store.set(match)
        SettingActionResult(store.choices.value.selected.id)
    },
)

// ---------- Network Proxy, Sandbox, Plugins & Env Vars ----------

private fun netProxyEntry(store: NetProxyStore): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "network.proxy",
        name = "Network proxy",
        category = "network",
        description = "HTTP/HTTPS/SOCKS5 proxy URL (e.g. 'http://host:port' or 'socks5://host:port'; empty string or 'off' for direct connection). Credentials in proxy URLs are never displayed or logged.",
        type = SettingType.String,
        sensitivity = SettingSensitivity.Sensitive,
        effect = SettingEffect.Immediate,
        aliases = listOf("proxy", "net_proxy"),
    ),
    read = {
        val raw = store.get()
        if (raw.isBlank()) "off (direct)" else NetProxyStore.display(raw).ifBlank { "set (hidden)" }
    },
    validate = { _, raw ->
        val t = raw.trim()
        val normalized = if (t.equals("off", ignoreCase = true) || t.equals("none", ignoreCase = true) || t.equals("direct", ignoreCase = true)) "" else t
        if (!NetProxyStore.valid(normalized)) {
            SettingValidation.Invalid("Invalid proxy URL. Expected empty/'off' or http://, https://, socks5://, or socks5h:// host:port (without path).")
        } else {
            val safe = if (normalized.isEmpty()) "off (direct)" else NetProxyStore.display(normalized).ifBlank { "proxy set" }
            SettingValidation.Ok(normalized, displayValue = safe)
        }
    },
    write = { normalized ->
        store.set(normalized)
        val safe = if (normalized.isEmpty()) "off (direct)" else NetProxyStore.display(normalized).ifBlank { "proxy set" }
        SettingActionResult(newDisplay = safe, skipReadBack = true)
    },
)

private fun sandboxEntries(port: SandboxSettingsPort): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "sandbox.status",
            name = "Compute & file sandbox status",
            category = "sandbox",
            description = "Current state of Mika's Linux script/file runtime.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Read-only runtime status. Use sandbox.network_allowed, sandbox.clear_workspaces, or sandbox.reset_runtime.",
        ),
        read = { port.statusSummary() },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "sandbox.network_allowed",
            name = "Allow sandbox scripts network access",
            category = "sandbox",
            description = "Allow commands and scripts inside Mika's file/compute sandbox to access the internet. Enabling requires confirmation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            aliases = listOf("container_network", "sandbox_network"),
        ),
        read = { if (!port.supported()) "unsupported" else port.networkAllowed().toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ -> "Allow scripts inside Mika's sandbox to make outbound network/internet connections." },
        validate = { _, raw ->
            if (!port.supported()) return@SettingEntry SettingValidation.Blocked("Sandbox runtime is not supported on this device.")
            val b = SettingsRegistry.parseBoolean(raw) ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
            SettingValidation.Ok(b.toString())
        },
        write = { n -> port.setNetworkAllowed(n.toBoolean()); SettingActionResult(port.networkAllowed().toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "sandbox.clear_workspaces",
            name = "Clear all idle sandbox workspaces",
            category = "sandbox",
            description = "Permanently delete files in all idle conversation/project sandbox workspaces. Pass 'clear'. Requires confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
        ),
        read = { port.statusSummary() },
        validate = { _, raw ->
            if (!raw.trim().equals("clear", ignoreCase = true)) SettingValidation.Invalid("Pass 'clear' to clear idle workspaces.")
            else SettingValidation.Ok("clear")
        },
        confirmationSummary = { _, _ -> "Permanently delete all files stored in idle sandbox workspaces. Active running tasks are skipped." },
        write = {
            val count = port.clearWorkspaces()
            SettingActionResult(newDisplay = "cleared $count workspace(s)", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "sandbox.reset_runtime",
            name = "Reset sandbox runtime",
            category = "sandbox",
            description = "Wipe and reinstall the entire sandbox Linux runtime. Pass 'reset'. Requires confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.Immediate,
        ),
        read = { port.statusSummary() },
        validate = { _, raw ->
            if (!port.supported()) return@SettingEntry SettingValidation.Blocked("Sandbox runtime is not supported on this device.")
            if (!raw.trim().equals("reset", ignoreCase = true)) SettingValidation.Invalid("Pass 'reset' to wipe and reinstall the sandbox runtime.")
            else SettingValidation.Ok("reset")
        },
        confirmationSummary = { _, _ -> "Wipe installed packages and reinstall Mika's sandbox runtime from scratch." },
        write = {
            port.resetRuntime()
            SettingActionResult(newDisplay = "runtime reset triggered (${port.statusSummary()})", skipReadBack = true)
        },
    ),
)

private fun pluginEntries(port: PluginsSettingsPort): List<SettingEntry> = buildList {
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "plugins.list",
                name = "Installed plugins",
                category = "plugins",
                description = "All installed Mika plugins with ID, name, version, and enabled state.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.ReadOnly,
                effect = SettingEffect.ReadOnly,
                readOnlyReason = "Read-only list. Use plugin.<id>.enabled or plugins.uninstall to manage installed plugins.",
                aliases = listOf("plugins"),
            ),
            read = {
                buildJsonArray {
                    for (p in port.list()) {
                        add(buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("version", p.version)
                            put("enabled", p.enabled)
                        })
                    }
                }.toString()
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "plugins.uninstall",
                name = "Uninstall plugin",
                category = "plugins",
                description = "Permanently uninstall a plugin by ID or name. Requires confirmation.",
                type = SettingType.Action,
                sensitivity = SettingSensitivity.Destructive,
                effect = SettingEffect.NextTask,
            ),
            read = { port.list().joinToString(", ") { "${it.name} (${it.id})" }.ifBlank { "none" } },
            validate = { _, raw ->
                val q = raw.trim()
                val p = port.list().firstOrNull { it.id.equals(q, ignoreCase = true) || it.name.equals(q, ignoreCase = true) }
                    ?: return@SettingEntry SettingValidation.Invalid("Plugin '$q' not found.")
                SettingValidation.Ok(p.id, displayValue = "uninstall ${p.name} (${p.id})")
            },
            confirmationSummary = { _, id ->
                val p = port.list().firstOrNull { it.id == id }
                "Permanently uninstall plugin '${p?.name ?: id}' ($id) and remove its files."
            },
            write = { id ->
                val name = port.list().firstOrNull { it.id == id }?.name ?: id
                if (!port.uninstall(id)) throw IllegalArgumentException("Failed to uninstall plugin '$id'.")
                SettingActionResult(newDisplay = "uninstalled '$name' ($id)", skipReadBack = true)
            },
        ),
    )

    for (p in port.list()) {
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "plugin.${p.id}.enabled",
                    name = "Plugin '${p.name}' enabled",
                    category = "plugins",
                    description = "Enable or disable plugin '${p.name}' (${p.id}).",
                    type = SettingType.Boolean,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                ),
                read = { port.list().firstOrNull { it.id == p.id }?.enabled?.toString() ?: "uninstalled" },
                write = { n ->
                    if (!port.setEnabled(p.id, n.toBoolean())) throw IllegalArgumentException("Plugin '${p.id}' not found.")
                    SettingActionResult(port.list().firstOrNull { it.id == p.id }?.enabled?.toString() ?: n)
                },
            ),
        )
    }
}

private fun envVarEntries(store: EnvVarStore): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "env_vars.list",
            name = "Plugin environment variables (names only)",
            category = "credentials",
            description = "Names of configured plugin environment variables. Values are never exposed because they may hold secrets.",
            type = SettingType.Json,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Read-only list (values hidden). Use env_vars.set or env_vars.remove.",
        ),
        read = {
            buildJsonObject {
                for (k in store.all().keys.sorted()) put(k, "set")
            }.toString()
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "env_vars.set",
            name = "Set plugin environment variable",
            category = "credentials",
            description = "Set or replace a plugin environment variable. Pass JSON {\"key\": \"NAME\", \"value\": \"...\"}. Value is never echoed.",
            type = SettingType.Secret,
            sensitivity = SettingSensitivity.Sensitive,
            effect = SettingEffect.NextTask,
        ),
        read = { "${store.all().size} variable(s) set" },
        validate = { _, raw ->
            val obj = parseJsonObj(raw)
                ?: return@SettingEntry SettingValidation.Invalid("Expected JSON {\"key\": \"VAR_NAME\", \"value\": \"...\"}.")
            val k = obj.str("key")?.trim().orEmpty()
            val v = obj.str("value")
            if (k.isEmpty() || !k.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' }) {
                return@SettingEntry SettingValidation.Invalid("Invalid env var name '$k'. Use letters, digits, and underscores.")
            }
            if (v.isNullOrEmpty()) return@SettingEntry SettingValidation.Invalid("Value cannot be empty; use env_vars.remove to delete a variable.")
            val had = k in store.all()
            SettingValidation.Ok(raw.trim(), displayValue = if (had) "key replaced ($k)" else "key set ($k)")
        },
        write = { normalized ->
            val obj = parseJsonObj(normalized)!!
            val k = obj.str("key")!!.trim()
            val v = obj.str("value")!!
            val had = k in store.all()
            store.set(k, v)
            SettingActionResult(newDisplay = if (had) "key replaced ($k)" else "key set ($k)", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "env_vars.remove",
            name = "Remove plugin environment variable",
            category = "credentials",
            description = "Delete a plugin environment variable by name. Requires confirmation.",
            type = SettingType.Action,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.NextTask,
        ),
        read = { store.all().keys.sorted().joinToString(", ").ifBlank { "none" } },
        validate = { _, raw ->
            val k = raw.trim()
            if (k !in store.all()) SettingValidation.Invalid("Environment variable '$k' is not set.")
            else SettingValidation.Ok(k)
        },
        confirmationSummary = { _, k -> "Delete plugin environment variable '$k'." },
        write = { k ->
            store.remove(k)
            SettingActionResult(newDisplay = "removed '$k'", skipReadBack = true)
        },
    ),
)

// ---------- Appearance, Language & Floating Capsule ----------

private fun appearanceEntries(flags: FeatureFlags, mediaSkin: MediaSkinPort?): List<SettingEntry> = buildList {
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.theme_mode",
                name = "Appearance theme",
                category = "appearance",
                description = "App light/dark theme: 'system', 'light', or 'dark'.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = listOf("system", "light", "dark"),
                aliases = listOf("appearance", "theme", "theme_mode", "dark_mode"),
            ),
            read = { flags.themeMode().name.lowercase(Locale.ROOT) },
            write = { n ->
                val mode = ThemeMode.entries.first { it.name.equals(n, ignoreCase = true) }
                flags.setThemeMode(mode)
                SettingActionResult(flags.themeMode().name.lowercase(Locale.ROOT))
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.accent_color",
                name = "Accent color",
                category = "appearance",
                description = "Accent color palette for chat UI: blue, indigo, purple, pink, teal, or graphite.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = ThemeAccent.entries.map { it.name.lowercase(Locale.ROOT) },
                aliases = listOf("accent_color", "accent"),
            ),
            read = { flags.themeAccent().name.lowercase(Locale.ROOT) },
            write = { n ->
                val accent = ThemeAccent.entries.first { it.name.equals(n, ignoreCase = true) }
                flags.setThemeAccent(accent)
                SettingActionResult(flags.themeAccent().name.lowercase(Locale.ROOT))
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.skin_scrim",
                name = "Background image scrim opacity (%)",
                category = "appearance",
                description = "Overlay opacity over custom background image (${SkinSpec.MIN_SCRIM}..${SkinSpec.MAX_SCRIM}%).",
                type = SettingType.Integer,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                range = "${SkinSpec.MIN_SCRIM}..${SkinSpec.MAX_SCRIM}",
            ),
            read = { flags.skin().scrim.toString() },
            validate = { _, raw ->
                val v = raw.trim().toIntOrNull()
                when {
                    v == null -> SettingValidation.Invalid("Expected an integer between ${SkinSpec.MIN_SCRIM} and ${SkinSpec.MAX_SCRIM}.")
                    v !in SkinSpec.MIN_SCRIM..SkinSpec.MAX_SCRIM ->
                        SettingValidation.Invalid("Scrim opacity must be between ${SkinSpec.MIN_SCRIM} and ${SkinSpec.MAX_SCRIM}.")
                    else -> SettingValidation.Ok(v.toString())
                }
            },
            write = { n ->
                flags.setSkin(flags.skin().copy(scrim = n.toInt()))
                SettingActionResult(flags.skin().scrim.toString())
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.skin_blur",
                name = "Background image blur",
                category = "appearance",
                description = "Blur intensity for custom background image: 'off', 'light', or 'strong'.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = SkinBlur.entries.map { it.name.lowercase(Locale.ROOT) },
            ),
            read = { flags.skin().blur.name.lowercase(Locale.ROOT) },
            write = { n ->
                val blur = SkinBlur.entries.first { it.name.equals(n, ignoreCase = true) }
                flags.setSkin(flags.skin().copy(blur = blur))
                SettingActionResult(flags.skin().blur.name.lowercase(Locale.ROOT))
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.skin_focus",
                name = "Background image vertical focus",
                category = "appearance",
                description = "Vertical crop position for custom background image (-1.0 top to 1.0 bottom).",
                type = SettingType.Decimal,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                range = "-1.0..1.0",
            ),
            read = { flags.skin().focus.toString() },
            validate = { _, raw ->
                val v = raw.trim().toFloatOrNull()
                when {
                    v == null || !v.isFinite() -> SettingValidation.Invalid("Expected a decimal between -1.0 and 1.0.")
                    v < -1f || v > 1f -> SettingValidation.Invalid("Focus must be between -1.0 and 1.0.")
                    else -> SettingValidation.Ok(v.toString())
                }
            },
            write = { n ->
                flags.setSkin(flags.skin().copy(focus = n.toFloat()))
                SettingActionResult(flags.skin().focus.toString())
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "appearance.skin_accent_from_image",
                name = "Accent color follows background image",
                category = "appearance",
                description = "Automatically derive accent color from custom background image.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
            ),
            read = { flags.skin().accentFromImage.toString() },
            write = { n ->
                flags.setSkin(flags.skin().copy(accentFromImage = n.toBoolean()))
                SettingActionResult(flags.skin().accentFromImage.toString())
            },
        ),
    )
    mediaSkin?.let { ms ->
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "appearance.background_image",
                    name = "Custom background image",
                    category = "appearance",
                    description = "Status of custom background image. Picking a new image requires the system photo picker in Settings > Language & Appearance; pass 'clear' to restore solid color.",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                    choices = listOf("clear"),
                ),
                read = { if (ms.hasBackgroundImage()) "custom image set" else "solid color (none)" },
                validate = { _, raw ->
                    if (!raw.trim().equals("clear", ignoreCase = true)) {
                        SettingValidation.Blocked("Choosing a new background image requires the Android photo picker in Settings > Language & Appearance. Pass 'clear' to restore solid color.")
                    } else SettingValidation.Ok("clear")
                },
                write = {
                    ms.clearBackgroundImage()
                    SettingActionResult("solid color (none)")
                },
            ),
        )
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "appearance.custom_logo",
                    name = "Custom Mika logo",
                    category = "appearance",
                    description = "Status of custom app logo. Picking a new logo requires Settings > Language & Appearance; pass 'clear' to restore the default logo.",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                    choices = listOf("clear"),
                ),
                read = { if (ms.hasCustomLogo()) "custom logo set" else "default logo" },
                validate = { _, raw ->
                    if (!raw.trim().equals("clear", ignoreCase = true)) {
                        SettingValidation.Blocked("Choosing a new logo image requires the Android photo picker in Settings > Language & Appearance. Pass 'clear' to restore the default logo.")
                    } else SettingValidation.Ok("clear")
                },
                write = {
                    ms.clearCustomLogo()
                    SettingActionResult("default logo")
                },
            ),
        )
    }
}

private fun languageEntry(port: LanguageSettingsPort): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "language.app_language",
        name = "App language",
        category = "language",
        description = "Mika interface language ('system' or BCP-47 tag: ${AppLanguage.entries.mapNotNull { it.tag }.joinToString(", ")}).",
        type = SettingType.Enum,
        sensitivity = SettingSensitivity.Normal,
        effect = if (port.takesEffectImmediately()) SettingEffect.Immediate else SettingEffect.AppRestart,
        choices = AppLanguage.entries.map { it.tag ?: "system" },
        aliases = listOf("language", "app_language", "locale"),
    ),
    read = { port.current().tag ?: "system" },
    validate = { _, raw ->
        val q = raw.trim()
        val match = AppLanguage.entries.firstOrNull { lang ->
            (lang == AppLanguage.System && q.equals("system", ignoreCase = true)) ||
                (lang.tag != null && lang.tag.equals(q, ignoreCase = true)) ||
                lang.name.equals(q, ignoreCase = true)
        } ?: return@SettingEntry SettingValidation.Invalid(
            "Unknown language '$q'. Allowed: ${AppLanguage.entries.joinToString(", ") { it.tag ?: "system" }}.",
        )
        SettingValidation.Ok(match.tag ?: "system")
    },
    write = { normalized ->
        val lang = if (normalized == "system") AppLanguage.System else AppLanguage.fromTag(normalized)
        port.set(lang)
        val effect = if (port.takesEffectImmediately()) SettingEffect.Immediate else SettingEffect.AppRestart
        SettingActionResult(
            newDisplay = lang.tag ?: "system",
            effect = effect,
            note = if (effect == SettingEffect.AppRestart) "Restart Mika for the new language to apply everywhere on this Android version." else null,
            skipReadBack = true,
        )
    },
)

private fun capsuleEntries(flags: FeatureFlags, tile: CapsuleTilePort?): List<SettingEntry> = buildList {
    // 只允许内置入口。已有常用任务和小应用的编号只可保留或重排，不接受模型编造的编号。
    fun shortcuts() = flags.capsuleSlots().joinToString(",", transform = CapsuleLauncher::key)
    fun parseShortcuts(value: String): List<LaunchSlot>? {
        val current = flags.capsuleSlots().filter { it.entry.hasId }.associateBy(CapsuleLauncher::key)
        val slots = value.split(',').map { token ->
            val key = token.trim()
            current[key] ?: LaunchEntry.entries.singleOrNull { !it.hasId && it.name.equals(key, ignoreCase = true) }
                ?.let { LaunchSlot(it) } ?: return null
        }
        return slots.takeIf { it.size in 1..CapsuleLauncher.MAX_SLOTS && it.distinct().size == it.size }
    }
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.shortcuts",
                name = "Floating capsule shortcuts",
                category = "capsule",
                description = "Replace the shortcut list with 1 to 4 distinct comma-separated entries. " +
                    "Built-ins: ${LaunchEntry.entries.filterNot { it.hasId }.joinToString()}. " +
                    "Keep existing Saved or MiniApp keys verbatim to retain them.",
                type = SettingType.String,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
            ),
            read = ::shortcuts,
            validate = { _, raw ->
                val slots = parseShortcuts(raw)
                    ?: return@SettingEntry SettingValidation.Invalid("Expected 1 to 4 different available capsule shortcuts.")
                SettingValidation.Ok(slots.joinToString(",", transform = CapsuleLauncher::key))
            },
            write = { normalized ->
                val slots = checkNotNull(parseShortcuts(normalized)) { "The available shortcuts changed." }
                flags.setCapsuleSlots(slots)
                check(flags.capsuleSlots() == slots) { "Capsule shortcut update could not be verified." }
                SettingActionResult(shortcuts())
            },
        ),
    )

    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.mode",
                name = "Floating capsule display mode",
                category = "capsule",
                description = "When to show Mika's floating capsule overlay: 'off', 'duringtasks', or 'always'.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = listOf("off", "duringtasks", "always"),
                aliases = listOf("capsule", "floating_capsule"),
            ),
            read = { flags.capsuleMode().name.lowercase(Locale.ROOT) },
            write = { n ->
                val mode = CapsuleMode.entries.first { it.name.equals(n, ignoreCase = true) }
                flags.setCapsuleMode(mode)
                SettingActionResult(flags.capsuleMode().name.lowercase(Locale.ROOT))
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.idle_opacity",
                name = "Floating capsule idle opacity (%)",
                category = "capsule",
                description = "Idle opacity percentage of the floating capsule: 20, 40, 70, or 100.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = CapsuleIdleOpacity.entries.map { it.percent.toString() },
            ),
            read = { flags.capsuleIdleOpacity().percent.toString() },
            write = { n ->
                val op = CapsuleIdleOpacity.entries.first { it.percent.toString() == n }
                flags.setCapsuleIdleOpacity(op)
                SettingActionResult(flags.capsuleIdleOpacity().percent.toString())
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.card_scale",
                name = "Floating capsule card scale (%)",
                category = "capsule",
                description = "Scale percentage for expanded capsule cards: 85, 100, 115, or 130.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
                choices = CapsuleCardScale.entries.map { it.percent.toString() },
            ),
            read = { flags.capsuleCardScale().percent.toString() },
            write = { n ->
                val sc = CapsuleCardScale.entries.first { it.percent.toString() == n }
                flags.setCapsuleCardScale(sc)
                SettingActionResult(flags.capsuleCardScale().percent.toString())
            },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.hide_at_edge",
                name = "Hide capsule at screen edge",
                category = "capsule",
                description = "Tuck the floating capsule partially off the screen edge when idle.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
            ),
            read = { flags.capsuleHideAtEdge().toString() },
            write = { n -> flags.setCapsuleHideAtEdge(n.toBoolean()); SettingActionResult(flags.capsuleHideAtEdge().toString()) },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.hide_fullscreen",
                name = "Hide capsule in fullscreen apps",
                category = "capsule",
                description = "Automatically hide the floating capsule in fullscreen games and videos.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
            ),
            read = { flags.capsuleHideFullscreen().toString() },
            write = { n -> flags.setCapsuleHideFullscreen(n.toBoolean()); SettingActionResult(flags.capsuleHideFullscreen().toString()) },
        ),
    )
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "capsule.hold_to_talk",
                name = "Capsule hold-to-talk",
                category = "capsule",
                description = "Long-press the floating capsule to start voice input.",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.Immediate,
            ),
            read = { flags.capsuleHoldToTalk().toString() },
            write = { n -> flags.setCapsuleHoldToTalk(n.toBoolean()); SettingActionResult(flags.capsuleHoldToTalk().toString()) },
        ),
    )
    tile?.let { t ->
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "capsule.quick_settings_tile",
                    name = "Floating capsule Quick Settings tile",
                    category = "capsule",
                    description = "Expose Mika's floating capsule toggle in Android Quick Settings.",
                    type = SettingType.Boolean,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                ),
                read = { t.isAvailable().toString() },
                write = { n -> t.setAvailable(n.toBoolean()); SettingActionResult(t.isAvailable().toString()) },
            ),
        )
    }
}

// ---------- Updates & Developer Options ----------

private fun updateEntries(port: UpdatesSettingsPort): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "updates.status",
            name = "App version & update status",
            category = "updates",
            description = "Current Mika version, versionCode, latest checked update, and auto-update status. Update source repository, applicationId, and release signing are immutable and not configurable.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "App version, update source, and fork auto-update guard are immutable.",
            aliases = listOf("version", "updates", "auto_update"),
        ),
        read = { port.statusSummary() },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "updates.mirrors_enabled",
            name = "Update download mirrors enabled",
            category = "updates",
            description = "Whether configured GitHub download mirrors are used when checking/downloading updates.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { port.mirrorsEnabled().toString() },
        write = { n -> port.setMirrorsEnabled(n.toBoolean()); SettingActionResult(port.mirrorsEnabled().toString()) },
    ),
)

private fun developerEntries(port: DeveloperSettingsPort): List<SettingEntry> {
    val devSensitivity = if (port.supportedBuild) SettingSensitivity.Normal else SettingSensitivity.ReadOnly
    val devEffect = if (port.supportedBuild) SettingEffect.NextTask else SettingEffect.ReadOnly
    val roReason = if (port.supportedBuild) null else "Developer options are only modifiable on debug/perf builds, not release builds."

    return listOf(
        SettingEntry(
            definition = SettingDefinition(
                id = "developer.deep_links",
                name = "Experimental deep links",
                category = "developer",
                description = "Enable experimental deep-link navigation optimization.",
                type = SettingType.Boolean,
                sensitivity = devSensitivity,
                effect = devEffect,
                readOnlyReason = roReason,
            ),
            read = { port.deepLinks().toString() },
            write = { n -> port.setDeepLinks(n.toBoolean()); SettingActionResult(port.deepLinks().toString()) },
        ),
        SettingEntry(
            definition = SettingDefinition(
                id = "developer.detailed_traces",
                name = "Detailed run traces",
                category = "developer",
                description = "Capture detailed diagnostic run traces (debug/perf builds only).",
                type = SettingType.Boolean,
                sensitivity = devSensitivity,
                effect = devEffect,
                readOnlyReason = roReason,
            ),
            read = { port.detailedTraces().toString() },
            write = { n -> port.setDetailedTraces(n.toBoolean()); SettingActionResult(port.detailedTraces().toString()) },
        ),
        SettingEntry(
            definition = SettingDefinition(
                id = "developer.trace_limit_mib",
                name = "Detailed trace storage limit (MiB)",
                category = "developer",
                description = "Maximum disk budget in MiB for detailed run traces.",
                type = SettingType.Integer,
                sensitivity = devSensitivity,
                effect = if (port.supportedBuild) SettingEffect.Immediate else SettingEffect.ReadOnly,
                range = "1..4096",
                readOnlyReason = roReason,
            ),
            read = { port.traceLimitMiB().toString() },
            validate = { _, raw ->
                val v = raw.trim().toIntOrNull()
                when {
                    v == null || v !in 1..4096 -> SettingValidation.Invalid("Expected an integer between 1 and 4096 MiB.")
                    else -> SettingValidation.Ok(v.toString())
                }
            },
            write = { n -> port.setTraceLimitMiB(n.toInt()); SettingActionResult(port.traceLimitMiB().toString()) },
        ),
        SettingEntry(
            definition = SettingDefinition(
                id = "developer.vision_grounding_verified",
                name = "Vision grounding verified override",
                category = "developer",
                description = "Mark the active vision model's coordinate grounding as verified (debug/perf builds).",
                type = SettingType.Boolean,
                sensitivity = devSensitivity,
                effect = devEffect,
                readOnlyReason = roReason,
            ),
            read = { port.visionGroundingVerified()?.toString() ?: "no vision model" },
            validate = { _, raw ->
                if (port.visionGroundingVerified() == null) {
                    return@SettingEntry SettingValidation.Invalid("No vision model is currently configured.")
                }
                val b = SettingsRegistry.parseBoolean(raw) ?: return@SettingEntry SettingValidation.Invalid("Expected boolean (true/false).")
                SettingValidation.Ok(b.toString())
            },
            write = { n ->
                port.setVisionGroundingVerified(n.toBoolean())
                SettingActionResult(port.visionGroundingVerified()?.toString() ?: n)
            },
        ),
    )
}
