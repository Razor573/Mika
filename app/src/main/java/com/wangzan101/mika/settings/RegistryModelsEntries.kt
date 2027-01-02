package com.wangzan101.mika.settings

import com.wangzan101.mika.calls.CallAudioMode
import com.wangzan101.mika.calls.CallConfig
import com.wangzan101.mika.calls.CallPolicy
import com.wangzan101.mika.calls.CallSettings
import com.wangzan101.mika.calls.IncomingScope
import com.wangzan101.mika.core.dictation.DictationLanguages
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.OpenAiServiceTier
import com.wangzan101.mika.core.model.VideoBackends
import com.wangzan101.mika.core.model.decision.DecisionConfig
import com.wangzan101.mika.core.model.decision.DecisionProtocol
import com.wangzan101.mika.core.model.local.LightProviderMode
import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import com.wangzan101.mika.core.model.oauth.VertexServiceAccount
import com.wangzan101.mika.core.self.SettingActionResult
import com.wangzan101.mika.core.self.SettingDefinition
import com.wangzan101.mika.core.self.SettingEffect
import com.wangzan101.mika.core.self.SettingEntry
import com.wangzan101.mika.core.self.SettingSensitivity
import com.wangzan101.mika.core.self.SettingType
import com.wangzan101.mika.core.self.SettingValidation
import com.wangzan101.mika.core.self.SettingsRegistry
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.voice.dictation.DictationConfig
import com.wangzan101.mika.voice.dictation.DictationSettings
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.ThinkModel
import com.wangzan101.mika.voice.model.VoiceCapability
import com.wangzan101.mika.voice.model.VoiceCatalogStore
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceSelections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

private val registryJson = Json { ignoreUnknownKeys = true }

internal fun buildModelsAndVoiceEntries(deps: MikaSettingsDeps): List<SettingEntry> = buildList {
    deps.providers?.let { store ->
        addAll(providerAndRoleEntries(store))
    }
    deps.decision?.let { decision ->
        addAll(decisionEntries(decision))
    }
    deps.imageModels?.let { image ->
        add(imageModelEntry(image, deps.providers))
    }
    deps.videoSettings?.let { video ->
        add(videoModelEntry(video, deps.providers))
    }
    add(credentialsOverviewEntry(deps))
    deps.voiceSettings?.let { vs ->
        addAll(voiceTtsEntries(vs))
    }
    deps.voiceCatalog?.let { vc ->
        addAll(voiceCatalogEntries(vc, deps.voiceSettings))
    }
    deps.callSettings?.let { cs ->
        addAll(callEntries(cs))
    }
    deps.dictation?.let { ds ->
        addAll(dictationEntries(ds))
    }
    deps.localModels?.let { lm ->
        add(localModelsFolderEntry(lm))
    }
}

