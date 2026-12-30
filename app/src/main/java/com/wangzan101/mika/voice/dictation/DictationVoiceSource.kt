package com.wangzan101.mika.voice.dictation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.wangzan101.mika.settings.MikaPause
import com.wangzan101.mika.voice.FailedSession
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voice.ProviderSpeech
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.VoiceSource
import com.wangzan101.mika.voice.Wav

/**
 * Primary voice input backed by [DictationController] and its multi-tier fallback ladder.
 * Never routes through legacy voice catalog STT selections (such as `gemini-live-duplex-1`).
 */
class DictationVoiceSource(
    context: Context,
    private val controllerProvider: () -> DictationController = { DictationController.shared(context) },
    private val isPaused: () -> Boolean = { runCatching { MikaPause.get(context).paused() }.getOrDefault(false) },
) : VoiceSource {
    private val appContext = context.applicationContext ?: context

    override fun spec(): SpeechEngineSpec {
        if (isPaused()) return SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        if (!DictationSettings.get(appContext).state.value.enabled) {
            return SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        }
        return SpeechEngineSpec.OnDevice("dictation-ladder")
    }

    override fun start(language: String?): SpeechSession {
        if (isPaused()) return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return FailedSession(SpeechFailure.NoPermission)
        }
        val transcribe: suspend (ByteArray) -> String = { wav ->
            val pcm = Wav.decode(wav)
            val state = controllerProvider().finish(pcm, language)
            if (state.error != null) {
                throw IllegalStateException(state.error)
            }
            state.cleanedText
        }
        return ProviderSpeech(PcmRecorder(), transcribe, timeoutMs = Long.MAX_VALUE)
    }
}
