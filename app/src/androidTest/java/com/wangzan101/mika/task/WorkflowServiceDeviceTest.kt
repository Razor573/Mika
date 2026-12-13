package com.wangzan101.mika.task

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport
import com.wangzan101.mika.cap.phone.a11y.DeviceSupport.pollUntil
import com.wangzan101.mika.core.agent.RunOutcome
import com.wangzan101.mika.core.model.*
import com.wangzan101.mika.core.run.PauseFlag
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.workflow.*
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Real TaskService and phone tool; only model responses are deterministic. No external message is sent. */
@RunWith(AndroidJUnit4::class)
class WorkflowServiceDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @Test fun textOnlyStepsHandOffTheAnswerAndComplete() {
        checkTextWorkflow("请您今天发一下报告，谢谢。", RunOutcome.Done)
    }

    @Test fun textOnlyStepsRequiringReviewDoNotDispatchAnotherStep() {
        checkTextWorkflow("只改写了第一句。", RunOutcome.Partial, "第二句未改写")
        checkTextWorkflow("请先提供原句。", RunOutcome.NotPossible, "缺少原句")
        checkTextWorkflow("请您今天发一下报告，谢谢。", RunOutcome.Unknown)
        checkTextWorkflow(null, null)
    }

    @Test fun notificationStopDuringTextOutcomeJudgmentReleasesTheRun() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        checkTextWorkflow("请您今天发一下报告，谢谢。", RunOutcome.Done, "stopped") { app, conversationId ->
            val target = TaskService.openApp(app, conversationId)
            val notifications = app.getSystemService(NotificationManager::class.java)
            val stop = checkNotNull(pollUntil(5_000) {
                notifications.activeNotifications.firstOrNull {
                    it.notification.channelId == TaskService.CHANNEL_PROGRESS && it.notification.contentIntent == target
                }?.notification?.actions?.firstOrNull { it.title.toString() == tr(R.string.chat_stop) }
            })
            stop.actionIntent.send()
        }
    }

    @Test fun globalPauseDuringTextOutcomeJudgmentReleasesTheRun() {
        val pause = MikaPause.get(InstrumentationRegistry.getInstrumentation().targetContext)
        assertFalse(pause.paused())
        try {
            checkTextWorkflow("请您今天发一下报告，谢谢。", RunOutcome.Done, PauseFlag.REASON) { app, _ ->
                // 和暂停 Mika 使用同一标记及两个任务入口，避免测试改动系统设置。
                assertTrue(pause.set(true))
                TaskService.pauseAll(app)
                app.workflows.haltForPause()
            }
        } finally {
            assertTrue(pause.set(false))
        }
    }

    private fun checkTextWorkflow(
        firstAnswer: String?, verdict: RunOutcome?, reason: String = "", interrupt: ((MikaApp, String) -> Unit)? = null,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as MikaApp
        val store = app.workflows.store
        store.load()
        assertFalse(app.taskState.busy.value)
        val finalAnswer = "报告请于今天发出。"
        val judgeCount = AtomicInteger()
        val nextStepCount = AtomicInteger()
        val judgeEntered = CompletableDeferred<Unit>()
        val releaseJudge = CompletableDeferred<Unit>()
        val judgeCancelled = CompletableDeferred<Unit>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                val text = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                val answer = when {
                    SideCalls.isRole(system, "outcome_judge") -> {
                        judgeCount.incrementAndGet()
                        val isLastStep = "TEXT_FIXTURE_TWO" in text
                        assertTrue(text, if (isLastStep) finalAnswer in text else firstAnswer.orEmpty() in text)
                        if (!isLastStep) {
                            judgeEntered.complete(Unit)
                            try { releaseJudge.await() } finally {
                                if (!releaseJudge.isCompleted) judgeCancelled.complete(Unit)
                            }
                        }
                        when {
                            isLastStep -> """{"outcome":"done","reason":""}"""
                            verdict == RunOutcome.Unknown -> "无法判断"
                            else -> """{"outcome":"${checkNotNull(verdict).wire}","reason":"$reason"}"""
                        }
                    }
                    !SideCalls.isMain(system) -> SideCalls.reply(system)
                    "TEXT_FIXTURE_TWO" in text -> {
                        nextStepCount.incrementAndGet()
                        assertTrue(text, checkNotNull(firstAnswer) in text)
                        finalAnswer
                    }
                    else -> firstAnswer ?: throw ModelError.Auth()
                }
                return ModelReply(listOf(Part.Text(answer)), StopReason.EndTurn, null)
            }
        }
        val template = store.saveTemplate(UUID.randomUUID().toString(), 0, "纯文字流程", listOf(
            WorkflowStep(title = "改写", instruction = "TEXT_FIXTURE_ONE 礼貌地改写原句。"),
            WorkflowStep(title = "缩短", instruction = "TEXT_FIXTURE_TWO 缩短上一句。"),
        ))
        testTasks.modelFactory = { _, _ -> model }
        // 不配轻量模型:开着「轻量步骤」的机器上,轻量模型只回文字会被退回、改问主模型,一步会数成两次;
        // 判结局退回主模型,假模型按角色分辨
        testTasks.lightModelFactory = { _, _ -> null }
        testTasks.visionModelFactory = { _, _ -> null }
        var id: String? = null
        try {
            val runId = app.workflows.start(template, "今天发报告。")
            id = runId
            if (firstAnswer != null) {
                assertNotNull("first outcome judge did not start", pollUntil(15_000) { Unit.takeIf { judgeEntered.isCompleted } })
                val current = store.data.value.runs.single { it.id == runId }.attempts.first().single()
                assertEquals(AttemptPhase.Running, current.phase)
                assertEquals(firstAnswer, app.conversations.turns(current.conversationId).single().outcome)
                if (interrupt == null) releaseJudge.complete(Unit) else {
                    interrupt(app, current.conversationId)
                    assertNotNull("outcome judge did not cancel", pollUntil(5_000) { Unit.takeIf { judgeCancelled.isCompleted } })
                }
            }
            val run = checkNotNull(pollUntil(90_000) {
                store.data.value.runs.find { it.id == runId }?.takeIf { it.phase in listOf(WorkflowPhase.Completed, WorkflowPhase.Review) }
            })
            assertNotNull("run slot was not released", pollUntil(10_000) {
                Unit.takeIf { !app.taskState.busy.value && app.taskState.runs.value.isEmpty() }
            })
            val step = run.attempts.first().single()
            assertEquals(firstAnswer.orEmpty(), step.result)
            val turn = app.conversations.turns(step.conversationId).single()
            if (firstAnswer != null) assertEquals(firstAnswer, turn.outcome) else assertEquals("failed", turn.status)
            if (verdict == RunOutcome.Done && interrupt == null) {
                assertEquals(run.toString(), WorkflowPhase.Completed, run.phase)
                assertEquals(2, run.completed)
                assertEquals(1, nextStepCount.get())
                assertEquals(2, judgeCount.get())
                assertEquals(finalAnswer, run.result)
                assertEquals(finalAnswer, app.conversations.turns(run.attempts.last().single().conversationId).single().outcome)
            } else {
                assertEquals(run.toString(), WorkflowPhase.Review, run.phase)
                assertEquals(AttemptPhase.Review, step.phase)
                assertEquals(0, nextStepCount.get())
                assertTrue(run.attempts.last().isEmpty())
                assertEquals("", run.result)
                if (interrupt != null) {
                    assertEquals(1, judgeCount.get())
                    assertEquals(reason, step.problem)
                    assertTrue(turn.result.isNullOrEmpty())
                } else if (verdict == null) {
                    assertEquals(0, judgeCount.get())
                    assertTrue(step.problem.isNotBlank())
                } else {
                    assertTrue(judgeCount.get() > 0)
                    assertEquals(reason, step.problem)
                }
            }
        } finally {
            releaseJudge.complete(Unit)
            if (pollUntil(10_000) { true.takeUnless { app.taskState.busy.value } } == null) {
                TaskService.cancel(context)
                pollUntil(10_000) { true.takeUnless { app.taskState.busy.value } }
            }
            testTasks.modelFactory = TaskEnvironment.defaultModelFactory
            testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
            testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            id?.let { runId ->
                store.data.value.runs.find { it.id == runId }?.attempts?.flatten()?.forEach { app.conversations.delete(it.conversationId) }
                store.deleteRun(runId)
            }
            store.deleteTemplate(template.id, template.revision)
        }
    }

    @Test fun serviceOpensSettingsThenPassesResultToNextStep() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = context.applicationContext as MikaApp
        val shell = DeviceSupport.shell()
        DeviceSupport.service()
        val launchCount = AtomicInteger()
        val judgeCount = AtomicInteger()
        var sawPrevious = false
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                fun reply(text: String) = ModelReply(listOf(Part.Text(text)), StopReason.EndTurn, null)
                // 后台另问的一次按结构认,见 SideCalls;这里只数结局判分、给标题换个名字
                if (!SideCalls.isMain(system)) return when {
                    SideCalls.isRole(system, "outcome_judge") -> { judgeCount.incrementAndGet(); reply("""{"outcome":"done","reason":"verified fixture"}""") }
                    SideCalls.isRole(system, "conversation_title") -> reply("多步骤真机测试")
                    else -> reply(SideCalls.reply(system))
                }
                val text = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
                if (text.contains("WORKFLOW_STEP_TWO")) {
                    sawPrevious = text.contains("SETTINGS_OPENED_724")
                    return reply("已根据上一步结果整理：系统设置已打开，未修改任何设置。")
                }
                if (launchCount.getAndIncrement() == 0) return ModelReply(listOf(Part.ToolCall("open-settings", "phone_launch_app", """{"package":"com.android.settings"}""")), StopReason.ToolUse, null)
                assertTrue(testTasks.agentDisplayId.value > 0)
                assertTrue(shell.topTaskId(testTasks.agentDisplayId.value) >= 0)
                return reply("SETTINGS_OPENED_724：已打开系统设置，没有修改设置。")
            }
        }
        val store = app.workflows.store
        store.load()
        assertFalse(app.taskState.busy.value)
        testTasks.modelFactory = { _, _ -> model }
        testTasks.lightModelFactory = { _, _ -> model }
        testTasks.visionModelFactory = { _, _ -> null }
        val template = store.saveTemplate(UUID.randomUUID().toString(), 0, "多步骤真机验证", listOf(
            WorkflowStep(title = "打开设置", instruction = "WORKFLOW_STEP_ONE 打开系统设置，不修改任何设置。"),
            WorkflowStep(title = "整理结果", instruction = "WORKFLOW_STEP_TWO 根据上一步结果写一句总结，不操作手机。")))
        var id: String? = null
        try {
            id = app.workflows.start(template, "只测试打开和总结")
            val runId = id
            val end = pollUntil(90_000) { store.data.value.runs.find { it.id == runId }?.takeIf { it.phase in listOf(WorkflowPhase.Completed, WorkflowPhase.Review) } }
            assertEquals(end.toString(), WorkflowPhase.Completed, end?.phase)
            assertTrue(sawPrevious)
            assertEquals(2, judgeCount.get())
            assertEquals(2, end!!.completed)
            assertTrue(end.result.contains("系统设置已打开"))
            pollUntil(10_000) { (!app.taskState.busy.value).takeIf { it } }
        } finally {
            TaskService.cancel(context)
            pollUntil(10_000) { (!app.taskState.busy.value).takeIf { it } }
            testTasks.modelFactory = TaskEnvironment.defaultModelFactory
            testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
            testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            id?.let { runCatching { store.deleteRun(it) } }
            store.deleteTemplate(template.id, template.revision)
        }
    }
}
