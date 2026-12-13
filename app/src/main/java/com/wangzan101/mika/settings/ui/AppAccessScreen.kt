package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import com.wangzan101.mika.ui.components.AppIcon
import com.wangzan101.mika.ui.theme.MikaSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.core.device.access.*
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.AppAccessStore
import com.wangzan101.mika.settings.appsNeedingClassification
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 分类名只在界面上出现,core 里不存中文;分类本身是 AI 判断的用途,不改变权限。 */
@Composable
private fun AppCategory.title(): String = stringResource(
    when (this) {
        AppCategory.Finance -> R.string.appaccess_category_finance
        AppCategory.Social -> R.string.appaccess_category_social
        AppCategory.Game -> R.string.appaccess_category_game
        AppCategory.Shopping -> R.string.appaccess_category_shopping
        AppCategory.Productivity -> R.string.appaccess_category_productivity
        AppCategory.Media -> R.string.appaccess_category_media
        AppCategory.Other -> R.string.appaccess_category_other
        AppCategory.Unknown -> R.string.appaccess_category_unknown
    },
)

/** 要显示给用户的失败:界面语言的一句话,后面可以带上原始说明方便排查。 */
private class Failure(val message: Int, val detail: String? = null)

internal data class AppAccessCategoryGroup(
    val category: AppCategory,
    val apps: List<Pair<String, String>>,
)

internal enum class AppAccessListMode { Loading, EmptySearch, EmptyApps, Content }

internal fun groupVisibleApps(
    apps: List<Pair<String, String>>,
    classifications: Map<String, AppClassification>,
    query: String,
): List<AppAccessCategoryGroup> {
    val needle = query.trim()
    val byCategory = apps.asSequence()
        .filter { (pkg, label) ->
            needle.isEmpty() || pkg.contains(needle, ignoreCase = true) || label.contains(needle, ignoreCase = true)
        }
        .groupBy { (pkg, _) -> classifications[pkg]?.category ?: AppCategory.Unknown }
    return AppCategory.entries.mapNotNull { category ->
        val rows = byCategory[category].orEmpty()
        if (rows.isEmpty()) null else AppAccessCategoryGroup(category, rows)
    }
}

internal fun resolveAppAccessListMode(
    loaded: Boolean,
    hasApps: Boolean,
    hasVisibleGroups: Boolean,
    query: String,
    hasFailure: Boolean,
): AppAccessListMode? = when {
    !loaded -> AppAccessListMode.Loading
    hasVisibleGroups -> AppAccessListMode.Content
    query.isNotBlank() -> AppAccessListMode.EmptySearch
    !hasApps && !hasFailure -> AppAccessListMode.EmptyApps
    else -> null
}

internal fun currentCategoryFor(state: AppAccessState, pkg: String): AppCategory =
    state.classifications[pkg]?.category ?: AppCategory.Unknown

// 推荐只含还在允许范围内的金融应用:已经禁用的不再重复出现。
internal fun recommendedApps(apps: List<Pair<String, String>>, state: AppAccessState): List<Pair<String, String>> =
    apps.filter { (pkg, _) -> state.classifications[pkg]?.category == AppCategory.Finance && pkg !in state.blocked }

internal fun shouldSaveCategoryChange(current: AppClassification?, selected: AppCategory): Boolean =
    current == null || current.category != selected || !current.manual

internal fun formatFailureMessage(base: String, detail: String?): String =
    detail?.takeIf { it.isNotBlank() }?.let { "$base — $it" } ?: base

/**
 * 分类时让模型用界面的语言写理由:同一个应用换语言后旧理由仍是旧语言,这没关系,下次分类会覆盖。
 * 中文按文字体系分,和资源目录(values-zh / values-b+zh+Hant)一致;没写文字体系时台湾、香港、澳门按繁体。
 * 其他语言不看地区(如 en-HK 仍是英文)。
 */
internal fun classifierLanguage(locale: java.util.Locale): String = when {
    locale.language == "zh" && (locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))) ->
        "Traditional Chinese"
    locale.language == "zh" -> "Simplified Chinese"
    else -> locale.getDisplayLanguage(java.util.Locale.ENGLISH)
}

