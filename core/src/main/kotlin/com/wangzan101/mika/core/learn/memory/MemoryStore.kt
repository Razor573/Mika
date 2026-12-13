package com.wangzan101.mika.core.learn.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 一次变更;[undoToken] 交给 [MemoryStore.undo] 可恢复到变更之前。 */
sealed interface Change {
    val undoToken: String

    data class Added(val item: MemoryItem, override val undoToken: String) : Change
    data class Updated(val item: MemoryItem, val before: MemoryItem, override val undoToken: String) : Change
    data class Forgot(val before: MemoryItem, override val undoToken: String) : Change
}

/** 整份读写;加密落盘由 app 层实现。 */
interface MemoryPersistence {
    fun load(): List<MemoryItem>
    fun save(items: List<MemoryItem>)
}

/** [code]:`sensitive`(只有没让记的自动提取会碰到)|`too_long`|`memory_full`|`not_found`|`duplicate_id`|`unavailable`(记忆文件暂时读不出)。 */
class MemoryRejected(val code: String) : Exception(code)

/**
 * 记忆的唯一写入口。所有写方法共用一把锁:并行任务的写入串行化。
 * 用户没开口让记的(自动提取)写入前过 [SensitiveFilter];用户亲口让记、让改的([userAsked])照存——用户的要求就是依据。
 * 每次变更整份落盘;撤销令牌只在内存里保留最近 [UNDO_KEEP] 个。
 */
