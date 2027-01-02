package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ExecutionWindowTest {
    /** 此刻在窗口里:下一次可执行的时刻就是现在。 */
    private fun isWithinExecutionWindow(windows: List<ExecutionWindow>, zone: String, atMs: Long) =
        nextExecutionWindowAt(windows, zone, atMs) == atMs

    @Test fun deepSeekPresetAvoidsWeekdayPeakAndUsesWeekends() {
        val windows = DEEPSEEK_OFF_PEAK_WINDOWS
        fun at(text: String) = Instant.parse(text).toEpochMilli()

        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T00:59:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T01:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T03:59:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T04:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T06:00:00Z")))
        assertFalse(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T09:59:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-02T10:00:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-07T01:00:00Z")))
        assertTrue(isWithinExecutionWindow(windows, "UTC", at("2026-11-08T06:00:00Z")))
        assertEquals(at("2026-11-02T04:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-02T01:00:00Z")))
    }

    @Test fun customWindowCrossesMidnightAndResumesAtNextOpening() {
        val windows = listOf(ExecutionWindow(22 * 60, 2 * 60))
        fun at(text: String) = Instant.parse(text).toEpochMilli()

        assertEquals(at("2026-11-06T22:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-06T21:00:00Z")))
        assertEquals(at("2026-11-06T23:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-06T23:00:00Z")))
        assertEquals(at("2026-11-07T01:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-07T01:00:00Z")))
        assertEquals(at("2026-11-07T22:00:00Z"), nextExecutionWindowAt(windows, "UTC", at("2026-11-07T02:00:00Z")))
    }

    @Test fun repeatedHourUsesBothOccurrencesOfAnExecutionWindow() {
        val zone = "America/New_York"
        fun at(time: String) = Instant.parse("2026-11-01T${time}:00Z").toEpochMilli()
        val secondTen = at("06:10") // 当地第二次 01:10
        val early = listOf(ExecutionWindow(60, 90))
        val late = listOf(ExecutionWindow(90, 120))
        assertEquals(at("06:30"), nextExecutionWindowAt(late, zone, secondTen))
        assertEquals(secondTen, nextExecutionWindowAt(early, zone, secondTen))
        assertEquals(at("06:00"), nextExecutionWindowAt(early, zone, at("05:30")))
        assertEquals(at("05:45"), nextExecutionWindowAt(late, zone, at("05:45")))
    }

    @Test fun fallBackCanReopenAnOvernightWindowAtTheTransition() {
        val windows = listOf(ExecutionWindow(23 * 60, 90, days = listOf(6)))
        val firstAfterClose = Instant.parse("2026-11-01T05:45:00Z").toEpochMilli()
        val secondOpening = Instant.parse("2026-11-01T06:00:00Z").toEpochMilli()
        assertEquals(secondOpening, nextExecutionWindowAt(windows, "America/New_York", firstAfterClose))
    }

    @Test fun dstGapSkipsNonExecutableOpening() {
        val windows = listOf(ExecutionWindow(2 * 60 + 30, 3 * 60))
        val at = Instant.parse("2026-03-08T05:00:00Z").toEpochMilli()

        val next = nextExecutionWindowAt(windows, "America/New_York", at)

        assertEquals(Instant.parse("2026-03-09T06:30:00Z").toEpochMilli(), next)
        assertTrue(isWithinExecutionWindow(windows, "America/New_York", next))
    }

    @Test fun springGapDoesNotMoveTheWholeWindowIntoTheNextHour() {
        val due = Instant.parse("2026-03-08T07:10:00Z").toEpochMilli() // 当地 03:10
        val plan = TriggerDefinition(
            "once", "thread", "check", due,
            executionWindowZone = "America/New_York",
            executionWindows = listOf(customExecutionWindow("02:10", "02:40")),
        )

        assertEquals(Instant.parse("2026-03-09T06:10:00Z").toEpochMilli(), plan.executionAtOrAfter(due))
    }

    @Test fun springGapClipsOnlyTheMissingPartOfTheWindow() {
        val zone = "America/New_York"
        fun at(text: String) = Instant.parse(text).toEpochMilli()
        val jump = at("2026-03-08T07:00:00Z") // 01:59 后直接到 03:00
        val startsInGap = listOf(customExecutionWindow("02:30", "03:15"))
        val endsInGap = listOf(customExecutionWindow("01:30", "02:30"))

        assertEquals(jump, nextExecutionWindowAt(startsInGap, zone, jump - 1))
        assertEquals(jump - 1, nextExecutionWindowAt(endsInGap, zone, jump - 1))
        assertEquals(at("2026-03-09T05:30:00Z"), nextExecutionWindowAt(endsInGap, zone, jump))
    }

    @Test fun weeklyWindowCanSkipOneSundayInTheSpringGap() {
        val sundays = listOf(ExecutionWindow(130, 160, days = listOf(7)))
        val afterClose = Instant.parse("2026-03-01T08:00:00Z").toEpochMilli()

        val next = nextExecutionWindowAt(sundays, "America/New_York", afterClose)

        assertEquals(Instant.parse("2026-03-15T06:10:00Z").toEpochMilli(), next)
    }

    @Test fun previewShowsDeferredIntervalRunsRatherThanRawTriggerTimes() {
        val start = Instant.parse("2026-11-06T08:00:00Z").toEpochMilli()
        val plan = TriggerDefinition(
            "interval", "thread", "check", start, intervalMs = 3_600_000,
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(9 * 60, 10 * 60)),
        )

        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(plan, start, 2).map { Instant.ofEpochMilli(it).toString() },
        )
    }

    @Test fun upcomingKeepsPendingCalendarAndIntervalRunsUntilTheirWindowOpens() {
        val due = Instant.parse("2026-11-06T08:00:00Z").toEpochMilli()
        val window = listOf(ExecutionWindow(9 * 60, 10 * 60))
        val interval = TriggerDefinition(
            "interval", "thread", "check", due, intervalMs = 6 * 3_600_000,
            executionWindowZone = "UTC", executionWindows = window,
        )
        val calendar = TriggerDefinition(
            "calendar", "thread", "check", due, calendarTime = "08:00", calendarZone = "UTC",
            executionWindowZone = "UTC", executionWindows = window,
        )

        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(interval, Instant.parse("2026-11-06T09:00:00Z").toEpochMilli(), 2).map { Instant.ofEpochMilli(it).toString() },
        )
        assertEquals(
            listOf("2026-11-06T09:00:00Z", "2026-11-07T09:00:00Z"),
            upcoming(calendar, Instant.parse("2026-11-06T08:30:00Z").toEpochMilli(), 2).map { Instant.ofEpochMilli(it).toString() },
        )
    }

    @Test fun upcomingOneShotNeverReturnsAPastDeferredRun() {
        val plan = TriggerDefinition(
            "once", "thread", "check", Instant.parse("2026-11-06T08:00:00Z").toEpochMilli(),
            executionWindowZone = "UTC", executionWindows = listOf(ExecutionWindow(9 * 60, 10 * 60)),
        )

        assertEquals(
            listOf("2026-11-06T09:30:00Z"),
            upcoming(plan, Instant.parse("2026-11-06T09:30:00Z").toEpochMilli(), 1).map { Instant.ofEpochMilli(it).toString() },
        )
        assertEquals(
            listOf("2026-11-07T09:00:00Z"),
            upcoming(plan, Instant.parse("2026-11-06T10:30:00Z").toEpochMilli(), 1).map { Instant.ofEpochMilli(it).toString() },
        )
    }
}
