package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.background
import com.wangzan101.mika.ui.components.LoadingNote
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.ui.components.EmptyNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.Hairline
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.LocalPlainList
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageIntro
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SearchField
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

internal enum class AppPaceListMode { Loading, Empty, Content }

internal data class AppPaceItem(
    val packageName: String,
    val label: String,
    val pace: OperatingPace,
)

internal fun resolveAppPaceListMode(overrides: Map<String, OperatingPace>?): AppPaceListMode = when {
    overrides == null -> AppPaceListMode.Loading
    overrides.isEmpty() -> AppPaceListMode.Empty
    else -> AppPaceListMode.Content
}

internal fun sortedAppPaceItems(
    overrides: Map<String, OperatingPace>,
    installed: List<Pair<String, String>>,
): List<AppPaceItem> {
    val labels = installed.toMap()
    return overrides.entries
        .map { (pkg, pace) ->
            val label = labels[pkg]?.takeIf { it.isNotBlank() } ?: pkg
            AppPaceItem(pkg, label, pace)
        }
        .sortedWith(
            compareBy<AppPaceItem>(
                { it.label.lowercase(Locale.ROOT) },
                { it.label },
                { it.packageName.lowercase(Locale.ROOT) },
                { it.packageName },
            ),
        )
}

internal fun filterAppPaceCandidates(
    installed: List<Pair<String, String>>,
    already: Set<String>,
    query: String,
): List<Pair<String, String>> {
    val needle = query.trim()
    return installed
        .filter { (pkg, label) ->
            pkg !in already && (needle.isEmpty() || pkg.contains(needle, ignoreCase = true) || label.contains(needle, ignoreCase = true))
        }
        .sortedWith(
            compareBy<Pair<String, String>>(
                { it.second.lowercase(Locale.ROOT) },
                { it.second },
                { it.first },
            ),
        )
}

/**
 * 串行合并落盘:在 IO 线程写回覆盖表,不阻塞主线程;连续快速改动时只保留最新一份,
 * 且页面立刻返回时不会把最后一次保存中途取消。
 */
internal class AppPaceSaver(
    private val persist: (Map<String, OperatingPace>) -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val pending = AtomicReference<Map<String, OperatingPace>?>(null)
    private val mutex = Mutex()

    fun enqueue(scope: CoroutineScope, next: Map<String, OperatingPace>) {
        pending.set(next)
        scope.launch(ioDispatcher + NonCancellable) {
            mutex.withLock {
                while (true) {
                    val snapshot = pending.getAndSet(null) ?: break
                    runCatching { persist(snapshot) }
                }
            }
        }
    }
}

/**
 * 设置 › 干活时 › 操作节奏 › 按应用设置:列表里每个 App 单独一档(快/标准/像人),可增可改可删;
 * 没列入的跟随全局档位。第一次打开时内置 careful App 已预置为「像人」(见 [FeatureFlags.appPaceOverrides])。
 */
