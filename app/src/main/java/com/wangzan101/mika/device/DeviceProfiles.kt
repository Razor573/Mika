package com.wangzan101.mika.device

import android.os.Build
import com.wangzan101.mika.core.device.DeviceProfile
import com.wangzan101.mika.core.device.VendorFamily
import java.util.concurrent.TimeUnit

/** 本机的 [DeviceProfile]:读 Build 字段和系统属性交给 core 判断,进程内只读一次。 */
object DeviceProfiles {
    private const val PROPERTY_TIMEOUT_MS = 500L

    /** 只看厂商、品牌,不读系统属性,主线程也能用。 */
    val family: VendorFamily by lazy { DeviceProfile.family(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT) }

    /** 带系统皮肤和版本的完整档案;首次要起 getprop 进程,在后台线程取。 */
    val current: DeviceProfile by lazy {
        DeviceProfile.resolve(Build.MANUFACTURER, Build.BRAND, Build.PRODUCT, Build.DISPLAY, Build.VERSION.INCREMENTAL, ::readProperty)
    }

    private fun readProperty(name: String): String? = runCatching {
        val process = ProcessBuilder("/system/bin/getprop", name).start()
        try {
            if (!process.waitFor(PROPERTY_TIMEOUT_MS, TimeUnit.MILLISECONDS) || process.exitValue() != 0) return@runCatching null
            process.inputStream.bufferedReader().use { it.readLine() }
        } finally {
            process.destroy()
        }
    }.getOrNull()
}
