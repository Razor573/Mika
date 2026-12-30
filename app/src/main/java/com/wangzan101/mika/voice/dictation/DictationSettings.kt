package com.wangzan101.mika.voice.dictation

// Dictation pipeline design inspired by Tokalot (MIT License).

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.core.dictation.CleanupProvider
import com.wangzan101.mika.core.dictation.DictationLanguages
import com.wangzan101.mika.core.dictation.DictionaryEntry
import com.wangzan101.mika.core.dictation.EntrySource
import com.wangzan101.mika.core.dictation.PersonalDictionary
import com.wangzan101.mika.core.model.local.LightProviderMode
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Base64
import java.util.Locale

data class DictationConfig(
    val enabled: Boolean = true,
    val inputMode: String = INPUT_HOLD,
    val cloudProvider: String = CLOUD_VERTEX,
    val cloudTimeoutMs: Long = DEFAULT_CLOUD_TIMEOUT_MS,
    val cleanupProvider: String = CLEANUP_VERTEX,
    val autoDetectLanguage: Boolean = true,
    val selectedLanguages: List<String> = DictationLanguages.parseLanguageList(DEFAULT_LANGUAGES),
    val reviewBeforeSend: Boolean = true,
    val autoSend: Boolean = false,
    val storeHistory: Boolean = false,
    val lightProviderMode: LightProviderMode = LightProviderMode.Auto,
) {
    val languages: String
        get() = selectedLanguages.joinToString(",")

    fun cleanupProviderEnum(): CleanupProvider =
        CleanupProvider.entries.firstOrNull { it.id.equals(cleanupProvider, ignoreCase = true) }
            ?: CleanupProvider.Vertex

    companion object {
        const val INPUT_HOLD = "hold"
        const val INPUT_TAP = "tap"
        const val CLOUD_VERTEX = "vertex"
        const val CLOUD_GROQ = "groq"
        const val CLEANUP_VERTEX = "vertex"
        const val CLEANUP_GROQ = "groq"
        const val CLEANUP_LOCAL_GEMMA = "local_gemma"
        const val CLEANUP_OFF = "off"
        const val DEFAULT_CLOUD_TIMEOUT_MS = 8_000L
        const val MIN_CLOUD_TIMEOUT_MS = 2_000L
        const val MAX_CLOUD_TIMEOUT_MS = 30_000L
        const val DEFAULT_LANGUAGES = "az,en,ru,es"

        val INPUT_MODES = listOf(INPUT_HOLD, INPUT_TAP)
        val CLOUD_PROVIDERS = listOf(CLOUD_VERTEX, CLOUD_GROQ)
        val CLEANUP_PROVIDERS = listOf(CLEANUP_VERTEX, CLEANUP_GROQ, CLEANUP_LOCAL_GEMMA, CLEANUP_OFF)
    }
}

