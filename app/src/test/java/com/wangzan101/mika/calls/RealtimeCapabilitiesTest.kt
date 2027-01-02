package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.RealtimeProtocol
import com.wangzan101.mika.voice.cascade.CascadeVoiceSession
import com.wangzan101.mika.voice.model.VoiceAdapterRegistry
import com.wangzan101.mika.voice.vendors.GeminiLiveRealtimeClient
import com.wangzan101.mika.voice.vendors.GeminiLiveSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 会话能做什么由它自己声明;调用方连接前从连接实现问到的,和连上以后会话说的是同一份。 */
class RealtimeCapabilitiesTest {
    private fun dialogue(protocol: RealtimeProtocol) =
        RealtimeDialogueSession(RealtimeSessionConfig(protocol = protocol), closeTimeoutMs = 100)

    @Test fun whatAProviderDeclaresBeforeConnectingIsWhatItsSessionDeclares() {
        for (protocol in listOf(RealtimeProtocol.VolcDuplex, RealtimeProtocol.OpenAiRealtime)) {
            assertEquals(ProfileRealtimeProvider().capabilities(CallVoiceProfile(protocol = protocol)), dialogue(protocol).capabilities)
        }
        val gemini = CallVoiceProfile(protocol = RealtimeProtocol.GeminiLive)
        assertEquals(GeminiLiveRealtimeClient().capabilities(gemini), GeminiLiveSession("model", "Kore", "", emptyList()).capabilities)
    }

    @Test fun eachKindOfSessionDeclaresOnlyTheInputsItReallyHas() {
        // 能加 system 文字项的协议:提示和背景都收
        assertEquals(RealtimeCapabilities(cue = true, context = true, verbatimSpeech = true), dialogue(RealtimeProtocol.OpenAiRealtime).capabilities)
        // 只有照念的文字输入
        assertEquals(RealtimeCapabilities(verbatimSpeech = true), dialogue(RealtimeProtocol.VolcDuplex).capabilities)
        // 文字只能当成用户说的话:提示走它,模型用自己的话回;没有照念和背景输入
        assertEquals(RealtimeCapabilities(cue = true, camera = true), GeminiLiveSession("model", "Kore", "", emptyList()).capabilities)
        // 标准通话:提示记进思考模型的历史,由它回一轮
        assertTrue(CascadeVoiceSession.CAPABILITIES.cue)
        assertFalse(CascadeVoiceSession.CAPABILITIES.context)
    }

    @Test fun aSessionRefusesAnInputItDidNotDeclare() {
        // 没连上的会话什么都发不了,这里只钉「没声明的输入不靠协议名另判」:默认实现一律拒绝
        val bare = object : CallRealtimeSession {
            override val events = kotlinx.coroutines.flow.emptyFlow<RealtimeEvent>()
            override fun sendPcm16(bytes: ByteArray, byteCount: Int) = false
            override fun sendGreeting(text: String) = false
            override fun setMuted(muted: Boolean) = false
            override fun close() {}
        }
        assertEquals(RealtimeCapabilities(), bare.capabilities)
        assertFalse(bare.sendCue("x"))
        assertFalse(bare.sendContext("x"))
    }

    @Test fun theRegistryHandsOutAConnectionForEveryProtocol() {
        val registry = VoiceAdapterRegistry()
        assertTrue(registry.realtimeProvider(RealtimeProtocol.VolcDuplex) is ProfileRealtimeProvider)
        assertTrue(registry.realtimeProvider(RealtimeProtocol.OpenAiRealtime) is ProfileRealtimeProvider)
        assertTrue(registry.realtimeProvider(RealtimeProtocol.GeminiLive) is GeminiLiveRealtimeClient)
    }
}
