package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * 四个对话适配器(Chat Completions、Responses、Anthropic、Gemini)共同的底:和协议无关的事放在这里做一遍,
 * 各适配器只管自己的协议([send]、[sendStreaming])。
 *
 * 回复一律从这里交出去:模型把工具调用标记吐进正文是模型的毛病,不是协议的毛病(同一个模型换一种兼容地址接照样犯),
 * 所以最终回复在这里统一还原 / 剥掉([LeakedToolMarkup.repair]),流式预览在这里统一剥([LeakedToolMarkup.stripMarkup]),
 * 适配器自己不用管。
 */
abstract class ChatAdapter : StreamingChatModel {
    protected val json = Json { ignoreUnknownKeys = true }

    final override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        LeakedToolMarkup.repair(send(system, messages, tools))

    final override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply =
        // 预览收到的是已生成文字的全文,每次整段剥一遍:标记落地前的半个标记也不会让用户看着乱码流过去
        LeakedToolMarkup.repair(sendStreaming(system, messages, tools) { onText(LeakedToolMarkup.stripMarkup(it)) })

    /** 一次非流式请求,按协议解析成回复;正文原样交回,不用管泄漏的标记。 */
    protected abstract suspend fun send(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply

    /** 一次流式请求;[onText] 收已生成的可见文字全文。 */
    protected abstract suspend fun sendStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply

    /** 流式请求却回了整份回复(有的服务端不按流式回):把整段正文当作一次预览交出去。 */
    protected fun whole(reply: ModelReply, onText: (String) -> Unit): ModelReply = reply.also {
        it.parts.filterIsInstance<Part.Text>().joinToString("") { part -> part.text }.takeIf(String::isNotEmpty)?.let(onText)
    }

    /** 工具的参数 schema;不是合法 JSON 的是工具定义写错了。 */
    protected fun schemaOf(t: ToolSpec): JsonElement =
        try { json.parseToJsonElement(t.parametersJsonSchema) } catch (e: Exception) {
            throw IllegalArgumentException("工具 ${t.name} 的参数 schema 不是合法 JSON", e)
        }

    /**
     * 没有 system 角色消息的协议(Anthropic、Gemini)用:历史里的 System 消息并进系统提示词,空白的不算,段与段之间空一行。
     * 另两种协议把 System 消息留在原位置,不走这里。
     */
    protected fun systemText(system: String, messages: List<Message>): String =
        (listOf(system) + messages.filter { it.role == Role.System }
            .map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text } })
            .filter { it.isNotBlank() }.joinToString("\n\n")

    protected companion object {
        /** 当前模型看不了图时,图片的位置换成的一句话。 */
        const val IMAGE_OMITTED = "[screenshot omitted: the current model cannot see images]"
    }
}
