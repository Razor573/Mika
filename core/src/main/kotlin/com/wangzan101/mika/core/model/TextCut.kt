package com.wangzan101.mika.core.model

/**
 * 按 UTF-16 单元截到至多 [max] 个,不把一个字符切成两半:emoji 等增补字符是一对代理、占两个单元,切点落在中间时退一格——
 * 半个代理发请求、落盘前编码成 UTF-8 是 `3F`,模型和用户看到的都是问号。退了会空([max] 为 1、开头就是 emoji)时不退。
 */
fun String.takeWhole(max: Int): String = substring(0, wholeEnd(0, max))

/** 从 [from] 起、至多 [max] 个单元的终点(不含);切点落在一对代理中间时退一格(见 [takeWhole])。 */
fun String.wholeEnd(from: Int, max: Int): Int {
    val end = from + max.coerceIn(0, (length - from).coerceAtLeast(0))
    return if (end - 1 > from && end < length && this[end - 1].isHighSurrogate() && this[end].isLowSurrogate()) end - 1 else end
}

/** 取末尾至多 [max] 个 UTF-16 单元,起点落在一对代理中间时进一格(与 [takeWhole] 对称)。 */
fun String.takeLastWhole(max: Int): String {
    val start = length - max.coerceIn(0, length)
    val whole = if (start in 1 until length && this[start].isLowSurrogate() && this[start - 1].isHighSurrogate()) start + 1 else start
    return substring(whole)
}

/**
 * 开头的一个字,整个取:emoji(一对代理)、带组合记号或变体的字不拆开。取首字当头像、缩写时用它——
 * [takeWhole] 在上限为 1、开头就是 emoji 时不退格,给出来的是半个字符。空串为空。
 */
fun String.firstWhole(): String {
    if (isEmpty()) return ""
    val chars = java.text.BreakIterator.getCharacterInstance()
    chars.setText(this)
    val end = chars.next()
    return substring(0, if (end == java.text.BreakIterator.DONE) length else end)
}
