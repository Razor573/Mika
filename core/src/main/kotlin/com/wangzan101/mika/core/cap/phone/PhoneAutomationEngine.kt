package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.screen.uistate.ScreenSnapshot
import com.wangzan101.mika.core.screen.uistate.UiTreeNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 手机界面上的结构化查询和跨屏文本合并。工具和后续本地调用共用这套语义。 */
internal object PhoneAutomationEngine {
    data class Query(val text: String? = null, val resourceId: String? = null, val role: String? = null)

    fun find(screen: ScreenSnapshot, query: Query, limit: Int): JsonObject {
        val matches = mutableListOf<JsonObject>()
        var total = 0
        fun visit(node: UiTreeNode, parents: List<String>, clickableParent: String?, editableParent: String?) {
            val clickRef = if (node.clickable) node.ref ?: clickableParent else clickableParent
            val editRef = if (node.editable) node.ref ?: editableParent else editableParent
            val own = listOfNotNull(node.text.takeUnless { node.secret }, node.description, node.hintText).filter(String::isNotBlank).joinToString(" ")
            // text 匹配只看节点自身文字(叶子文本节点命中、actionRef 指向可点祖先);resourceId/role 命中容器时才需要后代文字补 name。
            val hit = (query.text == null || own.contains(query.text, ignoreCase = true)) &&
                (query.resourceId == null || node.resourceId?.contains(query.resourceId, ignoreCase = true) == true) &&
                (query.role == null || node.role.contains(query.role, ignoreCase = true))
            if (hit) {
                // 可访问名:点按的容器(tile/列表项)常把可见文字放在子节点上、自身 text/description/hintText 都空;和元素表一致,从后代取名字。
                val name = own.ifBlank { if (node.clickable) descendantLabel(node) else "" }
                total++
                if (matches.size < limit) matches += buildJsonObject {
                    node.ref?.let { put("ref", it) }
                    clickRef?.let { put("actionRef", it) }
                    editRef?.let { put("editRef", it) }
                    put("role", node.role)
                    if (name.isNotBlank() && !node.secret) put("name", name)
                    node.resourceId?.let { put("resourceId", it) }
                    put("bounds", JsonArray(node.bounds.map(::JsonPrimitive)))
                    put("parents", JsonArray(parents.map(::JsonPrimitive)))
                    if (node.clickable) put("clickable", true)
                    if (node.editable) put("editable", true)
                    if (node.scrollable) put("scrollable", true)
                    if (!node.enabled) put("enabled", false)
                }
            }
            val next = (parents + listOfNotNull(node.text.takeUnless { node.secret }, node.description, node.resourceId)
                .firstOrNull { it.isNotBlank() }?.takeWhole(100).orEmpty()).filter(String::isNotBlank).takeLast(8)
            node.children.forEach { visit(it, next, clickRef, editRef) }
        }
        screen.windows.forEach { window -> window.nodes.forEach { visit(it, listOfNotNull(window.title, window.packageName), null, null) } }
        if (screen.windows.isEmpty()) {
            screen.elements.forEach { e ->
                if ((query.text == null || (!e.secret && e.name.contains(query.text, true))) &&
                    (query.resourceId == null || e.resourceId?.contains(query.resourceId, true) == true) &&
                    (query.role == null || e.role.contains(query.role, true))) {
                    total++
                    if (matches.size < limit) matches += buildJsonObject {
                        put("ref", e.ref); put("role", e.role)
                        if (e.clickable) put("actionRef", e.ref)
                        if (e.editable) put("editRef", e.ref)
                        if (!e.secret) put("name", e.name)
                        e.resourceId?.let { put("resourceId", it) }
                        put("bounds", JsonArray(e.bounds.map(::JsonPrimitive)))
                        put("parents", JsonArray(emptyList()))
                        if (e.clickable) put("clickable", true)
                        if (e.editable) put("editable", true)
                    }
                }
            }
        }
        return buildJsonObject {
            put("snapshotId", screen.snapshotId)
            put("currentApp", screen.packageName ?: screen.unreadableApp)
            put("total", total)
            put("truncated", total > matches.size)
            put("matches", JsonArray(matches))
        }
    }

