package com.wangzan101.mika.core.safety.gate

/**
 * 认「这是一笔钱」的唯一一处:币种符号按 Unicode 的货币符号类认(¥ ￥ $ ＄ € £ ₩ ₹ ₽ ……),不逐个列。
 * 付款闸、金额复核、回答核查、打码都用这里的写法;要多认一种写法改这里,别在各处再写一份 `[¥$]`。
 */
object CurrencyMarks {
    /** 正则里的一个币种符号(可以放进字符类)。 */
    const val SYMBOL = "\\p{Sc}"

    /**
     * 带币种的金额:符号在前(¥39.90、$ 5)、符号在后(39,90 € 里的「90 €」、5₽),或数后面跟「元」。
     * 符号后面还跟着数时它是后一个数的(「×3 ¥25」是 25,不是 3)。
     * 数在第 1 组或第 2 组,用 [value] 取。
     */
    val AMOUNT = Regex("$SYMBOL\\s*(\\d+(?:\\.\\d+)?)|(\\d+(?:\\.\\d+)?)\\s*(?:$SYMBOL(?!\\s*\\d)|元)")

    /** [AMOUNT] 的一次命中里的数。 */
    fun value(m: MatchResult): String = m.groupValues[1].ifEmpty { m.groupValues[2] }
}
