package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal object GeminiCodec {
    const val SKIP_SIGNATURE = com.wangzan101.mika.core.model.SKIP_SIGNATURE

    private val json = Json { ignoreUnknownKeys = true }

    // Strict intersection of Vertex AI v1 Schema and Gemini API v1beta Schema (OpenAPI 3.0 subset).
    // Anything not on this allowlist (e.g. x-mcp-header, additionalProperties, $schema, exclusiveMinimum,
    // definitions, $defs, $ref, uniqueItems) is stripped recursively before sending to Gemini or Vertex.
    internal val ALLOWED_SCHEMA_KEYS = setOf(
        "type",
        "format",
        "title",
        "description",
        "nullable",
        "enum",
        "items",
        "maxItems",
        "minItems",
        "properties",
        "required",
        "minProperties",
        "maxProperties",
        "minimum",
        "maximum",
        "minLength",
        "maxLength",
        "pattern",
        "example",
        "anyOf",
        "propertyOrdering",
        "default",
    )

    private val STRUCTURAL_SCHEMA_KEYS = setOf(
        "properties",
        "items",
        "required",
        "anyOf",
        "enum",
        "propertyOrdering",
    )

    private val PRIMITIVE_SCHEMA_KEYS = ALLOWED_SCHEMA_KEYS - STRUCTURAL_SCHEMA_KEYS - setOf("type", "format")

    private val ALLOWED_STRING_FORMATS = setOf("enum", "date-time")
    private val ALLOWED_INTEGER_FORMATS = setOf("int32", "int64")
    private val ALLOWED_NUMBER_FORMATS = setOf("float", "double")
    private const val MAX_REF_DEPTH = 12

    fun buildPayload(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
        vision: Boolean,
        maxOutputTokens: Int? = null,
        reasoningEffort: String? = null,
        googleSearch: Boolean = false,
        model: String = "",
    ): JsonObject {
        val systemText = (listOf(system) + messages.filter { it.role == Role.System }
            .map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } })
            .filter { it.isNotBlank() }.joinToString("\n\n")
        val effectiveEffort = resolveEffectiveEffort(reasoningEffort, model)
        return buildJsonObject {
            if (systemText.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", systemText) }) }
            }
            if (tools.isNotEmpty() || googleSearch) put("tools", buildJsonArray {
                if (tools.isNotEmpty()) add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray { tools.forEach { add(toolJson(it)) } })
                })
                if (googleSearch) add(buildJsonObject {
                    putJsonObject("googleSearch") {}
                })
            })
            put("contents", buildContents(messages, vision))
            if (maxOutputTokens != null || effectiveEffort != null) putJsonObject("generationConfig") {
                maxOutputTokens?.let { put("maxOutputTokens", it) }
                effectiveEffort?.let { effort ->
                    putJsonObject("thinkingConfig") {
                        if (effort == "none") put("thinkingBudget", 0)
                        else {
                            put("includeThoughts", true)
                            put("thinkingLevel", effort.uppercase())
                        }
                    }
                }
            }
        }
    }

    internal fun resolveEffectiveEffort(reasoningEffort: String?, model: String): String? {
        val lowerModel = model.trim().lowercase()
        val isGemini4 = lowerModel.contains("gemini-4")
        val normalized = reasoningEffort?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalized != null) {
            return when (normalized) {
                "none" -> if (isGemini4) "low" else "none"
                // Vertex gemini-3.8-flash and gemini-4-hydrogen reject THINKING_LEVEL_MINIMAL with HTTP 400.
                "minimal" -> "low"
                else -> normalized
            }
        }
        return null
    }

    // 只在 schema 位置按 Gemini / Vertex OpenAPI 白名单清洗;properties 是 名称->schema 的映射,名称本身不动
    fun sanitize(el: JsonElement, isRoot: Boolean = false): JsonElement =
        sanitizeNode(el, isRoot = isRoot, root = el as? JsonObject, seenRefs = emptySet(), depth = 0)

    private fun sanitizeNode(
        el: JsonElement,
        isRoot: Boolean,
        root: JsonObject?,
        seenRefs: Set<String>,
        depth: Int,
    ): JsonElement {
        return when (el) {
        is JsonObject -> {
            // Resolve local #/definitions/... or #/$defs/... references when present in root so
            // definitions/refs are never sent while preserving parameter structure.
            val ref = (el["\$ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (ref != null && root != null && ref !in seenRefs && depth < MAX_REF_DEPTH) {
                val resolved = resolveLocalRef(root, ref)
                if (resolved != null) {
                    val base = sanitizeNode(resolved, isRoot = false, root = root, seenRefs = seenRefs + ref, depth = depth + 1) as? JsonObject
                    val siblings = JsonObject(el.filterKeys { it != "\$ref" })
                    val own = if (siblings.isEmpty()) JsonObject(emptyMap())
                    else sanitizeNode(siblings, isRoot = isRoot, root = root, seenRefs = seenRefs + ref, depth = depth + 1) as? JsonObject
                    val merged = linkedMapOf<String, JsonElement>()
                    base?.forEach { (bk, bv) -> merged[bk] = bv }
                    own?.forEach { (ok, ov) -> mergeSchemaEntry(merged, ok, ov) }
                    if (!isRoot && merged.isEmpty()) merged["type"] = JsonPrimitive("string")
                    return JsonObject(merged)
                }
            }

            val out = linkedMapOf<String, JsonElement>()
            val rawType = el["type"]
            val constVal = el["const"]

            el.forEach { (k, v) ->
                when {
                    k == "properties" && v is JsonObject ->
                        out[k] = JsonObject(v.mapValues { sanitizeNode(it.value, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1) })
                    // default / example carry literal JSON values (google.protobuf.Value), not nested schemas
                    k == "default" || k == "example" -> out[k] = v
                    k == "enum" && v is JsonArray -> {
                        val strings = v.filter { it is JsonPrimitive && it.isString }
                        if (strings.isNotEmpty()) out[k] = JsonArray(strings)
                    }
                    k == "required" && v is JsonArray -> {
                        val req = v.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString && p.content.isNotBlank() }?.content }.distinct()
                        if (req.isNotEmpty()) out[k] = JsonArray(req.map(::JsonPrimitive))
                    }
                    k == "propertyOrdering" && v is JsonArray -> {
                        val ordering = v.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString && p.content.isNotBlank() }?.content }.distinct()
                        if (ordering.isNotEmpty()) out[k] = JsonArray(ordering.map(::JsonPrimitive))
                    }
                    k == "type" && v is JsonArray -> {
                        val types = v.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                        val nonNull = types.filter { it != "null" && it.isNotBlank() }
                        out["type"] = JsonPrimitive(nonNull.firstOrNull() ?: "string")
                        if ("null" in types && "nullable" !in el) out["nullable"] = JsonPrimitive(true)
                    }
                    k == "type" && v is JsonPrimitive && v.isString && v.content == "null" -> {
                        out["type"] = JsonPrimitive("string")
                        if ("nullable" !in el) out["nullable"] = JsonPrimitive(true)
                    }
                    k == "type" && v is JsonPrimitive && v.isString && v.content.isNotBlank() ->
                        out["type"] = v
                    k == "items" && v is JsonObject ->
                        out["items"] = sanitizeNode(v, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1)
                    k == "items" && v is JsonArray -> {
                        val first = v.firstOrNull() as? JsonObject
                        out["items"] = first?.let { sanitizeNode(it, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1) }
                            ?: buildJsonObject { put("type", "string") }
                    }
                    // allOf is not in the Gemini/Vertex OpenAPI Schema subset: sanitize & merge branches inline
                    k == "allOf" && v is JsonArray -> {
                        v.mapNotNull { it as? JsonObject }.forEach { branch ->
                            val clean = sanitizeNode(branch, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1) as? JsonObject
                                ?: return@forEach
                            clean.forEach { (bk, bv) -> mergeSchemaEntry(out, bk, bv) }
                        }
                    }
                    // oneOf 在 Gemini 里没有,按 anyOf 发(只是放宽了「恰好一个」)
                    (k == "anyOf" || k == "oneOf") && v is JsonArray -> {
                        val nonNull = v.filterNot { branch ->
                            val obj = branch as? JsonObject ?: return@filterNot false
                            val t = obj["type"]
                            (t is JsonPrimitive && t.isString && t.content == "null") ||
                                (t is JsonArray && t.all { it is JsonPrimitive && it.isString && it.content == "null" })
                        }
                        if (nonNull.size < v.size && "nullable" !in el) out["nullable"] = JsonPrimitive(true)
                        val cleanBranches = nonNull.map { sanitizeNode(it, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1) }
                        if (cleanBranches.size == 1 && cleanBranches[0] is JsonObject) {
                            (cleanBranches[0] as JsonObject).forEach { (bk, bv) -> if (bk !in out) out[bk] = bv }
                        } else if (cleanBranches.isNotEmpty() && "anyOf" !in out) {
                            out["anyOf"] = JsonArray(cleanBranches)
                        }
                    }
                    k == "format" && v is JsonPrimitive && v.isString ->
                        out["format"] = v
                    // Strict allowlist: keep only remaining primitive fields on PRIMITIVE_SCHEMA_KEYS, drop everything else
                    // (including x-mcp-header, additionalProperties, $schema, exclusiveMinimum, definitions, malformed structural primitives, etc.)
                    k in PRIMITIVE_SCHEMA_KEYS && v is JsonPrimitive ->
                        out[k] = v
                    else -> Unit
                }
            }

            if (constVal != null && constVal !is kotlinx.serialization.json.JsonNull) {
                if (constVal is JsonPrimitive && constVal.isString && "enum" !in out) {
                    out["enum"] = JsonArray(listOf(constVal))
                }
                if ("type" !in out && constVal is JsonPrimitive) {
                    val inferred = when {
                        constVal.isString -> "string"
                        constVal.content == "true" || constVal.content == "false" -> "boolean"
                        constVal.content.toLongOrNull() != null -> "integer"
                        constVal.content.toDoubleOrNull() != null -> "number"
                        else -> null
                    }
                    if (inferred != null) out["type"] = JsonPrimitive(inferred)
                }
            }

            if (rawType !is JsonArray && "type" !in out) {
                when {
                    "items" in out -> out["type"] = JsonPrimitive("array")
                    "properties" in out -> out["type"] = JsonPrimitive("object")
                }
            }

            val effType = (out["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content

            // Filter format strictly by resolved type so unsupported formats (e.g. uri, email, uuid) are stripped.
            val rawFormat = (out.remove("format") as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (rawFormat != null) {
                val allowedFormats = when (effType) {
                    "string" -> ALLOWED_STRING_FORMATS
                    "integer" -> ALLOWED_INTEGER_FORMATS
                    "number" -> ALLOWED_NUMBER_FORMATS
                    else -> emptySet()
                }
                if (rawFormat in allowedFormats) out["format"] = JsonPrimitive(rawFormat)
            }

            if (effType == "array" && out["items"] !is JsonObject) {
                out["items"] = buildJsonObject { put("type", "string") }
            }

            if (effType != null && effType != "object") {
                out.remove("properties")
                out.remove("required")
                out.remove("propertyOrdering")
            } else if (effType == "object") {
                // 没写 properties 的嵌套 object 是「任意键值」(内置 do_steps 的 args、read_script 的 args 都是),照原样发;
                // 降成 string 会让模型传字符串、工具按「必须是对象」拒掉
                val propsObj = (out["properties"] as? JsonObject)?.takeIf { it.isNotEmpty() }
                if (propsObj == null) {
                    if (!isRoot) {
                        out.remove("properties")
                        out.remove("required")
                    }
                } else if (out["required"] is JsonArray) {
                    val keptReq = (out["required"] as JsonArray).filter {
                        it is JsonPrimitive && it.isString && it.content in propsObj
                    }
                    if (keptReq.isEmpty()) out.remove("required") else out["required"] = JsonArray(keptReq)
                }
            }

            // 只有原本写了东西、却被剥得一个键不剩的节点(比如只有 $ref)兜底成 string;没写 type 的节点原样发
            if (!isRoot && out.isEmpty() && el.isNotEmpty()) {
                out["type"] = JsonPrimitive("string")
            }
            JsonObject(out)
        }
        is JsonArray -> JsonArray(el.map { sanitizeNode(it, isRoot = false, root = root, seenRefs = seenRefs, depth = depth + 1) })
        else -> el
        }
    }

    private fun mergeSchemaEntry(target: MutableMap<String, JsonElement>, key: String, value: JsonElement) {
        when {
            key == "properties" && value is JsonObject -> {
                val existing = (target["properties"] as? JsonObject).orEmpty()
                val merged = LinkedHashMap<String, JsonElement>(existing)
                value.forEach { (pk, pv) -> merged[pk] = pv }
                target["properties"] = JsonObject(merged)
            }
            key == "required" && value is JsonArray -> {
                val prev = (target["required"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                val next = value.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                val merged = (prev + next).distinct()
                if (merged.isNotEmpty()) target["required"] = JsonArray(merged.map(::JsonPrimitive))
            }
            key == "type" && (value as? JsonPrimitive)?.contentOrNull == "object" -> {
                target["type"] = value
            }
            key !in target -> target[key] = value
        }
    }

    private fun resolveLocalRef(root: JsonObject, ref: String): JsonObject? {
        if (!ref.startsWith("#/")) return null
        val parts = ref.substring(2).split('/').map { it.replace("~1", "/").replace("~0", "~") }
        var cur: JsonElement = root
        for (segment in parts) {
            cur = when (cur) {
                is JsonObject -> cur[segment] ?: return null
                is JsonArray -> cur.getOrNull(segment.toIntOrNull() ?: return null) ?: return null
                else -> return null
            }
        }
        return cur as? JsonObject
    }

    fun toolJson(t: ToolSpec): JsonObject = buildJsonObject {
        put("name", t.name)
        put("description", t.description)
        val schema = try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
            throw IllegalArgumentException("工具 ${t.name} 的参数 schema 不是合法 JSON", e)
        }
        // 无参数工具:Gemini 拒绝没有 properties 的 object schema,省略 parameters
        val clean = sanitize(schema, isRoot = true)
        val hasProps = (clean as? JsonObject)?.get("properties")?.let { it is JsonObject && it.isNotEmpty() } == true
        if (hasProps) put("parameters", clean)
    }

    fun buildContents(messages: List<Message>, vision: Boolean): JsonArray {
        val nameById = HashMap<String, String>()
        messages.forEach { m -> m.parts.filterIsInstance<Part.ToolCall>().forEach { nameById[it.id] = it.name } }
        // Vertex AI generateContent rejects a user content that mixes a functionResponse with text or image parts.
        // Keep functionResponse-only user contents separate from text/image user contents.
        val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        fun add(role: String, parts: List<JsonObject>) {
            if (parts.isEmpty()) return
            val responseOnly = parts.all { it.containsKey("functionResponse") }
            val last = merged.lastOrNull()
            val lastResponseOnly = last?.second?.all { it.containsKey("functionResponse") } == true
            if (last != null && last.first == role && responseOnly == lastResponseOnly) last.second += parts
            else merged += role to parts.toMutableList()
        }
        for (m in messages) {
            if (m.role == Role.System) continue
            val role = if (m.role == Role.Assistant) "model" else "user"
            if (role == "model") {
                add(role, modelParts(m))
            } else {
                val parts = userParts(m, nameById, vision)
                add(role, parts.filter { it.containsKey("functionResponse") })
                add(role, parts.filterNot { it.containsKey("functionResponse") })
            }
        }
        while (merged.lastOrNull()?.first == "model") merged.removeAt(merged.lastIndex)
        return buildJsonArray {
            merged.forEach { (role, parts) ->
                add(buildJsonObject { put("role", role); put("parts", JsonArray(parts)) })
            }
        }
    }

    private fun userParts(m: Message, nameById: Map<String, String>, vision: Boolean): List<JsonObject> {
        val results = m.parts.filterIsInstance<Part.ToolResult>().map { r ->
            buildJsonObject {
                putJsonObject("functionResponse") {
                    put("name", nameById[r.callId] ?: r.callId)
                    putJsonObject("response") {
                        put("content", r.content)
                        if (r.isError) put("is_error", true)
                    }
                }
            }
        }
        val rest = m.parts.mapNotNull { p ->
            when {
                p is Part.Text -> if (p.text.isEmpty()) null else buildJsonObject { put("text", p.text) }
                p is Part.Image && vision -> buildJsonObject {
                    putJsonObject("inlineData") { put("mimeType", p.mime); put("data", p.pngBase64) }
                }
                p is Part.Image -> buildJsonObject { put("text", "[screenshot omitted: the current model cannot see images]") }
                else -> null
            }
        }
        return results + rest
    }

    private fun modelParts(m: Message): List<JsonObject> {
        val firstCall = m.parts.firstOrNull { it is Part.ToolCall }
        return m.parts.mapNotNull { p -> modelPart(p, first = p === firstCall) }
    }

    private fun modelPart(p: Part, first: Boolean): JsonObject? =
        when (p) {
            is Part.Text -> if (p.text.isEmpty()) null else buildJsonObject { put("text", p.text) }
            is Part.ToolCall -> buildJsonObject {
                (p.opaque ?: SKIP_SIGNATURE.takeIf { first })?.let { put("thoughtSignature", it) }
                putJsonObject("functionCall") {
                    put("name", p.name)
                    put("args", try { json.parseToJsonElement(p.argsJson).jsonObject } catch (e: Exception) { JsonObject(emptyMap()) })
                }
            }
            else -> null
        }

    fun parseReply(text: String): ModelReply {
        try {
            val root = json.parseToJsonElement(text).jsonObject
            Refusal.check(Refusal.geminiBlocked(root))
            val cand = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw ModelError.BadResponse("缺少 candidates")
            val parts = mutableListOf<Part>()
            var calls = 0
            (cand["content"] as? JsonObject)?.get("parts")?.jsonArray?.forEach { el ->
                val p = el.jsonObject
                val fc = p["functionCall"] as? JsonObject
                val t = (p["text"] as? JsonPrimitive)?.contentOrNull
                when {
                    fc != null -> {
                        val name = (fc["name"] as? JsonPrimitive)?.contentOrNull
                            ?: throw ModelError.BadResponse("functionCall 缺少 name")
                        val id = (fc["id"] as? JsonPrimitive)?.contentOrNull ?: "gemini-$calls-$name"
                        val sig = (p["thoughtSignature"] as? JsonPrimitive)?.contentOrNull
                        parts += Part.ToolCall(id, name, (fc["args"] ?: JsonObject(emptyMap())).toString(), sig)
                        calls++
                    }
                    t.isNullOrEmpty() -> {}
                    (p["thought"] as? JsonPrimitive)?.booleanOrNull == true -> parts += Part.Thinking(t)
                    else -> parts += Part.Text(t)
                }
            }
            val fr = (cand["finishReason"] as? JsonPrimitive)?.contentOrNull
            Refusal.check(fr in Refusal.GEMINI_FINISHES)
            val stop = when (fr) {
                null, "STOP" -> if (calls > 0) StopReason.ToolUse else StopReason.EndTurn
                "MAX_TOKENS" -> StopReason.MaxTokens
                else -> if (calls > 0 && fr.isNotEmpty()) StopReason.ToolUse else StopReason.Other
            }
            return ModelReply(parts, stop, parseUsage(root["usageMetadata"]))
        } catch (e: ModelError) {
            throw e
        } catch (e: Exception) {
            throw ModelError.BadResponse(e.message.orEmpty().takeWhole(200), e)
        }
    }

    fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        fun n(k: String) = (u[k] as? JsonPrimitive)?.intOrNull
        val inT = n("promptTokenCount") ?: return null
        val thoughts = n("thoughtsTokenCount") ?: 0
        val cached = n("cachedContentTokenCount")
        return Usage(inT, (n("candidatesTokenCount") ?: 0) + thoughts, cached ?: 0, thoughts, cacheReported = cached != null)
    }

    fun finishOrBuffered(text: String, stream: GeminiStream, onText: (String) -> Unit): ModelReply {
        if (text.isNotEmpty()) return parseReply(text).also { reply ->
            reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }.takeIf(String::isNotEmpty)?.let(onText)
        }
        return stream.finish()
    }

    class GeminiStream(
        private val onText: (String) -> Unit,
        private val parseChunk: (String) -> ModelReply = ::parseReply,
        private val usageOf: (JsonElement?) -> Usage? = ::parseUsage,
    ) {
        private val visible = StringBuilder()
        private val thinking = StringBuilder()
        private val calls = mutableListOf<Part.ToolCall>()
        private var usage: Usage? = null
        private var finishReason: String? = null

        fun accept(data: String): Boolean {
            val root = try { json.parseToJsonElement(data).jsonObject }
            catch (e: Exception) { throw ModelError.BadResponse("流式响应不是合法 JSON", e, inStream = true) }
            Refusal.check(Refusal.geminiBlocked(root))
            var usageInEvent = false
            usageOf(root["usageMetadata"])?.let { usage = it; usageInEvent = true }
            val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
            if (candidate == null) {
                return finishReason != null && usageInEvent
            }
            (candidate["finishReason"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { finishReason = it }
            val reply = try { parseChunk(data) } catch (e: ModelError.BadResponse) { throw e.inStream() }
            var chunkCalls = 0
            reply.parts.forEach { part ->
                when (part) {
                    is Part.Text -> { visible.append(part.text); onText(visible.toString()) }
                    is Part.Thinking -> thinking.append(part.text)
                    is Part.ToolCall -> {
                        calls += if (part.id == "gemini-$chunkCalls-${part.name}") part.copy(id = "gemini-${calls.size}-${part.name}") else part
                        chunkCalls++
                    }
                    else -> Unit
                }
            }
            return finishReason != null && usageInEvent
        }

        fun finish(): ModelReply {
            if (finishReason == null) throw ModelError.StreamCut()
            Refusal.check(finishReason in Refusal.GEMINI_FINISHES)
            val parts = buildList<Part> {
                if (thinking.isNotEmpty()) add(Part.Thinking(thinking.toString()))
                if (visible.isNotEmpty()) add(Part.Text(visible.toString()))
                addAll(calls)
            }
            val stop = when (finishReason) {
                "STOP" -> if (calls.isNotEmpty()) StopReason.ToolUse else StopReason.EndTurn
                "MAX_TOKENS" -> StopReason.MaxTokens
                else -> StopReason.Other
            }
            return ModelReply(parts, stop, usage)
        }
    }
}