class MemoryStore(
    private val persistence: MemoryPersistence,
    val clock: () -> Long,
    private val ids: () -> String,
    val limit: Int = 500,
    /**
     * 用户让 Mika 记一件事、而内容里有用户自己没说过的具体值时:false(默认)不收;true 照存,来源记成 `inferred`
     * (见 [MemorySource])。由「记忆与技能」里的开关定,每次保存时现读。
     */
    val inferenceAllowed: () -> Boolean = { false },
) {
    private val lock = Any()
    // 读不出(密钥库一时不可用)时先当空的用,但不许写:写了就会用空表盖掉真正的记忆文件
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    val items: StateFlow<List<MemoryItem>> = _items.asStateFlow()

    /** 记忆文件这次读到了没有;false 时写入一律拒绝(`unavailable`),[reloadIfNeeded] 下次再试。 */
    val available: Boolean get() = loaded

    /** 之前没读出来就再读一次(每个任务开始、每次写入前调用);读到返回 true。 */
    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    private fun tryLoad(): List<MemoryItem>? = try {
        persistence.load().also { loaded = true }
    } catch (e: Exception) {
        null
    }

    // 插入顺序即新旧顺序,超出时丢最旧的
    private val undos = LinkedHashMap<String, Change>()

    fun add(kind: MemoryKind, content: String, keywords: List<String>, source: MemorySource, userAsked: Boolean = false): Result<Change.Added> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val text = clean(content)
        val kws = cleanKeywords(keywords)
        check(text, kws, source, userAsked)?.let { return Result.failure(it) }
        if (_items.value.size >= limit) return Result.failure(MemoryRejected("memory_full"))
        val now = clock()
        val id = ids()
        if (_items.value.any { it.id == id }) return Result.failure(MemoryRejected("duplicate_id"))
        val item = MemoryItem(
            id = id, kind = kind, content = text, keywords = kws, source = source,
            status = if (kind == MemoryKind.procedure) MemoryStatus.pending else MemoryStatus.active,
            createdAt = now, updatedAt = now,
        )
        commit(_items.value + item)
        Result.success(remember { Change.Added(item, it) })
    }

    /**
     * [keywords]/[source] 为 null 时沿用原值。做法的内容被新的非手写来源(模型提取、memory_save / memory_edit)改动后要重新批准;
     * 只改关键词不算。用户在设置里改(manual)或不带来源的改动保持原状态。[userAsked] 同 [add]。
     */
    fun update(id: String, content: String, keywords: List<String>?, source: MemorySource?, userAsked: Boolean = false): Result<Change.Updated> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        val text = clean(content)
        val kws = keywords?.let(::cleanKeywords) ?: before.keywords
        val src = source ?: before.source
        check(text, kws, src, userAsked)?.let { return Result.failure(it) }
        val reapprove = before.kind == MemoryKind.procedure && source != null && source.type != "manual" && text != before.content
        val item = before.copy(
            content = text, keywords = kws, source = src, updatedAt = clock(),
            // 还在待批准时再改,replaces 仍是上一次批准过的那份(新条目没有,为 null):「不要」只回到批准过的内容
            replaces = when {
                before.status == MemoryStatus.pending -> before.replaces
                text != before.content -> before.content
                else -> before.replaces
            },
            status = if (reapprove) MemoryStatus.pending else before.status,
        )
        commit(_items.value.map { if (it.id == id) item else it })
        Result.success(remember { Change.Updated(item, before, it) })
    }

    fun forget(id: String): Result<Change.Forgot> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val matches = _items.value.filter { it.id == id }
        if (matches.size > 1) return Result.failure(MemoryRejected("duplicate_id"))
        val before = matches.singleOrNull() ?: return Result.failure(MemoryRejected("not_found"))
        commit(_items.value.filter { it.id != id })
        Result.success(remember { Change.Forgot(before, it) })
    }

    /**
     * 令牌未知、过期或已用过 → false。撤销只在条目仍是这次改后的样子时才做(之后又被改过/忘掉 → false),
     * 免得把后来的改动一并抹掉;新增的撤销也一样,条目在新增之后被改过就不整条删掉。落盘失败时抛出,令牌保留可重试。
     */
    fun undo(token: String): Boolean = synchronized(lock) {
        val change = undos[token] ?: return false
        val cur = _items.value
        val next = when (change) {
            is Change.Added -> {
                // 新增之后又被改过(批准后又被模型改成待批准、用户在设置里改了内容)就不删:删了会把这些改动
                // 连同原来批准过的做法一起抹掉;只看和 [Change.Updated] 同样的字段
                val now = cur.find { it.id == change.item.id }
                if (now != null && (now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source)) return false
                cur.filter { it.id != change.item.id }
            }
            is Change.Updated -> {
                // 只看这次改动的字段;之后的使用计数、置顶不算「又被改过」,恢复时也保留
                val now = cur.find { it.id == change.item.id }
                if (now == null || now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source) return false
                val restored = change.before.copy(useCount = now.useCount, lastUsedAt = now.lastUsedAt, pinned = now.pinned)
                cur.map { if (it.id == restored.id) restored else it }
            }
            is Change.Forgot -> cur.filter { it.id != change.before.id } + change.before
        }
        commit(next)
        undos.remove(token)
        true
    }

    fun approve(id: String): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        if (cur.none { it.id == id && it.status == MemoryStatus.pending }) return false
        commit(cur.map { if (it.id == id) it.copy(status = MemoryStatus.active) else it })
        true
    }

    /**
     * 用户拒绝一条待批准的修改:把内容恢复成 [MemoryItem.replaces] 里那份并保持生效,而不是删掉整条。
     * 只对待批准的已有条目(有 replaces)有效;新的待批准条目没有旧内容,返回 false。
     */
    fun revertPending(id: String): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        val item = cur.singleOrNull { it.id == id } ?: return false
        if (item.status != MemoryStatus.pending) return false
        val previous = item.replaces?.takeIf { it.isNotBlank() } ?: return false
        commit(cur.map {
            if (it.id == id) it.copy(content = previous, replaces = null, status = MemoryStatus.active, updatedAt = clock()) else it
        })
        true
    }

    /**
     * 对一条待批准的做法点「不要」(结果卡片和设置页「待确认」共用)。条目已经不是待批准的(在别处批准过):不动它,
     * 撤销令牌还有效也不撤。[token] 是当初那次新增或修改的撤销令牌:还有效(没重启过)就撤销它;
     * 失效后(令牌只在内存里)按条目有没有旧内容处理:改的是已有条目就恢复原来那份并保持生效([revertPending]),全新的一条才删掉。
     * 令牌那一次变更之后条目又被改过时(新增的做法批准后又被改成待批准),[undo] 不撤,同样按有没有旧内容处理,和重启过后一样。
     */
    fun rejectPending(id: String, token: String?): Boolean = synchronized(lock) {
        if (_items.value.none { it.id == id && it.status == MemoryStatus.pending }) return false
        if (token != null && undo(token)) return true
        revertPending(id) || forget(id).isSuccess
    }

    fun setPinned(id: String, pinned: Boolean): Unit = synchronized(lock) {
        if (!loaded) return
        val cur = _items.value
        if (cur.none { it.id == id }) return
        commit(cur.map { if (it.id == id) it.copy(pinned = pinned) else it })
    }

    fun markUsed(ids: List<String>): Unit = synchronized(lock) {
        if (ids.isEmpty() || !loaded) return
        val set = ids.toSet()
        val now = clock()
        commit(_items.value.map { if (it.id in set) it.copy(useCount = it.useCount + 1, lastUsedAt = now) else it })
    }

    /** 用户要全部清除:读不出的原文件也一并用空表覆盖,这正是用户的意思。 */
    fun clearAll(): Unit = synchronized(lock) {
        undos.clear()
        loaded = true
        commit(emptyList())
    }

    private fun check(content: String, keywords: List<String>, source: MemorySource, userAsked: Boolean): MemoryRejected? {
        if (content.isEmpty() || content.length > MAX_CONTENT) return MemoryRejected("too_long")
        if (userAsked) return null
        val texts = listOf(content) + keywords + listOfNotNull(source.quote)
        if (texts.any { SensitiveFilter.hit(it) != null }) return MemoryRejected("sensitive")
        return null
    }

    private fun cleanKeywords(keywords: List<String>) =
        keywords.map(::clean).filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)

    private fun commit(next: List<MemoryItem>) {
        // 兜底:任何写入都不能在没读到原文件时发生
        check(loaded) { "memory not loaded" }
        persistence.save(next)
        _items.value = next
    }

    private fun <C : Change> remember(make: (String) -> C): C {
        val change = make(ids())
        undos[change.undoToken] = change
        while (undos.size > UNDO_KEEP) undos.remove(undos.keys.first())
        return change
    }

    companion object {
        const val MAX_CONTENT = 200
        const val MAX_KEYWORDS = 8
        const val UNDO_KEEP = 50
        private val WHITESPACE = Regex("\\s+")

        // 换行、连续空白压成一个空格:记忆块按行编号,内容里不能有换行
        private fun clean(content: String) = WHITESPACE.replace(content.trim(), " ")

        /** 输入框里的字数按存进去的样子算([clean] 之后),免得和实际能不能存对不上。 */
        fun storedLength(content: String): Int = clean(content).length
    }
}
