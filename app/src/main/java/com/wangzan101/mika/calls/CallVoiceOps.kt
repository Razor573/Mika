package com.wangzan101.mika.calls

import com.wangzan101.mika.R
import com.wangzan101.mika.core.workspace.runCatchingLogged
import com.wangzan101.mika.voice.cascade.CallUse
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.RealtimeSelectionController
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.VoiceModelRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.wangzan101.mika.calls.CallRuntime.Companion.STANDARD_PROFILE_ID

// 电话运行时:语音档案、通话语音选择与试音
fun CallRuntime.activeVoiceProfile(): CallVoiceProfile {
    val config = settings.state.value
    if (standardCalls) {
        val ready = cascade.blocker(CallUse.Phone) == null
        return CallVoiceProfile(id = STANDARD_PROFILE_ID, name = STANDARD_PROFILE_ID, credentialsConfigured = ready, connectionTested = ready)
    }
    val ref = realtimeController.callCurrent()
    if (ref != null) {
        return runCatching { realtimeController.callProfile() }.getOrElse {
            CallVoiceProfile(id = ref.modelId, name = ref.modelId, credentialsConfigured = false, connectionTested = false)
        }
    }
    return CallVoiceProfile(id = config.activeVoiceProfileId, name = app.getString(R.string.calls_voice_default_name), credentialsConfigured = false, connectionTested = false)
}

/**
 * 「语音交代任务」(AI 电话 › 任务页的麦克风)连实时语音用的凭据:按电话实际选用的目录模型取,和主通话
 * (`CallWorkRun.kt` 里取凭据那一段)同一条路。[CallRuntime.activeVoiceProfile] 给的档案编号是目录里的模型编号,
 * 不拿它去旧档案库里查。
 */
internal fun briefingCredentials(catalog: () -> RealtimeCredentials?): RealtimeCredentials? =
    // 目录那头没选模型时抛 VoiceModelError:收成 null,界面照旧提示先去配置
    try { catalog() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

/** 标准通话没有实时语音模型,它的档案是占位的:没有凭据可给。 */
internal fun CallRuntime.briefingCredentials(): RealtimeCredentials? =
    if (standardCalls) null else briefingCredentials { realtimeController.callCredentials() }

internal suspend fun CallRuntime.loadVoiceProfiles() {
    if (!realtimeController.migrated) {
        // 旧档案库自己的一次性迁移(单份凭据 → 默认档案);做完让目录按新的旧档案重新投影
        withContext(Dispatchers.IO) {
            try {
                voiceProfiles.migrateLegacy(settings.state.value, settings::readLegacyCredentials)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        legacyVoiceChanged()
    }
    syncRealtimeState()
}

/** 旧档案库(只在旧设置没迁进目录时还能改)变了:目录按它重新投影,通话接着从目录解析。 */
internal fun CallRuntime.legacyVoiceChanged() {
    runCatchingLogged("legacy voice projection") { voiceModels.projectLegacy() }
}

/** Mirrors whether the call voice has credentials into [CallSettings] so every gate reads one source. */
internal fun CallRuntime.syncRealtimeState() {
    val ref = callVoiceRef()
    runCatching {
        synchronized(settings) {
            settings.mirrorRealtimeState(
                credentialsConfigured = if (standardCalls) cascade.blocker(CallUse.Phone) == null
                else ref?.let { realtimeController.credentialsConfigured(it) } ?: false,
            )
        }
    }
}

suspend fun CallRuntime.selectVoiceProfile(id: String): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (realtimeController.migrated) {
        val profile = voiceProfiles.get(id) ?: return@onMain fail(CallMsg.VOICE_PROFILE_MISSING())
        val ref = RealtimeSelectionController.legacyProfileRef(id, profile.model)
        realtimeController.select(ref)
        settings.save(settings.state.value.copy(credentialsConfigured = realtimeController.credentialsConfigured(ref)))
        publish()
        return@onMain ok(CallMsg.VOICE_PROFILE_SELECTED(profile.name))
    }
    val profile = voiceProfiles.get(id) ?: return@onMain fail(CallMsg.VOICE_PROFILE_MISSING())
    settings.save(settings.state.value.copy(
        activeVoiceProfileId = profile.id,
        speaker = profile.speaker,
        credentialsConfigured = profile.credentialsConfigured,
    ))
    legacyVoiceChanged()
    publish()
    ok(CallMsg.VOICE_PROFILE_SELECTED(profile.name))
}

/**
 * 迁移后选电话用的实时语音:[ref] 为 null 跟随「语音通话」,否则电话单独用 [ref](可带电话专用音色 [speaker])。
 * 凭据镜像由目录同步;换模型不影响自动接听。
 */
suspend fun CallRuntime.selectCallVoice(ref: VoiceModelRef?, speaker: String = ""): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (!realtimeController.migrated) return@onMain fail(CallMsg.VOICE_NOT_MIGRATED())
    val before = realtimeController.callCurrent()
    try {
        realtimeController.selectForCalls(ref, speaker)
    } catch (_: VoiceModelError) {
        return@onMain fail(CallMsg.VOICE_MODEL_MISSING())
    }
    val now = realtimeController.callCurrent()
    settings.save(settings.state.value.copy(
        credentialsConfigured = now?.let { realtimeController.credentialsConfigured(it) } ?: false,
    ))
    publish()
    ok(if (now == before) CallMsg.PHONE_VOICE_SAVED() else CallMsg.PHONE_VOICE_CHANGED())
}

/**
 * Phone calls' own engine and listen/speak models ([com.wangzan101.mika.voice.model.VoiceCatalogStore.setPhoneVoice]);
 * a null [engine] with no models makes phone calls follow the voice settings again, realtime choice included.
 */
suspend fun CallRuntime.selectPhoneVoice(engine: CallEngine?, stt: VoiceModelRef?, tts: VoiceModelRef?, ttsVoice: String = ""): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (!realtimeController.migrated) return@onMain fail(CallMsg.VOICE_NOT_MIGRATED())
    val before = standardCalls to callVoiceRef()
    realtimeController.catalog.setPhoneVoice(engine, stt, tts, ttsVoice)
    if (engine == null && stt == null && tts == null) realtimeController.selectForCalls(null)
    syncRealtimeState()
    val changed = (standardCalls to callVoiceRef()) != before
    publish()
    ok(if (changed) CallMsg.PHONE_VOICE_CHANGED() else CallMsg.PHONE_VOICE_SAVED())
}

