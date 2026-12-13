package com.wangzan101.mika.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.core.cap.phone.OperatingPace
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.ui.AppPaceScreen
import com.wangzan101.mika.ui.components.PlainListTheme
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AppPaceScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val createdPrefs = mutableListOf<String>()

    private fun testFlags(initial: Map<String, OperatingPace> = emptyMap()): FeatureFlags {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "app_pace_ui_test_${UUID.randomUUID()}"
        createdPrefs.add(name)
        return FeatureFlags(context.getSharedPreferences(name, Context.MODE_PRIVATE)).also {
            it.setAppPaceOverrides(initial)
        }
    }

    @After
    fun tearDown() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        createdPrefs.forEach { context.deleteSharedPreferences(it) }
        createdPrefs.clear()
    }

    @Test
    fun showsLoadingBeforeDataArrivesThenEmptyState() {
        val flags = testFlags(emptyMap())
        val gate = CompletableDeferred<List<Pair<String, String>>>()

        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    AppPaceScreen(
                        global = OperatingPace.FAST,
                        flags = flags,
                        onBack = {},
                        loadApps = { gate.await() },
                    )
                }
            }
        }

        compose.onNodeWithTag("app-pace-loading").assertIsDisplayed()
        compose.onNodeWithTag("app-pace-empty").assertDoesNotExist()

        gate.complete(emptyList())
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("app-pace-empty").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("app-pace-empty").assertIsDisplayed()
        compose.onNodeWithTag("app-pace-add").assertIsDisplayed()
    }

    @Test
    fun addingNewAppHidesRemoveOptionAndSavesPickedPace() {
        val flags = testFlags(emptyMap())
        val installed = listOf(
            "com.example.zeta" to "ZetaApp",
            "com.example.alpha" to "AlphaApp",
        )

        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    AppPaceScreen(
                        global = OperatingPace.FAST,
                        flags = flags,
                        onBack = {},
                        loadApps = { installed },
                    )
                }
            }
        }

        compose.waitUntil(5_000) { compose.onAllNodesWithTag("app-pace-add").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("app-pace-add").performClick()

        compose.onNodeWithTag("app-pace-search").performTextInput("Alpha")
        compose.onNodeWithTag("app-pace-pick-com.example.alpha").assertIsDisplayed().performClick()

        compose.onNodeWithTag("app-pace-remove").assertDoesNotExist()
        compose.onNodeWithTag("app-pace-option-human").performClick()

        compose.waitUntil(5_000) { flags.appPaceOverrides() == mapOf("com.example.alpha" to OperatingPace.HUMAN) }
        compose.onNodeWithTag("app-pace-row-com.example.alpha").assertIsDisplayed()
    }

    @Test
    fun editingConfiguredAppRemovesImmediatelyWithoutConfirmation() {
        val flags = testFlags(mapOf("com.example.alpha" to OperatingPace.HUMAN))
        val installed = listOf("com.example.alpha" to "AlphaApp")

        compose.setContent {
            MikaTheme {
                PlainListTheme {
                    AppPaceScreen(
                        global = OperatingPace.FAST,
                        flags = flags,
                        onBack = {},
                        loadApps = { installed },
                    )
                }
            }
        }

        compose.waitUntil(5_000) { compose.onAllNodesWithTag("app-pace-row-com.example.alpha").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("app-pace-row-com.example.alpha").performClick()

        compose.onNodeWithTag("app-pace-remove").assertIsDisplayed().performClick()

        compose.waitUntil(5_000) { flags.appPaceOverrides().isEmpty() }
        compose.onNodeWithTag("app-pace-empty").assertIsDisplayed()
    }
}
