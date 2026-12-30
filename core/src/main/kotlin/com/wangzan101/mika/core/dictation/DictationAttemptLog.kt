package com.wangzan101.mika.core.dictation

import com.wangzan101.mika.core.model.takeWhole
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.workspace.AtomicFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class DictationAttemptRecord(
    val timestampMs: Long,
    val tier: String,
    val detectedLanguage: String = "unknown",
    val sttLatencyMs: Long = 0L,
    val cleanupLatencyMs: Long = 0L,
    val totalLatencyMs: Long = 0L,
    val cleanupOutcome: String = "off",
    val gateRejected: String? = null,
    val error: String? = null,
    val transcriptPreview: String? = null,
)

class DictationAttemptStore(
    private val file: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun record(entry: DictationAttemptRecord, storeTranscript: Boolean = false) {
        val sanitized = entry.copy(
            error = entry.error?.let { Redactor.text(it).takeWhole(MAX_TEXT_CHARS) },
            transcriptPreview = if (storeTranscript) {
                entry.transcriptPreview?.let { Redactor.text(it).takeWhole(MAX_TEXT_CHARS) }
            } else {
                null
            },
        )
        val cap = maxEntries.coerceAtLeast(1)
        synchronized(lock) {
            val next = (loadLocked() + sanitized).takeLast(cap)
            file.parentFile?.mkdirs()
            AtomicFiles.write(
                target = file,
                text = json.encodeToString(LIST_SERIALIZER, next),
                durable = true,
                move = AtomicFiles.Move.AtomicThenRename,
                fallback = AtomicFiles.Fallback.WriteDirect,
            )
        }
    }

    fun recent(limit: Int = DEFAULT_MAX_ENTRIES): List<DictationAttemptRecord> {
        if (limit <= 0) return emptyList()
        synchronized(lock) {
            return loadLocked().asReversed().take(limit)
        }
    }

    private fun loadLocked(): List<DictationAttemptRecord> {
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString(LIST_SERIALIZER, raw) }
            .getOrDefault(emptyList())
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 20
        private const val MAX_TEXT_CHARS: Int = 160
        private val LIST_SERIALIZER = ListSerializer(DictationAttemptRecord.serializer())
    }
}
