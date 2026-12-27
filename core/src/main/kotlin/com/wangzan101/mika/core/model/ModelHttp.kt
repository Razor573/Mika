package com.wangzan101.mika.core.model

import com.wangzan101.mika.core.net.jsonObjectOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 对话适配器以外也要照同一套说法报错的地方(比如语音转文字)用:发一个请求,把 HTTP 状态和报错内容转成 [ModelError]。
 * 映射本身从各适配器原样搬来,适配器改成调这里,避免两份各改各的。
 */
object ModelHttp {
    class Reply(val status: Int, val retryAfter: String?, val body: String) {
        val ok: Boolean get() = status in 200..299
    }

    /** 发出请求并读完回复;网络失败抛 [ModelError.Network],取消协程会取消请求。 */
    suspend fun send(http: OkHttpClient, request: Request): Reply =
        HttpSupport.execute(http, request).let { Reply(it.status, it.retryAfter, it.body) }

    /**
     * 四种对话协议(Chat Completions、Responses、Anthropic、Gemini)共用的错误映射:同一个网关换一种协议接,同一种错
     * 分到同一类,压缩、重试、换 Key 的行为不跟着协议变。各协议只在它前后补自己特有的几条。认不出为 null,调用方接着
     * 按自己的说法认,最后落到 [fallback]。
     *
     * 先看内容说的是不是「这个模型不行」([ModelAccessErrors])、思考强度被拒([reasoningEffortRejected]),再按状态和
     * 内容认([statusError])。
     */
    fun commonError(status: Int, retryAfter: String?, body: String, model: String, payloadIsContext: Boolean = true): ModelError? =
        ModelAccessErrors.of(status, body, model) ?: reasoningEffortRejected(status, body)
            ?: statusError(status, retryAfter, body, model, payloadIsContext)

