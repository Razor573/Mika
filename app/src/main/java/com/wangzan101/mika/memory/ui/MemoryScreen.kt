package com.wangzan101.mika.memory.ui

import androidx.compose.ui.platform.LocalContext
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.i18n.ClockFormat
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.i18n.trPlural
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.ui.components.keepsKeyboard
import com.wangzan101.mika.ui.components.KeyboardDismissArea
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaNoticeDialog
import com.wangzan101.mika.ui.components.MikaTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.core.learn.knowledge.GuideCatalog
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemoryStore
import com.wangzan101.mika.core.learn.memory.TaskMemory
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.ui.components.ActionSheet
import com.wangzan101.mika.ui.components.BarIconButton
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.RowActions
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.ui.components.SegmentedControl
import com.wangzan101.mika.ui.components.SheetAction
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wangzan101.mika.browser.ui.WebSitesState
import com.wangzan101.mika.settings.ui.RoutesScreen
import com.wangzan101.mika.settings.ui.WebSitesScreen
import com.wangzan101.mika.settings.ui.models.edit
import com.wangzan101.mika.skills.ui.SkillImportRequest
import com.wangzan101.mika.skills.ui.SkillImportScreen
import com.wangzan101.mika.skills.ui.SkillMarketScreen
import com.wangzan101.mika.skills.ui.SkillsSection
import com.wangzan101.mika.proactive.ProactiveLearnScreen
import com.wangzan101.mika.ui.Route
import com.wangzan101.mika.core.learn.replay.Route as LearnedRoute


/** 记忆页按类别分组的顺序和小标题:关于你、偏好。做法是「怎么做一件事」,在技能页。 */
private val MEMORY_KINDS get() = listOf(MemoryKind.fact to tr(R.string.memory_about_you), MemoryKind.preference to tr(R.string.memory_preferences))
private val PROCEDURE_KINDS get() = listOf(MemoryKind.procedure to tr(R.string.memory_procedures))

private enum class MemoryDataPage { Home, WebSites, Routes, Learned }

/** 记忆页、技能页的 VM 只在这里构造(两页共用)。记忆和个人技能的首次加载会读盘解密。 */
@Composable
internal fun rememberMemoryViewModel(runtime: MemoryRuntime): State<MemoryViewModel?> {
    val scope = rememberCoroutineScope()
    val app = LocalContext.current.applicationContext as MikaApp
    return produceState<MemoryViewModel?>(null, runtime) {
        value = withContext(Dispatchers.IO) {
            val bundled = GuideCatalog.loadBundled()
            MemoryViewModel(
                runtime.store(), runtime.settings(), runtime.skills(), scope, runtime.file().brokenNotice,
                wipe = { runtime.scope.launch(Dispatchers.IO) { runtime.wipeMemory() } },
                onForgotten = { id -> runtime.scope.launch(Dispatchers.IO) { runtime.stripMemory(setOf(id)) } },
                runnableScripts = bundled.runnableScripts(),
                appDrafts = runtime.appKnowledge(),
                builtinSkillNames = bundled.items.map { it.name }.toSet(),
                onSkillRetired = { app.teach.forget(it) },
                taskMemory = runtime.taskMemory(),
            )
        }
    }
}

/** 设置里的两页:记忆(Mika 知道你什么)、技能(Mika 会做什么)。同一个 VM,各看各的部分。 */
enum class MemoryPart { Memory, Skills }

/**
 * 记忆或技能页,外加从它们进的下一层:网站登录(记忆)、操作路线(技能)、从通知里认识的(记忆,即读取通知的「Mika 知道了什么」)。
 */