    /** 一个节点自身没有可读文字时,用它后代的文字当名字(和元素表给可点容器起名同一规则)。 */
    private fun descendantLabel(node: UiTreeNode): String {
        val parts = mutableListOf<String>()
        fun collect(n: UiTreeNode) {
            listOfNotNull(n.text?.takeUnless { n.secret }, n.description?.takeUnless { n.secret })
                .filter(String::isNotBlank)
                .forEach { if (it !in parts) parts += it }
            n.children.forEach(::collect)
        }
        node.children.forEach(::collect)
        return parts.joinToString(" ")
    }

    /** 重叠区域按整段顺序合并,同文的两条独立消息仍可保留。 */
    fun appendPage(accumulated: List<String>, page: List<String>, sticky: Set<String> = emptySet()): List<String> {
        if (page.isEmpty()) return accumulated
        val overlap = (minOf(accumulated.size, page.size) downTo 1).firstOrNull { n -> accumulated.takeLast(n) == page.take(n) } ?: 0
        if (overlap == 0) contentOverlapAppend(accumulated, page, sticky)?.let { return it }
        if (overlap == 0 && stalled(accumulated.takeLast(page.size + 2), page)) return accumulated
        return accumulated + page.drop(overlap)
    }

    fun prependPage(accumulated: List<String>, page: List<String>, sticky: Set<String> = emptySet()): List<String> {
        if (page.isEmpty()) return accumulated
        val overlap = (minOf(accumulated.size, page.size) downTo 1).firstOrNull { n -> page.takeLast(n) == accumulated.take(n) } ?: 0
        if (overlap == 0) contentOverlapPrepend(accumulated, page, sticky)?.let { return it }
        if (overlap == 0 && stalled(accumulated.take(page.size + 2), page)) return accumulated
        return page.dropLast(overlap) + accumulated
    }

    /**
     * 顶端 / 底端吸附的提示条每屏都在、屏幕位置不变,按位置排进内容行后每屏落在不同行 → 两屏内容行凑不到连续 2 行,整屏重复接上。
     * 吸附行 = 真的滚动过的每一屏都有、且每屏都在同一高度(差 [STICKY_TOL] 以内)、每屏只出现一次的同文字行。比对重叠时按状态行跳过。
     * - 只看滚动过的屏:第一屏,加上相对前一屏有别的内容换了位置或进来新内容的屏;这样的屏不到 2 屏(列表短、滚不动、撞底)不认任何吸附行,
     *   否则两屏同位置的每一行(重复的时间、「已读」、同文字消息)都会被当成吸附行删掉
     * - 同一屏里出现 2 次以上的文字不算;认出来超过 [MAX_STICKY] 行也不认(吸附条不会这么多)
     * 只出现在部分屏、或位置跟着滚动走的同文字消息不算。[pages] 每屏一个「文字 → 出现的 top 集合」。
     */
    fun stickyLines(pages: List<Map<String, Set<Int>>>): Set<String> {
        if (pages.size < 2) return emptySet()
        val loose = fixedLines(pages)
        val scrolled = pages.filterIndexed { i, p -> i == 0 || moved(pages[i - 1], p, loose) }
        if (scrolled.size < 2) return emptySet()
        val fixed = fixedLines(scrolled)
        if (fixed.isEmpty() || fixed.size > MAX_STICKY) return emptySet()
        // 不同消息可能刚好排在同一高度。只有始终在滚动正文上方或下方的固定行才算提示条。
        val top = fixed.toMutableSet()
        val bottom = fixed.toMutableSet()
        for (page in scrolled) {
            val body = page.filterKeys { it !in fixed }.values.flatten()
            if (body.isEmpty()) return emptySet()
            val first = body.min()
            val last = body.max()
            top.removeAll { page.getValue(it).single() >= first }
            bottom.removeAll { page.getValue(it).single() <= last }
        }
        return top + bottom
    }

    /** 每屏都有、每屏只出现一次、每屏同一高度的文字。 */
    private fun fixedLines(pages: List<Map<String, Set<Int>>>): Set<String> {
        val first = pages.first()
        return first.keys.filterTo(HashSet()) { text ->
            pages.all { p -> p[text]?.size == 1 } &&
                first.getValue(text).any { y0 -> pages.all { p -> p[text]?.any { kotlin.math.abs(it - y0) <= STICKY_TOL } == true } }
        }
    }

