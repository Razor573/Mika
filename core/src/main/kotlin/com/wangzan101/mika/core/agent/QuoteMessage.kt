package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.takeWhole

/**
 * 用户的话里引用了前面的一条消息时怎么写:话的最前面一行标明引的是谁的话(固定的英文,模型一看就懂;对话页认这一行),
 * 接着每行以「> 」开头的是引的内容,空一行后是用户这次说的话。例如
 * ```
 * > [Quoting your earlier reply]
 * > 明天上午有小雨……
 *
 * 那要带伞吗
 * ```
 * 这句话原样存进对话、交给任务(新任务、插话都一样),模型看到的就是这样;对话页据此把引的内容画成气泡上方一小块淡色。
 * 引的那一段:语言提示和回答的语言检查不算;记忆、技能的引文只在引的是用户自己说过的话时算(见 [UserWords])。旧对话里的话没有这一行,照原样显示。
 */
object QuoteMessage {
    /** 引的是谁的话:Mika 的回答,还是用户自己说过的话。 */
    enum class From(val header: String) {
        Mika("> [Quoting your earlier reply]"),
        You("> [Quoting my earlier message]"),
    }

    /** 引的内容最多交给模型这么多字,多的截掉、末尾加「…」。 */
    const val MAX_CHARS = 1000

    /** 多段编号格式里「> 1. 原文」的序号行;批注行的前缀。 */
    private val ITEM = Regex("(\\d+)\\. (.*)")
    private const val NOTE_MARK = "批注："

    data class Quote(val from: From, val text: String)

    /** 拆开的一句话:[quote] 是引的那条(没引为 null),[words] 是用户这次说的话(没引时是原话)。 */
    data class Parsed(val quote: Quote?, val words: String)

    /** 同一条回复里选中的一段引文:[text] 是引的原文,[note] 是用户给这段写的批注(没有就是空串)。 */
    data class AnnotatedQuote(val text: String, val note: String = "")

    /** 同一条回复里选中的多段引文(也可能只有一段)。 */
    data class Quotes(val from: From, val items: List<AnnotatedQuote>)

    /** 拆开的一句话:[quotes] 是多段引文(没引为 null),[words] 是用户这次说的话。 */
    data class ParsedQuotes(val quotes: Quotes?, val words: String)

    /** 引的内容:去掉首尾空白,超过 [max] 截断加「…」。 */
    fun clip(text: String, max: Int = MAX_CHARS): String {
        val t = text.trim()
        return if (t.length <= max) t else t.takeWhole(max).trimEnd() + "…"
    }

    /**
     * 引用在前,话在后;没有引用或引的内容是空的时就是原话。引的内容按 [max] 截(用户在输入框引一条是 [MAX_CHARS];
     * 前台把一件任务的完整结果交给另一件时不截)。
     */
    fun compose(quote: Quote?, words: String, max: Int = MAX_CHARS): String {
        val body = quote?.let { clip(it.text, max) }?.takeIf { it.isNotEmpty() } ?: return words
        val block = (listOf(quote.from.header) + body.lines().map { if (it.isBlank()) ">" else "> $it" }).joinToString("\n")
        return if (words.isEmpty()) block else "$block\n\n$words"
    }

    /**
     * 多段引用在前,话在后:只有一段且没有批注时走旧的单条格式(与 [compose] 的旧版逐字节一致);
     * 否则写成编号块——每段一行「> 序号. 原文」,多行引文的续行和批注缩进 4 格,批注行以「批注：」开头。
     * 引文按 [max] 累计截断:前一段用剩的额度才给后一段。
     */
    fun compose(quotes: Quotes, words: String, max: Int = MAX_CHARS): String {
        val single = quotes.items.singleOrNull()
        if (single != null && single.note.isBlank()) {
            return compose(Quote(quotes.from, single.text), words, max)
        }
        var remaining = max
        val kept = mutableListOf<AnnotatedQuote>()
        for (item in quotes.items) {
            val t = item.text.trim()
            if (t.isEmpty()) continue
            if (remaining <= 0) break
            kept += AnnotatedQuote(clip(item.text, remaining), item.note.trim())
            remaining -= t.length
        }
        if (kept.isEmpty()) return words
        val block = buildString {
            append(quotes.from.header)
            var i = 0
            for (item in kept) {
                i++
                val lines = item.text.lines()
                append('\n').append("> ").append(i).append(". ").append(lines.first())
                for (l in lines.drop(1)) {
                    append('\n').append(if (l.isBlank()) ">" else ">    $l")
                }
                if (item.note.isNotBlank()) {
                    append('\n').append(">    ").append(NOTE_MARK).append(item.note)
                }
            }
        }
        return if (words.isEmpty()) block else "$block\n\n$words"
    }

