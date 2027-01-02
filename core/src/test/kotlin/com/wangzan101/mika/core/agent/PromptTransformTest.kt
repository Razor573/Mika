package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.testing.fakeModel
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PromptTransformTest {
    @Test fun requestContextIsScopedAndDoesNotReplaceInstructions() = runTest {
        val m = fakeModel { answer("ok") }
        AgentLoop(m, toolDispatcher(FakeScreen()), SystemPrompt.identity(), promptTransform = { "base" },
            requestContext = { words -> if (words == "hotel") "Berlin" else null }).run("hotel")
        val prompt = m.requests.single().system
        org.junit.Assert.assertTrue(prompt.startsWith("base\n") && prompt.endsWith("Berlin"))
        org.junit.Assert.assertFalse(m.requests.single().messages.toString().contains("Berlin"))
    }

    @Test fun contextFailureTimeoutOrOversizeDoesNotBreakRequests() = runTest {
        for (provide in listOf<suspend (String) -> String?>({ error("offline") },
            { kotlinx.coroutines.delay(1_000); "late" }, { "x".repeat(2_049) }, { null })) {
            val m = fakeModel { answer("ok") }
            AgentLoop(m, toolDispatcher(FakeScreen()), SystemPrompt.identity(), promptTransform = { "base" },
                requestContext = provide).run("see records")
            assertEquals("base", m.requests.single().system)
        }
    }

    @Test fun promptTransformAppliesToSystemPrompt() = runTest {
        val m = fakeModel { answer("hi") }
        AgentLoop(m, toolDispatcher(FakeScreen()), SystemPrompt.identity(), promptTransform = { "X" }).run("t")
        assertEquals("X", m.requests.single().system)
    }
}
