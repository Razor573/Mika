package com.wangzan101.mika.voice.dictation

// Dictation pipeline design inspired by Tokalot (MIT License).

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.core.dictation.CleanupLevel
import com.wangzan101.mika.core.dictation.CleanupProvider
import com.wangzan101.mika.core.dictation.DictationCleanup
import com.wangzan101.mika.core.dictation.DictationEngine
import com.wangzan101.mika.core.dictation.DictationLadder
import com.wangzan101.mika.core.dictation.DictationSafetyGates
import com.wangzan101.mika.core.dictation.DictationTier
import com.wangzan101.mika.core.model.local.LocalLightRouter
import com.wangzan101.mika.core.model.local.SmallTaskKind
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.oauth.VertexEndpoints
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
import java.util.Base64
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

/** Read-only diagnostic snapshot of dictation & local-model readiness for `diag_health`. */
data class DictationHealthSnapshot(
    val enabled: Boolean,
    val inputMode: String,
    val cloudProvider: String,
    val cleanupProvider: String,
    val cleanupLevel: String,
    val lightProviderMode: String,
    val hasGroqKey: Boolean,
    val localSttInstalled: Boolean,
    val localGemmaInstalled: Boolean,
    val paused: Boolean,
    val lastTierUsed: String? = null,
    val lastError: String? = null,
)

class DictationController(
    private val settings: DictationSettings,
    private val isPaused: () -> Boolean,
    private val localModels: LocalModelStore? = null,
    private val enginesProvider: () -> Map<DictationTier, DictationEngine> = { emptyMap() },
    private val cleanupLlmProvider: (CleanupProvider) -> (suspend (String, String) -> String)? = { null },
    private val memorySeeder: () -> Unit = {},
) {
    private val cleanup = DictationCleanup(DictationSafetyGates())
    private val _uiState = MutableStateFlow(DictationUiState())
    val uiState: StateFlow<DictationUiState> = _uiState.asStateFlow()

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
    ): DictationUiState {
        if (isPaused()) {
            lastError = PAUSED_ERROR
            val pausedState = DictationUiState(recording = false, error = PAUSED_ERROR)
            _uiState.value = pausedState
            return pausedState
        }

        val cfg = settings.state.value
        val preferredCloud = if (cfg.cloudProvider == DictationConfig.CLOUD_GROQ) {
            DictationTier.CloudGroq
        } else {
            DictationTier.CloudVertex
        }
        val ladder = DictationLadder(
            engines = enginesProvider(),
            cloudTimeoutMs = cfg.cloudTimeoutMs,
            preferredCloud = preferredCloud,
            isPaused = isPaused,
        )

        return try {
            val transcript = ladder.transcribe(
                audioPcm16kMono = audioPcm16kMono,
                language = language ?: cfg.languages.split(',').firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
                onPartial = { partial -> _uiState.update { it.copy(partial = partial) } },
            )
            lastTierUsed = transcript.tier
            lastError = null

            val cleanupProvider = cfg.cleanupProviderEnum()
            val cleanupLevel = cfg.cleanupLevelEnum()
            val cleanupResult = cleanup.clean(
                raw = transcript.text,
                level = cleanupLevel,
                provider = cleanupProvider,
                language = transcript.language,
                dictionaryTerms = settings.dictionary.terms(),
                llmCall = cleanupLlmProvider(cleanupProvider),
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
        } catch (e: Throwable) {
            val msg = e.message ?: e::class.simpleName ?: "dictation_failed"
            lastError = msg
            MikaLog.w(TAG, "Dictation failed: $msg")
            val failed = _uiState.value.copy(recording = false, level = 0f, error = msg)
            _uiState.value = failed
            failed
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
        val hasLocalGemma = installed.any { it.contains("gemma", ignoreCase = true) }
        val hasLocalStt = installed.any { !it.contains("gemma", ignoreCase = true) }
        return DictationHealthSnapshot(
            enabled = cfg.enabled,
            inputMode = cfg.inputMode,
            cloudProvider = cfg.cloudProvider,
            cleanupProvider = cfg.cleanupProvider,
            cleanupLevel = cfg.cleanupLevel,
            lightProviderMode = cfg.lightProviderMode.id,
            hasGroqKey = settings.hasGroqApiKey(),
            localSttInstalled = hasLocalStt,
            localGemmaInstalled = hasLocalGemma,
            paused = isPaused(),
            lastTierUsed = lastTierUsed?.id,
            lastError = lastError,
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

        private val json = Json { ignoreUnknownKeys = true }
        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        fun create(context: Context): DictationController {
            val appCtx = context.applicationContext
            val settings = DictationSettings.get(appCtx)
            val localStore = LocalModelStore.get(appCtx)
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

        private fun vertexSttEngine(store: ProviderStore): DictationEngine = DictationEngine { pcm, language, _ ->
            withContext(Dispatchers.IO) {
                val provider = findVertexProvider(store)
                    ?: throw IllegalStateException("vertex_not_configured")
                val tokenProvider = store.vertexTokenProviderFor(provider.id)
                val accessToken = tokenProvider.get(fresh = false)
                val model = provider.models?.firstOrNull { it.id.contains("flash", ignoreCase = true) }?.id
                    ?: provider.models?.firstOrNull()?.id
                    ?: "gemini-2.5-flash"
                val location = VertexEndpoints.normalizeLocation(provider.location)
                val url = VertexEndpoints.generateContentUrl(
                    projectId = provider.projectId,
                    location = location,
                    model = model,
                )
                val wavBytes = encodePcm16kMonoWav(pcm)
                val audioB64 = Base64.getEncoder().encodeToString(wavBytes)
                val prompt = buildString {
                    append("Transcribe this audio verbatim. Output only the spoken text.")
                    if (!language.isNullOrBlank()) append(" Language hint: ").append(language).append(".")
                }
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
                            addFormDataPart("language", language.substringBefore('-').lowercase())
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

        private fun localOnDeviceEngine(context: Context): DictationEngine = DictationEngine { pcm, language, _ ->
            val env = VoiceModelEnvironment.get(context)
            val packStore = env.voicePacks
                ?: throw IllegalStateException("local_stt_store_unavailable")
            val catalog = env.voicePackCatalog?.invoke()
                ?: throw IllegalStateException("local_stt_catalog_unavailable")
            val pack = catalog.packs.firstNotNullOfOrNull { packStore.installedAny(it) }
                ?: throw IllegalStateException("local_stt_pack_not_installed")
            val engine = OnDeviceEngines.shared.engine(pack)
            engine.transcribe(pcm, language)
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

        private fun resolveLocalGemmaModel(store: LocalModelStore): ChatModel? {
            val candidates = listOf("gemma-3-1b-it-int4", "gemma-3n-e2b-it-int4")
            val file: File = candidates.firstNotNullOfOrNull { store.fileFor(it) }
                ?: store.installedIds()
                    .firstOrNull { it.contains("gemma", ignoreCase = true) }
                    ?.let { store.fileFor(it) }
                ?: return null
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
