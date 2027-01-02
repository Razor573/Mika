package com.wangzan101.mika.calls.ui

import com.wangzan101.mika.calls.CallConfig
import com.wangzan101.mika.calls.CallMsg
import com.wangzan101.mika.calls.CallRuntimeState
import com.wangzan101.mika.calls.CallText
import com.wangzan101.mika.i18n.ResFileTexts
import com.wangzan101.mika.i18n.UiText
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class CallSetupChecklistTest {
    private fun <T> withTexts(folder: String, tag: String, block: () -> T): T {
        val previous = UiText.source
        UiText.source = ResFileTexts(folder, Locale.forLanguageTag(tag))
        try { return block() } finally { UiText.source = previous }
    }

    /** 后台待命受阻原因必须走 CallText.display() 按当前界面语言显示,不能靠 toString() 拼进中文原文。 */
    @Test fun standbyBlockedReasonUsesCurrentUiLanguage() {
        val lockNote = "Lock screen note."
        val state = CallRuntimeState(backgroundStandbyBlockedReason = CallMsg.STANDBY_ALLOW_NOTIFICATIONS())

        withTexts("values", "en") {
            assertEquals(
                "Allow background standby notifications\n$lockNote",
                callBackgroundStandbyNote(state, lockNote),
            )
        }
        withTexts("values-ja", "ja") {
            assertEquals(
                "バックグラウンド待機の通知を許可してください\n$lockNote",
                callBackgroundStandbyNote(state, lockNote),
            )
        }
        withTexts("values-zh", "zh") {
            assertEquals(
                "请允许后台待命通知\n$lockNote",
                callBackgroundStandbyNote(state, lockNote),
            )
        }
    }

    @Test fun standbyBlockedReasonIsHiddenWhileStartingOrAbsent() {
        val lockNote = "Lock screen note."
        val starting = CallRuntimeState(
            backgroundStandbyStarting = true,
            backgroundStandbyBlockedReason = CallMsg.STANDBY_ALLOW_NOTIFICATIONS(),
        )
        withTexts("values", "en") {
            assertEquals(lockNote, callBackgroundStandbyNote(starting, lockNote))
            assertEquals(lockNote, callBackgroundStandbyNote(CallRuntimeState(), lockNote))
        }
    }

    /** 还没拿到探测结果时,保留用户自己的声音检查反馈。 */
    @Test fun pendingProbeDoesNotCountAsFailedAndManualSoundCheckStillApplies() {
        val device = CallDeviceReadiness(emptyList(), CallNotificationBlock.None, CallBatteryPolicy.values().first())
        val state = CallRuntimeState(prepared = true, shellConnected = true)
        val ok = CallConfig(enabled = true)
        assertEquals(emptyList<CallSetupStep>(), callSetupMissing(ok, state, device, voiceReady = true).filter { it == CallSetupStep.Audio })
        assertEquals(listOf(CallSetupStep.Audio),
            callSetupMissing(ok.copy(audioCheckFailed = true), state, device, voiceReady = true).filter { it == CallSetupStep.Audio })
    }

    @Test fun failedAudioProbeIsVisibleUntilItRecoversOrHelperDisconnects() {
        val device = CallDeviceReadiness(emptyList(), CallNotificationBlock.None, CallBatteryPolicy.values().first())
        val config = CallConfig(enabled = true)
        fun missing(state: CallRuntimeState) = callSetupMissing(config, state, device, voiceReady = true)
        val reason = CallText.raw("Direct: telephony RX/TX unavailable; redirect: unavailable")
        val failed = CallRuntimeState(prepared = true, shellConnected = true, audioReady = false, audioDetail = reason)
        assertEquals(listOf(CallSetupStep.Audio), missing(failed))
        assertEquals(reason, failed.audioProbeFailure)
        assertEquals(listOf(CallSetupStep.Helper), missing(failed.copy(shellConnected = false)))
        assertEquals(listOf(CallSetupStep.Phone), missing(failed.copy(prepared = false)))
        val ready = failed.copy(audioReady = true, audioDetail = CallText.raw("ready"))
        assertEquals(null, ready.audioProbeFailure)
        assertEquals(emptyList<CallSetupStep>(), missing(ready))
        assertEquals(listOf(CallSetupStep.Audio), callSetupMissing(config.copy(audioCheckFailed = true), ready, device, true))
    }
}
