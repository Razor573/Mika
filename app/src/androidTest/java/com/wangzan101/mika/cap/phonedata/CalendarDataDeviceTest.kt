package com.wangzan101.mika.cap.phonedata

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 改日历事件的时间,在系统日历库里核对存下的起止。用自建的本机日历,测完删掉。 */
@RunWith(AndroidJUnit4::class)
class CalendarDataDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver get() = context.contentResolver
    private var calendar = 0L

    @Before fun addCalendar() {
        for (p in listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, p)
        }
        calendar = ContentUris.parseId(resolver.insert(asSyncAdapter(Calendars.CONTENT_URI), ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, ACCOUNT); put(Calendars.ACCOUNT_TYPE, "LOCAL"); put(Calendars.OWNER_ACCOUNT, ACCOUNT)
            put(Calendars.NAME, ACCOUNT); put(Calendars.CALENDAR_DISPLAY_NAME, ACCOUNT)
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER); put(Calendars.VISIBLE, 1); put(Calendars.SYNC_EVENTS, 1)
        })!!)
    }

    @After fun removeCalendar() {
        resolver.delete(asSyncAdapter(ContentUris.withAppendedId(Calendars.CONTENT_URI, calendar)), null, null)
    }

    @Test fun movingTheStartKeepsTheLength() {
        val id = add { put(Events.DTSTART, at("2026-12-31T15:00")); put(Events.DTEND, at("2026-12-31T17:00")); put(Events.EVENT_TIMEZONE, ZoneId.systemDefault().id) }
        move(id, "2026-12-31T16:00")
        assertEquals(listOf(at("2026-12-31T16:00"), at("2026-12-31T18:00"), 0L), stored(id))
    }

    @Test fun movingAnAllDayEventKeepsTheDateAndDays() {
        val id = add { put(Events.DTSTART, day("2026-06-01")); put(Events.DTEND, day("2026-06-04")); put(Events.ALL_DAY, 1); put(Events.EVENT_TIMEZONE, "UTC") }
        move(id, "2026-06-10")
        assertEquals(listOf(day("2026-06-10"), day("2026-06-13"), 1L), stored(id))
    }

    /** 一次和整个系列是同一个 id:改时间明说不行、什么都不动,不把每一次都挪走;改名字照旧。 */
    @Test fun aRecurringEventIsNotMoved() {
        val id = add {
            put(Events.DTSTART, at("2026-12-31T15:00")); put(Events.DURATION, "PT2H"); put(Events.RRULE, "FREQ=WEEKLY;COUNT=4")
            put(Events.EVENT_TIMEZONE, ZoneId.systemDefault().id)
        }
        assertEquals("recurring_event", save(id, "start" to "2027-01-07T16:00")["error"]?.jsonPrimitive?.content)
        assertEquals("recurring_event", save(id, "all_day" to "true")["error"]?.jsonPrimitive?.content)
        assertEquals("true", save(id, "all_day" to "false")["ok"]?.jsonPrimitive?.content)
        assertEquals(listOf(at("2026-12-31T15:00"), 0L, 0L), stored(id))
        assertEquals("true", save(id, "title" to "$ACCOUNT renamed")["ok"]?.jsonPrimitive?.content)
    }

    private fun move(id: Long, start: String) {
        val r = save(id, "start" to start)
        assertEquals(r.toString(), "true", r["ok"]?.jsonPrimitive?.content)
    }

    private fun save(id: Long, field: Pair<String, String>) =
        CalendarData(context).save(JsonObject(mapOf("id" to JsonPrimitive(id.toString()), "fields" to JsonObject(mapOf(field.first to JsonPrimitive(field.second))))))

    private fun add(values: ContentValues.() -> Unit): Long =
        ContentUris.parseId(resolver.insert(Events.CONTENT_URI, ContentValues().apply { put(Events.CALENDAR_ID, calendar); put(Events.TITLE, ACCOUNT); values() })!!)

    private fun stored(id: Long): List<Long> =
        resolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), arrayOf(Events.DTSTART, Events.DTEND, Events.ALL_DAY), null, null, null)!!
            .use { it.moveToFirst(); listOf(it.getLong(0), it.getLong(1), it.getLong(2)) }

    private fun at(local: String) = LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun day(date: String) = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun asSyncAdapter(uri: android.net.Uri) = uri.buildUpon()
        .appendQueryParameter(android.provider.CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, ACCOUNT).appendQueryParameter(Calendars.ACCOUNT_TYPE, "LOCAL").build()

    private companion object { const val ACCOUNT = "mika-calendar-device-test" }
}
