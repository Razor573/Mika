package com.wangzan101.mika.voice.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.dictation.DictationLanguage
import com.wangzan101.mika.core.dictation.DictationLanguages
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.Hairline
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.MikaTextField
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType
import com.wangzan101.mika.voice.dictation.DictationSettings
import java.util.Locale

@Composable
internal fun rememberDictationEnabled(): Boolean {
    val context = LocalContext.current
    val settings = remember(context) { DictationSettings.get(context) }
    return settings.state.collectAsState().value.enabled
}

@Composable
internal fun DictationSettingsSection(
    installedFamilies: Set<String>,
    autoSelected: Boolean,
    selectAuto: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val settings = remember(context) { DictationSettings.get(context) }
    val cfg by settings.state.collectAsState()
    var showLanguagePicker by remember { mutableStateOf(false) }

    val selectedLabel = remember(cfg.selectedLanguages) {
        if (cfg.selectedLanguages.isEmpty()) null
        else cfg.selectedLanguages.joinToString(", ") { it.uppercase(Locale.ROOT) }
    }
    val missingOffline = remember(cfg.selectedLanguages, installedFamilies) {
        DictationLanguages.languagesMissingOfflineModel(cfg.selectedLanguages, installedFamilies)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        GroupLabel(tr(R.string.dictation_section_title))
        val active = autoSelected && cfg.enabled
        val change: (Boolean) -> Unit = { enable ->
            settings.enabled = enable
            if (enable && !autoSelected) selectAuto()
        }
        GroupCard {
            ListRow(
                icon = MikaIcons.Spark,
                title = tr(R.string.dictation_cloud),
                subtitle = tr(R.string.dictation_cloud_note),
                first = true,
                onClick = { change(!active) },
                modifier = Modifier.testTag("dictation-cloud-row"),
            ) { MikaSwitch(checked = active, onCheckedChange = change) }
            ListRow(
                icon = MikaIcons.Globe,
                title = tr(R.string.dictation_languages_title),
                subtitle = (if (cfg.autoDetectLanguage) tr(R.string.dictation_auto_detect_on) else tr(R.string.dictation_auto_detect_off)) +
                    " · " + (selectedLabel ?: tr(R.string.dictation_none_selected)),
                onClick = { showLanguagePicker = true },
                modifier = Modifier.testTag("dictation-languages-row"),
            ) {
                RowValue(cfg.selectedLanguages.size.toString())
                RowChevron()
            }
            ListRow(
                icon = MikaIcons.Spark,
                title = tr(R.string.dictation_auto_detect_title),
                subtitle = tr(R.string.dictation_auto_detect_subtitle),
                onClick = { settings.autoDetectLanguage = !cfg.autoDetectLanguage },
                modifier = Modifier.testTag("dictation-auto-detect-row"),
            ) {
                MikaSwitch(
                    checked = cfg.autoDetectLanguage,
                    onCheckedChange = { settings.autoDetectLanguage = it },
                )
            }
        }
        if (missingOffline.isNotEmpty()) {
            FooterNote(
                text = tr(
                    R.string.dictation_missing_offline_hint,
                    missingOffline.joinToString(", ") { it.code.uppercase(Locale.ROOT) },
                ),
                color = MikaTheme.colors.warn,
            )
        }
    }

    if (showLanguagePicker) {
        DictationLanguagePickerDialog(
            initialAutoDetect = cfg.autoDetectLanguage,
            initialSelected = cfg.selectedLanguages,
            installedFamilies = installedFamilies,
            onDismiss = { showLanguagePicker = false },
            onSave = { autoDetect, selectedCodes ->
                settings.autoDetectLanguage = autoDetect
                settings.setSelectedLanguages(selectedCodes)
                showLanguagePicker = false
            },
        )
    }
}

@Composable
internal fun DictationLanguagePickerDialog(
    initialAutoDetect: Boolean,
    initialSelected: List<String>,
    installedFamilies: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Boolean, List<String>) -> Unit,
) {
    val c = MikaTheme.colors
    var search by remember { mutableStateOf("") }
    var autoDetect by remember { mutableStateOf(initialAutoDetect) }
    var selected by remember { mutableStateOf(initialSelected.toSet()) }
    val filtered = remember(search) {
        val q = search.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) DictationLanguages.ALL
        else DictationLanguages.ALL.filter { lang ->
            lang.code.contains(q, ignoreCase = true) ||
                lang.englishName.contains(q, ignoreCase = true) ||
                lang.nativeName.contains(q, ignoreCase = true)
        }
    }

    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dictation_languages_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(stringResource(R.string.dictation_auto_detect_title), style = MikaType.Body, color = c.ink)
                        Text(
                            stringResource(R.string.dictation_auto_detect_subtitle),
                            style = MikaType.Caption,
                            color = c.ink3,
                        )
                    }
                    MikaSwitch(checked = autoDetect, onCheckedChange = { autoDetect = it })
                }
                MikaTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(stringResource(R.string.dictation_search_languages)) },
                    leadingIcon = { Icon(MikaIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (filtered.isEmpty()) {
                        Text(
                            stringResource(R.string.dictation_no_matching_languages),
                            style = MikaType.Caption,
                            color = c.ink3,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        filtered.forEachIndexed { index, lang ->
                            if (index > 0) Hairline(start = 0.dp)
                            DictationLanguageOptionRow(
                                language = lang,
                                selected = lang.code in selected,
                                hasInstalledOffline = DictationLanguages.offlineTiersFor(lang.code, installedFamilies).isNotEmpty(),
                                onToggle = {
                                    selected = if (lang.code in selected) selected - lang.code else selected + lang.code
                                },
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val ordered = DictationLanguages.ALL.map { it.code }.filter { it in selected }
                    onSave(autoDetect, ordered)
                },
            ) {
                Text(stringResource(R.string.dictation_save))
            }
        },
    )
}

@Composable
private fun DictationLanguageOptionRow(
    language: DictationLanguage,
    selected: Boolean,
    hasInstalledOffline: Boolean,
    onToggle: () -> Unit,
) {
    val c = MikaTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (selected) c.accent else Color.Transparent)
                .border(1.5.dp, if (selected) c.accent else c.hair, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(MikaIcons.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = c.onAccent)
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("${language.nativeName} (${language.englishName})", style = MikaType.Body, color = c.ink)
            val tierList = language.supportedTiers.joinToString(" · ") { it.label }
            Text(
                "${language.code.uppercase(Locale.ROOT)} · $tierList",
                style = MikaType.Caption,
                color = if (selected && !hasInstalledOffline) c.warn else c.ink3,
            )
        }
    }
}
