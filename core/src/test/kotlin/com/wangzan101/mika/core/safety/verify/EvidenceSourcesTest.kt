package com.wangzan101.mika.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Test

/** 沙箱任务、网页任务的依据不在手机屏幕上:命令输出、用户的回答同样是证据([Evidence.sources]),Grounding 照样核。 */
class EvidenceSourcesTest {
    private fun sandboxOnly(outputs: List<String>, facts: List<String> = emptyList()) =
        Evidence(freshOf(""), null, ledgerOf(outputs = outputs), listOf("第1步 run_command(wc -l data.csv) 生效"), protected = false, appOpened = false,
            userFacts = facts)

    private fun found(goal: String, answer: String, e: Evidence) = Grounding.found(goal, answer, e.sources(e.ledger.forAnswer(goal, answer)))

    @Test fun commandOutputGroundsTheAnswer() {
        val e = sandboxOnly(listOf("run_command「wc -l data.csv」退出码 0:\n1287 data.csv"))
        assertEquals(true, found("data.csv 有几行", "共 1287 行\n依据: 「1287 data.csv」", e))
        // 输出里没有的数证不了
        assertEquals(false, found("data.csv 有几行", "共 1300 行\n依据: 「1300 data.csv」", e))
    }

    @Test fun userAnswersAreEvidenceToo() {
        val e = sandboxOnly(emptyList(), listOf("问用户「预算多少」,用户答:300"))
        assertEquals(true, found("按预算找", "预算 300 元\n依据: 用户说「300」", e))
    }
}
