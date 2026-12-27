package com.wangzan101.mika.core.safety.verify

import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation

/**
 * 本次任务此刻的证据。[fresh] 是由最近在用的那个能力重新看的一眼([com.wangzan101.mika.core.capability.Capability.freshLook]:
 * 界面状态、网页正文的开头……),[freshImage] 是同一时刻的画面(只在要附图时有);
 * [ledger] 是本次任务读到的全部观察(证据账本,见 [EvidenceLedger];回答的来源按它找,见 [AnswerSources]),
 * [actions] 是精简的动作清单(「第3步 tap(搜索) 生效」)。
 * [protected] 表示此刻的页面受防截屏保护。[appOpened] 为 false 表示本次任务没有成功打开过 App。
 */
class Evidence(
    val fresh: List<Observation>,
    val freshImage: ByteArray?,
    val ledger: EvidenceLedger,
    val actions: List<String>,
    val protected: Boolean,
    val appOpened: Boolean = true,
    /** 每次接管的结局,不随动作清单滚出(跳过、超时说明用户没有处理)。 */
    val takeovers: List<String> = emptyList(),
    /** 用户给的事实:记忆检索结果、本次任务里对提问的回答。 */
    val userFacts: List<String> = emptyList(),
) {
    /** 再看一眼读到的文字,一条观察一段。 */
    val freshText: String get() = fresh.joinToString("\n") { it.text }

    /** 账本里某几类观察的原文,按读到的先后(看账本记了什么用)。 */
    fun read(vararg kinds: ObsKind): List<String> = ledger.all.filter { it.kind in kinds }.map { it.text }

    /** 能对照回答的全部文字,一次读的一处:再看的一眼、账本里挑出的条目 [chosen](全文)、用户给的每条事实。 */
    fun sources(chosen: List<Observation>): List<String> =
        (listOf(freshText) + chosen.map { it.text } + userFacts).filter { it.isNotBlank() }
}
