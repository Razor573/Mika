package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("v${++seq}", name, args)
private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
private fun observe() = tools(call("phone_observe"))
private fun waits(n: Int) = (1..n).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray()

/** FakeScreen 上有一个「搜索」按钮:这个回答的引文读到过。 */
private const val GROUNDED = "屏上有「搜索」按钮"
/** 不带调用的回复就是最终回答:原样交出,不另作核对;来源由代码从证据账本里找。 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopAnswerTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun loop(main: FakeModel, screen: FakeScreen = FakeScreen(), maxSteps: Int = 60, sink: RunSink = RunSink.NONE) =
        AgentLoop(main, toolDispatcher(screen), "BASE", maxSteps, sink = sink)

    /** 第 [i] 次请求最后一条消息里的提醒正文(运行时状态接在它后面)。 */
    private fun FakeModel.lastNotice(i: Int): String = ContextBuilder.bodyOf(requests[i].last()).orEmpty()

    // ---- 结局 ----

    @Test fun replyWithoutToolsEndsTheTask() = runTest {
        val r = loop(FakeModel(text("你好!有什么可以帮你?"))).run("你好")
        com.wangzan101.mika.core.testing.assertAnswered("你好!有什么可以帮你?", r)
        // 回答不另作核对:不是核实过,也不是没能核实
        assertTrue("$r", r is TaskState.Succeeded && !r.reviewed && !r.verified && !r.doubtful)
    }

    /** 判「没动手就收尾」的假模型:每次回同一个判词。 */
    private fun checked(main: FakeModel, judge: FakeModel) =
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", followThrough = FollowThrough(judge))

    // 什么工具都没调就说做不了、或说这就去做(#1633:带屏幕的一句不经前台,直接到这里):退回一次;再说一遍就照收
    @Test fun answerThatDidNothingIsSentBackOnce() = runTest {
        for ((verdict, key) in listOf("REFUSED" to "refused_untried_nudge", "STARTED_NOTHING" to "promised_nothing_nudge")) {
            val main = FakeModel(text("抱歉，我没法操作你的手机"), observe(), text(GROUNDED))
            val r = checked(main, FakeModel(text(verdict))).run("打开微信回复他") as TaskState.Succeeded
            assertEquals(GROUNDED, r.answer)
            assertEquals(Feedback[key], main.lastNotice(1))
        }
        val judge = FakeModel(text("REFUSED"))
        val main = FakeModel(text("抱歉，我没法操作你的手机"), text("真的做不了：没有权限"))
        assertEquals("真的做不了：没有权限", (checked(main, judge).run("打开微信回复他") as TaskState.Succeeded).answer)
        assertEquals(1, judge.requests.size)
    }

    // 判词说没问题、或动过手之后的回答:照常交出;动过手的不问
    @Test fun ordinaryAnswersAreNotSentBack() = runTest {
        val chat = FakeModel(text("你好!有什么可以帮你?"))
        assertEquals("你好!有什么可以帮你?", (checked(chat, FakeModel(text("FINE"))).run("你好") as TaskState.Succeeded).answer)
        assertEquals(1, chat.requests.size)
        val judge = FakeModel(text("REFUSED"))
        checked(FakeModel(observe(), text("没找到，做不了")), judge).run("打开微信回复他")
        assertEquals(0, judge.requests.size)
    }

    // 用户同意了一次操作,模型却没做就回了话:提醒一次照做或说明为什么不做;第二次照常收下,不再提醒
    @Test fun approvalThenTextIsNudgedOnce() = runTest {
        val main = FakeModel(
            observe(), tools(call("request_confirmation", """{"action":"send","target":"张三","content":"转账 ¥25","amount":"¥25","app":"com.x"}""")),
            text("好的,我现在去发送"), text("没有发出去:找不到发送按钮"),
        )
        val l = loop(main)
        val run = async { l.run("给张三发明天见") }
        advanceUntilIdle()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(true)
        val r = run.await() as TaskState.Succeeded
        assertEquals("没有发出去:找不到发送按钮", r.answer)
        val nudge = main.lastNotice(3)
        assertTrue(nudge, "approved" in nudge && "张三" in nudge)
        assertEquals(4, main.requests.size)
    }

    // 改了状态之后没有重新读过就回答:回答说的结果没人看过,先提醒一次去读;读过了照常交出,只整理来源
    @Test fun answerReadsLastChangeAndOnlyCollectsSources() = runTest {
        val main = FakeModel(tools(call("phone_tap", """{"x":1,"y":1}""")), text("点好了"), observe(), text("点好了"))
        val sink = ListSink()
        val result = loop(main, sink = sink).run("点一下") as TaskState.Succeeded
        assertEquals("点好了", result.answer)
        assertFalse(result.reviewed)
        assertEquals(4, main.requests.size)
        assertTrue(main.lastNotice(2).contains("Look at the current screen"))
        assertTrue(sink.events.any { it is RunEvent.Sources })
        assertFalse(sink.events.any { it is RunEvent.AnswerCheck || it is RunEvent.Verifier })
    }

    // 报了失败的动作什么也没改成:回答前不为它要求再读一遍
    @Test fun failedActionNeedsNoReadBeforeTheAnswer() = runTest {
        val screen = FakeScreen().apply { result = ActionResult.Failed("ref_expired") }
        val main = FakeModel(tools(call("phone_tap", """{"x":1,"y":1}""")), text("没点上"))
        val result = loop(main, screen).run("点一下") as TaskState.Succeeded
        assertEquals("没点上", result.answer)
        assertEquals(2, main.requests.size)
    }

    @Test fun emptyReplyIsNudgedOnce() = runTest {
        val main = FakeModel(text(""), observe(), text(GROUNDED))
        val r = loop(main).run("找搜索")
        assertTrue("$r", r is TaskState.Succeeded && r.answer == GROUNDED)
        assertEquals(Feedback["empty_reply"], main.lastNotice(1))
    }

    @Test fun secondEmptyReplyEndsTheTask() = runTest {
        val r = loop(FakeModel(text(""), text(""))).run("找搜索")
        assertEquals(StopRules.noAnswer(), r)
    }

    @Test fun truncatedReplyIsNotAnAnswer() = runTest {
        val main = FakeModel(ModelReply(listOf(Part.Text("我先打")), StopReason.MaxTokens, null), observe(), text(GROUNDED))
        val r = loop(main).run("找搜索")
        assertTrue("$r", r is TaskState.Succeeded && r.answer == GROUNDED)
        assertEquals(Feedback["truncated_reply"], main.lastNotice(1))
    }

    @Test fun textWithToolCallsIsNarration() = runTest {
        lateinit var l: AgentLoop
        var seen: TaskState? = null
        val base = FakeScreen()
        val screen = object : com.wangzan101.mika.core.screen.uistate.ScreenPort by base {
            override suspend fun snapshot(): com.wangzan101.mika.core.screen.uistate.ScreenSnapshot = base.snapshot().also { if (seen == null) seen = l.state.value }
        }
        val main = FakeModel(ModelReply(listOf(Part.Text("先看看首页"), call("phone_observe")), StopReason.ToolUse, null), text(GROUNDED))
        l = AgentLoop(main, toolDispatcher(screen), "BASE")
        val r = l.run("找搜索")
        val running = seen as TaskState.Running
        assertEquals("先看看首页", running.narration)
        // 进度说明不是回答:任务接着做,回答是后面那条不带调用的回复
        assertEquals(GROUNDED, (r as TaskState.Succeeded).answer)
    }

    @Test fun finalTurnAnswersInText() = runTest {
        val main = FakeModel(*waits(2), observe(), text(GROUNDED))
        val r = loop(main, maxSteps = 3).run("看看首页")
        assertEquals(listOf("end_not_done"), main.offeredTools.last())
        assertTrue("$r", r is TaskState.Succeeded && r.answer == GROUNDED)
    }


    // ---- 来源 ----

    @Test fun sourcesComeFromTheLedger() = runTest {
        val sink = ListSink()
        val r = loop(FakeModel(observe(), text(GROUNDED)), sink = sink).run("找搜索") as TaskState.Succeeded
        val s = r.sources.single()
        assertEquals("com.x", s.place); assertEquals(1, s.step); assertEquals("read", s.kind); assertTrue(s.obsId > 0)
        assertEquals(r.sources, sink.events.filterIsInstance<RunEvent.Sources>().single().items)
    }

    @Test fun chatHasNoSources() = runTest {
        val r = loop(FakeModel(text("你好"))).run("你好") as TaskState.Succeeded
        assertTrue(r.sources.isEmpty())
    }
}
