package com.wangzan101.mika.core.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test fun cleanDropsWhatCannotBeInANameAndKeepsTheRest() {
        assertEquals("季度 报表 (1).csv", FileNames.clean("季度 报表 (1).csv", "file"))
        assertEquals("etcpasswd", FileNames.clean("../etc/passwd", "file"))
        assertEquals("passwd", FileNames.clean("../etc/passwd", "file", separators = FileNames.Separators.LastSegment))
        assertEquals("invoicefdp.exe", FileNames.clean("invoice\u202efdp.exe", "file"))
        assertEquals("hidden", FileNames.clean(" .hidden. ", "file"))
        assertEquals("file", FileNames.clean("/..\u0001", "file"))
        assertEquals("a:b.txt", FileNames.clean("a:b.txt", "file"))
        assertEquals("a_b.txt", FileNames.clean("a:b.txt", "file", reserved = true))
    }

    @Test fun fitKeepsTheExtensionAndWholeCharacters() {
        assertEquals("short.txt", FileNames.fit("short.txt"))
        val cjk = FileNames.fit("名".repeat(200) + ".txt")
        assertTrue(cjk.endsWith(".txt") && cjk.toByteArray().size <= FileNames.MAX_BYTES)
        assertEquals("abc.d", FileNames.fit("abcdefgh.d", maxChars = 5))
        // 切点落在 emoji 中间:整个不要,不留半个
        assertEquals("a".repeat(233) + ".txt", FileNames.fit("a".repeat(233) + "\uD83D\uDE00.txt"))
        assertEquals("", FileNames.fit("\uD83D\uDE00\uD83D\uDE00", maxBytes = 3))
    }

    @Test fun sameNameGetsANumberBeforeTheExtensionWithinTheLimit() {
        assertEquals("a.csv", FileNames.numbered("a.csv", 1))
        assertEquals("a (2).csv", FileNames.numbered("a.csv", 2))
        assertEquals("README (3)", FileNames.numbered("README", 3))
        assertEquals("a (3).txt", FileNames.unique("a.txt") { it in setOf("a.txt", "a (2).txt") })
        val long = FileNames.numbered("界".repeat(84) + ".txt", 2)
        assertTrue(long.endsWith(" (2).txt") && long.toByteArray().size <= FileNames.FS_MAX_BYTES)
    }

    @Test fun extensionIsAddedOnlyWhenMissing() {
        assertEquals("IMG_1234.jpg", FileNames.withExtension("IMG_1234", "jpg"))
        assertEquals("a.png", FileNames.withExtension("a.png", "jpg"))
        assertEquals("README", FileNames.withExtension("README", null))
    }
}
