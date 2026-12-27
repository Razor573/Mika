package com.wangzan101.mika.core.trigger

import java.lang.reflect.Modifier
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 计划的配置与运行状态分开:编辑只换配置,状态由结构保住,不靠各条路径自己找回来。 */
class TriggerSpecTest {
    private fun fields(type: Class<*>): Set<String> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.map { it.name }.toSet()

    private val identity = setOf("id", "threadId", "source", "miniappId", "miniappFeed", "channelPeer")

    /** 只要检查规则变了,旧的检查结果就不能再当比较基线;除此之外编辑不动状态。 */
    private val checkRule = setOf("conditionGoal", "reminderText", "notifyWhen", "cooldownMs")

    private val zone = "Asia/Shanghai"
    private val due = Instant.parse("2026-11-10T00:00:30.500Z").toEpochMilli()

    /** 每个状态字段都不是缺省值:暂停着,下次时间带秒和毫秒,检查结果齐全。 */
    private val stored = TriggerDefinition(
        "plan", "thread", "goal", due, conditionGoal = "condition", enabled = false,
        lastConditionMet = true, calendarTime = "08:00", calendarZone = zone, calendarDays = listOf(1),
        cooldownMs = 60_000, lastValue = "seen", baselineValue = "base", baselineAtMs = 7, lastFiredAtMs = 9,
        calendarTimes = listOf("08:00", "20:00"), source = TriggerSource.User, preauthorizedCallNumber = "+12025550123",
        executionWindowZone = zone, executionWindows = listOf(customExecutionWindow("22:00", "02:00")),
        miniappId = "app", miniappFeed = "feed", followsDevice = true, executionWindowFollowsDevice = true,
    )

    /** 每个配置字段各改一次;字段之间有约束的(间隔和钟点互斥、首个钟点)连带改到合法。 */
    private val changes: Map<String, (TriggerSpec) -> TriggerSpec> = mapOf(
        "goal" to { it.copy(goal = "other goal") },
        "conditionGoal" to { it.copy(conditionGoal = "other condition") },
        "reminderText" to { it.copy(reminderText = "reminder") },
        "idleOnly" to { it.copy(idleOnly = true) },
        "intervalMs" to { it.copy(intervalMs = 60_000, calendarTime = null, calendarTimes = emptyList()) },
        "calendarTime" to { it.copy(calendarTime = "09:00", calendarTimes = listOf("09:00", "20:00")) },
        "calendarTimes" to { it.copy(calendarTimes = listOf("08:00", "21:00")) },
        "calendarZone" to { it.copy(calendarZone = "UTC") },
        "calendarDays" to { it.copy(calendarDays = listOf(2)) },
        "followsDevice" to { it.copy(followsDevice = false) },
        "notifyWhen" to { it.copy(notifyWhen = ConditionNotify.EachTimeMet) },
        "cooldownMs" to { it.copy(cooldownMs = 120_000) },
        "executionWindowZone" to { it.copy(executionWindowZone = "UTC") },
        "executionWindows" to { it.copy(executionWindows = listOf(customExecutionWindow("01:00", "03:00"))) },
        "executionWindowFollowsDevice" to { it.copy(executionWindowFollowsDevice = false) },
        "preauthorizedCallNumber" to { it.copy(preauthorizedCallNumber = null) },
    )

    @Test fun everyPlanFieldIsIdentityConfigurationOrRuntimeState() {
        val spec = fields(TriggerSpec::class.java)
        val state = fields(TriggerState::class.java)
        assertEquals(emptySet<String>(), spec intersect state)
        assertEquals(fields(TriggerDefinition::class.java), identity + spec + state)
        assertEquals(stored, stored.withSpec(stored.spec).withState(stored.state))
        assertEquals(spec, changes.keys)
    }

    @Test fun editingAnyConfigurationFieldKeepsEveryRuntimeStateField() {
        val ledger = listOf(TriggerWindow(stored.id, due, due, state = TriggerWindowState.Delivered))
        for ((field, change) in changes) {
            val spec = change(stored.spec)
            assertNotEquals(field, stored.spec, spec)
            val store = MemoryTriggerStore(TriggerSnapshot(listOf(stored), ledger))
            val saved = store.edit(stored.id, TriggerEdit(spec))!!

            assertEquals(field, spec, saved.spec)
            assertEquals(field, if (field in checkRule) stored.state.withoutConditionHistory() else stored.state, saved.state)
            assertEquals(field, stored.withSpec(spec).withState(saved.state), saved)
            assertEquals(field, saved, store.get(stored.id))
        }
    }

