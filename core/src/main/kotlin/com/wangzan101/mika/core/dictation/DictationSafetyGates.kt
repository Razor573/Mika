package com.wangzan101.mika.core.dictation

// Deterministic dictation cleanup safety gates; design inspired by WhimprFlow (MIT License).

data class GateVerdict(
    val accepted: Boolean,
    val text: String,
    val rejectionReason: String?,
    val gateName: String? = null,
)

class DictationSafetyGates {
    fun evaluate(
        raw: String,
        candidate: String,
        dictionaryTerms: Collection<String> = emptyList(),
    ): GateVerdict {
        val trimmedRaw = raw.trim()
        val trimmedCandidate = candidate.trim()

        if (trimmedRaw.isEmpty()) {
            return if (trimmedCandidate.isEmpty()) {
                GateVerdict(accepted = true, text = "", rejectionReason = null)
            } else {
                GateVerdict(
                    accepted = false,
                    text = raw,
                    rejectionReason = "over_expanded",
                    gateName = "over_expanded",
                )
            }
        }

        // Gate 1: Blank/empty candidate when raw is non-blank
        if (trimmedCandidate.isEmpty()) {
            return GateVerdict(
                accepted = false,
                text = raw,
                rejectionReason = "empty_output",
                gateName = "empty_output",
            )
        }

        val rawWords = countWords(trimmedRaw)
        val candidateWords = countWords(trimmedCandidate)
        val selfCorrected = isActualSelfCorrection(trimmedRaw, trimmedCandidate)

        // Gate 2: Hallucinated expansion
        val maxAllowedWords = maxOf(rawWords * 1.45 + 4.0, rawWords + 6.0)
        if (candidateWords > maxAllowedWords) {
            return GateVerdict(
                accepted = false,
                text = raw,
                rejectionReason = "over_expanded",
                gateName = "over_expanded",
            )
        }

        // Gate 3: Severe truncation (unless self-correction is present)
        if (!selfCorrected && rawWords >= 6 && candidateWords < rawWords * 0.35) {
            return GateVerdict(
                accepted = false,
                text = raw,
                rejectionReason = "over_truncated",
                gateName = "over_truncated",
            )
        }

        // Gate 4: Number preservation
        val rawNumbers = extractNumbers(trimmedRaw).toSet()
        val candidateNumbers = extractNumbers(trimmedCandidate).toSet()
        if (!selfCorrected) {
            if (rawNumbers != candidateNumbers) {
                return GateVerdict(
                    accepted = false,
                    text = raw,
                    rejectionReason = "number_mismatch",
                    gateName = "number_mismatch",
                )
            }
        } else {
            if (candidateNumbers.any { it !in rawNumbers }) {
                return GateVerdict(
                    accepted = false,
                    text = raw,
                    rejectionReason = "number_fabricated",
                    gateName = "number_fabricated",
                )
            }
        }

        // Gate 5: Personal dictionary preservation
        val relevantRawForDictionary = if (selfCorrected) {
            textAfterLastSelfCorrectionMarker(trimmedRaw)
        } else {
            trimmedRaw
        }
        for (term in dictionaryTerms) {
            val cleanTerm = term.trim()
            if (cleanTerm.isEmpty()) continue
            if (containsWholeWord(relevantRawForDictionary, cleanTerm) &&
                !containsWholeWord(trimmedCandidate, cleanTerm)
            ) {
                return GateVerdict(
                    accepted = false,
                    text = raw,
                    rejectionReason = "dictionary_term_dropped",
                    gateName = "dictionary_term_dropped",
                )
            }
        }

        // Gate 6: Negation polarity preservation
        val negationSpan = if (selfCorrected) textAfterLastSelfCorrectionMarker(trimmedRaw) else trimmedRaw
        if (hasNegation(negationSpan) != hasNegation(trimmedCandidate)) {
            return GateVerdict(
                accepted = false,
                text = raw,
                rejectionReason = "negation_flipped",
                gateName = "negation_flipped",
            )
        }

        return GateVerdict(accepted = true, text = trimmedCandidate, rejectionReason = null)
    }

    fun hasSelfCorrectionMarker(text: String): Boolean =
        SELF_CORRECTION_REGEX.containsMatchIn(text)

