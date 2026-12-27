package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.core.self.SelfConfig
import com.wangzan101.mika.core.self.SettingEntry
import com.wangzan101.mika.core.self.SettingSnapshot
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.core.self.SettingsAuditSink
import com.wangzan101.mika.core.self.SettingsRegistry

/**
 * Unified app-side implementation of [SelfConfig] backed by a single [SettingsRegistry].
 *
 * - [SelfConfigImpl.full] wires every audited Mika settings store, provider (including Vertex AI),
 *   MCP server, scheduled task, Pause Mika state, toggle, channel, voice/call config, and local
 *   audit log ([SettingsAuditLog]).
 * - [SelfConfigImpl(flags)] remains available for lightweight unit tests that only need
 *   [FeatureFlags] settings.
 */
class SelfConfigImpl(
    private val registry: SettingsRegistry,
) : SelfConfig {

    constructor(
        deps: MikaSettingsDeps,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(buildRegistry(deps, clock))

    constructor(
        flags: FeatureFlags,
        audit: SettingsAuditSink? = null,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(buildRegistry(MikaSettingsDeps(flags = flags, audit = audit), clock))

    override fun categories(): List<String> = registry.categories()
    override fun list(category: String?): List<SettingSnapshot> = registry.list(category)
    override fun search(query: String, limit: Int): List<SettingSnapshot> = registry.search(query, limit)
    override fun get(id: String): SettingSnapshot? = registry.get(id)
    override fun apply(id: String, value: String, confirmed: Boolean, source: String): SettingWriteOutcome =
        registry.apply(id, value, confirmed, source)
    override fun recordConfirmationDenied(id: String, value: String, source: String) =
        registry.recordConfirmationDenied(id, value, source)
    override fun options(): List<SelfConfig.Option> = registry.options()
    override fun set(key: String, value: String): String? = registry.set(key, value)

    companion object {
        fun buildRegistry(
            deps: MikaSettingsDeps,
            clock: () -> Long = System::currentTimeMillis,
        ): SettingsRegistry = SettingsRegistry(
            entriesProvider = { allEntries(deps) },
            audit = deps.audit,
            clock = clock,
        )

        fun allEntries(deps: MikaSettingsDeps): List<SettingEntry> =
            buildModelsAndVoiceEntries(deps) + buildRuntimeEntries(deps)

        fun full(context: Context, currentRunKey: String? = null): SelfConfigImpl =
            SelfConfigImpl(MikaSettingsDeps.fromApp(context, currentRunKey))
    }
}
