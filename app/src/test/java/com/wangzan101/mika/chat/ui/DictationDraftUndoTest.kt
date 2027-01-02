package com.wangzan101.mika.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DictationDraftUndoTest {
    @Test fun restoresOnlyTheAppendedUtterance() {
        val undo = DictationDraftUndo("已有草稿", "你好", "嗯你好")
        assertEquals("已有草稿嗯你好", undo.restore("已有草稿你好"))
        assertNull(undo.restore("你好"))
        assertNull(undo.restore("已有草稿你好！"))
        assertEquals("Hi um there", DictationDraftUndo("Hi", "there", "um there").restore("Hi there"))
    }
}
