package com.wangzan101.mika.selfcheck

import com.wangzan101.mika.core.cap.sandbox.CommandResult
import com.wangzan101.mika.core.workspace.SandboxError
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxProbeTest {
    @Test fun onlyIgnoreBindingWarningsOnASuccessfulProbe() {
        val warning = "proot warning: can't sanitize binding /dev/pts: Permission denied"
        val result = CommandResult(0, false, false, 80, "$warning\nok\n", 0, false)
        assertTrue(result.matchesSandboxProbe("ok"))
        assertFalse(result.copy(exitCode = 255).matchesSandboxProbe("ok"))
        assertFalse(result.copy(timedOut = true).matchesSandboxProbe("ok"))
        assertFalse(result.copy(output = "$warning\n").matchesSandboxProbe("ok"))
        assertFalse(result.copy(output = "proot error: failed\nok").matchesSandboxProbe("ok"))
        assertFalse(result.copy(output = "ok\nok").matchesSandboxProbe("ok"))
    }

    @Test fun reportKeepsExitCodeAndReasonWithoutModelInstructions() {
        val failure = SandboxError("sandbox_launcher_failed", "x".repeat(400) + "Launcher exit code 255, output: none")
        val detail = sandboxProbeFailure(failure)
        assertTrue("exit 255, output: none" in detail)
        assertFalse("xxx" in detail)
    }
}
