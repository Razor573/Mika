package com.wangzan101.mika.settings.ui

import com.wangzan101.mika.core.device.access.AppAccessState
import com.wangzan101.mika.core.device.access.AppCategory
import com.wangzan101.mika.core.device.access.AppClassification
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAccessScreenLogicTest {
    @Test
    fun groupVisibleAppsTrimsQueryMatchesNameAndPackageAndOrdersCategories() {
        val apps = listOf(
            "com.example.chat" to "ChatHub",
            "com.example.bank" to "SafeBank",
            "com.example.notes" to "QuickNotes",
        )
        val classifications = mapOf(
            "com.example.chat" to AppClassification(AppCategory.Social),
            "com.example.bank" to AppClassification(AppCategory.Finance),
        )

        val all = groupVisibleApps(apps, classifications, "   ")
        assertEquals(listOf(AppCategory.Finance, AppCategory.Social, AppCategory.Unknown), all.map { it.category })
        assertEquals(listOf("com.example.bank"), all[0].apps.map { it.first })
        assertEquals(listOf("com.example.chat"), all[1].apps.map { it.first })
        assertEquals(listOf("com.example.notes"), all[2].apps.map { it.first })

        val byPackage = groupVisibleApps(apps, classifications, "  .BANK ")
        assertEquals(listOf(AppCategory.Finance), byPackage.map { it.category })
        assertEquals(listOf("com.example.bank" to "SafeBank"), byPackage.single().apps)

        val byLabel = groupVisibleApps(apps, classifications, "quicknotes")
        assertEquals(listOf(AppCategory.Unknown), byLabel.map { it.category })

        assertTrue(groupVisibleApps(apps, classifications, "nonexistent").isEmpty())
    }

    @Test
    fun resolveAppAccessListModeHandlesLoadingEmptyAndContentStates() {
        assertEquals(
            AppAccessListMode.Loading,
            resolveAppAccessListMode(loaded = false, hasApps = false, hasVisibleGroups = false, query = "", hasFailure = false),
        )
        assertEquals(
            AppAccessListMode.Content,
            resolveAppAccessListMode(loaded = true, hasApps = true, hasVisibleGroups = true, query = "", hasFailure = false),
        )
        assertEquals(
            AppAccessListMode.EmptySearch,
            resolveAppAccessListMode(loaded = true, hasApps = true, hasVisibleGroups = false, query = "bank", hasFailure = false),
        )
        assertEquals(
            AppAccessListMode.EmptyApps,
            resolveAppAccessListMode(loaded = true, hasApps = false, hasVisibleGroups = false, query = "   ", hasFailure = false),
        )
        assertNull(
            resolveAppAccessListMode(loaded = true, hasApps = false, hasVisibleGroups = false, query = "", hasFailure = true),
        )
    }

    @Test
    fun categoryHelpersDefaultToUnknownAndSkipRedundantManualSave() {
        val state = AppAccessState(
            classifications = mapOf(
                "com.example.ai" to AppClassification(AppCategory.Finance, "Payments", manual = false),
                "com.example.manual" to AppClassification(AppCategory.Productivity, "", manual = true),
            ),
        )
        assertEquals(AppCategory.Finance, currentCategoryFor(state, "com.example.ai"))
        assertEquals(AppCategory.Unknown, currentCategoryFor(state, "com.example.unclassified"))

        assertTrue(shouldSaveCategoryChange(null, AppCategory.Unknown))
        assertTrue(shouldSaveCategoryChange(state.classifications["com.example.ai"], AppCategory.Finance))
        assertTrue(shouldSaveCategoryChange(state.classifications["com.example.manual"], AppCategory.Other))
        assertFalse(shouldSaveCategoryChange(state.classifications["com.example.manual"], AppCategory.Productivity))
    }

    @Test
    fun formatFailureMessageIncludesDetailOnlyWhenNonBlank() {
        assertEquals("Couldn’t save", formatFailureMessage("Couldn’t save", null))
        assertEquals("Couldn’t save", formatFailureMessage("Couldn’t save", ""))
        assertEquals("Couldn’t save", formatFailureMessage("Couldn’t save", "   "))
        assertEquals("Couldn’t save — disk full", formatFailureMessage("Couldn’t save", "disk full"))
    }

    @Test
    fun classifierLanguageMapsChineseScriptsAndOtherLocales() {
        assertEquals("Simplified Chinese", classifierLanguage(Locale.SIMPLIFIED_CHINESE))
        assertEquals("Traditional Chinese", classifierLanguage(Locale.TRADITIONAL_CHINESE))
        assertEquals("English", classifierLanguage(Locale.ENGLISH))
    }

    @Test
    fun classifierLanguageUsesRegionOnlyForChineseWithoutScript() {
        assertEquals("English", classifierLanguage(Locale.forLanguageTag("en-HK")))
        assertEquals("Simplified Chinese", classifierLanguage(Locale.forLanguageTag("zh-Hans-HK")))
    }
}
