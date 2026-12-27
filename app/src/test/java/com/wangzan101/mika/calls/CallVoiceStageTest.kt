package com.wangzan101.mika.calls

import org.junit.Assert.assertEquals
import org.junit.Test

class CallVoiceStageTest {
    private fun run(vararg events: RealtimeEvent): CallVoiceStage =
        events.fold(CallVoiceStage.Listening) { stage, event -> CallVoiceStage.after(stage, event) }

    @Test fun `caller speech then a final transcript moves to thinking`() {
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.UserSpeaking))
        assertEquals(CallVoiceStage.Thinking, run(RealtimeEvent.UserSpeaking, RealtimeEvent.UserSpeechEnded))
        assertEquals(CallVoiceStage.Thinking, run(
            RealtimeEvent.UserSpeaking,
            RealtimeEvent.UserTranscript("你好", isFinal = true, isCompleteFinal = true, isCurrentTurn = true),
        ))
    }

    @Test fun `a partial transcript is still listening`() {
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.UserTranscript("你", isFinal = false)))
    }

    @Test fun `reply audio is speaking and its end goes back to listening`() {
        assertEquals(CallVoiceStage.Speaking, run(RealtimeEvent.UserSpeechEnded, RealtimeEvent.AssistantAudioStarted))
        assertEquals(CallVoiceStage.Speaking, run(RealtimeEvent.Audio(ByteArray(4))))
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.Audio(ByteArray(4)), RealtimeEvent.AssistantAudioEnded))
    }

    @Test fun `talking over the reply or hearing nothing returns to listening`() {
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.Audio(ByteArray(4)), RealtimeEvent.AssistantInterrupted))
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.UserSpeechEnded, RealtimeEvent.UserTranscriptionEmpty))
        assertEquals(CallVoiceStage.Listening, run(RealtimeEvent.UserSpeechEnded, RealtimeEvent.UserTranscriptionFailed))
    }

    @Test fun `text deltas do not move the stage`() {
        assertEquals(CallVoiceStage.Thinking, run(RealtimeEvent.UserSpeechEnded, RealtimeEvent.AssistantTranscript("好")))
    }
}
