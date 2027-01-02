package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Concurrency
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Locale

/**
 * Unified self-configuration port backed by [SettingsRegistry].
 *
 * Exposes read/search/get/set access over Mika's settings registry while enforcing:
 * - validation on every write;
 * - secret protection (keys/tokens never returned, echoed, or logged);
 * - explicit interactive confirmation for destructive or costly changes;
 * - read-only & guardrail restrictions (cannot disable safety confirmations or modify immutable metadata).
 */
interface SelfConfig {
    /** Distinct category names available in the registry. */
    fun categories(): List<String> = options().map { "general" }.distinct()

    /** List all settings, optionally filtered by [category]. */
    fun list(category: String? = null): List<SettingSnapshot> = options().map { o ->
        SettingSnapshot(
            definition = SettingDefinition(
                id = o.key,
                name = o.label,
                category = "general",
                description = o.label,
                type = if (o.choices.isNotEmpty()) SettingType.Enum else SettingType.String,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
                choices = o.choices,
            ),
            currentValue = o.value,
            choices = o.choices,
        )
    }

    /** Search settings by keyword/phrase across IDs, aliases, names, categories, and descriptions. */
    fun search(query: String, limit: Int = 25): List<SettingSnapshot> {
        val q = query.trim().lowercase(Locale.ROOT)
        val all = list()
        if (q.isEmpty()) return all.take(limit.coerceIn(1, 50))
        return all.filter { s ->
            s.definition.id.lowercase(Locale.ROOT).contains(q) ||
                s.definition.name.lowercase(Locale.ROOT).contains(q) ||
                s.definition.description.lowercase(Locale.ROOT).contains(q)
        }.take(limit.coerceIn(1, 50))
    }

    /** Get a single setting snapshot by exact ID or alias. */
    fun get(id: String): SettingSnapshot? {
        val target = id.trim().lowercase(Locale.ROOT)
        return list().firstOrNull { snap ->
            snap.definition.id.lowercase(Locale.ROOT) == target ||
                snap.definition.aliases.any { it.lowercase(Locale.ROOT) == target }
        }
    }

    /**
     * Validate and apply a setting change.
     * Destructive/costly changes MUST return [SettingWriteOutcome.ConfirmationRequired] when
     * [confirmed] is false and MUST NOT modify state until confirmed by the user.
     */
    fun apply(
        id: String,
        value: String,
        confirmed: Boolean = false,
        source: String = "chat",
    ): SettingWriteOutcome {
        val current = get(id) ?: return SettingWriteOutcome.NotFound(id)
        val problem = set(current.definition.id, value)
        if (problem != null) return SettingWriteOutcome.Invalid(current.definition.id, current.definition.name, problem)
        val updated = get(current.definition.id)?.currentValue ?: value
        return SettingWriteOutcome.Applied(
            id = current.definition.id,
            name = current.definition.name,
            category = current.definition.category,
            sensitivity = current.definition.sensitivity,
            oldDisplay = current.currentValue,
            newDisplay = updated,
            effect = current.definition.effect,
            confirmed = confirmed,
        )
    }

    /** Record when the user declines or cannot answer a destructive confirmation prompt. */
    fun recordConfirmationDenied(id: String, value: String, source: String = "chat") {}

    /** Legacy compatibility: flat option list. */
    fun options(): List<Option> = list().map { snap ->
        Option(snap.definition.id, snap.definition.name, snap.currentValue, snap.choices)
    }

    /** Legacy compatibility: returns null on success, error message otherwise. */
    fun set(key: String, value: String): String? = when (val out = apply(key, value, confirmed = false)) {
        is SettingWriteOutcome.Applied -> null
        is SettingWriteOutcome.ConfirmationRequired -> "Confirmation required: ${out.summary}"
        is SettingWriteOutcome.Invalid -> out.reason
        is SettingWriteOutcome.Blocked -> out.reason
        is SettingWriteOutcome.NotFound -> "Unknown setting: ${out.id}"
    }

    data class Option(val key: String, val label: String, val value: String, val choices: List<String> = emptyList())
}

const val SETTINGS_LIST = "settings_list"
const val SETTINGS_SEARCH = "settings_search"
const val SETTINGS_GET = "settings_get"
const val SETTINGS_SET = "settings_set"

private fun port(ctx: ToolContext): SelfConfig =
    ctx.config.selfConfig ?: error("settings tools are not offered in this run")

private fun JsonObjectBuilder.putSnapshot(snap: SettingSnapshot, detailed: Boolean) {
    val def = snap.definition
    put("id", def.id)
    put("name", def.name)
    put("category", def.category)
    put("type", def.type.wire)
    put("sensitivity", def.sensitivity.wire)
    put("effect", def.effect.wire)
    put("value", snap.currentValue)
    if (detailed) {
        put("description", def.description)
        if (def.aliases.isNotEmpty()) putJsonArray("aliases") { def.aliases.forEach { add(it) } }
        def.range?.let { put("range", it) }
        def.readOnlyReason?.let { put("read_only_reason", it) }
    }
    if (snap.choices.isNotEmpty()) putJsonArray("choices") { snap.choices.forEach { add(it) } }
    snap.note?.takeIf { it.isNotBlank() }?.let { put("note", it) }
}

