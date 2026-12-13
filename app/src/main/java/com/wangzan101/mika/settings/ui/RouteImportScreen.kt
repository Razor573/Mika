package com.wangzan101.mika.settings.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.assembly.knownTools
import com.wangzan101.mika.core.learn.replay.Route
import com.wangzan101.mika.core.learn.replay.RouteImport
import com.wangzan101.mika.core.learn.replay.RouteImportException
import com.wangzan101.mika.core.learn.replay.RouteShare
import com.wangzan101.mika.core.learn.replay.RouteStep
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.ToolLabels
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.KeyboardDismissArea
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.RowActions
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.components.keepsKeyboard
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 「导入路线」页:粘贴分享来的文字或选文件 → 预览(名字、什么时候用、涉及的 App、每一步)→ 收下。
 * 本机已有同一路线(同一模板)时问一次:覆盖它,还是另存为副本。[onSave] 的第二个参数为真表示覆盖。
 */
@Composable
internal fun RouteImportScreen(existing: List<Route>, onSave: (Route, Boolean) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tools = remember { knownTools() }
    var input by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var share by remember { mutableStateOf<RouteShare?>(null) }
    var duplicate by remember { mutableStateOf<Route?>(null) }

    fun read(text: String) {
        error = null
        try {
            share = RouteImport.parse(text, tools)
        } catch (e: RouteImportException) {
            error = errorText(e)
        }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { readText(context, uri) }.getOrNull() }
            if (text == null) error = tr(R.string.routes_import_read_failed) else { input = text; read(text) }
        }
    }

    val s = share
    val back: () -> Unit = { if (s != null) share = null else onBack() }
    BackHandler(onBack = back)

    fun save(local: Route, replace: Boolean) {
        onSave(local, replace)
        Toast.makeText(context, tr(R.string.routes_imported, RouteImport.displayName(local)), Toast.LENGTH_SHORT).show()
        onBack()
    }

    SubPage(s?.title ?: stringResource(R.string.routes_import), back) {
        if (s != null) {
            RoutePreview(context, s, ToolLabels(tools))
            RowActions(Modifier.padding(top = 12.dp)) {
                MikaButton(stringResource(R.string.routes_import_add), {
                    val local = RouteImport.toLocal(s, UUID.randomUUID().toString(), System.currentTimeMillis())
                    val match = RouteImport.duplicates(local, existing).firstOrNull()
                    if (match == null) save(local, replace = false) else duplicate = match
                }, size = ButtonSize.Small, modifier = Modifier.testTag("route-import-add"))
                MikaButton(stringResource(R.string.cancel), back, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            }
        } else {
            KeyboardDismissArea {
                Column {
                    Text(stringResource(R.string.routes_import_hint), Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        style = MikaType.Hint, color = MikaTheme.colors.ink3)
                    MikaTextField(input, { input = it; error = null },
                        Modifier.fillMaxWidth().heightIn(min = 160.dp).keepsKeyboard().testTag("route-import-input"))
                }
            }
            RowActions(Modifier.padding(top = 12.dp)) {
                MikaButton(stringResource(R.string.routes_import_read), { read(input) }, enabled = input.isNotBlank(), size = ButtonSize.Small)
                MikaButton(stringResource(R.string.routes_import_paste), {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (text.isBlank()) error = tr(R.string.routes_import_clipboard_empty) else { input = text; read(text) }
                }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
                MikaButton(stringResource(R.string.routes_import_pick_file), { pickFile.launch(arrayOf("*/*")) },
                    kind = ButtonKind.Tonal, size = ButtonSize.Small)
            }
            error?.let { Text(it, Modifier.padding(horizontal = 4.dp, vertical = 8.dp).testTag("route-import-error"), style = MikaType.Hint, color = MikaTheme.colors.bad) }
        }
    }

    val dup = duplicate
    if (dup != null && s != null) {
        MikaDialog(
            onDismissRequest = { duplicate = null },
            title = { Text(stringResource(R.string.routes_import_duplicate_title)) },
            text = { Text(stringResource(R.string.routes_import_duplicate_body, RouteImport.displayName(dup))) },
            confirmButton = {
                TextButton({
                    duplicate = null
                    save(RouteImport.toLocal(s, dup.id, System.currentTimeMillis()), replace = true)
                }) { Text(stringResource(R.string.routes_import_overwrite)) }
            },
            dismissButton = {
                TextButton({
                    duplicate = null
                    val name = RouteImport.copyName(s.title, existing.map(RouteImport::displayName))
                    save(RouteImport.toLocal(s, UUID.randomUUID().toString(), System.currentTimeMillis(), title = name), replace = false)
                }) { Text(stringResource(R.string.routes_import_save_copy)) }
            },
        )
    }
}

/** 预览:名字、什么时候用、涉及的 App、每一步做什么。 */
@Composable
private fun RoutePreview(context: Context, s: RouteShare, labels: ToolLabels) {
    val r = s.route
    GroupCard {
        if (s.summary.isNotBlank()) Text(s.summary, Modifier.padding(16.dp), style = MikaType.Caption, color = MikaTheme.colors.ink2)
        ListRow(null, stringResource(R.string.routes_import_phrase), RouteImport.displayName(r.copy(title = null)), first = s.summary.isBlank())
        ListRow(null, stringResource(R.string.routes_import_apps),
            r.packages.joinToString("\n") { pkg -> appName(context, pkg).let { if (it == pkg) pkg else "$it ($pkg)" } }.ifEmpty { "—" })
        ListRow(null, stringResource(R.string.routes_step_count, r.steps.size),
            r.steps.withIndex().joinToString("\n") { (i, st) -> "${i + 1}. ${stepText(st, labels)}" })
    }
    Text(stringResource(R.string.routes_import_privacy), Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
        style = MikaType.Hint, color = MikaTheme.colors.ink3)
}

/** 一步的说法:工具在界面上的名字,点的是哪个控件(记下了名字的话)。 */
private fun stepText(st: RouteStep, labels: ToolLabels): String {
    val label = labels.label(st.tool)
    val target = st.target?.name?.takeIf { it.isNotBlank() } ?: return label
    return tr(R.string.routes_step_target, label, target)
}

private fun errorText(e: RouteImportException): String = when (e.kind) {
    RouteImportException.Kind.NotRoute -> tr(R.string.routes_import_not_route)
    RouteImportException.Kind.Unsupported -> tr(R.string.routes_import_unsupported)
    RouteImportException.Kind.Invalid -> tr(R.string.routes_import_invalid, e.problems.joinToString("\n"))
}

private fun readText(context: Context, uri: Uri): String =
    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("cannot read")
