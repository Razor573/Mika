package com.wangzan101.mika.core.dictation

import java.lang.Character.UnicodeScript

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
        val rawNumbers = extractNumbers(trimmedRaw)
        val candidateNumbers = extractNumbers(trimmedCandidate)
        if (rawNumbers != candidateNumbers) {
            if (!selfCorrected) return GateVerdict(false, raw, "number_mismatch", "number_mismatch")
            // Keep the existing diagnostic for newly invented or reordered values.
            val remaining = rawNumbers.iterator()
            for (number in candidateNumbers) {
                if (!remaining.asSequence().any { it == number }) {
                    return GateVerdict(false, raw, "number_fabricated", "number_fabricated")
                }
            }
            if (candidateNumbers != correctedNumbers(trimmedRaw)) {
                return GateVerdict(false, raw, "number_mismatch", "number_mismatch")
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
        if (negationChanged(negationSpan, trimmedCandidate)) {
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

    fun hasNegation(text: String): Boolean = NEGATION_REGEX.containsMatchIn(text)

    private fun negationChanged(raw: String, candidate: String): Boolean {
        // A second negation can disappear even when both strings still contain one.
        val before = NEGATION_REGEX.split(raw)
        val after = NEGATION_REGEX.split(candidate)
        if (before.size != after.size) return true
        if (before.size == 1) return false

        // Detect a negation moved between otherwise unchanged words, even without spaces
        // or punctuation. Don't treat ordinary cleanup (e.g. removing a filler) as a move.
        val left = before.map { PUNCTUATION_AND_SPACES.replace(it, "").lowercase() }
        val right = after.map { PUNCTUATION_AND_SPACES.replace(it, "").lowercase() }
        return left != right && left.joinToString("") == right.joinToString("")
    }

    private fun textAfterLastSelfCorrectionMarker(text: String): String {
        val lastMatch = SELF_CORRECTION_REGEX.findAll(text).lastOrNull() ?: return text
        return text.substring(lastMatch.range.last + 1)
    }

    // Count each letter in unspaced scripts, keeping Latin words and numbers intact.
    // Walk code points so that supplementary Han characters such as 𠮷 count exactly once.
    private fun countWords(text: String): Int =
        WORD_REGEX.findAll(text).sumOf { match ->
            var count = 0
            var inWord = false
            var index = match.range.first
            while (index <= match.range.last) {
                val cp = text.codePointAt(index)
                index += Character.charCount(cp)
                // Apostrophes and hyphens inside a match only join adjacent letters.
                if (cp == '-'.code || cp == '\''.code || cp == '’'.code) continue
                val unspaced = Character.isLetter(cp) && UnicodeScript.of(cp) in UNSPACED_SCRIPTS
                if (unspaced || !inWord) count++
                inWord = !unspaced
            }
            count
        }

    private fun extractNumbers(text: String): List<String> =
        NUMBER_REGEX.findAll(text).map { it.value }.toList()

    // Keep every quantity except the one immediately superseded by a clear correction.
    private fun correctedNumbers(text: String): List<String> {
        val numbers = NUMBER_REGEX.findAll(text).toList()
        return numbers.filterIndexed { index, _ -> !isRevisedNumber(text, numbers, index) }.map { it.value }
    }

    private fun isRevisedNumber(text: String, numbers: List<MatchResult>, index: Int): Boolean {
        val old = numbers[index]
        val next = numbers.getOrNull(index + 1) ?: return false
        if (old.value == next.value) return false
        val between = text.substring(old.range.last + 1, next.range.first)
        val marker = SELF_CORRECTION_REGEX.find(between) ?: return false
        val left = words(between.substring(0, marker.range.first))
        val right = words(between.substring(marker.range.last + 1))
        val direct = right.isEmpty() || right == listOf("make", "it")
        if (left.isEmpty()) {
            // "book for 3, actually make it 5" or a repeated label like "folder 7, actually folder 8".
            if (direct) return true
            val start = numbers.getOrNull(index - 1)?.range?.last?.plus(1) ?: 0
            return right.size == 1 && words(text.substring(start, old.range.first)).lastOrNull() == right.first()
        }
        // "4 apples, oh no wait 5 apples". Changing the noun could introduce a separate quantity.
        if (!direct || left.size != 1) return false
        val end = numbers.getOrNull(index + 2)?.range?.first ?: text.length
        return words(text.substring(next.range.last + 1, end)).firstOrNull() == left.first()
    }

    private fun words(text: String): List<String> = WORD_REGEX.findAll(text).map { it.value.lowercase() }.toList()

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

        // Only the space-delimited terms require word boundaries.
        private val NEGATION_REGEX = Regex(
            "(?iu)(?<![\\p{L}\\p{N}_])(?:${NEGATION_TERMS.joinToString("|")})(?![\\p{L}\\p{N}_])" +
                "|不要|不是|没有|沒有|不能|不会|不會|不|没|沒|别|別|勿|唔|冇|ない|ません|ず|なく|안|않|못|ไม่|อย่า|ห้าม",
        )
        private val PUNCTUATION_AND_SPACES = Regex("""[\p{P}\s]+""")
        private val UNSPACED_SCRIPTS = setOf(
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL, UnicodeScript.THAI,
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
