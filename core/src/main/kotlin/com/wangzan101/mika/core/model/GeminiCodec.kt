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

    // Gemini 不接受 additionalProperties / $schema / $id 等 OpenAPI 子集之外的键
    private val rejectedKeys = setOf("additionalProperties", "\$schema", "\$id", "\$defs")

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

    // 只在 schema 位置剔除;properties 是 名称->schema 的映射,名称本身不动
    fun sanitize(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> JsonObject(el.filterKeys { it !in rejectedKeys }.mapValues { (k, v) ->
            if (k == "properties" && v is JsonObject) JsonObject(v.mapValues { sanitize(it.value) })
            else sanitize(v)
        })
        is JsonArray -> JsonArray(el.map { sanitize(it) })
        else -> el
    }

    fun toolJson(t: ToolSpec): JsonObject = buildJsonObject {
        put("name", t.name)
        put("description", t.description)
        val schema = try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
            throw IllegalArgumentException("工具 ${t.name} 的参数 schema 不是合法 JSON", e)
        }
        // 无参数工具:Gemini 拒绝没有 properties 的 object schema,省略 parameters
        val clean = sanitize(schema)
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
            throw ModelError.BadResponse(e.message.orEmpty().take(200), e)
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
