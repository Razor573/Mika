package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.SingleToolCall
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.search.WebSearchResult
import com.wangzan101.mika.core.testing.answerReply
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 并行工具调用的开关按每次请求带的工具定:展开屏幕操作就保持每轮一个调用(主循环对屏幕动作只执行第一个),
 * 只有只读、不碰屏幕的工具时才放开。
 */
class ModelCallerParallelSwitchTest {
    private class Recording : ChatModel {
        override val name = "m"
        override val capabilities = Capabilities(toolCalls = true, vision = true, contextTokens = 32_000, reasoning = false)
        val single = mutableListOf<Boolean>()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            single += SingleToolCall.active()
            return answerReply("ok")
        }
    }

    private val history = listOf(Message(Role.User, listOf(Part.Text("你好")), Author.User))
    private val search = object : WebSearch {
        override suspend fun search(query: String, count: Int): WebSearchResult = WebSearchResult.Success(emptyList())
    }

    @Test fun noLookupInstructionsWithoutWebOrFileTools() {
        val tools = toolDispatcher(FakeScreen())
        assertTrue(tools.promptSections(tools.offeredNow()).none { "independent lookups" in it })
    }

    @Test fun collapsedScreenEntriesDoNotDisableIndependentLookups() = runTest {
        val tools = toolDispatcher(FakeScreen(), webSearch = search)
        val model = Recording()
        val caller = ModelCaller(model, tools, null, RetryPolicy.NONE, {}, { 0 }).also { it.reset("") }
        val initial = tools.offeredNow()
        assertTrue(initial.any { it.name == "web_search" })
        assertTrue(initial.any { tools.surfaceOf(it.name) != null })
        val hint = tools.promptSections(initial).single { "independent lookups" in it }
        assertTrue("web_search" in hint && "phone_launch_app" !in hint)
        caller.ask(history, initial, step = 1)
        tools.expand("phone")
        assertTrue(tools.promptSections(tools.offeredNow()).none { "independent lookups" in it })
        caller.ask(history, tools.offeredNow(), step = 2)
        assertEquals(listOf(false, true), model.single)
    }

    @Test fun screenToolsInTheRequestKeepOneCallPerTurn() = runTest {
        val tools = toolDispatcher(FakeScreen(), webSearch = search)
        val all = tools.definitions()
        val screen = all.filter { tools.surfaceOf(it.name) != null }
        val reads = all.filter { tools.parallelSafe(it.name) }
        assertTrue("fixture has screen tools", screen.isNotEmpty())
        assertTrue("fixture has parallel reads", reads.any { it.name == "web_search" })
        assertTrue("screen tools are never parallel reads", screen.none { it in reads })

        val model = Recording()
        val caller = ModelCaller(model, tools, null, RetryPolicy.NONE, {}, { 0 }).also { it.reset("") }
        caller.ask(history, reads, step = 1)          // 只有只读工具:放开
        caller.ask(history, reads + screen, step = 2) // 屏幕工具展开了:每轮一个
        caller.ask(history, all, step = 3)            // 整套工具:每轮一个
        caller.ask(history, screen, step = 4)         // 没有可并行的:每轮一个
        assertEquals(listOf(false, true, true, true), model.single)
    }
}
