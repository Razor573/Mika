package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.run.record.Redactor
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

/**
 * Sensitivity classification for every entry in [SettingsRegistry].
 *
 * - [Normal]: safe everyday settings; agent applies immediately after validation.
 * - [Sensitive]: secrets (API keys, tokens, credentials, env values, authenticated proxies);
 *   raw values are NEVER returned in reads, tool outputs, chat reports, logs, or audit entries.
 * - [Destructive]: irreversible, data-deleting, provider/MCP-removing, security-relaxing,
 *   or money-spending settings; MUST be explicitly confirmed by the user before applying.
 * - [ReadOnly]: cannot be modified at runtime or intentionally restricted to manual app UI.
 */
enum class SettingSensitivity(val wire: String) {
    Normal("normal"),
    Sensitive("sensitive"),
    Destructive("destructive"),
    ReadOnly("read_only"),
}

/** Value schema kind for validation and agent guidance. */
enum class SettingType(val wire: String) {
    Boolean("boolean"),
    Enum("enum"),
    Integer("integer"),
    Decimal("decimal"),
    String("string"),
    Json("json"),
    Secret("secret"),
    Action("action"),
}

/** When a written change takes effect so Mika never silently no-ops or misleads the user. */
enum class SettingEffect(val wire: String) {
    Immediate("immediate"),
    NextTask("next_task"),
    AppRestart("app_restart"),
    ReadOnly("read_only"),
}

/** Outcome stored in the local self-configuration audit trail. */
enum class SettingsAuditOutcome(val wire: String) {
    Applied("applied"),
    ConfirmedAndApplied("confirmed_and_applied"),
    RejectedValidation("rejected_validation"),
    DeniedConfirmation("denied_confirmation"),
    BlockedGuardrail("blocked_guardrail"),
}

/**
 * One persisted audit record of a self-configuration attempt.
 * Secrets are strictly excluded: [oldValue] and [newValue] only store redacted status markers
 * such as "not set", "key set", "key replaced", or "[redacted]".
 */
@Serializable
data class SettingsAuditEntry(
    val id: String,
    val timestampMs: Long,
    val settingId: String,
    val settingName: String,
    val category: String,
    val sensitivity: String,
    val oldValue: String,
    val newValue: String,
    val outcome: String,
    val effect: String = "",
    val note: String = "",
    val source: String = "chat",
)

/** Local sink for recording self-configuration changes and blocked/denied attempts. */
fun interface SettingsAuditSink {
    fun record(entry: SettingsAuditEntry)
}

/** Static metadata for a single setting in [SettingsRegistry]. */
data class SettingDefinition(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val type: SettingType,
    val sensitivity: SettingSensitivity,
    val effect: SettingEffect,
    val choices: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val range: String? = null,
    val readOnlyReason: String? = null,
)

/** Current read-only snapshot of a setting (always safe to expose to the agent and user). */
data class SettingSnapshot(
    val definition: SettingDefinition,
    val currentValue: String,
    val choices: List<String> = definition.choices,
    val note: String? = null,
)

/** Result of validating a proposed setting value before confirmation or persistence. */
sealed interface SettingValidation {
    /** Valid value; [normalized] is passed to the setter, [displayValue] is safe for previews/confirmations. */
    data class Ok(val normalized: String, val displayValue: String? = null) : SettingValidation

    /** Input failed type, range, allowed-value, or existence checks. No change made. */
    data class Invalid(val reason: String) : SettingValidation

    /** Prohibited by guardrail (e.g. disabling safety confirmations, read-only). */
    data class Blocked(val reason: String) : SettingValidation
}

/** Result returned by an entry's setter after applying the change. */
data class SettingActionResult(
    val newDisplay: String,
    val effect: SettingEffect? = null,
    val note: String? = null,
    val skipReadBack: Boolean = false,
)

/** Full structured outcome of [SettingsRegistry.set]. */
sealed interface SettingWriteOutcome {
    data class Applied(
        val id: String,
        val name: String,
        val category: String,
        val sensitivity: SettingSensitivity,
        val oldDisplay: String,
        val newDisplay: String,
        val effect: SettingEffect,
        val note: String? = null,
        val confirmed: Boolean = false,
    ) : SettingWriteOutcome

    data class ConfirmationRequired(
        val id: String,
        val name: String,
        val category: String,
        val summary: String,
        val currentDisplay: String,
        val proposedDisplay: String,
        val confirm: () -> SettingWriteOutcome,
    ) : SettingWriteOutcome

