package com.wangzan101.mika.memory.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeStage
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import com.wangzan101.mika.memory.MemoryRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 设置首页「记忆」「技能」两行行尾的数,和侧栏齿轮的红点:记了几条关于你的事、有几个技能、几条等你确认。
 * [pending] 和技能页「待确认」的条数是同一个算法(待批准的做法 + 技能草稿 + App 知识草稿)。
 */
data class MemorySummary(val memories: Int, val skills: Int, val pending: Int)

/** 进页面时(和 [refresh] 变了时)在后台读一次;读出之前是 null。 */
@Composable
fun rememberMemorySummary(runtime: MemoryRuntime, refresh: Any? = null): State<MemorySummary?> = produceState<MemorySummary?>(null, runtime, refresh) {
    value = withContext(Dispatchers.IO) { runCatching { runtime.summary() }.getOrNull() }
}

private fun MemoryRuntime.summary(): MemorySummary {
    val items = store().items.value
    val skills = skills()
    val appDrafts = appKnowledge().all().count { it.stage == AppKnowledgeStage.Draft }
    return MemorySummary(
        memories = items.count { it.status == MemoryStatus.active && it.kind != MemoryKind.procedure },
        skills = skills.list().size,
        pending = items.count { it.status == MemoryStatus.pending } + skills.drafts().size + appDrafts,
    )
}