private fun providerAndRoleEntries(store: ProviderStore): List<SettingEntry> = buildList {
    // 1. Active model selection for every role (Main, Vision, Light)
    for (role in ModelRole.entries) {
        val roleWire = role.name.lowercase(Locale.ROOT)
        val roleTitle = when (role) {
            ModelRole.Main -> "Main chat model"
            ModelRole.Vision -> "Vision model"
            ModelRole.Light -> "Light model"
        }
        val extraHint = when (role) {
            ModelRole.Main -> "Format: '<provider>/<model>', '<providerId>:<model>', '<model>' (if unambiguous), or 'group:<groupId>'."
            ModelRole.Vision -> "Format: 'same_as_main', 'off', '<provider>/<model>', '<providerId>:<model>', or 'group:<groupId>'."
            ModelRole.Light -> "Format: 'same_as_main', '<provider>/<model>', '<providerId>:<model>', or 'group:<groupId>'."
        }
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "model.$roleWire",
                    name = roleTitle,
                    category = "models",
                    description = "Active provider and model used for the $roleWire role. $extraHint",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                    aliases = buildList {
                        add("${roleWire}_model")
                        if (role == ModelRole.Main) {
                            add("active_model")
                            add("chat_model")
                            add("current_model")
                            add("model")
                        }
                    },
                ),
                read = { describeRole(store, role) },
                choicesProvider = { modelChoicesFor(store, role) },
                validate = { _, raw -> validateRoleModelInput(store, role, raw) },
                write = { normalized -> applyRoleModel(store, role, normalized) },
            ),
        )

        // 2. Reasoning effort per role (OpenAI, Anthropic, DeepSeek, Gemini)
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "model.reasoning_effort.$roleWire",
                    name = "$roleTitle reasoning effort",
                    category = "models",
                    description = "Reasoning/thinking effort for the $roleWire model (e.g. low, medium, high, or 'default' to reset). Allowed levels depend on the active model/provider.",
                    type = SettingType.Enum,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                    aliases = buildList {
                        add("reasoning_$roleWire")
                        add("reasoning_effort_$roleWire")
                        if (role == ModelRole.Main) {
                            add("reasoning_effort")
                            add("reasoning")
                            add("thinking_effort")
                        }
                    },
                ),
                read = { store.roles.value.reasoningEffort(role) ?: "default" },
                choicesProvider = { reasoningChoicesFor(store, role) },
                validate = { _, raw ->
                    val cleaned = raw.trim().lowercase(Locale.ROOT)
                    val available = reasoningLevelsFor(store, role)
                    if (available.isEmpty()) {
                        if (cleaned in setOf("default", "none", "clear", "auto")) {
                            SettingValidation.Ok("default")
                        } else {
                            SettingValidation.Invalid("The current $roleWire model does not support configurable reasoning effort.")
                        }
                    } else if (cleaned in setOf("default", "auto", "clear")) {
                        SettingValidation.Ok("default")
                    } else if (cleaned in available) {
                        SettingValidation.Ok(cleaned)
                    } else {
                        SettingValidation.Invalid("Invalid reasoning effort '$cleaned' for $roleWire model. Allowed values: ${(available + "default").joinToString(", ")}.")
                    }
                },
                write = { normalized ->
                    val effort = if (normalized == "default") null else normalized
                    if (!store.setReasoningEffort(role, effort)) {
                        throw IllegalArgumentException("Could not set reasoning effort '$normalized' for $roleWire role (role may follow main model or not support this level).")
                    }
                    SettingActionResult(newDisplay = store.roles.value.reasoningEffort(role) ?: "default")
                },
            ),
        )

        // 3. Fallback chain per role
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "model.fallbacks.$roleWire",
                    name = "$roleTitle fallback models",
                    category = "models",
                    description = "Ordered backup models for the $roleWire role (up to $MAX_FALLBACKS). Use a comma-separated list or JSON array of '<provider>/<model>' entries. Clear with 'none' or [].",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                    aliases = listOf("${roleWire}_fallbacks", "fallback_$roleWire"),
                ),
                read = { describeFallbacks(store, role) },
                validate = { _, raw -> validateFallbacksInput(store, role, raw) },
                write = { normalized -> applyFallbacks(store, role, normalized) },
            ),
        )

        // 4. Context window / trigger / read timeout for active role model
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "model.context.$roleWire",
                    name = "$roleTitle context & timeout",
                    category = "models",
                    description = "Context window tokens, compaction trigger tokens, and read timeout seconds for the active $roleWire model. Pass JSON {\"windowTokens\":..., \"triggerTokens\":..., \"readTimeoutSeconds\":...} or 'default' to reset.",
                    type = SettingType.Json,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.NextTask,
                ),
                read = { describeModelContext(store, role) },
                validate = { _, raw -> validateModelContext(store, role, raw) },
                write = { normalized -> applyModelContext(store, role, normalized) },
            ),
        )
    }

    // 5. OpenAI service tier (costly when switching to priority/ultrafast!)
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "model.service_tier.main",
                name = "Main model OpenAI service tier",
                category = "models",
                description = "Speed tier for supported OpenAI / ChatGPT models ('default', 'priority', or 'ultrafast'). Priority/ultrafast tiers incur higher per-token billing.",
                type = SettingType.Enum,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
                choices = listOf("default", "priority", "ultrafast"),
                aliases = listOf("service_tier", "openai_service_tier"),
            ),
            read = {
                val cfg = store.configFor(ModelRole.Main) ?: return@SettingEntry "none"
                val p = store.provider(cfg.providerId) ?: return@SettingEntry "none"
                if (!p.supportsServiceTier(cfg.model)) "unsupported (${p.name}/${cfg.model})"
                else p.serviceTiers[cfg.model]?.requestValue ?: "default"
            },
            effectiveSensitivity = { _, normalized ->
                if (normalized == "priority" || normalized == "ultrafast") SettingSensitivity.Destructive
                else SettingSensitivity.Normal
            },
            confirmationSummary = { cur, next ->
                "Switch OpenAI service tier from '$cur' to '$next'. Priority/ultrafast processing tiers charge significantly higher API rates."
            },
            validate = { _, raw ->
                val cfg = store.configFor(ModelRole.Main)
                    ?: return@SettingEntry SettingValidation.Invalid("No main model is currently configured.")
                val p = store.provider(cfg.providerId)
                    ?: return@SettingEntry SettingValidation.Invalid("Active main provider was not found.")
                if (!p.supportsServiceTier(cfg.model)) {
                    return@SettingEntry SettingValidation.Invalid("Active main model '${p.name}/${cfg.model}' does not support OpenAI service tiers.")
                }
                when (raw.trim().lowercase(Locale.ROOT)) {
                    "default", "standard", "none" -> SettingValidation.Ok("default")
                    "priority", "fast" -> SettingValidation.Ok("priority")
                    "ultrafast" -> SettingValidation.Ok("ultrafast")
                    else -> SettingValidation.Invalid("Allowed values: default, priority, ultrafast.")
                }
            },
            write = { normalized ->
                val cfg = store.configFor(ModelRole.Main) ?: throw IllegalStateException("No main model configured.")
                val tier = when (normalized) {
                    "priority" -> OpenAiServiceTier.Fast
                    "ultrafast" -> OpenAiServiceTier.Ultrafast
                    else -> null
                }
                if (!store.setModelServiceTier(cfg.providerId, cfg.model, tier)) {
                    throw IllegalArgumentException("Failed to save service tier '$normalized'.")
                }
                SettingActionResult(newDisplay = tier?.requestValue ?: "default")
            },
        ),
    )

    // 6. Per-model vision capability override
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "model.vision_override",
                name = "Per-model vision override",
                category = "models",
                description = "Override whether a specific model supports image input. Pass JSON {\"provider\": \"<id or name>\", \"model\": \"<model>\", \"vision\": true|false}.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.Normal,
                effect = SettingEffect.NextTask,
            ),
            read = {
                val overrides = store.providers.value.flatMap { p ->
                    p.visionOverrides.entries.map { (m, v) -> "${p.name}/$m=$v" }
                }
                if (overrides.isEmpty()) "none" else overrides.joinToString(", ")
            },
            validate = { _, raw ->
                val obj = parseJsonObj(raw)
                    ?: return@SettingEntry SettingValidation.Invalid("Expected JSON: {\"provider\": \"...\", \"model\": \"...\", \"vision\": true|false}.")
                val provRef = obj.str("provider") ?: return@SettingEntry SettingValidation.Invalid("Missing 'provider'.")
                val model = obj.str("model") ?: return@SettingEntry SettingValidation.Invalid("Missing 'model'.")
                val vision = obj.bool("vision") ?: return@SettingEntry SettingValidation.Invalid("Missing boolean 'vision'.")
                val p = findProvider(store, provRef)
                    ?: return@SettingEntry SettingValidation.Invalid("Provider '$provRef' not found.")
                SettingValidation.Ok(
                    buildJsonObject {
                        put("providerId", p.id)
                        put("model", model)
                        put("vision", vision)
                    }.toString(),
                    displayValue = "${p.name}/$model=$vision",
                )
            },
            write = { normalized ->
                val obj = parseJsonObj(normalized)!!
                val pid = obj.str("providerId")!!
                val model = obj.str("model")!!
                val vision = obj.bool("vision")!!
                if (!store.setModelVision(pid, model, vision)) {
                    throw IllegalArgumentException("Could not update vision override.")
                }
                val pName = store.provider(pid)?.name ?: pid
                SettingActionResult(newDisplay = "$pName/$model=$vision", skipReadBack = true)
            },
        ),
    )

    // 7. Providers overview (Read-Only)
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "providers.list",
                name = "Connected AI providers",
                category = "models",
                description = "Summary of all connected AI providers (including Vertex AI), their kinds, base URLs, Vertex project/location, model lists, and credential presence (never echoes keys).",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.ReadOnly,
                effect = SettingEffect.ReadOnly,
                readOnlyReason = "Read-only summary. Use providers.add, providers.remove, or provider.<id>.* settings to modify providers.",
                aliases = listOf("providers", "ai_providers", "vertex_providers"),
            ),
            read = { providersJsonSummary(store) },
        ),
    )

    // 8. Add / connect a provider (including Vertex AI)
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "providers.add",
                name = "Add or connect AI provider",
                category = "models",
                description = "Connect a new API-key or Vertex AI provider. Pass JSON: {\"name\": \"...\", \"kind\": \"openai_compat|anthropic|gemini|openai_responses|vertex\", \"baseUrl\": \"...\", \"apiKey\": \"...\" (or \"serviceAccountJson\" for vertex), \"projectId\": \"...\", \"location\": \"global\", \"models\": [\"...\"], \"nickname\": \"...\"}. Secrets are never echoed.",
                type = SettingType.Json,
                sensitivity = SettingSensitivity.Sensitive,
                effect = SettingEffect.Immediate,
                aliases = listOf("add_provider", "connect_provider"),
            ),
            read = { "${store.providers.value.size} provider(s) connected" },
            validate = { _, raw -> validateAddProvider(raw) },
            write = { normalized -> applyAddProvider(store, normalized) },
        ),
    )

    // 9. Remove provider (DESTRUCTIVE)
    add(
        SettingEntry(
            definition = SettingDefinition(
                id = "providers.remove",
                name = "Remove AI provider",
                category = "models",
                description = "Permanently remove a connected provider, its API key/service account, custom headers, and model assignments. Pass a provider ID or unique full name or nickname.",
                type = SettingType.Action,
                sensitivity = SettingSensitivity.Destructive,
                effect = SettingEffect.Immediate,
                aliases = listOf("remove_provider", "delete_provider"),
            ),
            read = { store.providers.value.joinToString(", ") { "${it.name} (${it.id})" }.ifBlank { "none" } },
            choicesProvider = { store.providers.value.map { it.id } },
            validate = { _, raw ->
                val p = findProvider(store, raw, exactOnly = true)
                    ?: return@SettingEntry SettingValidation.Invalid("No unique exact provider match for '${raw.trim()}'. Use the provider ID. Connected providers: ${store.providers.value.joinToString(", ") { "${it.name} (${it.id})" }.ifBlank { "none" }}.")
                SettingValidation.Ok(p.id, displayValue = "remove ${p.name} (${p.id})")
            },
            confirmationSummary = { _, pid ->
                val p = store.provider(pid)
                val affected = ModelRole.entries.filter { store.configFor(it)?.providerId == pid }.map { it.name.lowercase(Locale.ROOT) }
                val roleNote = if (affected.isEmpty()) "" else " Currently used by role(s): ${affected.joinToString(", ")}."
                "Permanently delete provider '${p?.name ?: pid}' (${p?.kind?.name ?: "unknown"}), its stored API key/credentials, and its models.$roleNote"
            },
            write = { pid ->
                val name = store.provider(pid)?.name ?: pid
                store.removeProvider(pid)
                SettingActionResult(newDisplay = "removed '$name' ($pid)", skipReadBack = true)
            },
        ),
    )

    // 10. Sign out OAuth account provider (DESTRUCTIVE)
    val oauthProviders = store.providers.value.filter { it.isAccountSignIn() }
    if (oauthProviders.isNotEmpty()) {
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "providers.sign_out",
                    name = "Sign out account provider",
                    category = "credentials",
                    description = "Sign out an OAuth/account-signed-in provider (ChatGPT, xAI, OpenRouter OAuth) and clear its stored session. Pass a provider ID or unique full name or nickname.",
                    type = SettingType.Action,
                    sensitivity = SettingSensitivity.Destructive,
                    effect = SettingEffect.Immediate,
                ),
                read = { oauthProviders.joinToString(", ") { "${it.name} (${it.id})" } },
                choicesProvider = { oauthProviders.map { it.id } },
                validate = { _, raw ->
                    val p = findProvider(store, raw, exactOnly = true)
                        ?: return@SettingEntry SettingValidation.Invalid("No unique exact provider match for '${raw.trim()}'. Use the provider ID.")
                    if (!p.isAccountSignIn()) {
                        return@SettingEntry SettingValidation.Invalid("Provider '${p.name}' does not use account sign-in; use providers.remove or provider.${p.id}.key instead.")
                    }
                    SettingValidation.Ok(p.id, displayValue = "sign out ${p.name}")
                },
                confirmationSummary = { _, pid ->
                    val name = store.provider(pid)?.name ?: pid
                    "Sign out of '$name' and clear its saved account session tokens."
                },
                write = { pid ->
                    val p = store.provider(pid) ?: throw IllegalArgumentException("Provider not found.")
                    when {
                        p.kind == ProviderConfig.Kind.ChatGpt -> runBlocking { store.signOutChatGpt(p.id) }
                        p.kind == ProviderConfig.Kind.Xai -> store.signOutAccount(p.id)
                        p.signIn == ProviderStore.OPENROUTER_SIGN_IN -> store.signOutOpenRouter(p.id)
                        else -> store.removeProvider(p.id)
                    }
                    SettingActionResult(newDisplay = "signed out '${p.name}'", skipReadBack = true)
                },
            ),
        )
    }

    // 11. Per-provider dynamic entries (API key, key pool add, nickname, baseUrl, headers)
    val connected = store.providers.value
    val slugCounts = connected.groupingBy { slugOf(it.name) }.eachCount()
    for (p in connected) {
        val displayLabel = p.nickname?.takeIf { it.isNotBlank() }?.let { "${p.name} ($it)" } ?: p.name
        val slug = slugOf(p.name)
        // Ambiguous aliases must never select the first key in registry order.
        val keyAliases = if (slug.isNotEmpty() && p.name.all { it.code < 128 } && slugCounts[slug] == 1) {
            listOf("api_key.$slug", "key.$slug")
        } else emptyList()

        // API key entry
        if (p.isAccountSignIn()) {
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "provider.${p.id}.key",
                        name = "$displayLabel account session",
                        category = "credentials",
                        description = "Account sign-in status for $displayLabel. Interactive OAuth sign-in must be done in Settings > Models.",
                        type = SettingType.Secret,
                        sensitivity = SettingSensitivity.ReadOnly,
                        effect = SettingEffect.ReadOnly,
                        readOnlyReason = "OAuth account sign-in requires an interactive browser flow in Settings > Models. To sign out, use providers.sign_out.",
                        aliases = keyAliases,
                    ),
                    read = { if (store.hasKey(p.id)) "signed in (session active)" else "not signed in" },
                ),
            )
        } else {
            val isVertex = p.kind == ProviderConfig.Kind.Vertex
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "provider.${p.id}.key",
                        name = if (isVertex) "$displayLabel service account JSON" else "$displayLabel API key",
                        category = "credentials",
                        description = if (isVertex) {
                            "Google Cloud service account JSON credential for $displayLabel (Vertex AI). Secret is never returned or echoed. Pass full service account JSON to set/replace, or 'clear' to remove (requires confirmation)."
                        } else {
                            "API key for $displayLabel. Secret is never returned or echoed. Pass a new key to set/replace, or 'clear' to remove (requires confirmation)."
                        },
                        type = SettingType.Secret,
                        sensitivity = SettingSensitivity.Sensitive,
                        effect = SettingEffect.Immediate,
                        aliases = buildList {
                            add("api_key.${p.id}")
                            addAll(keyAliases)
                            if (isVertex && connected.count { it.kind == ProviderConfig.Kind.Vertex } == 1) {
                                add("vertex.key")
                                add("vertex.service_account")
                                add("vertex.credentials")
                            }
                        },
                    ),
                    read = { describeProviderKeyStatus(store, p) },
                    effectiveSensitivity = { _, normalized ->
                        if (normalized == CLEAR_TOKEN) SettingSensitivity.Destructive else SettingSensitivity.Sensitive
                    },
                    confirmationSummary = { _, _ ->
                        "Clear the saved ${if (isVertex) "service account credential" else "API key"} for '$displayLabel'. Requests to this provider will stop working until a new credential is set."
                    },
                    validate = { _, raw ->
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty()) {
                            return@SettingEntry SettingValidation.Invalid("Credential cannot be empty. Pass a new key, or pass 'clear' to remove the stored key.")
                        }
                        if (trimmed.equals("clear", ignoreCase = true)) {
                            return@SettingEntry SettingValidation.Ok(CLEAR_TOKEN, displayValue = "clear")
                        }
                        if (isVertex) {
                            runCatching { VertexServiceAccount.parse(trimmed) }.getOrNull()
                                ?: return@SettingEntry SettingValidation.Invalid("Invalid Vertex AI service account JSON. Ensure it has type='service_account', client_email, and a valid PEM private_key.")
                        }
                        val had = store.hasKey(p.id)
                        SettingValidation.Ok(
                            trimmed,
                            displayValue = if (had) "key replaced" else "key set",
                        )
                    },
                    write = { normalized ->
                        val had = store.hasKey(p.id)
                        if (normalized == CLEAR_TOKEN) {
                            store.updateProviderKey(p.id, "")
                            SettingActionResult(newDisplay = "cleared", skipReadBack = true)
                        } else {
                            store.updateProviderKey(p.id, normalized)
                            if (isVertex) {
                                val current = store.provider(p.id)
                                val saProject = ProviderStore.vertexServiceAccountFromJson(normalized)?.projectId.orEmpty()
                                if (current != null && current.projectId.isBlank() && saProject.isNotBlank()) {
                                    store.updateVertexSettings(p.id, saProject, current.location.ifBlank { VertexEndpoints.DEFAULT_LOCATION })
                                }
                            }
                            SettingActionResult(
                                newDisplay = if (had) "key replaced" else "key set",
                                skipReadBack = true,
                            )
                        }
                    },
                ),
            )

            // API key pool add (non-Vertex API-key providers)
            if (!isVertex) {
                add(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "provider.${p.id}.add_key",
                            name = "$displayLabel add backup API key",
                            category = "credentials",
                            description = "Append an additional API key to $displayLabel's rotation pool. Secret is never echoed.",
                            type = SettingType.Secret,
                            sensitivity = SettingSensitivity.Sensitive,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { describeProviderKeyStatus(store, p) },
                        validate = { _, raw ->
                            val trimmed = raw.trim()
                            if (trimmed.isEmpty()) SettingValidation.Invalid("API key cannot be empty.")
                            else SettingValidation.Ok(trimmed, displayValue = "key added")
                        },
                        write = { normalized ->
                            val had = store.hasKey(p.id)
                            store.addProviderKey(p.id, normalized)
                            SettingActionResult(
                                newDisplay = if (had) "key added (pool size=${store.providerKeys(p.id).size})" else "key set",
                                skipReadBack = true,
                            )
                        },
                    ),
                )
            }
        }

        // Provider nickname
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "provider.${p.id}.nickname",
                    name = "$displayLabel nickname",
                    category = "models",
                    description = "Optional short display label for provider ${p.name} (pass empty string to clear).",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.Normal,
                    effect = SettingEffect.Immediate,
                ),
                read = { store.provider(p.id)?.nickname ?: "" },
                write = { normalized ->
                    store.setProviderNickname(p.id, normalized.ifBlank { null })
                    SettingActionResult(newDisplay = store.provider(p.id)?.nickname ?: "(none)")
                },
            ),
        )

        // Provider base URL
        if (p.canEditBaseUrl) {
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "provider.${p.id}.base_url",
                        name = "$displayLabel base URL",
                        category = "models",
                        description = "API endpoint base URL for ${p.name}.",
                        type = SettingType.String,
                        sensitivity = SettingSensitivity.Destructive,
                        effect = SettingEffect.NextTask,
                    ),
                    read = { store.provider(p.id)?.baseUrl.orEmpty() },
                    validate = { _, raw ->
                        val clean = Provider.cleanBaseUrl(raw)
                            ?: return@SettingEntry SettingValidation.Invalid("Invalid base URL. Provide a valid http:// or https:// endpoint URL.")
                        SettingValidation.Ok(clean)
                    },
                    write = { normalized ->
                        when (store.updateProviderBaseUrl(p.id, normalized)) {
                            BaseUrlUpdate.Updated, BaseUrlUpdate.Unchanged ->
                                SettingActionResult(newDisplay = store.provider(p.id)?.baseUrl ?: normalized)
                            BaseUrlUpdate.Invalid -> throw IllegalArgumentException("Invalid base URL.")
                            BaseUrlUpdate.Duplicate -> throw IllegalArgumentException("Another provider already uses that base URL.")
                            BaseUrlUpdate.Unsupported -> throw IllegalStateException("Base URL cannot be changed for this provider.")
                            BaseUrlUpdate.SaveFailed -> throw IllegalStateException("Failed to save updated base URL.")
                        }
                    },
                ),
            )
        } else if (p.kind == ProviderConfig.Kind.Vertex) {
            val singleVertex = connected.count { it.kind == ProviderConfig.Kind.Vertex } == 1
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "provider.${p.id}.vertex_project_id",
                        name = "$displayLabel Vertex project ID",
                        category = "models",
                        description = "Google Cloud project ID for Vertex AI provider '$displayLabel'.",
                        type = SettingType.String,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.NextTask,
                        aliases = if (singleVertex) listOf("vertex.project_id", "vertex.project") else emptyList(),
                    ),
                    read = { store.provider(p.id)?.projectId.orEmpty() },
                    validate = { _, raw ->
                        val valid = runCatching { VertexEndpoints.validateProjectId(raw) }.getOrNull()
                            ?: return@SettingEntry SettingValidation.Invalid("Invalid GCP project ID. Must start with a letter or digit and contain only letters, digits, '.', '_', ':', or '-' (no '..').")
                        SettingValidation.Ok(valid)
                    },
                    write = { normalized ->
                        val curLoc = store.provider(p.id)?.location?.ifBlank { VertexEndpoints.DEFAULT_LOCATION }
                            ?: VertexEndpoints.DEFAULT_LOCATION
                        if (!store.updateVertexSettings(p.id, normalized, curLoc)) {
                            throw IllegalArgumentException("Failed to update Vertex AI project ID.")
                        }
                        SettingActionResult(newDisplay = store.provider(p.id)?.projectId ?: normalized)
                    },
                ),
            )
            add(
                SettingEntry(
                    definition = SettingDefinition(
                        id = "provider.${p.id}.vertex_location",
                        name = "$displayLabel Vertex location",
                        category = "models",
                        description = "Google Cloud region for Vertex AI provider '$displayLabel' (e.g. 'global', 'us-central1', 'europe-west4').",
                        type = SettingType.String,
                        sensitivity = SettingSensitivity.Normal,
                        effect = SettingEffect.NextTask,
                        aliases = if (singleVertex) listOf("vertex.location", "vertex.region") else emptyList(),
                    ),
                    read = { store.provider(p.id)?.location?.ifBlank { VertexEndpoints.DEFAULT_LOCATION } ?: VertexEndpoints.DEFAULT_LOCATION },
                    validate = { _, raw ->
                        val valid = runCatching { VertexEndpoints.normalizeLocation(raw) }.getOrNull()
                            ?: return@SettingEntry SettingValidation.Invalid("Invalid Vertex location. Use 'global' or a GCP region like 'us-central1'.")
                        SettingValidation.Ok(valid)
                    },
                    write = { normalized ->
                        val curProject = store.provider(p.id)?.projectId.orEmpty()
                        if (curProject.isBlank()) {
                            throw IllegalArgumentException("Set Vertex project ID (provider.${p.id}.vertex_project_id) before changing location.")
                        }
                        if (!store.updateVertexSettings(p.id, curProject, normalized)) {
                            throw IllegalArgumentException("Failed to update Vertex AI location.")
                        }
                        SettingActionResult(newDisplay = store.provider(p.id)?.location ?: normalized)
                    },
                ),
            )
        }

        // Custom HTTP headers summary (names only, never secret header values!)
        add(
            SettingEntry(
                definition = SettingDefinition(
                    id = "provider.${p.id}.headers",
                    name = "$displayLabel custom HTTP headers",
                    category = "credentials",
                    description = "Configured custom HTTP header names for ${p.name} (values are hidden because headers may carry secrets).",
                    type = SettingType.String,
                    sensitivity = SettingSensitivity.ReadOnly,
                    effect = SettingEffect.ReadOnly,
                    readOnlyReason = "Custom HTTP header values may contain tokens and are read-only via chat; manage them in Settings > Models > Provider.",
                ),
                read = {
                    val hdrs = store.providerHeaders(p.id)
                    if (hdrs.isEmpty()) "none"
                    else hdrs.joinToString(", ") { "${it.name} (${if (it.enabled) "enabled" else "disabled"}, value hidden)" }
                },
            ),
        )
    }
}