@Composable
fun AppAccessScreen(
    onBack: () -> Unit,
    classifyApps: Boolean = true,
    store: AppAccessStore? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext as MikaApp
    val accessStore = store ?: app.appAccess
    val state by accessStore.state.collectAsState()
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    val language = classifierLanguage(LocalConfiguration.current.locales[0])
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Failure?>(null) }
    var confirmingClassify by remember { mutableStateOf(false) }
    var recommending by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }
    DisposableEffect(accessStore) { val protection = accessStore.protectUi(); onDispose { protection.close() } }

    val recommended = remember(apps, state.classifications, state.blocked) {
        recommendedApps(apps, state)
    }

    fun save(action: () -> Unit) {
        runCatching(action)
            .onSuccess { failure = null }
            .onFailure { failure = Failure(R.string.appaccess_error_save, it.message) }
    }
    suspend fun loadApps() {
        apps = withContext(Dispatchers.IO) { launchableApps(app.packageManager, app.packageName) }
    }
    suspend fun refresh(classifyNow: Boolean) {
        busy = true
        failure = null
        try {
            loadApps()
            if (!classifyNow || !classifyApps) return
            val latest = accessStore.current()
            if (!latest.available) return
            val pending = latest.appsNeedingClassification(apps)
            if (pending.isEmpty()) return
            val model = app.providers.modelFor(ModelRole.Light) ?: app.providers.modelFor(ModelRole.Main)
            if (model == null) {
                failure = Failure(R.string.appaccess_error_no_model)
                return
            }
            val classifier = AppClassifier(model, app.providers.modelFor(ModelRole.Main), language)
            for (batch in pending.chunked(30)) {
                val classified = withContext(Dispatchers.IO) { classifier.classify(batch) }
                if (classified.isNotEmpty()) save { accessStore.classifyAutomatically(classified) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = Failure(R.string.appaccess_error_refresh, e.message)
        } finally {
            busy = false
        }
    }
    // 打开页面只读取本机应用清单,不把任何内容发给模型。分类要用户点刷新并确认后才做。
    LaunchedEffect(Unit) {
        try {
            loadApps()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = Failure(R.string.appaccess_error_load, e.message)
        } finally {
            loaded = true
        }
    }

    PageScaffold(stringResource(R.string.appaccess_title), onBack, modifier = Modifier.imePadding()) {
        PageIntro(stringResource(R.string.appaccess_intro))
        failure?.let { f ->
            NoticeBanner(
                formatFailureMessage(stringResource(f.message), f.detail),
                Modifier.padding(bottom = 12.dp).testTag("appaccess-error"),
            )
        }
        if (!state.available) {
            StateCard(
                icon = MikaIcons.Exclaim,
                title = stringResource(R.string.appaccess_unavailable_title),
                subtitle = stringResource(R.string.appaccess_unavailable),
                tone = TileTone.Bad,
                modifier = Modifier.testTag("appaccess-unavailable"),
            )
            GroupCard {
                ListRow(
                    icon = MikaIcons.Refresh,
                    title = stringResource(R.string.appaccess_reset),
                    first = true,
                    titleColor = c.bad,
                    tone = TileTone.Bad,
                    onClick = { save { accessStore.reset() } },
                    modifier = Modifier.testTag("appaccess-reset"),
                )
            }
        } else {
            val refreshEnabled = loaded && !busy
            val canAllowAll = state.blocked.isNotEmpty() || state.shareAllowed.isNotEmpty()
            GroupCard {
                ListRow(
                    icon = MikaIcons.Refresh,
                    title = stringResource(if (busy) R.string.appaccess_refreshing else R.string.appaccess_refresh),
                    first = true,
                    titleColor = if (refreshEnabled) c.ink else c.ink3,
                    onClick = if (!refreshEnabled) null else ({
                        val pending = state.appsNeedingClassification(apps)
                        if (classifyApps && pending.isNotEmpty()) confirmingClassify = true
                        else scope.launch { refresh(false) }
                    }),
                    modifier = Modifier.testTag("appaccess-refresh"),
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = c.ink,
                            trackColor = c.hair,
                        )
                    }
                }
                ListRow(
                    icon = MikaIcons.Shield,
                    title = stringResource(R.string.appaccess_recommend),
                    onClick = { recommending = true },
                    modifier = Modifier.testTag("appaccess-recommend"),
                ) {
                    if (recommended.isNotEmpty()) {
                        RowValue(recommended.size.toString(), tone = ValueTone.Warn)
                    }
                    RowChevron()
                }
                ListRow(
                    icon = MikaIcons.Check,
                    title = stringResource(R.string.appaccess_allow_all),
                    titleColor = if (canAllowAll) c.ink else c.ink3,
                    onClick = if (canAllowAll) ({ save { accessStore.allowAll() } }) else null,
                    modifier = Modifier.testTag("appaccess-allow-all"),
                ) {
                    if (state.blocked.isNotEmpty()) {
                        RowValue("${stringResource(R.string.appaccess_blocked)} · ${state.blocked.size}")
                    }
                }
            }
            Box(Modifier.padding(bottom = 12.dp)) {
                SearchField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = stringResource(R.string.appaccess_search),
                    modifier = Modifier.testTag("appaccess-search"),
                    onClear = { search = "" },
                    clearTag = "appaccess-search-clear",
                )
            }
            val visibleGroups = remember(apps, state.classifications, search) {
                groupVisibleApps(apps, state.classifications, search)
            }
            when (
                resolveAppAccessListMode(
                    loaded = loaded,
                    hasApps = apps.isNotEmpty(),
                    hasVisibleGroups = visibleGroups.isNotEmpty(),
                    query = search,
                    hasFailure = failure != null,
                )
            ) {
                AppAccessListMode.Loading -> {
                    LoadingNote(
                        stringResource(R.string.appaccess_loading),
                        Modifier.testTag("appaccess-loading"),
                    )
                }
                AppAccessListMode.EmptySearch -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp)
                            .testTag("appaccess-empty-search"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.appaccess_empty_search),
                            style = MikaType.Body,
                            color = c.ink3,
                            textAlign = TextAlign.Center,
                        )
                        MikaButton(
                            text = stringResource(R.string.appaccess_clear_search),
                            onClick = { search = "" },
                            kind = ButtonKind.Tonal,
                            size = ButtonSize.Small,
                            modifier = Modifier.testTag("appaccess-empty-clear-search"),
                        )
                    }
                }
                AppAccessListMode.EmptyApps -> {
                    EmptyNote(
                        stringResource(R.string.appaccess_empty_apps),
                        Modifier.testTag("appaccess-empty-apps"),
                    )
                }
                AppAccessListMode.Content -> {
                    // 还没分过类时只有一组,叫「全部 App」
                    val onlyUnknown = visibleGroups.all { it.category == AppCategory.Unknown }
                    visibleGroups.forEach { group ->
                        val groupTitle = if (onlyUnknown) stringResource(R.string.appaccess_all_apps) else group.category.title()
                        GroupLabel("$groupTitle · ${group.apps.size}")
                        if (group.category == AppCategory.Game || group.category == AppCategory.Social) {
                            Text(
                                stringResource(R.string.appaccess_risk_note),
                                Modifier.padding(bottom = 8.dp),
                                style = MikaType.Hint,
                                color = c.ink3,
                            )
                        }
                        GroupCard {
                            group.apps.forEachIndexed { index, (pkg, label) ->
                                val blocked = pkg in state.blocked
                                val classification = state.classifications[pkg]
                                val detail = when {
                                    classification == null -> null
                                    classification.manual -> stringResource(R.string.appaccess_category_manual)
                                    else -> classification.reason.ifBlank { null }
                                }
                                // 像系统设置一样认 App:图标、名字,开关自己说明允不允许;包名不显示(搜索仍按包名找)
                                AppAccessRow(pkg, label, detail, first = index == 0, onClick = { editing = pkg }) {
                                    MikaSwitch(
                                        checked = !blocked,
                                        onCheckedChange = { allowed -> save { accessStore.setBlocked(pkg, !allowed) } },
                                        modifier = Modifier.testTag("appaccess-switch-$pkg"),
                                    )
                                }
                                if (pkg in state.shareAllowed) {
                                    RowActions {
                                        MikaButton(
                                            text = stringResource(R.string.appaccess_revoke_share, label),
                                            onClick = { save { accessStore.setShareAllowed(pkg, false) } },
                                            kind = ButtonKind.Tonal,
                                            size = ButtonSize.Small,
                                            maxLines = 2,
                                            modifier = Modifier.testTag("appaccess-revoke-share-$pkg"),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                null -> Unit
            }
        }
    }
    if (confirmingClassify) {
        MikaDialog(
            onDismissRequest = { confirmingClassify = false },
            title = { Text(stringResource(R.string.appaccess_send_title)) },
            text = { Text(stringResource(R.string.appaccess_send_body)) },
            confirmButton = {
                TextButton({
                    confirmingClassify = false
                    scope.launch { refresh(true) }
                }) { Text(stringResource(R.string.appaccess_send_confirm)) }
            },
            dismissButton = { TextButton({ confirmingClassify = false }) { Text(stringResource(R.string.appaccess_cancel)) } },
        )
    }
    if (recommending) {
        MikaDialog(
            onDismissRequest = { recommending = false },
            title = { Text(stringResource(R.string.appaccess_recommend_title)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.appaccess_recommend_body))
                    if (recommended.isEmpty()) {
                        Text(
                            stringResource(R.string.appaccess_recommend_empty),
                            Modifier.padding(top = 12.dp),
                            style = MikaType.Caption,
                            color = c.ink3,
                        )
                    }
                    recommended.forEach { (pkg, label) ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MikaType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(pkg, style = MikaType.Hint, color = c.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            MikaButton(
                                text = stringResource(R.string.appaccess_block),
                                onClick = { save { accessStore.blockPackages(setOf(pkg)) } },
                                kind = ButtonKind.Tonal,
                                size = ButtonSize.Small,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    { save { accessStore.blockPackages(recommended.map { it.first }.toSet()) }; recommending = false },
                    enabled = recommended.isNotEmpty(),
                ) { Text(stringResource(R.string.appaccess_block_all)) }
            },
            dismissButton = { TextButton({ recommending = false }) { Text(stringResource(R.string.appaccess_cancel)) } },
        )
    }
    editing?.let { pkg ->
        val currentCategory = currentCategoryFor(state, pkg)
        val appLabel = apps.firstOrNull { it.first == pkg }?.second
        MikaDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(R.string.appaccess_edit_category)) },
            text = {
                Column {
                    if (!appLabel.isNullOrBlank()) {
                        Text(
                            appLabel,
                            Modifier.padding(bottom = 8.dp),
                            style = MikaType.Caption,
                            color = c.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("appaccess-category-list"),
                    ) {
                        AppCategory.entries.forEachIndexed { index, category ->
                            RadioRow(
                                title = category.title(),
                                selected = category == currentCategory,
                                onClick = {
                                    if (shouldSaveCategoryChange(state.classifications[pkg], category)) {
                                        save { accessStore.classify(mapOf(pkg to AppClassification(category, "", manual = true))) }
                                    }
                                    editing = null
                                },
                                first = index == 0,
                                modifier = Modifier.testTag("appaccess-category-${category.name.lowercase()}"),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton({ editing = null }) { Text(stringResource(R.string.appaccess_cancel)) } },
        )
    }
}

/** 应用访问里的一个 App:左边是 App 自己的图标,名字下面写分类依据(有的话),右边是开关。 */
@Composable
private fun AppAccessRow(pkg: String, label: String, detail: String?, first: Boolean, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    val c = MikaTheme.colors
    val hairStart = with(LocalDensity.current) { 60.dp.toPx() }
    Row(
        Modifier.fillMaxWidth()
            .drawBehind { if (!first) drawLine(c.hair, Offset(hairStart, 0f), Offset(size.width, 0f), strokeWidth = 1f) }
            .clickable(onClick = onClick)
            .heightIn(min = MikaSize.RowMin)
            .padding(horizontal = 16.dp)
            .testTag("appaccess-row-$pkg"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(pkg)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(label, style = MikaType.Body, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MikaType.Caption, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        trailing()
    }
}
