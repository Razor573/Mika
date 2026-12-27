package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.VoiceErrorCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 「模型不可用」这一类失败(应用内通话对它提示「选定的语音模型不可用，请换一个模型」)在 AI 电话的两个读点上的落点:
 * 通话记录里的原因和通话方式页「测试连接」的结果都要指到语音模型,不落进「检查通话配置」「无法连接」的笼统提示。
 */
class CallVoiceFailuresTest {
    @Test fun modelUnavailablePointsAtTheVoiceModel() {
        assertEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceStopReason(RealtimeException.Kind.MODEL_UNAVAILABLE))
        assertEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceStopReason(VoiceErrorCategory.UNSUPPORTED))
        assertEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceTestFailure(RealtimeException.Kind.MODEL_UNAVAILABLE))
        assertEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceTestFailure(VoiceErrorCategory.UNSUPPORTED))
    }

    @Test fun onlyModelUnavailablePointsAtTheVoiceModel() {
        (RealtimeException.Kind.entries - RealtimeException.Kind.MODEL_UNAVAILABLE).forEach {
            assertNotEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceStopReason(it))
            assertNotEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceTestFailure(it))
        }
        (VoiceErrorCategory.entries - VoiceErrorCategory.UNSUPPORTED).forEach {
            assertNotEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceStopReason(it))
            assertNotEquals(CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL(), voiceTestFailure(it))
        }
    }

    @Test fun otherFailuresKeepTheirReasons() {
        assertEquals(CallMsg.VOICE_AUTH_REJECTED(), voiceStopReason(RealtimeException.Kind.AUTH))
        assertEquals(CallMsg.VOICE_QUOTA_REACHED(), voiceStopReason(RealtimeException.Kind.RATE_LIMITED))
        assertEquals(CallMsg.VOICE_CONNECTION_UNAVAILABLE(), voiceStopReason(RealtimeException.Kind.TIMEOUT))
        assertEquals(CallMsg.VOICE_BACKPRESSURE(), voiceStopReason(RealtimeException.Kind.BACKPRESSURE))
        assertEquals(CallMsg.VOICE_SERVICE_STOPPED(), voiceStopReason(RealtimeException.Kind.PROVIDER))
        assertEquals(CallMsg.VOICE_AUTH_REJECTED(), voiceStopReason(VoiceErrorCategory.AUTH_FAILED))
        assertEquals(CallMsg.VOICE_CONNECTION_UNAVAILABLE(), voiceStopReason(VoiceErrorCategory.NETWORK))
        assertEquals(CallMsg.VOICE_SERVICE_STOPPED(), voiceStopReason(VoiceErrorCategory.PROTOCOL_ERROR))

        assertEquals(CallMsg.VOICE_AUTH_INVALID(), voiceTestFailure(RealtimeException.Kind.AUTH))
        assertEquals(CallMsg.VOICE_RATE_LIMITED(), voiceTestFailure(VoiceErrorCategory.RATE_LIMITED))
        assertEquals(CallMsg.VOICE_TIMEOUT(), voiceTestFailure(RealtimeException.Kind.TIMEOUT))
        assertEquals(CallMsg.VOICE_CONNECT_FAILED(), voiceTestFailure(RealtimeException.Kind.PROVIDER))
        assertEquals(CallMsg.VOICE_CONNECT_FAILED(), voiceTestFailure(VoiceErrorCategory.NETWORK))
    }
}
