package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.agent.EachCursor
import com.wangzan101.mika.core.agent.EachRunner
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.screen.uistate.session
import com.wangzan101.mika.core.screen.uistate.screenAttempt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `do_each`:对列表里的每个条目跑同一段步骤(打开→操作→返回),一轮一条,不让模型逐条过脑子。
 * 循环引擎(找下一个→跳过已做→滚动找更多→到底即停)是 [EachRunner]/ScrollCursor,本工具只负责三件事:
 * 按 item 匹配当前屏的条目、把 body 整段交给 phone_run(复用它的逐步重找与条件等待)、滚动找更多。
 * 每条结束给一份紧凑摘要,N 轮压成 1 轮,而不是逐条截图。
 */
internal object DoEach : PhoneTool {
    override val verb = Verb.DoEach
    override val risk = Risk.Write
    override val composite = true
    override val def = ToolDef("do_each", Prompts.tool("do_each"), mapOf(
        "item" to buildJsonObject {
            put("type", "object")
            put("description", "How to recognize one list item on the current screen.")
            put("properties", buildJsonObject {
                put("role", buildJsonObject { put("type", "string"); put("description", "Accessibility role each item has (e.g. Button, ViewGroup).") })
                put("text", buildJsonObject { put("type", "string"); put("description", "Substring every item's label contains.") })
                put("resourceId", buildJsonObject { put("type", "string"); put("description", "Substring of the items' resource id.") })
            })
            put("additionalProperties", false)
        },
        "body" to buildJsonObject {
            put("type", "array"); put("minItems", 1); put("maxItems", 30)
            put("description", "Steps to run for ONE item, in order. Use \"@item\" as targetText to act on the current item. End with the step that returns to the list (usually back) when each body opens an item.")
            put("items", buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("op", buildJsonObject { put("type", "string"); put("enum", JsonArray(listOf("tap", "type", "clear", "scroll", "swipe", "key", "back", "wait", "assert", "observe").map(::JsonPrimitive))) })
                    for (key in listOf("targetText", "resourceId", "role", "text", "packageName", "direction", "whenText", "key"))
                        put(key, buildJsonObject { put("type", "string") })
                    for (key in listOf("x", "y", "amount", "timeoutMs", "startX", "startY", "endX", "endY", "durationMs"))
                        put(key, buildJsonObject { put("type", "integer") })
                    put("present", buildJsonObject { put("type", "boolean") })
                    put("pressEnter", buildJsonObject { put("type", "boolean") })
                })
                put("required", JsonArray(listOf(JsonPrimitive("op"))))
                put("additionalProperties", false)
            })
        },
        "on_error" to buildJsonObject { put("type", "string"); put("enum", JsonArray(listOf(JsonPrimitive("stop"), JsonPrimitive("skip")))); put("description", "When one item's body fails: stop (default; report and leave the rest) or skip (mark done and continue).") },
        "reveal" to buildJsonObject { put("type", "string"); put("enum", JsonArray(listOf(JsonPrimitive("scroll"), JsonPrimitive("none")))); put("description", "How to find more items when the visible ones are done: scroll (default) or none.") },
        "max_items" to buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 50); put("description", "Safety cap on items processed per call (default 20).") },
    ), listOf("item", "body"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ctx.session.textOnly { run(a, ctx) }

    private suspend fun run(a: Args, ctx: ToolContext): ToolExecution {
        val item = a.o["item"] as? JsonObject ?: throw ArgError("item", "must be an object")
        val role = item.s("role")
        val text = item.s("text")
        val resourceId = item.s("resourceId")
        if (role == null && text == null && resourceId == null) throw ArgError("item", "need role, text or resourceId")

        val body = a.o["body"] as? JsonArray ?: throw ArgError("body", "must be an array")
        if (body.isEmpty() || body.size > 30) throw ArgError("body", "must have 1-30 steps")

        val onError = when (a.str("on_error") ?: "stop") {
            "stop" -> EachRunner.OnError.Stop
            "skip" -> EachRunner.OnError.Skip
            else -> throw ArgError("on_error", "must be stop or skip")
        }
        val reveal = when (a.str("reveal") ?: "scroll") {
            "scroll" -> true
            "none" -> false
            else -> throw ArgError("reveal", "must be scroll or none")
        }
        val maxItems = a.int("max_items", 1, 50) ?: 20

        val sub = ctx.sub ?: return failed("actions_unavailable")

        val runner = EachRunner(role, text, onError)
        var subIndex = 0
        var interrupted: String? = null
        val observations = mutableListOf<List<JsonObject>>()
        var remaining = 4_096
        var truncated = false
        // @item 按 ref 直点:read 用登记式的读屏(ref 才能被 tap 解析),并把这一屏的 snapshotId 交给这轮动作。
        var currentSnapshotId: String? = null
        val summary = runner.run(
            read = {
                val snapshot = screenAttempt { ctx.session.snapshot(internal = true) }
                currentSnapshotId = snapshot?.snapshotId
                if (snapshot == null) {
                    interrupted = "screen_unavailable"
                    emptyList()
                } else {
                    val r = PhoneAutomationEngine.find(snapshot, PhoneAutomationEngine.Query(text = text, resourceId = resourceId, role = role), 100)
                    (r["matches"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                }
            },
            scroll = {
                if (reveal) {
                    val args = buildJsonObject { put("direction", "down"); put("amount", 3) }
                    val result = sub.run(Part.ToolCall("${ctx.callId}.${++subIndex}.phone_scroll", "phone_scroll", args.toString())).content
                    if (result["ok"] != JsonPrimitive(true)) interrupted = result.s("reason") ?: result.s("error") ?: "scroll_failed"
                    else if ("app_switched" in result || "opened" in result) interrupted = "app_switched"
                }
            },
            doItem = { current ->
                val resolved = JsonArray(body.map { resolveItem(it, current, currentSnapshotId) })
                val result = sub.run(Part.ToolCall("${ctx.callId}.${++subIndex}.phone_run", "phone_run", buildJsonObject { put("commands", resolved) }.toString()))
                val ok = result.content["ok"] == JsonPrimitive(true)
                if (!ok) {
                    val reason = result.content.s("reason") ?: result.content.s("error") ?: "item_failed"
                    if (reason !in setOf("condition_unmet", "target_not_found", "ambiguous_target")) interrupted = reason
                }
                // 仅保留按条件读到的值,按尝试顺序归属。同名项或失败项都不能错位。
                val rows = mutableListOf<JsonObject>()
                for (step in (result.content["steps"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
                    if (step.s("op") != "observe" || step["values"] !is JsonArray) continue
                    val data = JsonObject(step.filterKeys { it == "n" || it == "values" || it == "truncated" })
                    val cost = data.toString().length
                    if (cost > remaining) { truncated = true; break }
                    remaining -= cost
                    rows += data
                }
                observations.add(rows)
                ok
            },
            maxItems = maxItems,
            interrupted = { interrupted != null },
        )

        val stoppedAt = summary.stoppedAt
        val reason = interrupted ?: when (stoppedAt) {
            null -> null
            "__guard__" -> "max_items_reached"
            else -> "item_failed"
        }
        return ToolExecution(buildJsonObject {
            put("ok", reason == null)
            put("done", summary.done)
            put("failed", summary.failed)
            stoppedAt?.takeIf { it != "__guard__" }?.let { put("stoppedAt", it) }
            reason?.let { put("reason", it) }
            if (truncated) put("observationsTruncated", true)
            put("perItem", JsonArray(summary.perItem.mapIndexed { i, o ->
                buildJsonObject {
                    put("item", o.contentKey)
                    put("ok", o.ok)
                    if (observations[i].isNotEmpty()) put("observations", JsonArray(observations[i]))
                }
            }))
        })
    }

    /** 把 body 里指代本轮条目的 @item 换成这条的 ref + snapshotId(直接点,不靠名字回找);其余原样,整段交给 phone_run。 */
    private fun resolveItem(step: JsonElement, item: EachCursor.Item, snapshotId: String?): JsonElement {
        val o = step as? JsonObject ?: return step
        val tt = (o["targetText"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (tt != "@item") return o
        val ref = item.ref.takeIf { it.isNotBlank() }
        if (ref == null || snapshotId == null) return o
        return buildJsonObject {
            o.forEach { (k, v) -> if (k != "targetText") put(k, v) }
            put("ref", ref)
            put("snapshotId", snapshotId)
        }
    }

    private fun failed(error: String) = ToolExecution(buildJsonObject { put("ok", false); put("error", error) })

    private fun JsonObject.s(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}