class DictationSettings(
    private val prefs: SharedPreferences,
    private val keyFile: File? = null,
    private val cipher: KeyCipher,
) {
    private val _state = MutableStateFlow(loadConfig())
    val state: StateFlow<DictationConfig> = _state.asStateFlow()

    val dictionary: PersonalDictionary = PersonalDictionary(loadDictionaryEntries())

    var enabled: Boolean
        get() = _state.value.enabled
        set(value) = update { it.copy(enabled = value) }

    var inputMode: String
        get() = _state.value.inputMode
        set(value) {
            val clean = value.trim().lowercase(Locale.ROOT)
            require(clean in DictationConfig.INPUT_MODES) { "Invalid input mode: $value" }
            update { it.copy(inputMode = clean) }
        }

    var cloudProvider: String
        get() = _state.value.cloudProvider
        set(value) {
            val clean = value.trim().lowercase(Locale.ROOT)
            require(clean in DictationConfig.CLOUD_PROVIDERS) { "Invalid cloud provider: $value" }
            update { it.copy(cloudProvider = clean) }
        }

    var cloudTimeoutMs: Long
        get() = _state.value.cloudTimeoutMs
        set(value) {
            val clamped = value.coerceIn(DictationConfig.MIN_CLOUD_TIMEOUT_MS, DictationConfig.MAX_CLOUD_TIMEOUT_MS)
            update { it.copy(cloudTimeoutMs = clamped) }
        }

    var cleanupProvider: String
        get() = _state.value.cleanupProvider
        set(value) {
            val clean = value.trim().lowercase(Locale.ROOT)
            require(clean in DictationConfig.CLEANUP_PROVIDERS) { "Invalid cleanup provider: $value" }
            update { it.copy(cleanupProvider = clean) }
        }

    var autoDetectLanguage: Boolean
        get() = _state.value.autoDetectLanguage
        set(value) = update { it.copy(autoDetectLanguage = value) }

    var languages: String
        get() = _state.value.selectedLanguages.joinToString(",")
        set(value) = setSelectedLanguages(DictationLanguages.parseLanguageList(value))

    fun setSelectedLanguages(codes: List<String>) {
        val cleaned = DictationLanguages.parseLanguageList(codes.joinToString(","))
        update { it.copy(selectedLanguages = cleaned) }
    }

    var reviewBeforeSend: Boolean
        get() = _state.value.reviewBeforeSend
        set(value) = update { it.copy(reviewBeforeSend = value) }

    var autoSend: Boolean
        get() = _state.value.autoSend
        set(value) = update { it.copy(autoSend = value) }

    var storeHistory: Boolean
        get() = _state.value.storeHistory
        set(value) = update { it.copy(storeHistory = value) }

    var lightProviderMode: LightProviderMode
        get() = _state.value.lightProviderMode
        set(value) = update { it.copy(lightProviderMode = value) }

    @Synchronized
    fun groqApiKey(): String {
        val encoded = prefs.getString(KEY_GROQ_API_KEY_ENC, null)?.trim().orEmpty()
        if (encoded.isEmpty()) return ""
        return runCatching {
            val bytes = cipher.decrypt(Base64.getDecoder().decode(encoded))
            try {
                String(bytes, Charsets.UTF_8).trim()
            } finally {
                bytes.fill(0)
            }
        }.getOrDefault("")
    }

    @Synchronized
    fun hasGroqApiKey(): Boolean = groqApiKey().isNotBlank()

    @Synchronized
    fun setGroqApiKey(key: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_GROQ_API_KEY_ENC).apply()
            return
        }
        val plain = trimmed.toByteArray(Charsets.UTF_8)
        try {
            val encoded = Base64.getEncoder().encodeToString(cipher.encrypt(plain))
            prefs.edit().putString(KEY_GROQ_API_KEY_ENC, encoded).apply()
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    fun addDictionaryTerm(term: String) {
        dictionary.addManual(term)
        saveDictionaryEntries()
    }

    @Synchronized
    fun removeDictionaryTerm(term: String) {
        dictionary.remove(term)
        saveDictionaryEntries()
    }

    @Synchronized
    fun persistDictionary() {
        saveDictionaryEntries()
    }

    @Synchronized
    private fun update(transform: (DictationConfig) -> DictationConfig) {
        val next = transform(_state.value)
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_INPUT_MODE, next.inputMode)
            .putString(KEY_CLOUD_PROVIDER, next.cloudProvider)
            .putLong(KEY_CLOUD_TIMEOUT_MS, next.cloudTimeoutMs)
            .putString(KEY_CLEANUP_PROVIDER, next.cleanupProvider)
            .putBoolean(KEY_AUTO_DETECT_LANGUAGE, next.autoDetectLanguage)
            .putString(KEY_LANGUAGES, next.selectedLanguages.joinToString(","))
            .putBoolean(KEY_REVIEW_BEFORE_SEND, next.reviewBeforeSend)
            .putBoolean(KEY_AUTO_SEND, next.autoSend)
            .putBoolean(KEY_STORE_HISTORY, next.storeHistory)
            .putString(KEY_LIGHT_PROVIDER_MODE, next.lightProviderMode.id)
            .apply()
        _state.value = next
    }

    private fun loadConfig(): DictationConfig {
        var cleanupProvider = prefs.getString(KEY_CLEANUP_PROVIDER, DictationConfig.CLEANUP_VERTEX)
            ?.takeIf { it in DictationConfig.CLEANUP_PROVIDERS } ?: DictationConfig.CLEANUP_VERTEX
        if (prefs.contains(KEY_CLEANUP_LEVEL)) {
            val legacyLevel = prefs.getString(KEY_CLEANUP_LEVEL, null)?.trim()?.lowercase(Locale.ROOT)
            val editor = prefs.edit().remove(KEY_CLEANUP_LEVEL)
            if (legacyLevel == LEGACY_LEVEL_RAW) {
                cleanupProvider = CleanupProvider.Off.id
                editor.putString(KEY_CLEANUP_PROVIDER, cleanupProvider)
            }
            editor.apply()
        }
        val storedLanguages = prefs.getString(KEY_LANGUAGES, null)
        val selectedLanguages = if (storedLanguages == null) {
            DictationLanguages.parseLanguageList(DictationConfig.DEFAULT_LANGUAGES)
        } else {
            DictationLanguages.parseLanguageList(storedLanguages).ifEmpty {
                if (storedLanguages.isBlank()) emptyList()
                else DictationLanguages.parseLanguageList(DictationConfig.DEFAULT_LANGUAGES)
            }
        }
        val lightModeId = prefs.getString(KEY_LIGHT_PROVIDER_MODE, LightProviderMode.Auto.id)
            ?: LightProviderMode.Auto.id
        val lightMode = LightProviderMode.entries.firstOrNull { it.id.equals(lightModeId, ignoreCase = true) }
            ?: LightProviderMode.Auto
        return DictationConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            inputMode = prefs.getString(KEY_INPUT_MODE, DictationConfig.INPUT_HOLD)
                ?.takeIf { it in DictationConfig.INPUT_MODES } ?: DictationConfig.INPUT_HOLD,
            cloudProvider = prefs.getString(KEY_CLOUD_PROVIDER, DictationConfig.CLOUD_VERTEX)
                ?.takeIf { it in DictationConfig.CLOUD_PROVIDERS } ?: DictationConfig.CLOUD_VERTEX,
            cloudTimeoutMs = prefs.getLong(KEY_CLOUD_TIMEOUT_MS, DictationConfig.DEFAULT_CLOUD_TIMEOUT_MS)
                .coerceIn(DictationConfig.MIN_CLOUD_TIMEOUT_MS, DictationConfig.MAX_CLOUD_TIMEOUT_MS),
            cleanupProvider = cleanupProvider,
            autoDetectLanguage = prefs.getBoolean(KEY_AUTO_DETECT_LANGUAGE, true),
            selectedLanguages = selectedLanguages,
            reviewBeforeSend = prefs.getBoolean(KEY_REVIEW_BEFORE_SEND, true),
            autoSend = prefs.getBoolean(KEY_AUTO_SEND, false),
            storeHistory = prefs.getBoolean(KEY_STORE_HISTORY, false),
            lightProviderMode = lightMode,
        )
    }

    private fun loadDictionaryEntries(): List<DictionaryEntry> {
        val raw = prefs.getString(KEY_DICTIONARY_JSON, null)?.trim().orEmpty()
        if (raw.isEmpty()) return emptyList()
        return runCatching {
            val arr: JsonArray = jsonParser.parseToJsonElement(raw).jsonArray
            arr.mapNotNull { el ->
                val obj: JsonObject = el.jsonObject
                val term = obj["term"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (term.isEmpty()) return@mapNotNull null
                val sourceName = obj["source"]?.jsonPrimitive?.content ?: EntrySource.Manual.name
                val source = EntrySource.entries.firstOrNull { it.name.equals(sourceName, ignoreCase = true) }
                    ?: EntrySource.Manual
                val confirmations = obj["confirmations"]?.jsonPrimitive?.intOrNull ?: 1
                DictionaryEntry(term = term, source = source, confirmations = confirmations)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveDictionaryEntries() {
        val arr = buildJsonArray {
            for (entry in dictionary.entries()) {
                add(
                    buildJsonObject {
                        put("term", entry.term)
                        put("source", entry.source.name)
                        put("confirmations", entry.confirmations)
                    },
                )
            }
        }
        prefs.edit().putString(KEY_DICTIONARY_JSON, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "mika_dictation"
        private const val KEY_ALIAS = "mika-dictation-groq-key"
        const val KEY_GROQ_API_KEY_ENC = "groq_api_key_enc"
        private const val KEY_FILE_NAME = "dictation-groq-key.bin"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_INPUT_MODE = "input_mode"
        private const val KEY_CLOUD_PROVIDER = "cloud_provider"
        private const val KEY_CLOUD_TIMEOUT_MS = "cloud_timeout_ms"
        private const val KEY_CLEANUP_PROVIDER = "cleanup_provider"
        private const val KEY_CLEANUP_LEVEL = "cleanup_level"
        private const val LEGACY_LEVEL_RAW = "raw"
        private const val KEY_AUTO_DETECT_LANGUAGE = "auto_detect_language"
        private const val KEY_LANGUAGES = "languages"
        private const val KEY_REVIEW_BEFORE_SEND = "review_before_send"
        private const val KEY_AUTO_SEND = "auto_send"
        private const val KEY_STORE_HISTORY = "store_history"
        private const val KEY_LIGHT_PROVIDER_MODE = "light_provider_mode"
        private const val KEY_DICTIONARY_JSON = "personal_dictionary_json"

        private val jsonParser = Json { ignoreUnknownKeys = true }

        @Volatile private var instance: DictationSettings? = null

        fun get(context: Context): DictationSettings = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: DictationSettings(
                prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                keyFile = File(File(app.filesDir, "settings"), KEY_FILE_NAME),
                cipher = KeystoreKeyCipher(KEY_ALIAS),
            ).also { instance = it }
        }
    }
}
