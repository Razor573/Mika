package com.wangzan101.mika.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.voice.model.SttProtocol
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.adapters.SttHooks
import com.wangzan101.mika.voice.ondevice.OnDeviceAuto
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog
import kotlinx.coroutines.CancellationException

/** 界面(输入栏、悬浮胶囊)拿语音会话的地方;App 里是 [VoiceInput],界面测试换成假的。 */
interface VoiceSource {
    fun spec(): SpeechEngineSpec
    fun start(language: String? = null): SpeechSession
}

/**
 * 语音输入的入口:对话页输入框和悬浮胶囊只经这里拿会话。
 * 一律由目录解析显式模型,不按服务商或模型名选择实现;旧设置没迁成时目录里是它的投影
 * (见 [VoiceModelEnvironment.projectLegacy]),这里不分。
 */
class VoiceInput(
    context: Context,
    private val settings: SpeechSettings,
    private val voiceModels: VoiceModelEnvironment = VoiceModelEnvironment.get(context),
    private val systemCapability: () -> SystemCapability = {
        SystemSpeech.capability(context, settings.systemSilent.value)
    },
    private val systemCompatibility: () -> Boolean = { SystemSpeech.serviceCompatibility() },
    /** 「自动」在手机自带识别不能用时退到哪个已安装的语音包(按识别语言挑);没有为 null。 */
    private val autoPack: (speechTag: String?) -> String? = { tag -> OnDeviceAuto.installedPack(voiceModels, tag) },
    /** 没指定识别语言时用的语言:跟 App 界面语言。 */
    private val appSpeechTag: () -> String = { SystemSpeech.speechTag(AppLanguage.current(context)) },
    private val isPaused: () -> Boolean = { runCatching { MikaPause.get(context).paused() }.getOrDefault(false) },
) : VoiceSource {
    private val context = context.applicationContext

    /** 界面先问一下能不能用、用的是哪个(卡片顶上那个小标签)。 */
    override fun spec(): SpeechEngineSpec = try {
        catalogSpec(appSpeechTag)
    } catch (error: VoiceModelError) {
        SpeechEngineSpec.Unavailable(onDeviceWhy(error) ?: SpeechEngineSpec.Why.ProviderGone)
    }

    /**
     * 本机语音包用不了时界面该说的原因:没装是「需要下载」(下好后不用重新选),设备跑不了照实说;
     * 别的错误返回 null,照原来的处理。
     */
    private fun onDeviceWhy(error: Throwable): SpeechEngineSpec.Why? = when {
        error is VoiceModelError.PackMissing -> SpeechEngineSpec.Why.VoicePackMissing
        error is VoiceModelError.Unsupported && error.protocol == SttProtocol.OnDevice.name ->
            SpeechEngineSpec.Why.OnDeviceUnsupported
        else -> null
    }

    /** [speechTag] 只在「自动」要挑语音包时才取(取界面语言要碰系统)。 */
    private fun catalogSpec(speechTag: () -> String?): SpeechEngineSpec {
        if (!voiceModels.stt.catalog.state.value.usable) {
            throw VoiceModelError.IncompleteConfig("Voice catalog is not readable")
        }
        return when (val selection = voiceModels.stt.current()) {
            SttSelection.Auto -> {
                val system = systemCapability()
                // 自带识别能用时不去看语音包:不让「自动」悄悄换成离线模型
                val pack = if (system.usable) null else autoPack(speechTag())
                SpeechResolver.resolve(SpeechChoice.Auto, system, emptyList(), pack)
            }
            SttSelection.Off -> SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
            is SttSelection.Model -> if (selection.ref == SttSelectionController.SYSTEM_STT_REF) {
                SpeechResolver.resolve(SpeechChoice.System, systemCapability(), emptyList())
            } else {
                voiceModels.stt.spec(selection.ref)
            }
        }
    }

    /**
     * 开一次会话,按下时调(要在主线程)。[language] 是识别语言(BCP-47);null 跟 App 界面语言(自建流式识别不看它,用服务自己设的语言)。
     * 没有录音权限、引擎用不了时,给出只发一个 Failed 的会话,界面按同一套处理。
     */
    override fun start(language: String?): SpeechSession {
        if (isPaused()) return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
        val tag by lazy { language ?: appSpeechTag() }
        val spec = try {
            catalogSpec { tag }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onDeviceWhy(error)?.let { return FailedSession(SpeechFailure.Unavailable(it)) }
            return FailedSession(SpeechFailure.Provider(VoiceModelError.from(error)))
        }
        if (spec is SpeechEngineSpec.Unavailable) return FailedSession(SpeechFailure.Unavailable(spec.why))
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return FailedSession(SpeechFailure.NoPermission)
        }
        val selection = voiceModels.stt.current()
        val ref = when (selection) {
            // 自动退到语音包时用 spec 挑好的那个(同一个识别语言挑的),否则是手机自带识别
            SttSelection.Auto -> (spec as? SpeechEngineSpec.OnDevice)?.let { OnDeviceCatalog.ref(it.packId) }
                ?: SttSelectionController.SYSTEM_STT_REF
            SttSelection.Off -> return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
            is SttSelection.Model -> selection.ref
        }
        val hooks = if (ref == SttSelectionController.SYSTEM_STT_REF) {
            SttHooks(
                onNoResponse = settings::noteSystemSilent,
                onAnswered = settings::noteSystemAnswered,
                systemCapability = systemCapability(),
                rememberedService = settings.systemService,
                compatibility = systemCompatibility(),
                serviceWithoutMic = { named, onDevice -> SpeechServiceMic.missing(context, named, onDevice) },
            )
        } else {
            SttHooks()
        }
        return try {
            // 自动不用备援链:它自己在自带识别和语音包之间挑
            val backups = if (selection == SttSelection.Auto) emptyList() else voiceModels.stt.backupsFor(ref)
            voiceModels.stt.start(context, ref, tag, hooks, backups)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            FailedSession(SpeechFailure.Provider(VoiceModelError.from(error)))
        }
    }
}