private fun decisionEntries(decision: DecisionSettings): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "model.decision.enabled",
            name = "Decision model enabled",
            category = "models",
            description = "Enable the independent opt-in decision model.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { decision.state.value.enabled.toString() },
        write = { normalized ->
            val on = normalized.toBoolean()
            val cur = decision.state.value
            val key = decision.apiKey()
            val next = cur.copy(enabled = on)
            if (on && !decision.canSave(next, key)) {
                throw IllegalArgumentException("Cannot enable decision model: endpoint, model, and API key (or Gemini key) must be configured first.")
            }
            decision.save(next, key)
            SettingActionResult(newDisplay = decision.state.value.enabled.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "model.decision.endpoint",
            name = "Decision model endpoint",
            category = "models",
            description = "Base URL for the decision model service.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Destructive,
            effect = SettingEffect.NextTask,
        ),
        read = { decision.state.value.endpoint },
        validate = { _, raw ->
            val clean = raw.trim()
            if (clean.isNotEmpty() && !clean.startsWith("http://") && !clean.startsWith("https://")) {
                SettingValidation.Invalid("Endpoint must start with http:// or https://.")
            } else SettingValidation.Ok(clean)
        },
        write = { normalized ->
            val cur = decision.state.value
            val key = decision.apiKey()
            val next = cur.copy(endpoint = normalized)
            if (next.enabled && !decision.canSave(next, key)) {
                throw IllegalArgumentException("Endpoint is not valid for the currently enabled decision model.")
            }
            decision.save(next, key)
            SettingActionResult(newDisplay = decision.state.value.endpoint)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "model.decision.model",
            name = "Decision model ID",
            category = "models",
            description = "Model identifier used by the decision model service. For Google protocol, default: ${DecisionConfig.GOOGLE_MODEL}.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { decision.state.value.model },
        choicesProvider = {
            if (decision.state.value.protocol == DecisionProtocol.Google) listOf(DecisionConfig.GOOGLE_MODEL) else emptyList()
        },
        write = { normalized ->
            val cur = decision.state.value
            val key = decision.apiKey()
            decision.save(cur.copy(model = normalized), key)
            SettingActionResult(newDisplay = decision.state.value.model)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "model.decision.protocol",
            name = "Decision model protocol",
            category = "models",
            description = "Protocol dialect for the decision model service.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            choices = DecisionProtocol.entries.map { it.name.lowercase(Locale.ROOT) },
        ),
        read = { decision.state.value.protocol.name.lowercase(Locale.ROOT) },
        write = { normalized ->
            val proto = DecisionProtocol.entries.first { it.name.equals(normalized, ignoreCase = true) }
            val cur = decision.state.value
            val key = decision.apiKey()
            decision.save(cur.copy(protocol = proto), key)
            SettingActionResult(newDisplay = decision.state.value.protocol.name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "model.decision.api_key",
            name = "Decision model API key",
            category = "credentials",
            description = "Encrypted API key for the decision model. Never returned or echoed. Pass 'clear' to remove (requires confirmation).",
            type = SettingType.Secret,
            sensitivity = SettingSensitivity.Sensitive,
            effect = SettingEffect.Immediate,
        ),
        read = {
            when {
                decision.apiKey().isNotBlank() -> "set"
                decision.storedGeminiApiKey().isNotBlank() -> "not set (borrowing Gemini provider key)"
                else -> "not set"
            }
        },
        effectiveSensitivity = { _, normalized ->
            if (normalized == CLEAR_TOKEN) SettingSensitivity.Destructive else SettingSensitivity.Sensitive
        },
        confirmationSummary = { _, _ -> "Clear the stored Decision Model API key." },
        validate = { _, raw ->
            val trimmed = raw.trim()
            when {
                trimmed.isEmpty() -> SettingValidation.Invalid("Key cannot be empty. Pass 'clear' to remove it.")
                trimmed.equals("clear", ignoreCase = true) -> SettingValidation.Ok(CLEAR_TOKEN, displayValue = "clear")
                else -> SettingValidation.Ok(trimmed, displayValue = if (decision.apiKey().isNotBlank()) "key replaced" else "key set")
            }
        },
        write = { normalized ->
            val had = decision.apiKey().isNotBlank()
            val cur = decision.state.value
            if (normalized == CLEAR_TOKEN) {
                decision.save(cur.copy(enabled = false), "")
                SettingActionResult(newDisplay = "cleared", skipReadBack = true)
            } else {
                decision.save(cur, normalized)
                SettingActionResult(newDisplay = if (had) "key replaced" else "key set", skipReadBack = true)
            }
        },
    ),
)

private data class MediaModelInput(val provider: String, val model: String, val option: String?)

// After a colon the whole path is a model ID. In the legacy slash form the last
// segment, when present, is always an explicit protocol or backend to validate.
private fun parseMediaModelInput(raw: String): MediaModelInput? {
    val separator = raw.indexOfFirst { it == '/' || it == ':' }
    if (separator <= 0 || '|' in raw) return null
    val provider = raw.substring(0, separator).trim()
    val path = raw.substring(separator + 1).split('/').map { it.trim() }
    if (provider.isEmpty() || path.any { it.isEmpty() }) return null
    val explicit = raw[separator] == '/' && path.size > 1
    val model = if (explicit) path.dropLast(1).joinToString("/") else path.joinToString("/")
    return MediaModelInput(provider, model, if (explicit) path.last() else null)
}

private fun imageModelEntry(image: ImageModelSettings, providers: ProviderStore?): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "model.image",
        name = "Image generation model",
        category = "models",
        description = "Provider and model for image generation. Set 'off' to disable, or '<provider>:<model/path>' for defaults, or '<provider>/<model>/<protocol>' (protocols: ${ImageProtocol.entries.joinToString(", ") { it.wire }}).",
        type = SettingType.String,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.NextTask,
        aliases = listOf("image_model"),
    ),
    read = {
        val c = image.state.value.choice ?: return@SettingEntry "off"
        val pName = providers?.provider(c.providerId)?.name ?: image.service(c.providerId)?.name ?: c.providerId
        "$pName/${c.model} (${c.protocol.wire})"
    },
    validate = { _, raw ->
        val trimmed = raw.trim()
        if (trimmed.equals("off", ignoreCase = true) || trimmed.equals("none", ignoreCase = true)) {
            return@SettingEntry SettingValidation.Ok("off")
        }
        val (ref, model, option) = parseMediaModelInput(trimmed)
            ?: return@SettingEntry SettingValidation.Invalid("Use '<provider>:<model/path>' or '<provider>/<model>/<protocol>'.")
        val p = providers?.let { findProvider(it, ref) }
        val legacy = image.service(ref) ?: image.state.value.services.singleOrNull { it.name.equals(ref, ignoreCase = true) }
        val pid = p?.id ?: legacy?.id
            ?: return@SettingEntry SettingValidation.Invalid("Provider '$ref' not found.")
        val protocol = if (option == null) legacy?.protocol ?: defaultImageProtocol(p)
        else ImageProtocol.of(option.lowercase(Locale.ROOT))
            ?: return@SettingEntry SettingValidation.Invalid("Unknown image protocol '$option'. Use '<provider>:<model/path>' for a model ID containing slashes.")
        SettingValidation.Ok("$pid|$model|${protocol.wire}", displayValue = "${p?.name ?: legacy?.name ?: pid}/$model (${protocol.wire})")
    },
    write = { normalized ->
        if (normalized == "off") {
            image.setChoice(null)
            SettingActionResult(newDisplay = "off")
        } else {
            val (pid, model, protoWire) = normalized.split('|')
            val proto = ImageProtocol.of(protoWire)!!
            image.setChoice(ImageChoice(pid, model, proto))
            val pName = providers?.provider(pid)?.name ?: image.service(pid)?.name ?: pid
            SettingActionResult(newDisplay = "$pName/$model (${proto.wire})")
        }
    },
)