    /**
     * [commonError] 里按状态和内容认的那一半。次序有讲究:额度用完先于 429 和 403(403 / 429 带 `insufficient_quota` 是额度,
     * 不是 Key 无效或限流),401 一律是 Key 的问题。
     * [payloadIsContext]:HTTP 413 算不算上下文过长。对话请求的体积就是上下文,算;上传音频、图片的接口(转写、生图…)
     * 的 413 是文件太大,不算。
     */
    fun statusError(status: Int, retryAfter: String?, body: String, model: String, payloadIsContext: Boolean = true): ModelError? = when {
        status == 400 && errorCode(body) in Refusal.ERROR_CODES -> ModelError.ContentRefused()
        status == 401 -> ModelError.Auth()
        status == 402 || QUOTA_USED_UP.any { it in body } -> ModelError.QuotaExceeded()
        status == 429 -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, body))
        (status == 413 && payloadIsContext) || PROMPT_TOO_LONG in body || contextTooLong(status, body) -> ModelError.ContextTooLong()
        status == 404 -> ModelError.ModelNotFound(model, ModelAccessErrors.jsonDetail(body))
        status == 403 -> ModelError.Auth()
        status == 529 || OVERLOADED in body -> ModelError.Server(529)
        else -> null
    }

    /** 对话适配器的错误映射:[commonError],认不出按 [fallback]。 */
    fun chatError(status: Int, retryAfter: String?, body: String, model: String): ModelError =
        commonError(status, retryAfter, body, model) ?: fallback(status, body)

    /**
     * OpenAI 兼容的非对话接口(转写、朗读、生图、视频)的错误映射:和对话同一套([commonError]),只是 413 不算上下文过长。
     * [model] 是请求的模型名。没有更具体说法的 HTTP 错误(>= 400)一律归 [ModelError.Server](MK-1 第 2 批:分类依状态码,
     * 不依 body 能否解析,备援链接得住);只有 HTTP 200 的内容解析不了才是 [ModelError.BadResponse]。
     */
    fun openAiError(status: Int, retryAfter: String?, body: String, model: String): ModelError =
        commonError(status, retryAfter, body, model, payloadIsContext = false) ?: fallback(status, body)

    /**
     * 报错里的错误代码(HTTP 报错的 `error.code` / `error.type`,流里的错误帧)四种协议共用的认法;[message] 是服务端的原话。
     * 只有某一家才有的代码(订阅额度、模型不存在要带模型名…)由那一家自己补。认不出为 null。
     */
    fun codeError(code: String?, message: String? = null): ModelError? = when (code) {
        null -> null
        in Refusal.ERROR_CODES -> ModelError.ContentRefused()
        "context_length_exceeded" -> ModelError.ContextTooLong()
        "insufficient_quota" -> ModelError.QuotaExceeded()
        "rate_limit_error", "rate_limit_exceeded" -> ModelError.RateLimited(HttpSupport.retryAfterMs(null, message))
        OVERLOADED -> ModelError.Server(529, message)
        // OpenAI 兼容的 server_error、Anthropic 的 api_error 都是偶发的上游故障,和 HTTP 5xx 一样可重试。
        "server_error", "api_error" -> ModelError.Server(500, message)
        else -> null
    }

    /** 内容里说账号额度、余额用完的原话(OpenAI 一系的错误代码、Anthropic 的说法)。 */
    private val QUOTA_USED_UP = listOf("insufficient_quota", "credit balance is too low")
    /** Anthropic 说上下文过长的原话;兼容网关转接它的模型时照搬。 */
    private const val PROMPT_TOO_LONG = "prompt is too long"
    private const val OVERLOADED = "overloaded_error"

    /** 各家错误映射认不出具体原因时的收尾:5xx 是服务端错,其余 >= 400 带上错误详情,不是错误码就是回复读不懂。 */
    fun fallback(status: Int, body: String): ModelError = when {
        status in 500..599 -> ModelError.Server(status)
        status >= 400 -> ModelError.Server(status, ModelAccessErrors.detail(body), ModelAccessErrors.diagnosticDetail(body))
        else -> ModelError.BadResponse("HTTP $status ${body.takeWhole(200)}")
    }

    /** 报错内容里的 `error.code`(没有时取 `error.type`);读不出为 null。 */
    private fun errorCode(body: String): String? {
        val error = json.jsonObjectOrNull(body)?.get("error") as? JsonObject ?: return null
        return ((error["code"] ?: error["type"]) as? JsonPrimitive)?.contentOrNull
    }

    /** HTTP 200 SSE 中的错误帧也按 HTTP 错误的分类交给重试和备援。 */
    fun streamError(root: JsonObject): ModelError? {
        val error = root["error"] ?: return null
        val errorObject = error as? JsonObject
        val type = (errorObject?.get("type") as? JsonPrimitive)?.contentOrNull
            ?: (root["type"] as? JsonPrimitive)?.contentOrNull
        val detail = (errorObject?.get("message") as? JsonPrimitive)?.contentOrNull
        val code = (errorObject?.get("code") as? JsonPrimitive)?.contentOrNull
        if (code in Refusal.ERROR_CODES || type in Refusal.ERROR_CODES) return ModelError.ContentRefused()
        return codeError(code, detail) ?: codeError(type, detail)
            ?: if (saysContextTooLong(error.toString())) ModelError.ContextTooLong()
            else ModelError.BadResponse(error.toString().takeWhole(200))
    }

    /** HTTP 400 的报错说请求超出了模型的上下文(见 [saysContextTooLong])。OpenAI 兼容、Responses、Anthropic 三种接口共用;本机跑的服务三种接口都可能开。 */
    fun contextTooLong(status: Int, body: String): Boolean = status == 400 && saysContextTooLong(body)

    /** HTTP 400 明确指出思考强度参数无效。只认参数名或完整的协议字段,不从任意“unsupported”文字猜。 */
    fun reasoningEffortRejected(status: Int, body: String): ModelError.ReasoningEffortRejected? {
        if (status != 400) return null
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = root?.get("error") as? JsonObject
        val param = (error?.get("param") as? JsonPrimitive)?.contentOrNull ?: (root?.get("param") as? JsonPrimitive)?.contentOrNull
        val lower = body.lowercase()
        val namesParameter = param in setOf("reasoning.effort", "reasoning_effort") ||
            (param == null && ("reasoning.effort" in lower || "reasoning_effort" in lower))
        val rejected = listOf("invalid", "unsupported", "not supported", "unknown").any { it in lower }
        return if (namesParameter && rejected) ModelError.ReasoningEffortRejected(ModelAccessErrors.detail(body)) else null
    }

    /**
     * 报错内容说请求超出了模型的上下文。各家原话不同(`context_length_exceeded`、「maximum context length」、
     * 「exceeds the available context size」、「is longer than the model's context length」、「exceeds the context window」、
     * 「is greater than the context length」、带图时的「is longer than the maximum model length」…):
     * 认「超出 / 长于 / 大于 / max」后面不远处(同一句里)跟着上下文的长度、大小、上限、窗口或模型长度,不分大小写;
     * 原来认的 `context_length`、「maximum context」照旧;另认一个本机服务旧版的「loaded with context length of only」。
     * 只提到「context window」这类词不算:报错里可能回显了请求里的话。
     */
    internal fun saysContextTooLong(text: String): Boolean = CONTEXT_TOO_LONG.containsMatchIn(text)

    private val CONTEXT_TOO_LONG = Regex(
        """(?:exceed|longer than|larger than|greater than|max)[^.\n]{0,40}?(?:context[ _](?:length|size|limit|window)|model[ _]length)|context_length|maximum context|context length of only""",
        RegexOption.IGNORE_CASE,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Gemini 对失效的 Key 回 HTTP 400(INVALID_ARGUMENT),原因写在内容里:`error.details[*].reason` 是
     * `API_KEY_INVALID`,或 `error.message` 明说「API key not valid」。只有这两种才算 Key 失效;
     * 别的 400(参数非法、模型名写错、内容被拒等)不能被误判成鉴权问题。
     */
    fun isGeminiInvalidKey(status: Int, body: String): Boolean {
        if (status != 400) return false
        val error = json.jsonObjectOrNull(body)?.get("error") as? JsonObject
        val reasons = (error?.get("details") as? JsonArray)?.mapNotNull { detail ->
            ((detail as? JsonObject)?.get("reason") as? JsonPrimitive)?.contentOrNull
        }.orEmpty()
        if (reasons.any { it == "API_KEY_INVALID" }) return true
        val message = (error?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        return "API_KEY_INVALID" in message || "API key not valid" in message
    }

    /** Gemini 原生接口的错误映射。 */
    fun geminiError(status: Int, retryAfter: String?, body: String, model: String): ModelError {
        val err = json.jsonObjectOrNull(body)?.get("error") as? JsonObject
        val st = (err?.get("status") as? JsonPrimitive)?.contentOrNull.orEmpty()
        val msg = (err?.get("message") as? JsonPrimitive)?.contentOrNull ?: body
        val lower = msg.lowercase()
        // Gemini 特有的三条:失效的 Key 回的是 400 + API_KEY_INVALID,不是请求本身有问题,按鉴权失败处理,坏 Key 才会被耗尽并换下一把;
        // 这个模型额度为零的 429 共用映射已认成用不了,其余 429 和 RESOURCE_EXHAUSTED 按可重试限流处理(其限流与额度文案混用,无法可靠区分);
        // 上下文过长它说的是 token 数超了
        return commonError(status, retryAfter, body, model) ?: when {
            isGeminiInvalidKey(status, body) -> ModelError.Auth()
            st == "RESOURCE_EXHAUSTED" -> ModelError.RateLimited(HttpSupport.retryAfterMs(retryAfter, msg))
            status == 400 && lower.contains("token") &&
                (lower.contains("exceed") || lower.contains("too long") || lower.contains("maximum")) -> ModelError.ContextTooLong()
            else -> fallback(status, body)
        }
    }
}
