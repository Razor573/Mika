package com.wangzan101.mika.task

import com.wangzan101.mika.settings.DeviceDirectoryStore
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest
import org.junit.Assert.*
import org.junit.Test

class DeviceFolderPathTest {
    private val canonical = DeviceDirectoryStore(FeatureFlagsCapsuleTest.MemoryPrefs())::canonical
    private val roots = listOf(
        FolderRoot("/storage/emulated/0/Download", "/folders/dl"),
        FolderRoot("/storage/emulated/0/Download/QQ", "/folders/qq"),
    )

    @Test fun devicePathsMapIntoTheInnermostGrant() {
        assertEquals("/folders/dl", folderPathFor("/sdcard/Download", roots, canonical))
        assertEquals("/folders/dl/a/b.pdf", folderPathFor("/storage/emulated/0/Download/a/b.pdf", roots, canonical))
        assertEquals("/folders/qq/x.txt", folderPathFor("/sdcard/Download/QQ/x.txt", roots, canonical))
    }

    @Test fun pathsOutsideEveryGrantGoToTheHelper() {
        assertNull(folderPathFor("/sdcard/Download2/a", roots, canonical))
        assertNull(folderPathFor("/sdcard/DCIM", roots, canonical))
    }
}
