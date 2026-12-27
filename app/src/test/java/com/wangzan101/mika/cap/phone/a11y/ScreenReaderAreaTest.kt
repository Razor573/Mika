package com.wangzan101.mika.cap.phone.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 裁到屏幕内后面积为 0 的节点不算当前画面上的内容([ScreenReader.hasArea]):
 * 它的字不进 texts、节点不进窗口树;有面积的照旧,元素表另外要求最小尺寸。
 * 坐标是 clip 之后的像素值(clip 把完全在屏幕外的框设成空框 0,0,0,0)。
 */
class ScreenReaderAreaTest {
    @Test fun emptyRectAfterClipIsOffScreen() {
        assertFalse(ScreenReader.hasArea(0, 0, 0, 0))
    }

    @Test fun zeroWidthOrZeroHeightIsOffScreen() {
        // 被屏幕边裁成一条线:列表滚出去的一行、收起的输入框
        assertFalse(ScreenReader.hasArea(0, 2337, 1080, 2337))
        assertFalse(ScreenReader.hasArea(540, 100, 540, 400))
    }

    @Test fun invertedRectIsOffScreen() {
        assertFalse(ScreenReader.hasArea(100, 200, 90, 300))
        assertFalse(ScreenReader.hasArea(100, 200, 300, 150))
    }

    @Test fun anyPositiveAreaStaysOnScreen() {
        // 1 像素宽高也算在画面上(只是太小拿不到元素编号,那是 MIN_SIZE 管的)
        assertTrue(ScreenReader.hasArea(0, 0, 1, 1))
        assertTrue(ScreenReader.hasArea(26, 703, 974, 774))
        assertTrue(ScreenReader.hasArea(0, 2300, 1080, 2340))
    }
}
