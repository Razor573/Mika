package com.wangzan101.mika.core.model.local

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class LocalModelRole(val id: String) {
    Stt("stt"),
    Llm("llm");

    companion object {
        fun fromId(id: String): LocalModelRole =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
                ?: throw IllegalArgumentException("Unknown LocalModelRole: $id")
    }
}

enum class DeviceSuitability(val id: String, val label: String) {
    WeakPhoneFriendly("weak_phone", "Weak-phone friendly"),
    MidRange("mid_range", "Mid-range"),
    Flagship("flagship", "Flagship");

    companion object {
        fun fromId(id: String): DeviceSuitability =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
                ?: throw IllegalArgumentException("Unknown DeviceSuitability: $id")
    }
}

data class LocalModelEntry(
    val id: String,
    val name: String,
    val family: String,
    val role: LocalModelRole,
    val format: String,
    val sizeMb: Int,
    val ramGb: Double,
    val languages: List<String>,
    val suitability: DeviceSuitability,
    val downloadUrl: String,
    val sha256: String,
    val license: String,
    val summary: String,
    val recommendedForWeakPhones: Boolean = suitability == DeviceSuitability.WeakPhoneFriendly,
)

object LocalModelCatalog {
    private val jsonParser = Json { ignoreUnknownKeys = true }

    fun parse(json: String): List<LocalModelEntry> {
        val root = jsonParser.parseToJsonElement(json)
        val array: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> root["models"]?.jsonArray
                ?: throw IllegalArgumentException("Expected 'models' array in catalog JSON")
            else -> throw IllegalArgumentException("Catalog JSON must be an array or an object with 'models'")
        }
        return array.map { element -> parseEntry(element.jsonObject) }
    }

    private fun parseEntry(obj: JsonObject): LocalModelEntry {
        val suitability = DeviceSuitability.fromId(obj.requireString("suitability"))
        val recommended = obj["recommendedForWeakPhones"]?.jsonPrimitive?.booleanOrNull
            ?: obj["recommended_for_weak_phones"]?.jsonPrimitive?.booleanOrNull
            ?: (suitability == DeviceSuitability.WeakPhoneFriendly)
        val langs = obj["languages"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
        return LocalModelEntry(
            id = obj.requireString("id"),
            name = obj.requireString("name"),
            family = obj.requireString("family"),
            role = LocalModelRole.fromId(obj.requireString("role")),
            format = obj.requireString("format"),
            sizeMb = obj.requireInt("sizeMb", "size_mb"),
            ramGb = obj.requireDouble("ramGb", "ram_gb"),
            languages = langs,
            suitability = suitability,
            downloadUrl = obj.requireString("downloadUrl", "download_url"),
            sha256 = obj.requireString("sha256"),
            license = obj.requireString("license"),
            summary = obj.requireString("summary"),
            recommendedForWeakPhones = recommended,
        )
    }

    private fun JsonObject.requireString(primary: String, fallback: String? = null): String {
        val el = this[primary] ?: fallback?.let { this[it] }
            ?: throw IllegalArgumentException("Missing required string field '$primary'")
        return el.jsonPrimitive.content
    }

    private fun JsonObject.requireInt(primary: String, fallback: String? = null): Int {
        val el = this[primary] ?: fallback?.let { this[it] }
            ?: throw IllegalArgumentException("Missing required int field '$primary'")
        return el.jsonPrimitive.int
    }

    private fun JsonObject.requireDouble(primary: String, fallback: String? = null): Double {
        val el = this[primary] ?: fallback?.let { this[it] }
            ?: throw IllegalArgumentException("Missing required double field '$primary'")
        return el.jsonPrimitive.double
    }

    fun bundledDefaults(): List<LocalModelEntry> = listOf(
        LocalModelEntry(
            id = "whisper-tiny-int8",
            name = "Whisper Tiny (int8)",
            family = "whisper",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 75,
            ramGb = 0.5,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000001",
            license = "MIT",
            summary = "Ultra-light multilingual speech recognition for entry-level phones.",
        ),
        LocalModelEntry(
            id = "whisper-base-int8",
            name = "Whisper Base (int8)",
            family = "whisper",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 145,
            ramGb = 0.8,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000002",
            license = "MIT",
            summary = "Balanced multilingual offline STT with low RAM usage.",
        ),
        LocalModelEntry(
            id = "dolphin-base-ctc-int8",
            name = "Dolphin Base CTC (int8)",
            family = "dolphin",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 130,
            ramGb = 0.8,
            languages = listOf("az", "ru", "en", "es", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-dolphin-base-ctc-multi-lang-int8/resolve/main/dolphin-base-ctc-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000003",
            license = "Apache-2.0",
            summary = "Fast CTC multilingual recognizer with strong Turkic and Eurasian language coverage.",
        ),
        LocalModelEntry(
            id = "sensevoice-small-int8",
            name = "SenseVoice Small (int8)",
            family = "sensevoice",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 230,
            ramGb = 1.0,
            languages = listOf("zh", "en", "ja", "ko", "yue"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8/resolve/main/sensevoice-small-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000004",
            license = "Apache-2.0",
            summary = "Low-latency multilingual STT with punctuation and emotion awareness.",
        ),
        LocalModelEntry(
            id = "cohere-transcribe-2-nano-int8",
            name = "Cohere Transcribe 2 Nano (int8)",
            family = "cohere-transcribe",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 460,
            ramGb = 1.5,
            languages = listOf("en", "es", "ru", "az", "multilingual"),
            suitability = DeviceSuitability.MidRange,
            downloadUrl = "https://huggingface.co/CohereLabs/cohere-transcribe-2-nano-onnx/resolve/main/cohere-transcribe-2-nano-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000005",
            license = "Apache-2.0",
            summary = "High-accuracy multilingual offline STT for mid-range devices.",
        ),
        LocalModelEntry(
            id = "parakeet-tdt-0.6b-int8",
            name = "Parakeet TDT 0.6B (int8)",
            family = "parakeet",
            role = LocalModelRole.Stt,
            format = "onnx",
            sizeMb = 620,
            ramGb = 1.8,
            languages = listOf("en", "es", "ru", "multilingual"),
            suitability = DeviceSuitability.MidRange,
            downloadUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8/resolve/main/parakeet-tdt-0.6b-int8.tar.bz2",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000006",
            license = "CC-BY-4.0",
            summary = "Fast TDT transducer speech model with strong English and European accuracy.",
        ),
        LocalModelEntry(
            id = "gemma-3-1b-it-int4",
            name = "Gemma 3 1B IT (int4)",
            family = "gemma3",
            role = LocalModelRole.Llm,
            format = ".litertlm",
            sizeMb = 550,
            ramGb = 1.5,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.litertlm",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000007",
            license = "Gemma",
            summary = "Compact on-device LLM for dictation cleanup, titles, and lightweight triage.",
        ),
        LocalModelEntry(
            id = "gemma-3n-e2b-it-int4",
            name = "Gemma 3n E2B IT (int4)",
            family = "gemma3n",
            role = LocalModelRole.Llm,
            format = ".litertlm",
            sizeMb = 1600,
            ramGb = 3.0,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.MidRange,
            downloadUrl = "https://huggingface.co/google/gemma-3n-E2B-it-litert-lm/resolve/main/gemma-3n-E2B-it-int4.litertlm",
            sha256 = "0000000000000000000000000000000000000000000000000000000000000008",
            license = "Gemma",
            summary = "Higher-capacity on-device Gemma model for richer cleanup and offline fallback.",
        ),
    )
}
