package com.wangzan101.mika.settings

import org.junit.Assert.*
import org.junit.Test

class DeviceDirectoryStoreTest {
    @Test fun pickedFolderIsSavedReadableWithSubfolders() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val store = DeviceDirectoryStore(prefs)
        assertTrue(store.directories().isEmpty())
        store.add("/storage/emulated/0/Download/QQ/", "QQ")
        val saved = DeviceDirectoryStore(prefs).directories().single()
        assertEquals(DeviceDirectory("/storage/emulated/0/Download/QQ", "QQ", "", "user", allowed = true, includeSubdirectories = true), saved)
        assertEquals(listOf(AuthorizedDeviceDirectory("/storage/emulated/0/Download/QQ", true)), store.authorizationSnapshot().directories)
        val updated = store.updateDescription(saved.path, "Received files")
        assertEquals("mika", updated.source)
        store.remove(saved.path)
        assertTrue(DeviceDirectoryStore(prefs).directories().isEmpty())
    }

    @Test fun pickingAnOldUnauthorizedFolderAuthorizesTheSameEntry() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """{"schemaVersion":1,"revision":3,"directories":[{"path":"/sdcard/Documents","name":"Documents","description":"docs","source":"preset","allowed":false,"includeSubdirectories":false}]}""").commit()
        val store = DeviceDirectoryStore(prefs)
        // The picker reports /storage/emulated/0/…; /sdcard is the same folder.
        store.add("/storage/emulated/0/Documents", "Documents")
        val entry = store.directories().single()
        assertEquals("/sdcard/Documents", entry.path)
        assertEquals("docs", entry.description)
        assertTrue(entry.allowed && entry.includeSubdirectories)
        assertEquals(4L, store.authorizationSnapshot().revision)
    }

    @Test fun onlyThisUsersSharedStorageIsSaved() {
        val store = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertTrue(store.accepts("/storage/emulated/0/DCIM"))
        assertTrue(store.accepts("/sdcard/Documents"))
        for (path in listOf("/storage/1234-5678/DCIM", "/storage/emulated/10/Documents", "/data/private", "/sdcard/../private")) {
            assertFalse(path, store.accepts(path))
            assertThrows(IllegalArgumentException::class.java) { store.add(path, "x") }
        }
        assertEquals("/storage/emulated/0/Download", store.canonical("/sdcard/Download/"))
    }

    @Test fun migrationAuthorizationAndRevisionSurviveReload() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """[{"path":"/sdcard/Old","name":"Old","description":"hint","source":"user","allowed":true}]""").commit()
        val store = DeviceDirectoryStore(prefs)
        assertEquals(0L, store.authorizationSnapshot().revision)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        store.setAuthorization("/sdcard/Old", true, true)
        val snapshot = DeviceDirectoryStore(prefs).authorizationSnapshot()
        assertEquals(1L, snapshot.revision)
        assertEquals(listOf(AuthorizedDeviceDirectory("/sdcard/Old", true)), snapshot.directories)
        store.updateDescription("/sdcard/Old", "updated")
        assertEquals(snapshot.directories, store.authorizationSnapshot().directories)
        store.setAuthorization("/sdcard/Old", false, true)
        assertTrue(store.authorizationSnapshot().directories.isEmpty())
        store.setAuthorization("/sdcard/Old", true, false)
        assertEquals(listOf(AuthorizedDeviceDirectory("/sdcard/Old", false)), store.authorizationSnapshot().directories)
    }

    @Test fun schemaVersionIsWrittenAndUnknownVersionsFailClosed() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        prefs.edit().putString("directories", """{"revision":7,"directories":[]}""").commit()
        val store = DeviceDirectoryStore(prefs)
        assertEquals(7L, store.authorizationSnapshot().revision)
        store.add("/sdcard/New", "New")
        assertTrue(prefs.getString("directories", null)!!.contains("\"schemaVersion\":1"))
        prefs.edit().putString("directories", """{"schemaVersion":2,"revision":9,"directories":[]}""").commit()
        assertThrows(IllegalStateException::class.java) { store.authorizationSnapshot() }
        assertThrows(IllegalStateException::class.java) { store.add("/sdcard/X", "X") }
    }

    @Test fun syncAcknowledgementRequiresCurrentRevision() {
        val store = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())
        store.add("/sdcard/Download", "Download")
        assertNull(store.syncedRevision().value)
        val old = store.authorizationSnapshot().revision
        assertTrue(store.acknowledgeSynced(old))
        store.setAuthorization("/sdcard/Download", true, false)
        assertNull(store.syncedRevision().value)
        assertFalse(store.acknowledgeSynced(old))
        val current = store.authorizationSnapshot().revision
        assertTrue(store.acknowledgeSynced(current))
        store.clearSync()
        assertNull(store.syncedRevision().value)
    }

    @Test fun concurrentStoresDoNotLoseUpdates() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val first = DeviceDirectoryStore(prefs)
        val second = DeviceDirectoryStore(prefs)
        first.add("/sdcard/Download", "Download")
        first.add("/sdcard/Documents", "Documents")
        val threads = listOf(
            Thread { repeat(100) { first.updateDescription("/sdcard/Download", "download $it") } },
            Thread { repeat(100) { second.updateDescription("/sdcard/Documents", "documents $it") } },
        )
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals(202L, first.authorizationSnapshot().revision)
        assertEquals(listOf("download 99", "documents 99"), first.directories().map { it.description })
    }

    @Test fun failedCommitFailsClosedEvenIfPreferencesWereMutated() {
        val base = FeatureFlagsCapsuleTest.MemoryPrefs()
        val prefs = object : android.content.SharedPreferences by base {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = base.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
                        editor.putString(key, value)
                        return this
                    }
                    override fun commit(): Boolean { editor.commit(); return false }
                }
            }
        }
        val store = DeviceDirectoryStore(prefs)
        assertThrows(IllegalStateException::class.java) { store.add("/sdcard/Download", "Download") }
        assertThrows(IllegalStateException::class.java) { DeviceDirectoryStore(prefs).authorizationSnapshot() }
        assertNull(store.syncedRevision().value)
    }

    @Test fun modelCannotAddOrChangeDirectoryByEditingDescription() {
        val store = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())
        store.add("/sdcard/Download", "Download")
        val before = store.directories()
        assertThrows(NoSuchElementException::class.java) { store.updateDescription("/sdcard/unknown", "x") }
        assertEquals(before, store.directories())
    }
}
