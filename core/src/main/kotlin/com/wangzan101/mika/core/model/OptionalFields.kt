package com.wangzan101.mika.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 请求里可有可无的字段(回复上限、关并行工具调用、提示词缓存键、流式用量选项、加密思考…)被服务端拒了怎么办,
 * 四个对话适配器共用一套:服务端回 [statuses] 之一(默认 400,或 422,如 Mistral 不收多余字段)并点了某个这次带了的字段的名
 * (不认这个字段,或数超过这个模型的上限)时,去掉它再发,这个模型之后的请求都不带,按服务端默认;不会因为它们让请求失败,
 * 也不会每次请求先白挨一个 400。每个字段最多去一次。
 *
 * 每个任务建一个模型,子任务和它共用,可能几个协程同时用。
 */
internal class OptionalFields(private val statuses: Set<Int> = setOf(400, 422)) {
    /**
     * 一个可选字段。[name] 是适配器发请求时认的名字;服务端的报错 `error.param` 是它,或内容里出现 [marks] 之一
     * (默认就是 [name]),算点了它的名。
     */
    class Field(val name: String, val marks: List<String> = listOf(name))

    private val rejected: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * 发一次;[sent] 是这次请求会带上的可选字段(已经被拒过的不用自己去掉),[send] 收到的是这次不发的字段名。
     * 被点了名就记下、去掉再发,直到服务端不再点名。
     */
    suspend fun send(sent: List<Field>, send: suspend (omit: Set<String>) -> RawResponse): RawResponse {
        while (true) {
            val omit = rejected.toSet()
            val response = send(omit)
            if (response.status !in statuses) return response
            val param = paramOf(response.body)
            val named = sent.firstOrNull { f -> f.name !in omit && (param == f.name || f.marks.any { it in response.body }) }
                ?: return response
            rejected += named.name
        }
    }

    private fun paramOf(body: String): String? {
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        return (((root["error"] as? JsonObject)?.get("param") ?: root["param"]) as? JsonPrimitive)?.contentOrNull
    }
}
