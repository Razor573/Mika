package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.TokenEstimate
import kotlinx.serialization.json.*

/** A model-facing view only; evidence, recordings and the diff source keep the tool's original result. */
internal object ScreenElementTable {
    const val KEY = "elementTables"

    fun hasRows(screen: JsonObject) = screen["elements"] is JsonArray || screen[KEY] is JsonArray

    fun text(result: JsonObject): String {
        val raw = result.toString()
        if (raw.length !in 180..2_000_000 || result["ok"] == JsonPrimitive(false)) return raw
        val nested = result["screen"] as? JsonObject
        val screen = nested ?: result
        if (KEY in screen || "base" in screen || screen["full"] == JsonPrimitive(false) ||
            ("snapshotId" !in screen && "currentApp" !in screen)) return raw
        val elements = screen["elements"] as? JsonArray ?: return raw
        if (elements.size < 3) return raw

        // Keep consecutive groups separate: a missing field is different from JSON null.
        val tables = mutableListOf<JsonElement>()
        var start = 0
        while (start < elements.size) {
            val keys = (elements[start] as? JsonObject)?.keys?.toList() ?: return raw
            var end = start + 1
            while (end < elements.size && (elements[end] as? JsonObject)?.keys?.toList() == keys) end++
            tables += buildJsonObject {
                put("columns", JsonArray(keys.map(::JsonPrimitive)))
                put("rows", JsonArray((start until end).map { JsonArray(elements[it].jsonObject.values.toList()) }))
            }
            start = end
        }
        val fields = screen.toMutableMap()
        fields.remove("elements")
        (screen["tree"] as? JsonArray)?.let { fields["tree"] = compactTree(it, elements) }
        fields[KEY] = JsonArray(tables)
        val view = JsonObject(fields)
        val packed = (if (nested == null) view else JsonObject(result + ("screen" to view))).toString()
        return if (packed.length <= raw.length * 0.94 && TokenEstimate.of(packed) < TokenEstimate.of(raw)) packed else raw
    }

    /** 只去掉按唯一 ref 能从表里取回的相同角色。保留层级、路径和勾选等状态,差量仍能按原路径应用。 */
    private fun compactTree(tree: JsonArray, elements: JsonArray): JsonArray {
        val roles = elements.map { it.jsonObject }.groupBy { it["ref"] }
            .mapValues { (_, rows) -> rows.singleOrNull()?.get("role") }
        fun nodes(list: JsonArray): JsonArray = JsonArray(list.map { value ->
            val node = value as? JsonObject ?: return@map value
            val ref = node["ref"] as? JsonPrimitive
            val role = node["role"] as? JsonPrimitive
            val fields = if (ref?.isString == true && role?.isString == true && roles[ref] == role) node - "role" else node
            val children = node["children"] as? JsonArray
            JsonObject(if (children == null) fields else fields + ("children" to nodes(children)))
        })
        return JsonArray(tree.map { value ->
            val window = value as? JsonObject ?: return@map value
            val roots = window["nodes"] as? JsonArray ?: return@map value
            JsonObject(window + ("nodes" to nodes(roots)))
        })
    }
}
