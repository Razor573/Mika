package com.wangzan101.mika.settings

import com.wangzan101.mika.core.search.DeepSeekSearch
import com.wangzan101.mika.core.search.DirectFetch
import com.wangzan101.mika.core.search.FallbackFetch
import com.wangzan101.mika.core.search.OllamaSearch
import com.wangzan101.mika.core.search.ExaSearch
import com.wangzan101.mika.core.search.SearxngSearch
import com.wangzan101.mika.core.search.WebSearch
import com.wangzan101.mika.core.search.WebSearchProvider
import com.wangzan101.mika.core.search.WebSearchResult
import com.wangzan101.mika.core.search.YouSearch
import com.wangzan101.mika.settings.FeatureFlagsCapsuleTest.MemoryPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchSettingsTest {
    private val identityCipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain
        override fun decrypt(data: ByteArray) = data
    }

    private fun settings(
        prefs: MemoryPrefs = MemoryPrefs(),
        groundingStatus: () -> GroundingStatus = { GroundingStatus() },
        googleSearch: () -> WebSearch? = { null },
    ) = WebSearchSettings(prefs, identityCipher, groundingStatus, googleSearch)

    @Test fun freshInstallIsOffAndPicksYou() {
        val config = settings().get()
        assertFalse(config.enabled)
        assertEquals(WebSearchProvider.You, config.provider)
        assertNull(settings().service())
    }

    @Test fun youWorksWithoutAKey() {
        val prefs = MemoryPrefs()
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.You))
        assertTrue(settings(prefs).service() is YouSearch)
    }

    @Test fun configuredSaysWhetherAServiceWouldBeGiven() {
        val prefs = MemoryPrefs()
        assertFalse(settings(prefs).configured())
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.You))
        assertTrue(settings(prefs).configured())
        // Google 还要主模型此刻能用 grounding
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.Google, grounding = GroundingStatus(available = true)))
        assertFalse(settings(prefs).configured())
        assertNull(settings(prefs).service())
        assertTrue(settings(prefs, groundingStatus = { GroundingStatus(available = true) }).configured())
    }

    @Test fun eachProviderKeepsItsOwnKey() {
        val prefs = MemoryPrefs()
        settings(prefs).set(
            WebSearchConfig(
                true, WebSearchProvider.Exa,
                mapOf(
                    WebSearchProvider.You to WebSearchEntry(apiKey = "you-key"),
                    WebSearchProvider.Exa to WebSearchEntry(apiKey = "exa-key"),
                    WebSearchProvider.Jina to WebSearchEntry(apiKey = "jina-key"),
                ),
            ),
        )
        val back = settings(prefs).get()
        assertEquals("you-key", back.entries[WebSearchProvider.You]!!.apiKey)
        assertEquals("exa-key", back.current.apiKey)
        assertEquals("jina-key", back.entries[WebSearchProvider.Jina]!!.apiKey)
        assertFalse(prefs.getString("api_key_encrypted_exa", null)!!.contains("exa-key"))
        assertTrue(settings(prefs).service() is ExaSearch)
    }

    @Test(expected = IllegalArgumentException::class)
    fun jinaCannotBeSavedWithoutAKey() {
        settings().set(WebSearchConfig(true, WebSearchProvider.Jina))
    }

    @Test(expected = IllegalArgumentException::class)
    fun exaCannotBeSavedWithoutAKeyEvenWhenOff() {
        settings().set(WebSearchConfig(false, WebSearchProvider.Exa, mapOf(WebSearchProvider.Exa to WebSearchEntry(apiKey = " "))))
    }

    @Test fun deepSeekUsesOnlyItsKey() {
        val prefs = MemoryPrefs()
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.DeepSeek, mapOf(WebSearchProvider.DeepSeek to WebSearchEntry(apiKey = "deepseek-key"))))
        assertTrue(settings(prefs).service() is DeepSeekSearch)
        assertEquals("deepseek-key", settings(prefs).get().entries[WebSearchProvider.DeepSeek]!!.apiKey)
    }

    @Test fun ollamaSearchesAndReadsPagesThroughOllamaFirst() {
        val prefs = MemoryPrefs()
        // 没开或选的别家:读网页直接取
        assertTrue(settings(prefs).fetch() is DirectFetch)
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.Ollama, mapOf(WebSearchProvider.Ollama to WebSearchEntry(apiKey = "ollama-key"))))
        assertTrue(settings(prefs).service() is OllamaSearch)
        assertTrue(settings(prefs).fetch() is FallbackFetch)
        settings(prefs).set(settings(prefs).get().copy(enabled = false))
        assertTrue(settings(prefs).fetch() is DirectFetch)
    }

    @Test(expected = IllegalArgumentException::class)
    fun ollamaCannotBeSavedWithoutAKey() {
        settings().set(WebSearchConfig(true, WebSearchProvider.Ollama))
    }

    @Test(expected = IllegalArgumentException::class)
    fun deepSeekCannotBeSavedWithoutAKey() {
        settings().set(WebSearchConfig(true, WebSearchProvider.DeepSeek))
    }

    @Test fun searxngUsesTheInstanceAndNoKey() {
        val prefs = MemoryPrefs()
        settings(prefs).set(WebSearchConfig(true, WebSearchProvider.SearXNG, mapOf(WebSearchProvider.SearXNG to WebSearchEntry("https://searx.example.org"))))
        assertTrue(settings(prefs).service() is SearxngSearch)
        assertEquals("https://searx.example.org", settings(prefs).get().current.endpoint)
    }

    @Test(expected = IllegalArgumentException::class)
    fun enabledSearxngNeedsAnAddress() {
        settings().set(WebSearchConfig(true, WebSearchProvider.SearXNG))
    }

    @Test fun anUnknownStoredProviderFallsBackSafely() {
        val prefs = MemoryPrefs()
        prefs.edit().putBoolean("enabled", true).putString("provider", "gone").commit()
        assertEquals(WebSearchProvider.You, settings(prefs).get().provider)
        assertFalse(settings(prefs).configured())
        assertNull(settings(prefs).service())
    }

    @Test fun legacyEndpointWithoutProviderNeverEnablesAnotherService() {
        val prefs = MemoryPrefs()
        prefs.edit().putBoolean("enabled", true).putString("endpoint", "https://example.com/search").commit()
        val search = settings(prefs)
        assertFalse(search.get().enabled)
        assertNull(search.service())
        search.set(search.get().copy(enabled = true))
        assertTrue(search.service() is YouSearch)
    }

    @Test fun freshInstallWithGroundingAvailableDefaultsOffAndPicksGoogle() {
        val fakeSearch = object : WebSearch {
            override suspend fun search(query: String, count: Int) = WebSearchResult.Success(emptyList())
        }
        val s = settings(
            groundingStatus = { GroundingStatus(available = true, providerName = "Gemini") },
            googleSearch = { fakeSearch },
        )
        val config = s.get()
        assertFalse(config.enabled)
        assertEquals(WebSearchProvider.Google, config.provider)
        assertTrue(config.grounding.available)
        assertNull(config.problem)
        assertNull(s.service())
    }

    @Test fun googleGroundingSavesAndCreatesServiceWhenAvailable() {
        val prefs = MemoryPrefs()
        val fakeSearch = object : WebSearch {
            override suspend fun search(query: String, count: Int) = WebSearchResult.Success(emptyList())
        }
        val status = GroundingStatus(available = true, providerName = "Gemini")
        val s = settings(prefs, groundingStatus = { status }, googleSearch = { fakeSearch })
        s.set(WebSearchConfig(enabled = true, provider = WebSearchProvider.Google, grounding = status))

        val loaded = s.get()
        assertTrue(loaded.enabled)
        assertEquals(WebSearchProvider.Google, loaded.provider)
        assertNull(loaded.problem)
        assertSame(fakeSearch, s.service())
    }

    @Test(expected = IllegalArgumentException::class)
    fun googleGroundingCannotBeSavedEnabledWhenUnavailable() {
        val unavailable = GroundingStatus(available = false, providerName = "LM Studio")
        settings(groundingStatus = { unavailable }).set(
            WebSearchConfig(enabled = true, provider = WebSearchProvider.Google, grounding = unavailable),
        )
    }

    @Test fun googleGroundingUnavailableReportsProblemAndNeverFallsBackToOtherProviders() {
        val prefs = MemoryPrefs()
        var available = true
        val fakeSearch = object : WebSearch {
            override suspend fun search(query: String, count: Int) = WebSearchResult.Success(emptyList())
        }
        val s = settings(
            prefs,
            groundingStatus = { GroundingStatus(available = available, providerName = if (available) "Gemini" else "LM Studio") },
            googleSearch = { fakeSearch },
        )
        s.set(WebSearchConfig(enabled = true, provider = WebSearchProvider.Google, grounding = GroundingStatus(true, "Gemini")))
        assertSame(fakeSearch, s.service())

        // Simulate switching the main model to an unsupported provider (e.g. local LM Studio).
        available = false
        val loaded = s.get()
        assertTrue(loaded.enabled)
        assertEquals(WebSearchProvider.Google, loaded.provider)
        assertFalse(loaded.grounding.available)
        assertEquals(WebSearchProvider.Problem.UnsupportedProvider, loaded.problem)
        assertNull(s.service())

        // Turning off search can still be saved when Google grounding is unavailable.
        s.set(loaded.copy(enabled = false))
        assertFalse(s.get().enabled)
        assertNull(s.get().problem)
    }
}
