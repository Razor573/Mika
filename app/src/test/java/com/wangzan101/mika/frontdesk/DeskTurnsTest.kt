package com.wangzan101.mika.frontdesk

import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.core.agent.DeskTurn
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.DeskLedger
import com.wangzan101.mika.core.frontdesk.DeskTaskPort
import com.wangzan101.mika.core.frontdesk.DeskToolExecutor
import com.wangzan101.mika.core.frontdesk.DeskTools
import com.wangzan101.mika.core.frontdesk.DispatchOutcome
import com.wangzan101.mika.core.frontdesk.ReplyContext
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 前台一轮(聊天页和外部入口共用的那一份)。 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeskTurnsTest {
    @get:Rule val tmp = TemporaryFolder()

    private object NoPort : DeskTaskPort {
        override fun dispatch(words: String, note: String, parentConversation: String, resultOf: String?) = DispatchOutcome.Failed("none")
        override fun state(taskId: String): StateFlow<TaskState>? = null
        override fun queuePosition(taskId: String): Int? = null
        override fun steer(taskId: String, words: String) = false
        override fun answer(taskId: String, words: String) = false
        override fun cancel(taskId: String) = false
    }

    private class SaysBrain(val words: String) : DeskBrain {
        val seeded = mutableListOf<List<Turn>>()
        var boundary = 0
        override fun seed(prior: List<Turn>, foldBefore: Int) {
            boundary = foldBefore
            seed(prior)
        }
        override suspend fun reply(userText: String, ctx: ReplyContext) { ctx.say(words) }
        override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) {}
        override suspend fun notice(text: String, ctx: ReplyContext) {}
        override fun remember(assistantText: String) {}
        override fun seed(prior: List<Turn>) { seeded += prior }
    }

    private fun TestScope.turns(store: ConversationStore) = DeskTurns(
        store, { id, words -> DeskToolExecutor(NoPort, DeskLedger(), words, { 0L }, id) }, { _, _ -> },
        backgroundScope, StandardTestDispatcher(testScheduler),
    )

    @Test fun eachNewBrainUsesTheSavedFoldWithoutLosingTheOriginalWords() = runTest {
        val store = ConversationStore(tmp.newFolder())
        repeat(4) { store.append("c", Turn("question $it", "字".repeat(900), DeskTurn.STATUS, runId = "r$it", atMs = it.toLong())) }
        val line = turns(store).line("c")
        assertEquals(ConversationStore.FoldResult.Saved, store.compactDeskHistory("c"))
        repeat(2) { n ->
            val brain = SaysBrain("ok")
            line.queue.withLock { line.reply(brain, "follow-up", "reply$n", 8L + n, object : DeskTurnSink {}) }
            assertEquals(2, brain.boundary)
            assertEquals("question 0", brain.seeded.single().first().userText)
            assertEquals(4 + n, brain.seeded.single().size)
        }
    }

    @Test fun externalWriteFailureIsVisibleWithoutLosingLocalUiFallback() = runTest {
        // 用普通文件代替对话目录，让写入确定失败。
        val line = turns(ConversationStore(tmp.newFile())).line("c")
        val turn = Turn("question", "answer", DeskTurn.STATUS, via = "Claude")
        val failure = runCatching { line.persist(turn) }.exceptionOrNull()
        assertEquals(true, failure is java.io.IOException)
        line.persist(turn.copy(via = null))
    }

    @Test fun externalPersistOfDeletedConversationFailsWhileChatPersistStaysSilent() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("旧话", "旧回话", DeskTurn.STATUS))
        val turns = turns(store)
        runCurrent()
        val line = turns.line("c")
        store.delete("c")
        val external = Turn("question", "answer", DeskTurn.STATUS, via = "Claude")
        val failure = runCatching { line.persist(external) }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        line.persist(external.copy(via = null))
        assertTrue(store.turns("c").isEmpty())
    }

    @Test fun everyEntryGetsTheSameLineSoOneConversationHasOneQueue() = runTest {
        val turns = turns(ConversationStore(tmp.newFolder()))
        assertSame(turns.line("c"), turns.line("c"))
        assertSame(turns.line("c").queue, turns.line("c").queue)
    }

    @Test fun wordsFromAnotherAssistantAreStoredWithWhereTheyCameFrom() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("在 Mika 里说的", "好", DeskTurn.STATUS))
        val line = turns(store).line("c")
        val brain = SaysBrain("好的,我去查。")
        val outcome = line.queue.withLock { line.reply(brain, "帮我比较三款扫地机器人", "desk-1", 5L, object : DeskTurnSink {}, via = "Claude") }
        assertEquals("好的,我去查。", outcome.spoken)
        // 存下的按时刻排,这一轮按用户的话找
        val saved = store.turns("c").single { it.runId == "desk-1" }
        assertEquals("Claude", saved.via)
        assertEquals("帮我比较三款扫地机器人", saved.userText)
        assertEquals("好的,我去查。", saved.outcome)
        // 垫给前台的是存下的轮次,在 Mika 里说的也在
        assertEquals(listOf("在 Mika 里说的"), brain.seeded.single().map { it.userText })
    }

    /** 按步说话的前台:每一项是一步说的话(空串是这一步没开口)。 */
    private class RoundsBrain(val rounds: List<String>) : DeskBrain {
        override suspend fun reply(userText: String, ctx: ReplyContext) {
            rounds.forEachIndexed { i, words -> if (i > 0) ctx.nextRound(); if (words.isNotEmpty()) ctx.say(words) }
        }
        override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) {}
        override suspend fun notice(text: String, ctx: ReplyContext) {}
        override fun remember(assistantText: String) {}
        override fun seed(prior: List<Turn>) {}
    }

    // 一轮只留一句回话:看到工具结果后又开口,就换掉前面几步说的;后面不开口,前面说的就是回话
    @Test fun aTurnKeepsTheWordsOfTheLastRoundThatSpoke() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val line = turns(store).line("c")
        val live = mutableListOf<String>()
        val sink = object : DeskTurnSink { override suspend fun said(now: String) { live += now } }
        suspend fun turn(id: String, vararg rounds: String) =
            line.queue.withLock { line.reply(RoundsBrain(rounds.toList()), "看下我的主页", id, 1L, sink) }.spoken
        assertEquals("已经开始了:点「我」进主页,读昵称和数据。", turn("d1", "我来接着操作。", "", "已经开始了:点「我」进主页,读昵称和数据。"))
        assertEquals("好,我去查。", turn("d2", "好,我去查。", ""))
        assertEquals("已经开始了:点「我」进主页,读昵称和数据。", store.turns("c").single { it.runId == "d1" }.outcome)
        // 聊天页上同样是换掉,不是接在后面
        assertEquals("已经开始了:点「我」进主页,读昵称和数据。", live[1])
    }

    @Test fun aSilentSuccessfulRetryClearsOnlyTheSupersededRefusal() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val line = turns(store).line("c")
        val live = mutableListOf<String>()
        val sink = object : DeskTurnSink { override suspend fun said(now: String) { live += now } }
        suspend fun turn(id: String, correction: String) = line.queue.withLock {
            val brain = object : DeskBrain by SaysBrain("") {
                override suspend fun reply(userText: String, ctx: ReplyContext) {
                    ctx.say("不能操作")
                    ctx.nextRound()
                    if (correction.isNotEmpty()) ctx.say(correction)
                    ctx.retractRefusal("不能操作")
                }
            }
            line.reply(brain, "打开微信", id, 1L, sink).spoken
        }
        assertEquals("", turn("d1", ""))
        assertEquals(listOf("不能操作", ""), live)
        assertEquals("", store.turns("c").single { it.runId == "d1" }.outcome)
        assertEquals("正在打开", turn("d2", "正在打开"))
    }

    // 删除后旧入口的迟到回话不写回;删后复用编号时换新入口,迟到的删除通知不把新入口丢掉
    @Test fun deletingAConversationDropsLateRepliesAndStartsAFreshLineWhenTheIdIsReused() = runTest {
        val store = ConversationStore(tmp.newFolder())
        store.append("c", Turn("旧话", "旧回话", DeskTurn.STATUS))
        val turns = turns(store)
        runCurrent()
        val stale = turns.line("c")
        assertEquals(0L, stale.epoch)

        // 删除通知还没被收走(没 runCurrent):按旧代次写回也不该把对话写回来
        store.delete("c")
        val fresh = turns.line("c")
        assertNotSame(stale, fresh)
        assertTrue(fresh.epoch > stale.epoch)
        stale.persist(Turn("迟到的回话", "旧", DeskTurn.STATUS))
        assertTrue(store.turns("c").isEmpty())

        // 删后新触发的计划在原编号下留下结果;新入口照常写入,旧入口的回话仍被丢弃
        store.append("c", Turn("定时结果", "早上好", "succeeded"), runEpoch = store.epoch("c"))
        stale.persist(Turn("迟到的回话", "旧", DeskTurn.STATUS))
        fresh.persist(Turn("新话", "新回话", DeskTurn.STATUS))
        assertEquals(listOf("定时结果", "新话"), store.turns("c").map { it.userText })
        // 迟到的删除通知只丢掉旧入口,新入口还在
        assertSame(fresh, turns.line("c"))
    }

    @Test fun externalDeskTurnsPropagateMcpProvenanceEvenOnSharedConversationLine() = runTest {
        val store = ConversationStore(tmp.newFolder())
        val seenProvenances = mutableListOf<RunProvenance>()
        val recordingPort = object : DeskTaskPort by NoPort {
            private var seq = 0
            override fun dispatch(
                words: String,
                note: String,
                parentConversation: String,
                resultOf: String?,
            ): DispatchOutcome = dispatch(words, note, parentConversation, resultOf, RunProvenance())

            override fun dispatch(
                words: String,
                note: String,
                parentConversation: String,
                resultOf: String?,
                provenance: RunProvenance,
            ): DispatchOutcome {
                seenProvenances += provenance
                return DispatchOutcome.Started("task-${++seq}")
            }

            override suspend fun dispatchWithFiles(
                parentConversation: String,
                prepare: suspend (child: String) -> String?,
            ): DispatchOutcome = dispatchWithFiles(parentConversation, RunProvenance(), prepare)

            override suspend fun dispatchWithFiles(
                parentConversation: String,
                provenance: RunProvenance,
                prepare: suspend (child: String) -> String?,
            ): DispatchOutcome {
                seenProvenances += provenance
                return DispatchOutcome.Started("task-${++seq}")
            }
        }
        val turns = DeskTurns(
            store,
            { id, words -> DeskToolExecutor(recordingPort, DeskLedger(), words, { 0L }, id) },
            { _, _ -> },
            backgroundScope,
            StandardTestDispatcher(testScheduler),
        )
        val line = turns.line("shared")
        val dispatchBrain = object : DeskBrain {
            override suspend fun reply(userText: String, ctx: ReplyContext) {
                ctx.callTool(
                    DeskTools.DISPATCH,
                    buildJsonObject {
                        put("words", userText)
                        put("title", "task")
                    },
                )
            }
            override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) {}
            override suspend fun notice(text: String, ctx: ReplyContext) {}
            override fun remember(assistantText: String) {}
            override fun seed(prior: List<Turn>) {}
        }

        // 1. Local UI turn gets RunOrigin.Ui / Attendance.Present
        line.queue.withLock { line.reply(dispatchBrain, "local ui request", "ui-1", 1L, object : DeskTurnSink {}) }
        // 2. External MCP turn on the SAME line gets RunOrigin.Mcp / Attendance.Reachable
        line.queue.withLock {
            line.reply(
                dispatchBrain,
                "remote mcp request",
                "mcp-1",
                2L,
                object : DeskTurnSink {},
                via = "Claude",
                provenance = RunProvenance(RunOrigin.Mcp, Attendance.Reachable),
            )
        }
        // 3. External MCP attachment dispatch also gets RunOrigin.Mcp / Attendance.Reachable
        line.dispatchFiles(
            line.remember("attached mcp file"),
            "file.txt",
            provenance = RunProvenance(RunOrigin.Mcp, Attendance.Reachable),
        ) { "attached mcp file" }

        assertEquals(
            listOf(
                RunProvenance(RunOrigin.Ui, Attendance.Present),
                RunProvenance(RunOrigin.Mcp, Attendance.Reachable),
                RunProvenance(RunOrigin.Mcp, Attendance.Reachable),
            ),
            seenProvenances,
        )
    }
}
