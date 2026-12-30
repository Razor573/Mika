package com.wangzan101.mika.core.dictation

import kotlinx.coroutines.CancellationException

enum class CleanupLevel(val id: String) {
    Raw("raw"),
    Light("light"),
    Full("full"),
}

enum class CleanupProvider(val id: String) {
    Vertex("vertex"),
    Groq("groq"),
    LocalGemma("local_gemma"),
    Off("off"),
}

data class CleanupResult(
    val text: String,
    val raw: String,
    val level: CleanupLevel,
    val providerUsed: CleanupProvider,
    val fellBackToRaw: Boolean,
    val rejectionReason: String? = null,
)

class DictationCleanup(
    private val safetyGates: DictationSafetyGates = DictationSafetyGates(),
) {
    fun deterministicLightClean(
        raw: String,
        dictionaryTerms: Collection<String> = emptyList(),
    ): String {
        if (raw.isBlank()) return raw.trim()

        var text = FILLER_REGEX.replace(raw, " ")
        text = MULTISPACE_REGEX.replace(text, " ").trim()
        text = SPACE_BEFORE_PUNCT_REGEX.replace(text, "$1")
        text = LEADING_PUNCT_REGEX.replace(text, "").trim()

        for (term in dictionaryTerms) {
            val cleanTerm = term.trim()
            if (cleanTerm.isEmpty()) continue
            val expr = "(?iu)(?<![\\p{L}\\p{N}_])" + Regex.escape(cleanTerm) + "(?![\\p{L}\\p{N}_])"
            val regex = Regex(expr)
            text = regex.replace(text) { cleanTerm }
        }

        if (text.isNotEmpty() && text[0].isLowerCase()) {
            text = text[0].titlecaseChar() + text.substring(1)
        }
        return text
    }

    fun buildCleanupPrompt(
        level: CleanupLevel,
        language: String?,
        dictionaryTerms: Collection<String>,
    ): String {
        val sb = StringBuilder()
        sb.append("You clean dictated speech transcripts. ")
        when (level) {
            CleanupLevel.Raw -> sb.append("Return the transcript unchanged. ")
            CleanupLevel.Light -> sb.append("Fix capitalization, punctuation, and obvious filler words only. ")
            CleanupLevel.Full -> sb.append("Fix grammar, punctuation, casing, and apply spoken self-corrections concisely. ")
        }
        sb.append("Preserve exact meaning, tone, numbers, names, and negations. ")
        if (!language.isNullOrBlank()) {
            sb.append("Keep the output in language '").append(language.trim()).append("'. ")
        } else {
            sb.append("Keep the original language (such as az, en, ru, es) without translating. ")
        }
        val cleanTerms = dictionaryTerms.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleanTerms.isNotEmpty()) {
            sb.append("Use these exact spellings when mentioned: ")
                .append(cleanTerms.joinToString(", "))
                .append(". ")
        }
        sb.append("Output only the cleaned text.")
        return sb.toString()
    }

    suspend fun clean(
        raw: String,
        level: CleanupLevel,
        provider: CleanupProvider,
        language: String? = null,
        dictionaryTerms: Collection<String> = emptyList(),
        llmCall: (suspend (system: String, user: String) -> String)? = null,
    ): CleanupResult {
        if (level == CleanupLevel.Raw || provider == CleanupProvider.Off || raw.isBlank()) {
            return CleanupResult(
                text = raw,
                raw = raw,
                level = level,
                providerUsed = CleanupProvider.Off,
                fellBackToRaw = false,
                rejectionReason = null,
            )
        }

        if (llmCall == null) {
            val cleaned = deterministicLightClean(raw, dictionaryTerms)
            val verdict = safetyGates.evaluate(raw, cleaned, dictionaryTerms)
            return CleanupResult(
                text = verdict.text,
                raw = raw,
                level = level,
                providerUsed = CleanupProvider.Off,
                fellBackToRaw = !verdict.accepted,
                rejectionReason = verdict.rejectionReason,
            )
        }

        val prompt = buildCleanupPrompt(level, language, dictionaryTerms)
        val candidate = try {
            llmCall(prompt, raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return CleanupResult(
                text = raw,
                raw = raw,
                level = level,
                providerUsed = provider,
                fellBackToRaw = true,
                rejectionReason = "llm_error:${e.message ?: e::class.simpleName ?: "error"}",
            )
        }

        val verdict = safetyGates.evaluate(raw, candidate, dictionaryTerms)
        return CleanupResult(
            text = verdict.text,
            raw = raw,
            level = level,
            providerUsed = provider,
            fellBackToRaw = !verdict.accepted,
            rejectionReason = verdict.rejectionReason,
        )
    }

    companion object {
        private val FILLERS = listOf("um", "uh", "erm", "ээ", "ну", "типа", "şey", "este")
        private val FILLER_REGEX = Regex(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:${FILLERS.joinToString("|")})(?![\\p{L}\\p{N}_])[,\\.]*",
        )
        private val MULTISPACE_REGEX = Regex("""\s+""")
        private val SPACE_BEFORE_PUNCT_REGEX = Regex("""\s+([,.;:!?])""")
        private val LEADING_PUNCT_REGEX = Regex("""^[,;:\s]+""")
    }
}
