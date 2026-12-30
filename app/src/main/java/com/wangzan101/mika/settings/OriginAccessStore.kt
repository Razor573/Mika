package com.wangzan101.mika.settings

import android.content.Context
import android.content.SharedPreferences
import com.wangzan101.mika.core.self.AccessCapability
import com.wangzan101.mika.core.self.AccessOrigin
import com.wangzan101.mika.core.self.OriginAccessPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * SharedPreferences-backed store for [OriginAccessPolicy].
 *
 * Only explicit user overrides are persisted. Missing keys fall back to
 * [OriginAccessPolicy.DEFAULTS] so app upgrades never widen non-owner access.
 */
class OriginAccessStore(
    private val prefs: SharedPreferences,
) {
    private val _state = MutableStateFlow(loadPolicy())
    val state: StateFlow<OriginAccessPolicy> = _state.asStateFlow()

    fun policy(): OriginAccessPolicy = _state.value

    fun isEnabled(origin: AccessOrigin, capability: AccessCapability): Boolean =
        _state.value.capabilitiesFor(origin).isEnabled(capability)

    @Synchronized
    fun setEnabled(origin: AccessOrigin, capability: AccessCapability, enabled: Boolean) {
        prefs.edit().putBoolean(prefKey(origin, capability), enabled).apply()
        _state.value = _state.value.withToggle(origin, capability, enabled)
    }

    @Synchronized
    fun resetDefaults() {
        prefs.edit().clear().apply()
        _state.value = OriginAccessPolicy()
    }

    private fun loadPolicy(): OriginAccessPolicy {
        var policy = OriginAccessPolicy()
        for (origin in AccessOrigin.entries) {
            val defaults = OriginAccessPolicy.DEFAULTS.getValue(origin)
            for (capability in AccessCapability.entries) {
                val key = prefKey(origin, capability)
                if (prefs.contains(key)) {
                    policy = policy.withToggle(
                        origin = origin,
                        cap = capability,
                        enabled = prefs.getBoolean(key, defaults.isEnabled(capability)),
                    )
                }
            }
        }
        return policy
    }

    companion object {
        const val PREFS_NAME = "mika_origin_access"

        internal fun prefKey(origin: AccessOrigin, capability: AccessCapability): String =
            "${origin.id}.${capability.id}"

        @Volatile private var instance: OriginAccessStore? = null

        fun get(context: Context): OriginAccessStore = instance ?: synchronized(this) {
            val app = context.applicationContext
            instance ?: OriginAccessStore(
                app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
