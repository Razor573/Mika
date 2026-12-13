package com.wangzan101.mika.calls

import android.content.Context
import android.os.Build
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily

/**
 * 手机自带的通话录音、AI 通话助手这类功能会先占住通话音频(安卓同一时刻一般只让一方录通话),
 * Mika 就只通一个方向:听不到对方,或对方听不到 Mika。Mika 读不到别人占着通话音频,
 * 所以在设置页、疑似单向的通话记录和电话状态里提示用户关掉;认得出品牌时直接点名那几项设置。
 */
internal object CallAudioConflicts {
    enum class Vendor { GENERIC, XIAOMI }

    fun vendor(manufacturer: String? = Build.MANUFACTURER, brand: String? = Build.BRAND): Vendor =
        if (DeviceProfile.family(manufacturer, brand) == VendorFamily.Xiaomi) Vendor.XIAOMI else Vendor.GENERIC

    /** 这通电话像是只通了一个方向:通话音频中途断了、Mika 说了话却一次没听到对方说话,或 Mika 的声音没被电话收下。 */
    fun oneWay(record: CallRecord): Boolean {
        if (record.audioFailed) return true
        val r = record.audioReport ?: return false
        return (r.receivedAudioBytes > 0L && r.speechStarts == 0L) || (r.pipeWrittenBytes > 0L && r.deviceAcceptedBytes == 0L)
    }

    fun hint(context: Context, vendor: Vendor = vendor()): String {
        val generic = context.getString(R.string.calls_audio_conflict_hint)
        return when (vendor) {
            Vendor.XIAOMI -> generic + "\n" + context.getString(R.string.calls_audio_conflict_hint_xiaomi)
            Vendor.GENERIC -> generic
        }
    }
}
