package com.wangzan101.mika.memory.ui

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.core.learn.memory.MemoryIndex
import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemoryRejected
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.TaskMemory
import com.wangzan101.mika.core.learn.memory.TaskMemoryStore
import com.wangzan101.mika.core.learn.knowledge.FrontMatter
import com.wangzan101.mika.core.learn.skills.SkillDrafter
import com.wangzan101.mika.core.learn.skills.SkillImport
import com.wangzan101.mika.core.learn.skills.SkillMeta
import com.wangzan101.mika.skills.SkillImportFlow
import com.wangzan101.mika.core.assembly.knownToolNames
import com.wangzan101.mika.core.learn.skills.PersonalSkill
import com.wangzan101.mika.core.learn.skills.PersonalSkills
import com.wangzan101.mika.core.learn.skills.SkillStatus
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDraftStore
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeDrafter
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeStage
import com.wangzan101.mika.core.learn.knowledge.AppKnowledgeTrial
import com.wangzan101.mika.settings.MemorySettings
import com.wangzan101.mika.settings.MemorySwitches
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import com.wangzan101.mika.i18n.uiLocale
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.settings.ui.models.edit
import com.wangzan101.mika.voice.ui.nameOf

/** 列表里的一条记忆;[source] 是「你在 10 月 23 日说:『…』」或「你手写的」。 */
data class Row(
    val id: String, val kind: MemoryKind, val content: String, val keywords: List<String>, val source: String,
    val pinned: Boolean, val pending: Boolean, val replaces: String?,
)

/** [clearStage]:0 没在清除,1 第一次确认,2 第二次确认。[message] 是一次性的提示(比如「这类信息我不会记」)。 */
data class MemoryUi(
    val query: String = "",
    val pending: List<Row> = emptyList(),
    val rows: List<Row> = emptyList(),
    val brokenNotice: String? = null,
    val switches: MemorySwitches = MemorySwitches(),
    val message: String? = null,
    val clearStage: Int = 0,
    val skills: SkillsUi = SkillsUi(),
) {
    /** 技能页「待确认」的条数:待批准的做法 + 技能草稿 + 还没收下的 App 知识草稿。设置首页技能那一行也显示它。 */
    val pendingCount: Int get() = pending.size + skills.drafts.size + skills.appKnowledge.count { it.stage == AppKnowledgeStage.Draft }
}

/**
 * 「记忆与技能」页的状态:分段、搜索(空查询按更新时间倒序)、待批准的做法置顶、编辑、置顶、删除、手写新增、
 * 全部清除(两次确认)和三个开关。技能分段见 [SkillsUi]。
 */
