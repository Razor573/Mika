package com.wangzan101.mika.diag

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

/** MikaLog and logcat both omit the year. A short search window can span New Year. */
internal class DiagLogWindow(now: Long, hours: Int, private val zone: ZoneId = ZoneId.systemDefault()) {
    val range = (now - hours * 3_600_000L)..now
    private val years = year(range.first)..year(now)
    private fun year(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).year

    data class Line(val raw: String, val timestamp: String, val level: String)

    fun entries(lines: List<String>): List<Line> {
        var current: Line? = null
        return lines.mapNotNull { raw ->
            val match = header.find(raw)
            if (match == null) {
                // Only indented stack frames inherit the preceding record's timestamp.
                if (raw.startsWith("    at ") || raw.startsWith("\tat ")) return@mapNotNull current?.copy(raw = raw)
                current = null
                return@mapNotNull null
            }
            val (stamp, level) = match.destructured
            current = if (years.any { year ->
                    try {
                        LocalDateTime.parse("$year-$stamp", format).atZone(zone).toInstant().toEpochMilli() in range
                    } catch (_: DateTimeParseException) {
                        false
                    }
                }) Line(raw, stamp, level) else null
            current
        }
    }

    private companion object {
        val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS", Locale.US).withResolverStyle(ResolverStyle.STRICT)
        val header = Regex("""^(\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3})\s+(?:\d+\s+\d+\s+)?([WEVDIF])[/\s]""")
    }
}