    data class Invalid(val id: String, val name: String, val reason: String) : SettingWriteOutcome

    data class Blocked(val id: String, val name: String, val reason: String) : SettingWriteOutcome

    data class NotFound(val id: String) : SettingWriteOutcome
}

/**
 * One live entry registered in [SettingsRegistry]: metadata + reader + optional validator/writer.
 *
 * [effectiveSensitivity] allows direction-dependent sensitivity (for example, turning off proactive
 * notifications wipes learned data and is [SettingSensitivity.Destructive], while enabling
 * autonomous mode is blocked in [validate]).
 */
class SettingEntry(
    val definition: SettingDefinition,
    val read: () -> String,
    val choicesProvider: (() -> List<String>)? = null,
    val noteProvider: (() -> String?)? = null,
    val effectiveSensitivity: ((currentValue: String, normalizedValue: String) -> SettingSensitivity)? = null,
    val validate: ((currentValue: String, rawValue: String) -> SettingValidation)? = null,
    val confirmationSummary: ((currentValue: String, normalizedValue: String) -> String)? = null,
    val write: ((normalizedValue: String) -> SettingActionResult)? = null,
) {
    fun resolvedChoices(): List<String> = choicesProvider?.invoke() ?: definition.choices
}

/**
 * Single source of truth for Mika self-configuration.
 *
 * Every setting is registered with metadata, current-value reader, validator, setter, and
 * sensitivity rules. The registry enforces:
 * - validation before confirmation and before writes;
 * - destructive/costly writes blocked unless [confirmed] == true;
 * - secret values never returned on read, write, error, confirmation preview, or audit log;
 * - read-back verification after every write;
 * - local audit logging for all applied, rejected, denied, and guardrail-blocked writes.
 */