@Composable
fun MemoryDataScreen(
    vm: MemoryViewModel,
    webSites: WebSitesState,
    routes: List<LearnedRoute>?,
    onClearRoutes: () -> Unit,
    onBack: () -> Unit,
    part: MemoryPart = MemoryPart.Memory,
    importRequest: SkillImportRequest? = null,
    /** 收下导入的路线;第二个参数为真表示覆盖本机同一路线。 */
    onImportRoute: (LearnedRoute, Boolean) -> Unit = { _, _ -> },
    onDeleteRoute: (LearnedRoute) -> Unit = {},
    onRestoreRoute: (LearnedRoute) -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf(MemoryDataPage.Home) }
    val toHome = { page = MemoryDataPage.Home }
    if (page != MemoryDataPage.Home) BackHandler(onBack = toHome)
    when (page) {
        MemoryDataPage.Home -> when (part) {
            MemoryPart.Memory -> MemoryScreen(
                vm, onBack,
                webSitesCount = webSites.sites.size, onOpenWebSites = { page = MemoryDataPage.WebSites },
                onOpenLearned = { page = MemoryDataPage.Learned },
            )
            MemoryPart.Skills -> SkillsScreen(
                vm, onBack,
                routes = routes?.size, onOpenRoutes = { page = MemoryDataPage.Routes },
                importRequest = importRequest,
            )
        }
        MemoryDataPage.WebSites -> WebSitesScreen(webSites, onBack = toHome)
        MemoryDataPage.Routes -> RoutesScreen(
            routes, onClear = onClearRoutes, onBack = toHome, onImport = onImportRoute,
            onDelete = onDeleteRoute, onRestore = onRestoreRoute,
        )
        MemoryDataPage.Learned -> ProactiveLearnScreen(onBack = toHome)
    }
}

/**
 * 设置 › 数据与隐私 › 记忆:Mika 知道你什么。关于你、偏好、从通知里认识的、办过的任务、网站登录;记忆的四个开关;
 * 「清除记忆」只清这一页的东西(关于你、偏好、办过的任务),技能和做法不动。
 */
