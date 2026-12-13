package com.wangzan101.mika.files.ui

import com.wangzan101.mika.settings.DeviceDirectory
import com.wangzan101.mika.settings.DeviceDirectoryStore
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest
import org.junit.Assert.*
import org.junit.Test

class DeviceDirectoryRowsTest {
    private val canonical = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())::canonical
    private fun grant(uri: String, name: String, location: String?, available: Boolean = true, writable: Boolean = false) =
        FolderGrantInfo(uri, name, location, available, writable)
    private fun saved(path: String, name: String, allowed: Boolean = true, recursive: Boolean = true) =
        DeviceDirectory(path, name, "", "user", allowed, recursive)

    @Test fun pickedFolderIsOneReadableRowWithSubfolders() {
        val rows = directoryRows(
            listOf(grant("content://tree/qq", "QQ", "/storage/emulated/0/Download/QQ")),
            listOf(saved("/storage/emulated/0/Download/QQ", "QQ")), { false }, canonical,
        )
        assertEquals(listOf(DirectoryRow("QQ", "/storage/emulated/0/Download/QQ", true, true, false,
            "content://tree/qq", "/storage/emulated/0/Download/QQ")), rows)
    }

    @Test fun grantsWithoutASavedPathAreListedAfterSavedFolders() {
        val rows = directoryRows(
            listOf(grant("content://tree/sd", "Card", null), grant("content://tree/docs", "Documents", "/storage/emulated/0/Documents")),
            listOf(saved("/sdcard/Documents", "Documents")), { false }, canonical,
        )
        assertEquals(listOf("Documents", "Card"), rows.map { it.name })
        assertTrue(rows.all { it.readable && it.recursive })
        assertEquals(listOf("/sdcard/Documents", null), rows.map { it.savedPath })
    }

    @Test fun onlyAFailedGrantShowsAsUnreadable() {
        val rows = directoryRows(
            listOf(grant("content://tree/gone", "Gone", "/storage/emulated/0/Gone", available = false)),
            listOf(
                saved("/sdcard/Gone", "Gone"),
                saved("/sdcard/Helper", "Helper"),
                saved("/sdcard/Off", "Off", allowed = false, recursive = false),
                saved("/sdcard/NoHelper", "NoHelper"),
            ),
            { it == "/sdcard/Helper" }, canonical,
        )
        assertEquals(mapOf("Gone" to false, "Helper" to true, "Off" to false, "NoHelper" to false), rows.associate { it.name to it.readable })
        assertFalse(rows.single { it.name == "Off" }.recursive)
    }
}
