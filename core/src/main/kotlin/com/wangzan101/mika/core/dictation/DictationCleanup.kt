package com.wangzan101.mika.core.dictation

import kotlinx.coroutines.CancellationException

enum class CleanupProvider(val id: String) {
    Vertex("vertex"),
    Groq("groq"),
    LocalGemma("local_gemma"),
    Off("off"),
}

data class CleanupResult(
    val text: String,
    val raw: String,
    val providerUsed: CleanupProvider,
    val cleanupRan: Boolean,
    val fellBackToRaw: Boolean,
    val rejectionReason: String? = null,
    val gateName: String? = null,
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
        dictionaryTerms: Collection<String> = emptyList(),
    ): String {
        val sb = StringBuilder()
        sb.append("You clean dictated speech transcripts. ")
        sb.append("Remove fillers and false starts. ")
        sb.append(
            "Apply explicit spoken self-corrections (for example: \"no wait\", \"actually\", \"I mean\", \"sorry\", " +
                "Azerbaijani \"xeyr\", \"yox\", \"bağışlayın\", \"üzr istəyirəm\", \"gözlə\", \"daha doğrusu\", " +
                "Russian \"нет\", \"подожди\", \"извини\", \"прости\", \"то есть\", \"точнее\", " +
                "Spanish \"no espera\", \"perdón\", \"o sea\"). ",
        )
        sb.append("Fix punctuation, casing, and grammar, keeping the result concise. ")
        sb.append("Preserve meaning, numbers, names, and negations otherwise. ")
        sb.append("Preserve the exact spoken language(s) of the transcript. Never translate, keep mixed-language speech mixed, and never add new content. ")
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
        provider: CleanupProvider,
        dictionaryTerms: Collection<String> = emptyList(),
        llmCall: (suspend (system: String, user: String) -> String)? = null,
    ): CleanupResult {
        if (provider == CleanupProvider.Off || raw.isBlank()) {
            return CleanupResult(
                text = raw,
                raw = raw,
                providerUsed = CleanupProvider.Off,
                cleanupRan = false,
                fellBackToRaw = false,
                rejectionReason = null,
                gateName = null,
            )
        }

        if (llmCall == null) {
            val cleaned = deterministicLightClean(raw, dictionaryTerms)
            val verdict = safetyGates.evaluate(raw, cleaned, dictionaryTerms)
            return CleanupResult(
                text = verdict.text,
                raw = raw,
                providerUsed = CleanupProvider.Off,
                cleanupRan = true,
                fellBackToRaw = !verdict.accepted,
                rejectionReason = verdict.rejectionReason,
                gateName = verdict.gateName,
            )
        }

        val prompt = buildCleanupPrompt(dictionaryTerms)
        val candidate = try {
            llmCall(prompt, raw)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return CleanupResult(
                text = raw,
                raw = raw,
                providerUsed = provider,
                cleanupRan = false,
                fellBackToRaw = true,
                rejectionReason = "llm_error:${e.message ?: e::class.simpleName ?: "error"}",
                gateName = null,
            )
        }

        val verdict = safetyGates.evaluate(raw, candidate, dictionaryTerms)
        return CleanupResult(
            text = verdict.text,
            raw = raw,
            providerUsed = provider,
            cleanupRan = true,
            fellBackToRaw = !verdict.accepted,
            rejectionReason = verdict.rejectionReason,
            gateName = verdict.gateName,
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
