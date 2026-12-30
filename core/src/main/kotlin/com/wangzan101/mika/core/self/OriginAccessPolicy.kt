package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunSpec
import kotlinx.serialization.Serializable

enum class AccessOrigin(val id: String) {
    ExternalMcp("external_mcp"),
    Trigger("trigger"),
    GuestChat("guest_chat"),
    ReadOnly("read_only"),
}

enum class AccessCapability(val id: String) {
    NormalTasks("normal_tasks"),
    PhoneControl("phone_control"),
    SettingsRead("settings_read"),
    SettingsWrite("settings_write"),
    DiagnosticsRead("diagnostics_read"),
    FileAccess("file_access"),
}

@Serializable
data class OriginCapabilitySet(
    val normalTasks: Boolean,
    val phoneControl: Boolean,
    val settingsRead: Boolean,
    val settingsWrite: Boolean,
    val diagnosticsRead: Boolean,
    val fileAccess: Boolean,
) {
    fun isEnabled(cap: AccessCapability): Boolean = when (cap) {
        AccessCapability.NormalTasks -> normalTasks
        AccessCapability.PhoneControl -> phoneControl
        AccessCapability.SettingsRead -> settingsRead
        AccessCapability.SettingsWrite -> settingsWrite
        AccessCapability.DiagnosticsRead -> diagnosticsRead
        AccessCapability.FileAccess -> fileAccess
    }

    fun withCapability(cap: AccessCapability, enabled: Boolean): OriginCapabilitySet = when (cap) {
        AccessCapability.NormalTasks -> copy(normalTasks = enabled)
        AccessCapability.PhoneControl -> copy(phoneControl = enabled)
        AccessCapability.SettingsRead -> copy(settingsRead = enabled)
        AccessCapability.SettingsWrite -> copy(settingsWrite = enabled)
        AccessCapability.DiagnosticsRead -> copy(diagnosticsRead = enabled)
        AccessCapability.FileAccess -> copy(fileAccess = enabled)
    }

    fun enabledSet(): Set<AccessCapability> =
        AccessCapability.entries.filterTo(LinkedHashSet()) { isEnabled(it) }

    fun disabledSet(): Set<AccessCapability> =
        AccessCapability.entries.filterTo(LinkedHashSet()) { !isEnabled(it) }
}

data class EffectiveOriginAccess(
    val isOwner: Boolean,
    val origin: AccessOrigin?,
    val grants: Set<AccessCapability>,
    val denials: Set<AccessCapability>,
) {
    val normalTasks: Boolean get() = AccessCapability.NormalTasks in grants
    val phoneControl: Boolean get() = AccessCapability.PhoneControl in grants
    val settingsRead: Boolean get() = AccessCapability.SettingsRead in grants
    val settingsWrite: Boolean get() = AccessCapability.SettingsWrite in grants
    val diagnosticsRead: Boolean get() = AccessCapability.DiagnosticsRead in grants
    val fileAccess: Boolean get() = AccessCapability.FileAccess in grants

    fun allows(cap: AccessCapability): Boolean = cap in grants
}

data class OriginAccessPolicy(
    val origins: Map<AccessOrigin, OriginCapabilitySet> = DEFAULTS,
) {
    fun capabilitiesFor(origin: AccessOrigin): OriginCapabilitySet =
        origins[origin] ?: DEFAULTS.getValue(origin)

    fun withToggle(origin: AccessOrigin, cap: AccessCapability, enabled: Boolean): OriginAccessPolicy =
        copy(origins = origins + (origin to capabilitiesFor(origin).withCapability(cap, enabled)))

    fun classify(runSpec: RunSpec, conditionCheck: Boolean): AccessOrigin? =
        Companion.classify(runSpec, conditionCheck)

    fun resolve(runSpec: RunSpec, conditionCheck: Boolean): EffectiveOriginAccess {
        val origin = Companion.classify(runSpec, conditionCheck)
        val neverSettingsOrDiag = conditionCheck || runSpec.provenance.origin == RunOrigin.Child

        if (origin == null) {
            if (neverSettingsOrDiag) {
                val grants = ALL_CAPABILITIES - SETTINGS_AND_DIAG_CAPABILITIES
                return EffectiveOriginAccess(
                    isOwner = false,
                    origin = null,
                    grants = grants,
                    denials = SETTINGS_AND_DIAG_CAPABILITIES,
                )
            }
            return EffectiveOriginAccess(
                isOwner = true,
                origin = null,
                grants = ALL_CAPABILITIES,
                denials = emptySet(),
            )
        }

        val capSet = capabilitiesFor(origin)
        val rawGrants = capSet.enabledSet()
        val rawDenials = capSet.disabledSet()
        return if (neverSettingsOrDiag) {
            EffectiveOriginAccess(
                isOwner = false,
                origin = origin,
                grants = rawGrants - SETTINGS_AND_DIAG_CAPABILITIES,
                denials = rawDenials + SETTINGS_AND_DIAG_CAPABILITIES,
            )
        } else {
            EffectiveOriginAccess(
                isOwner = false,
                origin = origin,
                grants = rawGrants,
                denials = rawDenials,
            )
        }
    }

    companion object {
        private val ALL_CAPABILITIES: Set<AccessCapability> = AccessCapability.entries.toSet()

        private val SETTINGS_AND_DIAG_CAPABILITIES: Set<AccessCapability> = setOf(
            AccessCapability.SettingsRead,
            AccessCapability.SettingsWrite,
            AccessCapability.DiagnosticsRead,
        )

        val DEFAULTS: Map<AccessOrigin, OriginCapabilitySet> = mapOf(
            AccessOrigin.ExternalMcp to OriginCapabilitySet(
                normalTasks = true,
                phoneControl = true,
                settingsRead = false,
                settingsWrite = false,
                diagnosticsRead = false,
                fileAccess = true,
            ),
            AccessOrigin.Trigger to OriginCapabilitySet(
                normalTasks = true,
                phoneControl = true,
                settingsRead = false,
                settingsWrite = false,
                diagnosticsRead = false,
                fileAccess = true,
            ),
            AccessOrigin.GuestChat to OriginCapabilitySet(
                normalTasks = true,
                phoneControl = false,
                settingsRead = false,
                settingsWrite = false,
                diagnosticsRead = false,
                fileAccess = false,
            ),
            AccessOrigin.ReadOnly to OriginCapabilitySet(
                normalTasks = true,
                phoneControl = false,
                settingsRead = false,
                settingsWrite = false,
                diagnosticsRead = false,
                fileAccess = true,
            ),
        )

        fun classify(runSpec: RunSpec, conditionCheck: Boolean): AccessOrigin? {
            if (runSpec.guest) return AccessOrigin.GuestChat
            if (conditionCheck || runSpec.readOnly) return AccessOrigin.ReadOnly
            if (runSpec.provenance.origin == RunOrigin.Mcp) return AccessOrigin.ExternalMcp
            if (!runSpec.provenance.ownerTask) return AccessOrigin.GuestChat
            if (runSpec.provenance.origin == RunOrigin.Trigger ||
                runSpec.provenance.attendance == Attendance.Unattended
            ) {
                return AccessOrigin.Trigger
            }
            return null
        }
    }
}
