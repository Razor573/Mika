package com.wangzan101.mika.settings.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.ArkSeedance
import com.wangzan101.mika.core.model.OpenAiVideos
import com.wangzan101.mika.core.model.VideoBackend
import com.wangzan101.mika.core.model.VideoBackends
import com.wangzan101.mika.core.model.VideoRequest
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.VideoChoice
import com.wangzan101.mika.settings.VideoProviders
import com.wangzan101.mika.settings.VideoSelection
import com.wangzan101.mika.settings.VideoSettings
import com.wangzan101.mika.settings.videoModel
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.launch

/**
 * 设置 › 模型 › 视频模型:先选服务,再填模型。服务是已添加的服务商里能生成视频的([VideoProviders.compatible]),
 * 或在这里另外添加的视频服务(只做视频的服务、中转站,协议由用户选);选「不使用」就不生成视频。
 * 时长、比例、清晰度由 Mika 每次按用户的话定,不在这里设。存着的选择对不上现在的服务商时说明原因,任务里也不会用它。
 * 和语音转写、声音模型一样不在 [com.wangzan101.mika.core.model.ModelRole] 里。
 */
@Composable
fun VideoModelScreen(store: ProviderStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { VideoSettings.get(context) }
    var adding by rememberSaveable { mutableStateOf(false) }
    if (adding) {
        BackHandler { adding = false }
        AddVideoServicePage(settings, onDone = { adding = false })
    } else {
        VideoModelPage(store, settings, onAdd = { adding = true }, onBack = onBack)
    }
}

@Composable
private fun VideoModelPage(store: ProviderStore, settings: VideoSettings, onAdd: () -> Unit, onBack: () -> Unit) {
    val state by settings.state.collectAsState()
    val providers by store.providers.collectAsState()
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    var model by remember { mutableStateOf(state.choice?.model.orEmpty()) }
    var test by remember { mutableStateOf<String?>(null) }
    val compatible = VideoProviders.compatible(providers)
    val selection = VideoProviders.resolve(state.choice, providers, state.services)
    val target = when (selection) {
        is VideoSelection.Ready -> selection.target
        is VideoSelection.NoModel -> selection.target
        else -> null
    }
    val choice = state.choice

    Page(tr(R.string.role_video), onBack) {
        Text(tr(R.string.video_hint), Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 14.5.sp, lineHeight = 22.sp, color = c.ink2)

        GroupLabel(tr(R.string.video_service))
        if (selection is VideoSelection.Stale) FooterNote(tr(R.string.video_choice_stale))
        GroupCard {
            RadioRow(
                tr(R.string.video_none), selected = choice == null, first = true, subtitle = tr(R.string.video_none_sub),
                onClick = { settings.setChoice(null); test = null },
                modifier = Modifier.testTag("video-none"),
            )
            compatible.forEach { (p, backend) ->
                RadioRow(
                    ModelsCopy.providerName(p), selected = target?.id == p.id,
                    subtitle = tr(R.string.image_service_protocol, protocolName(backend)),
                    onClick = { settings.setChoice(VideoChoice(p.id, model, backend.id)); test = null },
                )
            }
            state.services.forEach { s ->
                val backend = VideoBackends.of(s.backendId)
                RadioRow(
                    s.name, selected = target?.id == s.id,
                    subtitle = backend?.let { tr(R.string.image_service_protocol, protocolName(it)) },
                    onClick = { settings.setChoice(VideoChoice(s.id, model, s.backendId)); test = null },
                )
            }
            ListRow(
                MikaIcons.Plus, tr(R.string.video_add_service), subtitle = tr(R.string.video_add_service_sub),
                onClick = onAdd, modifier = Modifier.testTag("video-add-service"),
            ) { RowChevron() }
        }

        if (target != null && choice != null) {
            GroupCard(Modifier.padding(top = 12.dp)) {
                InputRow(
                    tr(R.string.video_model_name), model,
                    onChange = { model = it; settings.setChoice(choice.copy(model = it)); test = null },
                    placeholder = target.backend.modelHint, first = true, modifier = Modifier.testTag("video-model"),
                )
            }

            MikaButton(
                tr(R.string.video_test),
                onClick = {
                    val ready = selection as? VideoSelection.Ready ?: return@MikaButton
                    val port = store.videoModel(choice, settings)
                    if (port == null) { test = tr(R.string.video_test_failed, tr(R.string.video_test_no_key)); return@MikaButton }
                    val caps = ready.capabilities
                    scope.launch {
                        test = tr(R.string.video_testing)
                        test = try {
                            val out = port.generate(
                                VideoRequest(
                                    "A red apple slowly rotating on a white table",
                                    caps.durations.first, caps.aspects.first(),
                                    caps.resolutions.minBy { r -> r.filter(Char::isDigit).toIntOrNull() ?: Int.MAX_VALUE },
                                ),
                            )
                            if (out.url == null && out.bytes == null) tr(R.string.video_test_failed, "no video") else tr(R.string.video_test_ok)
                        } catch (e: Exception) {
                            tr(R.string.video_test_failed, e.message ?: e.javaClass.simpleName)
                        }
                    }
                },
                enabled = model.isNotBlank(),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("video-test"),
            )
            FooterNote(test ?: tr(R.string.video_test_note), Modifier.padding(top = 8.dp))

            settings.service(choice.providerId)?.let { s ->
                GroupCard(Modifier.padding(top = 16.dp)) {
                    ListRow(
                        MikaIcons.Trash, tr(R.string.video_service_delete), titleColor = c.bad, tone = TileTone.Bad, first = true,
                        modifier = Modifier.testTag("video-service-delete"),
                        onClick = { settings.removeService(s.id); test = null },
                    )
                }
            }
        }
    }
}