class MemoryViewModel(
    private val store: MemoryStore,
    private val settings: MemorySettings,
    private val skills: PersonalSkills?,
    scope: CoroutineScope,
    brokenNotice: StateFlow<String?> = MutableStateFlow(null),
    /** 全部清除:记忆文件、坏文件另存、个人技能都删掉并重建密钥。 */
    private val wipe: () -> Unit = { store.clearAll() },
    private val clock: () -> Long = System::currentTimeMillis,
    /** 删掉了一条记忆:对话里指向它的提示也去掉。 */
    private val onForgotten: (String) -> Unit = {},
    /** 收下改过的技能时校验提到的工具名。 */
    private val toolNames: Set<String> = knownToolNames(),
    /** 跑技能脚本的工具名。 */
    private val scriptTool: String? = knownTools().nameOf(Verb.RunBundledScript),
    /** 收下改过的技能时:提到跑脚本的工具的,脚本得是清单里标为可运行的。 */
    private val runnableScripts: Set<String> = emptySet(),
    private val appDrafts: AppKnowledgeDraftStore? = null,
    /** 内置技能的名字:导入的技能不能用。 */
    private val builtinSkillNames: Set<String> = emptySet(),
    /** 示范草稿收下、拒绝或删除后清掉本机轨迹。 */
    private val onSkillRetired: (PersonalSkill) -> Unit = {},
    /** 跨会话任务摘要;开关关着或没给时为 null。 */
    private val taskMemory: TaskMemoryStore? = null,
) {
    private val local = MutableStateFlow(MemoryUi())
    private val skillsVersion = MutableStateFlow(0)

    /** 跨会话任务摘要(新的在前);开关关着时恒为空。 */
    val tasks: StateFlow<List<TaskMemory>> = taskMemory?.items ?: MutableStateFlow(emptyList())

    val ui: StateFlow<MemoryUi> = combine(local, store.items, settings.switches, brokenNotice, skillsVersion) { l, items, sw, broken, _ ->
        val all = filtered(items, l.query)
        l.copy(
            pending = all.filter { it.status == MemoryStatus.pending }.map(::row),
            rows = all.filter { it.status == MemoryStatus.active }.map(::row),
            brokenNotice = broken, switches = sw,
            skills = skillsUi(),
        )
    }.stateIn(scope, SharingStarted.Eagerly, MemoryUi())

    fun search(q: String) = local.update { it.copy(query = q) }
    fun dismissMessage() = local.update { it.copy(message = null) }

    /** 手写新增([id] 为 null)或改一条([id] 给出):过了返回 null,没过返回原因给输入框自己显示(框还开着,打的字不丢)。 */
    fun save(id: String?, kind: MemoryKind, content: String, keywords: List<String>): String? {
        val source = MemorySource("manual", atMs = clock())
        // 用户自己手写的:他写什么存什么
        val result = if (id == null) store.add(kind, content, keywords, source, userAsked = true) else store.update(id, content, keywords, source, userAsked = true)
        return when ((result.exceptionOrNull() as? MemoryRejected)?.code) {
            null -> null
            "too_long" -> tr(R.string.memory_too_long)
            "memory_full" -> tr(R.string.memory_full)
            "unavailable" -> tr(R.string.memory_unavailable)
            else -> tr(R.string.memory_not_changed)
        }
    }

    fun setPinned(id: String, pinned: Boolean) = store.setPinned(id, pinned)
    fun delete(id: String) {
        if (store.forget(id).isSuccess) onForgotten(id)
    }
    fun approve(id: String) { store.approve(id) }
    /**
     * 待批准的做法点「不要」:改已有条目的,恢复原来那份并保持生效;新条目没有旧内容,才删除(和结果卡片同一套,见 [MemoryStore.rejectPending])。
     */
    fun reject(id: String) {
        if (store.rejectPending(id, token = null) && store.items.value.none { it.id == id }) onForgotten(id)
    }

    fun requestClear() = local.update { it.copy(clearStage = 1) }
    fun cancelClear() = local.update { it.copy(clearStage = 0) }
    fun confirmClear() {
        val stage = local.value.clearStage
        if (stage == 2) wipe()
        local.update { it.copy(clearStage = if (stage == 1) 2 else 0) }
        skillsVersion.update { it + 1 }
    }

    fun setSwitches(transform: (MemorySwitches) -> MemorySwitches) = settings.update(transform)

    /** 删掉一条任务摘要(跨会话检索用的经验缓存)。 */
    fun deleteTask(id: String) { taskMemory?.forget(id) }

    private fun filtered(items: List<MemoryItem>, query: String): List<MemoryItem> =
        if (query.isBlank()) items.sortedByDescending { it.updatedAt }
        // 用户主动查找:内容或检索词里包含所搜词语的都列出来
        else MemoryIndex(items).lookup(query, items.size.coerceAtLeast(1), includePending = true).map { it.first }

    private fun row(m: MemoryItem) = Row(m.id, m.kind, m.content, m.keywords, sourceLine(m.source), m.pinned, m.status == MemoryStatus.pending, m.replaces)

    // ---- 技能分段 ----
    private fun skillsUi(): SkillsUi = skills?.let { SkillsUi.of(it, appDrafts) } ?: SkillsUi()
    private fun skillsChanged() = skillsVersion.update { it + 1 }

    /**
     * 收下草稿;[edited] 是用户改过的全文,和起草出来的一样要过格式与安全校验,不过就不收并说明。
     * 导入的草稿是别人写的,没改过也照样再校验一遍;自学的草稿起草时已按那次运行的工具校验过,没改过就不再查。
     */
    fun approveSkill(draftId: String, edited: String? = null) {
        val p = skills ?: return
        // 别家标准格式的导入技能原样保存,不按 Mika 的五小节校验(敏感内容导入时只提示)
        val checked = if (p.drafts()[draftId]?.standardImport == true) null
            else edited ?: p.drafts()[draftId]?.takeIf { it.imported }?.markdown
        // 用户收下(改过)的就是他要的:不再按密码、号码拦
        val problem = checked?.let { SkillDrafter.validate(it, toolNames, scriptTool, runnableScripts, userAsked = true) }
        if (problem != null) {
            local.update { it.copy(message = SKILL_PROBLEMS[problem] ?: tr(R.string.skill_bad_format)) }
            return
        }
        val before = p.drafts()[draftId]
        if (p.approve(draftId, edited) == null) {
            local.update { it.copy(message = tr(R.string.skill_changed)) }
        } else before?.let(onSkillRetired)
        skillsChanged()
    }

    fun rejectSkill(draftId: String) {
        val before = skills?.drafts()?.get(draftId)
        skills?.reject(draftId)
        before?.let(onSkillRetired)
        skillsChanged()
    }

    /**
     * 导入别人分享的技能全文:过了校验放进技能页的「待确认」,返回 null;不过就返回原因,由导入框自己显示(框还开着,粘的字不丢)。
     */
    fun importSkill(text: String): String? {
        val p = skills ?: return tr(R.string.skill_bad_format)
        return when (val r = SkillImport.prepare(text, p, builtinSkillNames, toolNames, scriptTool, runnableScripts, UUID.randomUUID().toString(), clock())) {
            is SkillImport.Result.Ready -> {
                p.putPending(r.id, r.skill)
                skillsChanged()
                local.update { it.copy(message = tr(R.string.skill_imported)) }
                null
            }
            is SkillImport.Result.Rejected -> SKILL_PROBLEMS[r.problem] ?: tr(R.string.skill_bad_format)
        }
    }

    /** 「导入技能」页、技能市场用的流程(找技能、加入试用、查更新、导出 zip)。 */
    val importFlow: SkillImportFlow? by lazy {
        skills?.let { SkillImportFlow(it, builtinSkillNames, toolNames, scriptTool, runnableScripts, clock = clock) }
    }

    /** 导入页加入了 [count] 份:刷新列表并说一声。 */
    fun importedSkills(count: Int) {
        skillsChanged()
        if (count > 0) local.update { it.copy(message = tr(R.string.skill_import_added, count)) }
    }

    fun skill(name: String): PersonalSkill? = skills?.get(name)

    fun say(message: String) = local.update { it.copy(message = message) }

    fun approveAppDraft(id: String) { appDrafts?.approve(id); skillsChanged() }
    fun rejectAppDraft(id: String) { appDrafts?.reject(id); skillsChanged() }

    fun suspendSkill(name: String) = changeSkill(name) { it.copy(status = SkillStatus.suspended) }

    /** 恢复时清掉旧结果,免得下一次一不顺又马上被停用。 */
    fun restoreSkill(name: String) = changeSkill(name) {
        it.copy(status = it.restoredStatus(), outcomes = emptyList())
    }

    fun deleteSkill(name: String) {
        val before = skills?.get(name)
        skills?.remove(name)
        before?.let(onSkillRetired)
        skillsChanged()
    }

    /**
     * 直接改一份已收下技能的全文(#956):过和收下、导入同一道校验,不过返回原因(编辑框里显示,字不丢);
     * 头部名字对齐目录名,来源、结果、状态都不动;旧版由 update 先归档,「恢复上一版」照常可用。
     */
    fun editSkill(name: String, text: String): String? {
        val p = skills ?: return tr(R.string.skill_bad_format)
        // 导入的标准技能:原文怎么改都照存,标「本机改过」(查上游更新时提醒会被换掉)
        if (p.get(name)?.standardImport == true) {
            p.update(name) { it.copy(markdown = text, origin = it.origin?.copy(edited = true)) } ?: return tr(R.string.skill_changed)
            skillsChanged()
            return null
        }
        SkillDrafter.validate(text, toolNames, scriptTool, runnableScripts, userAsked = true)?.let { return SKILL_PROBLEMS[it] ?: tr(R.string.skill_bad_format) }
        p.update(name) { it.copy(markdown = PersonalSkills.withName(text, name)) } ?: return tr(R.string.skill_changed)
        skillsChanged()
        return null
    }

    fun restorePreviousSkill(name: String) {
        val p = skills ?: return
        val revision = p.revisions(name).firstOrNull() ?: return
        if (!p.restore(revision.id)) local.update { it.copy(message = tr(R.string.skill_restore_failed)) }
        skillsChanged()
    }

    private fun changeSkill(name: String, change: (PersonalSkill) -> PersonalSkill) {
        val p = skills ?: return
        p.get(name)?.let { p.put(change(it)) }
        skillsChanged()
    }

    companion object {
        private val SKILL_PROBLEMS get() = mapOf(
            "invalid_name" to tr(R.string.skill_invalid_name),
            "missing_description" to tr(R.string.skill_missing_description),
            "missing_section" to tr(R.string.skill_missing_section),
            "too_long" to tr(R.string.skill_too_long),
            "unknown_tool" to tr(R.string.skill_unknown_tool),
            "builtin_name" to tr(R.string.skill_builtin_name),
            "draft_pending" to tr(R.string.skill_draft_pending),
        )

        fun sourceLine(s: MemorySource): String =
            if (s.type == "manual") tr(R.string.memory_manual)
            else SimpleDateFormat(tr(R.string.date_pattern_md), uiLocale()).format(Date(s.atMs)).let { day ->
                // Mika 自己归纳出来的:引的是用户提出要求的那句话,不能说成「你说的」
                if (s.type == com.wangzan101.mika.core.learn.memory.MemoryContext.INFERRED) tr(R.string.memory_inferred, day, s.quote.orEmpty())
                else if (s.channel != null && s.channel != "Ui") tr(R.string.memory_said_via, day, s.channel, s.quote.orEmpty())
                else tr(R.string.memory_said, day, s.quote.orEmpty())
            }
    }
}

