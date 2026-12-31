package com.wangzan101.mika.voice.dictation

// Dictation pipeline design inspired by Tokalot (MIT License).

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.dictation.CleanupProvider
import com.wangzan101.mika.core.dictation.DictationAttempt
import com.wangzan101.mika.core.dictation.DictationAttemptRecord
import com.wangzan101.mika.core.dictation.DictationAttemptStore
import com.wangzan101.mika.core.dictation.DictationCleanup
import com.wangzan101.mika.core.dictation.DictationEngine
import com.wangzan101.mika.core.dictation.DictationException
import com.wangzan101.mika.core.dictation.DictationLadder
import com.wangzan101.mika.core.dictation.DictationLanguages
import com.wangzan101.mika.core.dictation.DictationSafetyGates
import com.wangzan101.mika.core.dictation.DictationTier
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.local.LocalLightRouter
import com.wangzan101.mika.core.model.local.SmallTaskKind
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.oauth.VertexEndpoints
import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.localmodel.LiteRtLmChatModel
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.hasKey
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.settings.providerKey
import com.wangzan101.mika.settings.vertexTokenProviderFor
import com.wangzan101.mika.voice.Wav
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.ondevice.OnDeviceEngines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class DictationUiState(
    val recording: Boolean = false,
    val level: Float = 0f,
    val partial: String = "",
    val rawText: String = "",
    val cleanedText: String = "",
    val canUndo: Boolean = false,
    val error: String? = null,
    val tierUsed: DictationTier? = null,
)

data class DictationAttemptLog(
    val tier: String,
    val ok: Boolean,
    val detail: String = "",
)

/** Read-only diagnostic snapshot of dictation & local-model readiness for `diag_health`. */
data class DictationHealthSnapshot(
    val enabled: Boolean,
    val inputMode: String,
    val cloudProvider: String,
    val cleanupProvider: String,
    val lightProviderMode: String,
    val autoDetectLanguage: Boolean = true,
    val selectedLanguages: List<String> = emptyList(),
    val hasGroqKey: Boolean,
    val localSttInstalled: Boolean,
    val localGemmaInstalled: Boolean,
    val paused: Boolean,
    val lastTierUsed: String? = null,
    val lastError: String? = null,
    val recentAttempts: List<DictationAttemptLog> = emptyList(),
    val persistedAttempts: List<DictationAttemptRecord> = emptyList(),
)

