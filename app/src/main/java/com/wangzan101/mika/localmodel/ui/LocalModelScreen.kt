package com.wangzan101.mika.localmodel.ui

import android.content.Intent
import android.net.Uri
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
import com.wangzan101.mika.localmodel.LocalDownloadState
import com.wangzan101.mika.localmodel.LocalModelInstaller
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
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
 * Gallery-style Local Model Manager screen for on-device STT and Gemma Light models.
 */
@Composable
fun LocalModelScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { LocalModelStore.get(context) }
    val installer = remember(store) { LocalModelInstaller(store) }
    val catalog = remember(context) { LocalModelStore.loadCatalog(context) }
    val installed by store.installed.collectAsState()
    val folderDisplay by store.folderDisplay.collectAsState()
    val downloads by installer.states.collectAsState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            store.setFolderUri(uri.toString(), uri.lastPathSegment)
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val fileName = queryDisplayName(context, uri) ?: "imported.litertlm"
                    val tempFile = File(context.cacheDir, fileName)
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IllegalStateException("Could not open selected file")
                    try {
                        val baseId = fileName.substringBeforeLast('.').ifBlank { "custom-model" }
                        store.importModel(baseId, tempFile)
                    } finally {
                        tempFile.delete()
                    }
                }
            }
            importing = false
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

    PageScaffold(stringResource(R.string.local_models_title), onBack) {
        GroupCard {
            ListRow(
                icon = MikaIcons.Data,
                title = stringResource(R.string.local_models_folder_title),
                subtitle = folderDisplay,
                first = true,
                onClick = { folderPicker.launch(null) },
            ) {
                RowValue(stringResource(R.string.local_models_folder_pick))
            }
            ListRow(
                icon = MikaIcons.Cube,
                title = stringResource(R.string.local_models_import),
                subtitle = LocalModelStore.SUPPORTED_EXTENSIONS.joinToString(", "),
                onClick = {
                    if (!importing) importPicker.launch(arrayOf("*/*"))
                },
            )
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
                            installer.cancel(entry.id)
                            store.deleteModel(entry.id)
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
                            installer.cancel(entry.id)
                            store.deleteModel(entry.id)
                        },
                    )
                }
            }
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

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull()