/** 添加一个只用来生成视频的服务:名称、地址、API Key、接口。保存后回到视频模型页并选中它。 */
@Composable
private fun AddVideoServicePage(settings: VideoSettings, onDone: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var backendId by rememberSaveable { mutableStateOf(VideoBackends.all.first().id) }
    val cleanUrl = Provider.cleanBaseUrl(url)

    Page(tr(R.string.video_add_service), onDone) {
        GroupCard(Modifier.padding(top = 8.dp)) {
            InputRow(tr(R.string.models_group_name), name, onChange = { name = it }, placeholder = "", first = true)
            InputRow(tr(R.string.models_url), url, onChange = { url = it }, placeholder = "https://api.example.com/v1", keyboard = KeyboardType.Uri, modifier = Modifier.testTag("video-service-url"))
            InputRow(tr(R.string.image_service_key), key, onChange = { key = it }, placeholder = "sk-…", secret = true, modifier = Modifier.testTag("video-service-key"))
        }
        if (url.isNotBlank() && cleanUrl == null) FooterNote(tr(R.string.provider_url_invalid), color = MikaTheme.colors.bad)
        else FooterNote(tr(R.string.models_key_note))

        GroupLabel(tr(R.string.image_protocol))
        GroupCard {
            VideoBackends.all.forEachIndexed { i, b ->
                RadioRow(protocolName(b), selected = backendId == b.id, first = i == 0, onClick = { backendId = b.id })
            }
        }

        MikaButton(
            tr(R.string.save),
            onClick = {
                val base = cleanUrl ?: return@MikaButton
                val label = name.trim().ifEmpty { base.substringAfter("://").substringBefore('/') }
                settings.addService(label, base, key, backendId, settings.state.value.choice?.model.orEmpty())
                onDone()
            },
            enabled = cleanUrl != null && key.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("video-service-save"),
        )
    }
}

private fun protocolName(b: VideoBackend): String = when (b) {
    ArkSeedance -> tr(R.string.video_protocol_ark)
    OpenAiVideos -> tr(R.string.video_protocol_openai)
    else -> b.id
}