/** List Mika's settings registry (all categories or a single category). Read-only. */
internal object SettingsList : AgentTool {
    override val verb = Verb.SettingsList
    override val label = "查看设置"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) =
        ctx.config.selfConfig != null && ctx.config.selfConfig !is WriteOnlySelfConfig

    override val def = ToolDef(
        SETTINGS_LIST,
        Prompts.tool(SETTINGS_LIST),
        mapOf(
            "category" to str("Optional category filter (e.g. models, credentials, mcp, schedules, phone, access, appearance, language, capsule, voice, calls, channels, proactive, memory, personas, search, network, sandbox, plugins, updates, developer). Omit to list all."),
        ),
        emptyList(),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val cfg = port(ctx)
        val category = a.str("category")
        val items = cfg.list(category)
        val categories = cfg.categories()
        return ok {
            putJsonArray("categories") { categories.forEach { add(it) } }
            if (category != null) put("category", category)
            put("count", items.size)
            putJsonArray("settings") {
                items.forEach { snap -> addJsonObject { putSnapshot(snap, detailed = category != null) } }
            }
        }
    }
}

/** Search Mika's settings registry by keyword or phrase. Read-only. */
internal object SettingsSearch : AgentTool {
    override val verb = Verb.SettingsSearch
    override val label = "搜索设置"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) =
        ctx.config.selfConfig != null && ctx.config.selfConfig !is WriteOnlySelfConfig

    override val def = ToolDef(
        SETTINGS_SEARCH,
        Prompts.tool(SETTINGS_SEARCH),
        mapOf(
            "query" to str("Keywords to match against setting IDs, names, descriptions, categories, and choices."),
            "limit" to int("Maximum number of results to return (1-50, default 20).", min = 1, max = 50),
        ),
        listOf("query"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val query = a.str("query") ?: return fail("missing_query", "Provide a search query.")
        val limit = a.int("limit", 1, 50) ?: 20
        val matches = port(ctx).search(query, limit)
        return ok {
            put("query", query)
            put("count", matches.size)
            putJsonArray("settings") {
                matches.forEach { snap -> addJsonObject { putSnapshot(snap, detailed = true) } }
            }
        }
    }
}

/** Read a single setting's exact metadata, current value, allowed choices, sensitivity, and effect timing. Read-only. */
internal object SettingsGet : AgentTool {
    override val verb = Verb.SettingsGet
    override val label = "读取设置"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) =
        ctx.config.selfConfig != null && ctx.config.selfConfig !is WriteOnlySelfConfig

    override val def = ToolDef(
        SETTINGS_GET,
        Prompts.tool(SETTINGS_GET),
        mapOf(
            "id" to str("The setting ID from settings_list or settings_search."),
        ),
        listOf("id"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("id") ?: a.str("key") ?: return fail("missing_id", "Provide the setting id from settings_list or settings_search.")
        val snap = port(ctx).get(id)
            ?: return fail("not_found", "Unknown setting '$id'. Use settings_search or settings_list to find valid setting IDs.")
        return ok { putSnapshot(snap, detailed = true) }
    }
}

/**
 * Change one setting in Mika's registry.
 *
 * Notice there is intentionally NO `confirmed` tool parameter: the LLM can never self-approve
 * destructive or costly changes. When the registry returns [SettingWriteOutcome.ConfirmationRequired],
 * this tool asks the human directly via [ToolContext.ask] and only commits on an explicit positive reply.
 */
internal object SettingsSet : AgentTool {
    override val verb = Verb.SettingsSet
    override val label = "改设置"
    override val risk = Risk.Write
    /** Does not touch device screen; modifies Mika's own configuration. */
    override val offScreen = true

    override fun available(ctx: ToolContext) = ctx.config.selfConfig != null && ctx.config.selfConfig !is ReadOnlySelfConfig

    override val def = ToolDef(
        SETTINGS_SET,
        Prompts.tool(SETTINGS_SET),
        mapOf(
            "id" to str("The setting ID from settings_list, settings_search, or settings_get."),
            "value" to str("The new value matching the setting's type, choices, or JSON format."),
        ),
        listOf("id", "value"),
    )

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val id = a.str("id") ?: a.str("key")
            ?: return fail("missing_id", "Give the setting id from settings_list or settings_search.")
        val value = a.str("value", min = 0)
            ?: return fail("missing_value", "Give the new value.")
        val cfg = port(ctx)
        val source = auditSource(ctx)
        val canonicalId = cfg.get(id)?.definition?.id ?: id
        if (ctx.fixTracker.fixCount(canonicalId) >= ctx.fixTracker.maxFixAttempts) {
            return fail(
                "fix_limit_reached",
                "Fix attempt limit reached (${ctx.fixTracker.fixCount(canonicalId)}/${ctx.fixTracker.maxFixAttempts}) for '$canonicalId' in this run. " +
                    "Stop retrying and report honestly what was tried and what remains broken.",
            )
        }

