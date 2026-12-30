package com.wangzan101.mika.core.trigger

import java.time.ZoneId

/**
 * 计划里用户定的那部分:做什么、按什么规则跑。编辑(计划页、模型的 edit、改时间、时区跟随)只产出新的配置,
 * 交给 [edited] 落到存储里的计划上;运行状态([TriggerState])不经过编辑器,所以不会在编辑里丢。
 * [TriggerDefinition] 的每个字段要么是归属(编号、对话、来源、小应用、渠道),要么在这里,要么在 [TriggerState]。
 */
data class TriggerSpec(
    val goal: String,
    val conditionGoal: String? = null,
    val reminderText: String? = null,
    val idleOnly: Boolean = false,
    val intervalMs: Long? = null,
    val calendarTime: String? = null,
    val calendarTimes: List<String> = emptyList(),
    val calendarZone: String? = null,
    val calendarDays: List<Int> = emptyList(),
    val followsDevice: Boolean? = null,
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    val cooldownMs: Long? = null,
    val executionWindowZone: String? = null,
    val executionWindows: List<ExecutionWindow> = emptyList(),
    val executionWindowFollowsDevice: Boolean? = null,
    val preauthorizedCallNumber: String? = null,
) {
    /** 排期规则:按什么重复、当地钟点落在哪个时区、那个时区跟不跟设备。 */
    val schedule: ScheduleRule
        get() = ScheduleRule(intervalMs, calendarTime, calendarTimes, calendarZone, calendarDays, followsDevice)

    fun withSchedule(rule: ScheduleRule): TriggerSpec = copy(
        intervalMs = rule.intervalMs, calendarTime = rule.calendarTime, calendarTimes = rule.calendarTimes,
        calendarZone = rule.calendarZone, calendarDays = rule.calendarDays, followsDevice = rule.followsDevice,
    )

    /** 自定义执行时段用的当地时区;没有时段、或用的是固定在 UTC 的 DeepSeek 低价时段时为 null。 */
    val customWindowZone: String?
        get() = executionWindowZone.takeIf {
            executionWindows.isNotEmpty() &&
                !(executionWindowZone == DEEPSEEK_OFF_PEAK_ZONE && executionWindows == DEEPSEEK_OFF_PEAK_WINDOWS)
        }

    /** 检查规则和 [other] 是不是同一条:不是的话旧的检查结果不能再当新规则的比较基线。 */
    internal fun sameCheckAs(other: TriggerSpec): Boolean =
        conditionGoal == other.conditionGoal && notifyWhen == other.notifyWhen &&
            cooldownMs == other.cooldownMs && reminderText == other.reminderText

    /**
     * 定下当地时区的那一刻判一次「跟不跟设备」,之后以存的为准:时区和 [previous] 一样就沿用它存的
     * (旧数据没存过的仍留空,等 [TriggerEngine.rezone] 按旧猜法定一次);新定的或改过的,等于设备当前时区才算跟随。
     */
    fun withZoneFollowing(previous: TriggerSpec?, deviceZone: String = ZoneId.systemDefault().id): TriggerSpec {
        val calendar = calendarZone.takeIf { calendarTime != null }
        val window = customWindowZone
        return copy(
            followsDevice = calendar?.let {
                if (previous?.calendarTime != null && previous.calendarZone == it) previous.followsDevice else it == deviceZone
            },
            executionWindowFollowsDevice = window?.let {
                if (previous?.customWindowZone == it) previous.executionWindowFollowsDevice else it == deviceZone
            },
        )
    }
}

data class ScheduleRule(
    val intervalMs: Long?,
    val calendarTime: String?,
    val calendarTimes: List<String>,
    val calendarZone: String?,
    val calendarDays: List<Int>,
    val followsDevice: Boolean?,
)

/** 计划跑起来之后由调度和检查写的那部分;编辑不产出它,只有 [edited] 里写明的几条规则会动它。 */
data class TriggerState(
    val nextAtMs: Long,
    val enabled: Boolean = true,
    val lastConditionMet: Boolean? = null,
    val lastValue: String? = null,
    val baselineValue: String? = null,
    val baselineAtMs: Long? = null,
    val lastFiredAtMs: Long? = null,
    val calendarNotBeforeMs: Long? = null,
) {
    fun withoutConditionHistory(): TriggerState = copy(
        lastConditionMet = null, lastValue = null, baselineValue = null, baselineAtMs = null, lastFiredAtMs = null,
    )
}