class SettingsRegistry(
    private val entriesProvider: () -> List<SettingEntry>,
    private val audit: SettingsAuditSink? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : SelfConfig {

    override fun categories(): List<String> =
        entriesProvider().map { it.definition.category }.distinct()

    override fun list(category: String?): List<SettingSnapshot> {
        val cat = category?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        return entriesProvider()
            .filter { cat == null || it.definition.category.lowercase(Locale.ROOT) == cat }
            .map(::snapshotOf)
    }

    override fun search(query: String, limit: Int): List<SettingSnapshot> {
        val raw = query.trim().lowercase(Locale.ROOT)
        val capped = limit.coerceIn(1, 50)
        if (raw.isEmpty()) return list().take(capped)
        val tokens = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return entriesProvider()
            .mapNotNull { entry ->
                val score = scoreMatch(entry, raw, tokens)
                if (score > 0) score to entry else null
            }
            .sortedWith(compareByDescending<Pair<Int, SettingEntry>> { it.first }.thenBy { it.second.definition.id })
            .take(capped)
            .map { snapshotOf(it.second) }
    }

    override fun get(id: String): SettingSnapshot? =
        findEntry(id)?.let(::snapshotOf)

    override fun apply(id: String, value: String, confirmed: Boolean, source: String): SettingWriteOutcome =
        applyChecked(id, value, confirmed, source, expected = null)

    private fun applyChecked(
        id: String, value: String, confirmed: Boolean, source: String, expected: String?,
    ): SettingWriteOutcome {
        val normalizedId = id.trim().lowercase(Locale.ROOT)
        val entry = findEntry(id)
        val canonicalId = entry?.definition?.id?.trim()?.lowercase(Locale.ROOT) ?: normalizedId
        if ((normalizedId.startsWith("access.") || canonicalId.startsWith("access.")) && source !in OWNER_WRITE_SOURCES) {
            val reason = ACCESS_POLICY_WRITE_BLOCKED
            val def = entry?.definition ?: SettingDefinition(
                id = normalizedId,
                name = normalizedId,
                category = "access",
                description = "",
                type = SettingType.Boolean,
                sensitivity = SettingSensitivity.Destructive,
                effect = SettingEffect.Immediate,
            )
            val oldDisplay = entry?.let(::safeRead) ?: "(unavailable)"
            logAudit(def, def.sensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }
        if (entry == null) return SettingWriteOutcome.NotFound(id.trim())
        val def = entry.definition
        val oldDisplay = safeRead(entry)

        if (def.sensitivity == SettingSensitivity.ReadOnly || def.effect == SettingEffect.ReadOnly) {
            val reason = def.readOnlyReason ?: "Setting '${def.id}' is read-only and cannot be changed from chat."
            logAudit(def, def.sensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }

        val validation = validateValue(entry, oldDisplay, value)
        when (validation) {
            is SettingValidation.Blocked -> {
                val safeReason = sanitizeError(def, validation.reason, value)
                logAudit(def, def.sensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, safeReason, source)
                return SettingWriteOutcome.Blocked(def.id, def.name, safeReason)
            }
            is SettingValidation.Invalid -> {
                val safeAttempt = safeAttemptForAudit(def, value)
                val safeReason = sanitizeError(def, validation.reason, value)
                logAudit(def, def.sensitivity, oldDisplay, safeAttempt, SettingsAuditOutcome.RejectedValidation, def.effect, safeReason, source)
                return SettingWriteOutcome.Invalid(def.id, def.name, safeReason)
            }
            is SettingValidation.Ok -> Unit
        }

        val normalized = validation.normalized
        // 等待确认期间名称可能已指向另一条记录。复核后只把这次校验过的值交给写入方。
        if (expected != null && expected != normalized) {
            val reason = "The target changed while awaiting confirmation. Review the change again."
            logAudit(def, def.sensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }
        val effSensitivity = entry.effectiveSensitivity?.invoke(oldDisplay, normalized) ?: def.sensitivity
        // 外部来源不能代填密钥。破坏性操作走下方的机主确认流程。
        if (source !in OWNER_WRITE_SOURCES && isSecretBearing(def, effSensitivity)) {
            val reason = "This setting requires the owner to make the change in Mika."
            logAudit(def, effSensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }
        if (effSensitivity == SettingSensitivity.ReadOnly) {
            val reason = def.readOnlyReason ?: "Setting '${def.id}' cannot be modified with this value."
            logAudit(def, effSensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }

        val isSecret = isSecretBearing(def, effSensitivity)
        val proposedDisplay = if (isSecret) {
            secretProposedDisplay(oldDisplay, normalized)
        } else {
            scrubSecretValue(validation.displayValue ?: normalized, value, isSecret = false)
        }

        if (effSensitivity == SettingSensitivity.Destructive && !confirmed) {
            val summary = entry.confirmationSummary?.invoke(oldDisplay, normalized)
                ?: "Change ${def.name} (${def.id}) from '$oldDisplay' to '$proposedDisplay'."
            return SettingWriteOutcome.ConfirmationRequired(
                id = def.id,
                name = def.name,
                category = def.category,
                summary = scrubSecretValue(summary, value, isSecret),
                currentDisplay = oldDisplay,
                proposedDisplay = proposedDisplay,
                confirm = { applyChecked(def.id, value, true, source, expected = normalized) },
            )
        }

        val setter = entry.write ?: run {
            val reason = def.readOnlyReason ?: "Setting '${def.id}' has no runtime writer."
            logAudit(def, effSensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, SettingEffect.ReadOnly, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }

        val result = try {
            setter(normalized)
        } catch (e: IllegalArgumentException) {
            val reason = sanitizeError(def, e.message ?: "Invalid value for ${def.id}.", value)
            logAudit(def, effSensitivity, oldDisplay, safeAttemptForAudit(def, value), SettingsAuditOutcome.RejectedValidation, def.effect, reason, source)
            return SettingWriteOutcome.Invalid(def.id, def.name, reason)
        } catch (e: IllegalStateException) {
            val reason = sanitizeError(def, e.message ?: "Cannot change ${def.id} right now.", value)
            logAudit(def, effSensitivity, oldDisplay, "[blocked]", SettingsAuditOutcome.BlockedGuardrail, def.effect, reason, source)
            return SettingWriteOutcome.Blocked(def.id, def.name, reason)
        }

        val verified = if (result.skipReadBack || def.type == SettingType.Action || isSecret) {
            result.newDisplay
        } else {
            // 写入后无法回读时不能用请求值冒充实际值，更不能向调用方报告成功。
            val actual = readDisplay(entry)
            if (actual == null || (def.type == SettingType.Boolean && actual in setOf("true", "false") && actual != normalized)) {
                val reason = "The write was attempted but its result could not be verified. Check the setting before retrying."
                logAudit(def, effSensitivity, oldDisplay, "[unverified]", SettingsAuditOutcome.BlockedGuardrail,
                    def.effect, reason, source)
                return SettingWriteOutcome.Blocked(def.id, def.name, reason)
            }
            actual
        }
        val finalNewDisplay = if (isSecret) {
            sanitizeSecretResultDisplay(oldDisplay, result.newDisplay, value)
        } else {
            scrubSecretValue(verified, value, isSecret = false)
        }
        val finalEffect = result.effect ?: def.effect
        val finalNote = result.note?.let { scrubSecretValue(it, value, isSecret) }
        val outcome = if (confirmed) SettingsAuditOutcome.ConfirmedAndApplied else SettingsAuditOutcome.Applied
        logAudit(def, effSensitivity, oldDisplay, finalNewDisplay, outcome, finalEffect, finalNote ?: "", source)

        return SettingWriteOutcome.Applied(
            id = def.id,
            name = def.name,
            category = def.category,
            sensitivity = effSensitivity,
            oldDisplay = oldDisplay,
            newDisplay = finalNewDisplay,
            effect = finalEffect,
            note = finalNote,
            confirmed = confirmed,
        )
    }

    override fun recordConfirmationDenied(id: String, value: String, source: String) {
        val entry = findEntry(id) ?: return
        val def = entry.definition
        val oldDisplay = safeRead(entry)
        val effSensitivity = entry.effectiveSensitivity?.invoke(oldDisplay, value) ?: def.sensitivity
        logAudit(
            def = def,
            sensitivity = effSensitivity,
            oldValue = oldDisplay,
            newValue = safeAttemptForAudit(def, value),
            outcome = SettingsAuditOutcome.DeniedConfirmation,
            effect = def.effect,
            note = "User declined confirmation",
            source = source,
        )
    }

    // Legacy compatibility with older callers (e.g. FeatureFlagsThemeTest)
    override fun options(): List<SelfConfig.Option> = list().map { snap ->
        SelfConfig.Option(
            key = snap.definition.id,
            label = snap.definition.name,
            value = snap.currentValue,
            choices = snap.choices,
        )
    }

    override fun set(key: String, value: String): String? = when (val out = apply(key, value, confirmed = false)) {
        is SettingWriteOutcome.Applied -> null
        is SettingWriteOutcome.ConfirmationRequired -> "Confirmation required: ${out.summary}"
        is SettingWriteOutcome.Invalid -> out.reason
        is SettingWriteOutcome.Blocked -> out.reason
        is SettingWriteOutcome.NotFound -> "Unknown setting: ${out.id}"
    }

    private fun findEntry(idOrAlias: String): SettingEntry? {
        val target = idOrAlias.trim().lowercase(Locale.ROOT)
        if (target.isEmpty()) return null
        val all = entriesProvider()
        return all.firstOrNull { it.definition.id.lowercase(Locale.ROOT) == target }
            ?: all.firstOrNull { e -> e.definition.aliases.any { it.lowercase(Locale.ROOT) == target } }
    }

    private fun snapshotOf(entry: SettingEntry): SettingSnapshot = SettingSnapshot(
        definition = entry.definition,
        currentValue = safeRead(entry),
        choices = entry.resolvedChoices(),
        note = entry.noteProvider?.invoke(),
    )

    private fun safeRead(entry: SettingEntry): String = readDisplay(entry) ?: "(unavailable)"

    private fun readDisplay(entry: SettingEntry): String? {
        val raw = runCatching { entry.read() }.getOrNull() ?: return null
        return if (isSecretBearing(entry.definition, entry.definition.sensitivity)) {
            Redactor.text(sanitizeSecretReadValue(raw))
        } else {
            Redactor.text(raw)
        }
    }

    private fun validateValue(entry: SettingEntry, currentValue: String, rawValue: String): SettingValidation {
        entry.validate?.let { return it(currentValue, rawValue) }
        val def = entry.definition
        val trimmed = rawValue.trim()
        return when (def.type) {
            SettingType.Boolean -> parseBoolean(trimmed)
                ?.let { SettingValidation.Ok(it.toString()) }
                ?: SettingValidation.Invalid("Expected a boolean value (true/false, on/off, yes/no).")
            SettingType.Enum -> {
                val choices = entry.resolvedChoices()
                if (choices.isEmpty()) {
                    SettingValidation.Invalid("No valid choices are currently available for ${def.id}.")
                } else {
                    val match = choices.firstOrNull { it.equals(trimmed, ignoreCase = true) }
                    if (match != null) {
                        SettingValidation.Ok(match)
                    } else {
                        SettingValidation.Invalid("Invalid value '$trimmed'. Allowed values: ${choices.joinToString(", ")}.")
                    }
                }
            }
            SettingType.Integer -> trimmed.toIntOrNull()
                ?.let { SettingValidation.Ok(it.toString()) }
                ?: SettingValidation.Invalid("Expected an integer value${def.range?.let { " ($it)" }.orEmpty()}.")
            SettingType.Decimal -> trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?.let { SettingValidation.Ok(trimmed) }
                ?: SettingValidation.Invalid("Expected a decimal number${def.range?.let { " ($it)" }.orEmpty()}.")
            SettingType.Secret -> if (trimmed.isEmpty()) {
                SettingValidation.Invalid("Value cannot be empty. Use 'clear' if removing a credential.")
            } else {
                SettingValidation.Ok(trimmed, displayValue = secretProposedDisplay(currentValue, trimmed))
            }
            SettingType.String, SettingType.Json, SettingType.Action -> SettingValidation.Ok(trimmed)
        }
    }

    private fun logAudit(
        def: SettingDefinition,
        sensitivity: SettingSensitivity,
        oldValue: String,
        newValue: String,
        outcome: SettingsAuditOutcome,
        effect: SettingEffect,
        note: String,
        source: String,
    ) {
        audit?.record(
            SettingsAuditEntry(
                id = UUID.randomUUID().toString(),
                timestampMs = clock(),
                settingId = def.id,
                settingName = def.name,
                category = def.category,
                sensitivity = sensitivity.wire,
                oldValue = oldValue.takeWhole(MAX_AUDIT_VALUE_CHARS),
                newValue = newValue.takeWhole(MAX_AUDIT_VALUE_CHARS),
                outcome = outcome.wire,
                effect = effect.wire,
                note = note.takeWhole(MAX_AUDIT_NOTE_CHARS),
                source = source,
            ),
        )
    }

    private fun scoreMatch(entry: SettingEntry, fullQuery: String, tokens: List<String>): Int {
        val def = entry.definition
        val id = def.id.lowercase(Locale.ROOT)
        val name = def.name.lowercase(Locale.ROOT)
        val cat = def.category.lowercase(Locale.ROOT)
        val desc = def.description.lowercase(Locale.ROOT)
        val aliases = def.aliases.map { it.lowercase(Locale.ROOT) }
        val choices = entry.resolvedChoices().map { it.lowercase(Locale.ROOT) }

        if (id == fullQuery || aliases.any { it == fullQuery }) return 1000
        if (name == fullQuery) return 900

        var score = 0
        if (id.contains(fullQuery)) score += 400
        if (aliases.any { it.contains(fullQuery) }) score += 350
        if (name.contains(fullQuery)) score += 300
        if (cat == fullQuery) score += 250
        if (desc.contains(fullQuery)) score += 150

        var matchedTokens = 0
        for (tok in tokens) {
            var tokenScore = 0
            if (id.contains(tok)) tokenScore += 80
            if (aliases.any { it.contains(tok) }) tokenScore += 70
            if (name.contains(tok)) tokenScore += 65
            if (cat.contains(tok)) tokenScore += 50
            if (desc.contains(tok)) tokenScore += 30
            if (choices.any { it.contains(tok) }) tokenScore += 25
            if (tokenScore > 0) {
                matchedTokens++
                score += tokenScore
            }
        }
        if (tokens.size > 1 && matchedTokens == tokens.size) score += 120
        return score
    }

    companion object {
        val OWNER_WRITE_SOURCES: Set<String> = setOf("chat", "ui", "owner")
        private const val ACCESS_POLICY_WRITE_BLOCKED =
            "Access policy toggles can only be changed from the app UI or local owner chat."
        private const val MAX_AUDIT_VALUE_CHARS = 300
        private const val MAX_AUDIT_NOTE_CHARS = 400

        private val SECRET_VALUE_MARKERS = listOf(
            "private_key", "BEGIN PRIVATE KEY", "BEGIN RSA PRIVATE KEY",
            "sk-", "sk-ant-", "AIza", "ghp_", "gho_", "xoxb-", "xapp-", "Bearer ",
        )

        fun parseBoolean(raw: String): Boolean? = when (raw.trim().lowercase(Locale.ROOT)) {
            "true", "on", "yes", "1", "enable", "enabled" -> true
            "false", "off", "no", "0", "disable", "disabled" -> false
            else -> null
        }

        private fun isSecretBearing(def: SettingDefinition, sensitivity: SettingSensitivity): Boolean =
            sensitivity == SettingSensitivity.Sensitive || def.type == SettingType.Secret

        private fun looksLikeRawSecret(text: String): Boolean =
            SECRET_VALUE_MARKERS.any { text.contains(it, ignoreCase = true) }

        private fun sanitizeSecretReadValue(raw: String): String {
            if (raw.isBlank()) return "not set"
            if (looksLikeRawSecret(raw)) return "set"
            return raw
        }

        private fun secretProposedDisplay(oldDisplay: String, normalized: String): String = when {
            normalized.equals("clear", ignoreCase = true) || normalized.isEmpty() -> "clear"
            oldDisplay.lowercase(Locale.ROOT).startsWith("set") -> "key replaced"
            else -> "key set"
        }

        private fun sanitizeSecretResultDisplay(oldDisplay: String, resultDisplay: String, rawSecret: String): String {
            val cleaned = scrubSecretValue(resultDisplay, rawSecret, isSecret = true)
            if (cleaned.isBlank() || cleaned == "[redacted]" || looksLikeRawSecret(cleaned)) {
                return if (oldDisplay.lowercase(Locale.ROOT).startsWith("set")) "key replaced" else "key set"
            }
            return cleaned
        }

        private fun safeAttemptForAudit(def: SettingDefinition, rawValue: String): String =
            if (isSecretBearing(def, def.sensitivity) || looksLikeRawSecret(rawValue)) {
                "[redacted]"
            } else {
                rawValue.trim().takeWhole(MAX_AUDIT_VALUE_CHARS)
            }

        private fun sanitizeError(def: SettingDefinition, message: String, rawValue: String): String =
            Redactor.text(scrubSecretValue(message, rawValue, isSecretBearing(def, def.sensitivity)))

        internal fun scrubSecretValue(text: String, rawValue: String, isSecret: Boolean): String {
            var out = text
            val trimmed = rawValue.trim()
            if ((isSecret || looksLikeRawSecret(trimmed)) && trimmed.length >= 4 && out.contains(trimmed)) {
                out = out.replace(trimmed, "[redacted]")
            }
            if (isSecret && looksLikeRawSecret(out)) {
                return "[redacted]"
            }
            return out
        }
    }
}

class ReadOnlySelfConfig(private val delegate: SelfConfig) : SelfConfig {
    override fun categories(): List<String> = delegate.categories()

    override fun list(category: String?): List<SettingSnapshot> = delegate.list(category)

    override fun search(query: String, limit: Int): List<SettingSnapshot> = delegate.search(query, limit)

    override fun get(id: String): SettingSnapshot? = delegate.get(id)

    override fun options(): List<SelfConfig.Option> = delegate.options()

    override fun apply(id: String, value: String, confirmed: Boolean, source: String): SettingWriteOutcome {
        val trimmed = id.trim()
        val name = delegate.get(trimmed)?.definition?.name ?: trimmed
        return SettingWriteOutcome.Blocked(trimmed, name, WRITE_DISABLED_REASON)
    }

    override fun set(key: String, value: String): String = WRITE_DISABLED_REASON

    override fun recordConfirmationDenied(id: String, value: String, source: String) {}

    private companion object {
        const val WRITE_DISABLED_REASON = "Settings write is disabled for this origin."
    }
}

class WriteOnlySelfConfig(private val delegate: SelfConfig) : SelfConfig {
    override fun categories(): List<String> = emptyList()

    override fun list(category: String?): List<SettingSnapshot> = emptyList()

    override fun search(query: String, limit: Int): List<SettingSnapshot> = emptyList()

    override fun get(id: String): SettingSnapshot? = null

    override fun options(): List<SelfConfig.Option> = emptyList()

    override fun apply(id: String, value: String, confirmed: Boolean, source: String): SettingWriteOutcome {
        // 仅写授权不允许读回旧值、新值或包含当前值的预览。完整变更仍保留在机主的本地审计记录中。
        val origin = source.takeUnless { it in SettingsRegistry.OWNER_WRITE_SOURCES } ?: "write_only"
        return when (val result = delegate.apply(id, value, confirmed, origin)) {
            is SettingWriteOutcome.Applied -> result.copy(oldDisplay = "[hidden]", newDisplay = "[hidden]", note = null)
            is SettingWriteOutcome.ConfirmationRequired -> SettingWriteOutcome.Blocked(id, result.name, "Owner confirmation required.")
            is SettingWriteOutcome.Invalid -> result.copy(reason = "Invalid setting value.")
            is SettingWriteOutcome.Blocked -> result.copy(reason = "This change is not allowed.")
            is SettingWriteOutcome.NotFound -> result
        }
    }

    override fun recordConfirmationDenied(id: String, value: String, source: String) =
        delegate.recordConfirmationDenied(id, value, source)
}