        // Main-model verification waits for a network probe inside the synchronous registry.
        // Interrupt that wait if the task is cancelled, before the registry commits the switch.
        fun applySetting() = cfg.apply(id, value, confirmed = false, source = source)
        val first = if (canonicalId == "model.main") {
            runInterruptible(Dispatchers.IO) { applySetting() }
        } else applySetting()
        return when (first) {
            is SettingWriteOutcome.Applied -> {
                val attempt = ctx.fixTracker.recordFixAttempt(canonicalId, value) as AttemptDecision.Allowed
                appliedExecution(first, attempt)
            }
            is SettingWriteOutcome.Invalid -> {
                ctx.fixTracker.recordFixAttempt(canonicalId, value)
                fail("invalid_value", first.reason)
            }
            is SettingWriteOutcome.Blocked -> fail("blocked", first.reason)
            is SettingWriteOutcome.NotFound ->
                fail("not_found", "Unknown setting '${first.id}'. Use settings_search or settings_list to find valid setting IDs.")
            is SettingWriteOutcome.ConfirmationRequired -> {
                val ask = ctx.ask
                if (ask == null) {
                    cfg.recordConfirmationDenied(id, value, source = source)
                    return fail(
                        "confirmation_unavailable",
                        "Changing '${first.name}' (${first.id}) is destructive or costly and requires explicit user confirmation in chat, which is unavailable in this run. No setting was changed.",
                    )
                }
                val prompt = buildString {
                    appendLine("Confirm setting change:")
                    appendLine("Setting: ${first.name} (${first.id})")
                    appendLine("Action: ${first.summary}")
                    appendLine("Current: ${first.currentDisplay}")
                    append("New: ${first.proposedDisplay}")
                }
                val reply = ask.awaitOwnerAnswer(prompt, listOf(OPTION_CONFIRM, OPTION_CANCEL))
                if (!isConfirmedReply(reply)) {
                    cfg.recordConfirmationDenied(id, value, source = source)
                    return fail(
                        "confirmation_declined",
                        "User did not confirm changing '${first.name}' (${first.id}). No setting was modified.",
                    )
                }
                when (val second = first.confirm()) {
                    is SettingWriteOutcome.Applied -> {
                        val attempt = ctx.fixTracker.recordFixAttempt(canonicalId, value) as AttemptDecision.Allowed
                        appliedExecution(second, attempt)
                    }
                    is SettingWriteOutcome.Invalid -> {
                        ctx.fixTracker.recordFixAttempt(canonicalId, value)
                        fail("invalid_value", second.reason)
                    }
                    is SettingWriteOutcome.Blocked -> fail("blocked", second.reason)
                    is SettingWriteOutcome.NotFound -> fail("not_found", "Unknown setting '${second.id}'.")
                    is SettingWriteOutcome.ConfirmationRequired ->
                        fail("confirmation_declined", "Confirmation was not accepted for '${second.name}'.")
                }
            }
        }
    }

    private fun appliedExecution(out: SettingWriteOutcome.Applied, attempt: AttemptDecision.Allowed): ToolExecution = ok {
        put("id", out.id)
        put("key", out.id)
        put("name", out.name)
        put("category", out.category)
        put("sensitivity", out.sensitivity.wire)
        put("old_value", out.oldDisplay)
        put("new_value", out.newDisplay)
        put("value", out.newDisplay)
        put("effect", out.effect.wire)
        put("confirmed", out.confirmed)
        if (attempt.attempt > 1) {
            put("attempt", attempt.attempt)
            put("max_attempts", attempt.maxAttempts)
            if (attempt.repeatedSameValue) put("repeated_same_value", true)
        }
        out.note?.takeIf { it.isNotBlank() }?.let { put("note", it) }
    }.committing()

    private fun auditSource(ctx: ToolContext): String =
        ctx.config.runSpec?.let { OriginAccessPolicy.classify(it, conditionCheck = false)?.id } ?: "chat"

    private const val OPTION_CONFIRM = "Confirm"
    private const val OPTION_CANCEL = "Cancel"

    private val POSITIVE_REPLIES = setOf(
        "confirm", "confirmed", "yes", "y", "ok", "okay", "approve", "approved", "proceed",
        "确认", "确定", "同意", "好的", "好", "是", "继续", "确认修改", "允许",
    )

    internal fun isConfirmedReply(reply: String?): Boolean {
        val cleaned = reply?.trim()?.lowercase(Locale.ROOT)
            ?.trimEnd('.', '!', '。', '！', ' ')
            ?.takeIf { it.isNotEmpty() }
            ?: return false
        return cleaned in POSITIVE_REPLIES
    }
}
