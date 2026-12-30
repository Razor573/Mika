package com.wangzan101.mika.core.dictation

import java.util.Locale

enum class DictationTierSupport(val id: String, val label: String) {
    Vertex("vertex", "Vertex"),
    Groq("groq", "Groq"),
    Whisper("whisper", "Whisper"),
    Dolphin("dolphin", "Dolphin"),
    SenseVoice("sense_voice", "SenseVoice"),
    Parakeet("parakeet", "Parakeet"),
    Android("android", "Android"),
}

data class DictationLanguage(
    val code: String,
    val englishName: String,
    val nativeName: String,
    val supportedTiers: Set<DictationTierSupport>,
)

object DictationLanguages {
    private val CLOUD_AND_ANDROID = setOf(
        DictationTierSupport.Vertex,
        DictationTierSupport.Groq,
        DictationTierSupport.Android,
    )

    private val OFFLINE_TIERS = listOf(
        DictationTierSupport.Whisper,
        DictationTierSupport.Dolphin,
        DictationTierSupport.SenseVoice,
        DictationTierSupport.Parakeet,
    )

    private val OFFLINE_TIERS_BY_ID: Map<String, DictationTierSupport> =
        OFFLINE_TIERS.associateBy { it.id }

    private val SEPARATOR_REGEX = Regex("[,\\s]+")

    private val AZERBAIJANI_CHARS = setOf(
        'ə', 'Ə', 'ğ', 'Ğ', 'ı', 'İ', 'ö', 'Ö', 'ü', 'Ü', 'ş', 'Ş', 'ç', 'Ç',
    )

    private val SPANISH_CHARS = setOf(
        'ñ', 'Ñ', '¿', '¡', 'á', 'Á', 'é', 'É', 'í', 'Í', 'ó', 'Ó', 'ú', 'Ú',
    )

    val ALL: List<DictationLanguage> = listOf(
        DictationLanguage(
            code = "az",
            englishName = "Azerbaijani",
            nativeName = "Azərbaycan dili",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "en",
            englishName = "English",
            nativeName = "English",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.SenseVoice,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "ru",
            englishName = "Russian",
            nativeName = "Русский",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "es",
            englishName = "Spanish",
            nativeName = "Español",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "tr",
            englishName = "Turkish",
            nativeName = "Türkçe",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
            ),
        ),
        DictationLanguage(
            code = "de",
            englishName = "German",
            nativeName = "Deutsch",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "fr",
            englishName = "French",
            nativeName = "Français",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "it",
            englishName = "Italian",
            nativeName = "Italiano",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "pt",
            englishName = "Portuguese",
            nativeName = "Português",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "pl",
            englishName = "Polish",
            nativeName = "Polski",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "nl",
            englishName = "Dutch",
            nativeName = "Nederlands",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "uk",
            englishName = "Ukrainian",
            nativeName = "Українська",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Parakeet,
            ),
        ),
        DictationLanguage(
            code = "ar",
            englishName = "Arabic",
            nativeName = "العربية",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "fa",
            englishName = "Persian",
            nativeName = "فارسی",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "zh",
            englishName = "Chinese",
            nativeName = "中文",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
                DictationTierSupport.SenseVoice,
            ),
        ),
        DictationLanguage(
            code = "ja",
            englishName = "Japanese",
            nativeName = "日本語",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
                DictationTierSupport.SenseVoice,
            ),
        ),
        DictationLanguage(
            code = "ko",
            englishName = "Korean",
            nativeName = "한국어",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
                DictationTierSupport.SenseVoice,
            ),
        ),
        DictationLanguage(
            code = "yue",
            englishName = "Cantonese",
            nativeName = "粵語",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Dolphin,
                DictationTierSupport.SenseVoice,
            ),
        ),
        DictationLanguage(
            code = "vi",
            englishName = "Vietnamese",
            nativeName = "Tiếng Việt",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "hi",
            englishName = "Hindi",
            nativeName = "हिन्दी",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "id",
            englishName = "Indonesian",
            nativeName = "Bahasa Indonesia",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
        DictationLanguage(
            code = "th",
            englishName = "Thai",
            nativeName = "ไทย",
            supportedTiers = CLOUD_AND_ANDROID + setOf(
                DictationTierSupport.Whisper,
                DictationTierSupport.Dolphin,
            ),
        ),
    )

    private val BY_CODE: Map<String, DictationLanguage> = ALL.associateBy { it.code }

    fun byCode(code: String): DictationLanguage? =
        BY_CODE[code.trim().lowercase(Locale.ROOT)]

    fun isSupported(code: String): Boolean = byCode(code) != null

    fun parseLanguageList(csv: String): List<String> =
        tokenize(csv)
            .filter { it in BY_CODE }
            .distinct()

    fun invalidCodes(csv: String): List<String> =
        tokenize(csv)
            .filter { it !in BY_CODE }
            .distinct()

    fun offlineTiersFor(code: String, installedFamilies: Set<String>): Set<DictationTierSupport> {
        val language = byCode(code) ?: return emptySet()
        val installedTiers = installedFamilies
            .mapNotNull { OFFLINE_TIERS_BY_ID[it.trim().lowercase(Locale.ROOT)] }
            .toSet()
        return language.supportedTiers.intersect(installedTiers)
    }

    fun languagesMissingOfflineModel(
        selectedCodes: List<String>,
        installedFamilies: Set<String>,
    ): List<DictationLanguage> =
        selectedCodes
            .mapNotNull(::byCode)
            .distinctBy { it.code }
            .filter { offlineTiersFor(it.code, installedFamilies).isEmpty() }

    /**
     * Lightweight script/diacritic detector for local attempt logging ONLY.
     * Never send this hint to STT or cleanup providers.
     */
    fun detectLanguageHintForLog(text: String): String {
        if (text.isBlank()) return "unknown"
        var hasCyrillic = false
        var hasArabic = false
        var hasCjk = false
        var hasSpanish = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch in AZERBAIJANI_CHARS) return "az"
            val cp = text.codePointAt(i)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.CYRILLIC -> hasCyrillic = true
                Character.UnicodeScript.ARABIC -> hasArabic = true
                Character.UnicodeScript.HAN,
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL,
                -> hasCjk = true
                else -> if (ch in SPANISH_CHARS) hasSpanish = true
            }
            i += Character.charCount(cp)
        }
        return when {
            hasCyrillic -> "ru"
            hasArabic -> "ar"
            hasCjk -> "zh"
            hasSpanish -> "es"
            else -> "en"
        }
    }

    private fun tokenize(csv: String): List<String> =
        csv.split(SEPARATOR_REGEX)
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
}
