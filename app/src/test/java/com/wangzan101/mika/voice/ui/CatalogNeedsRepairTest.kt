package com.wangzan101.mika.voice.ui

import com.wangzan101.mika.voice.model.VoiceCatalogError
import com.wangzan101.mika.voice.model.VoiceCatalogSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录已迁移却读不出来时，会写目录的语音页都先去修复（#1650 只做了朗读页，其余五页用同一个判定）。 */
class CatalogNeedsRepairTest {
    @Test fun onlyAMigratedCatalogThatCannotBeReadNeedsRepair() {
        val ready = VoiceCatalogSnapshot(legacyMigrationComplete = true)
        assertFalse(catalogNeedsRepair(ready))
        assertTrue(catalogNeedsRepair(ready.copy(error = VoiceCatalogError.ReadFailed)))
        assertTrue(catalogNeedsRepair(ready.copy(error = VoiceCatalogError.UnsupportedSchema)))
        // 还没迁移：旧设置说了算，页面照常画
        assertFalse(catalogNeedsRepair(ready.copy(error = VoiceCatalogError.ReadFailed, legacyMigrationComplete = false)))
    }

    @Test fun readAloudAndTheOtherVoicePagesShareOneDecision() {
        val broken = VoiceCatalogSnapshot(legacyMigrationComplete = true, error = VoiceCatalogError.ReadFailed)
        assertEquals(ReadAloudDestination.Repair, readAloudDestination(broken))
        assertTrue(catalogNeedsRepair(broken))
    }
}