class DictationController(
    private val settings: DictationSettings,
    private val isPaused: () -> Boolean,
    private val localModels: LocalModelStore? = null,
    private val enginesProvider: () -> Map<DictationTier, DictationEngine> = { emptyMap() },
    private val cleanupLlmProvider: (CleanupProvider) -> (suspend (String, String) -> String)? = { null },
    private val memorySeeder: () -> Unit = {},
    private val attemptStore: DictationAttemptStore? = null,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClockMs: () -> Long = System::currentTimeMillis,
) {
    private val cleanup = DictationCleanup(DictationSafetyGates())
    private val _uiState = MutableStateFlow(DictationUiState())
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()

    private val attemptsLock = Any()
    private val recentAttempts = ArrayDeque<DictationAttemptLog>()

    @Volatile private var lastTierUsed: DictationTier? = null
    @Volatile private var lastError: String? = null

    fun start(language: String? = null): Boolean {
        if (isPaused()) {
            lastError = PAUSED_ERROR
            _uiState.update {
                it.copy(
                    recording = false,
                    level = 0f,
                    error = PAUSED_ERROR,
                )
            }
            return false
        }
        if (!settings.enabled) {
            lastError = DISABLED_ERROR
            _uiState.update {
                it.copy(
                    recording = false,
                    level = 0f,
                    error = DISABLED_ERROR,
                )
            }
            return false
        }
        runCatching { memorySeeder() }
        _uiState.value = DictationUiState(recording = true)
        return true
    }

    fun updateAudioLevel(level: Float) {
        _uiState.update { if (it.recording) it.copy(level = level.coerceIn(0f, 1f)) else it }
    }

    suspend fun finish(
        audioPcm16kMono: ShortArray,
        language: String? = null,
        onRawTranscript: ((String) -> Unit)? = null,
    ): DictationUiState {
        if (isPaused()) {
            lastError = PAUSED_ERROR
            val pausedState = DictationUiState(recording = false, error = PAUSED_ERROR)
            _uiState.value = pausedState
            return pausedState
        }

        val totalStartMs = clockMs()
        val cfg = settings.state.value
        val preferredCloud = if (cfg.cloudProvider == DictationConfig.CLOUD_GROQ) {
            DictationTier.CloudGroq
        } else {
            DictationTier.CloudVertex
        }
        val sttLanguageHint: String? = if (cfg.autoDetectLanguage) {
            null
        } else {
            language?.trim()?.takeIf { it.isNotEmpty() } ?: cfg.selectedLanguages.singleOrNull()
        }
        val ladder = DictationLadder(
            engines = enginesProvider(),
            cloudTimeoutMs = cfg.cloudTimeoutMs,
            preferredCloud = preferredCloud,
            isPaused = isPaused,
            clock = clockMs,
        )

        return try {
            val sttStartMs = clockMs()
            val transcript = ladder.transcribe(
                audioPcm16kMono = audioPcm16kMono,
                language = sttLanguageHint,
                onPartial = { partial -> _uiState.update { it.copy(partial = partial) } },
            )
            val sttLatencyMs = (clockMs() - sttStartMs).coerceAtLeast(0L)
            recordAttempts(transcript.attempts)
            lastTierUsed = transcript.tier
            lastError = null

            val detectedLanguage = DictationLanguages.detectLanguageHintForLog(transcript.text)
            _uiState.update {
                it.copy(
                    partial = transcript.text,
                    rawText = transcript.text,
                    tierUsed = transcript.tier,
                )
            }
            onRawTranscript?.invoke(transcript.text)

            val cleanupStartMs = clockMs()
            val cleanupProvider = cfg.cleanupProviderEnum()
            val cleanupResult = cleanup.clean(
                raw = transcript.text,
                provider = cleanupProvider,
                dictionaryTerms = settings.dictionary.terms(),
                llmCall = cleanupLlmProvider(cleanupProvider),
            )
            val cleanupLatencyMs = (clockMs() - cleanupStartMs).coerceAtLeast(0L)
            val totalLatencyMs = (clockMs() - totalStartMs).coerceAtLeast(0L)
            val cleanupOutcome = when {
                cleanupProvider == CleanupProvider.Off -> "off"
                cleanupResult.fellBackToRaw -> "raw_fallback"
                cleanupResult.cleanupRan -> "cleaned"
                else -> "off"
            }
            val cleanupError = cleanupResult.rejectionReason
                ?.takeIf { cleanupResult.fellBackToRaw && cleanupResult.gateName == null }
                ?.let(::redactAttemptDetail)
            persistAttempt(
                record = DictationAttemptRecord(
                    timestampMs = wallClockMs(),
                    tier = transcript.tier.id,
                    detectedLanguage = detectedLanguage,
                    sttLatencyMs = sttLatencyMs,
                    cleanupLatencyMs = cleanupLatencyMs,
                    totalLatencyMs = totalLatencyMs,
                    cleanupOutcome = cleanupOutcome,
                    gateRejected = cleanupResult.gateName,
                    error = cleanupError,
                    transcriptPreview = if (cfg.storeHistory) cleanupResult.text else null,
                ),
                storeTranscript = cfg.storeHistory,
            )

            val changed = cleanupResult.text != transcript.text
            val next = DictationUiState(
                recording = false,
                level = 0f,
                partial = "",
                rawText = transcript.text,
                cleanedText = cleanupResult.text,
                canUndo = changed,
                error = null,
                tierUsed = transcript.tier,
            )
            _uiState.value = next
            next
        } catch (e: CancellationException) {
            throw e
        } catch (e: DictationException) {
            recordAttempts(e.attempts)
            val totalLatencyMs = (clockMs() - totalStartMs).coerceAtLeast(0L)
            val sttLatencyMs = e.attempts.sumOf { it.latencyMs }.takeIf { it > 0L } ?: totalLatencyMs
            val msg = e.message ?: DictationException.formatMessage(e.attempts)
            persistAttempt(
                record = DictationAttemptRecord(
                    timestampMs = wallClockMs(),
                    tier = e.attempts.lastOrNull()?.tier?.id ?: "none",
                    detectedLanguage = "unknown",
                    sttLatencyMs = sttLatencyMs,
                    cleanupLatencyMs = 0L,
                    totalLatencyMs = totalLatencyMs,
                    cleanupOutcome = "off",
                    gateRejected = null,
                    error = redactAttemptDetail(msg),
                    transcriptPreview = null,
                ),
                storeTranscript = false,
            )
            lastError = msg
            MikaLog.w(TAG, "Dictation failed: $msg")
            val failed = _uiState.value.copy(recording = false, level = 0f, error = msg)
            _uiState.value = failed
            failed
        } catch (e: Throwable) {
            val totalLatencyMs = (clockMs() - totalStartMs).coerceAtLeast(0L)
            val rawMsg = e.message ?: e::class.simpleName ?: "dictation_failed"
            val msg = redactAttemptDetail(rawMsg)
            recordAttempt("dictation", ok = false, detail = rawMsg)
            persistAttempt(
                record = DictationAttemptRecord(
                    timestampMs = wallClockMs(),
                    tier = "dictation",
                    detectedLanguage = "unknown",
                    sttLatencyMs = totalLatencyMs,
                    cleanupLatencyMs = 0L,
                    totalLatencyMs = totalLatencyMs,
                    cleanupOutcome = "off",
                    gateRejected = null,
                    error = msg,
                    transcriptPreview = null,
                ),
                storeTranscript = false,
            )
            lastError = msg
            MikaLog.w(TAG, "Dictation failed: $msg")
            val failed = _uiState.value.copy(recording = false, level = 0f, error = msg)
            _uiState.value = failed
            failed
        }
    }

    private fun persistAttempt(record: DictationAttemptRecord, storeTranscript: Boolean) {
        val store = attemptStore ?: return
        runCatching {
            store.record(record, storeTranscript = storeTranscript)
        }.onFailure { err ->
            MikaLog.w(TAG, "Failed to persist dictation attempt: ${err.message}")
        }
    }

    private fun recordAttempts(attempts: List<DictationAttempt>) {
        for (attempt in attempts) {
            val detail = when {
                attempt.ok -> ""
                attempt.timedOut -> "timeout"
                else -> attempt.error.orEmpty()
            }
            recordAttempt(attempt.tier.id, attempt.ok, detail)
        }
    }

    private fun recordAttempt(tier: String, ok: Boolean, detail: String) {
        val entry = DictationAttemptLog(
            tier = tier,
            ok = ok,
            detail = if (detail.isBlank()) "" else redactAttemptDetail(detail),
        )
        synchronized(attemptsLock) {
            while (recentAttempts.size >= MAX_RECENT_ATTEMPTS) {
                recentAttempts.removeFirst()
            }
            recentAttempts.addLast(entry)
        }
    }

    /** Reverts the last cleaned transcript back to the raw transcript. */
    fun undo(): DictationUiState {
        val cur = _uiState.value
        if (!cur.canUndo) return cur
        val reverted = cur.copy(cleanedText = cur.rawText, canUndo = false)
        _uiState.value = reverted
        return reverted
    }

    fun cancel() {
        _uiState.value = DictationUiState()
    }

    fun recordUserEdit(
        before: String,
        after: String,
        foregroundPackage: String? = null,
        isSensitiveApp: Boolean = false,
    ): String? {
        val learned = settings.dictionary.recordUserEdit(
            before = before,
            after = after,
            foregroundPackage = foregroundPackage,
            isSensitiveApp = isSensitiveApp,
            paused = isPaused(),
        )
        if (learned != null) {
            settings.persistDictionary()
        }
        return learned
    }

    fun healthSnapshot(): DictationHealthSnapshot {
        val cfg = settings.state.value
        val installed = localModels?.installedIds().orEmpty()
        val hasLocalGemma = localModels?.let { resolveLocalLlmFile(it) != null } ?: false
        val hasLocalStt = localModels?.let { store ->
            findLocalSherpaModel(store.folder()) != null || installed.any { id ->
                val isLlm = store.fileFor(id)?.name?.endsWith(".litertlm", ignoreCase = true) == true ||
                    id.contains("gemma", ignoreCase = true) ||
                    id.contains("qwen", ignoreCase = true)
                !isLlm
            }
        } ?: false
        val attemptsSnapshot = synchronized(attemptsLock) { recentAttempts.toList() }
        val persistedSnapshot = runCatching {
            attemptStore?.recent(DictationAttemptStore.DEFAULT_MAX_ENTRIES).orEmpty()
        }.getOrDefault(emptyList())
        return DictationHealthSnapshot(
            enabled = cfg.enabled,
            inputMode = cfg.inputMode,
            cloudProvider = cfg.cloudProvider,
            cleanupProvider = cfg.cleanupProvider,
            lightProviderMode = cfg.lightProviderMode.id,
            autoDetectLanguage = cfg.autoDetectLanguage,
            selectedLanguages = cfg.selectedLanguages,
            hasGroqKey = settings.hasGroqApiKey(),
            localSttInstalled = hasLocalStt,
            localGemmaInstalled = hasLocalGemma,
            paused = isPaused(),
            lastTierUsed = lastTierUsed?.id,
            lastError = lastError,
            recentAttempts = attemptsSnapshot,
            persistedAttempts = persistedSnapshot,
        )
    }

    companion object {
        private const val TAG = "DictationController"
        const val PAUSED_ERROR = "Mika is paused"
        const val DISABLED_ERROR = "Dictation is disabled"
        private const val GROQ_TRANSCRIPTION_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
        private const val GROQ_STT_MODEL = "whisper-large-v3-turbo"
        private const val GROQ_CLEANUP_MODEL = "llama-3.1-8b-instant"
        private const val MLKIT_GENAI_SPEECH_CLASS = "com.google.mlkit.genai.speechrecognition.SpeechRecognition"
        private const val SHERPA_ABI = "arm64-v8a"
        private const val MAX_RECENT_ATTEMPTS = 10
        private const val MAX_ATTEMPT_DETAIL_CHARS = 120
        private const val DEFAULT_VERTEX_AUDIO_MODEL = "gemini-2.5-flash"
        private const val DEFAULT_VERTEX_CLEANUP_MODEL = "gemini-2.5-flash-lite"
        private val EXCLUDED_VERTEX_AUDIO_MODEL_TOKENS = listOf(
            "duplex", "live", "tts", "embedding", "imagen", "veo", "decision", "audio-only", "gemini-3.8",
        )
        private val PREFERRED_VERTEX_AUDIO_MODELS = listOf(
            "gemini-2.5-flash",
            "gemini-2.0-flash",
            "gemini-2.5-pro",
        )
        private val EXCLUDED_VERTEX_CLEANUP_MODEL_TOKENS = listOf(
            "duplex", "live", "tts", "embedding", "imagen", "veo", "decision", "pro", "neon", "hydrogen",
        )
        private val PREFERRED_VERTEX_CLEANUP_MODELS = listOf(
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash-lite",
            "gemini-2.5-flash",
            "gemini-2.0-flash",
        )

        private val json = Json { ignoreUnknownKeys = true }
        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        private val localRecognizerLock = Any()
        private var cachedLocalRecognizer: CachedLocalRecognizer? = null

        @Volatile private var sharedInstance: DictationController? = null

        fun shared(context: Context): DictationController = sharedInstance ?: synchronized(this) {
            sharedInstance ?: create(context.applicationContext).also { sharedInstance = it }
        }

        internal fun redactAttemptDetail(detail: String): String =
            Redactor.text(detail).replace(Regex("\\s+"), " ").trim().takeWhole(MAX_ATTEMPT_DETAIL_CHARS)

        internal fun selectVertexAudioModel(models: List<ListedModel>?): String {
            val eligible = models.orEmpty()
                .map { it.id.trim() }
                .filter { id ->
                    id.isNotEmpty() && EXCLUDED_VERTEX_AUDIO_MODEL_TOKENS.none { token ->
                        id.contains(token, ignoreCase = true)
                    }
                }
            for (preferred in PREFERRED_VERTEX_AUDIO_MODELS) {
                eligible.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
            }
            eligible.firstOrNull { it.contains("flash", ignoreCase = true) }?.let { return it }
            return DEFAULT_VERTEX_AUDIO_MODEL
        }

        internal fun selectVertexFastCleanupModel(models: List<ListedModel>?): String {
            val eligible = models.orEmpty()
                .map { it.id.trim() }
                .filter { id ->
                    id.isNotEmpty() && EXCLUDED_VERTEX_CLEANUP_MODEL_TOKENS.none { token ->
                        id.contains(token, ignoreCase = true)
                    }
                }
            for (preferred in PREFERRED_VERTEX_CLEANUP_MODELS) {
                eligible.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
            }
            eligible.firstOrNull { it.contains("flash-lite", ignoreCase = true) }?.let { return it }
            eligible.firstOrNull { it.contains("flash", ignoreCase = true) }?.let { return it }
            return DEFAULT_VERTEX_CLEANUP_MODEL
        }

        fun create(context: Context): DictationController {
            val appCtx = context.applicationContext
            val settings = DictationSettings.get(appCtx)
            val localStore = LocalModelStore.get(appCtx)
            val attemptStore = DictationAttemptStore(File(File(appCtx.filesDir, "dictation"), "attempts-v1.json"))
            val app = appCtx as? MikaApp
            val providers = app?.providers

            return DictationController(
                settings = settings,
                isPaused = { MikaPause.get(appCtx).paused() },
                localModels = localStore,
                enginesProvider = { buildAndroidEngines(appCtx, settings, providers) },
                cleanupLlmProvider = { provider -> buildCleanupCaller(settings, providers, localStore, provider) },
                memorySeeder = {
                    val items = runCatching { MemoryRuntime.of(appCtx).store().items.value }.getOrDefault(emptyList())
                    if (items.isNotEmpty()) {
                        settings.dictionary.seedFromMemory(items)
                        settings.persistDictionary()
                    }
                },
                attemptStore = attemptStore,
                clockMs = { SystemClock.elapsedRealtime() },
            )
        }

        private fun buildAndroidEngines(
            context: Context,
            settings: DictationSettings,
            providers: ProviderStore?,
        ): Map<DictationTier, DictationEngine> = buildMap {
            if (isMlKitGenAiAvailable()) {
                put(DictationTier.MlKitGenAi, mlKitGenAiEngine(context))
            }
            if (providers != null && findVertexProvider(providers) != null) {
                put(DictationTier.CloudVertex, vertexSttEngine(providers))
            }
            if (settings.hasGroqApiKey()) {
                put(DictationTier.CloudGroq, groqSttEngine(settings))
            }
            put(DictationTier.LocalOnDevice, localOnDeviceEngine(context))
            put(DictationTier.AndroidRecognizer, androidRecognizerEngine(context))
        }

        private fun isMlKitGenAiAvailable(): Boolean = runCatching {
            Class.forName(MLKIT_GENAI_SPEECH_CLASS)
            true
        }.getOrDefault(false)

        private fun mlKitGenAiEngine(context: Context): DictationEngine = DictationEngine { _, _, _ ->
            // Reflective bridge: only reached if ML Kit GenAI SpeechRecognition is present on device.
            val clazz = Class.forName(MLKIT_GENAI_SPEECH_CLASS)
            val getClient = clazz.methods.firstOrNull { it.name == "getClient" }
                ?: throw IllegalStateException("mlkit_genai_unavailable")
            runCatching { getClient.invoke(null, context) }
                .getOrElse { throw IllegalStateException("mlkit_genai_unavailable", it) }
            throw IllegalStateException("mlkit_genai_session_unimplemented")
        }

        private fun findVertexProvider(store: ProviderStore): Provider? =
            store.providers.value.firstOrNull { p ->
                p.kind == ProviderConfig.Kind.Vertex && store.hasKey(p.id) && p.projectId.isNotBlank()
            }

        private fun vertexSttEngine(store: ProviderStore): DictationEngine = DictationEngine { pcm, _, _ ->
            withContext(Dispatchers.IO) {
                val provider = findVertexProvider(store)
                    ?: throw IllegalStateException("vertex_not_configured")
                val tokenProvider = store.vertexTokenProviderFor(provider.id)
                val accessToken = tokenProvider.get(fresh = false)
                val model = selectVertexAudioModel(provider.models)
                val location = VertexEndpoints.normalizeLocation(provider.location)
                val url = VertexEndpoints.generateContentUrl(
                    projectId = provider.projectId,
                    location = location,
                    model = model,
                )
                val wavBytes = encodePcm16kMonoWav(pcm)
                val audioB64 = Base64.getEncoder().encodeToString(wavBytes)
                val prompt = "Transcribe this audio verbatim in the spoken language(s). Output only the spoken text."
                val payload = buildJsonObject {
                    put("contents", buildJsonArray {
                        add(buildJsonObject {
                            put("role", "user")
                            put("parts", buildJsonArray {
                                add(buildJsonObject { put("text", prompt) })
                                add(buildJsonObject {
                                    put("inlineData", buildJsonObject {
                                        put("mimeType", "audio/wav")
                                        put("data", audioB64)
                                    })
                                })
                            })
                        })
                    })
                }.toString()

                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $accessToken")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Vertex STT HTTP ${resp.code}")
                    }
                    val root = json.parseToJsonElement(bodyStr).jsonObject
                    val candidates = root["candidates"]?.jsonArray.orEmpty()
                    val firstParts = candidates.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject
                        ?.get("parts")?.jsonArray.orEmpty()
                    firstParts.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }.joinToString("").trim()
                }
            }
        }

        private fun groqSttEngine(settings: DictationSettings): DictationEngine = DictationEngine { pcm, language, _ ->
            withContext(Dispatchers.IO) {
                val apiKey = settings.groqApiKey()
                if (apiKey.isBlank()) throw IllegalStateException("groq_api_key_missing")
                val wavBytes = encodePcm16kMonoWav(pcm)
                val multipart = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        "dictation.wav",
                        wavBytes.toRequestBody("audio/wav".toMediaType()),
                    )
                    .addFormDataPart("model", GROQ_STT_MODEL)
                    .addFormDataPart("response_format", "json")
                    .apply {
                        if (!language.isNullOrBlank()) {
                            addFormDataPart("language", language.substringBefore('-').lowercase(Locale.ROOT))
                        }
                    }
                    .build()

                val request = Request.Builder()
                    .url(GROQ_TRANSCRIPTION_URL)
                    .header("Authorization", "Bearer $apiKey")
                    .post(multipart)
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("Groq STT HTTP ${resp.code}")
                    }
                    json.parseToJsonElement(bodyStr).jsonObject["text"]?.jsonPrimitive?.content.orEmpty().trim()
                }
            }
        }

        private enum class LocalSherpaFamily {
            Whisper,
            NemoTransducer,
            Dolphin,
            SenseVoice,
        }

        private data class LocalSherpaModel(
            val dir: File,
            val family: LocalSherpaFamily,
            val modelConfig: OfflineModelConfig,
        )

        private class CachedLocalRecognizer(
            val key: String,
            val family: LocalSherpaFamily,
            val recognizer: OfflineRecognizer,
            var config: OfflineRecognizerConfig,
            var senseVoiceLanguage: String = "",
        )

        @Volatile private var cachedTinyAsr: com.wangzan101.mika.voice.ondevice.TinyAsrEngine? = null

        private fun tinyAsrFor(folder: File): com.wangzan101.mika.voice.ondevice.TinyAsrEngine =
            cachedTinyAsr ?: synchronized(this) {
                cachedTinyAsr ?: com.wangzan101.mika.voice.ondevice.TinyAsrEngine(folder).also { cachedTinyAsr = it }
            }

        private fun localOnDeviceEngine(context: Context): DictationEngine = DictationEngine { pcm, language, _ ->
            var localFailure: String? = null
            val modelsFolder = LocalModelStore.get(context).folder()
            val tinyAsr = runCatching { tinyAsrFor(modelsFolder) }.getOrNull()
            if (tinyAsr != null && tinyAsr.isAvailable && tinyAsr.hasInstalledModels()) {
                try {
                    return@DictationEngine tinyAsr.transcribe(pcm, language)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    localFailure = e.message ?: e::class.simpleName ?: "tinyasr_failed"
                }
            }
            val localModel = runCatching {
                findLocalSherpaModel(modelsFolder)
            }.getOrNull()
            if (localModel != null) {
                try {
                    return@DictationEngine transcribeWithLocalSherpa(localModel, pcm, language)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    localFailure = e.message ?: e::class.simpleName ?: "local_sherpa_failed"
                }
            }

            val env = VoiceModelEnvironment.get(context)
            val packStore = env.voicePacks
                ?: throw IllegalStateException(localFailure ?: "local_stt_store_unavailable")
            val catalog = env.voicePackCatalog?.invoke()
                ?: throw IllegalStateException(localFailure ?: "local_stt_catalog_unavailable")
            val pack = catalog.packs.firstNotNullOfOrNull { packStore.installedAny(it) }
                ?: throw IllegalStateException(localFailure ?: "local_stt_pack_not_installed")
            val engine = OnDeviceEngines.shared.engine(pack)
            engine.transcribe(pcm, language)
        }

        private suspend fun transcribeWithLocalSherpa(
            model: LocalSherpaModel,
            pcm: ShortArray,
            language: String?,
        ): String = withContext(Dispatchers.Default) {
            if (SHERPA_ABI !in Build.SUPPORTED_ABIS) {
                throw IllegalStateException("sherpa_onnx_requires_$SHERPA_ABI")
            }
            val langCode = language?.substringBefore('-')?.trim().orEmpty()
            val floatSamples = FloatArray(pcm.size) { pcm[it] / 32768f }
            synchronized(localRecognizerLock) {
                val key = "${model.dir.canonicalPath}:${model.family.name}"
                val active = cachedLocalRecognizer?.takeIf { it.key == key } ?: run {
                    runCatching { cachedLocalRecognizer?.recognizer?.release() }
                    val recConfig = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = Wav.RATE, featureDim = 80),
                        modelConfig = model.modelConfig,
                    )
                    CachedLocalRecognizer(
                        key = key,
                        family = model.family,
                        recognizer = OfflineRecognizer(assetManager = null, config = recConfig),
                        config = recConfig,
                    ).also { cachedLocalRecognizer = it }
                }
                if (active.family == LocalSherpaFamily.SenseVoice && langCode != active.senseVoiceLanguage) {
                    val updated = active.config.copy(
                        modelConfig = active.config.modelConfig.copy(
                            senseVoice = active.config.modelConfig.senseVoice.copy(language = langCode),
                        ),
                    )
                    active.recognizer.setConfig(updated)
                    active.config = updated
                    active.senseVoiceLanguage = langCode
                }
                val stream = active.recognizer.createStream()
                try {
                    if (active.family == LocalSherpaFamily.Whisper) {
                        if (langCode.isNotEmpty()) {
                            stream.setOption("language", langCode)
                        }
                        stream.setOption("max_tokens_per_second", "25")
                    }
                    stream.acceptWaveform(floatSamples, Wav.RATE)
                    active.recognizer.decode(stream)
                    active.recognizer.getResult(stream).text.trim()
                } finally {
                    stream.release()
                }
            }
        }

        private fun findLocalSherpaModel(rootDir: File): LocalSherpaModel? {
            if (!rootDir.isDirectory) return null
            val dirs = ArrayDeque<Pair<File, Int>>()
            dirs.addLast(rootDir to 0)
            while (dirs.isNotEmpty()) {
                val (dir, depth) = dirs.removeFirst()
                val children = dir.listFiles().orEmpty()
                val files = children.filter { f ->
                    f.isFile && !f.name.endsWith(".part", ignoreCase = true) && !f.name.endsWith(".tmp", ignoreCase = true)
                }
                buildLocalSherpaModel(dir, files)?.let { return it }
                if (depth < 3) {
                    children.filter { it.isDirectory && !it.name.startsWith(".") && !it.name.endsWith(".extracting") }
                        .sortedBy { it.name }
                        .forEach { dirs.addLast(it to (depth + 1)) }
                }
            }
            return null
        }

        private fun buildLocalSherpaModel(dir: File, files: List<File>): LocalSherpaModel? {
            val tokens = files.firstOrNull { it.name.endsWith("tokens.txt", ignoreCase = true) } ?: return null
            val onnxFiles = files.filter { it.name.endsWith(".onnx", ignoreCase = true) }
            if (onnxFiles.isEmpty()) return null
            fun pickOnnx(predicate: (String) -> Boolean): File? {
                val matched = onnxFiles.filter { predicate(it.name.lowercase(Locale.ROOT)) }
                return matched.firstOrNull { it.name.endsWith(".int8.onnx", ignoreCase = true) }
                    ?: matched.firstOrNull()
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val encoder = pickOnnx { "encoder" in it }
            val decoder = pickOnnx { "decoder" in it }
            val joiner = pickOnnx { "joiner" in it }
            if (encoder != null && decoder != null && joiner != null) {
                return LocalSherpaModel(
                    dir = dir,
                    family = LocalSherpaFamily.NemoTransducer,
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = encoder.path,
                            decoder = decoder.path,
                            joiner = joiner.path,
                        ),
                        tokens = tokens.path,
                        numThreads = threads,
                        modelType = "nemo_transducer",
                    ),
                )
            }
            if (encoder != null && decoder != null) {
                return LocalSherpaModel(
                    dir = dir,
                    family = LocalSherpaFamily.Whisper,
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = encoder.path,
                            decoder = decoder.path,
                            language = "",
                            task = "transcribe",
                        ),
                        tokens = tokens.path,
                        numThreads = threads,
                    ),
                )
            }
            val singleModel = pickOnnx { it.startsWith("model") } ?: return null
            val hint = "${dir.parentFile?.name.orEmpty()} ${dir.name} ${singleModel.name}".lowercase(Locale.ROOT)
            return when {
                "dolphin" in hint -> LocalSherpaModel(
                    dir = dir,
                    family = LocalSherpaFamily.Dolphin,
                    modelConfig = OfflineModelConfig(
                        dolphin = OfflineDolphinModelConfig(model = singleModel.path),
                        tokens = tokens.path,
                        numThreads = threads,
                    ),
                )
                "sense" in hint -> LocalSherpaModel(
                    dir = dir,
                    family = LocalSherpaFamily.SenseVoice,
                    modelConfig = OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(model = singleModel.path, language = ""),
                        tokens = tokens.path,
                        numThreads = threads,
                    ),
                )
                else -> null
            }
        }

        private fun androidRecognizerEngine(context: Context): DictationEngine = DictationEngine { _, language, onPartial ->
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                throw IllegalStateException("android_recognizer_unavailable")
            }
            suspendCancellableCoroutine { cont ->
                val mainHandler = Handler(Looper.getMainLooper())
                mainHandler.post {
                    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                    cont.invokeOnCancellation {
                        mainHandler.post {
                            runCatching { recognizer.cancel() }
                            runCatching { recognizer.destroy() }
                        }
                    }
                    recognizer.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) = Unit
                        override fun onBeginningOfSpeech() = Unit
                        override fun onRmsChanged(rmsdB: Float) = Unit
                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() = Unit
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        override fun onPartialResults(partialResults: Bundle?) {
                            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull().orEmpty()
                            if (partial.isNotBlank()) onPartial(partial)
                        }
                        override fun onResults(results: Bundle?) {
                            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull().orEmpty()
                            runCatching { recognizer.destroy() }
                            if (cont.isActive) cont.resume(text)
                        }
                        override fun onError(error: Int) {
                            runCatching { recognizer.destroy() }
                            if (cont.isActive) {
                                cont.resumeWithException(IllegalStateException("android_recognizer_error_$error"))
                            }
                        }
                    })
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        if (!language.isNullOrBlank()) {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                        }
                    }
                    recognizer.startListening(intent)
                }
            }
        }

        private fun buildCleanupCaller(
            settings: DictationSettings,
            providers: ProviderStore?,
            localModels: LocalModelStore,
            provider: CleanupProvider,
        ): (suspend (String, String) -> String)? = when (provider) {
            CleanupProvider.Off -> null
            CleanupProvider.Groq -> {
                if (!settings.hasGroqApiKey()) null
                else { system, user -> callGroqChatCleanup(settings.groqApiKey(), system, user) }
            }
            CleanupProvider.LocalGemma -> {
                val localGemmaModel = resolveLocalGemmaModel(localModels)
                val cloudLight = providers?.modelFor(ModelRole.Light)
                val router = LocalLightRouter(
                    mode = { settings.lightProviderMode },
                    localModel = { localGemmaModel },
                    cloudModel = { cloudLight },
                )
                val cleanupFn: suspend (String, String) -> String = { system, user ->
                    val reply = router.askSmallTask(
                        kind = SmallTaskKind.DictationCleanup,
                        system = system,
                        messages = listOf(Message(Role.User, listOf(Part.Text(user)), Author.User)),
                    )
                    reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
                }
                cleanupFn
            }
            CleanupProvider.Vertex -> {
                if (providers != null && findVertexProvider(providers) != null) {
                    { system, user -> callVertexFastCleanup(providers, system, user) }
                } else {
                    val light = providers?.modelFor(ModelRole.Light)
                    if (light == null) null
                    else { system, user ->
                        val reply = light.complete(
                            system = system,
                            messages = listOf(Message(Role.User, listOf(Part.Text(user)), Author.User)),
                            tools = emptyList(),
                        )
                        reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.trim()
                    }
                }
            }
        }

        private suspend fun callVertexFastCleanup(
            store: ProviderStore,
            system: String,
            user: String,
        ): String = withContext(Dispatchers.IO) {
            val provider = findVertexProvider(store)
                ?: throw IllegalStateException("vertex_not_configured")
            val accessToken = store.vertexTokenProviderFor(provider.id).get(fresh = false)
            val model = selectVertexFastCleanupModel(provider.models)
            val location = VertexEndpoints.normalizeLocation(provider.location)
            val url = VertexEndpoints.generateContentUrl(
                projectId = provider.projectId,
                location = location,
                model = model,
            )
            val payload = buildJsonObject {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", system) })
                    })
                })
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", user) })
                        })
                    })
                })
                put("generationConfig", buildJsonObject {
                    put("temperature", 0.1)
                    put("maxOutputTokens", 512)
                    put("thinkingConfig", buildJsonObject {
                        put("thinkingBudget", 0)
                    })
                })
            }.toString()

            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            httpClient.newCall(request).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Vertex cleanup HTTP ${resp.code}")
                }
                val root = json.parseToJsonElement(bodyStr).jsonObject
                val candidates = root["candidates"]?.jsonArray.orEmpty()
                val firstParts = candidates.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject
                    ?.get("parts")?.jsonArray.orEmpty()
                firstParts.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }.joinToString("").trim()
            }
        }

        internal fun resolveLocalLlmFile(store: LocalModelStore): File? {
            val candidates = listOf("gemma-4-e2b-it", "qwen3-0.6b-int4", "gemma-3-1b-it-int4", "gemma-3n-e2b-it-int4")
            return candidates.firstNotNullOfOrNull { id ->
                store.fileFor(id)?.takeIf { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
            } ?: store.installedIds().firstNotNullOfOrNull { id ->
                store.fileFor(id)?.takeIf { it.isFile && it.name.endsWith(".litertlm", ignoreCase = true) }
            } ?: store.folder().takeIf { it.isDirectory }
                ?.listFiles { f -> f.isFile && f.name.endsWith(".litertlm", ignoreCase = true) }
                ?.firstOrNull()
        }

        private fun resolveLocalGemmaModel(store: LocalModelStore): ChatModel? {
            val file: File = resolveLocalLlmFile(store) ?: return null
            return LiteRtLmChatModel(file)
        }

        private suspend fun callGroqChatCleanup(apiKey: String, system: String, user: String): String =
            withContext(Dispatchers.IO) {
                val payload = buildJsonObject {
                    put("model", GROQ_CLEANUP_MODEL)
                    put("temperature", 0.0)
                    put("messages", buildJsonArray {
                        add(buildJsonObject {
                            put("role", "system")
                            put("content", system)
                        })
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", user)
                        })
                    })
                }.toString()
                val req = Request.Builder()
                    .url(GROQ_CHAT_URL)
                    .header("Authorization", "Bearer $apiKey")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) throw IllegalStateException("Groq cleanup HTTP ${resp.code}")
                    val root = json.parseToJsonElement(bodyStr).jsonObject
                    root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("message")?.jsonObject
                        ?.get("content")?.jsonPrimitive?.content.orEmpty().trim()
                }
            }

        /** Encodes 16 kHz mono 16-bit PCM into a standard RIFF/WAV byte array. */
        internal fun encodePcm16kMonoWav(pcm: ShortArray): ByteArray {
            val dataBytes = pcm.size * 2
            val out = ByteArrayOutputStream(44 + dataBytes)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(36 + dataBytes)
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16) // PCM fmt chunk size
            header.putShort(1) // PCM format
            header.putShort(1) // mono
            header.putInt(16_000) // sample rate
            header.putInt(16_000 * 2) // byte rate
            header.putShort(2) // block align
            header.putShort(16) // bits per sample
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataBytes)
            out.write(header.array())
            val pcmBuf = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (sample in pcm) pcmBuf.putShort(sample)
            out.write(pcmBuf.array())
            return out.toByteArray()
        }
    }
}
