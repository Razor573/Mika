package com.wangzan101.mika.cap.web.cdp

import org.junit.Assert.assertEquals
import org.junit.Test

class WebDebugSwitchTest {
    @Test fun closesOnlyAfterLastTabAndReopensOnDemand() {
        val changes = mutableListOf<Boolean>()
        val switch = WebDebugSwitch { changes += it }
        val one = Any()
        val two = Any()
        switch.acquire(one)
        switch.acquire(one)
        switch.acquire(two)
        switch.release(one)
        switch.release(one)
        assertEquals(listOf(true), changes)
        switch.release(two)
        switch.acquire(one)
        switch.release(one)
        assertEquals(listOf(true, false, true, false), changes)
    }

    @Test fun failedEnableDoesNotKeepPhantomOwner() {
        val changes = mutableListOf<Boolean>()
        val switch = WebDebugSwitch {
            changes += it
            if (changes.size == 1) error("provider unavailable")
        }
        runCatching { switch.acquire(Any()) }
        val next = Any()
        switch.acquire(next)
        switch.release(next)
        assertEquals(listOf(true, true, false), changes)
    }
}
