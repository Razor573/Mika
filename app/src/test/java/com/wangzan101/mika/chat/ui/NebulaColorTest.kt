package com.wangzan101.mika.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NebulaColorTest {
    private fun argb(r: Int, g: Int, b: Int, a: Int = 255) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun vividPixelsWinOverWhiteBackground() {
        // 白底上一块红:取红,不被白底冲淡
        val px = IntArray(100) { if (it < 30) argb(230, 40, 50) else argb(255, 255, 255) }
        val c = dominantColor(px)
        assertEquals(230, (c shr 16) and 0xFF)
        assertEquals(40, (c shr 8) and 0xFF)
    }

    @Test fun darkMonochromeIconIsLiftedSoTheBeamStaysVisible() {
        val c = dominantColor(IntArray(100) { argb(20, 20, 20) })
        assertTrue(((c shr 16) and 0xFF) >= 100)
    }

    @Test fun transparentIconFallsBackToGrey() {
        assertEquals(0xFF8A8A8A.toInt(), dominantColor(IntArray(10) { argb(255, 0, 0, a = 0) }))
    }
}