/**
 * 一份 App 知识补充。待确认的:[revision] 为 true 是对在用那份的修订,否则是第一次补充;
 * [changedLines] 是相对在用那份(第一次补充时相对空白)加了、去掉的行。
 * [replaced]:收下的修订正在试用,暂时顶替了这一份(不注入;修订被归档就换回来)。
 */
data class AppKnowledgeRow(val id: String, val name: String, val markdown: String, val stage: AppKnowledgeStage,
    val revision: Boolean = false, val changedLines: List<String> = emptyList(), val replaced: Boolean = false)

/** 技能分段的内容:待收下的草稿和已收下的个人技能(在用的在前)。 */

data class SkillsUi(val drafts: List<SkillRow> = emptyList(), val installed: List<SkillRow> = emptyList(),
    val appKnowledge: List<AppKnowledgeRow> = emptyList()) {
    companion object {
        fun of(skills: PersonalSkills, appDrafts: AppKnowledgeDraftStore? = null): SkillsUi {
            val installed = skills.list()
            val byName = installed.associateBy { it.name }
            val drafts = skills.drafts().map { (id, d) ->
                row(id, d).copy(changedLines = d.replacesDraftOf?.let { byName[it] }?.let { changedLines(it.markdown, d.markdown) }.orEmpty())
            }
            val all = appDrafts?.all().orEmpty()
            val byId = all.associateBy { it.id }
            val appRows = all.filter { it.stage != AppKnowledgeStage.Archived }.map { d ->
                val row = AppKnowledgeRow(d.id, d.display.ifBlank { d.appName }, d.markdown, d.stage)
                if (d.stage != AppKnowledgeStage.Draft) row.copy(replaced = AppKnowledgeTrial.inUse(all, d.appName)?.id != d.id)
                else row.copy(revision = d.revises != null,
                    changedLines = changedLines(d.revises?.let { byId[it] }?.markdown?.let(AppKnowledgeDrafter::facts).orEmpty(), d.markdown))
            }
            return SkillsUi(drafts, installed.sortedBy { it.status == SkillStatus.suspended }.map { row(it.name, it, skills) }, appRows)
        }

        private fun row(id: String, s: PersonalSkill, skills: PersonalSkills? = null): SkillRow {
            val origin = s.origin
            if (s.standardImport && origin != null) {
                val meta = SkillMeta.of(s.markdown)
                return SkillRow(
                    id, s.name, origin.display ?: meta.display ?: meta.name?.takeIf { it != s.name } ?: s.name, meta.description,
                    s.markdown, suspended = s.status == SkillStatus.suspended, trial = s.status == SkillStatus.trial,
                    canRestore = skills?.revisions(s.name)?.isNotEmpty() == true,
                    recent = s.outcomes.takeLast(3).map(::outcomeLabel), imported = true,
                    standard = true, origin = origin.label().takeIf { origin.url != null }, fixes = origin.adapters, edited = origin.edited,
                    files = skills?.files(s.name).orEmpty(), canUpdate = origin.url?.startsWith("http") == true,
                )
            }
            val meta = FrontMatter.parse(s.markdown).first
            return SkillRow(
                id, s.name, (meta["display"] as? String)?.takeIf { it.isNotBlank() } ?: s.name, meta["description"] as? String ?: "",
                s.markdown, suspended = s.status == SkillStatus.suspended, trial = s.status == SkillStatus.trial,
                canRestore = skills?.revisions(s.name)?.isNotEmpty() == true,
                recent = s.outcomes.takeLast(3).map(::outcomeLabel),
                userCreated = s.createdByUser,
                imported = s.imported,
                origin = origin?.label()?.takeIf { origin.url != null },
                canUpdate = origin?.url?.startsWith("http") == true,
            )
        }

        /** 更新草稿相对原来那份(技能或 App 知识补充):「+ 」新增的行、「- 」去掉的行(不比空行)。 */
        fun changedLines(old: String, new: String): List<String> {
            val before = old.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            val after = new.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            return after.filter { it !in before }.map { "+ $it" } + before.filter { it !in after }.map { "- $it" }
        }

        private fun outcomeLabel(o: String) = when (o) {
            "verified" -> tr(R.string.verify_passed)
            "unverified" -> tr(R.string.verify_unverified)
            "verifier_rejected" -> tr(R.string.verify_returned)
            else -> tr(R.string.capsule_failed)
        }
    }
}

/** [id] 是草稿编号(已收下的为技能名);[changedLines] 是更新草稿相对原技能改了的行。 */
data class SkillRow(
    val id: String, val name: String, val display: String, val description: String, val markdown: String,
    val suspended: Boolean = false, val trial: Boolean = false, val canRestore: Boolean = false,
    val recent: List<String> = emptyList(), val changedLines: List<String> = emptyList(),
    /** 用户在任务里要求写下的(不是从办成的任务里学来的)。 */
    val userCreated: Boolean = false,
    /** 从别人分享的全文导入的。 */
    val imported: Boolean = false,
    /** 别家标准格式、原样保存的导入技能。 */
    val standard: Boolean = false,
    /** 来源(如 `github.com/anthropics/skills · skills/pdf`)。 */
    val origin: String? = null,
    /** 导入时做过的修正码。 */
    val fixes: List<String> = emptyList(),
    /** 导入后在本机改过。 */
    val edited: Boolean = false,
    /** SKILL.md 之外的附件。 */
    val files: List<String> = emptyList(),
    /** 从链接导入,能查上游更新。 */
    val canUpdate: Boolean = false,
)
