package com.wangzan101.mika.settings

import android.content.Context
import android.content.SharedPreferences
import java.util.WeakHashMap
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.*

/**
 * A folder the user added with the system folder picker. [allowed] entries are pushed to the phone helper's
 * read policy; [description] is search guidance the model may fill in. Entries from older versions may be unallowed.
 */
data class DeviceDirectory(
    val path: String, val name: String, val description: String, val source: String,
    val allowed: Boolean = false, val includeSubdirectories: Boolean = false,
)

data class AuthorizedDeviceDirectory(val path: String, val includeSubdirectories: Boolean)
data class DeviceDirectoryAuthorizationSnapshot(val revision: Long, val directories: List<AuthorizedDeviceDirectory>)

class DeviceDirectoryStore(private val prefs: SharedPreferences, private val userId: Int = 0) {
    private val syncState = synchronized(lock) { syncStates.getOrPut(prefs) { MutableStateFlow<Long?>(null) } }

    fun directories(): List<DeviceDirectory> = synchronized(lock) { read().first }

    /** An atomic, persisted policy snapshot. Only explicitly authorized entries are included. */
    fun authorizationSnapshot(): DeviceDirectoryAuthorizationSnapshot = synchronized(lock) {
        val (items, revision) = read()
        DeviceDirectoryAuthorizationSnapshot(revision, items.filter { it.allowed }.map {
            AuthorizedDeviceDirectory(it.path, it.includeSubdirectories)
        })
    }

    /** Process-local acknowledgement; null means no bridge has confirmed a policy. */
    fun syncedRevision() = syncState.asStateFlow()

    /** Call only after the bridge has applied this revision. Returns false for an outdated snapshot. */
    fun acknowledgeSynced(revision: Long): Boolean = synchronized(lock) {
        if (read().second != revision) return@synchronized false
        syncState.value = revision
        true
    }

    /** Call when the bridge is disconnected or its applied policy is unknown. */
    fun clearSync() = synchronized(lock) { syncState.value = null }

