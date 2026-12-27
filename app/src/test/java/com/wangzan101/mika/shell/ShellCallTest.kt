package com.wangzan101.mika.shell

import android.os.DeadObjectException
import android.os.RemoteException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ShellCallTest {
    private val lines = mutableListOf<String>()
    private var now = 0L
    private val log = ShellCalls.log
    private val clock = ShellCalls.clock

    @Before fun setUp() {
        ShellCalls.reset()
        ShellCalls.log = { lines += it }
        ShellCalls.clock = { now }
    }

    @After fun tearDown() {
        ShellCalls.log = log
        ShellCalls.clock = clock
        ShellCalls.reset()
    }

    @Test fun `a failed call gives the default and says which call failed and why`() {
        assertEquals(-1, shellCall("topTaskId", -1) { throw DeadObjectException() })
        assertEquals(false, shellCall("moveTask", false) { throw SecurityException("not allowed") })
        assertEquals(null, shellCall<String?>("packageOfTask", null) { throw IllegalStateException("boom") })
        assertEquals(
            listOf(
                "shell call topTaskId (helper_lost) failed: DeadObjectException",
                "shell call moveTask (refused) failed: SecurityException: not allowed",
                "shell call packageOfTask (error) failed: IllegalStateException: boom",
            ),
            lines,
        )
    }

    @Test fun `a call that works returns its value and logs nothing`() {
        assertEquals(3, shellCall("topTaskId", -1) { 3 })
        assertEquals(emptyList<String>(), lines)
    }

    @Test fun `a lost helper is told apart from other binder failures`() {
        assertEquals(ShellFailure.HelperLost, ShellFailure.of(DeadObjectException()))
        assertEquals(ShellFailure.Remote, ShellFailure.of(RemoteException("x")))
        assertEquals(ShellFailure.Refused, ShellFailure.of(SecurityException()))
        assertEquals(ShellFailure.Other, ShellFailure.of(RuntimeException()))
    }

    @Test fun `the same failure repeated in a poll is logged once per quiet period`() {
        repeat(5) { now += 100; shellCall("topTaskId", -1) { throw DeadObjectException() } }
        shellCall("topTaskId", -1) { throw SecurityException() }
        assertEquals(2, lines.size)
        now += 10_000
        shellCall("topTaskId", -1) { throw DeadObjectException() }
        assertEquals(3, lines.size)
    }
}
