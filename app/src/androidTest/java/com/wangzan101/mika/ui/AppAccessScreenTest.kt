package com.wangzan101.mika.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.cap.phone.a11y.launchableApps
import com.wangzan101.mika.core.device.access.AppCategory
import com.wangzan101.mika.core.device.access.AppClassification
import com.wangzan101.mika.settings.AppAccessStore
import com.wangzan101.mika.settings.ui.AppAccessScreen
import com.wangzan101.mika.ui.theme.MikaTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppAccessScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private fun tempStore(corrupt: Boolean = false): AppAccessStore {
        val file = File(temp.root, "access.json")
        if (corrupt) file.writeText("{bad")
        return AppAccessStore(file)
    }

    @Test fun appAccessLoadsWithoutModelAndRecommendedCanBeCancelled() {
        compose.setContent { MikaTheme { AppAccessScreen(onBack = {}, classifyApps = false, store = tempStore()) } }
        compose.onNodeWithText("应用访问").assertIsDisplayed()
        compose.onNodeWithText("推荐禁用", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("推荐禁用金融交易应用").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("全部允许").performScrollTo().assertIsDisplayed()
    }

    @Test fun searchZeroMatchesShowsEmptyStateAndClears() {
        val store = tempStore()
        compose.setContent { MikaTheme { AppAccessScreen(onBack = {}, classifyApps = false, store = store) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("appaccess-loading").fetchSemanticsNodes().isEmpty() }

        compose.onNodeWithTag("appaccess-search").performScrollTo().performTextInput("__no_match_xyz__")
        compose.onNodeWithTag("appaccess-empty-search").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("没有匹配的应用").assertIsDisplayed()

        compose.onNodeWithTag("appaccess-empty-clear-search").performScrollTo().performClick()
        compose.onNodeWithTag("appaccess-empty-search").assertDoesNotExist()
    }

    @Test fun allowAllUnblocksImmediately() {
        val store = tempStore()
        store.setBlocked("com.example.bank", true)
        compose.setContent { MikaTheme { AppAccessScreen(onBack = {}, classifyApps = false, store = store) } }

        compose.onNodeWithTag("appaccess-allow-all").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(store.current().blocked.isEmpty())
    }

    @Test fun unavailableStoreResetsImmediately() {
        val store = tempStore(corrupt = true)
        assertFalse(store.current().available)
        compose.setContent { MikaTheme { AppAccessScreen(onBack = {}, classifyApps = false, store = store) } }

        compose.onNodeWithTag("appaccess-unavailable").assertIsDisplayed()
        compose.onNodeWithTag("appaccess-reset").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(store.current().available)
    }

    @Test fun categoryPickerHighlightsCurrentCategoryAndUpdates() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MikaApp
        val (pkg, _) = launchableApps(app.packageManager, app.packageName).firstOrNull() ?: return
        val store = tempStore()
        store.classify(mapOf(pkg to AppClassification(AppCategory.Finance, "Bank")))
        compose.setContent { MikaTheme { AppAccessScreen(onBack = {}, classifyApps = false, store = store) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("appaccess-row-$pkg").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("appaccess-row-$pkg").performScrollTo().performClick()
        compose.onNodeWithTag("appaccess-category-list").assertIsDisplayed()
        compose.onNodeWithTag("appaccess-category-finance").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("appaccess-category-productivity").performScrollTo().assertIsNotSelected().performClick()

        assertEquals(AppCategory.Productivity, store.current().classifications[pkg]?.category)
        assertEquals(true, store.current().classifications[pkg]?.manual)
    }
}
