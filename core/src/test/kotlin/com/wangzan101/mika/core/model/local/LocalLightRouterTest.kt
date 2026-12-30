package com.wangzan101.mika.core.model.local

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LocalLightRouterTest {
    private val sampleMessages = listOf(
        Message(Role.User, listOf(Part.Text("Generate a short title")), Author.User),
    )

    private fun textReply(text: String) = ModelReply(
        parts = listOf(Part.Text(text)),
        stopReason = StopReason.EndTurn,
        usage = null,
    )

    private fun fakeModel(
        modelName: String,
        onComplete: suspend (String, List<Message>, List<ToolSpec>) -> ModelReply,
    ): ChatModel = object : ChatModel {
        override val capabilities = Capabilities(
            toolCalls = false,
            vision = false,
            contextTokens = 4096,
            reasoning = false,
        )
        override val name: String = modelName
        override suspend fun complete(
            system: String,
            messages: List<Message>,
            tools: List<ToolSpec>,
        ): ModelReply = onComplete(system, messages, tools)
    }

    @Test
    fun autoModeUsesLocalWhenConfidentAndNeverPassesTools() = runTest {
        var cloudCalled = false
        var passedTools: List<ToolSpec>? = null
        val escalations = mutableListOf<Pair<SmallTaskKind, String>>()

        val router = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = {
                fakeModel("local-gemma") { _, _, tools ->
                    passedTools = tools
                    textReply("Groceries List")
                }
            },
            cloudModel = {
                fakeModel("cloud") { _, _, _ ->
                    cloudCalled = true
                    textReply("Cloud Title")
                }
            },
            onEscalation = { kind, reason -> escalations += kind to reason },
        )

        val reply = router.askSmallTask(SmallTaskKind.Title, "Summarize title", sampleMessages)
        assertEquals("Groceries List", (reply.parts.single() as Part.Text).text)
        assertEquals(emptyList<ToolSpec>(), passedTools)
        assertFalse(cloudCalled)
        assertTrue(escalations.isEmpty())
    }

    @Test
    fun autoModeEscalatesOnUncertaintyTimeoutAndException() = runTest {
        val escalations = mutableListOf<Pair<SmallTaskKind, String>>()

        // 1. Uncertainty
        val uncertainRouter = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = { fakeModel("local") { _, _, _ -> textReply("I'm not sure about this category.") } },
            cloudModel = { fakeModel("cloud") { _, _, _ -> textReply("billing") } },
            onEscalation = { kind, reason -> escalations += kind to reason },
        )
        val r1 = uncertainRouter.askSmallTask(SmallTaskKind.Classification, "Classify", sampleMessages)
        assertEquals("billing", (r1.parts.single() as Part.Text).text)
        assertEquals(SmallTaskKind.Classification to "local_uncertain", escalations.last())

        // 2. Timeout
        val timeoutRouter = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = {
                fakeModel("local") { _, _, _ ->
                    delay(20_000L)
                    textReply("too late")
                }
            },
            cloudModel = { fakeModel("cloud") { _, _, _ -> textReply("cloud triage") } },
            localTimeoutMs = 500L,
            onEscalation = { kind, reason -> escalations += kind to reason },
        )
        val r2 = timeoutRouter.askSmallTask(SmallTaskKind.Triage, "Triage", sampleMessages)
        assertEquals("cloud triage", (r2.parts.single() as Part.Text).text)
        assertEquals(SmallTaskKind.Triage to "local_timeout", escalations.last())

        // 3. Exception
        val errorRouter = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = { fakeModel("local") { _, _, _ -> throw RuntimeException("gpu crash") } },
            cloudModel = { fakeModel("cloud") { _, _, _ -> textReply("cleaned text") } },
            onEscalation = { kind, reason -> escalations += kind to reason },
        )
        val r3 = errorRouter.askSmallTask(SmallTaskKind.DictationCleanup, "Clean", sampleMessages)
        assertEquals("cleaned text", (r3.parts.single() as Part.Text).text)
        assertTrue(escalations.last().second.startsWith("local_error:"))
    }

    @Test
    fun localModeKeepsUncertainLocalReplyButFallsBackOnError() = runTest {
        val router = LocalLightRouter(
            mode = { LightProviderMode.Local },
            localModel = { fakeModel("local") { _, _, _ -> textReply("I am not sure") } },
            cloudModel = { fakeModel("cloud") { _, _, _ -> textReply("cloud answer") } },
        )
        val r1 = router.askSmallTask(SmallTaskKind.Triage, "Triage", sampleMessages)
        assertEquals("I am not sure", (r1.parts.single() as Part.Text).text)

        val fallbackRouter = LocalLightRouter(
            mode = { LightProviderMode.Local },
            localModel = { null },
            cloudModel = { fakeModel("cloud") { _, _, _ -> textReply("cloud fallback") } },
        )
        val r2 = fallbackRouter.askSmallTask(SmallTaskKind.Title, "Title", sampleMessages)
        assertEquals("cloud fallback", (r2.parts.single() as Part.Text).text)
    }

    @Test
    fun cloudModeFallsBackToLocalOnlyForOfflineFallback() = runTest {
        val failingCloud = fakeModel("cloud") { _, _, _ -> throw RuntimeException("no internet") }
        val workingLocal = fakeModel("local") { _, _, _ -> textReply("offline local reply") }

        val router = LocalLightRouter(
            mode = { LightProviderMode.Cloud },
            localModel = { workingLocal },
            cloudModel = { failingCloud },
        )

        val offline = router.askSmallTask(SmallTaskKind.OfflineFallback, "Help", sampleMessages)
        assertEquals("offline local reply", (offline.parts.single() as Part.Text).text)

        try {
            router.askSmallTask(SmallTaskKind.Title, "Title", sampleMessages)
            fail("Expected cloud error to propagate for non-OfflineFallback tasks")
        } catch (e: RuntimeException) {
            assertEquals("no internet", e.message)
        }
    }

    @Test
    fun isUncertainDetectsBlankAndMarkers() {
        val router = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = { null },
            cloudModel = { null },
        )
        assertTrue(router.isUncertain(textReply("   ")))
        assertTrue(router.isUncertain(textReply("I'm not sure what that means")))
        assertTrue(router.isUncertain(textReply("Cannot determine the intent")))
        assertTrue(router.isUncertain(textReply("Unable to decide between options")))
        assertFalse(router.isUncertain(textReply("Meeting Notes")))
    }
}
