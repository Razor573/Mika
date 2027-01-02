package com.wangzan101.mika.core.trigger

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 允许模型任务执行的当地时间段，分钟从 0 到 1440；[endMinute] 小于 [startMinute] 时跨过午夜。
 * [days] 是窗口开始日，1 到 7 对应周一到周日，空表示每天。00:00–24:00 可表示全天。
 */
@Serializable
data class ExecutionWindow(
    val startMinute: Int,
    val endMinute: Int,
    val days: List<Int> = emptyList(),
)

fun isValidExecutionWindow(window: ExecutionWindow): Boolean =
    window.startMinute in 0..1439 && window.endMinute in 0..1440 &&
        window.startMinute != window.endMinute && window.days.all { it in 1..7 } &&
        window.days == window.days.distinct().sorted()

private val WEEKDAYS = (1..5).toList()
private val WEEKEND = listOf(6, 7)

/**
 * DeepSeek 公布的工作日峰段为 01:00–04:00、06:00–10:00 UTC，其余时间与周末半价。
 * 法定节假日也全天半价，但不内置会更新的节假日表；这里保守地仍按普通工作日避开峰段。
 */
val DEEPSEEK_OFF_PEAK_WINDOWS = listOf(
    ExecutionWindow(0, 60, WEEKDAYS),
    ExecutionWindow(4 * 60, 6 * 60, WEEKDAYS),
    ExecutionWindow(10 * 60, 24 * 60, WEEKDAYS),
    ExecutionWindow(0, 24 * 60, WEEKEND),
)
const val DEEPSEEK_OFF_PEAK_ZONE = "UTC"

/** [atMs] 已在窗口内就原样返回，否则返回下一次开窗；开始日属于前一天时也计入跨午夜窗口。 */
fun nextExecutionWindowAt(windows: List<ExecutionWindow>, zone: String, atMs: Long): Long {
    require(windows.isNotEmpty() && windows.all(::isValidExecutionWindow))
    val zoneId = ZoneId.of(zone)
    val rules = zoneId.rules
    val localNow = Instant.ofEpochMilli(atMs).atZone(zoneId).toLocalDateTime()
    val firstDate = localNow.toLocalDate().minusDays(1)
    var best: Long? = null
    fun consider(instant: Instant) {
        val candidate = instant.toEpochMilli()
        if (candidate >= atMs && (best == null || candidate < best!!)) best = candidate
    }
    // 从昨天算起，若下一个指定星期的窗口整个被跳过，还要覆盖再下一周。
    repeat(16) { offset ->
        val openingDate = firstDate.plusDays(offset.toLong())
        for (window in windows) {
            if (window.days.isNotEmpty() && openingDate.dayOfWeek.value !in window.days) continue
            val opens = openingDate.atStartOfDay().plusMinutes(window.startMinute.toLong())
            val endDate = if (window.endMinute > window.startMinute) openingDate else openingDate.plusDays(1)
            val closes = endDate.atStartOfDay().plusMinutes(window.endMinute.toLong())
            if (localNow >= opens && localNow < closes) return atMs

            // 回拨时同一开窗钟点会出现两次，跳时缺口里则一次也没有。
            val offsets = rules.getValidOffsets(opens)
            for (offset in offsets) consider(opens.toInstant(offset))
            if (offsets.isEmpty()) {
                val gap = checkNotNull(rules.getTransition(opens))
                if (gap.dateTimeAfter < closes) consider(gap.instant)
            }
            // 窗口在第一次关窗后可能因回拨再次打开，即使起点本身没有重复。
            val transition = rules.getTransition(closes)
            if (transition != null && transition.isOverlap && transition.dateTimeAfter >= opens &&
                transition.dateTimeAfter < closes) consider(transition.instant)
        }
    }
    return checkNotNull(best) { "execution window has no future opening" }
}

/** UI 与 schedule_task 共用的自定义 HH:mm 窗口；结束可写 24:00，起止相同会被拒绝。 */
fun customExecutionWindow(start: String, end: String): ExecutionWindow {
    fun minute(raw: String, allowEndOfDay: Boolean): Int {
        val text = raw.trim()
        if (allowEndOfDay && text == "24:00") return 24 * 60
        val clock = normalizedCalendarTimes(listOf(text)).single()
        return LocalTime.parse(clock).let { it.hour * 60 + it.minute }
    }
    val startMinute = minute(start, allowEndOfDay = false)
    val endMinute = minute(end, allowEndOfDay = true)
    require(startMinute != endMinute) { "execution window must have a positive duration" }
    return ExecutionWindow(startMinute, endMinute)
}

fun formatExecutionWindowMinute(minute: Int): String =
    if (minute == 24 * 60) "24:00" else "%02d:%02d".format(java.util.Locale.ROOT, minute / 60, minute % 60)
