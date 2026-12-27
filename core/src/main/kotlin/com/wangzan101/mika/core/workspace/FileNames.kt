package com.wangzan101.mika.core.workspace

import com.wangzan101.mika.core.model.takeWhole

/**
 * 文件名的清洗、截短、重名加序号、补扩展名:别人给的名字(网页、渠道、分享进来的文件、模型)落成文件前都走这里。
 * 各处只说自己的上限和兜底名,规则只有这一套。
 */
object FileNames {
    /** 文件名上限 255 字节(UTF-8);平时截到 240,留出加「 (n)」序号的余地。 */
    const val MAX_BYTES = 240
    const val FS_MAX_BYTES = 255

    /** 名字里带路径分隔符时:[Drop] 去掉分隔符、各段连在一起;[LastSegment] 只留最后一段(名字本来就可能是一条路径,如下载)。 */
    enum class Separators { Drop, LastSegment }

    /** 系统公共目录(FAT 规则)不认的字符。 */
    private const val RESERVED = ":*?\"<>|"
    private const val MAX_EXT_BYTES = 32

    /**
     * 清洗成单个文件名:去掉路径分隔符、控制字符与格式字符(改写方向、零宽等,见 [SandboxPaths.hiddenChar]),
     * 去掉首尾空白和首尾的点,中文、空格照留;[reserved] 为 true 时把 `:*?"<>|` 换成下划线(要进系统公共目录的名字)。
     * 什么都不剩时用 [fallback]。长度另由 [fit] 管。
     */
    fun clean(raw: String, fallback: String, separators: Separators = Separators.Drop, reserved: Boolean = false): String {
        val text = if (separators == Separators.LastSegment) raw.substringAfterLast('/').substringAfterLast('\\') else raw
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (cp == '/'.code || cp == '\\'.code || SandboxPaths.hiddenChar(cp)) continue
            if (reserved && cp < 0x80 && cp.toChar() in RESERVED) sb.append('_') else sb.appendCodePoint(cp)
        }
        return sb.toString().trim().trimStart('.').trimEnd('.').trim().ifEmpty { fallback }
    }

    /**
     * 按 UTF-8 字节数(和可选的字数,按码点算)截短,保留扩展名(扩展名本身太长时不保留),不劈开字符。
     * [suffix] 接在扩展名之前(重名序号),给了就一定带上。
     */
    fun fit(name: String, maxBytes: Int = MAX_BYTES, maxChars: Int = Int.MAX_VALUE, suffix: String = ""): String {
        if (suffix.isEmpty() && bytes(name) <= maxBytes && chars(name) <= maxChars) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0) name.substring(dot) else ""
        val keepExt = ext.isNotEmpty() && bytes(ext) <= MAX_EXT_BYTES &&
            chars(ext) + chars(suffix) < maxChars && bytes(ext) + bytes(suffix) < maxBytes
        val tail = if (keepExt) suffix + ext else suffix
        val base = if (keepExt) name.substring(0, dot) else name
        val roomBytes = (maxBytes - bytes(tail)).coerceAtLeast(0)
        val roomChars = (if (maxChars == Int.MAX_VALUE) Int.MAX_VALUE else maxChars - chars(tail)).coerceAtLeast(0)
        // 一个 UTF-16 单元至少 1 字节、一个码点至多 2 个单元:先一刀截到上界,再一格一格退到放得下
        var cut = base.takeWhole(minOf(base.length.toLong(), roomBytes.toLong(), roomChars * 2L).toInt())
        while (cut.isNotEmpty() && (bytes(cut) > roomBytes || chars(cut) > roomChars)) cut = cut.takeWhole(cut.length - 1)
        // takeWhole 在只剩一个单元时不退格:剩下的半个代理去掉
        if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
        return (if (suffix.isEmpty()) cut else cut.trimEnd()) + tail
    }

    /** 「a.csv」→「a (2).csv」,没有扩展名的直接加在后面;[n] 不大于 1 时原样返回。加了序号也不超过 [maxBytes]。 */
    fun numbered(name: String, n: Int, maxBytes: Int = FS_MAX_BYTES, maxChars: Int = Int.MAX_VALUE): String =
        if (n <= 1) name else fit(name, maxBytes, maxChars, suffix = " ($n)")

    /** [name] 被占([taken])时依次试「name (2).ext」「name (3).ext」……,返回第一个没被占的。 */
    fun unique(name: String, maxBytes: Int = FS_MAX_BYTES, maxChars: Int = Int.MAX_VALUE, taken: (String) -> Boolean): String {
        var n = 1
        while (true) {
            val candidate = numbered(name, n, maxBytes, maxChars)
            if (!taken(candidate)) return candidate
            n += 1
        }
    }

    /** 名字里没有「.」时接上扩展名 [ext];已有扩展名或 [ext] 为空时原样返回。 */
    fun withExtension(name: String, ext: String?): String = if ('.' in name || ext.isNullOrBlank()) name else "$name.$ext"

    private fun bytes(t: String) = t.toByteArray(Charsets.UTF_8).size
    private fun chars(t: String) = t.codePointCount(0, t.length)
}
