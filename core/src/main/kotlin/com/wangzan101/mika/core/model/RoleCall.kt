package com.wangzan101.mika.core.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 辅助角色(起标题、判结局、停止总结、归纳通知、看图……)向模型问一次的共用做法:不带工具调一次,取回复里的文字,
 * 交给调用方的 parse 读;这个模型出错、超时、回复读不出来就换下一个,都不行才算失败。
 *
 * 失败不抛:调用方拿到的是 [Reply.Failed](或 [ask] 的 null),照自己的规矩退回去(不起标题、用规则总结……)。
 * 每一次失败都经 [log] 留一行(哪个角色、哪个模型、为什么),不再悄悄变成 null。
 * 调用方自己被取消时照常往外抛;模型内部冒出来的取消(连接被打断之类)算这一次失败。
 *
 * [timeoutMs] 是每个模型各自的时限;[sharedTimeout] 为 true 时是几个模型加起来的时限(用户在等的地方)。
 * [onSwitch] 在一个模型出错、换下一个之前叫一次。
 */
class RoleCall(
    private val models: List<ChatModel>,
    private val timeoutMs: Long? = null,
    private val sharedTimeout: Boolean = false,
    private val onSwitch: ((from: ChatModel, to: ChatModel, error: Exception) -> Unit)? = null,
    private val log: (String) -> Unit = { RoleCall.log(it) },
) {
    constructor(
        model: ChatModel,
        fallback: ChatModel? = null,
        timeoutMs: Long? = null,
        sharedTimeout: Boolean = false,
        log: (String) -> Unit = { RoleCall.log(it) },
    ) : this(listOfNotNull(model, fallback?.takeUnless { it === model }), timeoutMs, sharedTimeout, null, log)

    enum class Why { Timeout, Error, Unreadable }

    sealed interface Reply<out T> {
        /** [model] 是答出来的那个。 */
        class Ok<T>(val value: T, val model: ChatModel) : Reply<T>
        /** 最后一个模型失败的原因;[error] 只在 [Why.Error] 时有。 */
        class Failed(val why: Why, val error: Exception? = null) : Reply<Nothing>
    }

    /**
     * [role] 只用来记日志。[parse] 读回复的文字,读不出来给 null(想让它算模型出错可以直接抛)。
     * [reaskJson] 为 true 时,读不出来先在同一个模型上再问一次、明确只要 JSON(见 [ModelJson.completeParsed])。
     */
    suspend fun <T : Any> call(
        role: String, system: String, messages: List<Message>, reaskJson: Boolean = false, parse: (String) -> T?,
    ): Reply<T> {
        if (!sharedTimeout || timeoutMs == null) return each(role, system, messages, reaskJson, timeoutMs, parse)
        return withTimeoutOrNull(timeoutMs) { each(role, system, messages, reaskJson, null, parse) }
            ?: Reply.Failed(Why.Timeout).also { log("role call $role failed: no answer within $timeoutMs ms") }
    }

    /** 只有一段用户文字的问法;失败为 null。 */
    suspend fun <T : Any> ask(role: String, system: String, input: String, author: Author = Author.User, parse: (String) -> T?): T? =
        (call(role, system, listOf(Message(Role.User, listOf(Part.Text(input)), author)), parse = parse) as? Reply.Ok)?.value

    private suspend fun <T : Any> each(
        role: String, system: String, messages: List<Message>, reaskJson: Boolean, perModelMs: Long?, parse: (String) -> T?,
    ): Reply<T> {
        var last = Reply.Failed(Why.Error)
        for ((i, model) in models.withIndex()) {
            val reply = once(model, system, messages, reaskJson, perModelMs, parse)
            if (reply is Reply.Failed) {
                last = reply
                log("role call $role failed on ${model.name.ifBlank { "model ${i + 1}" }}: " + when (reply.why) {
                    Why.Timeout -> "no answer within $perModelMs ms"
                    Why.Unreadable -> "the reply could not be read"
                    // 网关和解析器的异常消息可能回显原文。调用方仍能从 Reply.Failed 取得完整异常。
                    Why.Error -> when (val error = reply.error) {
                        is ModelError.Server -> "Server (HTTP ${error.status})"
                        else -> error?.let { it::class.simpleName } ?: "error"
                    }
                })
                val next = models.getOrNull(i + 1)
                if (next != null && reply.error != null) onSwitch?.invoke(model, next, reply.error)
                continue
            }
            return reply
        }
        return last
    }

    private suspend fun <T : Any> once(
        model: ChatModel, system: String, messages: List<Message>, reaskJson: Boolean, perModelMs: Long?, parse: (String) -> T?,
    ): Reply<T> = try {
        val asked: suspend () -> Reply<T> = {
            val value = if (reaskJson) ModelJson.completeParsed(model, system, messages, parse)
            else parse(model.complete(system, messages, emptyList()).text())
            if (value != null) Reply.Ok(value, model) else Reply.Failed(Why.Unreadable)
        }
        if (perModelMs == null) asked() else withTimeoutOrNull(perModelMs) { asked() } ?: Reply.Failed(Why.Timeout)
    } catch (e: CancellationException) {
        // 调用方自己被取消(或合计时限到了):照常往外抛
        currentCoroutineContext().ensureActive()
        Reply.Failed(Why.Error, e)
    } catch (e: Exception) {
        // 调用方被取消时,取消也可能以别的异常冒出来(连接被打断之类)
        currentCoroutineContext().ensureActive()
        Reply.Failed(Why.Error, e)
    }

    companion object {
        /** 失败记到哪里;App 启动时接上自己的日志。 */
        @Volatile var log: (String) -> Unit = { System.err.println(it) }
    }
}

/** 回复里的文字,几段连在一起。 */
fun ModelReply.text(): String = parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
