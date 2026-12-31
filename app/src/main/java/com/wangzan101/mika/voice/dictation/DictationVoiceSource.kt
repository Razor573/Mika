package com.wangzan101.mika.voice.dictation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.wangzan101.mika.core.model.ModelError
import com.wangzan101.mika.voice.FailedSession
import com.wangzan101.mika.voice.PcmRecorder
import com.wangzan101.mika.voice.ProviderSpeech
import com.wangzan101.mika.voice.Recorder
import com.wangzan101.mika.voice.SessionEvents
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.SpeechSettings
import com.wangzan101.mika.voice.VoiceSource
import com.wangzan101.mika.voice.Wav
import com.wangzan101.mika.voice.model.VoiceModelError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Primary voice input backed by [DictationController] and its multi-tier fallback ladder.
 * Emits raw STT text via [SpeechEvent.Partial] immediately before cleanup completes.
 */
class DictationVoiceSource(
    context: Context,
    private val controllerProvider: () -> DictationController = { DictationController.shared(context) },
    private val isPaused: () -> Boolean = { false },
    private val recorderProvider: () -> Recorder = { PcmRecorder() },
    private val speechSettings: SpeechSettings? = null,
    private val legacyVoiceInput: VoiceSource? = null,
) : VoiceSource {
    private val appContext = context.applicationContext ?: context

    private fun dictationEnabled(): Boolean =
        runCatching { DictationSettings.get(appContext).state.value.enabled }.getOrDefault(true)

    private fun delegateToLegacy(): VoiceSource? {
        val choice = speechSettings?.choice?.value
        if (choice is SpeechChoice.Off) return null
        if (!dictationEnabled()) return legacyVoiceInput
        return if (choice != null && choice !is SpeechChoice.Auto) legacyVoiceInput else null
    }

    override fun spec(): SpeechEngineSpec {
        if (isPaused()) return SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        if (speechSettings?.choice?.value is SpeechChoice.Off) {
            return SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        }
        delegateToLegacy()?.let { return it.spec() }
        if (!dictationEnabled()) {
            return SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        }
        return SpeechEngineSpec.OnDevice("dictation-ladder")
    }

    override fun start(language: String?): SpeechSession {
        if (isPaused()) return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
        if (speechSettings?.choice?.value is SpeechChoice.Off) {
            return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
        }
        delegateToLegacy()?.let { return it.start(language) }
        if (!dictationEnabled()) {
            return FailedSession(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off))
        }
        if (appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return FailedSession(SpeechFailure.NoPermission)
        }
        return DictationSpeechSession(
            recorder = recorderProvider(),
            controllerProvider = controllerProvider,
            language = language,
        )
    }
}

private class DictationSpeechSession(
    private val recorder: Recorder,
    private val controllerProvider: () -> DictationController,
    private val language: String?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : SpeechSession {
    private val out = SessionEvents()
    override val events: Flow<SpeechEvent> = out.flow
    override val live = false

    private var levels: Job? = null
    private var work: Job? = null
    private var released = false

    init {
        if (!recorder.start()) {
            out.finish(SpeechEvent.Failed(SpeechFailure.MicUnavailable))
        } else {
            levels = scope.launch { recorder.level.collect { out.send(SpeechEvent.Level(it)) } }
        }
    }

    @Synchronized
    override fun release() {
        if (released || out.finished || out.cancelled) return
        released = true
        levels?.cancel()
        work = scope.launch {
            val pcm = recorder.stop()
            if (pcm.size < Wav.RATE * ProviderSpeech.MIN_MS / 1000) {
                out.finish(SpeechEvent.Final(""))
                return@launch
            }
            out.send(SpeechEvent.Converting)
            val result = try {
                val state = controllerProvider().finish(
                    audioPcm16kMono = pcm,
                    language = language,
                    onRawTranscript = { raw ->
                        if (raw.isNotBlank()) out.send(SpeechEvent.Partial(raw, ""))
                    },
                )
                if (state.error != null) {
                    SpeechEvent.Failed(SpeechFailure.Provider(ModelError.BadResponse(state.error)))
                } else {
                    SpeechEvent.Final(state.cleanedText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError) {
                SpeechEvent.Failed(SpeechFailure.Provider(e))
            } catch (e: VoiceModelError) {
                SpeechEvent.Failed(SpeechFailure.Provider(e))
            } catch (e: Exception) {
                SpeechEvent.Failed(SpeechFailure.Provider(ModelError.BadResponse(e.message.orEmpty(), e)))
            }
            out.finish(result)
        }
    }

    @Synchronized
    override fun cancel() {
        if (!out.cancel()) return
        levels?.cancel()
        work?.cancel()
        recorder.cancel()
    }
}
