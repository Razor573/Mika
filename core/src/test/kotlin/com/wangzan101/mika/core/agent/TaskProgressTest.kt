package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.screen.observation.ObsKind
import com.wangzan101.mika.core.screen.observation.Observation
import com.wangzan101.mika.core.screen.observation.Place
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskProgressTest {
    @Test fun editableTodosRemainSeparateFromEvidenceAndMayBeCleared() {
        val events = mutableListOf<RunEvent>()
        val tracker = TaskProgressTracker({ 1L }, events::add)
        fun report(body: String) = tracker.acceptParsed(CompletionPlanBlock.fromCall(body), 1)
        assertTrue(report("""{"criteria":["A","B"],"todos":[{"text":"先查", "done":false}]}"""))
        assertEquals(listOf(TaskTodo("先查", false)), tracker.todos)
        assertTrue(report("""{"todos":[{"text":"已改方案", "done":true}]}"""))
        assertEquals(listOf(TaskTodo("已改方案", true)), tracker.todos)
        assertTrue(tracker.pending(2)!!.contains("[x] \"已改方案\""))
        assertTrue(tracker.pending(2)!!.contains("Pending goal IDs"))
        assertFalse(tracker.plan.complete)
        assertTrue(tracker.plan.confirmedIds.isEmpty())
        assertEquals(1, events.filterIsInstance<RunEvent.Criteria>().size)
        assertFalse(report("""{"criteria":["B"],"todos":[]}"""))
        assertTrue(tracker.todos.isNotEmpty())
        assertTrue(report("""{"confirmed":[{"id":1,"evidence":"已查到"}]}"""))
        assertEquals(1, tracker.todos.size)
        assertTrue(report("""{"todos":[]}"""))
        assertTrue(tracker.todos.isEmpty())
        assertEquals(setOf(1), tracker.plan.confirmedIds)
    }

    @Test fun todoStatusSurvivesUpdatesAndHistoryButNeverConfirmsGoals() {
        val events = mutableListOf<RunEvent>()
        val tracker = TaskProgressTracker({ 1L }, events::add)
        fun report(rows: String) = tracker.acceptParsed(CompletionPlanBlock.fromCall("""{"todos":$rows}"""), 2)
        val rows = """[{"text":"A","status":"in_progress"},{"text":"B","status":"blocked"},{"text":"C","status":"done"},{"text":"D","status":"pending"}]"""
        assertTrue(report(rows))
        assertTrue(report(rows))
        assertEquals(1, events.size)
        assertEquals(listOf("in_progress", "blocked", "done", "pending"), tracker.todos.map { it.status.wire })
        assertTrue(tracker.pending(3)!!.contains("[!]"))
        assertFalse(tracker.plan.complete)
        assertFalse(report("""[{"text":"A","status":"done","done":false}]"""))
        assertFalse(report("""[{"text":"A","status":"invented"}]"""))
        assertEquals(tracker.todos, TaskTodo.latest(events.map { RunEvent.decode(RunEvent.encode(it)) }))
        assertTrue(report("[]"))
        assertTrue(TaskTodo.latest(events).isEmpty())
    }

    @Test fun malformedOrUnboundedTodoListsAreRejected() {
        val row = """{"text":"read","done":true}"""
        for (invalid in listOf("{}", """[{"text":" ","done":true}]""", """[{"text":"ok","done":"true"}]""",
            "[" + List(9) { row }.joinToString(",") + "]", "[" + row.replace("read", "x".repeat(97)) + "]")) {
            assertTrue(CompletionPlanBlock.fromCall("""{"todos":$invalid}""").errors.isNotEmpty())
        }
    }

    @Test fun progressBlockMergesQuantityAndBoundaryWithoutLeakingIntoNarration() {
        val first = CompletionPlanBlock.extract("""
            <task_progress>{"criteria":["36 条都已保存"],"metric":{"name":"已保存","done":12,"total":36,"boundary":"第 12 条"},"complete":false}</task_progress>
            继续保存
        """.trimIndent())
        assertEquals("继续保存", first.text)
        assertTrue(first.errors.isEmpty())
        val plan = CompletionPlan().apply(first.updates.single())
        assertEquals(listOf("36 条都已保存"), plan.criteria)
        assertEquals(12, plan.metric?.done)
        assertEquals("第 12 条", plan.metric?.boundary)
        assertFalse(plan.complete)

        val update = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":36,"boundary":"第 36 条"}}</task_progress>""")
        val done = plan.apply(update.updates.single())
        assertEquals(36, done.metric?.done)
        assertEquals(36, done.metric?.total)
        assertEquals("第 36 条", done.metric?.boundary)
        assertTrue(done.complete)
        assertEquals("已保存 · 36/36 · 第 36 条", done.metric?.state()?.display)

        val event = RunEvent.decode(RunEvent.encode(done.event(7))) as RunEvent.Criteria
        assertEquals(RunEvent.Progress("已保存", 36, 36, "第 36 条"), event.progress)
        assertTrue(event.complete)
    }

    @Test fun explicitCriteriaCompletionDoesNotRequireAMetric() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"criteria":["已回答目标"],"complete":true}</task_progress>完成""")
        val plan = CompletionPlan().apply(parsed.updates.single())
        assertTrue(plan.complete)
        assertNull(plan.metric)
        assertEquals("完成", parsed.text)
    }

    @Test fun invalidConfirmationsAndDuplicatesCannotAdvanceOrRefreshTheChecklist() {
        val events = mutableListOf<RunEvent>()
        val tracker = TaskProgressTracker({ 0L }, events::add)
        fun update(step: Int, json: String) = tracker.accept("<task_progress>$json</task_progress>", step)
        update(1, """{"criteria":["A","B"]}""")
        update(2, """{"confirmed":[{"id":1,"evidence":"observed A"}]}""")
        update(3, """{"confirmed":[{"id":3,"evidence":"out of range"}]}""")
        update(4, """{"confirmed":[{"id":2,"evidence":"  "}]}""")
        update(4, """{"criteria":["B","A"]}""")
        update(5, """{"confirmed":[{"id":1,"evidence":"A again"}]}""")
        assertEquals(3, events.filterIsInstance<RunEvent.State>().count { it.name == "task_progress_invalid" })
        assertEquals(2, events.filterIsInstance<RunEvent.Criteria>().size)
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1), true), tracker.state(5)?.goals)
        update(6, """{"confirmed":[{"id":2,"evidence":"observed B"}]}""")
        assertEquals(GoalChecklist(listOf("A", "B"), setOf(1, 2), false), tracker.state(10)?.goals)
        assertNull(tracker.pending(10))
        val saved = RunEvent.decode(RunEvent.encode(events.last())) as RunEvent.Criteria
        assertEquals(setOf(1, 2), saved.confirmedIds)
    }

    @Test fun subquantityForSingleGoalDoesNotFinishTheTask() {
        val tracker = TaskProgressTracker({ 0L }) {}
        tracker.accept("""<task_progress>{"criteria":["总结五篇笔记"],"metric":{"name":"已读","scope":"part","done":4,"total":5}}</task_progress>""", 1)
        tracker.accept("""<task_progress>{"metric":{"done":5}}</task_progress>""", 2)
        assertFalse(tracker.plan.complete)
        tracker.accept("""总结好了<task_progress>{"confirmed":[{"id":1,"evidence":"已给出三点小结"}]}</task_progress>""", 3)
        assertTrue(tracker.plan.complete)
    }

    @Test fun malformedProgressIsRemovedAndReportedWithoutBreakingTheReply() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":-1}}</task_progress>继续""")
        assertEquals("继续", parsed.text)
        assertTrue(parsed.updates.isEmpty())
        assertTrue(parsed.errors.isNotEmpty())
        assertFalse(CompletionPlan().complete)
    }

    @Test fun incompleteProgressIsHiddenFromStreamingAndReportedAtTheEnd() {
        assertEquals("保存", CompletionPlanBlock.visible("保存<task_pro"))
        assertEquals("保存", CompletionPlanBlock.visible("保存<task_progress>{\"done\":"))
        assertEquals("前后", CompletionPlanBlock.visible("前<task_progress>{\"done\":1}</task_progress>后"))
        val parsed = CompletionPlanBlock.extract("继续<task_progress>{\"done\":")
        assertEquals("继续", parsed.text)
        assertTrue(parsed.errors.any { "unclosed" in it })
    }

    @Test fun onlyRealNewDataResetsTheStreak() {
        val tracker = NewDataTracker()
        fun seen(text: String, verb: Verb = Verb.Observe) = tracker.after(verb, exec(text))
        assertFalse(seen("第 1 条"))
        assertFalse(seen("第 1 条"))
        assertEquals(1, tracker.stale)
        assertFalse(seen("第 1 条", Verb.Tap)) // 非采集调用既不清零也不递增
        assertEquals(1, tracker.stale)
        assertFalse(seen("第 2 条", Verb.Scroll))
        assertEquals(0, tracker.stale)
        // 滚动、滑动没读到新内容不算一次:列表还在加载、滚到底换方向都是正常的长滚动
        repeat(NewDataTracker.LIMIT * 2) { assertFalse(seen("第 2 条", Verb.Scroll)); assertFalse(seen("第 2 条", Verb.Swipe)) }
        assertEquals(0, tracker.stale)
        repeat(NewDataTracker.LIMIT - 1) { assertFalse(seen("第 2 条")) }
        assertTrue(seen("第 2 条"))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun overlappingScreensWithAnyNewContentAreProgress() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Scroll, exec("旧条目\n新条目 1")))
        assertFalse(tracker.after(Verb.Scroll, exec("新条目 1\n新条目 2")))
        assertEquals(0, tracker.stale)
    }

    @Test fun newResultsFromOtherToolsAlsoResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        // 命令跑出新结果、子 Agent 交回新成果:任务仍在推进,不能算进连续的采集重复
        assertFalse(tracker.after(Verb.RunCommand, exec("测试 1 通过")))
        assertEquals(0, tracker.stale)
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.SpawnAgent, exec("子 Agent:检查完成")))
        assertEquals(0, tracker.stale)
        // 重复的采集结果仍然累计
        repeat(NewDataTracker.LIMIT - 1) { assertFalse(tracker.after(Verb.Observe, exec("第 1 条"))) }
        assertTrue(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun repeatedResultsFromOtherToolsDoNotResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        // 和上次一样的结果不是新进展:既不清零也不递增
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertEquals(1, tracker.stale)
    }

    private fun exec(text: String) = ToolExecution(
        buildJsonObject { put("ok", true) },
        observations = listOf(Observation(ObsKind.Read, text, place = Place.app("example.app"))),
    )
}