@Composable
fun AppPaceScreen(
    global: OperatingPace,
    flags: FeatureFlags,
    onBack: () -> Unit,
    loadApps: (suspend () -> List<Pair<String, String>>)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    val saver = remember(flags) { AppPaceSaver(persist = flags::setAppPaceOverrides) }
    var overrides by remember { mutableStateOf<Map<String, OperatingPace>?>(null) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<String?>(null) }

    // 打开页面就并行读一次(没初始化过会把内置 careful App 预置进去);本机应用清单只本地用,不发给任何模型
    LaunchedEffect(flags) {
        val (loadedOverrides, loadedApps) = coroutineScope {
            val overridesDeferred = async(Dispatchers.IO) {
                try {
                    flags.appPaceOverrides()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyMap()
                }
            }
            val appsDeferred = async(Dispatchers.IO) {
                try {
                    if (loadApps != null) loadApps() else launchableApps(context.packageManager, context.packageName)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            overridesDeferred.await() to appsDeferred.await()
        }
        apps = loadedApps
        overrides = loadedOverrides
    }

    fun apply(next: Map<String, OperatingPace>) {
        overrides = next
        saver.enqueue(scope, next)
    }

    val items = remember(overrides, apps) {
        overrides?.let { sortedAppPaceItems(it, apps) }.orEmpty()
    }

    PageScaffold(stringResource(R.string.settings_pace_per_app), onBack) {
        PageIntro(stringResource(R.string.settings_pace_per_app_intro, paceName(global)))
        when (resolveAppPaceListMode(overrides)) {
            AppPaceListMode.Loading -> {
                GroupCard {
                    LoadingNote(
                        stringResource(R.string.appaccess_loading),
                        Modifier.testTag("app-pace-loading"),
                    )
                }
            }
            AppPaceListMode.Empty -> {
                GroupCard {
                    EmptyNote(
                        stringResource(R.string.settings_pace_per_app_empty),
                        Modifier.testTag("app-pace-empty"),
                    )
                    Hairline(start = 16.dp)
                    ListRow(
                        icon = MikaIcons.Plus,
                        title = stringResource(R.string.settings_pace_per_app_add),
                        first = true,
                        titleColor = c.ink,
                        tone = TileTone.Accent,
                        onClick = { adding = true },
                        modifier = Modifier.testTag("app-pace-add"),
                    )
                }
            }
            AppPaceListMode.Content -> {
                GroupLabel("${stringResource(R.string.settings_pace_per_app)} · ${items.size}")
                GroupCard {
                    items.forEachIndexed { i, item ->
                        ListRow(
                            icon = null,
                            title = item.label,
                            subtitle = item.packageName.takeIf { it != item.label },
                            first = i == 0,
                            titleMaxLines = 1,
                            onClick = { editing = item.packageName },
                            modifier = Modifier.testTag("app-pace-row-${item.packageName}"),
                        ) {
                            RowValue(paceName(item.pace))
                            RowChevron()
                        }
                    }
                }
                GroupCard {
                    ListRow(
                        icon = MikaIcons.Plus,
                        title = stringResource(R.string.settings_pace_per_app_add),
                        first = true,
                        titleColor = c.ink,
                        tone = TileTone.Accent,
                        onClick = { adding = true },
                        modifier = Modifier.testTag("app-pace-add"),
                    )
                }
            }
        }
    }

    if (adding) AppPacePickerDialog(
        installed = apps,
        already = overrides.orEmpty().keys,
        onDismiss = { adding = false },
        onPick = { pkg ->
            adding = false
            editing = pkg
        },
    )

    editing?.let { pkg ->
        val current = overrides.orEmpty()[pkg]
        val label = apps.firstOrNull { it.first == pkg }?.second?.takeIf { it.isNotBlank() } ?: pkg
        AppPaceEditDialog(
            pkg = pkg,
            label = label,
            current = current,
            onSelect = { pace ->
                if (pace != current) apply(overrides.orEmpty() + (pkg to pace))
                editing = null
            },
            onRemove = {
                apply(overrides.orEmpty() - pkg)
                editing = null
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun AppPaceEditDialog(
    pkg: String,
    label: String,
    current: OperatingPace?,
    onSelect: (OperatingPace) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MikaTheme.colors
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pkg != label) {
                    Text(
                        pkg,
                        style = MikaType.Caption,
                        color = c.ink3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(Modifier.fillMaxWidth().clip(MikaShapes.Button).background(c.fill)) {
                    OperatingPace.entries.forEachIndexed { index, pace ->
                        RadioRow(
                            title = paceName(pace),
                            selected = pace == current,
                            onClick = { onSelect(pace) },
                            first = index == 0,
                            modifier = Modifier.testTag("app-pace-option-${pace.name.lowercase(Locale.ROOT)}"),
                        )
                    }
                }
                if (current != null) {
                    Column(Modifier.fillMaxWidth().clip(MikaShapes.Button).background(c.fill)) {
                        ListRow(
                            icon = null,
                            title = stringResource(R.string.settings_pace_per_app_remove),
                            first = true,
                            titleColor = c.bad,
                            onClick = onRemove,
                            modifier = Modifier.testTag("app-pace-remove"),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("app-pace-edit-cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** 添加 App:本机装了的 App 里搜一个(包名或名字),已设置过的不再出现。 */
@Composable
private fun AppPacePickerDialog(
    installed: List<Pair<String, String>>,
    already: Set<String>,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    val c = MikaTheme.colors
    var search by rememberSaveable { mutableStateOf("") }
    val candidates = remember(installed, already, search) {
        filterAppPaceCandidates(installed, already, search)
    }
    val pickLabel = stringResource(R.string.settings_pace_per_app_pick)
    MikaDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text(stringResource(R.string.settings_pace_per_app_add)) },
        text = {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val listMaxHeight = if (constraints.hasBoundedHeight) {
                    (maxHeight * 0.52f).coerceIn(140.dp, 360.dp)
                } else {
                    320.dp
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 列表在 MikaDialog 的 surface 上,需要回退到 fill 才看得出搜索框轮廓
                    CompositionLocalProvider(LocalPlainList provides false) {
                        SearchField(
                            value = search,
                            onValueChange = { search = it },
                            placeholder = stringResource(R.string.settings_pace_per_app_search),
                            modifier = Modifier.testTag("app-pace-search"),
                            onClear = { search = "" },
                            clearTag = "app-pace-search-clear",
                        )
                    }
                    if (candidates.isEmpty()) {
                        EmptyNote(
                            stringResource(R.string.settings_pace_per_app_none),
                            Modifier.testTag("app-pace-picker-empty"),
                        )
                    } else {
                        LazyColumn(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = listMaxHeight)
                                .clip(MikaShapes.Button)
                                .background(c.fill)
                                .testTag("app-pace-picker-list"),
                        ) {
                            itemsIndexed(candidates, key = { _, item -> item.first }) { index, (pkg, label) ->
                                if (index > 0) Hairline(start = 14.dp)
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(role = Role.Button, onClickLabel = pickLabel) { onPick(pkg) }
                                        .testTag("app-pace-pick-$pkg")
                                        .heightIn(min = 52.dp)
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            label,
                                            style = MikaType.Body,
                                            color = c.ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (pkg != label) {
                                            Text(
                                                pkg,
                                                style = MikaType.Caption,
                                                color = c.ink3,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Icon(
                                        MikaIcons.Plus,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = c.accent,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("app-pace-picker-cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun paceName(p: OperatingPace): String = stringResource(
    when (p) {
        OperatingPace.FAST -> R.string.settings_pace_fast
        OperatingPace.STANDARD -> R.string.settings_pace_standard
        OperatingPace.HUMAN -> R.string.settings_pace_human
    },
)
