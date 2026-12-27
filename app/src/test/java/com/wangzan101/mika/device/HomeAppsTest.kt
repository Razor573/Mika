package com.wangzan101.mika.device

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeAppsTest {
    /** 接 HOME 的包不是查一次用到进程结束:过了间隔再用到就重查,中途装的桌面认得出。 */
    @Test fun handlersAreReloadedAfterTheInterval() {
        var now = 1_000L
        var installed = setOf("launcher.a")
        var loads = 0
        val cache = Refreshing<Set<String>>(ttlMs = 60_000L) { now }
        val read = { cache.get { loads++; installed } }

        assertEquals(setOf("launcher.a"), read())
        installed = setOf("launcher.a", "launcher.b")
        now += 59_999
        assertEquals(setOf("launcher.a"), read())
        assertEquals(1, loads)
        now += 1
        assertEquals(setOf("launcher.a", "launcher.b"), read())
        assertEquals(2, loads)
    }
}