@Composable
fun MemoryScreen(
    vm: MemoryViewModel,
    onBack: () -> Unit,
    webSitesCount: Int? = null,
    onOpenWebSites: () -> Unit = {},
    onOpenLearned: () -> Unit = {},
) {
    BackHandler(onBack = onBack)
    val ui by vm.ui.collectAsState()
    var searching by rememberSaveable { mutableStateOf(false) }
    val proactive = (LocalContext.current.applicationContext as MikaApp).proactive
    val readingNotices by proactive.enabled.collectAsState()
    val topics by proactive.learnTopics.collectAsState()
    val contacts by proactive.learnContactsView.collectAsState()

    SubPage(
        stringResource(R.string.memory_memory), onBack,
        right = { BarIconButton(MikaIcons.Search, stringResource(R.string.search), { searching = !searching; if (!searching) vm.search("") }) },
    ) {
        ui.brokenNotice?.let {
            GroupCard { Text(stringResource(R.string.memory_unreadable), Modifier.padding(16.dp), style = MikaType.Caption, color = MikaTheme.colors.warn) }
        }
        if (searching || ui.query.isNotEmpty()) {
            SearchField(ui.query, vm::search, stringResource(R.string.search), Modifier.testTag("memory-search"))
        }
        MemoryEntries(vm, ui, MEMORY_KINDS) {
            // 读取通知学到的话题和联系人也是 Mika 知道你的事:开着读取通知、或已经学到过才出现
            if (readingNotices || topics.isNotEmpty() || contacts.contacts.isNotEmpty()) {
                GroupLabel(stringResource(R.string.memory_from_notices))
                GroupCard {
                    ListRow(
                        MikaIcons.Ripple, stringResource(R.string.memory_from_notices_row),
                        stringResource(R.string.proactive_known_sub, topics.size, contacts.contacts.size),
                        first = true, onClick = onOpenLearned, modifier = Modifier.testTag("memory-from-notices"),
                    ) { RowChevron() }
                }
            }
        }
        TaskMemoriesSection(vm)
        webSitesCount?.let {
            GroupLabel(stringResource(R.string.memory_your_accounts))
            GroupCard {
                ListRow(MikaIcons.Globe, stringResource(R.string.settings_web_logins), first = true, onClick = onOpenWebSites) {
                    RowValue(trPlural(R.plurals.settings_count_sites, it))
                    RowChevron()
                }
            }
        }
        GroupLabel(stringResource(R.string.memory_switches))
        GroupCard {
            SwitchRow(stringResource(R.string.memory_use), stringResource(R.string.memory_use_sub), ui.switches.useMemory, first = true) { on -> vm.setSwitches { it.copy(useMemory = on) } }
            SwitchRow(stringResource(R.string.memory_auto), stringResource(R.string.memory_auto_sub), ui.switches.autoRemember) { on -> vm.setSwitches { it.copy(autoRemember = on) } }
            SwitchRow(stringResource(R.string.memory_infer), stringResource(R.string.memory_infer_sub), ui.switches.inferMemories) { on -> vm.setSwitches { it.copy(inferMemories = on) } }
            SwitchRow(stringResource(R.string.memory_tasks), stringResource(R.string.memory_tasks_sub), ui.switches.rememberTasks) { on -> vm.setSwitches { it.copy(rememberTasks = on) } }
        }
        GroupCard(Modifier.padding(top = 12.dp)) {
            ListRow(MikaIcons.Close, stringResource(R.string.memory_clear), first = true, titleColor = MikaTheme.colors.bad, tone = TileTone.Bad, onClick = vm::requestClear)
        }
    }

    MemoryMessage(vm, ui.message)
    if (ui.clearStage > 0) {
        MikaDialog(
            onDismissRequest = vm::cancelClear,
            title = { Text(if (ui.clearStage == 1) stringResource(R.string.memory_clear_q) else stringResource(R.string.memory_clear_sure)) },
            text = { Text(if (ui.clearStage == 1) stringResource(R.string.memory_clear_body) else stringResource(R.string.memory_clear_final)) },
            confirmButton = { TextButton(vm::confirmClear, Modifier.testTag("confirm-clear")) { Text(if (ui.clearStage == 1) stringResource(R.string.chat_continue) else stringResource(R.string.memory_clear)) } },
            dismissButton = { TextButton(vm::cancelClear) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * 设置 › 能力 › 技能:Mika 会做什么。待确认(新学的做法、技能草稿、App 知识)放最上面,有才出现;
 * 然后是我的技能和获取技能、做法、记住的操作路线;开关只有「从做过的事里学」。
 */
@Composable
fun SkillsScreen(
    vm: MemoryViewModel,
    onBack: () -> Unit,
    routes: Int? = null,
    onOpenRoutes: () -> Unit = {},
    /** 系统分享来的技能文件:进来就打开导入页预览它。 */
    importRequest: SkillImportRequest? = null,
) {
    BackHandler(onBack = onBack)
    var market by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable(importRequest) { mutableStateOf(importRequest != null) }
    if (market) {
        SkillMarketScreen(vm, onBack = { market = false })
        return
    }
    if (importing) {
        SkillImportScreen(vm, onBack = { importing = false }, request = importRequest)
        return
    }
    val ui by vm.ui.collectAsState()
    SubPage(stringResource(R.string.memory_skills), onBack) {
        if (ui.pending.isNotEmpty()) {
            GroupLabel(stringResource(R.string.memory_pending_title))
            GroupCard {
                ui.pending.forEachIndexed { i, r ->
                    Column {
                        MemoryRow(r, first = i == 0, onClick = null)
                        RowActions {
                            MikaButton(stringResource(R.string.ok_yes), { vm.approve(r.id) }, size = ButtonSize.Small)
                            MikaButton(stringResource(R.string.no_thanks), { vm.reject(r.id) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
                        }
                    }
                }
            }
        }
        SkillsSection(vm, ui.skills, pending = true)
        SkillsSection(vm, ui.skills, pending = false, onMarket = { market = true }, onImport = { importing = true })
        MemoryEntries(vm, ui, PROCEDURE_KINDS, allowAdd = false, showEmpty = false)
        routes?.let {
            GroupLabel(stringResource(R.string.skills_routes_group))
            GroupCard {
                ListRow(MikaIcons.Route, stringResource(R.string.settings_routes), first = true, onClick = onOpenRoutes) {
                    RowValue(trPlural(R.plurals.settings_count_routes, it))
                    RowChevron()
                }
            }
        }
        GroupLabel(stringResource(R.string.memory_switches))
        GroupCard {
            SwitchRow(stringResource(R.string.memory_learn), stringResource(R.string.memory_learn_sub), ui.switches.learnSkills, first = true) { on -> vm.setSwitches { it.copy(learnSkills = on) } }
        }
    }
    MemoryMessage(vm, ui.message)
}

/** 跨会话任务摘要(任务结束自动记的):看得见、删得掉。没有就不占地方。 */
@Composable
private fun TaskMemoriesSection(vm: MemoryViewModel) {
    val tasks by vm.tasks.collectAsState()
    if (tasks.isEmpty()) return
    var acting by remember { mutableStateOf<TaskMemory?>(null) }
    GroupLabel(stringResource(R.string.memory_tasks_title))
    GroupCard {
        tasks.forEachIndexed { i, t ->
            val subtitle = listOfNotNull(
                // 和上面「你在 12 月 12 日说」一样写月日,后面跟钟点
                java.text.SimpleDateFormat(tr(R.string.date_pattern_md), com.wangzan101.mika.i18n.uiLocale()).format(java.util.Date(t.createdAt)) + " " + ClockFormat.clock(t.createdAt),
                t.conclusion.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            ListRow(null, t.goal, subtitle, first = i == 0, onClick = { acting = t })
        }
    }
    acting?.let { t ->
        ActionSheet(
            t.goal,
            listOf(SheetAction(stringResource(R.string.confirm_delete), destructive = true) { vm.deleteTask(t.id); acting = null }),
            onDismiss = { acting = null },
        )
    }
}

@Composable
internal fun MemoryEntries(
    vm: MemoryViewModel, ui: MemoryUi, kinds: List<Pair<MemoryKind, String>>, allowAdd: Boolean = true, showEmpty: Boolean = true,
    /** 分类各组之后、「手写一条」之前插进来的内容(记忆页的「从通知里认识的」)。 */
    beforeAdd: @Composable () -> Unit = {},
) {
    var editing by remember { mutableStateOf<Row?>(null) }
    var acting by remember { mutableStateOf<Row?>(null) }
    var adding by remember { mutableStateOf(false) }

    val shown = ui.rows.filter { r -> kinds.any { it.first == r.kind } }
    if (showEmpty && shown.isEmpty()) {
        GroupLabel("")
        EmptyNote(if (ui.query.isBlank()) stringResource(R.string.memory_empty) else stringResource(R.string.not_found))
    }
    kinds.forEach { (kind, label) ->
        val rows = shown.filter { it.kind == kind }
        if (rows.isNotEmpty()) {
            GroupLabel(label)
            GroupCard {
                rows.forEachIndexed { i, r ->
                    MemoryRow(r, first = i == 0, onClick = { acting = r })
                }
            }
        }
    }
    beforeAdd()
    if (allowAdd) {
        // 空组名会留一大段空白,这里只隔一张卡片的距离
        GroupCard(Modifier.padding(top = 8.dp)) {
            ListRow(MikaIcons.Plus, stringResource(R.string.memory_add), first = true, titleColor = MikaTheme.colors.ink, tone = TileTone.Accent, onClick = { adding = true })
        }
    }

    acting?.let { r ->
        ActionSheet(
            r.content,
            listOf(
                SheetAction(stringResource(R.string.edit_it)) { editing = r },
                SheetAction(if (r.pinned) stringResource(R.string.unpin) else stringResource(R.string.pin)) { vm.setPinned(r.id, !r.pinned) },
                SheetAction(stringResource(R.string.confirm_delete), destructive = true) { vm.delete(r.id) },
            ),
            onDismiss = { acting = null },
        )
    }
    editing?.let { r ->
        EditDialog(stringResource(R.string.edit_it), r.content, r.keywords, onDismiss = { editing = null }) { content, keywords, kind -> vm.save(r.id, kind, content, keywords) }
    }
    if (adding) {
        EditDialog(stringResource(R.string.memory_add), "", emptyList(), onDismiss = { adding = false }, kinds = kinds) { content, keywords, kind -> vm.save(null, kind, content, keywords) }
    }
}

@Composable
internal fun MemoryMessage(vm: MemoryViewModel, message: String?) {
    message?.let { m ->
        MikaNoticeDialog(m, onDismiss = vm::dismissMessage)
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, on: Boolean, first: Boolean = false, onChange: (Boolean) -> Unit) {
    ListRow(null, title, subtitle, first = first) { MikaSwitch(on, onChange) }
}

@Composable
private fun MemoryRow(r: Row, first: Boolean, onClick: (() -> Unit)?) {
    val subtitle = listOfNotNull(
        (if (r.pinned) stringResource(R.string.memory_pinned_prefix) else "") + r.source,
        r.replaces?.let { stringResource(R.string.memory_was, it) },
    ).joinToString("\n")
    androidx.compose.foundation.layout.Box(Modifier.testTag("memory-row")) {
        ListRow(null, r.content, subtitle, first = first, onClick = onClick)
    }
}

@Composable
internal fun Link(text: String, onClick: () -> Unit) {
    Text(text, Modifier.clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 2.dp), style = MikaType.Hint, fontWeight = FontWeight.Medium, color = MikaTheme.colors.ink)
}

/**
 * 新增/改一条记忆。[onSave] 存得进去返回 null(框关掉),存不进去返回原因:原因显示在框里,打的字和检索词都留着,改完再存。
 * 内容一超长就在输入框下面报字数,不用等到点保存才知道要删多少。
 */
@Composable
private fun EditDialog(
    title: String, content: String, keywords: List<String>, onDismiss: () -> Unit,
    /** 手写新增时可选的类别;只有一种或没给时不显示选择。 */
    kinds: List<Pair<MemoryKind, String>> = emptyList(), onSave: (String, List<String>, MemoryKind) -> String?,
) {
    var kind by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf(content) }
    var words by remember { mutableStateOf(keywords.joinToString(" ")) }
    var problem by remember { mutableStateOf<String?>(null) }
    val length = MemoryStore.storedLength(text)
    val overLength = length > MemoryStore.MAX_CONTENT
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            KeyboardDismissArea { Column {
                if (kinds.size > 1) SegmentedControl(kinds.map { it.second }, kind, { kind = it }, Modifier.padding(bottom = 8.dp), tags = kinds.map { "memory-kind-${it.first.name}" })
                MikaTextField(
                    text, { text = it; problem = null }, Modifier.fillMaxWidth().keepsKeyboard().testTag("memory-content"),
                    label = { Text(stringResource(R.string.memory_content)) },
                    isError = overLength,
                    supportingText = {
                        Text(stringResource(R.string.memory_length, length, MemoryStore.MAX_CONTENT), Modifier.testTag("memory-length"))
                    },
                )
                MikaTextField(words, { words = it; problem = null }, Modifier.fillMaxWidth().padding(top = 8.dp).keepsKeyboard().testTag("memory-keywords"), label = { Text(stringResource(R.string.memory_keywords)) })
                problem?.let { Text(it, Modifier.padding(top = 6.dp).testTag("memory-problem"), style = MikaType.Hint, color = MikaTheme.colors.bad) }
            } }
        },
        confirmButton = {
            TextButton({
                val reason = onSave(text, words.split(Regex("\\s+")).filter { it.isNotBlank() }, kinds.getOrNull(kind)?.first ?: MemoryKind.fact)
                problem = reason
                // 存进去了才关框;存不进去框留着,原因写在框里,打的字和检索词都不动
                if (reason == null) onDismiss()
            }, Modifier.testTag("memory-save")) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
