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
 * 有的网关只说「字段不受支持」、不说是哪个。这时把还没被接受过的可选字段全去掉再发一次:仍失败就返回最初的报错,什么都不记;
 * 成了就用这次的回复,之后每次请求试着加回一个,服务端收下的照常带,只有真不认的那个一直不带。
 *
 * 每个任务建一个模型,子任务和它共用,可能几个协程同时用。
 */
internal class OptionalFields(private val statuses: Set<Int> = setOf(400, 422)) {
    /**
     * 一个可选字段。[name] 是适配器发请求时认的名字;服务端的报错 `error.param` 是它,或内容里出现 [marks] 之一
     * (默认就是 [name]),算点了它的名。
     */
    class Field(val name: String, val marks: List<String> = listOf(name))

    /** 服务端不认、之后都不带的。 */
    private val rejected: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 带着它成功过的:再有没点名的报错,不是它的问题。 */
    private val accepted: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 一起去掉才成功、还不知道是哪个不认的:先不带,每次请求试着加回一个。 */
    private val suspects: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * 发一次;[sent] 是这次请求会带上的可选字段(已经被拒过的不用自己去掉),[send] 收到的是这次不发的字段名。
     * 被点了名就记下、去掉再发,直到服务端不再点名。没点名而 [unexplained] 说这个报错认不出原因的,全去掉再试一次。
     */
    suspend fun send(
        sent: List<Field>, unexplained: (RawResponse) -> Boolean, send: suspend (omit: Set<String>) -> RawResponse,
    ): RawResponse {
        val names = sent.map { it.name }
        while (true) {
            val restoring = names.firstOrNull { it in suspects }
            val omit = rejected + (suspects - setOfNotNull(restoring))
            val response = send(omit)
            if (response.status in 200..299) {
                val taken = names.filter { it !in omit }
                accepted += taken
                suspects -= taken.toSet()
                return response
            }
            if (response.status !in statuses) return response
            val param = paramOf(response.body)
            val named = sent.firstOrNull { f -> f.name !in omit && (param == f.name || f.marks.any { it in response.body }) }
            if (named != null) {
                rejected += named.name
                suspects -= named.name
                continue
            }
            val untried = names.filter { it !in omit && it !in accepted }
            // 点了别的参数的名,不是可选字段的问题
            if (untried.isEmpty() || !param.isNullOrBlank() || !unexplained(response)) return response
            val retried = send(omit + untried)
            if (retried.status !in 200..299) return response
            if (untried.size > 1) suspects += untried else {
                rejected += untried
                suspects -= untried.toSet()
            }
            return retried
        }
    }

    companion object {
        /** [error] 是适配器给这个回复的分类:只知道状态码、认不出具体原因(不是上下文超长、模型用不了、内容被拒…)。 */
        fun unexplained(response: RawResponse, error: ModelError): Boolean =
            error is ModelError.Server && error.status == response.status
    }

    private fun paramOf(body: String): String? {
        val root = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        return (((root["error"] as? JsonObject)?.get("param") ?: root["param"]) as? JsonPrimitive)?.contentOrNull
    }
}