    fun parse(text: String): Parsed {
        val lines = text.lines()
        val from = From.entries.firstOrNull { it.header == lines.firstOrNull()?.trim() } ?: return Parsed(null, text)
        var i = 1
        val quoted = mutableListOf<String>()
        while (i < lines.size && lines[i].startsWith(">")) {
            quoted += lines[i].removePrefix(">").removePrefix(" ")
            i++
        }
        return Parsed(Quote(from, quoted.joinToString("\n").trim()), lines.drop(i).joinToString("\n").trim())
    }

    /** 拆开的一句话:兼容旧的单条格式和多段编号格式。 */
    fun parseQuotes(text: String): ParsedQuotes {
        val lines = text.lines()
        val from = From.entries.firstOrNull { it.header == lines.firstOrNull()?.trim() }
            ?: return ParsedQuotes(null, text)
        val body = lines.drop(1)
        val itemLines = body.count { it.startsWith("> ") && ITEM.matches(it.substring(2)) }
        val hasNote = body.any {
            it.startsWith("> ") && it.substring(2).trimStart(' ').startsWith(NOTE_MARK)
        }
        // 只有一条、没有批注的行,可能是旧单条格式里首行恰好以「1. 」开头;按旧格式读,不丢那个序号。
        // 取舍:旧单条引用若内容本身就是编号列表(≥2 个「N. 」行),和新的多段编号格式逐字节相同,这里只能按多段读——序号当条目序号、列表文字保留;同理,引文自身以「批注：」开头的行也会被当成批注行。格式本身无歧义消解手段。
        if (itemLines < 2 && !hasNote) {
            val p = parse(text)
            return ParsedQuotes(p.quote?.let { Quotes(it.from, listOf(AnnotatedQuote(it.text))) }, p.words)
        }
        val items = mutableListOf<AnnotatedQuote>()
        var textLines = mutableListOf<String>()
        var note = ""
        var started = false
        var wordsFrom = -1
        for ((idx, line) in body.withIndex()) {
            when {
                line == ">" -> if (started) textLines += ""
                line.startsWith("> ") -> {
                    val rest = line.substring(2)
                    when {
                        ITEM.matches(rest) -> {
                            if (started) items += AnnotatedQuote(textLines.joinToString("\n").trim(), note)
                            textLines = mutableListOf(ITEM.matchEntire(rest)!!.groupValues[2])
                            note = ""
                            started = true
                        }
                        rest.startsWith(" ") -> {
                            val content = rest.trimStart(' ')
                            if (content.startsWith(NOTE_MARK)) note = content.removePrefix(NOTE_MARK)
                            else if (started) textLines += content
                        }
                        else -> {
                            wordsFrom = idx
                            break
                        }
                    }
                }
                else -> {
                    wordsFrom = idx
                    break
                }
            }
        }
        if (started) items += AnnotatedQuote(textLines.joinToString("\n").trim(), note)
        val words = if (wordsFrom >= 0) body.drop(wordsFrom).joinToString("\n").trim() else ""
        return ParsedQuotes(if (items.isEmpty()) null else Quotes(from, items), words)
    }

    /** 去掉引用后的话;没引用的原样返回。 */
    fun words(text: String): String = parse(text).words
}
