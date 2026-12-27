package com.wangzan101.mika.device

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock

/**
 * 「桌面」按系统的 HOME 意图认,不写死包名。问的事有两种,答案不一样,各用各的:
 * - [default]:用户现在用的那一个桌面。判「屏上这个是不是桌面」用它:设置等 App 也挂着 HOME(开机兜底页),全算进来会把它们当成桌面。
 * - [handlers]:所有接 HOME 的包。认「用户是从哪儿开出 App 的」「回没回桌面」用它:装了几个桌面的手机上哪个都算,多算一个设置不碍事。
 */
internal object HomeApps {
    private const val REFRESH_MS = 60_000L
    private val all = Refreshing<Set<String>>(REFRESH_MS, SystemClock::elapsedRealtime)

    private fun home() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

    /** 当前默认桌面的包;用户还没选默认(系统会弹选择器)时是选择器所在的包。每次现查。 */
    fun default(pm: PackageManager): String? =
        pm.resolveActivity(home(), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    /** 所有接 HOME 的包;查不到为空集。隔 [REFRESH_MS] 重查一次,新装、卸掉桌面后跟得上。 */
    fun handlers(pm: PackageManager): Set<String> = all.get {
        runCatching { pm.queryIntentActivities(home(), 0).mapNotNull { it.activityInfo?.packageName }.toSet() }.getOrDefault(emptySet())
    }
}

/** 记住一个查起来不便宜的值,过了 [ttlMs] 再用到时重查。 */
internal class Refreshing<T : Any>(private val ttlMs: Long, private val now: () -> Long) {
    private var value: T? = null
    private var at = 0L

    @Synchronized fun get(load: () -> T): T {
        val t = now()
        value?.takeIf { t - at < ttlMs }?.let { return it }
        return load().also { value = it; at = t }
    }
}
