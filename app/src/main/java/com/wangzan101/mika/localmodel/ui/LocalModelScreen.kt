package com.wangzan101.mika.localmodel.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.local.DeviceSuitability
import com.wangzan101.mika.core.model.local.LocalModelEntry
import com.wangzan101.mika.core.model.local.LocalModelRole
import com.wangzan101.mika.diag.MikaLog
import com.wangzan101.mika.localmodel.IncompleteModelDownload
import com.wangzan101.mika.localmodel.LocalDownloadState
import com.wangzan101.mika.localmodel.LocalModelInstaller
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.Hairline
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Gallery-style Local Model Manager screen for on-device STT and LiteRT-LM models,
 * manual file import, and incomplete download cleanup.
 */
@Composable
fun LocalModelScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { LocalModelStore.get(context) }
    val installer = remember(context) { LocalModelInstaller.shared(context) }
    val catalog = remember(context) { LocalModelStore.loadCatalog(context) }
    val installed by store.installed.collectAsState()
    val folderDisplay by store.folderDisplay.collectAsState()
    val downloads by installer.states.collectAsState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var leftoversVersion by remember { mutableIntStateOf(0) }

    val catalogById = remember(catalog) { catalog.associateBy { it.id } }
    val leftovers = remember(store, downloads, installed, leftoversVersion) {
        store.incompleteDownloads()
    }
    val totalLeftoverBytes = remember(leftovers) { leftovers.sumOf { it.bytes } }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val hasActiveDownload = downloads.values.any {
                it.status == LocalDownloadState.Status.Downloading ||
                    it.status == LocalDownloadState.Status.Verifying
            }
            if (hasActiveDownload) {
                Toast.makeText(
                    context,
                    "Pause or wait for active downloads before changing the folder.",
                    Toast.LENGTH_SHORT,
                ).show()
                return@rememberLauncherForActivityResult
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                Toast.makeText(
                    context,
                    CUSTOM_FOLDER_ANDROID_11_MESSAGE,
                    Toast.LENGTH_LONG,
                ).show()
                return@rememberLauncherForActivityResult
            }
            val resolvedPath = resolvePrimaryTreePath(uri)
            val hasAllFilesAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                Environment.isExternalStorageManager()
            val writable = resolvedPath != null && hasAllFilesAccess && runCatching {
                val dir = File(resolvedPath)
                (dir.isDirectory || dir.mkdirs()) && dir.canWrite()
            }.getOrDefault(false)
            when {
                resolvedPath == null -> Toast.makeText(
                    context,
                    "Please choose a folder on internal shared storage.",
                    Toast.LENGTH_SHORT,
                ).show()
                !writable -> Toast.makeText(
                    context,
                    "All files access is needed before Mika can write to that folder.",
                    Toast.LENGTH_LONG,
                ).show()
                else -> {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    }
                    store.setFolderUri(uri.toString(), resolvedPath)
                    leftoversVersion++
                }
            }
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val rawName = queryDisplayName(context, uri) ?: "imported.litertlm"
                    val safeName = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
                    val baseId = safeName
                        .substringBeforeLast('.')
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .trim('.')
                        .takeIf { it.isNotBlank() && !it.contains("..") }
                        ?: "custom-model"
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        store.importModelStream(baseId, safeName, input)
                    } ?: throw IllegalStateException("Could not open selected file")
                }
            }
            importing = false
            leftoversVersion++
            result.onFailure { err ->
                MikaLog.w("LocalModelScreen", "Model import failed: ${err.message}")
                Toast.makeText(context, err.message ?: "Import failed", Toast.LENGTH_SHORT).show()
            }.onSuccess { imported ->
                Toast.makeText(context, imported.name, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val sttModels = remember(catalog) { catalog.filter { it.role == LocalModelRole.Stt } }
    val llmModels = remember(catalog) { catalog.filter { it.role == LocalModelRole.Llm } }
    val c = MikaTheme.colors

    PageScaffold(stringResource(R.string.local_models_title), onBack) {
        GroupCard {
            ListRow(
                icon = MikaIcons.Data,
                title = stringResource(R.string.local_models_folder_title),
                subtitle = folderDisplay,
                first = true,
                onClick = {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        Toast.makeText(
                            context,
                            CUSTOM_FOLDER_ANDROID_11_MESSAGE,
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        folderPicker.launch(null)
                    }
                },
            ) {
                RowValue(stringResource(R.string.local_models_folder_pick))
            }
            ListRow(
                icon = MikaIcons.Cube,
                title = stringResource(R.string.local_models_import),
                subtitle = LocalModelStore.SUPPORTED_EXTENSIONS.joinToString(", "),
                onClick = if (!importing) {
                    { importPicker.launch(arrayOf("*/*")) }
                } else {
                    null
                },
            )
        }

        if (leftovers.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel("Incomplete downloads / leftovers")
            GroupCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Total leftovers: ${formatBytesMb(totalLeftoverBytes)}",
                            style = MikaType.Body,
                            color = c.ink,
                        )
                        Text(
                            "${leftovers.size} incomplete item(s)",
                            style = MikaType.Caption,
                            color = c.ink3,
                        )
                    }
                    MikaButton(
                        text = "Clean all",
                        onClick = {
                            runCatching {
                                store.clearAllIncomplete()
                                leftovers.forEach { installer.cancel(it.id) }
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Cleanup failed", Toast.LENGTH_SHORT).show()
                            }
                            leftoversVersion++
                        },
                        kind = ButtonKind.Tonal,
                        size = ButtonSize.Small,
                    )
                }
                leftovers.forEach { item ->
                    Hairline(start = 16.dp)
                    LeftoverRow(
                        item = item,
                        displayName = catalogById[item.id]?.name ?: item.id,
                        canResume = catalogById[item.id] != null && (item.hasPartFile || item.hasExtractingDir),
                        onResume = {
                            catalogById[item.id]?.let { installer.resume(it) }
                        },
                        onDelete = {
                            runCatching {
                                store.clearIncomplete(item.id)
                                installer.cancel(item.id)
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Delete failed", Toast.LENGTH_SHORT).show()
                            }
                            leftoversVersion++
                        },
                    )
                }
            }
        }

        if (sttModels.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel(stringResource(R.string.local_models_stt_group))
            GroupCard {
                sttModels.forEachIndexed { index, entry ->
                    LocalModelRow(
                        entry = entry,
                        installed = entry.id in installed,
                        downloadState = downloads[entry.id],
                        first = index == 0,
                        onDownload = { installer.download(entry) },
                        onPause = { installer.pause(entry.id) },
                        onResume = { installer.resume(entry) },
                        onDelete = {
                            runCatching {
                                store.deleteModel(entry.id)
                                installer.cancel(entry.id)
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Delete failed", Toast.LENGTH_SHORT).show()
                            }
                            leftoversVersion++
                        },
                    )
                }
            }
        }

        if (llmModels.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel(stringResource(R.string.local_models_llm_group))
            GroupCard {
                llmModels.forEachIndexed { index, entry ->
                    LocalModelRow(
                        entry = entry,
                        installed = entry.id in installed,
                        downloadState = downloads[entry.id],
                        first = index == 0,
                        onDownload = { installer.download(entry) },
                        onPause = { installer.pause(entry.id) },
                        onResume = { installer.resume(entry) },
                        onDelete = {
                            runCatching {
                                store.deleteModel(entry.id)
                                installer.cancel(entry.id)
                            }.onFailure { err ->
                                Toast.makeText(context, err.message ?: "Delete failed", Toast.LENGTH_SHORT).show()
                            }
                            leftoversVersion++
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LeftoverRow(
    item: IncompleteModelDownload,
    displayName: String,
    canResume: Boolean,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MikaTheme.colors
    val tags = buildList {
        if (item.hasPartFile) add(".part")
        if (item.hasTempFile) add(".tmp")
        if (item.hasExtractingDir) add(".extracting")
    }.joinToString(" · ")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(displayName, style = MikaType.Body, color = c.ink, modifier = Modifier.weight(1f))
            StatusPill(formatBytesMb(item.bytes), PillTone.Warn)
        }
        if (tags.isNotEmpty()) {
            Text(tags, style = MikaType.Caption, color = c.ink3)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (canResume) {
                MikaButton(
                    text = stringResource(R.string.local_models_resume),
                    onClick = onResume,
                    kind = ButtonKind.Primary,
                    size = ButtonSize.Small,
                )
            }
            MikaButton(
                text = stringResource(R.string.local_models_delete),
                onClick = onDelete,
                kind = ButtonKind.Tonal,
                size = ButtonSize.Small,
            )
        }
    }
}

@Composable
private fun LocalModelRow(
    entry: LocalModelEntry,
    installed: Boolean,
    downloadState: LocalDownloadState?,
    first: Boolean,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = MikaTheme.colors
    val suitabilityLabel = when (entry.suitability) {
        DeviceSuitability.WeakPhoneFriendly -> stringResource(R.string.local_models_weak_phone)
        DeviceSuitability.MidRange -> stringResource(R.string.local_models_mid_range)
        DeviceSuitability.Flagship -> stringResource(R.string.local_models_flagship)
    }
    val suitabilityTone = when (entry.suitability) {
        DeviceSuitability.WeakPhoneFriendly -> PillTone.Ok
        DeviceSuitability.MidRange -> PillTone.Neutral
        DeviceSuitability.Flagship -> PillTone.Warn
    }
    val ramText = String.format(Locale.US, "%.1f GB RAM", entry.ramGb)
    val metaLine = "${entry.sizeMb} MB · $ramText · ${entry.languages.joinToString(", ")}"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = if (first) 12.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(entry.name, style = MikaType.Body, color = c.ink, modifier = Modifier.weight(1f))
            StatusPill(suitabilityLabel, suitabilityTone)
        }
        Text(entry.summary, style = MikaType.Caption, color = c.ink2)
        Text(metaLine, style = MikaType.Caption, color = c.ink3)

        val status = downloadState?.status ?: LocalDownloadState.Status.Idle
        if (status == LocalDownloadState.Status.Downloading || status == LocalDownloadState.Status.Verifying) {
            LinearProgressIndicator(
                progress = { downloadState?.progressFraction ?: 0f },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (status == LocalDownloadState.Status.Failed && !downloadState?.error.isNullOrBlank()) {
            Text(downloadState.error.orEmpty(), style = MikaType.Caption, color = c.bad)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                installed -> {
                    StatusPill(stringResource(R.string.local_models_installed), PillTone.Ok)
                    MikaButton(
                        text = stringResource(R.string.local_models_delete),
                        onClick = onDelete,
                        kind = ButtonKind.Tonal,
                        size = ButtonSize.Small,
                    )
                }
                status == LocalDownloadState.Status.Downloading -> {
                    MikaButton(
                        text = stringResource(R.string.local_models_pause),
                        onClick = onPause,
                        kind = ButtonKind.Tonal,
                        size = ButtonSize.Small,
                    )
                }
                status == LocalDownloadState.Status.Paused -> {
                    MikaButton(
                        text = stringResource(R.string.local_models_resume),
                        onClick = onResume,
                        kind = ButtonKind.Primary,
                        size = ButtonSize.Small,
                    )
                }
                status == LocalDownloadState.Status.Verifying -> {
                    Text(stringResource(R.string.local_models_verifying), style = MikaType.Caption, color = c.ink2)
                }
                else -> {
                    MikaButton(
                        text = stringResource(R.string.local_models_download),
                        onClick = onDownload,
                        kind = ButtonKind.Tonal,
                        size = ButtonSize.Small,
                    )
                }
            }
        }
    }
}

private const val CUSTOM_FOLDER_ANDROID_11_MESSAGE =
    "Custom shared folders require Android 11 or newer with all files access. Mika will keep using the default app folder."

private fun formatBytesMb(bytes: Long): String =
    when {
        bytes <= 0L -> "0.0 MB"
        bytes < 102_400L -> "< 0.1 MB"
        else -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
    }

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()

private fun resolvePrimaryTreePath(uri: Uri): String? = runCatching {
    if (uri.authority != "com.android.externalstorage.documents") return@runCatching null
    val docId = DocumentsContract.getTreeDocumentId(uri)
    val parts = docId.split(':', limit = 2)
    if (parts.isEmpty() || !parts[0].equals("primary", ignoreCase = true)) return@runCatching null
    val base = Environment.getExternalStorageDirectory()
    val baseCanonical = base.canonicalPath
    val rel = parts.getOrNull(1)?.trim('/')?.takeIf { it.isNotEmpty() }
    if (rel != null && rel.split('/').any { it == ".." }) return@runCatching null
    val resolved = if (rel == null) base else File(base, rel)
    val resolvedCanonical = resolved.canonicalPath
    val underBase = resolvedCanonical == baseCanonical ||
        resolvedCanonical.startsWith(baseCanonical + File.separator)
    if (underBase) resolvedCanonical else null
}.getOrNull()
