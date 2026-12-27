package com.wangzan101.mika.calls

/**
 * What Mika is doing in a call right now: hearing the caller, working out a reply, or saying it.
 * Read from the session's own events, so both standard and realtime calls report it the same way.
 */
enum class CallVoiceStage {
    Listening, Thinking, Speaking;

    companion object {
        fun after(stage: CallVoiceStage, event: RealtimeEvent): CallVoiceStage = when (event) {
            RealtimeEvent.UserSpeaking, RealtimeEvent.AssistantInterrupted,
            RealtimeEvent.UserTranscriptionEmpty, RealtimeEvent.UserTranscriptionFailed,
            RealtimeEvent.AssistantAudioEnded -> Listening
            RealtimeEvent.UserSpeechEnded -> Thinking
            is RealtimeEvent.UserTranscript -> if (event.isFinal && event.isCurrentTurn) Thinking else stage
            RealtimeEvent.AssistantAudioStarted, is RealtimeEvent.Audio -> Speaking
            else -> stage
        }
    }
}
