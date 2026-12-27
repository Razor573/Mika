package com.wangzan101.mika.calls

import com.wangzan101.mika.voice.model.VoiceErrorCategory

/**
 * 实时语音半路失败以后写进通话记录的原因。「模型不可用」单列(应用内通话对同一个错误提示的是「选定的语音模型不可用,
 * 请换一个模型」),这里同样指到语音模型,不说成「检查通话配置」。
 */
internal fun voiceStopReason(kind: RealtimeException.Kind): CallText = when (kind) {
    RealtimeException.Kind.AUTH -> CallMsg.VOICE_AUTH_REJECTED()
    RealtimeException.Kind.RATE_LIMITED -> CallMsg.VOICE_QUOTA_REACHED()
    RealtimeException.Kind.TIMEOUT, RealtimeException.Kind.NETWORK -> CallMsg.VOICE_CONNECTION_UNAVAILABLE()
    RealtimeException.Kind.BACKPRESSURE -> CallMsg.VOICE_BACKPRESSURE()
    RealtimeException.Kind.MODEL_UNAVAILABLE -> CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL()
    else -> CallMsg.VOICE_SERVICE_STOPPED()
}

internal fun voiceStopReason(category: VoiceErrorCategory): CallText = when (category) {
    VoiceErrorCategory.AUTH_FAILED -> CallMsg.VOICE_AUTH_REJECTED()
    VoiceErrorCategory.RATE_LIMITED -> CallMsg.VOICE_QUOTA_REACHED()
    VoiceErrorCategory.TIMEOUT, VoiceErrorCategory.NETWORK -> CallMsg.VOICE_CONNECTION_UNAVAILABLE()
    VoiceErrorCategory.UNSUPPORTED -> CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL()
    else -> CallMsg.VOICE_SERVICE_STOPPED()
}

/** 通话方式页「测试连接」没连上的原因;「模型不可用」同样指到语音模型,不说成「无法连接」。 */
internal fun voiceTestFailure(kind: RealtimeException.Kind): CallText = when (kind) {
    RealtimeException.Kind.AUTH -> CallMsg.VOICE_AUTH_INVALID()
    RealtimeException.Kind.RATE_LIMITED -> CallMsg.VOICE_RATE_LIMITED()
    RealtimeException.Kind.TIMEOUT -> CallMsg.VOICE_TIMEOUT()
    RealtimeException.Kind.MODEL_UNAVAILABLE -> CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL()
    else -> CallMsg.VOICE_CONNECT_FAILED()
}

internal fun voiceTestFailure(category: VoiceErrorCategory): CallText = when (category) {
    VoiceErrorCategory.AUTH_FAILED -> CallMsg.VOICE_AUTH_INVALID()
    VoiceErrorCategory.RATE_LIMITED -> CallMsg.VOICE_RATE_LIMITED()
    VoiceErrorCategory.TIMEOUT -> CallMsg.VOICE_TIMEOUT()
    VoiceErrorCategory.UNSUPPORTED -> CallMsg.VOICE_CONFIG_UNAVAILABLE_MODEL()
    else -> CallMsg.VOICE_CONNECT_FAILED()
}
