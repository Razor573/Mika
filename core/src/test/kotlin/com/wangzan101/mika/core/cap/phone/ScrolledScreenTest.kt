package com.wangzan101.mika.core.cap.phone

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** phone_collect 滚动结果带整屏时直接当下一屏的读取用;差异、截断、没动、没元素都回 null 照旧再读。 */
class ScrolledScreenTest {
    private fun scroll(changed: Boolean = true, full: Boolean = true, truncated: Boolean = false, elements: Boolean = true): JsonObject =
        buildJsonObject {
            put("ok", true)
            put("changed", changed)
            putJsonObject("screen") {
                put("snapshotId", "s2")
                put("currentApp", "org.example.mail")
                put("full", full)
                putJsonArray("elements") {
                    if (elements) add(buildJsonObject { put("ref", "e1"); put("name", "Inbox row 7") })
                }
                put("truncated", truncated)
                putJsonArray("visibleText") { add(buildJsonObject { put("text", "only in OCR") }) }
            }
        }

    @Test fun fullScreenAfterARealScrollIsUsedAsTheNextRead() {
        val read = ScrolledScreen.asRead(scroll())!!
        assertEquals(JsonPrimitive(true), read["ok"])
        assertEquals(JsonPrimitive("org.example.mail"), read["currentApp"])
        assertEquals(scroll()["screen"]!!.let { (it as JsonObject)["elements"] }, read["elements"])
        assertEquals("visibleText 一起带过去", scroll()["screen"]!!.let { (it as JsonObject)["visibleText"] }, read["visibleText"])
    }

    @Test fun aFullScreenThatChangedDuringReadIsReadAgain() {
        val result = scroll()
        val screen = result.getValue("screen") as JsonObject
        val unstable = JsonObject(screen + ("screenChangedDuringRead" to JsonPrimitive(true)))
        assertNull(ScrolledScreen.asRead(JsonObject(result + ("screen" to unstable))))
    }

    @Test fun everythingElseStillReadsAgain() {
        assertNull("滚动没动", ScrolledScreen.asRead(scroll(changed = false)))
        assertNull("只有差异", ScrolledScreen.asRead(scroll(full = false)))
        assertNull("截断", ScrolledScreen.asRead(scroll(truncated = true)))
        assertNull("没有元素", ScrolledScreen.asRead(scroll(elements = false)))
        assertNull("滚动失败", ScrolledScreen.asRead(JsonObject(scroll() + ("ok" to JsonPrimitive(false)))))
        assertNull("没带画面", ScrolledScreen.asRead(JsonObject(scroll() - "screen")))
    }
}
