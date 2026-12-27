package com.wangzan101.mika.core.screen.words

import com.wangzan101.mika.core.model.digitsToAscii
import com.wangzan101.mika.core.screen.uistate.Hant
import java.text.Normalizer

/**
 * 拿界面上的字(按钮名、提示语、网页文字、短信)和词表比之前的统一规整,只用来比对,不用来显示。
 * 各处不再自己拼「去空白 + 小写」:规整不一样,同一个词在这里认、在那里不认(「後退」「已達上限」「ＯＫ」)。
 * [UiWords] 里的词登记时过的是同一个函数,所以两边总对得上。
 */
object UiText {
    /**
     * 合成字符归一(越南语的声调可能拆开写)→ 全角英数标点换半角 → 繁体换简体 → 各种文字的数字换成 ASCII →
     * 小写 → 同一个字母的几种写法并成一种 → 空白并成一个空格、去掉首尾。
     */
    fun fold(text: String): String {
        if (text.isEmpty()) return text
        val nfc = if (Normalizer.isNormalized(text, Normalizer.Form.NFC)) text else Normalizer.normalize(text, Normalizer.Form.NFC)
        val lowered = Hant.fold(nfc).digitsToAscii().lowercase()
        val out = StringBuilder(lowered.length)
        var space = false
        for (c in lowered) {
            val x = letter(c) ?: continue
            if (x.isWhitespace()) { space = out.isNotEmpty(); continue }
            if (space) { out.append(' '); space = false }
            out.append(x)
        }
        return out.toString()
    }

    /** [fold] 之后再去掉全部空白:「请下载 App 继续」和「请下载App继续」一样认。 */
    fun compact(text: String): String = fold(text).filterNot(Char::isWhitespace)

    /** 一个字规整成什么;null = 去掉(看不见的排版符、阿拉伯文的元音符号和拉长符)。 */
    private fun letter(c: Char): Char? = when {
        c in '\uFF01'..'\uFF5E' -> (c - 0xFEE0).lowercaseChar()
        c == '\u3000' -> ' '
        // 土耳其语:İ 小写后多出来的上点去掉,ı 和 i 不分(大写的 KALDIR 和小写的 kaldır 才对得上)
        c == '\u0307' -> null
        c == 'ı' -> 'i'
        c == 'ё' -> 'е'
        // 阿拉伯文、波斯文、维吾尔文里同一个字母的几种码位
        c == 'ي' || c == 'ى' -> 'ی'
        c == 'ك' -> 'ک'
        c == 'أ' || c == 'إ' || c == 'آ' -> 'ا'
        c == '\u0640' || c in '\u064B'..'\u0652' -> null
        Character.getType(c) == Character.FORMAT.toInt() -> null
        else -> c
    }
}
