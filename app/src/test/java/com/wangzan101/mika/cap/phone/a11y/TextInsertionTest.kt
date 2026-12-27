package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInsertionTest {
    @Test
    fun `typing at the caret keeps the text on both sides`() {
        val p = TextInsertion.at("hello world", 5, 5, ",")
        assertEquals("hello, world", p.text)
        assertEquals(6, p.caret)
        assertFalse(p.atEnd)
    }

    @Test
    fun `typing over a selection replaces only the selected part whichever way it was selected`() {
        assertEquals(TextInsertion.Planned("hi world", 2), TextInsertion.at("hello world", 0, 5, "hi"))
        assertEquals(TextInsertion.Planned("hi world", 2), TextInsertion.at("hello world", 5, 0, "hi"))
    }

    @Test
    fun `an unknown or out of range selection appends`() {
        for ((s, e) in listOf(-1 to -1, 3 to 99, -1 to 2)) {
            val p = TextInsertion.at("abc", s, e, "d")
            assertEquals("abcd", p.text)
            assertTrue(p.atEnd)
        }
    }

    @Test
    fun `an empty field takes the typed text as is`() {
        assertEquals(TextInsertion.Planned("abc", 3), TextInsertion.at("", 0, 0, "abc"))
    }
}
