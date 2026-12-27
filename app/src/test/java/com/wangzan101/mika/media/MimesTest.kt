package com.wangzan101.mika.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 按扩展名推 MIME 只有一处:系统的表先说了算,系统不认的由同一张补充表兜住,对每个调用处都一样。 */
class MimesTest {
    private val system: (String) -> String? = { mapOf("png" to "image/png", "mp3" to "audio/mpeg")[it] }

    @Test fun systemTableWinsAndTheSharedTableFillsWhatItLacks() {
        assertEquals("image/png", Mimes.ofName("a/b/shot.PNG", system))
        assertEquals("audio/mpeg", Mimes.ofExtension("Mp3", system))
        assertEquals("text/markdown", Mimes.ofName("notes.md", system))
        assertEquals("application/json", Mimes.ofName("data.JSON", system))
        // 系统认得的,以系统的为准
        assertEquals("text/x-markdown", Mimes.ofName("notes.md") { "text/x-markdown" })
    }

    @Test fun unknownOrMissingExtensionIsNull() {
        assertNull(Mimes.ofName("README", system))
        assertNull(Mimes.ofName("archive.zzz", system))
        assertNull(Mimes.ofExtension("", system))
    }
}
