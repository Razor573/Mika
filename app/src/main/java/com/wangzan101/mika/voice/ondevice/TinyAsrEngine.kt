package com.wangzan101.mika.voice.ondevice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Locale

/**
 * High-level Kotlin wrapper over [TinyAsrNative] for offline dictation.
 *
 * TinyASR models are language-group INT4 Zipformer `.tzf` files (about 30 to 38 MB each, ~120 MB RAM).
 * Recognition requires a single language code per call: when `tinylid.bin` is installed alongside
 * `.tzf` models, [transcribe] detects the spoken language among the installed models first.
 */
class TinyAsrEngine(
    private val modelsDir: File,
    private val native: Backend = JniBackend,
    private val threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
    private val beam: Int = 4,
) {
    interface Backend {
        val isAvailable: Boolean
        fun loadModel(asrPath: String, vadPath: String, threads: Int): Long
        fun modelLanguages(handle: Long): List<String>
        fun transcribeFile(handle: Long, pcm: FloatArray, lang: String, beam: Int): String
        fun freeModel(handle: Long)
        fun loadLid(lidPath: String, threads: Int): Long
        fun detectLanguage(lidHandle: Long, pcm: FloatArray, candidates: String): String
        fun freeLid(lidHandle: Long)
    }

    private object JniBackend : Backend {
        override val isAvailable: Boolean get() = TinyAsrNative.isAvailable
        override fun loadModel(asrPath: String, vadPath: String, threads: Int): Long =
            TinyAsrNative.nativeLoadModel(asrPath, vadPath, threads)
        override fun modelLanguages(handle: Long): List<String> =
            TinyAsrNative.nativeModelLanguages(handle).toList()
        override fun transcribeFile(handle: Long, pcm: FloatArray, lang: String, beam: Int): String =
            TinyAsrNative.nativeTranscribeFile(handle, pcm, lang, beam)
        override fun freeModel(handle: Long) = TinyAsrNative.nativeFreeModel(handle)
        override fun loadLid(lidPath: String, threads: Int): Long =
            TinyAsrNative.nativeLoadLid(lidPath, threads)
        override fun detectLanguage(lidHandle: Long, pcm: FloatArray, candidates: String): String =
            TinyAsrNative.nativeDetectLanguage(lidHandle, pcm, candidates)
        override fun freeLid(lidHandle: Long) = TinyAsrNative.nativeFreeLid(lidHandle)
    }

    private data class LoadedModel(
        val file: File,
        val handle: Long,
        val languages: List<String>,
    )

    private val lock = Any()
    private val loaded = LinkedHashMap<String, LoadedModel>()
    private var lidHandle: Long = 0L
    private var lidPathLoaded: String? = null

    val isAvailable: Boolean get() = native.isAvailable

    fun hasInstalledModels(): Boolean = findVadFile() != null && findTzfFiles().isNotEmpty()

    /**
     * Transcribes 16 kHz mono PCM16 audio using installed TinyASR `.tzf` models.
     * Throws [IllegalStateException] when native library, VAD, or models are absent so the
     * dictation ladder falls through cleanly to sherpa-onnx or Android SpeechRecognizer.
     */
    fun transcribe(pcm16kMono: ShortArray, languageHint: String? = null): String {
        if (!native.isAvailable) throw IllegalStateException("tinyasr_native_unavailable")
        val vad = findVadFile() ?: throw IllegalStateException("tinyasr_vad_missing")
        val tzfFiles = findTzfFiles()
        if (tzfFiles.isEmpty()) throw IllegalStateException("tinyasr_models_missing")

        val floatPcm = ShortArrayToFloat(pcm16kMono)
        synchronized(lock) {
            val models = tzfFiles.mapNotNull { file -> ensureLoaded(file, vad) }
            if (models.isEmpty()) throw IllegalStateException("tinyasr_load_failed")

            val allLangs = models.flatMap { it.languages }.distinct()
            val normalizedHint = languageHint?.trim()?.lowercase(Locale.ROOT)
                ?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotEmpty() }

            val chosenLang = when {
                normalizedHint != null && allLangs.any { it.equals(normalizedHint, ignoreCase = true) } -> {
                    allLangs.first { it.equals(normalizedHint, ignoreCase = true) }
                }
                allLangs.size == 1 -> allLangs.first()
                else -> detectLanguage(floatPcm, allLangs) ?: allLangs.first()
            }

            val model = models.firstOrNull { m ->
                m.languages.any { it.equals(chosenLang, ignoreCase = true) }
            } ?: models.first()

            val rawJson = native.transcribeFile(model.handle, floatPcm, chosenLang, beam)
            return parseTranscriptJson(rawJson)
        }
    }

    fun close() {
        synchronized(lock) {
            loaded.values.forEach { native.freeModel(it.handle) }
            loaded.clear()
            if (lidHandle != 0L) {
                native.freeLid(lidHandle)
                lidHandle = 0L
                lidPathLoaded = null
            }
        }
    }

    private fun ensureLoaded(tzfFile: File, vadFile: File): LoadedModel? {
        val key = tzfFile.absolutePath
        loaded[key]?.let { return it }
        val handle = native.loadModel(tzfFile.absolutePath, vadFile.absolutePath, threads)
        if (handle == 0L) return null
        val langs = native.modelLanguages(handle).filter { it.isNotBlank() }
        val entry = LoadedModel(tzfFile, handle, langs)
        loaded[key] = entry
        return entry
    }

    private fun detectLanguage(pcm: FloatArray, candidates: List<String>): String? {
        val lidFile = findLidFile() ?: return null
        if (lidHandle == 0L || lidPathLoaded != lidFile.absolutePath) {
            if (lidHandle != 0L) native.freeLid(lidHandle)
            lidHandle = native.loadLid(lidFile.absolutePath, threads)
            lidPathLoaded = if (lidHandle != 0L) lidFile.absolutePath else null
        }
        if (lidHandle == 0L) return null
        val detected = native.detectLanguage(lidHandle, pcm, candidates.joinToString(",")).trim()
        return detected.takeIf { it.isNotEmpty() }
    }

    private fun findVadFile(): File? =
        walkRegularFiles().firstOrNull { it.name.equals("silero_vad.onnx", ignoreCase = true) }

    private fun findLidFile(): File? =
        walkRegularFiles().firstOrNull { it.name.equals("tinylid.bin", ignoreCase = true) }

    private fun findTzfFiles(): List<File> =
        walkRegularFiles()
            .filter { it.name.lowercase(Locale.ROOT).endsWith(".tzf") }
            .sortedBy { it.name }

    private fun walkRegularFiles(): List<File> {
        if (!modelsDir.isDirectory) return emptyList()
        val out = mutableListOf<File>()
        modelsDir.listFiles().orEmpty().forEach { child ->
            if (child.isFile) {
                out += child
            } else if (child.isDirectory && !child.name.endsWith(".extracting")) {
                child.listFiles().orEmpty().filterTo(out) { it.isFile }
            }
        }
        return out
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        internal fun ShortArrayToFloat(pcm: ShortArray): FloatArray =
            FloatArray(pcm.size) { i -> (pcm[i] / 32768.0f).coerceIn(-1.0f, 1.0f) }

        /**
         * Joins the nested JSON word arrays returned by `tinyasr_file_next` into clean text.
         * Format: `[ [ {"text":"Hello,","start":0.1,"end":0.4}, {"text":"world.","start":0.5,"end":0.8} ] ]`
         */
        internal fun parseTranscriptJson(rawJson: String): String {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return ""
            val root = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() as? JsonArray ?: return ""
            val tokens = mutableListOf<String>()
            fun collect(arr: JsonArray) {
                for (el in arr) {
                    if (el is JsonArray) {
                        collect(el)
                    } else {
                        val text = runCatching { el.jsonObject["text"]?.jsonPrimitive?.content }.getOrNull()
                        if (!text.isNullOrEmpty()) tokens += text
                    }
                }
            }
            collect(root)
            val sb = StringBuilder()
            for (tok in tokens) {
                if (tok == "\n" || tok == "\n\n") {
                    sb.append(tok)
                    continue
                }
                if (sb.isNotEmpty() && !sb.endsWith("\n") && !sb.endsWith(" ")) {
                    sb.append(' ')
                }
                sb.append(tok)
            }
            return sb.toString().trim()
        }
    }
}
