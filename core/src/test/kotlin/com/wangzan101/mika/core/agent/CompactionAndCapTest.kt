package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.learn.memory.TaskMemory
import com.wangzan101.mika.core.learn.memory.TaskMemoryPersistence
import com.wangzan101.mika.core.learn.memory.TaskMemoryStep
import com.wangzan101.mika.core.learn.memory.TaskMemoryStore
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.TokenEstimate
import com.wangzan101.mika.core.model.GeminiCodec
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.StreamingChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.Usage
import com.wangzan101.mika.core.model.usage.UsagePurpose
import com.wangzan101.mika.core.model.usage.UsageSink
import com.wangzan101.mika.core.model.usage.UsageSource
import com.wangzan101.mika.core.model.usage.metered
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.run.record.RunSink
import com.wangzan101.mika.core.testing.TOOLS
import com.wangzan101.mika.core.testing.answerReply
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.screen.uistate.ActionResult
import com.wangzan101.mika.core.screen.uistate.ScreenPort
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiElement
import com.wangzan101.mika.core.screen.uistate.UiTreeNode
import com.wangzan101.mika.core.screen.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CompactionAndCapTest {
    private var seq = 0
    private val task = Message(Role.User, listOf(Part.Text("Inspect settings and report")), Author.User)

    private fun obsRound(step: Int, treePad: String = "item-$step"): List<Message> {
        val id = "o${++seq}"
        val tree = """[{"id":1,"type":"application","layer":1,"nodes":[{"role":"FrameLayout","bounds":[0,0,1080,2400],"children":[{"role":"TextView","text":"$treePad","bounds":[24,100,900,180]}]}]}]"""
        val json = """{"ok":true,"currentApp":"com.example","snapshotId":"s$step","elements":[{"ref":"@e$step","role":"Button","name":"$treePad"}],"tree":$tree}"""
        return listOf(
            Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_observe", "{}")), Author.Mika),
            Message(Role.Tool, listOf(Part.ToolResult(id, json, false)), Author.Mika),
        )
    }

    private fun tapRound(step: Int): List<Message> {
        val id = "t${++seq}"
        return listOf(
            Message(Role.Assistant, listOf(Part.ToolCall(id, "phone_tap", """{"target":"btn-$step"}""")), Author.Mika),
            Message(Role.Tool, listOf(Part.ToolResult(id, """{"ok":true,"changed":true}""", false)), Author.Mika),
        )
    }

    @Test fun prefixStaysAppendOnlyUntilTriggerIsCrossed() {
        val compressor = ContextCompressor(TOOLS)
        val allObs = (1..30).map { obsRound(it, treePad = "screen-tree-$it") }
        fun historyAt(steps: Int) = listOf(task) + allObs.take(steps).flatten()

        for (step in 1..30) {
            val out = compressor.compress(historyAt(step), contextTokens = 1_000_000)
            assertFalse("step $step should stay append-only (trigger=${out.trigger})", out.rewritten)
            assertEquals(0, out.foldedSteps)
            assertNull(out.trigger)
        }
    }

    private fun geminiWireTokenCount(system: String, messages: List<Message>, tools: List<ToolSpec>, vision: Boolean = true): Int {
        val toolTokens = tools.sumOf { spec ->
            val el = Json.parseToJsonElement(spec.parametersJsonSchema)
            val clean = GeminiCodec.sanitize(el)
            val hasProps = (clean as? JsonObject)?.get("properties")?.let { it is JsonObject && it.isNotEmpty() } == true
            val params = if (hasProps) clean.toString() else ""
            TokenEstimate.of(spec.name + spec.description + params)
        }
        val msgTokens = messages.sumOf { m ->
            m.parts.sumOf { p ->
                when (p) {
                    is Part.Image -> if (vision) 258 else 14
                    is Part.Text -> TokenEstimate.of(p.text)
                    is Part.Thinking -> 0
                    is Part.ToolCall -> TokenEstimate.of(p.name) + TokenEstimate.of(p.argsJson)
                    is Part.ToolResult -> TokenEstimate.of(p.content)
                }
            }
        }
        return TokenEstimate.of(system) + toolTokens + msgTokens
    }

    @Test fun geminiEstimatorTracksActualTokensWithScreenshotsThinkingSchemasAndMemoryWithoutEveryStepCompaction() = runTest {
        var reads = 0
        val largeTreeChildren = (1..30).map { i ->
            UiTreeNode("TextView", listOf(0, i * 60, 1000, i * 60 + 50), text = "Product row $i specification details and pricing \$${500 + i * 25}")
        }
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                reads++
                val win = UiWindowTree(1, "application", 1, "Shop-$reads", "com.shop.app", true, true, largeTreeChildren)
                val els = (1..8).map { i ->
                    UiElement("@e$i", "button", "Item-$reads-$i", 100, i * 60, listOf(0, i * 60, 500, i * 60 + 50), null, true, false, false)
                }
                return ScreenSnapshot("snap-$reads", "com.shop.app", els, 1080, 2400, windows = listOf(win))
            }
            override suspend fun screenshotPng() = byteArrayOf(1, 2, 3, 4)
            override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true)
        }
        val memStore = TaskMemoryStore(
            object : TaskMemoryPersistence {
                override fun load() = listOf(
                    TaskMemory(
                        id = "mem-1",
                        goal = "Compare phones",
                        conclusion = "Checked prices",
                        apps = listOf("com.shop.app"),
                        sites = emptyList(),
                        createdAt = 1L,
                        steps = listOf(
                            TaskMemoryStep(10L, "open app", "opened"),
                            TaskMemoryStep(20L, "search phone", "detail ".repeat(400)),
                        ),
                    ),
                )
                override fun save(items: List<TaskMemory>) {}
            },
            clock = { 100L },
            ids = { "mem-1" },
        )

        var callNum = 0
        val rawMain = object : ChatModel {
            override val name = "gemini-4-hydrogen"
            override val provider = "vertex"
            override val capabilities = Capabilities(vision = true, contextTokens = 1_000_000, toolCalls = true, reasoning = true)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                val cur = ++callNum
                val actualIn = geminiWireTokenCount(system, messages, tools, vision = true)
                val usage = Usage(inputTokens = actualIn, outputTokens = 120, cachedInputTokens = (actualIn * 0.7).toInt(), reasoningTokens = 90)
                if (cur > 32) {
                    return ModelReply(listOf(Part.Thinking("t".repeat(1_200)), Part.Text("Done 32 steps")), StopReason.EndTurn, usage)
                }
                val toolCall = when (cur % 4) {
                    1 -> Part.ToolCall("g$cur", "phone_observe", "{}")
                    2 -> Part.ToolCall("g$cur", "task_memory_search", """{"query":"phones"}""")
                    3 -> Part.ToolCall("g$cur", "task_memory_step", """{"id":"mem-1","step":2}""")
                    else -> Part.ToolCall("g$cur", "phone_tap", """{"ref":"@e1","snapshotId":"snap-$reads"}""")
                }
                return ModelReply(
                    listOf(Part.Thinking("reasoning ".repeat(180)), toolCall),
                    StopReason.ToolUse,
                    usage,
                )
            }
        }
        // Wrap with metered() using a user-friendly provider name ("Vertex AI") to verify wireProvider unwrapping works in prod!
        val meteredMain = rawMain.metered(UsageSource("v1", "Vertex AI", rawMain.name, UsagePurpose.Main), UsageSink { _, _ -> })

        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }
        val end = AgentLoop(
            model = meteredMain,
            tools = toolDispatcher(screen, visionEnabled = true, taskMemory = memStore),
            basePrompt = SystemPrompt.identity(),
            maxSteps = 40,
            sink = sink,
        ).run("Browse 32 steps with screenshots and memory")

        assertTrue("Expected Succeeded, got $end", end is TaskState.Succeeded)
        val replies = events.filterIsInstance<RunEvent.ModelReply>()
        assertEquals(33, replies.size)

        // Estimator must closely track actual inputTokens on all steps after step 1 (no 1.2x-3x blowup).
        for (r in replies.drop(1)) {
            val est = r.estimatedInputTokens ?: 0
            val actual = r.inputTokens ?: 0
            assertTrue("Step ${r.step}: actual=$actual must be <= 100k", actual <= 100_000)
            val diffRatio = abs(est - actual).toDouble() / actual.coerceAtLeast(1)
            assertTrue("Step ${r.step}: est=$est diverged from actual=$actual (ratio=$diffRatio)", diffRatio <= 0.15)
        }

        // Trigger-based compaction does NOT fire on step count alone when 32 steps fit well under the 1M window.
        val compactedSteps = replies.filter { it.compactionTrigger != null }.map { it.step to it.compactionTrigger }
        assertEquals(emptyList<Pair<Int, String?>>(), compactedSteps)
        val compressedEvents = events.filterIsInstance<RunEvent.Compressed>()
        assertEquals(0, compressedEvents.size)
    }

    @Test fun multiRoleLightAndMainAnchorsAreIsolatedWhenLightCompacts() = runTest {
        val main = FakeModel(
            ModelReply(listOf(Part.ToolCall("m1", "phone_observe", "{}")), StopReason.ToolUse, Usage(20_000, 50, 0)),
            ModelReply(listOf(Part.Text("main done")), StopReason.EndTurn, Usage(21_000, 30, 15_000)),
            contextTokens = 1_000_000,
        )
        // Light has a tiny 4k context window so step 2 forces Light compaction (and clearAnchorsFor(ROLE_LIGHT)).
        val light = FakeModel(
            ModelReply(listOf(Part.ToolCall("l1", "phone_tap", """{"target":"a"}""")), StopReason.ToolUse, Usage(2_000, 20, 0)),
            ModelReply(listOf(Part.ToolCall("l2", "phone_tap", """{"target":"b"}""")), StopReason.ToolUse, Usage(2_200, 20, 0)),
            contextTokens = 4_000,
        )
        val router = ModelRouter(main, light)
        val caller = ModelCaller(main, toolDispatcher(FakeScreen()), router, SpeedFlags(lightSteps = true), RetryPolicy.NONE, {}, { 0 })
        caller.reset("SYSTEM")

        val h = mutableListOf<Message>(
            Message(Role.User, listOf(Part.Text("task")), Author.User),
        )
        // Step 1 on Main -> anchor Main at 20,000 + 50 resent.
        val (r1, u1) = caller.askRouted(h, emptyList(), step = 1, using = main)
        val m1 = Message(Role.Assistant, r1.parts, Author.Mika)
        caller.noteReply(m1, u1, r1.usage)
        h += m1
        h += Message(Role.Tool, listOf(Part.ToolResult("m1", """{"ok":true}""", false)), Author.Mika)

        // Add pad in Light's size_trigger zone (2,250..3,000 for 4k window), well under Main's 1M.
        val bigPad = "x".repeat(9_600)
        val lightMsg = Message(Role.User, listOf(Part.Text(bigPad)), Author.Mika)
        h += lightMsg
        val (lr1, lu1) = caller.askRouted(h, emptyList(), step = 2, using = light)
        assertEquals(light, lu1)
        assertEquals("size_trigger", caller.lastCallDiagnostics?.compactionTrigger)

        // Next call on Main MUST still trust Main's anchor (20,000 + 50 + delta ~ 25k), NOT fall back to unanchored estimate!
        // Note: unanchored h only has 4k tokens of text, whereas Main's anchor says 20,000 + 50 + 4,000 * 1.2 = ~24,850!
        caller.askRouted(h, emptyList(), step = 3, using = main)
        val estMainStep3 = caller.lastCallDiagnostics?.estimatedInputTokens ?: 0
        assertTrue(
            "Main anchor must survive Light compaction (expected >= 24_000 anchored, got $estMainStep3)",
            estMainStep3 >= 24_000,
        )
    }
}