    /** 这一屏相对前一屏有没有往前:除了 [fixed] 以外,有文字是新进来的,或位置跟前一屏不同。 */
    private fun moved(prev: Map<String, Set<Int>>, page: Map<String, Set<Int>>, fixed: Set<String>): Boolean =
        page.any { (text, tops) ->
            text !in fixed && (prev[text]?.let { before -> tops.all { y -> before.any { kotlin.math.abs(it - y) <= STICKY_TOL } } && tops.size == before.size } != true)
        }

    /** 收完的输出里吸附行只留第一次出现的那一行,后面每屏带进来的同一行去掉。 */
    fun keepStickyOnce(lines: List<String>, sticky: Set<String>): List<String> {
        if (sticky.isEmpty()) return lines
        val seen = HashSet<String>()
        return lines.filter { l -> val t = l.trim(); t !in sticky || seen.add(t) }
    }

    private fun status(sticky: Set<String>): (String) -> Boolean = { s -> statusLine(s) || s.trim() in sticky }

    // 页面顶端的大标题栏滚动时收起 / 展开,展开那次列表被往下推:这一屏整屏就是上一屏范围里连续的一段(比如上一屏少了最后一行),
    // 画面其实没往前。首尾对不上,原规则会把整屏再接一次、内容重复。
    // 只在上一屏范围([recent]:已收内容靠这一侧的 page.size + 2 行)里找,整屏逐行相同、且非状态行至少 [MIN_STALLED_LINES] 行 → 不加行;
    // 不在整份已收内容里找(「好的 / 已读 / 10:01」这种短段常撞到很早以前的旧段)。连续没有新内容照旧由「没有新内容」停下。
    private fun stalled(recent: List<String>, page: List<String>): Boolean =
        page.count { !statusLine(it) } >= MIN_STALLED_LINES && java.util.Collections.indexOfSubList(recent, page) >= 0

    // 聊天室里同一条气泡的「已读」和时间,两屏读出来的先后可能不一样(按纵坐标排,气泡挪了位置就换序),
    // 整行比对找不到重叠 → 第二屏整段接上,中间一段消息出现两次,数条数、找最后一条都会错。
    // 整行比对为 0 时才退一步:去掉状态行(空白 / 零宽、hh:mm、2 字以内如「已读」)只比内容行,连续至少 2 行内容相同才算重叠;其余照旧。
    private fun statusLine(s: String): Boolean {
        val t = s.replace("\u200B", "").trim()
        return t.length <= 2 || CLOCK.matches(t)
    }

    private fun contentOverlapAppend(accumulated: List<String>, page: List<String>, sticky: Set<String>): List<String>? {
        val st = status(sticky)
        val acc = accumulated.filterNot(st)
        val idx = page.indices.filterNot { st(page[it]) }
        val keys = idx.map { page[it] }
        val n = (minOf(acc.size, keys.size) downTo MIN_CONTENT_OVERLAP).firstOrNull { acc.takeLast(it) == keys.take(it) } ?: return null
        var cut = idx[n - 1] + 1
        // 只丢上一屏末尾已经有的那几行状态(次序可能不同);「好的」这样的短消息看着也像状态行,上一屏没有就是新内容
        val seen = accumulated.takeLastWhile(st).toMutableList()
        while (cut < page.size && seen.remove(page[cut])) cut++
        return accumulated + page.drop(cut)
    }

    private fun contentOverlapPrepend(accumulated: List<String>, page: List<String>, sticky: Set<String>): List<String>? {
        val st = status(sticky)
        val acc = accumulated.filterNot(st)
        val idx = page.indices.filterNot { st(page[it]) }
        val keys = idx.map { page[it] }
        val n = (minOf(acc.size, keys.size) downTo MIN_CONTENT_OVERLAP).firstOrNull { keys.takeLast(it) == acc.take(it) } ?: return null
        var cut = idx[keys.size - n]
        val seen = accumulated.takeWhile(st).toMutableList()
        while (cut > 0 && seen.remove(page[cut - 1])) cut--
        return page.take(cut) + accumulated
    }

    private val CLOCK = Regex("""\d{1,2}:\d{2}""")
    private const val STICKY_TOL = 8
    private const val MAX_STICKY = 3
    private const val MIN_CONTENT_OVERLAP = 2
    private const val MIN_STALLED_LINES = 3
}
