package com.wangzan101.mika.about

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fork guard: disable upstream's 3db8acd auto-update and sidebar update button so the fork
 * never fetches upstream builds in the background or prompts from the chat drawer.
 * Fork updates are manual-only and strictly restricted to Razor573/Mika releases.
 */
internal object ForkUpdateGuard {
    const val AUTO_UPDATE_ENABLED = false
    const val SIDEBAR_UPDATE_BUTTON_ENABLED = false

    fun allowAutoFetch(release: ReleaseInfo?): Boolean = AUTO_UPDATE_ENABLED && release?.apkUrl != null

    fun allowSidebarUpdate(release: ReleaseInfo?): Boolean = SIDEBAR_UPDATE_BUTTON_ENABLED && release != null
}

/** 自动下载复用更新任务；在 fork 中由 [ForkUpdateGuard] 禁用，不后台拉取更新包。 */
internal class AutomaticUpdates(context: Context, private val updater: ApkUpdater) {
    private val prefs = context.getSharedPreferences("automatic-updates", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(ForkUpdateGuard.AUTO_UPDATE_ENABLED)
    val enabled = _enabled.asStateFlow()
    private val _ready = MutableStateFlow<ReleaseInfo?>(null)
    val ready = _ready.asStateFlow()
    private var dismissedUrl: String? = null

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("enabled", false).apply()
        _enabled.value = false
        _ready.value = null
    }

    /** Fork guard: auto-update is disabled and never auto-fetches on Wi-Fi. */
    fun willFetch(release: ReleaseInfo): Boolean =
        ForkUpdateGuard.allowAutoFetch(release) && enabled.value && release.apkUrl != dismissedUrl

    fun dismiss(release: ReleaseInfo) {
        dismissedUrl = release.apkUrl
        if (_ready.value?.apkUrl == dismissedUrl) _ready.value = null
    }

    suspend fun watch(updates: StateFlow<UpdateState>) {
        // Fork guard: inert no-op so background auto-download never runs.
        _ready.value = null
    }
}
