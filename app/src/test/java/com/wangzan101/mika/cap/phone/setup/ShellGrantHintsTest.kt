package com.wangzan101.mika.cap.phone.setup

import com.wangzan101.mika.R
import org.junit.Assert.assertEquals
import org.junit.Test

class ShellGrantHintsTest {
    /** 按厂商或品牌(大小写不论)取到点名开关的提示;认不出、读不到的走通用提示。 */
    @Test
    fun picksTheVendorHintByManufacturerOrBrandAndFallsBackToGeneric() {
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("OnePlus", "OnePlus"))
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("OPPO", "OPPO"))
        assertEquals(R.string.rec_hint_oplus, ShellGrantHints.hintFor("realme", "realme"))
        assertEquals(R.string.rec_hint_xiaomi, ShellGrantHints.hintFor("Xiaomi", "Redmi"))
        assertEquals(R.string.rec_hint_xiaomi, ShellGrantHints.hintFor("unknown", "POCO"))
        assertEquals(R.string.rec_hint_generic, ShellGrantHints.hintFor("Google", "google"))
        assertEquals(R.string.rec_hint_generic, ShellGrantHints.hintFor(null, null))
    }
}
