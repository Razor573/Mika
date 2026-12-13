package com.wangzan101.mika.task

import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.JudgedOutcome
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowTextStepTest {
    @Test fun shouldJudgeOutcomeIncludesTextOnlyWorkflowStepsOnly() {
        assertTrue(shouldJudgeOutcome(TaskState.Succeeded("ok"), handsOn = false, workflowAttemptId = "attempt-1"))
        assertTrue(shouldJudgeOutcome(TaskState.Succeeded("ok"), handsOn = true, workflowAttemptId = null))
        assertFalse(shouldJudgeOutcome(TaskState.Succeeded("ok"), handsOn = false, workflowAttemptId = null))
        assertFalse(shouldJudgeOutcome(TaskState.Cancelled, handsOn = true, workflowAttemptId = "attempt-1"))
        assertFalse(shouldJudgeOutcome(TaskState.Failed("err", FailKind.GaveUp), handsOn = true, workflowAttemptId = "attempt-1"))
    }

    @Test fun workflowStepCompletionHandlesVerdictsStopsAndPause() {
        assertEquals(
            WorkflowStepCompletion(true, "请您今天发一下报告，谢谢。", ""),
            workflowStepCompletion(TaskState.Succeeded("请您今天发一下报告，谢谢。"), JudgedOutcome(RunOutcome.Done), stopPressed = false, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "只改写了第一句。", "第二句未改写"),
            workflowStepCompletion(TaskState.Succeeded("只改写了第一句。"), JudgedOutcome(RunOutcome.Partial, "第二句未改写"), stopPressed = false, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "请先提供原句。", "缺少原句"),
            workflowStepCompletion(TaskState.Succeeded("请先提供原句。"), JudgedOutcome(RunOutcome.NotPossible, "缺少原句"), stopPressed = false, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "答案", ""),
            workflowStepCompletion(TaskState.Succeeded("答案"), JudgedOutcome(RunOutcome.Unknown), stopPressed = false, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "答案", ""),
            workflowStepCompletion(TaskState.Succeeded("答案"), judged = null, stopPressed = false, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "答案", "stopped"),
            workflowStepCompletion(TaskState.Succeeded("答案"), JudgedOutcome(RunOutcome.Done), stopPressed = true, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "答案", PauseFlag.REASON),
            workflowStepCompletion(TaskState.Succeeded("答案"), JudgedOutcome(RunOutcome.Done), stopPressed = false, paused = true),
        )
        assertEquals(
            WorkflowStepCompletion(false, "", "stopped"),
            workflowStepCompletion(TaskState.Cancelled, judged = null, stopPressed = true, paused = false),
        )
        assertEquals(
            WorkflowStepCompletion(false, "", PauseFlag.REASON),
            workflowStepCompletion(TaskState.Cancelled, judged = null, stopPressed = true, paused = true),
        )
        assertEquals(
            WorkflowStepCompletion(false, "", "failed"),
            workflowStepCompletion(TaskState.Failed("failed", FailKind.GaveUp), judged = null, stopPressed = false, paused = false),
        )
    }

    @Test fun cancellingWorkflowJudgePropagatesCancellationWithoutCancellingCaller() = runTest {
        var registered: Job? = null
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<Unit>()

        val result = async {
            runCancellableWorkflowJudge(alreadyStopped = { false }, register = { registered = it }) {
                entered.complete(Unit)
                try {
                    pending.await()
                    JudgedOutcome(RunOutcome.Done)
                } catch (e: CancellationException) {
                    cancelled.complete(Unit)
                    throw e
                }
            }
        }

        entered.await()
        requireNotNull(registered).cancel()
        assertNull(result.await())
        assertTrue(cancelled.isCompleted)
        assertNull(registered)
    }

    @Test fun alreadyStoppedSkipsJudgeAndFailuresReturnNull() = runTest {
        var calls = 0
        assertNull(runCancellableWorkflowJudge(alreadyStopped = { true }, register = {}) {
            calls++
            JudgedOutcome(RunOutcome.Done)
        })
        assertEquals(0, calls)

        assertNull(runCancellableWorkflowJudge(alreadyStopped = { false }, register = {}) {
            error("judge failed")
        })
        assertEquals(
            JudgedOutcome(RunOutcome.Done),
            runCancellableWorkflowJudge(alreadyStopped = { false }, register = {}) {
                JudgedOutcome(RunOutcome.Done)
            },
        )
    }

    @Test fun cancellingParentScopeRethrowsCancellation() = runTest {
        val entered = CompletableDeferred<Unit>()
        val parent = launch {
            runCancellableWorkflowJudge(alreadyStopped = { false }, register = {}) {
                entered.complete(Unit)
                CompletableDeferred<Unit>().await()
                null
            }
        }
        entered.await()
        parent.cancel()
        parent.join()
        assertTrue(parent.isCancelled)
    }
}