val TriggerDefinition.spec: TriggerSpec
    get() = TriggerSpec(
        goal = goal, conditionGoal = conditionGoal, reminderText = reminderText, idleOnly = idleOnly,
        intervalMs = intervalMs, calendarTime = calendarTime, calendarTimes = calendarTimes,
        calendarZone = calendarZone, calendarDays = calendarDays, followsDevice = followsDevice,
        notifyWhen = notifyWhen, cooldownMs = cooldownMs,
        executionWindowZone = executionWindowZone, executionWindows = executionWindows,
        executionWindowFollowsDevice = executionWindowFollowsDevice,
        preauthorizedCallNumber = preauthorizedCallNumber,
    )

val TriggerDefinition.state: TriggerState
    get() = TriggerState(nextAtMs, enabled, lastConditionMet, lastValue, baselineValue, baselineAtMs, lastFiredAtMs, calendarNotBeforeMs)

fun TriggerDefinition.withSpec(spec: TriggerSpec): TriggerDefinition = copy(
    goal = spec.goal, conditionGoal = spec.conditionGoal, reminderText = spec.reminderText, idleOnly = spec.idleOnly,
    intervalMs = spec.intervalMs, calendarTime = spec.calendarTime, calendarTimes = spec.calendarTimes,
    calendarZone = spec.calendarZone, calendarDays = spec.calendarDays, followsDevice = spec.followsDevice,
    notifyWhen = spec.notifyWhen, cooldownMs = spec.cooldownMs,
    executionWindowZone = spec.executionWindowZone, executionWindows = spec.executionWindows,
    executionWindowFollowsDevice = spec.executionWindowFollowsDevice,
    preauthorizedCallNumber = spec.preauthorizedCallNumber,
)

fun TriggerDefinition.withState(state: TriggerState): TriggerDefinition = copy(
    nextAtMs = state.nextAtMs, enabled = state.enabled, lastConditionMet = state.lastConditionMet,
    lastValue = state.lastValue, baselineValue = state.baselineValue, baselineAtMs = state.baselineAtMs,
    lastFiredAtMs = state.lastFiredAtMs, calendarNotBeforeMs = state.calendarNotBeforeMs,
)

/**
 * 一次编辑交给存储的全部内容:新的配置,加上这次编辑对时间的明确决定。
 * [startAtMs] 非空表示这次编辑定了下次时间(用户改了时间,或排期规则换了要重算);空表示没碰,存储里的下次时间原样保留。
 * [keepsSchedule] 表示编辑没碰排期规则:保存时沿用存储里现有的规则,编辑器开着期间别处改的排期不会被旧表单盖回去。
 */
data class TriggerEdit(
    val spec: TriggerSpec, val startAtMs: Long? = null, val keepsSchedule: Boolean = false,
    val calendarNotBeforeMs: Long? = null,
)

/**
 * 所有编辑的唯一落点,在存储里最新的计划上调用:配置换成新的,运行状态原样保留。状态只在这三条上变:
 * - 编辑定了下次时间([TriggerEdit.startAtMs])就用它;
 * - 开关不归编辑管,用户暂停的仍暂停;只有跑完被认领时自动关掉的一次性计划(这次时段已记过账,见 [slotTaken])
 *   改了时间才重新打开,[windows] 是执行账本,用来区分这两种「关着」;
 * - 检查规则换了,旧的检查结果不再当比较基线。
 */
fun TriggerDefinition.edited(edit: TriggerEdit, windows: List<TriggerWindow>): TriggerDefinition {
    val current = spec
    val next = if (edit.keepsSchedule) edit.spec.withSchedule(current.schedule) else edit.spec
    var state = state
    edit.startAtMs?.let { at ->
        state = state.copy(nextAtMs = at, calendarNotBeforeMs = edit.calendarNotBeforeMs,
            enabled = state.enabled || (at != state.nextAtMs && slotTaken(windows)))
    }
    if (!next.sameCheckAs(current)) state = state.withoutConditionHistory()
    return withSpec(next).withState(state)
}
