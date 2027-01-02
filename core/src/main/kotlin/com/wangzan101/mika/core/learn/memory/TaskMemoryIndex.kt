package com.wangzan101.mika.core.learn.memory

import com.wangzan101.mika.core.miniapp.PageValues

/** 跨会话任务摘要的检索:按关键词、App 包名、时间范围筛,给回最相关的几条(最新的在前)。 */
class TaskMemoryIndex(private val items: List<TaskMemory>) {

    /** 一层索引里的一条:标题、时间、用到的 App/网站、一句话结论和步数,不给步骤原文。 */
    data class Hit(
        val id: String,
        val goal: String,
        val conclusion: String,
        val apps: List<String>,
        val sites: List<String>,
        val createdAt: Long,
        val steps: Int,
    )

    /** 每个关键词都要命中同一任务的概要字段。整句优先,同级按新到旧。不读取步骤原文。 */
    fun search(query: String, app: String?, since: Long?, limit: Int): List<TaskMemory> {
        if (limit <= 0) return emptyList()
        val q = PageValues.plain(query).trim()
        val terms = q.split(SPACE).filter(String::isNotBlank).distinct()
        val appKey = app?.trim()?.takeIf { it.isNotEmpty() }
        return items.asSequence()
            .filter { since == null || it.createdAt >= since }
            .filter { appKey == null || it.apps.contains(appKey) }
            .mapNotNull { task ->
                if (terms.isEmpty()) return@mapNotNull task to 0
                val goal = PageValues.plain(task.goal)
                fun inSummary(word: String) = goal.contains(word, true) || task.conclusion.contains(word, true)
                fun matches(word: String) = inSummary(word) || task.steps.any { it.label.contains(word, true) }
                val score = when {
                    matches(q) -> Int.MAX_VALUE
                    terms.size > 1 && terms.all(::matches) -> terms.count(::inSummary)
                    else -> return@mapNotNull null
                }
                task to score
            }
            .sortedWith(compareByDescending<Pair<TaskMemory, Int>> { it.second }.thenByDescending { it.first.createdAt })
            .take(limit)
            .map { it.first }
            .toList()
    }

    companion object {
        private val SPACE = Regex("""[\s\u3000\u00A0]+""")
        fun hit(m: TaskMemory): Hit =
            Hit(m.id, m.goal, m.conclusion, m.apps, m.sites, m.createdAt, m.steps.size)
    }
}
