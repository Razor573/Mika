package com.wangzan101.mika.cap.phone.setup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPageDriverTest {
    /** 设置页上的字和要找的名字比:整段相同才算,首尾空白和大小写不计;只是包含不算(「无线调试」不是「启用无线调试」)。 */
    @Test fun labelsMatchWholeTextIgnoringCaseAndPadding() {
        val labels = setOf("Developer options", "无线调试")
        assertTrue(" developer Options ".isLabel(labels))
        assertTrue("无线调试".isLabel(labels))
        assertFalse("启用无线调试".isLabel(labels))
        assertFalse((null as CharSequence?).isLabel(labels))
    }
}
