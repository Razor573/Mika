package com.wangzan101.mika.cap.phone.a11y

/**
 * 在光标处打字后整个输入框该是什么。[TextInput.typeField] 写的是整框的字并按整框读回核对,
 * 「接着打」(键盘语义,原有的字留着)先在这里算出打完后的整框文字,再交给它。
 */
internal object TextInsertion {
    /** [text]:打完后整框的字;[caret]:打完后光标该在的位置;[atEnd]:光标就在末尾(整框写入后光标本来就落在末尾,不用再摆)。 */
    data class Planned(val text: String, val caret: Int) {
        val atEnd: Boolean get() = caret == text.length
    }

    /**
     * 把 [typed] 打进 [before] 的选区 [selStart]..[selEnd](两个一样就是光标,选中了一段则替换那一段)。
     * 读不到选区(-1)或选区超出文字范围时接在末尾。
     */
    fun at(before: String, selStart: Int, selEnd: Int, typed: String): Planned {
        val from = minOf(selStart, selEnd)
        val to = maxOf(selStart, selEnd)
        if (from < 0 || to > before.length) return Planned(before + typed, before.length + typed.length)
        return Planned(before.replaceRange(from, to, typed), from + typed.length)
    }
}
