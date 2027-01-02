package com.wangzan101.mika.diag

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagLogWindowTest {
    @Test fun respectsCutoffAcrossNewYearForMikaLogAndLogcat() {
        val now = Instant.parse("2026-01-01T00:30:00Z").toEpochMilli()
        val window = DiagLogWindow(now, 1, ZoneOffset.UTC)
        val kept = window.entries(listOf(
            "12-31 23:29:59.999 E/Old: expired", "    at expired",
            "12-31 23:30:00.000 W/Edge: included", "    at edge",
            "01-01 00:29:00.000  123  234 E Service: recent",
            "01-01 00:30:00.001 E/Future: excluded", "bad line",
        ))
        assertEquals(listOf("W", "W", "E"), kept.map { it.level })
        assertEquals("    at edge", kept[1].raw)
    }
}