    /** 计划页的表单只显示到分钟、没有开关:没碰时间的保存不带时间,存储里别处推进过的排期和开关都留着。 */
    @Test fun aFormSaveThatLeavesTheTimeAloneCarriesNoRuntimeState() {
        val edits: List<(PlanDraft) -> PlanDraft> = listOf(
            { it.copy(content = "new goal") },
            { it.copy(whenIdle = true) },
            { it.copy(notifyWhen = ConditionNotify.EachTimeMet) },
            { it.copy(cooldownMinutes = "5") },
            { it.copy(condition = "") },
            { it.copy(executionWindow = PlanExecutionWindow.DeepSeekOffPeak) },
            { it.copy(preauthorizedCallNumber = "") },
            { it.copy(enabled = true) },
        )
        val interval = TriggerDefinition("plan", "thread", "goal", due, intervalMs = 3_600_000, conditionGoal = "condition")
        val daily = stored.copy(enabled = true)
        for (opened in listOf(interval, daily)) for (change in edits) {
            // 编辑器开着的时候:到点跑过一次、检查留下了结果、用户又把它暂停了
            val current = opened.copy(nextAtMs = opened.nextAtMs + 3_600_000, enabled = false, lastConditionMet = true, lastValue = "v")
            val store = MemoryTriggerStore(TriggerSnapshot(listOf(current), emptyList()))
            val edit = planEdit(change(opened.toPlanDraft()), opened, due - 1_000)

            assertNull(edit.startAtMs)
            val saved = store.edit(opened.id, edit)!!
            assertEquals(current.nextAtMs, saved.nextAtMs)
            assertEquals(false, saved.enabled)
            if (edit.spec.sameCheckAs(opened.spec)) assertEquals(current.state, saved.state)
        }
        val moved = planEdit(interval.toPlanDraft().copy(firstAt = "2030-01-01 09:00"), interval, due - 1_000)
        assertNotNull(moved.startAtMs)
    }

    @Test fun aZoneIsJudgedAgainstTheDeviceOnceWhenItIsSetAndThenKept() {
        val daily = TriggerSpec("goal", calendarTime = "09:00", calendarZone = zone,
            executionWindowZone = zone, executionWindows = listOf(customExecutionWindow("22:00", "02:00")))
        val following = daily.withZoneFollowing(null, deviceZone = zone)
        assertEquals(true to true, following.followsDevice to following.executionWindowFollowsDevice)
        val pinned = daily.withZoneFollowing(null, deviceZone = "Europe/Paris")
        assertEquals(false to false, pinned.followsDevice to pinned.executionWindowFollowsDevice)

        // 时区没改:沿用存的,哪怕设备后来恰好到了这个时区;旧数据没存过的仍留空
        assertEquals(false, daily.withZoneFollowing(pinned, deviceZone = zone).followsDevice)
        assertEquals(false, daily.withZoneFollowing(pinned, deviceZone = zone).executionWindowFollowsDevice)
        assertNull(daily.withZoneFollowing(daily, deviceZone = zone).followsDevice)
        // 时区改了:按设备当前时区重判
        assertEquals(true, daily.copy(calendarZone = "UTC").withZoneFollowing(pinned, deviceZone = "UTC").followsDevice)

        // 没有当地钟点、或用固定在 UTC 的低价时段:没有可跟的时区
        val none = TriggerSpec("goal", intervalMs = 60_000, executionWindowZone = DEEPSEEK_OFF_PEAK_ZONE,
            executionWindows = DEEPSEEK_OFF_PEAK_WINDOWS).withZoneFollowing(null, deviceZone = "UTC")
        assertEquals(null to null, none.followsDevice to none.executionWindowFollowsDevice)
    }

    @Test fun rezoneInfersFollowingOnceForOldPlansAndThenGoesByTheStoredAnswer() {
        val store = MemoryTriggerStore()
        // 旧数据:两个计划都没存过跟不跟。设备在上海,一个用上海钟点,一个钉在东京
        store.upsert(TriggerDefinition("local", "t", "do", 5_000, calendarTime = "09:00", calendarZone = zone))
        store.upsert(TriggerDefinition("tokyo", "t", "do", 5_000, calendarTime = "09:00", calendarZone = "Asia/Tokyo"))
        val engine = TriggerEngine(store, {}) { _, _ -> }

        engine.rezone(6_000, zone, ZoneId.of("Asia/Tokyo"))
        assertEquals("Asia/Tokyo" to true, store.get("local")!!.let { it.calendarZone to it.followsDevice })
        assertEquals("Asia/Tokyo" to false, store.get("tokyo")!!.let { it.calendarZone to it.followsDevice })

        // 设备到过东京再离开:钉在东京的不因为「时区恰好等于旧设备时区」被搬走
        engine.rezone(7_000, "Asia/Tokyo", ZoneId.of("America/New_York"))
        assertEquals("America/New_York", store.get("local")!!.calendarZone)
        assertEquals("Asia/Tokyo", store.get("tokyo")!!.calendarZone)
        assertEquals(5_000L, store.get("tokyo")!!.nextAtMs)
    }

    @Test fun rezoneGoesByTheStoredFlagNotByTheZoneString() {
        val store = MemoryTriggerStore()
        val window = listOf(customExecutionWindow("22:00", "02:00"))
        store.upsert(TriggerDefinition("pinned", "t", "do", 5_000, calendarTime = "09:00", calendarZone = zone,
            executionWindowZone = zone, executionWindows = window, followsDevice = false, executionWindowFollowsDevice = false))
        store.upsert(TriggerDefinition("following", "t", "do", 5_000, calendarTime = "09:00", calendarZone = "Asia/Tokyo",
            executionWindowZone = "Asia/Tokyo", executionWindows = window, followsDevice = true, executionWindowFollowsDevice = true))

        TriggerEngine(store, {}) { _, _ -> }.rezone(6_000, zone, ZoneId.of("America/New_York"))
        assertEquals(zone to zone, store.get("pinned")!!.let { it.calendarZone to it.executionWindowZone })
        assertEquals("America/New_York" to "America/New_York",
            store.get("following")!!.let { it.calendarZone to it.executionWindowZone })
    }
}