    fun changes() = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == KEY) trySend(directories())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        send(directories())
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    /** The user picked [path] in the system folder picker: save it as readable, subfolders included. */
    fun add(path: String, name: String) = synchronized(lock) {
        val clean = path.trim().trimEnd('/')
        require(validPath(clean)) { "Not a shared-storage folder" }
        require(name.isNotBlank())
        val (current, revision) = read()
        val existing = current.firstOrNull { canonical(it.path) == canonical(clean) }
        val item = DeviceDirectory(existing?.path ?: clean, name.trim().take(100), existing?.description.orEmpty(), "user",
            allowed = true, includeSubdirectories = true)
        val next = if (existing == null) { require(current.size < 32); current + item } else current.map { if (it === existing) item else it }
        writeIfChanged(current, next, revision)
    }

    /** True when [path] is in this user's shared storage, the only place the phone helper reads. */
    fun accepts(path: String) = validPath(path.trim().trimEnd('/'))

    /** `/sdcard` is an alias of `/storage/emulated/<user>`; compare paths in this form. */
    fun canonical(path: String): String {
        val p = path.trimEnd('/')
        return if (p == "/sdcard" || p.startsWith("/sdcard/")) "/storage/emulated/$userId" + p.removePrefix("/sdcard") else p
    }

    fun setAuthorization(path: String, allowed: Boolean, includeSubdirectories: Boolean) = synchronized(lock) {
        val (current, revision) = read()
        require(current.any { it.path == path }) { "Directory not found" }
        require(!allowed || validPath(path)) { "Invalid directory path" }
        val next = current.map { if (it.path == path) it.copy(allowed = allowed, includeSubdirectories = allowed && includeSubdirectories) else it }
        writeIfChanged(current, next, revision)
    }

    /** A model can only annotate an existing path, never add or change one. */
    fun updateDescription(path: String, description: String): DeviceDirectory = synchronized(lock) {
        require(description.length <= 1000)
        val (current, revision) = read()
        val existing = current.firstOrNull { it.path == path } ?: throw NoSuchElementException("Directory hint not found")
        val updated = existing.copy(description = description.trim(), source = "mika")
        writeIfChanged(current, current.map { if (it.path == path) updated else it }, revision)
        updated
    }

    fun remove(path: String) = synchronized(lock) {
        val (current, revision) = read()
        writeIfChanged(current, current.filterNot { it.path == path }, revision)
    }

    private fun validPath(path: String): Boolean {
        val shared = "/storage/emulated/$userId"
        return path.length in 1..1024 && '\u0000' !in path &&
            path.split('/').drop(1).none { it.isEmpty() || it == "." || it == ".." } &&
            (path == "/sdcard" || path.startsWith("/sdcard/") || path == shared || path.startsWith("$shared/"))
    }

    private fun read(): Pair<List<DeviceDirectory>, Long> {
        check(prefs !in failedWrites) { "Directory settings could not be saved; restart to reload them" }
        val saved = prefs.getString(KEY, null) ?: return emptyList<DeviceDirectory>() to 0L
        val root = Json.parseToJsonElement(saved)
        // Phase 1 stored a bare array, with no grants and no revision.
        if (root !is JsonArray) {
            val schema = root.jsonObject["schemaVersion"]?.jsonPrimitive?.int ?: 1
            check(schema == 1) { "Unsupported directory settings schema" }
        }
        val entries = if (root is JsonArray) root else root.jsonObject.getValue("directories").jsonArray
        val revision = if (root is JsonArray) 0L else root.jsonObject.getValue("revision").jsonPrimitive.long
        require(revision >= 0)
        return entries.map {
            val o = it.jsonObject
            DeviceDirectory(o.getValue("path").jsonPrimitive.content, o.getValue("name").jsonPrimitive.content,
                o.getValue("description").jsonPrimitive.content, o.getValue("source").jsonPrimitive.content,
                root !is JsonArray && (o["allowed"]?.jsonPrimitive?.boolean ?: false),
                root !is JsonArray && (o["includeSubdirectories"]?.jsonPrimitive?.boolean ?: false))
        } to revision
    }

    private fun writeIfChanged(current: List<DeviceDirectory>, next: List<DeviceDirectory>, revision: Long) {
        if (current == next) return
        check(revision < Long.MAX_VALUE) { "Directory revision exhausted" }
        val data = buildJsonObject {
            put("schemaVersion", 1)
            put("revision", revision + 1)
            put("directories", buildJsonArray {
                next.forEach { d -> add(buildJsonObject {
                    put("path", d.path); put("name", d.name); put("description", d.description); put("source", d.source)
                    put("allowed", d.allowed); put("includeSubdirectories", d.includeSubdirectories)
                }) }
            })
        }
        // Invalidate before commit: listeners can run during commit. A failed commit may still
        // have changed SharedPreferences in memory, so fail closed until the process reloads.
        syncState.value = null
        val committed = try {
            prefs.edit().putString(KEY, data.toString()).commit()
        } catch (e: Exception) {
            failedWrites.add(prefs)
            throw IllegalStateException("Could not save directory settings", e)
        }
        if (!committed) {
            failedWrites.add(prefs)
            throw IllegalStateException("Could not save directory settings")
        }
    }

    companion object {
        private const val KEY = "directories"
        private val lock = Any()
        private val syncStates = WeakHashMap<SharedPreferences, MutableStateFlow<Long?>>()
        private val failedWrites = java.util.Collections.newSetFromMap(WeakHashMap<SharedPreferences, Boolean>())
        fun get(context: Context) = DeviceDirectoryStore(
            context.applicationContext.getSharedPreferences("device_directory_hints", Context.MODE_PRIVATE),
            android.os.Process.myUid() / 100000,
        )
    }
}
