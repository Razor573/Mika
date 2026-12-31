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
import java.net.URI
import java.net.URISyntaxException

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
    private val sha256Regex = Regex("^[0-9a-f]{64}$")
    private val leadingZerosRegex = Regex("^0{48,}")

    fun validateEntry(entry: LocalModelEntry): List<String> {
        val errors = mutableListOf<String>()
        val label = entry.id.ifBlank { "<blank-id>" }

        if (entry.id.isBlank()) {
            errors += "$label: id must not be blank"
        }
        if (entry.sizeMb <= 0) {
            errors += "$label: sizeMb must be > 0 (got ${entry.sizeMb})"
        }
        if (!entry.ramGb.isFinite() || entry.ramGb <= 0.0) {
            errors += "$label: ramGb must be > 0.0 (got ${entry.ramGb})"
        }
        if (entry.languages.isEmpty()) {
            errors += "$label: languages must not be empty"
        }

        val url = entry.downloadUrl
        if (url.isBlank() || url.any { it.isWhitespace() }) {
            errors += "$label: downloadUrl must be non-blank and contain no whitespace"
        } else {
            try {
                val uri = URI(url)
                if (uri.scheme != "https") {
                    errors += "$label: downloadUrl must use https:// scheme"
                }
                if (uri.host.isNullOrBlank()) {
                    errors += "$label: downloadUrl must include a non-blank host"
                }
                if (uri.path.isNullOrBlank() || uri.path == "/") {
                    errors += "$label: downloadUrl must include a non-blank path"
                }
            } catch (e: URISyntaxException) {
                errors += "$label: malformed downloadUrl (${e.reason})"
            }
        }

        val hash = entry.sha256.trim()
        when {
            !sha256Regex.matches(hash) ->
                errors += "$label: sha256 must match 64 lowercase hex characters"
            leadingZerosRegex.containsMatchIn(hash) ->
                errors += "$label: sha256 appears to be a placeholder (48+ leading zeros)"
            hash.toSet().size == 1 ->
                errors += "$label: sha256 appears to be a placeholder (repeated character)"
            "0123456789abcdef" in hash ->
                errors += "$label: sha256 appears to be a placeholder (sequential hex pattern)"
        }

        return errors
    }

    fun validateCatalog(entries: List<LocalModelEntry>): List<String> {
        val errors = mutableListOf<String>()
        val seenIds = mutableSetOf<String>()
        for (entry in entries) {
            if (!seenIds.add(entry.id)) {
                errors += "duplicate model id: ${entry.id}"
            }
            errors += validateEntry(entry)
        }
        return errors
    }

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
            format = "tar.bz2",
            sizeMb = 111,
            ramGb = 0.5,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
            sha256 = "c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1",
            license = "MIT",
            summary = "Multilingual offline STT (~111 MB download, ~99 MB int8 extracted). Honest weak-phone default covering az, en, ru, es.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "dolphin-base-ctc-int8",
            name = "Dolphin Base CTC (int8)",
            family = "dolphin",
            role = LocalModelRole.Stt,
            format = "tar.bz2",
            sizeMb = 77,
            ramGb = 0.6,
            languages = listOf("az", "ru", "zh", "ja", "ko", "vi", "ar", "fa", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-dolphin-base-ctc-multi-lang-int8-2025-04-02.tar.bz2",
            sha256 = "6f23da2303c3c2e5fa6445c450fa2a7133cd57e3da070ae5f97ab9e0dfbb4a54",
            license = "Apache-2.0",
            summary = "Compact CTC offline STT (~77 MB download, ~104 MB extracted) covering 40 Asian/Eurasian languages including az and ru (no en/es).",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "sensevoice-small-int8",
            name = "SenseVoice Small (int8)",
            family = "sense_voice",
            role = LocalModelRole.Stt,
            format = "tar.bz2",
            sizeMb = 155,
            ramGb = 1.0,
            languages = listOf("zh", "en", "ja", "ko", "yue"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
            sha256 = "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e",
            license = "FunASR-1.1",
            summary = "Fast offline STT (~155 MB download, ~239 MB extracted) for Chinese, English, Japanese, Korean, and Cantonese only (no az/ru/es).",
            recommendedForWeakPhones = false,
        ),
        LocalModelEntry(
            id = "whisper-base-int8",
            name = "Whisper Base (int8)",
            family = "whisper",
            role = LocalModelRole.Stt,
            format = "tar.bz2",
            sizeMb = 198,
            ramGb = 0.8,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
            sha256 = "911b2083efd7c0dca2ac3b358b75222660dc09fb716d64fbfc417ba6c99ff3de",
            license = "MIT",
            summary = "Higher-accuracy multilingual offline STT (~198 MB download, ~154 MB int8 extracted) covering az, en, ru, es.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "parakeet-tdt-0.6b-v3-int8",
            name = "Parakeet TDT 0.6B v3 (int8)",
            family = "nemo_transducer",
            role = LocalModelRole.Stt,
            format = "tar.bz2",
            sizeMb = 466,
            ramGb = 1.8,
            languages = listOf("en", "es", "ru", "de", "fr", "it", "pt", "pl", "nl", "uk", "multilingual"),
            suitability = DeviceSuitability.MidRange,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            sha256 = "45894326b0394a80b928be7f80dad937e94275acd0ebbd8de356c95f4d539f9d",
            license = "CC-BY-4.0",
            summary = "Fast NeMo TDT transducer (~466 MB download, ~672 MB extracted, ~1.8 GB RAM on ARM64) covering 25 European languages.",
            recommendedForWeakPhones = false,
        ),
        LocalModelEntry(
            id = "qwen3-0.6b-int4",
            name = "Qwen3 0.6B (int4, LiteRT-LM)",
            family = "qwen3",
            role = LocalModelRole.Llm,
            format = ".litertlm",
            sizeMb = 328,
            ramGb = 1.0,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/8d42ab5f1db14cad987fac57aeb17d070f9e180d/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            sha256 = "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
            license = "Apache-2.0",
            summary = "Ungated Apache-2.0 on-device light LLM (~328 MB, ~1.0 GB RAM) for dictation cleanup, titles, and triage on weak phones.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "gemma-4-e2b-it",
            name = "Gemma 4 E2B IT (LiteRT-LM)",
            family = "gemma4",
            role = LocalModelRole.Llm,
            format = ".litertlm",
            sizeMb = 2367,
            ramGb = 4.5,
            languages = listOf("en", "ru", "es", "az", "multilingual"),
            suitability = DeviceSuitability.Flagship,
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm",
            sha256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
            license = "Apache-2.0",
            summary = "Ungated Apache-2.0 Gemma 4 E2B on-device LLM (~2.37 GB, ~4.5 GB RAM) for flagship phones. Gemma 3 remains licence-gated on Hugging Face and can be imported manually.",
            recommendedForWeakPhones = false,
        ),
        LocalModelEntry(
            id = "tinyasr-vad",
            name = "TinyASR Silero VAD",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".onnx.gz",
            sizeMb = 2,
            ramGb = 0.05,
            languages = listOf("multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
            sha256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
            license = "Apache-2.0",
            summary = "Required voice activity detector (~1.8 MB download) for TinyASR INT4 Zipformer models.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "tinyasr-tinylid",
            name = "TinyASR Language ID (78 langs)",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".bin.gz",
            sizeMb = 4,
            ramGb = 0.05,
            languages = listOf("multilingual"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinylid.bin.gz",
            sha256 = "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
            license = "Apache-2.0",
            summary = "Spoken language detector (~3.7 MB download, 78 languages) so TinyASR can auto-select among installed language models.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "tinyasr-en-ru-uk",
            name = "TinyASR EN/RU/UK (int4)",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".tzf.gz",
            sizeMb = 32,
            ramGb = 0.15,
            languages = listOf("en", "ru", "uk"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-ru-uk.tzf.gz",
            sha256 = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
            license = "Apache-2.0",
            summary = "Ultra-light INT4 Zipformer offline STT (~32 MB download, ~120 MB RAM) with built-in punctuation for English, Russian, and Ukrainian.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "tinyasr-en-es-it-pt",
            name = "TinyASR EN/ES/IT/PT (int4)",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".tzf.gz",
            sizeMb = 31,
            ramGb = 0.15,
            languages = listOf("en", "es", "it", "pt"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
            sha256 = "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
            license = "Apache-2.0",
            summary = "Ultra-light INT4 Zipformer offline STT (~31 MB download, ~120 MB RAM) with built-in punctuation for English, Spanish, Italian, and Portuguese.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "tinyasr-tr-az",
            name = "TinyASR TR/AZ (int4)",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".tzf.gz",
            sizeMb = 30,
            ramGb = 0.15,
            languages = listOf("tr", "az"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tr-az.tzf.gz",
            sha256 = "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78",
            license = "Apache-2.0",
            summary = "Ultra-light INT4 Zipformer offline STT (~30 MB download, ~120 MB RAM) with built-in punctuation for Turkish and Azerbaijani.",
            recommendedForWeakPhones = true,
        ),
        LocalModelEntry(
            id = "tinyasr-zh",
            name = "TinyASR Chinese (int4)",
            family = "tinyasr",
            role = LocalModelRole.Stt,
            format = ".tzf.gz",
            sizeMb = 36,
            ramGb = 0.15,
            languages = listOf("zh"),
            suitability = DeviceSuitability.WeakPhoneFriendly,
            downloadUrl = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/zh.tzf.gz",
            sha256 = "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59",
            license = "Apache-2.0",
            summary = "Ultra-light INT4 Zipformer offline STT (~36 MB download, ~120 MB RAM) with built-in punctuation for Chinese.",
            recommendedForWeakPhones = true,
        ),
    )
}