    /**
     * A marker only qualifies as a self-correction when the speaker actually revised something
     * (either there is content before the marker, or the cleanup removed the marker itself
     * while editing the clause). A leading "Actually, do not send 40" kept as "Actually, send 40"
     * is not a self-correction and must still pass all number and negation gates.
     */
    private fun isActualSelfCorrection(raw: String, candidate: String): Boolean {
        val matches = SELF_CORRECTION_REGEX.findAll(raw).toList()
        if (matches.isEmpty()) return false
        return matches.any { match ->
            val before = raw.substring(0, match.range.first).trim()
            val markerStillInCandidate = containsWholeWord(candidate, match.value.trim())
            before.isNotEmpty() || !markerStillInCandidate
        }
    }

    fun hasNegation(text: String): Boolean =
        NEGATION_REGEX.containsMatchIn(text) || CJK_NEGATION_REGEX.containsMatchIn(text)

    private fun textAfterLastSelfCorrectionMarker(text: String): String {
        val lastMatch = SELF_CORRECTION_REGEX.findAll(text).lastOrNull() ?: return text
        return text.substring(lastMatch.range.last + 1)
    }

    private fun countWords(text: String): Int =
        WORD_REGEX.findAll(text).count()

    private fun extractNumbers(text: String): List<String> =
        NUMBER_REGEX.findAll(text).map { it.value }.toList()

    private fun containsWholeWord(text: String, term: String): Boolean {
        val expr = "(?iu)(?<![\\p{L}\\p{N}_])" + Regex.escape(term) + "(?![\\p{L}\\p{N}_])"
        val pattern = Regex(expr)
        return pattern.containsMatchIn(text)
    }

    companion object {
        private val WORD_REGEX = Regex("""[\p{L}\p{N}]+(?:['’\-][\p{L}\p{N}]+)*""")
        private val NUMBER_REGEX = Regex("""\d+(?:[.,:/-]\d+)*""")

        private val NEGATION_TERMS = listOf(
            // EN
            "no", "not", "never",
            "don['’]t", "doesn['’]t", "didn['’]t", "won['’]t",
            "can['’]t", "cannot", "shouldn['’]t", "wouldn['’]t", "couldn['’]t",
            // RU / UK
            "не", "нет", "никогда", "нельзя", "ні", "ніколи",
            // ES / PT / FR / IT / DE / NL / PL
            "nunca", "jamás", "tampoco", "não", "jamais", "pas", "non", "mai",
            "nicht", "kein", "keine", "nie", "niemals", "niet", "geen", "nooit",
            // AZ / TR
            "yox", "deyil", "heç", "etmə", "olmaz", "değil", "hayır", "hiç", "asla",
            // AR / FA / ID / VI / HI
            "لا", "ليس", "لن", "لم", "أبدا", "نه", "نیست", "هرگز",
            "tidak", "bukan", "jangan", "không", "chưa", "đừng", "नहीं", "मत",
        )

        private val NEGATION_REGEX = Regex(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:${NEGATION_TERMS.joinToString("|")})(?![\\p{L}\\p{N}_])",
        )

        // Languages without word-boundary spaces (Chinese, Japanese, Korean).
        private val CJK_NEGATION_REGEX = Regex(
            "(?:不要|不是|没有|沒有|不能|不会|不會|别|別|勿|ない|ません|ず|なく|안|않|못)",
        )

        private val SELF_CORRECTION_PATTERNS = listOf(
            // EN
            "oh[,\\s]+no[,\\s]+wait",
            "no[,\\s]+wait",
            "actually",
            "i\\s+mean",
            "sorry",
            "scratch\\s+that",
            "never\\s+mind",
            "wait[,\\s]+no",
            // AZ
            "xeyr",
            "bağışlayın",
            "üzr\\s+istəyirəm",
            "yox[,\\s]+gözlə",
            "gözlə",
            "daha\\s+doğrusu",
            "yəni",
            "bağışla",
            // RU
            "нет[,\\s]+подожди",
            "подожди",
            "извини",
            "прости",
            "то\\s+есть",
            "точнее",
            "вернее",
            "ой[,\\s]+нет",
            // ES
            "no[,\\s]+espera",
            "perdón",
            "o\\s+sea",
            "mejor\\s+dicho",
        )

        private val SELF_CORRECTION_REGEX = Regex(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:${SELF_CORRECTION_PATTERNS.joinToString("|")})(?![\\p{L}\\p{N}_])",
        )
    }
}