private fun videoModelEntry(video: VideoSettings, providers: ProviderStore?): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "model.video",
        name = "Video generation model",
        category = "models",
        description = "Provider and model for video generation. Set 'off' to disable, or '<provider>:<model/path>' for defaults, or '<provider>/<model>/<backend>' (backends: ${VideoBackends.all.joinToString(", ") { it.id }}).",
        type = SettingType.String,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.NextTask,
        aliases = listOf("video_model"),
    ),
    read = {
        val c = video.state.value.choice ?: return@SettingEntry "off"
        val pName = providers?.provider(c.providerId)?.name ?: video.service(c.providerId)?.name ?: c.providerId
        "$pName/${c.model} (${c.backendId})"
    },
    validate = { _, raw ->
        val trimmed = raw.trim()
        if (trimmed.equals("off", ignoreCase = true) || trimmed.equals("none", ignoreCase = true)) {
            return@SettingEntry SettingValidation.Ok("off")
        }
        val (ref, model, option) = parseMediaModelInput(trimmed)
            ?: return@SettingEntry SettingValidation.Invalid("Use '<provider>:<model/path>' or '<provider>/<model>/<backend>'.")
        val p = providers?.let { findProvider(it, ref) }
        val legacy = video.service(ref) ?: video.state.value.services.singleOrNull { it.name.equals(ref, ignoreCase = true) }
        val pid = p?.id ?: legacy?.id
            ?: return@SettingEntry SettingValidation.Invalid("Provider '$ref' not found.")
        val backendId = if (option == null) {
            legacy?.backendId ?: p?.baseUrl?.let { VideoBackends.forBaseUrl(it)?.id }
                ?: return@SettingEntry SettingValidation.Invalid("Specify a video backend using '<provider>/<model>/<backend>'.")
        } else VideoBackends.of(option)?.id
            ?: return@SettingEntry SettingValidation.Invalid("Unknown video backend '$option'. Use '<provider>:<model/path>' for a model ID containing slashes.")
        SettingValidation.Ok("$pid|$model|$backendId", displayValue = "${p?.name ?: legacy?.name ?: pid}/$model ($backendId)")
    },
    write = { normalized ->
        if (normalized == "off") {
            video.setChoice(null)
            SettingActionResult(newDisplay = "off")
        } else {
            val (pid, model, backendId) = normalized.split('|')
            video.setChoice(VideoChoice(pid, model, backendId))
            val pName = providers?.provider(pid)?.name ?: video.service(pid)?.name ?: pid
            SettingActionResult(newDisplay = "$pName/$model ($backendId)")
        }
    },
)

private fun credentialsOverviewEntry(deps: MikaSettingsDeps): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "credentials.status",
        name = "API keys and credentials status",
        category = "credentials",
        description = "Overview of which providers, search services, MCP servers, and features have API keys or credentials configured. Secret values are never exposed.",
        type = SettingType.Json,
        sensitivity = SettingSensitivity.ReadOnly,
        effect = SettingEffect.ReadOnly,
        readOnlyReason = "Read-only summary. Use provider.<id>.key, web_search.api_key.<provider>, mcp.server.<id>.token, or model.decision.api_key to update individual keys.",
        aliases = listOf("api_keys", "keys_status", "credentials"),
    ),
    read = {
        buildJsonObject {
            deps.providers?.let { store ->
                put("providers", buildJsonArray {
                    for (p in store.providers.value) {
                        add(buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("kind", p.kind.name.lowercase(Locale.ROOT))
                            put("status", describeProviderKeyStatus(store, p))
                            put("setting_id", "provider.${p.id}.key")
                        })
                    }
                })
            }
            deps.decision?.let { d ->
                put("decision_model", when {
                    d.apiKey().isNotBlank() -> "set"
                    d.storedGeminiApiKey().isNotBlank() -> "not set (borrowing Gemini key)"
                    else -> "not set"
                })
            }
            deps.webSearch?.let { ws ->
                val cfg = ws.get()
                put("web_search", buildJsonObject {
                    for ((prov, entry) in cfg.entries) {
                        if (prov.takesKey) put(prov.wire, if (entry.apiKey.isNotBlank()) "set" else "not set")
                    }
                })
            }
            deps.mcpServers?.let { mcp ->
                put("mcp_servers", buildJsonArray {
                    for (s in mcp.servers.value) {
                        add(buildJsonObject {
                            put("id", s.id)
                            put("name", s.name)
                            put("token", if (mcp.hasToken(s.id)) "set" else "not set")
                            put("setting_id", "mcp.server.${s.id}.token")
                        })
                    }
                })
            }
            deps.deviceAccess?.let { da ->
                val cfg = da.config.value
                put("lock_screen_credential", if (cfg.kind != null) "configured (${cfg.kind.name.lowercase(Locale.ROOT)})" else "not configured")
            }
        }.toString()
    },
)

