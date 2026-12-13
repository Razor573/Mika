package com.wangzan101.mika.task

import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.trigger.TriggerWindowState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledExitTest {
    private fun exits(
        origin: RunOrigin = RunOrigin.Trigger,
        conditionCheck: Boolean = false,
        state: TriggerWindowState? = null,
        enabled: Boolean = true,
        quitRequested: Boolean = false,
        visible: Boolean = false,
    ) = exitsAfterScheduledRun(origin, conditionCheck, enabled, quitRequested, visible) { state }

    @Test
    fun conditionCheckThatDispatchedTheActionDoesNotExit() {
        assertFalse("条件检查派出了动作:不退出",
            exits(conditionCheck = true, state = TriggerWindowState.ActionDispatched))
    }

    @Test
    fun conditionCheckWithoutActionExits() {
        listOf(TriggerWindowState.Skipped, TriggerWindowState.Failed, null).forEach {
            assertTrue("条件检查结束于 $it:退出", exits(conditionCheck = true, state = it))
        }
    }

    @Test
    fun scheduledRunExitsWhileItsWindowAwaitsTheResult() {
        assertTrue("定时任务等结局 Dispatched:退出", exits(state = TriggerWindowState.Dispatched))
        assertTrue("定时任务等结局 ActionDispatched:退出", exits(state = TriggerWindowState.ActionDispatched))
    }

    @Test
    fun staysWhenNotScheduledDisabledQuittingOrVisible() {
        assertFalse("界面发起:不退出", exits(origin = RunOrigin.Ui))
        assertFalse("开关关着:不退出", exits(enabled = false))
        assertFalse("已在退出:不退出", exits(quitRequested = true))
        assertFalse("界面在前台:不退出", exits(visible = true))
    }
}
