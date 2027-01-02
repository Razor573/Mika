package com.wangzan101.mika.core.action

import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance

/**
 * 一个动作的风险等级(记进审批记录,核查据此知道任务做过对外的事)。[Read] 只看或只在界面间移动;[Change] 在界面上改东西(点、打字);
 * [External] 把东西交给别人(发送、提交);[Irreversible] 做了收不回(付款、下单、删除);[Unknown] 看不清点的是什么。
 */
enum class ActionRisk { Read, Change, External, Irreversible, Unknown;

    /** 会影响屏幕之外的世界(或拿不准会不会)。 */
    val outward: Boolean get() = this == External || this == Irreversible || this == Unknown
}

/**
 * [payment] 为 true 时这一步真要花钱(付款、下单,或屏上有应付金额时的确认):询问时先问用户。
 * [ask] 给出询问时要展示的具体动作，包括工具声明和读屏识别出的安装操作。
 * [singleUse] 限制同意只对当前步骤有效，如打开商店和点击安装。
 */
data class Risk(
    val level: ActionRisk, val payment: Boolean = false, val ask: ConfirmationRequest? = null,
    val singleUse: Boolean = false,
) {
    /** 只有允许复用的非付款请求才提供任务内同类放行。 */
    val taskWide: Boolean get() = ask != null && !payment && !singleUse
}

/**
 * 用户在确认卡片上的选择:同意这一次,这次任务内同类都同意([Task],付款和单次确认不给,见 [Risk.taskWide];
 * 同类见 [com.wangzan101.mika.core.safety.gate.ConfirmationGate.sameKind]),或不同意。
 */
enum class ConfirmChoice { Once, Task, Deny;

    val approved: Boolean get() = this != Deny
}

/** 询问 / 自主:此刻是不是自主模式(中途换成自主时,正在跑的任务从下一步起照它)。由设置提供,测试里换成固定值。 */
fun interface ApprovalSettings {
    /** 自主模式:连付款也不先问。 */
    fun autonomous(): Boolean

    companion object {
        /** 询问(默认):付款和工具声明要问的那几步(拨号、重置清空,见 [Risk.ask])先问。 */
        val ASK = ApprovalSettings { false }
    }
}

sealed interface Approval {
    /** 不用问。 */
    data object Allow : Approval
    /** 要用户这一次的同意(有一次性同意就核对并用掉它)。 */
    data object Ask : Approval
    /** 本次运行不能向用户要同意，动作必须停下。 */
    data object Deny : Approval
}

/**
 * 审批判定是纯函数。付款只在手机上问，工具声明和安装按钮的确认见 [Risk.ask]。
 * 机主自己的任务([RunProvenance.ownerTask]:手机上、机主私聊渠道、定时)里不可逆的一步(发短信、删一条、挂电话)照做;
 * 要问的在手机上问,渠道里在那段私聊里问,定时任务问机主绑定的渠道(问不到就不做)。
 * 群聊、电脑交来的(MCP)、子任务照旧:花钱、要问的、不可逆的都不做。
 */
object ApprovalPolicy {
    fun decide(risk: Risk, run: RunProvenance = RunProvenance()): Approval = when {
        // 付款只在手机上、有人在时问
        risk.payment -> if (run.origin == RunOrigin.Ui && run.attendance != Attendance.Unattended) Approval.Ask else Approval.Deny
        // 群聊、电脑、子任务:要问的、不可逆的都不做;只读、界面改动、对外但可撤销的照做
        !run.ownerTask -> if (risk.ask != null || risk.level == ActionRisk.Irreversible) Approval.Deny else Approval.Allow
        risk.ask == null -> Approval.Allow
        // 手机上没人(无人值守的手机任务)问不到;定时任务问不问得到由问的那一侧看有没有绑定的渠道
        run.origin == RunOrigin.Ui && run.attendance == Attendance.Unattended -> Approval.Deny
        else -> Approval.Ask
    }
}
