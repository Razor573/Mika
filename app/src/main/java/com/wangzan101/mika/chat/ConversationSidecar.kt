package com.wangzan101.mika.chat

import com.wangzan101.mika.core.workspace.AtomicFiles
import java.io.File

/**
 * 对话文件 `<编号>.json` 旁边的旁挂文件登记表：盘上的名字是 `<编号><后缀>`，写入一律先写 `<名字>.tmp` 再换过去。
 * [ConversationStore] 的文件名、写入、删除、首次建摘要表、「哪些 `.json` 才是对话」都查这张表；
 * 新增一种旁挂文件只在这里加一项，不必再到各处补后缀。后缀就是盘上的格式，已有的不能改。
 */
internal enum class ConversationSidecar(
    val suffix: String,
    private val durable: Boolean = false,
    private val move: AtomicFiles.Move = AtomicFiles.Move.Rename,
    private val fallback: AtomicFiles.Fallback = AtomicFiles.Fallback.WriteDirect,
    /** 删对话时留下不删（代次要活过删除，旧任务的补写才认得出来）。 */
    val keptOnDelete: Boolean = false,
) {
    /** 标题（模型起的或用户改的）。 */
    TITLE(".title"),
    /** 标题是模型起的标记（空文件）。 */
    TITLE_AUTO(".json.title_auto"),
    /** 置顶时间。 */
    PIN(".pin"),
    /** 从哪一页开始的。 */
    PAGE(".page"),
    /** 分支来源。 */
    BRANCH(".branch"),
    /** 归档时间。 */
    ARCHIVE(".archive"),
    /** 最近一次手动取消归档的时间。 */
    RESTORED(".restored"),
    /** 人格和切换记录。 */
    PERSONA(".persona"),
    /** 所属项目。 */
    PROJECT(".project", move = AtomicFiles.Move.AtomicThenRename),
    /** 前台派活开的子对话属于哪个前台对话。 */
    DESK_PARENT(".desk_parent"),
    /** 对话自己的运行设置；以 `.json` 结尾但不是一轮轮的对话。 */
    SETTINGS(".settings.json", move = AtomicFiles.Move.Atomic, fallback = AtomicFiles.Fallback.None),
    /** 用量。 */
    USAGE(".json.usage", move = AtomicFiles.Move.Atomic, fallback = AtomicFiles.Fallback.None),
    /** 手动压缩的边界,没有消息正文。 */
    DESK_FOLD(".json.desk_fold", move = AtomicFiles.Move.Atomic, fallback = AtomicFiles.Fallback.None),
    /** 语音通话记录。 */
    CALLS(".json.calls", move = AtomicFiles.Move.Atomic, fallback = AtomicFiles.Fallback.None),
    /** 持久代次：每删一次加一。 */
    EPOCH(".epoch", durable = true, move = AtomicFiles.Move.Atomic, fallback = AtomicFiles.Fallback.None, keptOnDelete = true),
    ;

    /** [id] 须是已经滤成安全字符的对话编号。 */
    fun name(id: String): String = id + suffix

    fun file(dir: File, id: String): File = File(dir, name(id))

    /** 写这个旁挂文件；返回内容是否已在目标上，换不过去且没有退路的照 [AtomicFiles.write] 抛出。不建父目录。 */
    fun write(dir: File, id: String, text: String): Boolean =
        AtomicFiles.write(file(dir, id), text, durable = durable, move = move, fallback = fallback)

    companion object {
        const val MAIN_SUFFIX = ".json"

        fun mainName(id: String): String = id + MAIN_SUFFIX

        /** [fileName] 是不是一个对话文件（`.json` 结尾，且不是哪种旁挂文件）。 */
        fun isMain(fileName: String): Boolean =
            fileName.endsWith(MAIN_SUFFIX) && entries.none { fileName.endsWith(it.suffix) }

        /** 删对话 [id] 时要一起删的名字：对话文件、`<对话文件>.` 开头的（临时文件、挪到一边的损坏文件）、表里不留的旁挂文件及其临时文件。 */
        fun removedWith(id: String): (String) -> Boolean {
            val main = mainName(id)
            val names = entries.filterNot { it.keptOnDelete }.flatMapTo(mutableSetOf()) { listOf(it.name(id), it.name(id) + ".tmp") }
            return { name -> name == main || name.startsWith("$main.") || name in names }
        }
    }
}
