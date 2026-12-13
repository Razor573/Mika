package com.wangzan101.mika.proactive

import org.junit.Assert.assertEquals
import org.junit.Test

class ProactiveRuntimeGateTest {
    // 读通知的工具:主动能力、「任务里可以问通知」都开着就给任务
    @Test fun tasksReadNoticesWhenProactiveAndDigestAreOn() {
        for (proactive in listOf(true, false)) for (digest in listOf(true, false)) {
            assertEquals("$proactive $digest", proactive && digest, ProactiveRuntime.tasksMayReadNotices(proactive, digest))
        }
    }
}
