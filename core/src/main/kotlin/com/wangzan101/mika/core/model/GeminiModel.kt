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
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Gemini generateContent 原生接口。
 * - 角色只有 user / model;相邻同角色合并。历史里的 System 消息并入 systemInstruction。
 * - Gemini 不给调用编号:合成 "gemini-<序号>-<名称>"(响应带 id 则用之);
 *   回传 functionResponse 时按 callId 到历史里的 ToolCall 找函数名。
 * - thought 部分解析为 Thinking;选了思考强度时用 `generationConfig.thinkingConfig.thinkingLevel` 控制深度。
 */
/** Google 给的占位签名:调用不是 Gemini 自己产生的(带不出原签名)时用它跳过签名校验。 */
internal const val SKIP_SIGNATURE = "skip_thought_signature_validator"

class GeminiModel(
    baseUrl: String = "https://generativelanguage.googleapis.com",
    private val apiKey: String,
    private val model: String,
    override val capabilities: Capabilities,
    private val http: OkHttpClient,
    /** 每个请求都带的头(见 [ClientHeaders]);Key 的头由适配器自己加。 */
    private val headers: Map<String, String> = emptyMap(),
    /**
     * 回复最多多少 token(`generationConfig.maxOutputTokens`);null 按 [OutputLimit.known]:模型资料写明了上限才发,
     * 没写明的按服务端默认。
     */
    maxOutputTokens: Int? = null,
    /** 用户选的思考档位;null 不发,`none` 尽量关掉思考,其余作为 `thinkingConfig.thinkingLevel` 发出。 */
    private val reasoningEffort: String? = null,
    private val keySupplier: (() -> String?)? = null,
    /** 每把密钥的结果交给密钥池记账:被拒(429/401/403)带上 HTTP 状态码,用成功了报一声(见 [KeyLedger])。 */
    private val keyLedger: KeyLedger? = null,
) : ChatAdapter() {
    override val name: String get() = model
    // 地址末尾带了 /v1beta 的去掉,免得拼成 /v1beta/v1beta/models/…
    private val base = baseUrl.trim().trimEnd('/').removeSuffix("/v1beta")
    private val endpoint = "$base/v1beta/models/$model:generateContent"
    private val streamEndpoint = "$base/v1beta/models/$model:streamGenerateContent?alt=sse"
    private val maxOutputTokens = maxOutputTokens ?: OutputLimit.known(capabilities)
    /** 回复上限可有可无:服务端点了它的名(数超过这个模型的上限)时去掉再发,之后按服务端默认(见 [OptionalFields])。 */
    private val optional = OptionalFields()

    private fun resolveKey(): String = keySupplier?.invoke()?.takeIf { it.isNotBlank() } ?: apiKey

    override suspend fun send(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        val (status, retryAfter, text) = requestWithKeyRotation(::resolveKey, keyLedger, ::mapError) { key ->
            withoutRejectedFields { omit -> HttpSupport.execute(http, request(system, messages, tools, stream = false, omit = omit, key = key.orEmpty())) }
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        return parse(text)
    }

    override suspend fun sendStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply {
        var stream = GeminiStream(onText, ::parse, ::parseUsage)
        val (status, retryAfter, text) = requestWithKeyRotation(::resolveKey, keyLedger, ::mapError) { key ->
            withoutRejectedFields { omit ->
                stream = GeminiStream(onText, ::parse, ::parseUsage)
                HttpSupport.stream(http, request(system, messages, tools, stream = true, omit = omit, key = key.orEmpty()), stream::accept)
            }
        }
        if (status !in 200..299) throw mapError(status, retryAfter, text)
        if (text.isNotEmpty()) return whole(parse(text), onText)
        return stream.finish()
    }

    private suspend fun withoutRejectedFields(send: suspend (omit: Set<String>) -> RawResponse): RawResponse =
        optional.send(if (maxOutputTokens != null) listOf(MAX_OUTPUT) else emptyList(),
            { OptionalFields.unexplained(it, mapError(it.status, it.retryAfter, it.body)) }, send)

    private suspend fun request(
        system: String, messages: List<Message>, tools: List<ToolSpec>, stream: Boolean, omit: Set<String> = emptySet(), key: String = resolveKey(),
    ): Request {
        val systemText = systemText(system, messages)
        val maxOutputTokens = maxOutputTokens?.takeIf { MAX_OUTPUT_TOKENS !in omit }
        val payload = buildJsonObject {
            if (systemText.isNotBlank()) putJsonObject("systemInstruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", systemText) }) }
            }
            if (tools.isNotEmpty()) put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray { tools.forEach { add(toolJson(it)) } })
                })
            })
            put("contents", buildContents(messages))
            if (maxOutputTokens != null || reasoningEffort != null) putJsonObject("generationConfig") {
                maxOutputTokens?.let { put(MAX_OUTPUT_TOKENS, it) }
                reasoningEffort?.let { effort ->
                    putJsonObject("thinkingConfig") {
                        if (effort == "none") {
                            put("thinkingBudget", 0)
                        } else {
                            put("includeThoughts", true)
                            put("thinkingLevel", effort.uppercase())
                        }
                    }
                }
            }
        }
        return Request.Builder().url(if (stream) streamEndpoint else endpoint)
            .postInference(InferenceProtocol.Gemini, payload)
            .build().withHeaders(headers, key, "x-goog-api-key")
    }

    private fun mapError(status: Int, retryAfter: String?, body: String): ModelError = ModelHttp.geminiError(status, retryAfter, body, model)

    // Share strict OpenAPI 3.0 Schema allowlist sanitizer with VertexModel via GeminiCodec.
    internal fun sanitize(el: JsonElement, isRoot: Boolean = false): JsonElement =
        GeminiCodec.sanitize(el, isRoot)

    private fun toolJson(t: ToolSpec): JsonObject = GeminiCodec.toolJson(t)

    companion object {
        internal val ALLOWED_SCHEMA_KEYS: Set<String> get() = GeminiCodec.ALLOWED_SCHEMA_KEYS
    }

    private fun buildContents(messages: List<Message>): JsonArray {
        val nameById = HashMap<String, String>()
        messages.forEach { m -> m.parts.filterIsInstance<Part.ToolCall>().forEach { nameById[it.id] = it.name } }
        val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        for (m in messages) {
            if (m.role == Role.System) continue
            val role = if (m.role == Role.Assistant) "model" else "user"
            val parts = if (role == "model") modelParts(m) else userParts(m, nameById)
            if (parts.isEmpty()) continue
            if (merged.lastOrNull()?.first == role) merged.last().second += parts else merged += role to parts.toMutableList()
        }
        return buildJsonArray {
            merged.forEach { (role, parts) ->
                add(buildJsonObject { put("role", role); put("parts", JsonArray(parts)) })
            }
        }
    }

    private fun userParts(m: Message, nameById: Map<String, String>): List<JsonObject> {
        // functionResponse 紧跟在 functionCall 之后,排在其它部分之前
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
                p is Part.Image && capabilities.vision -> buildJsonObject {
                    putJsonObject("inlineData") { put("mimeType", p.mime); put("data", p.pngBase64) }
                }
                p is Part.Image -> buildJsonObject { put("text", IMAGE_OMITTED) }
                else -> null
            }
        }
        return results + rest
    }

    private fun modelParts(m: Message): List<JsonObject> {
        // 一轮里只有第一个调用带签名(并行调用的其余几个本来就没有);第一个没有签名说明调用不是本适配器产生的
        // (换了模型、或回放补的调用),按 Google 的说明发跳过校验的占位签名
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
                    put("args", ToolArgs.obj(p.argsJson))
                }
            }
            else -> null
        }

    private fun parse(text: String): ModelReply {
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

    private fun parseUsage(el: JsonElement?): Usage? {
        val u = el as? JsonObject ?: return null
        fun n(k: String) = (u[k] as? JsonPrimitive)?.intOrNull
        val inT = n("promptTokenCount") ?: return null
        // promptTokenCount 已含缓存命中部分,与统一口径一致
        val thoughts = n("thoughtsTokenCount") ?: 0
        val cached = n("cachedContentTokenCount")
        return Usage(inT, (n("candidatesTokenCount") ?: 0) + thoughts, cached ?: 0, thoughts, cacheReported = cached != null)
    }
}

