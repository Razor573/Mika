package com.wangzan101.mika.cap.phonedata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

class PhoneDataSupportTest {
    /** parseTime 取系统时区,测试里临时换成固定时区。 */
    private fun inZone(zone: String, block: (ZoneId) -> Unit) {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            block(ZoneId.of(zone))
        } finally {
            TimeZone.setDefault(original)
        }
    }

    private fun ms(local: String, zone: ZoneId) = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()

    /** from、to 给同一天的日期:范围是这一整天,当天中午在里面。 */
    @Test fun dateOnlyRangeOnOneDayCoversThatDay() = inZone("Asia/Shanghai") { zone ->
        val from = parseTime("2026-11-28")!!
        val to = parseTimeEnd("2026-11-28")!!
        assertEquals(ms("2026-11-28T00:00:00", zone), from)
        assertTrue("noon of 2026-11-28 is inside from..to", ms("2026-11-28T12:00:00", zone) in from..to)
        assertEquals("date-only end is the last millisecond of that day", ms("2026-11-29T00:00:00", zone) - 1, to)
        // 媒体库按秒比较:换成秒后是当天 23:59:59
        assertEquals(ms("2026-11-28T23:59:59", zone) / 1000, to / 1000)
    }

    /** 跨多天:11-01 到 11-30 包含 11-30 全天。 */
    @Test fun dateOnlyEndKeepsTheLastDayOfAMonthRange() = inZone("Asia/Shanghai") { zone ->
        val from = parseTime("2026-11-01")!!
        val to = parseTimeEnd(" 2026-11-30 ")!!
        assertTrue("2026-11-30 21:15 is inside from..to", ms("2026-11-30T21:15:00", zone) in from..to)
        assertTrue("2026-12-01 00:00 is outside from..to", ms("2026-12-01T00:00:00", zone) !in from..to)
    }

    /** 带时间的终点、时间戳照原样;认不出仍为 null。 */
    @Test fun endWithATimeIsUnchanged() = inZone("Asia/Shanghai") { zone ->
        assertEquals(ms("2026-11-28T08:00:00", zone), parseTimeEnd("2026-11-28T08:00"))
        assertEquals(ms("2026-11-28T08:00:30", zone), parseTimeEnd("2026-11-28 08:00:30"))
        assertEquals(ms("2026-11-28T00:00:00", zone), parseTimeEnd("2026-11-28T00:00"))
        assertEquals(ms("2026-11-28T09:00:00", zone), parseTimeEnd("2026-11-28T08:00:00+07:00"))
        assertEquals(1795852800000L, parseTimeEnd("1795852800000"))
        assertEquals(1795852800000L, parseTimeEnd("1795852800"))
        for (v in listOf("2026-11-28T08:00", "2026-11-28 08:00:30", "2026-11-28T08:00:00+07:00", "1795852800000", "1795852800"))
            assertEquals(v, parseTime(v), parseTimeEnd(v))
        assertNull(parseTimeEnd(null))
        assertNull(parseTimeEnd("  "))
        assertNull(parseTimeEnd("next friday"))
    }

    /** 夏令时切换日长 25 或 23 小时:终点仍是当天最后一毫秒,不按 24 小时算。 */
    @Test fun dateOnlyEndFollowsDaylightSavingDays() = inZone("America/New_York") { zone ->
        // 2026-11-01 02:00 退回 01:00,这一天 25 小时
        val autumn = parseTimeEnd("2026-11-01")!!
        assertEquals("end of the 25-hour day", ms("2026-11-02T00:00:00", zone) - 1, autumn)
        assertEquals(25 * 3_600_000L - 1, autumn - parseTime("2026-11-01")!!)
        assertTrue(ms("2026-11-01T23:30:00", zone) in parseTime("2026-10-31")!!..autumn)
        // 2026-03-08 02:00 跳到 03:00,这一天 23 小时
        val spring = parseTimeEnd("2026-03-08")!!
        assertEquals("end of the 23-hour day", ms("2026-03-09T00:00:00", zone) - 1, spring)
        assertEquals(23 * 3_600_000L - 1, spring - parseTime("2026-03-08")!!)
    }

    /** 全天日程存的是 UTC 零点:按 UTC 的日期读回,负时区也不会差一天。 */
    @Test fun allDayCalendarTimeUsesTheStoredUtcDate() {
        val ms = java.time.Instant.parse("2026-06-01T00:00:00Z").toEpochMilli()
        inZone("America/New_York") {
            assertEquals("2026-06-01", calendarTime(ms, allDay = true))
            assertEquals("2026-05-31 20:00:00", calendarTime(ms, allDay = false))
        }
        inZone("Asia/Shanghai") {
            assertEquals("2026-06-01", calendarTime(ms, allDay = true))
        }
    }

    private fun utc(date: String) = java.time.Instant.parse("${date}T00:00:00Z").toEpochMilli()

    /** 只改开始时间是挪时间:两小时的会挪完还是两小时。 */
    @Test fun movingTheStartKeepsTheEventLength() = inZone("Asia/Shanghai") { zone ->
        val old = EventTimes(ms("2026-12-31T15:00:00", zone), ms("2026-12-31T17:00:00", zone), allDay = false)
        val moved = eventTimes(parseTime("2026-12-31T16:00"), null, null, old)
        assertEquals(EventTimes(ms("2026-12-31T16:00:00", zone), ms("2026-12-31T18:00:00", zone), allDay = false), moved)
        val ended = eventTimes(parseTime("2026-12-31T16:00"), parseTime("2026-12-31T16:30"), null, old)
        assertEquals("a given end wins", ms("2026-12-31T16:30:00", zone), ended.end)
        assertEquals("nothing given, nothing written", EventTimes(null, null, allDay = false), eventTimes(null, null, null, old))
    }

    /** 全天日程只改日期、没再说一遍是全天:仍按全天存,日期不差一天,跨几天还是几天。 */
    @Test fun movingAnAllDayEventStaysAllDay() {
        val old = EventTimes(utc("2026-06-01"), utc("2026-06-04"), allDay = true)
        for (zone in listOf("Asia/Shanghai", "America/New_York")) inZone(zone) {
            assertEquals(zone, EventTimes(utc("2026-06-10"), utc("2026-06-13"), allDay = true), eventTimes(parseTime("2026-06-10"), null, null, old))
            assertEquals(zone, EventTimes(null, utc("2026-06-03"), allDay = true), eventTimes(null, parseTime("2026-06-03"), null, old))
        }
    }

    /** 新建、或在全天和非全天之间换:没给结束时间时按默认长度。 */
    @Test fun newOrRetypedEventsGetTheDefaultLength() = inZone("America/New_York") { zone ->
        val at = ms("2026-12-31T16:00:00", zone)
        assertEquals(EventTimes(at, at + 3_600_000L, allDay = false), eventTimes(at, null, null, null))
        // 2026-11-01 这一天 25 小时:全天事件仍是整整一天
        val day = EventTimes(utc("2026-11-01"), utc("2026-11-02"), allDay = true)
        assertEquals(day, eventTimes(parseTime("2026-11-01"), null, true, null))
        assertEquals(day, eventTimes(parseTime("2026-11-01"), null, true, EventTimes(at, at + 7_200_000L, allDay = false)))
        assertEquals(EventTimes(at, at + 3_600_000L, allDay = false), eventTimes(at, null, false, day))
    }
}
