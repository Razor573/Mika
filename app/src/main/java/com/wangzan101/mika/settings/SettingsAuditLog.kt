package com.wangzan101.mika.settings

import android.content.Context
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.self.SettingsAuditEntry
import com.wangzan101.mika.core.self.SettingsAuditSink
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Local persistent audit trail for self-configuration changes (`files/settings/self-config-audit.json`).
 *
 * - Stores newest-first entries capped at [MAX_ENTRIES].
 * - Defense-in-depth secret exclusion: scrubs every text field through [Redactor.text] on write
 *   and never stores raw secret material.
 * - Designed as the structured foundation for Phase 2 self-debugging (`recent`, `forSetting`).
 */
class SettingsAuditLog(private val dir: File) : SettingsAuditSink {
    private val file = File(dir, FILE_NAME)
    private val _entries = MutableStateFlow(load())

    /** Live newest-first audit log for Settings UI and Phase 2 diagnostics. */
    val entries: StateFlow<List<SettingsAuditEntry>> = _entries.asStateFlow()

    @Synchronized
    override fun record(entry: SettingsAuditEntry) {
        val sanitized = entry.copy(
            oldValue = Redactor.text(entry.oldValue),
            newValue = Redactor.text(entry.newValue),
            note = Redactor.text(entry.note),
        )
        val next = (listOf(sanitized) + _entries.value).take(MAX_ENTRIES)
        persist(next)
        _entries.value = next
    }

    /** Most recent entries (newest first). */
    fun recent(limit: Int = 50): List<SettingsAuditEntry> =
        _entries.value.take(limit.coerceIn(1, MAX_ENTRIES))

    /** Recent entries for a specific setting ID (Phase 2 query helper). */
    fun forSetting(settingId: String, limit: Int = 20): List<SettingsAuditEntry> =
        _entries.value.filter { it.settingId.equals(settingId, ignoreCase = true) }.take(limit.coerceIn(1, MAX_ENTRIES))

    /** Manual user clear from Settings UI only. */
    @Synchronized
    fun clear() {
        runCatching { if (file.exists()) file.delete() }
        _entries.value = emptyList()
    }

    private fun load(): List<SettingsAuditEntry> {
        if (!file.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<List<SettingsAuditEntry>>(file.readText()).take(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun persist(list: List<SettingsAuditEntry>) {
        runCatching {
            dir.mkdirs()
            AtomicFiles.write(file, json.encodeToString(list), durable = false)
        }
    }

    companion object {
        const val FILE_NAME = "self-config-audit.json"
        const val MAX_ENTRIES = 500
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        @Volatile private var instance: SettingsAuditLog? = null

        fun get(context: Context): SettingsAuditLog = instance ?: synchronized(this) {
            instance ?: SettingsAuditLog(File(context.applicationContext.filesDir, "settings")).also { instance = it }
        }
    }
}
