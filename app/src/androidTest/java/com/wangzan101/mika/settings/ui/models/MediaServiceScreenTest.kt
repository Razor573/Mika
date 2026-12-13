package com.wangzan101.mika.settings.ui.models

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wangzan101.mika.ChineseUi
import com.wangzan101.mika.settings.AesGcmKeyCipher
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.ImageModelSettings
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.VideoSettings
import com.wangzan101.mika.ui.theme.MikaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** 图片、视频模型页:添加一个自己的服务 → 自动选中 → 填模型 → 删掉。测完把两页的设置还原。 */
@RunWith(AndroidJUnit4::class)
class MediaServiceScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE)
    private val saved = mutableMapOf<String, String?>()
    private val keys = listOf("image_settings", "image_service_keys", "video_settings", "video_service_keys")

    @Before fun clear() {
        keys.forEach { saved[it] = prefs.getString(it, null) }
        prefs.edit().apply { keys.forEach(::remove) }.commit()
    }

    @After fun restore() {
        prefs.edit().apply { keys.forEach { k -> saved[k]?.let { putString(k, it) } ?: remove(k) } }.commit()
    }

    private fun store() = ProviderStore(tmp.root, AesGcmKeyCipher { error("Fixture has no API key") })

    @Test fun addingAnImageServiceSelectsItAndDeletingItGoesBackToNone() {
        compose.setContent { MikaTheme { ImageModelScreen(store(), onBack = {}) } }
        compose.onNodeWithTag("image-none").assertIsSelected()
        compose.onNodeWithTag("image-add-service").performClick()
        compose.onNodeWithTag("image-service-save").assertIsNotEnabled()
        compose.onNodeWithTag("image-service-url").performTextInput("https://relay.example.com/v1")
        compose.onNodeWithTag("image-service-key").performTextInput("sk-test")
        compose.onNodeWithTag("image-service-save").assertIsEnabled().performClick()

        compose.onNodeWithText("relay.example.com").assertIsDisplayed()
        compose.onNodeWithTag("image-model").performTextInput("flux")
        val settings = ImageModelSettings.get(context)
        val choice = settings.state.value.choice!!
        assertEquals("flux", choice.model)
        assertEquals("sk-test", settings.serviceKey(choice.providerId))

        compose.onNodeWithTag("image-service-delete").performScrollTo().performClick()
        compose.onNodeWithTag("image-none").assertIsSelected()
        assertNull(ImageModelSettings.get(context).state.value.choice)
    }

    @Test fun addingAVideoServiceSelectsItAndDeletingItGoesBackToNone() {
        compose.setContent { MikaTheme { VideoModelScreen(store(), onBack = {}) } }
        compose.onNodeWithTag("video-none").assertIsSelected()
        compose.onNodeWithTag("video-add-service").performClick()
        compose.onNodeWithTag("video-service-url").performTextInput("https://relay.example.com/v1")
        compose.onNodeWithTag("video-service-save").assertIsNotEnabled()
        compose.onNodeWithTag("video-service-key").performTextInput("sk-test")
        compose.onNodeWithTag("video-service-save").assertIsEnabled().performClick()

        compose.onNodeWithText("relay.example.com").assertIsDisplayed()
        compose.onNodeWithTag("video-test").assertIsNotEnabled()
        compose.onNodeWithTag("video-model").performTextInput("seedance")
        compose.onNodeWithTag("video-test").assertIsEnabled()
        val settings = VideoSettings.get(context)
        assertEquals("seedance", settings.state.value.choice!!.model)
        assertEquals("sk-test", settings.serviceKey(settings.state.value.choice!!.providerId))

        compose.onNodeWithTag("video-service-delete").performScrollTo().performClick()
        compose.onNodeWithTag("video-none").assertIsSelected()
        assertNull(VideoSettings.get(context).state.value.choice)
    }
}
