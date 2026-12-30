package com.wangzan101.mika.core.dictation

import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import java.util.Locale

enum class EntrySource {
    Manual,
    Memory,
    AutoLearned,
}

data class DictionaryEntry(
    val term: String,
    val source: EntrySource,
    val confirmations: Int = 1,
)

class PersonalDictionary(initial: List<DictionaryEntry> = emptyList()) {
    private val store = LinkedHashMap<String, DictionaryEntry>()
    private val pendingAutoLearn = LinkedHashMap<String, Int>()

    init {
        for (entry in initial) {
            val clean = entry.term.trim()
            if (clean.isNotEmpty()) {
                store[normalize(clean)] = entry.copy(term = clean)
            }
        }
    }

    fun seedFromMemory(items: List<MemoryItem>) {
        for (item in items) {
            if (item.status != MemoryStatus.active) continue

            for (kw in item.keywords) {
                val candidate = kw.trim()
                if (isEligibleMemoryTerm(candidate)) {
                    putIfNotManual(candidate, EntrySource.Memory)
                }
            }

            for (token in extractProperNouns(item.content)) {
                if (isEligibleMemoryTerm(token)) {
                    putIfNotManual(token, EntrySource.Memory)
                }
            }
        }
    }

    fun addManual(term: String) {
        val clean = term.trim()
        if (clean.isEmpty()) return
        val key = normalize(clean)
        pendingAutoLearn.remove(key)
        store[key] = DictionaryEntry(term = clean, source = EntrySource.Manual, confirmations = 1)
    }

    fun remove(term: String) {
        val key = normalize(term.trim())
        store.remove(key)
        pendingAutoLearn.remove(key)
    }

    fun terms(): List<String> = store.values.map { it.term }

    fun entries(): List<DictionaryEntry> = store.values.toList()

    fun recordUserEdit(
        before: String,
        after: String,
        foregroundPackage: String? = null,
        isSensitiveApp: Boolean = false,
        paused: Boolean = false,
    ): String? {
        if (paused || isSensitiveApp || isSensitivePackage(foregroundPackage)) {
            return null
        }

        val beforeWords = WORD_REGEX.findAll(before).map { it.value }.toList()
        val afterWords = WORD_REGEX.findAll(after).map { it.value }.toList()
        if (beforeWords.isEmpty() || beforeWords.size != afterWords.size) {
            return null
        }

        var diffIndex = -1
        for (i in beforeWords.indices) {
            if (beforeWords[i] != afterWords[i]) {
                if (diffIndex != -1) return null
                diffIndex = i
            }
        }
        if (diffIndex == -1) return null

        val candidate = afterWords[diffIndex].trim()
        if (!isEligibleAutoLearnWord(candidate)) {
            return null
        }

        val key = normalize(candidate)
        val existing = store[key]
        if (existing != null) {
            if (existing.source == EntrySource.AutoLearned) {
                store[key] = existing.copy(term = candidate, confirmations = existing.confirmations + 1)
                return candidate
            }
            return null
        }

        val nextCount = (pendingAutoLearn[key] ?: 0) + 1
        if (nextCount >= MIN_CONFIRMATIONS) {
            pendingAutoLearn.remove(key)
            store[key] = DictionaryEntry(
                term = candidate,
                source = EntrySource.AutoLearned,
                confirmations = nextCount,
            )
            return candidate
        }

        pendingAutoLearn[key] = nextCount
        return null
    }

    private fun putIfNotManual(term: String, source: EntrySource) {
        val key = normalize(term)
        val existing = store[key]
        if (existing == null) {
            store[key] = DictionaryEntry(term = term, source = source, confirmations = 1)
        }
    }

    private fun isEligibleMemoryTerm(token: String): Boolean {
        if (token.length < 3) return false
        if (token.all { it.isDigit() }) return false
        if (normalize(token) in STOPWORDS) return false
        return true
    }

    private fun extractProperNouns(content: String): List<String> {
        val result = mutableListOf<String>()
        for (match in WORD_REGEX.findAll(content)) {
            val token = match.value
            if (token.length < 3) continue
            val startsUpper = token[0].isUpperCase()
            val hasInternalUpper = token.drop(1).any { it.isUpperCase() }
            if ((startsUpper || hasInternalUpper) && normalize(token) !in STOPWORDS) {
                result += token
            }
        }
        return result
    }

    private fun isEligibleAutoLearnWord(word: String): Boolean {
        if (word.length < 3 || word.length > 40) return false
        if (word.any { it.isDigit() }) return false
        if (!AUTO_LEARN_WORD_REGEX.matches(word)) return false
        if (normalize(word) in STOPWORDS) return false
        val isProperOrTech = word[0].isUpperCase() ||
            word.drop(1).any { it.isUpperCase() } ||
            '_' in word ||
            '-' in word
        return isProperOrTech
    }

    private fun normalize(term: String): String = term.lowercase(Locale.ROOT)

    companion object {
        const val MIN_CONFIRMATIONS: Int = 2

        private val WORD_REGEX = Regex("""[\p{L}\p{N}]+(?:['’_\-][\p{L}\p{N}]+)*""")
        private val AUTO_LEARN_WORD_REGEX = Regex("""^[\p{L}][\p{L}'’_\-]*$""")

        private val SENSITIVE_PACKAGE_TOKENS = listOf(
            "bank", "wallet", "pay", "auth", "vault", "pass",
            "1password", "bitwarden", "keepass", "hsbc", "revolut",
            "wise", "monzo", "paypal", "venmo", "stripe", "alipay",
            "wechatpay", "authenticator",
        )

        private val STOPWORDS = setOf(
            // EN
            "the", "and", "for", "that", "this", "with", "from", "have", "has", "was",
            "were", "are", "not", "but", "you", "your", "user", "they", "their", "them",
            "will", "would", "could", "should", "about", "into", "when", "what", "where",
            "which", "there", "here", "always", "never", "prefers", "likes", "uses",
            // RU
            "это", "как", "для", "или", "при", "что", "все", "его", "она", "они", "пользователь",
            // ES
            "los", "las", "una", "con", "por", "para", "que", "del", "como", "pero", "siempre",
            // AZ
            "üçün", "ilə", "olan", "kimi", "bütün", "həmişə", "yox", "var",
        )

        fun isSensitivePackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            val lower = packageName.lowercase(Locale.ROOT)
            return SENSITIVE_PACKAGE_TOKENS.any { it in lower }
        }
    }
}