private const val MAX_OUTPUT_TOKENS = "maxOutputTokens"

/** 回复上限这个可选字段:报错里两种写法(`maxOutputTokens`、`max_output_tokens`)都算点了它的名。 */
private val MAX_OUTPUT = OptionalFields.Field(MAX_OUTPUT_TOKENS, listOf(MAX_OUTPUT_TOKENS, "max_output_tokens"))

private class GeminiStream(
    private val onText: (String) -> Unit,
    private val parseChunk: (String) -> ModelReply,
    private val usageOf: (JsonElement?) -> Usage?,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val visible = StringBuilder()
    private val thinking = StringBuilder()
    private val calls = mutableListOf<Part.ToolCall>()
    private var usage: Usage? = null
    private var finishReason: String? = null

    fun accept(data: String): Boolean {
        val root = try { json.parseToJsonElement(data).jsonObject }
        catch (e: Exception) { throw ModelError.BadResponse("流式响应不是合法 JSON", e, inStream = true) }
        // 提示词被拦的那一帧只有 promptFeedback、没有候选:不能当成没收尾的流去重试
        Refusal.check(Refusal.geminiBlocked(root))
        var usageInEvent = false
        usageOf(root["usageMetadata"])?.let { usage = it; usageInEvent = true }
        val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (candidate == null) {
            // finishReason 后可能另有一帧只带用量;收到它才算完整的终态,不能提前关流把它丢掉
            return finishReason != null && usageInEvent
        }
        (candidate["finishReason"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotEmpty)?.let { finishReason = it }
        // 一帧里的内容缺东少西(如函数调用没有名称)和坏帧一样,是这一次流的问题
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
        // 当前帧收到用量且已见 finishReason 时可立即收尾;否则继续等可能的 usage-only 帧或 EOF
        return finishReason != null && usageInEvent
    }

    fun finish(): ModelReply {
        // Gemini 的流没有单独的结束标记,带 finishReason 的那一帧就是收尾;没等到它是连接中途被断开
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
