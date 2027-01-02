package com.wangzan101.mika.core.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleCallTest {
    private class Fake(override val name: String, val answer: suspend () -> String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = false, vision = false, contextTokens = 8000, reasoning = false)
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            return ModelReply(listOf(Part.Text(answer())), StopReason.EndTurn, null)
        }
    }

    private val logged = mutableListOf<String>()

    @Test fun everyKindOfFailureMovesOnToTheNextModelAndLeavesALogLine() = runBlocking {
        val broken = Fake("broken") { throw ModelError.BadResponse("boom") }
        val slow = Fake("slow") { delay(10_000); "late" }
        val vague = Fake("vague") { "not a number" }
        val good = Fake("good") { "42" }
        val reply = RoleCall(listOf(broken, slow, vague, good), timeoutMs = 50, log = logged::add)
            .call("answer", "sys", emptyList()) { it.toIntOrNull() }
        reply as RoleCall.Reply.Ok
        assertEquals(42, reply.value)
        assertSame(good, reply.model)
        assertEquals(3, logged.size)
        assertTrue(logged[0], "answer" in logged[0] && "broken" in logged[0] && "BadResponse" in logged[0])
        assertTrue("boom" !in logged[0])
        assertTrue(logged[1], "slow" in logged[1] && "50 ms" in logged[1])
        assertTrue(logged[2], "vague" in logged[2])
    }

    @Test fun errorsKeepTheirCauseButLogsOmitEchoedInput() = runBlocking {
        val input = "private notice text"
        val server = ModelError.Server(422, "invalid input: $input")
        val parser = IllegalArgumentException(input)
        for (error in listOf(server, parser)) {
            val model = Fake("test") { throw error }
            val failed = RoleCall(model, log = logged::add).call("notice", "sys", emptyList()) { it } as RoleCall.Reply.Failed
            assertSame(error, failed.error)
        }
        assertTrue(logged.first().contains("422"))
        assertTrue(logged.last().contains("IllegalArgumentException"))
        assertTrue(logged.none { input in it })
    }

    @Test fun whenNoModelAnswersTheLastReasonComesBackInsteadOfAnException() = runBlocking {
        val broken = Fake("a") { throw IllegalStateException("x") }
        val vague = Fake("b") { "" }
        val call = RoleCall(broken, vague, log = logged::add)
        val failed = call.call("r", "sys", emptyList()) { it.ifBlank { null } } as RoleCall.Reply.Failed
        assertEquals(RoleCall.Why.Unreadable, failed.why)
        assertNull(call.ask("r", "sys", "hi") { it.ifBlank { null } })
        // 同一个模型当备援不问第二遍
        assertEquals(1, Fake("same") { "" }.also { RoleCall(it, it, log = logged::add).ask("r", "s", "hi") { null } }.calls)
    }

    @Test fun aSharedTimeoutCoversAllModelsTogether() = runBlocking {
        val slow = Fake("slow") { delay(10_000); "late" }
        val never = Fake("never") { "ok" }
        val failed = RoleCall(slow, never, timeoutMs = 50, sharedTimeout = true, log = logged::add)
            .call("r", "sys", emptyList()) { it } as RoleCall.Reply.Failed
        assertEquals(RoleCall.Why.Timeout, failed.why)
        assertEquals(0, never.calls)
        assertEquals(1, logged.size)
    }

    @Test fun anUnreadableReplyCanBeAskedAgainForJsonOnTheSameModel() = runBlocking {
        var n = 0
        val model = Fake("m") { if (n++ == 0) "let me think" else """{"a":1}""" }
        val value = (RoleCall(model, log = logged::add).call("r", "sys", emptyList(), reaskJson = true) { ModelJson.firstObject(it) } as RoleCall.Reply.Ok).value
        assertEquals(1, value.size)
        assertEquals(2, model.calls)
    }

    @Test fun theCallersOwnCancellationStillPropagates() = runBlocking {
        val slow = Fake("slow") { delay(10_000); "late" }
        var finished = false
        val job = launch {
            RoleCall(slow, log = logged::add).ask("r", "sys", "hi") { it }
            finished = true
        }
        delay(50)
        job.cancel(CancellationException("stop"))
        job.join()
        assertEquals(false, finished)
        assertTrue(logged.isEmpty())
    }
}
