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
import com.wangzan101.mika.core.model.ImageAspect
import com.wangzan101.mika.core.model.ImageRequest
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.ImageChoice
import com.wangzan101.mika.settings.ImageModelSettings
import com.wangzan101.mika.settings.ImageProtocol
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.canGenerateImages
import com.wangzan101.mika.settings.imageModel
import com.wangzan101.mika.settings.imageProtocol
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
 * 设置 › 模型 › 图片模型:先选服务,再填模型。服务是已添加的服务商里能出图的,
 * 或在这里另外添加的图片服务(只做生图的服务、中转站);选「不使用」就不生成图片。
 * 不在 [com.wangzan101.mika.core.model.ModelRole] 里:图片模型不参与对话、工具调用和上下文。
 */
@Composable
fun ImageModelScreen(store: ProviderStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { ImageModelSettings.get(context) }
    var adding by rememberSaveable { mutableStateOf(false) }
    if (adding) {
        BackHandler { adding = false }
        AddImageServicePage(settings, onDone = { adding = false })
    } else {
        ImageModelPage(store, settings, onAdd = { adding = true }, onBack = onBack)
    }
}

@Composable
private fun ImageModelPage(store: ProviderStore, settings: ImageModelSettings, onAdd: () -> Unit, onBack: () -> Unit) {
    val state by settings.state.collectAsState()
    val providers by store.providers.collectAsState()
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    var model by remember { mutableStateOf(state.choice?.model.orEmpty()) }
    var test by remember { mutableStateOf<String?>(null) }
    val eligible = providers.filter(Provider::canGenerateImages)
    val choice = state.choice?.takeIf { selected ->
        eligible.any { it.id == selected.providerId } || state.services.any { it.id == selected.providerId }
    }
    val custom = choice?.let { settings.service(it.providerId) }

    Page(tr(R.string.role_image), onBack) {
        Text(tr(R.string.image_hint), Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 14.5.sp, lineHeight = 22.sp, color = c.ink2)

        GroupLabel(tr(R.string.image_service))
        GroupCard {
            RadioRow(
                tr(R.string.image_none), selected = choice == null, first = true, subtitle = tr(R.string.image_none_sub),
                onClick = { settings.setChoice(null); test = null },
                modifier = Modifier.testTag("image-none"),
            )
            eligible.forEach { p ->
                val protocol = p.imageProtocol()
                RadioRow(
                    ModelsCopy.providerName(p), selected = choice?.providerId == p.id,
                    subtitle = tr(R.string.image_service_protocol, protocolName(protocol)),
                    onClick = { settings.setChoice(ImageChoice(p.id, model, protocol)); test = null },
                )
            }
            state.services.forEach { s ->
                RadioRow(
                    s.name, selected = choice?.providerId == s.id,
                    subtitle = tr(R.string.image_service_protocol, protocolName(s.protocol)),
                    onClick = { settings.setChoice(ImageChoice(s.id, model, s.protocol)); test = null },
                )
            }
            ListRow(
                MikaIcons.Plus, tr(R.string.image_add_service), subtitle = tr(R.string.image_add_service_sub),
                onClick = onAdd, modifier = Modifier.testTag("image-add-service"),
            ) { RowChevron() }
        }

        choice?.let { selected ->
            GroupCard(Modifier.padding(top = 12.dp)) {
                InputRow(
                    tr(R.string.image_model_name), model,
                    onChange = {
                        model = it
                        settings.setChoice(selected.copy(model = it))
                        test = null
                    },
                    placeholder = "gpt-image-1", first = true, modifier = Modifier.testTag("image-model"),
                )
            }

            MikaButton(
                tr(R.string.image_test),
                onClick = {
                    val caps = settings.capabilities() ?: return@MikaButton
                    val port = store.imageModel(selected, caps, settings) ?: return@MikaButton
                    scope.launch {
                        test = tr(R.string.image_testing)
                        test = try {
                            val response = port.generate(ImageRequest("A small red apple on a white table", ImageAspect.Square, 1))
                            if (response.images.isEmpty()) tr(R.string.image_test_failed, "no image") else tr(R.string.image_test_ok)
                        } catch (e: Exception) {
                            tr(R.string.image_test_failed, e.message ?: e.javaClass.simpleName)
                        }
                    }
                },
                enabled = model.isNotBlank(),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            )
            test?.let { FooterNote(it, Modifier.padding(top = 8.dp)) }

            custom?.let { s ->
                GroupCard(Modifier.padding(top = 16.dp)) {
                    ListRow(
                        MikaIcons.Trash, tr(R.string.image_service_delete), titleColor = c.bad, tone = TileTone.Bad, first = true,
                        modifier = Modifier.testTag("image-service-delete"),
                        onClick = { settings.removeService(s.id); test = null },
                    )
                }
            }
        }
    }
}

/** 添加一个只用来生图的服务:名称、地址、API Key、接口。保存后回到图片模型页并选中它。 */
@Composable
private fun AddImageServicePage(settings: ImageModelSettings, onDone: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var protocol by rememberSaveable { mutableStateOf(ImageProtocol.OpenAiImages) }
    val cleanUrl = Provider.cleanBaseUrl(url)

    Page(tr(R.string.image_add_service), onDone) {
        GroupCard(Modifier.padding(top = 8.dp)) {
            InputRow(tr(R.string.models_group_name), name, onChange = { name = it }, placeholder = "", first = true)
            InputRow(tr(R.string.models_url), url, onChange = { url = it }, placeholder = "https://api.example.com/v1", keyboard = KeyboardType.Uri, modifier = Modifier.testTag("image-service-url"))
            InputRow(tr(R.string.image_service_key), key, onChange = { key = it }, placeholder = "sk-…", secret = true, modifier = Modifier.testTag("image-service-key"))
        }
        if (url.isNotBlank() && cleanUrl == null) FooterNote(tr(R.string.provider_url_invalid), color = MikaTheme.colors.bad)
        else FooterNote(tr(R.string.models_key_note))

        GroupLabel(tr(R.string.image_protocol))
        GroupCard {
            ImageProtocol.entries.forEachIndexed { i, p ->
                RadioRow(protocolName(p), selected = protocol == p, first = i == 0, onClick = { protocol = p })
            }
        }

        MikaButton(
            tr(R.string.save),
            onClick = {
                val base = cleanUrl ?: return@MikaButton
                val label = name.trim().ifEmpty { base.substringAfter("://").substringBefore('/') }
                val current = settings.state.value.choice?.model.orEmpty()
                settings.addService(label, base, key, protocol, current)
                onDone()
            },
            enabled = cleanUrl != null,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("image-service-save"),
        )
    }
}

private fun protocolName(p: ImageProtocol): String = when (p) {
    ImageProtocol.OpenAiImages -> tr(R.string.image_protocol_openai)
    ImageProtocol.GeminiImage -> tr(R.string.image_protocol_gemini)
}
