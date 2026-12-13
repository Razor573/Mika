package com.wangzan101.mika.core.learn.replay

import com.wangzan101.mika.core.miniapp.PageValues
import com.wangzan101.mika.core.tool.ToolIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** 导入失败:[kind] 给界面选说法,[problems] 是 [RouteShareLint] 查出的逐条问题。 */
class RouteImportException(val kind: Kind, val problems: List<String> = emptyList()) :
    IllegalArgumentException("${kind.name}${if (problems.isEmpty()) "" else ": " + problems.joinToString("; ")}") {
    enum class Kind {
        /** 不是一条分享的路线(不是 JSON、缺字段、字段类型不对)。 */
        NotRoute,
        /** 分享格式的版本这一版认不出。 */
        Unsupported,
        /** 认得出,但过不了 [RouteShareLint]。 */
        Invalid,
    }
}

/**
 * 路线的导出与导入(设置 › 记住的操作路线):导出成 [RouteShare] 的 JSON 文字;导入先解析、校验,
 * 预览确认后换成本机的一条路线。只是文件/文字互传,不经任何注册表。
 */
object RouteImport {
    /** 列表和分享里给人看的名字:导入时取的标题,没有就是模板原字。 */
    fun displayName(r: Route): String = r.title?.takeIf { it.isNotBlank() } ?: PageValues.plain(r.template)

    /** 导出:自己的使用记录(成功/失误计数、停用、最近使用时间)不带出去。 */
    fun export(route: Route): RouteShare = RouteShare.of(
        route.copy(successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = 0L),
        displayName(route),
    )

    /**
     * 解析别人分享来的文字:取第一个 `{` 到最后一个 `}`(聊天软件里转来的常带前后的话),
     * 再过 [RouteShareLint]。不成时抛 [RouteImportException]。
     */
    fun parse(text: String, tools: ToolIndex): RouteShare {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val body = text.substring(start, end + 1)
        val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        if (obj == null || obj["route"] !is JsonObject) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val schema = (obj["schema"] as? JsonPrimitive)?.intOrNull
        if (schema != null && schema != RouteShare.SCHEMA) throw RouteImportException(RouteImportException.Kind.Unsupported)
        val share = try {
            RouteShare.decode(body)
        } catch (e: IllegalArgumentException) {
            throw RouteImportException(RouteImportException.Kind.NotRoute)
        }
        val problems = RouteShareLint.check(share, tools)
        if (problems.isNotEmpty()) throw RouteImportException(RouteImportException.Kind.Invalid, problems)
        return share
    }

    /** 收下时存成本机的一条:新编号、名字取分享标题、使用记录从零开始。 */
    fun toLocal(share: RouteShare, id: String, nowMs: Long, title: String = share.title): Route = share.route.copy(
        id = id, title = title, successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = nowMs,
    )

    /** 覆盖时 [route] 使用确认框里那条路线的编号,沿用那条路线的使用记录。 */
    fun save(store: RouteStore, route: Route, overwrite: Boolean) {
        if (overwrite) store.update(route.id) { replacing(route, listOf(it)) }
        else store.put(route)
    }

    /** 按模板查找可能被覆盖的路线。 */
    fun duplicates(route: Route, existing: List<Route>): List<Route> = existing.filter { sameTemplate(it, route) }

    /**
     * 另存副本的名字:[base] 没被占用就用它,否则 `base (2)`、`base (3)`……取第一个空着的;
     * [base] 自己已带 ` (n)` 时从原名接着编,不叠成 `X (2) (2)`。
     */
    fun copyName(base: String, taken: Collection<String>): String {
        if (base !in taken) return base
        val root = NUMBERED.matchEntire(base)?.groupValues?.get(1) ?: base
        return generateSequence(2) { it + 1 }.map { "$root ($it)" }.first { it !in taken }
    }

    private val NUMBERED = Regex("(.*) \\((\\d+)\\)")
}