private fun voiceTtsEntries(vs: VoiceSettings): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.tts_enabled",
            name = "Voice read-aloud enabled",
            category = "voice",
            description = "Enable Mika text-to-speech playback.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            aliases = listOf("tts_enabled"),
        ),
        read = { vs.state.value.enabled.toString() },
        write = { n -> vs.setEnabled(n.toBoolean()); SettingActionResult(vs.state.value.enabled.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.auto_read",
            name = "Auto-read replies aloud",
            category = "voice",
            description = "Automatically read Mika's final replies aloud.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            aliases = listOf("auto_read"),
        ),
        read = { vs.state.value.autoRead.toString() },
        write = { n -> vs.setAutoRead(n.toBoolean()); SettingActionResult(vs.state.value.autoRead.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.speak_tool",
            name = "Voice speak tool enabled",
            category = "voice",
            description = "Allow Mika to use the speak tool to send voice messages.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { vs.state.value.speakTool.toString() },
        write = { n -> vs.setSpeakTool(n.toBoolean()); SettingActionResult(vs.state.value.speakTool.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.voice",
            name = "TTS voice name",
            category = "voice",
            description = "Voice identifier used for text-to-speech playback.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { vs.state.value.voice },
        validate = { _, raw ->
            val v = raw.trim()
            if (v.isEmpty()) SettingValidation.Invalid("Voice name cannot be empty.") else SettingValidation.Ok(v)
        },
        write = { n -> vs.setVoice(n); SettingActionResult(vs.state.value.voice) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.speed",
            name = "TTS playback speed",
            category = "voice",
            description = "Speech playback speed multiplier.",
            type = SettingType.Decimal,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            range = "0.25..4.0",
            aliases = listOf("tts_speed", "speech_speed"),
        ),
        read = { vs.state.value.speed.toString() },
        validate = { _, raw ->
            val d = raw.trim().toFloatOrNull()
            when {
                d == null || !d.isFinite() -> SettingValidation.Invalid("Expected a decimal number between 0.25 and 4.0.")
                d < 0.25f || d > 4.0f ->
                    SettingValidation.Invalid("Speed must be between 0.25 and 4.0.")
                else -> SettingValidation.Ok(d.toString())
            }
        },
        write = { n -> vs.setSpeed(n.toFloat()); SettingActionResult(vs.state.value.speed.toString()) },
    ),
)

private fun voiceCatalogEntries(vc: VoiceCatalogStore, settings: VoiceSettings?): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.stt",
            name = "Speech-to-text selection",
            category = "voice",
            description = "Speech recognition model: 'auto', 'off', or '<serviceId>:<modelId>'.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = {
            when (val sel = vc.state.value.selections.stt) {
                SttSelection.Auto -> "auto"
                SttSelection.Off -> "off"
                is SttSelection.Model -> "${sel.ref.serviceId}:${sel.ref.modelId}"
            }
        },
        validate = { _, raw ->
            val t = raw.trim()
            when {
                t.equals("auto", ignoreCase = true) -> SettingValidation.Ok("auto")
                t.equals("off", ignoreCase = true) -> SettingValidation.Ok("off")
                ':' in t -> {
                    val sid = t.substringBefore(':').trim()
                    val mid = t.substringAfter(':').trim()
                    val ref = VoiceModelRef(sid, mid, VoiceCapability.STT)
                    if (vc.state.value.models.none { it.serviceId == ref.serviceId && it.id == ref.modelId && VoiceCapability.STT in it.capabilities }) {
                        SettingValidation.Invalid("Voice STT model '$sid:$mid' not found in catalog.")
                    } else SettingValidation.Ok("$sid:$mid")
                }
                else -> SettingValidation.Invalid("Use 'auto', 'off', or '<serviceId>:<modelId>'.")
            }
        },
        write = { n ->
            when (n) {
                "auto" -> vc.setSttSelection(SttSelection.Auto)
                "off" -> vc.setSttSelection(SttSelection.Off)
                else -> vc.setSttSelection(SttSelection.Model(VoiceModelRef(n.substringBefore(':'), n.substringAfter(':'), VoiceCapability.STT)))
            }
            SettingActionResult(newDisplay = n)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.tts_model",
            name = "Text-to-speech catalog model",
            category = "voice",
            description = "Catalog TTS model: 'off' or '<serviceId>:<modelId>'.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { vc.state.value.selections.tts?.let { "${it.serviceId}:${it.modelId}" } ?: "off" },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.equals("off", ignoreCase = true) || t.equals("none", ignoreCase = true)) {
                SettingValidation.Ok("off")
            } else if (':' in t) {
                val ref = VoiceModelRef(t.substringBefore(':').trim(), t.substringAfter(':').trim(), VoiceCapability.TTS)
                if (vc.state.value.models.none { it.serviceId == ref.serviceId && it.id == ref.modelId && VoiceCapability.TTS in it.capabilities }) {
                    SettingValidation.Invalid("Voice TTS model '${ref.serviceId}:${ref.modelId}' not found in catalog.")
                } else SettingValidation.Ok("${ref.serviceId}:${ref.modelId}")
            } else {
                SettingValidation.Invalid("Use 'off' or '<serviceId>:<modelId>'.")
            }
        },
        write = { n ->
            val ref = if (n == "off") null else VoiceModelRef(n.substringBefore(':'), n.substringAfter(':'), VoiceCapability.TTS)
            val before = vc.state.value
            vc.setTtsSelection(ref)
            // Match the read-aloud picker. Legacy settings still own the voice until migration succeeds.
            if (before.legacyMigrationComplete && before.selections.tts != ref) settings?.setVoice("")
            SettingActionResult(newDisplay = n)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.call_engine",
            name = "Voice chat engine",
            category = "voice",
            description = "Engine used for voice calls: 'standard' (STT + chat model + TTS) or 'realtime'.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            choices = listOf("standard", "realtime"),
        ),
        read = { (vc.state.value.selections.engine ?: CallEngine.Standard).name.lowercase(Locale.ROOT) },
        write = { n ->
            val eng = if (n.equals("realtime", ignoreCase = true)) CallEngine.Realtime else CallEngine.Standard
            vc.setCallStyle(engine = eng)
            SettingActionResult(newDisplay = eng.name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.think_model",
            name = "Voice & front-desk think model source",
            category = "voice",
            description = "Which chat model source front-desk / voice calls think with: 'light', 'main', or 'own'.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            choices = listOf("light", "main", "own"),
        ),
        read = { vc.state.value.selections.think.name.lowercase(Locale.ROOT) },
        write = { n ->
            val think = ThinkModel.entries.first { it.name.equals(n, ignoreCase = true) }
            vc.setCallStyle(think = think)
            SettingActionResult(newDisplay = think.name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.think_fallback_chain",
            name = "Voice think fallback chain",
            category = "voice",
            description = "Whether the think model also tries configured failover backup models.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { vc.state.value.selections.thinkUseFallbackChain.toString() },
        write = { n ->
            vc.setThinkUseFallbackChain(n.toBoolean())
            SettingActionResult(vc.state.value.selections.thinkUseFallbackChain.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.silence_ms",
            name = "Voice call turn-end silence (ms)",
            category = "voice",
            description = "Silence duration in milliseconds that ends a speaker's turn in standard voice calls.",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            range = "${VoiceSelections.MIN_SILENCE_MS}..${VoiceSelections.MAX_SILENCE_MS}",
        ),
        read = { vc.state.value.selections.silenceMs.toString() },
        validate = { _, raw ->
            val v = raw.trim().toIntOrNull()
            when {
                v == null -> SettingValidation.Invalid("Expected an integer in ${VoiceSelections.MIN_SILENCE_MS}..${VoiceSelections.MAX_SILENCE_MS}.")
                v < VoiceSelections.MIN_SILENCE_MS || v > VoiceSelections.MAX_SILENCE_MS ->
                    SettingValidation.Invalid("Value must be between ${VoiceSelections.MIN_SILENCE_MS} and ${VoiceSelections.MAX_SILENCE_MS} ms.")
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { n -> vc.setCallStyle(silenceMs = n.toInt()); SettingActionResult(vc.state.value.selections.silenceMs.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.barge_in",
            name = "Voice call barge-in",
            category = "voice",
            description = "Stop speaking immediately when the user starts talking.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { vc.state.value.selections.bargeIn.toString() },
        write = { n -> vc.setCallStyle(bargeIn = n.toBoolean()); SettingActionResult(vc.state.value.selections.bargeIn.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "voice.idle_minutes",
            name = "Voice call idle hang-up (minutes)",
            category = "voice",
            description = "Hang up in-app voice calls after this many idle minutes (0 = never).",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            range = "0 or ${VoiceSelections.MIN_IDLE_MINUTES}..${VoiceSelections.MAX_IDLE_MINUTES}",
        ),
        read = { vc.state.value.selections.idleMinutes.toString() },
        validate = { _, raw ->
            val v = raw.trim().toIntOrNull()
            when {
                v == null -> SettingValidation.Invalid("Expected 0 (never) or an integer in ${VoiceSelections.MIN_IDLE_MINUTES}..${VoiceSelections.MAX_IDLE_MINUTES}.")
                v != 0 && (v < VoiceSelections.MIN_IDLE_MINUTES || v > VoiceSelections.MAX_IDLE_MINUTES) ->
                    SettingValidation.Invalid("Must be 0 (never) or between ${VoiceSelections.MIN_IDLE_MINUTES} and ${VoiceSelections.MAX_IDLE_MINUTES} minutes.")
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { n -> vc.setCallStyle(idleMinutes = n.toInt()); SettingActionResult(vc.state.value.selections.idleMinutes.toString()) },
    ),
)

private fun callEntries(cs: CallSettings): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.enabled",
            name = "AI phone calls enabled",
            category = "calls",
            description = "Enable Mika AI phone call capability.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { cs.state.value.enabled.toString() },
        write = { n -> cs.save(cs.state.value.copy(enabled = n.toBoolean())); SettingActionResult(cs.state.value.enabled.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.auto_answer",
            name = "Auto-answer incoming calls",
            category = "calls",
            description = "Automatically answer incoming phone calls with AI voice (enabling consumes billable realtime voice).",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { cs.state.value.autoAnswer.toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ ->
            "Enable automatic AI answering of incoming phone calls (uses billable voice APIs when calls arrive)."
        },
        write = { n ->
            val on = n.toBoolean()
            val cur = cs.state.value
            if (on && !cur.enabled) throw IllegalArgumentException("Enable calls.enabled before turning on calls.auto_answer.")
            cs.save(cur.copy(autoAnswer = on))
            SettingActionResult(cs.state.value.autoAnswer.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.auto_answer_delay_seconds",
            name = "Auto-answer delay (seconds)",
            category = "calls",
            description = "Ring delay before Mika auto-answers an incoming call.",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            range = "${CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS}..${CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS}",
        ),
        read = { cs.state.value.autoAnswerDelaySeconds.toString() },
        validate = { _, raw ->
            val v = raw.trim().toIntOrNull()
            when {
                v == null -> SettingValidation.Invalid("Expected an integer in ${CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS}..${CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS}.")
                v < CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS || v > CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS ->
                    SettingValidation.Invalid("Delay must be between ${CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS} and ${CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS} seconds.")
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { n -> cs.save(cs.state.value.copy(autoAnswerDelaySeconds = n.toInt())); SettingActionResult(cs.state.value.autoAnswerDelaySeconds.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.incoming_scope",
            name = "Incoming call answer scope",
            category = "calls",
            description = "Which incoming calls Mika may auto-answer: list, all, types, or strangers.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = IncomingScope.entries.map { it.name.lowercase(Locale.ROOT) },
        ),
        read = { cs.state.value.incomingScope.name.lowercase(Locale.ROOT) },
        write = { n ->
            val scope = IncomingScope.entries.first { it.name.equals(n, ignoreCase = true) }
            cs.save(cs.state.value.copy(incomingScope = scope))
            SettingActionResult(cs.state.value.incomingScope.name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.summary_enabled",
            name = "Post-call summary",
            category = "calls",
            description = "Summarize completed AI phone calls using the main model.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { cs.state.value.summaryEnabled.toString() },
        write = { n -> cs.save(cs.state.value.copy(summaryEnabled = n.toBoolean())); SettingActionResult(cs.state.value.summaryEnabled.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.record_audio",
            name = "Local two-way call recording",
            category = "calls",
            description = "Save local two-way audio recordings of AI phone calls on device.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { cs.state.value.recordAudio.toString() },
        effectiveSensitivity = { cur, next ->
            if (cur != "true" && next == "true") SettingSensitivity.Destructive else SettingSensitivity.Normal
        },
        confirmationSummary = { _, _ -> "Enable local audio recording for AI phone calls." },
        write = { n -> cs.save(cs.state.value.copy(recordAudio = n.toBoolean())); SettingActionResult(cs.state.value.recordAudio.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.audio_mode",
            name = "Phone call audio mode",
            category = "calls",
            description = "Audio routing mode for AI phone calls: 'direct' or 'redirect'.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = CallAudioMode.entries.map { it.name.lowercase(Locale.ROOT) },
        ),
        read = { cs.state.value.audioMode.name.lowercase(Locale.ROOT) },
        write = { n ->
            val mode = CallAudioMode.entries.first { it.name.equals(n, ignoreCase = true) }
            cs.save(cs.state.value.copy(audioMode = mode))
            SettingActionResult(cs.state.value.audioMode.name.lowercase(Locale.ROOT))
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.max_call_seconds",
            name = "Maximum AI call duration (seconds)",
            category = "calls",
            description = "Auto-hangup limit in seconds (0 = unlimited, or ${CallPolicy.MIN_SECONDS}..${CallPolicy.MAX_SECONDS}).",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            range = "0 or ${CallPolicy.MIN_SECONDS}..${CallPolicy.MAX_SECONDS}",
        ),
        read = { cs.state.value.maxCallSeconds.toString() },
        validate = { _, raw ->
            val v = raw.trim().toIntOrNull()
            when {
                v == null -> SettingValidation.Invalid("Expected 0 (unlimited) or ${CallPolicy.MIN_SECONDS}..${CallPolicy.MAX_SECONDS}.")
                v != 0 && (v < CallPolicy.MIN_SECONDS || v > CallPolicy.MAX_SECONDS) ->
                    SettingValidation.Invalid("Duration must be 0 (unlimited) or between ${CallPolicy.MIN_SECONDS} and ${CallPolicy.MAX_SECONDS} seconds.")
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { n -> cs.save(cs.state.value.copy(maxCallSeconds = n.toInt())); SettingActionResult(cs.state.value.maxCallSeconds.toString()) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.greeting",
            name = "AI call opening greeting",
            category = "calls",
            description = "Opening line spoken when Mika answers a call (max ${CallPolicy.MAX_GREETING_CHARS} characters).",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            range = "0..${CallPolicy.MAX_GREETING_CHARS} chars",
        ),
        read = { cs.state.value.greeting },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.length > CallPolicy.MAX_GREETING_CHARS) {
                SettingValidation.Invalid("Greeting exceeds ${CallPolicy.MAX_GREETING_CHARS} characters.")
            } else SettingValidation.Ok(t)
        },
        write = { n -> cs.save(cs.state.value.copy(greeting = n)); SettingActionResult(cs.state.value.greeting) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.speaker",
            name = "AI call voice speaker ID",
            category = "calls",
            description = "Voice speaker ID for AI calls (letters, digits, '_' or '-', max ${CallPolicy.MAX_SPEAKER_CHARS} chars).",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
        ),
        read = { cs.state.value.speaker },
        validate = { _, raw ->
            val t = raw.trim()
            if (t.isEmpty() || t.length > CallPolicy.MAX_SPEAKER_CHARS || !t.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-" }) {
                SettingValidation.Invalid("Speaker ID must be 1-${CallPolicy.MAX_SPEAKER_CHARS} chars using only letters, digits, '_', or '-'.")
            } else SettingValidation.Ok(t)
        },
        write = { n -> cs.save(cs.state.value.copy(speaker = n)); SettingActionResult(cs.state.value.speaker) },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "calls.credentials_status",
            name = "AI phone calls credentials status",
            category = "credentials",
            description = "Whether realtime voice credentials are configured for AI phone calls.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.ReadOnly,
            effect = SettingEffect.ReadOnly,
            readOnlyReason = "Call realtime credentials are managed through Settings > Voice / AI Phone Calls.",
        ),
        read = { if (cs.state.value.credentialsConfigured) "configured" else "not configured" },
    ),
)

// ---------- Model & Provider Helpers ----------

private const val CLEAR_TOKEN = "__CLEAR__"

private fun Provider.isAccountSignIn(): Boolean =
    kind == ProviderConfig.Kind.ChatGpt || kind == ProviderConfig.Kind.Xai || signIn == ProviderStore.OPENROUTER_SIGN_IN

private fun describeProviderKeyStatus(store: ProviderStore, p: Provider): String = when {
    p.isAccountSignIn() -> if (store.hasKey(p.id)) "signed in (account session)" else "not signed in"
    p.kind == ProviderConfig.Kind.Vertex -> {
        val summary = store.vertexAccountSummary(p.id)
        if (summary != null) "set (service account: ${summary.first}, project=${p.projectId.ifBlank { summary.second }})"
        else if (store.hasKey(p.id)) "set (service account)"
        else "not set"
    }
    else -> {
        val count = store.providerKeys(p.id).size
        when {
            count > 1 -> "set ($count keys in pool)"
            count == 1 || store.hasKey(p.id) -> "set (1 key)"
            else -> "not set"
        }
    }
}

private fun describeRole(store: ProviderStore, role: ModelRole): String {
    val choice = store.roles.value[role]
    val effort = store.roles.value.reasoningEffort(role)
    val effortSuffix = effort?.let { " [reasoning=$it]" }.orEmpty()
    return when (choice) {
        null -> "unset"
        RoleChoice.Off -> "off"
        RoleChoice.SameAsMain -> {
            val main = store.configFor(ModelRole.Main)
            val mainStr = main?.let { "${it.name}/${it.model}" } ?: "unset"
            "same_as_main ($mainStr)$effortSuffix"
        }
        is RoleChoice.Group -> {
            val g = store.group(choice.groupId)
            "group:${g?.name ?: choice.groupId} (${choice.groupId})$effortSuffix"
        }
        is RoleChoice.Model -> {
            val cfg = store.configById(choice.configId) ?: return "unset"
            val p = store.provider(cfg.providerId)
            val vertexNote = if (cfg.kind == ProviderConfig.Kind.Vertex) {
                " [vertex project=${cfg.projectId.ifBlank { p?.projectId.orEmpty() }}, location=${cfg.location.ifBlank { p?.location.orEmpty().ifBlank { VertexEndpoints.DEFAULT_LOCATION } }}]"
            } else ""
            "${p?.name ?: cfg.name}/${cfg.model}$vertexNote$effortSuffix"
        }
    }
}

private fun modelChoicesFor(store: ProviderStore, role: ModelRole): List<String> = buildList {
    if (role == ModelRole.Vision) { add("same_as_main"); add("off") }
    if (role == ModelRole.Light) { add("same_as_main") }
    for (p in store.providers.value) {
        val models = ((p.models.orEmpty().map { it.id }) + p.typedModels + p.verifiedModels).distinct().take(12)
        for (m in models) add("${p.name}/$m")
    }
    for (g in store.groups.value) {
        if (store.groupUsable(g, role)) add("group:${g.id}")
    }
}.take(40)

private fun reasoningLevelsFor(store: ProviderStore, role: ModelRole): List<String> {
    val choice = store.roles.value[role]
    if (choice !is RoleChoice.Model && choice !is RoleChoice.Group) return emptyList()
    val cfgs = store.groupFor(role)?.enabledMembers?.mapNotNull { m -> store.configById(m.configId) }
        ?: listOfNotNull(store.configFor(role))
    return cfgs.flatMap { cfg -> ReasoningOptions.of(cfg, store.listedOf(cfg))?.levels.orEmpty() }.distinct()
}

private fun reasoningChoicesFor(store: ProviderStore, role: ModelRole): List<String> {
    val levels = reasoningLevelsFor(store, role)
    return if (levels.isEmpty()) listOf("default") else levels + "default"
}

private fun findProvider(store: ProviderStore, ref: String, exactOnly: Boolean = false): Provider? {
    val q = ref.trim()
    if (q.isEmpty()) return null
    val all = store.providers.value
    all.singleOrNull { it.id.equals(q, ignoreCase = true) }?.let { return it }
    val named = all.filter { it.name.equals(q, true) || it.nickname.equals(q, true) }
    if (exactOnly || named.isNotEmpty()) return named.singleOrNull()
    val kind = all.filter { it.kind.name.equals(q, true) }
    if (kind.isNotEmpty()) return kind.singleOrNull()
    // Slugging drops non-ASCII letters, so two distinct names can share even a non-empty slug.
    val slug = slugOf(q)
    if (slug.isNotEmpty() && q.all { it.code < 128 }) {
        val matches = all.filter { p -> p.name.all { it.code < 128 } && slugOf(p.name) == slug }
        if (matches.isNotEmpty()) return matches.singleOrNull()
    }
    return all.singleOrNull { it.name.contains(q, true) || it.nickname?.contains(q, true) == true }
}

private fun resolveProviderModel(store: ProviderStore, raw: String): Pair<Provider, String>? {
    val t = raw.trim()
    if (t.isEmpty()) return null
    // Try explicit provider/model or provider:model
    val sep = t.firstOrNull { it == '/' || it == ':' }
    if (sep != null) {
        val left = t.substringBefore(sep).trim()
        val right = t.substringAfter(sep).trim()
        val p = findProvider(store, left)
        if (p != null && right.isNotEmpty()) return p to right
    }
    // Unambiguous model lookup across connected providers
    val matches = store.providers.value.mapNotNull { p ->
        val listed = p.models.orEmpty().firstOrNull { it.id.equals(t, ignoreCase = true) }?.id
            ?: p.typedModels.firstOrNull { it.equals(t, ignoreCase = true) }
            ?: p.verifiedModels.firstOrNull { it.equals(t, ignoreCase = true) }
            ?: store.configs.value.firstOrNull { it.providerId == p.id && it.model.equals(t, ignoreCase = true) }?.model
        listed?.let { p to it }
    }
    if (matches.size == 1) return matches.first()
    // If exactly one provider is connected and model looks valid, bind to that provider
    if (matches.isEmpty() && store.providers.value.size == 1) {
        val sole = store.providers.value.first()
        return sole to t
    }
    return null
}

private fun validateModelForProvider(store: ProviderStore, p: Provider, model: String): String? {
    val clean = model.trim()
    if (clean.isEmpty()) return "Model name cannot be empty."
    if (p.kind == ProviderConfig.Kind.Vertex) {
        val okVertex = runCatching { VertexEndpoints.validateModelId(clean) }.isSuccess
        if (!okVertex) return "Invalid Vertex AI model ID '$clean'."
    }
    val known = p.models.orEmpty().map { it.id } + p.typedModels + p.verifiedModels +
        store.configs.value.filter { it.providerId == p.id }.map { it.model }
    // If provider has a listed catalog and model isn't in it, still check exact match case-insensitively
    // or verify non-empty valid ID if provider allows typed/custom models; reject obvious typos when catalog is non-empty!
    if (p.models != null && p.models.isNotEmpty() && known.none { it.equals(clean, ignoreCase = true) }) {
        // Reject unknown catalog models when provider has a non-empty catalog
        return "Model '$clean' was not found under provider '${p.name}'. Available models: ${p.models.take(15).joinToString(", ") { it.id }}."
    }
    return null
}

private fun validateRoleModelInput(store: ProviderStore, role: ModelRole, raw: String): SettingValidation {
    val t = raw.trim()
    if (t.isEmpty()) return SettingValidation.Invalid("Model value cannot be empty.")
    if (t.equals("off", ignoreCase = true)) {
        return if (role == ModelRole.Vision) SettingValidation.Ok("off")
        else SettingValidation.Invalid("Role '${role.name.lowercase(Locale.ROOT)}' cannot be turned off.")
    }
    if (t.equals("same_as_main", ignoreCase = true) || t.equals("same", ignoreCase = true)) {
        return if (role != ModelRole.Main) SettingValidation.Ok("same_as_main")
        else SettingValidation.Invalid("Main role cannot use 'same_as_main'.")
    }
    if (t.startsWith("group:", ignoreCase = true)) {
        val ref = t.substringAfter(':').trim()
        val g = store.groups.value.firstOrNull { it.id.equals(ref, ignoreCase = true) || it.name.equals(ref, ignoreCase = true) }
            ?: return SettingValidation.Invalid("Model group '$ref' not found.")
        if (!store.groupUsable(g, role)) {
            return SettingValidation.Invalid("Model group '${g.name}' is not usable for role '${role.name.lowercase(Locale.ROOT)}'.")
        }
        return SettingValidation.Ok("group:${g.id}", displayValue = "group:${g.name}")
    }
    val resolved = resolveProviderModel(store, t)
        ?: return SettingValidation.Invalid(
            "Could not resolve provider/model '$t'. Use '<provider>/<model>'. Connected providers: ${store.providers.value.joinToString(", ") { it.name }.ifBlank { "none" }}.",
        )
    val (provider, rawModel) = resolved
    val exactModel = provider.models.orEmpty().firstOrNull { it.id.equals(rawModel, ignoreCase = true) }?.id ?: rawModel
    validateModelForProvider(store, provider, exactModel)?.let { return SettingValidation.Invalid(it) }
    val caps = capabilitiesFor(store, provider, exactModel, role)
    val candidate = ProviderConfig("check", provider.kind, provider.baseUrl, exactModel, caps, provider.name, provider.id, provider.projectId, provider.location)
    if (candidate.model.isBlank()) {
        return SettingValidation.Invalid("Model '${provider.name}/$exactModel' cannot be used for chat.")
    }
    return SettingValidation.Ok("model:${provider.id}|$exactModel", displayValue = "${provider.name}/$exactModel")
}

internal fun mainModelProbePassed(timeoutMs: Long = 30_000L, probe: suspend () -> ProbeResult): Boolean {
    val deadline = TimeSource.Monotonic.markNow() + timeoutMs.milliseconds
    val result = runBlocking(Dispatchers.IO) { withTimeoutOrNull(timeoutMs) { probe() } }
    // 阻塞式适配器可能在超时后才返回成功，期间没有挂起点来响应取消。
    return result == ProbeResult.ToolCalled && !deadline.hasPassedNow()
}

private fun applyRoleModel(store: ProviderStore, role: ModelRole, normalized: String): SettingActionResult {
    when {
        normalized == "off" -> {
            if (!store.choose(role, RoleChoice.Off)) throw IllegalArgumentException("Could not disable $role role.")
        }
        normalized == "same_as_main" -> {
            if (!store.choose(role, RoleChoice.SameAsMain)) throw IllegalArgumentException("Could not set $role to same_as_main.")
        }
        normalized.startsWith("group:") -> {
            val gid = normalized.removePrefix("group:")
            if (!store.choose(role, RoleChoice.Group(gid))) throw IllegalArgumentException("Could not select group '$gid'.")
        }
        normalized.startsWith("model:") -> {
            val body = normalized.removePrefix("model:")
            val pid = body.substringBefore('|')
            val model = body.substringAfter('|')
            val p = store.provider(pid) ?: throw IllegalArgumentException("Provider '$pid' not found.")
            val caps = capabilitiesFor(store, p, model, role)
            val previousChoice = store.roles.value[role]
            val verifyMain = role == ModelRole.Main && !store.isMainModel(pid, model)
            if (verifyMain) {
                val passed = mainModelProbePassed {
                    store.probe(
                        p.kind, p.baseUrl, store.providerKeys(pid).firstOrNull(), p.sessionHeader,
                        model, p.models?.firstOrNull { it.id == model }?.endpoint, caps, providerId = pid,
                    )
                }
                require(passed) { "Main model tool call verification failed." }
            }
            // 网络探测不持锁。和手动切换共用同一把锁，避免迟到的结果覆盖新选择。
            synchronized(store) {
                if (verifyMain) {
                    require(store.provider(pid) == p) { "Provider changed during verification. Please retry." }
                    require(store.roles.value[role] == previousChoice) { "Main model changed during verification. Please retry." }
                }
                require(store.use(role, p.id, model, caps)) {
                    "Failed to assign '${p.name}/$model' to ${role.name.lowercase(Locale.ROOT)} role."
                }
                if (verifyMain) store.markVerified(pid, model)
            }
        }
        else -> throw IllegalArgumentException("Unsupported model selection format.")
    }
    return SettingActionResult(newDisplay = describeRole(store, role))
}

private fun capabilitiesFor(store: ProviderStore, p: Provider, model: String, role: ModelRole): Capabilities {
    val existing = store.configs.value.firstOrNull { it.providerId == p.id && it.model == model }?.capabilities
    if (existing != null) return if (role == ModelRole.Main) existing.copy(toolCalls = true) else existing
    val preset = ProviderPresets.forBaseUrl(p.baseUrl)
    val base = preset?.capabilities ?: Capabilities(
        toolCalls = true,
        vision = p.visionOverrides[model] ?: (role == ModelRole.Vision || model.contains("gemini", ignoreCase = true) || model.contains("gpt-4", ignoreCase = true) || model.contains("claude", ignoreCase = true)),
        contextTokens = 128_000,
        reasoning = false,
    )
    val effectiveVision = p.visionOverrides[model] ?: base.vision
    return base.copy(toolCalls = true, vision = effectiveVision)
}

private fun describeFallbacks(store: ProviderStore, role: ModelRole): String {
    val ids = store.roles.value.fallbacks(role)
    if (ids.isEmpty()) return "none"
    return ids.mapNotNull { id -> store.configById(id)?.let { "${it.name}/${it.model}" } }.joinToString(", ").ifBlank { "none" }
}

private fun validateFallbacksInput(store: ProviderStore, role: ModelRole, raw: String): SettingValidation {
    val t = raw.trim()
    if (t.isEmpty() || t.equals("none", ignoreCase = true) || t.equals("clear", ignoreCase = true)) {
        return SettingValidation.Ok("clear", displayValue = "none")
    }
    val items = if (t.startsWith("[")) {
        runCatching {
            (registryJson.parseToJsonElement(t) as? JsonArray)?.map {
                require(it.jsonPrimitive.isString)
                it.jsonPrimitive.content.trim()
            }
        }.getOrNull() ?: return SettingValidation.Invalid("Expected a JSON array of fallback model names.")
    } else {
        t.split(',').map { it.trim() }
    }
    if (items.isEmpty()) return SettingValidation.Ok("clear", displayValue = "none")
    if (items.any { it.isEmpty() }) return SettingValidation.Invalid("Empty fallback model.")
    if (items.size > MAX_FALLBACKS) {
        return SettingValidation.Invalid("At most $MAX_FALLBACKS fallback models are allowed.")
    }
    val resolved = mutableListOf<Pair<Provider, String>>()
    for (item in items) {
        val pair = resolveProviderModel(store, item)
            ?: return SettingValidation.Invalid("Could not resolve fallback model '$item'. Use '<provider>/<model>'.")
        val exact = pair.first.models.orEmpty().firstOrNull { it.id.equals(pair.second, ignoreCase = true) }?.id ?: pair.second
        validateModelForProvider(store, pair.first, exact)?.let { return SettingValidation.Invalid(it) }
        val active = store.configFor(role)
        if (active?.providerId == pair.first.id && active.model == exact) {
            return SettingValidation.Invalid("A model cannot be its own fallback.")
        }
        if (resolved.any { it.first.id == pair.first.id && it.second == exact }) {
            return SettingValidation.Invalid("Duplicate fallback model.")
        }
        resolved += pair.first to exact
    }
    val encoded = buildJsonArray {
        for ((provider, model) in resolved) add(buildJsonObject {
            put("providerId", provider.id)
            put("model", model)
        })
    }.toString()
    return SettingValidation.Ok(encoded, displayValue = resolved.joinToString(", ") { "${it.first.name}/${it.second}" })
}

private fun applyFallbacks(store: ProviderStore, role: ModelRole, normalized: String): SettingActionResult = synchronized(store) {
    val entries = if (normalized == "clear") emptyList() else registryJson.parseToJsonElement(normalized) as JsonArray
    val configs = entries.map { entry ->
        val target = entry as JsonObject
        val pid = target.getValue("providerId").jsonPrimitive.content
        val model = target.getValue("model").jsonPrimitive.content
        val p = requireNotNull(store.provider(pid)) { "Provider '$pid' not found." }
        validateModelForProvider(store, p, model)?.let { throw IllegalArgumentException(it) }
        store.configs.value.firstOrNull { it.providerId == pid && it.model == model }
            ?: ProviderConfig(store.newId(), p.kind, p.baseUrl, model, capabilitiesFor(store, p, model, role), p.name, pid, p.projectId, p.location)
    }
    store.replaceFallbacks(role, configs)
    SettingActionResult(newDisplay = describeFallbacks(store, role))
}

private fun describeModelContext(store: ProviderStore, role: ModelRole): String {
    val cfg = store.configFor(role) ?: return "none"
    val p = store.provider(cfg.providerId) ?: return "default"
    val s = p.contextSettings[cfg.model] ?: ModelContextSettings()
    return buildJsonObject {
        put("model", "${p.name}/${cfg.model}")
        put("windowTokens", s.windowTokens?.toString() ?: "default")
        put("triggerTokens", s.triggerTokens?.toString() ?: "default")
        put("readTimeoutSeconds", s.readTimeoutSeconds?.toString() ?: "default")
    }.toString()
}

private fun validateModelContext(store: ProviderStore, role: ModelRole, raw: String): SettingValidation {
    val cfg = store.configFor(role)
        ?: return SettingValidation.Invalid("No active model configured for ${role.name.lowercase(Locale.ROOT)} role.")
    val t = raw.trim()
    if (t.equals("default", ignoreCase = true) || t.equals("reset", ignoreCase = true)) {
        return SettingValidation.Ok("default")
    }
    val obj = parseJsonObj(t)
        ?: return SettingValidation.Invalid("Pass 'default' or JSON {\"windowTokens\": int|null, \"triggerTokens\": int|null, \"readTimeoutSeconds\": int|null}.")
    for (key in listOf("windowTokens", "triggerTokens", "readTimeoutSeconds")) {
        val value = obj[key] ?: continue
        if (value === kotlinx.serialization.json.JsonNull) continue
        if (value !is JsonPrimitive || value.isString || value.intOrNull == null) {
            return SettingValidation.Invalid("$key must be an integer or null.")
        }
    }

    val cur = store.provider(cfg.providerId)?.contextSettings?.get(cfg.model) ?: ModelContextSettings()
    val window = if ("windowTokens" in obj) obj.intOrNull("windowTokens") else cur.windowTokens
    val trigger = if ("triggerTokens" in obj) obj.intOrNull("triggerTokens") else cur.triggerTokens
    val timeout = if ("readTimeoutSeconds" in obj) obj.intOrNull("readTimeoutSeconds") else cur.readTimeoutSeconds
    val candidate = ModelContextSettings(window, trigger, timeout)
    if (!candidate.validFor(cfg.capabilities.contextTokens)) {
        return SettingValidation.Invalid("Invalid context/timeout values for '${cfg.model}'. Ensure positive numbers within valid window/trigger/timeout bounds.")
    }
    return SettingValidation.Ok(
        buildJsonObject {
            window?.let { put("windowTokens", it) }
            trigger?.let { put("triggerTokens", it) }
            timeout?.let { put("readTimeoutSeconds", it) }
        }.toString(),
    )
}

private fun applyModelContext(store: ProviderStore, role: ModelRole, normalized: String): SettingActionResult {
    val cfg = store.configFor(role) ?: throw IllegalStateException("No active model for $role.")
    val settings = if (normalized == "default") {
        ModelContextSettings()
    } else {
        val obj = parseJsonObj(normalized)!!
        ModelContextSettings(
            windowTokens = obj.intOrNull("windowTokens"),
            triggerTokens = obj.intOrNull("triggerTokens"),
            readTimeoutSeconds = obj.intOrNull("readTimeoutSeconds"),
        )
    }
    if (!store.setModelContext(cfg.id, settings)) {
        throw IllegalArgumentException("Could not save model context settings.")
    }
    return SettingActionResult(newDisplay = describeModelContext(store, role))
}

private fun providersJsonSummary(store: ProviderStore): String = buildJsonArray {
    for (p in store.providers.value) {
        add(buildJsonObject {
            put("id", p.id)
            put("name", p.name)
            p.nickname?.let { put("nickname", it) }
            put("kind", p.kind.name.lowercase(Locale.ROOT))
            put("baseUrl", p.baseUrl)
            if (p.kind == ProviderConfig.Kind.Vertex) {
                put("projectId", p.projectId)
                put("location", p.location.ifBlank { VertexEndpoints.DEFAULT_LOCATION })
            }
            put("credentials", describeProviderKeyStatus(store, p))
            put("modelCount", p.models?.size ?: 0)
            put("models", buildJsonArray {
                ((p.models.orEmpty().map { it.id }) + p.typedModels + p.verifiedModels).distinct().take(20).forEach { add(it) }
            })
        })
    }
}.toString()

private fun validateAddProvider(raw: String): SettingValidation {
    val obj = parseJsonObj(raw)
        ?: return SettingValidation.Invalid("Expected JSON object with name, kind, baseUrl (for non-vertex), and apiKey or serviceAccountJson.")
    val kindRaw = obj.str("kind")?.lowercase(Locale.ROOT) ?: "openai_compat"
    val kind = when (kindRaw) {
        "openai_compat", "openai", "openaicompat" -> ProviderConfig.Kind.OpenAiCompat
        "openai_responses", "responses", "openairesponses" -> ProviderConfig.Kind.OpenAiResponses
        "anthropic", "claude" -> ProviderConfig.Kind.Anthropic
        "gemini", "google" -> ProviderConfig.Kind.Gemini
        "vertex", "vertex_ai", "vertexai" -> ProviderConfig.Kind.Vertex
        "chatgpt", "xai" -> return SettingValidation.Invalid("OAuth account providers ($kindRaw) require interactive browser sign-in in Settings > Models.")
        else -> return SettingValidation.Invalid("Unsupported provider kind '$kindRaw'. Allowed: openai_compat, openai_responses, anthropic, gemini, vertex.")
    }
    val name = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (kind == ProviderConfig.Kind.Vertex) "Vertex AI" else return SettingValidation.Invalid("Missing required 'name'.")
    if (kind == ProviderConfig.Kind.Vertex) {
        val saJson = obj.str("serviceAccountJson") ?: obj.str("apiKey")
            ?: return SettingValidation.Invalid("Vertex AI requires 'serviceAccountJson' (Google Cloud service account JSON).")
        val sa = runCatching { VertexServiceAccount.parse(saJson) }.getOrNull()
            ?: return SettingValidation.Invalid("Invalid Vertex AI service account JSON (requires type='service_account', client_email, and valid PEM private_key).")
        val projectId = obj.str("projectId")?.trim()?.takeIf { it.isNotEmpty() } ?: sa.projectId
        runCatching { VertexEndpoints.validateProjectId(projectId) }.getOrNull()
            ?: return SettingValidation.Invalid("Invalid Vertex AI projectId '$projectId'.")
        val location = obj.str("location")?.trim()?.takeIf { it.isNotEmpty() } ?: VertexEndpoints.DEFAULT_LOCATION
        runCatching { VertexEndpoints.normalizeLocation(location) }.getOrNull()
            ?: return SettingValidation.Invalid("Invalid Vertex AI location '$location'.")
    } else {
        val baseUrl = obj.str("baseUrl") ?: return SettingValidation.Invalid("Missing required 'baseUrl'.")
        if (Provider.cleanBaseUrl(baseUrl) == null) {
            return SettingValidation.Invalid("Invalid 'baseUrl'. Must be a valid http:// or https:// URL.")
        }
    }
    return SettingValidation.Ok(raw.trim(), displayValue = "add provider '$name' (${kind.name.lowercase(Locale.ROOT)})")
}

private fun applyAddProvider(store: ProviderStore, normalized: String): SettingActionResult {
    val obj = parseJsonObj(normalized)!!
    val kindRaw = obj.str("kind")?.lowercase(Locale.ROOT) ?: "openai_compat"
    val kind = when (kindRaw) {
        "openai_responses", "responses", "openairesponses" -> ProviderConfig.Kind.OpenAiResponses
        "anthropic", "claude" -> ProviderConfig.Kind.Anthropic
        "gemini", "google" -> ProviderConfig.Kind.Gemini
        "vertex", "vertex_ai", "vertexai" -> ProviderConfig.Kind.Vertex
        else -> ProviderConfig.Kind.OpenAiCompat
    }
    val name = obj.str("name")?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (kind == ProviderConfig.Kind.Vertex) "Vertex AI" else "Custom Provider"
    val nickname = obj.str("nickname")
    val models = (obj["models"] as? JsonArray)?.mapNotNull { el ->
        (el as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }.orEmpty().map { ListedModel(it) }

    val provider = if (kind == ProviderConfig.Kind.Vertex) {
        val saJson = obj.str("serviceAccountJson") ?: obj.str("apiKey")!!
        val sa = VertexServiceAccount.parse(saJson)
        val projectId = obj.str("projectId")?.trim()?.takeIf { it.isNotEmpty() } ?: sa.projectId
        val location = VertexEndpoints.normalizeLocation(obj.str("location")?.trim()?.takeIf { it.isNotEmpty() } ?: VertexEndpoints.DEFAULT_LOCATION)
        store.connect(
            name = name,
            kind = ProviderConfig.Kind.Vertex,
            baseUrl = VertexEndpoints.GLOBAL_HOST,
            apiKey = saJson,
            models = models,
            untested = true,
            nickname = nickname,
            projectId = projectId,
            location = location,
        )
    } else {
        val baseUrl = Provider.cleanBaseUrl(obj.str("baseUrl")!!)!!
        val apiKey = obj.str("apiKey")
        store.connect(
            name = name,
            kind = kind,
            baseUrl = baseUrl,
            apiKey = apiKey,
            models = models,
            untested = true,
            nickname = nickname,
        )
    }
    val keyNote = if (store.hasKey(provider.id)) "key set" else "no key"
    return SettingActionResult(
        newDisplay = "provider '${provider.name}' (${provider.id}, ${provider.kind.name.lowercase(Locale.ROOT)}) connected ($keyNote)",
        skipReadBack = true,
    )
}

private fun defaultImageProtocol(p: Provider?): ImageProtocol = when (p?.kind) {
    ProviderConfig.Kind.Gemini, ProviderConfig.Kind.Vertex -> ImageProtocol.GeminiImage
    ProviderConfig.Kind.Xai -> ImageProtocol.Xai
    else -> ImageProtocol.OpenAiImages
}

internal fun parseJsonObj(raw: String): JsonObject? =
    runCatching { registryJson.parseToJsonElement(raw.trim()) as? JsonObject }.getOrNull()

internal fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.intOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull

internal fun slugOf(name: String): String =
    name.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_')

private fun dictationEntries(dictation: DictationSettings): List<SettingEntry> = listOf(
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.enabled",
            name = "Dictation enabled",
            category = "voice",
            description = "Enable Mika voice dictation pipeline.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.enabled.toString() },
        write = { normalized ->
            dictation.enabled = normalized.toBoolean()
            SettingActionResult(newDisplay = dictation.enabled.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.input_mode",
            name = "Dictation input mode",
            category = "voice",
            description = "How microphone input is triggered in the chat composer ('hold' or 'tap').",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = DictationConfig.INPUT_MODES,
        ),
        read = { dictation.inputMode },
        write = { normalized ->
            dictation.inputMode = normalized
            SettingActionResult(newDisplay = dictation.inputMode)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.cloud_provider",
            name = "Dictation cloud STT provider",
            category = "voice",
            description = "Preferred cloud STT tier ('google' or 'groq'). Uses Vertex AI when configured, otherwise Gemini.",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = DictationConfig.CLOUD_PROVIDERS,
        ),
        read = { dictation.cloudProvider },
        write = { normalized ->
            dictation.cloudProvider = normalized
            SettingActionResult(newDisplay = dictation.cloudProvider)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.cloud_timeout_ms",
            name = "Dictation cloud timeout (ms)",
            category = "voice",
            description = "Timeout in milliseconds before cloud STT falls back to the next tier (2000..30000).",
            type = SettingType.Integer,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            range = "${DictationConfig.MIN_CLOUD_TIMEOUT_MS}..${DictationConfig.MAX_CLOUD_TIMEOUT_MS}",
        ),
        read = { dictation.cloudTimeoutMs.toString() },
        validate = { _, raw ->
            val v = raw.trim().toLongOrNull()
            when {
                v == null -> SettingValidation.Invalid(
                    "Expected an integer in ${DictationConfig.MIN_CLOUD_TIMEOUT_MS}..${DictationConfig.MAX_CLOUD_TIMEOUT_MS}.",
                )
                v !in DictationConfig.MIN_CLOUD_TIMEOUT_MS..DictationConfig.MAX_CLOUD_TIMEOUT_MS ->
                    SettingValidation.Invalid(
                        "Value must be between ${DictationConfig.MIN_CLOUD_TIMEOUT_MS} and ${DictationConfig.MAX_CLOUD_TIMEOUT_MS} ms.",
                    )
                else -> SettingValidation.Ok(v.toString())
            }
        },
        write = { normalized ->
            dictation.cloudTimeoutMs = normalized.toLong()
            SettingActionResult(newDisplay = dictation.cloudTimeoutMs.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.cleanup_provider",
            name = "Dictation cleanup provider",
            category = "voice",
            description = "Model provider used to clean dictated transcripts ('google', 'groq', or 'off').",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
            choices = DictationConfig.CLEANUP_PROVIDERS,
        ),
        read = { dictation.cleanupProvider },
        write = { normalized ->
            dictation.cleanupProvider = normalized
            SettingActionResult(newDisplay = dictation.cleanupProvider)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.auto_detect",
            name = "Dictation auto-detect language",
            category = "voice",
            description = "Automatically detect the spoken language when transcribing dictation.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.autoDetectLanguage.toString() },
        write = { normalized ->
            dictation.autoDetectLanguage = normalized.toBoolean()
            SettingActionResult(newDisplay = dictation.autoDetectLanguage.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.languages",
            name = "Dictation languages",
            category = "voice",
            description = "Comma-separated preferred dictation language codes (supported: ${DictationLanguages.ALL.joinToString(", ") { it.code }}).",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.languages },
        validate = { _, raw ->
            val invalid = DictationLanguages.invalidCodes(raw)
            if (invalid.isNotEmpty()) {
                SettingValidation.Invalid(
                    "Unsupported language code(s): ${invalid.joinToString(", ")}. " +
                        "Supported codes: ${DictationLanguages.ALL.joinToString(", ") { it.code }}.",
                )
            } else {
                SettingValidation.Ok(DictationLanguages.parseLanguageList(raw).joinToString(","))
            }
        },
        write = { normalized ->
            dictation.languages = normalized
            SettingActionResult(newDisplay = dictation.languages)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.review_before_send",
            name = "Dictation review before send",
            category = "voice",
            description = "Insert dictated text into the composer for review instead of sending immediately.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.reviewBeforeSend.toString() },
        write = { normalized ->
            dictation.reviewBeforeSend = normalized.toBoolean()
            SettingActionResult(newDisplay = dictation.reviewBeforeSend.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.auto_send",
            name = "Dictation auto-send",
            category = "voice",
            description = "Automatically send dictated messages when review_before_send is disabled.",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.autoSend.toString() },
        write = { normalized ->
            dictation.autoSend = normalized.toBoolean()
            SettingActionResult(newDisplay = dictation.autoSend.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.store_history",
            name = "Dictation store history",
            category = "voice",
            description = "Keep local dictation history (disabled by default for privacy).",
            type = SettingType.Boolean,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.storeHistory.toString() },
        write = { normalized ->
            dictation.storeHistory = normalized.toBoolean()
            SettingActionResult(newDisplay = dictation.storeHistory.toString())
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.groq_api_key",
            name = "Dictation Groq API key",
            category = "credentials",
            description = "Encrypted Groq API key for optional fast Whisper STT and cleanup. Never returned or echoed. Pass 'clear' to remove (requires confirmation).",
            type = SettingType.Secret,
            sensitivity = SettingSensitivity.Sensitive,
            effect = SettingEffect.Immediate,
        ),
        read = { if (dictation.hasGroqApiKey()) "set" else "not set" },
        effectiveSensitivity = { _, normalized ->
            if (normalized == CLEAR_TOKEN) SettingSensitivity.Destructive else SettingSensitivity.Sensitive
        },
        confirmationSummary = { _, _ ->
            "Clear the stored Groq API key used for dictation."
        },
        validate = { _, raw ->
            val trimmed = raw.trim()
            when {
                trimmed.isEmpty() -> SettingValidation.Invalid("Groq API key cannot be empty. Pass a key or 'clear'.")
                trimmed.equals("clear", ignoreCase = true) -> SettingValidation.Ok(CLEAR_TOKEN, displayValue = "clear")
                else -> SettingValidation.Ok(trimmed, displayValue = if (dictation.hasGroqApiKey()) "key replaced" else "key set")
            }
        },
        write = { normalized ->
            if (normalized == CLEAR_TOKEN) {
                dictation.setGroqApiKey("")
                SettingActionResult(newDisplay = "cleared", skipReadBack = true)
            } else {
                val had = dictation.hasGroqApiKey()
                dictation.setGroqApiKey(normalized)
                SettingActionResult(newDisplay = if (had) "key replaced" else "key set", skipReadBack = true)
            }
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.dictionary.add",
            name = "Add dictation dictionary term",
            category = "voice",
            description = "Add a custom word or proper noun to Mika's personal dictation dictionary.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.dictionary.terms().joinToString(", ").ifBlank { "(empty)" } },
        validate = { _, raw ->
            val clean = raw.trim()
            if (clean.isEmpty()) SettingValidation.Invalid("Dictionary term cannot be empty.")
            else SettingValidation.Ok(clean)
        },
        write = { normalized ->
            dictation.addDictionaryTerm(normalized)
            SettingActionResult(newDisplay = "added '$normalized' (${dictation.dictionary.terms().size} terms)", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "dictation.dictionary.remove",
            name = "Remove dictation dictionary term",
            category = "voice",
            description = "Remove a word or proper noun from Mika's personal dictation dictionary.",
            type = SettingType.String,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.Immediate,
        ),
        read = { dictation.dictionary.terms().joinToString(", ").ifBlank { "(empty)" } },
        validate = { _, raw ->
            val clean = raw.trim()
            if (clean.isEmpty()) SettingValidation.Invalid("Dictionary term cannot be empty.")
            else SettingValidation.Ok(clean)
        },
        write = { normalized ->
            dictation.removeDictionaryTerm(normalized)
            SettingActionResult(newDisplay = "removed '$normalized' (${dictation.dictionary.terms().size} terms)", skipReadBack = true)
        },
    ),
    SettingEntry(
        definition = SettingDefinition(
            id = "model.light.provider_mode",
            name = "Light model provider mode",
            category = "models",
            description = "Routing mode for the Light model role ('local', 'cloud', or 'auto').",
            type = SettingType.Enum,
            sensitivity = SettingSensitivity.Normal,
            effect = SettingEffect.NextTask,
            choices = LightProviderMode.entries.map { it.id },
        ),
        read = { dictation.lightProviderMode.id },
        write = { normalized ->
            val mode = LightProviderMode.entries.first { it.id.equals(normalized, ignoreCase = true) }
            dictation.lightProviderMode = mode
            SettingActionResult(newDisplay = dictation.lightProviderMode.id)
        },
    ),
)

private fun localModelsFolderEntry(store: LocalModelStore): SettingEntry = SettingEntry(
    definition = SettingDefinition(
        id = "local_models.folder",
        name = "Local models folder",
        category = "models",
        description = "Shared folder path used for downloaded and imported on-device models. Pass 'default' to reset.",
        type = SettingType.String,
        sensitivity = SettingSensitivity.Normal,
        effect = SettingEffect.Immediate,
    ),
    read = { store.folderDisplay.value },
    write = { normalized ->
        val clean = normalized.trim()
        if (clean.isEmpty() || clean.equals("default", ignoreCase = true)) {
            store.setFolderPath(null)
        } else {
            store.setFolderPath(clean)
        }
        SettingActionResult(newDisplay = store.folderDisplay.value)
    },
)