suspend fun CallRuntime.saveVoiceProfile(profile: CallVoiceProfile, credentials: RealtimeCredentials? = null): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (realtimeController.migrated) {
        val ref = realtimeController.callCurrent() ?: return@onMain fail(CallMsg.PICK_REALTIME_MODEL())
        val model = runCatching { realtimeController.model(ref) }.getOrNull()
            ?: return@onMain fail(CallMsg.VOICE_MODEL_MISSING())
        val binding = model.realtime ?: return@onMain fail(CallMsg.REALTIME_NO_CALL_SUPPORT())
        if (binding.speaker != profile.speaker) {
            realtimeController.catalog.upsertModel(model.copy(realtime = binding.copy(speaker = profile.speaker)))
        }
        publish()
        return@onMain ok(CallMsg.VOICE_PROFILE_SAVED())
    }
    val saved = withContext(Dispatchers.IO) { voiceProfiles.save(profile, credentials) }
    if (settings.state.value.activeVoiceProfileId == saved.id) {
        settings.save(settings.state.value.copy(speaker = saved.speaker, credentialsConfigured = saved.credentialsConfigured))
    }
    legacyVoiceChanged()
    publish()
    ok(CallMsg.VOICE_PROFILE_SAVED())
}

suspend fun CallRuntime.deleteVoiceProfile(id: String): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (realtimeController.migrated) return@onMain fail(CallMsg.DELETE_IN_CATALOG())
    withContext(Dispatchers.IO) { voiceProfiles.delete(id, settings.state.value.activeVoiceProfileId) }
    legacyVoiceChanged()
    publish()
    ok(CallMsg.VOICE_PROFILE_DELETED())
}

suspend fun CallRuntime.testVoiceProfile(id: String): CallActionResult = onMain {
    if (work != null || lockedDial != null) return@onMain fail(CallMsg.END_CALL_FIRST())
    if (realtimeController.migrated) {
        val legacy = voiceProfiles.get(id) ?: return@onMain fail(CallMsg.VOICE_PROFILE_MISSING())
        val ref = RealtimeSelectionController.legacyProfileRef(id, legacy.model)
        val provider = try {
            realtimeController.provider(ref)
        } catch (e: VoiceModelError) {
            return@onMain fail(CallMsg.VOICE_PROFILE_UNAVAILABLE_CHECK())
        }
        realtimeController.markConnectionTested(ref, false)
        publish()
        val result = try {
            val session = provider.connect(CallVoiceProfile(), RealtimeCredentials(), "连接测试。不要生成语音。")
            session.close()
            realtimeController.markConnectionTested(ref, true)
            if (realtimeController.callCurrent() == ref) publish()
            ok(CallMsg.VOICE_CONNECTED())
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val reason = (error as? VoiceModelError)?.category?.let { voiceTestFailure(it) } ?: CallMsg.VOICE_CONNECT_FAILED()
            fail(reason)
        }
        return@onMain result
    }
    val profile = voiceProfiles.get(id) ?: return@onMain fail(CallMsg.VOICE_PROFILE_MISSING())
    val credentials = voiceProfiles.credentials(id) ?: return@onMain fail(CallMsg.CONFIGURE_CREDENTIALS_FIRST())
    voiceProfiles.markConnectionTested(id, false)
    legacyVoiceChanged()
    publish()
    try {
        // 测的是旧档案页上点的那一份(不一定是通话在用的),按它的协议直接连
        val session = voiceModels.registry.realtimeProvider(profile.protocol).connect(profile, credentials, "连接测试。不要生成语音。")
        session.close()
        voiceProfiles.markConnectionTested(id, true)
        legacyVoiceChanged()
        if (settings.state.value.activeVoiceProfileId == id) publish()
        ok(CallMsg.VOICE_CONNECTED())
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        val reason = (error as? RealtimeException)?.kind?.let { voiceTestFailure(it) } ?: CallMsg.VOICE_CONNECT_FAILED()
        fail(reason)
    }
}
