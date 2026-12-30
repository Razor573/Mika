package com.wangzan101.mika.core.dictation

import com.wangzan101.mika.core.learn.memory.MemoryItem
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.core.learn.memory.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {
    private fun memoryItem(
        id: String,
        content: String,
        keywords: List<String>,
        status: MemoryStatus = MemoryStatus.active,
    ) = MemoryItem(
        id = id,
        kind = MemoryKind.fact,
        content = content,
        keywords = keywords,
        source = MemorySource(type = "user_said", atMs = 1_000L),
        status = status,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

    @Test
    fun seedsOnlyFromActiveMemoryAndSkipsStopwordsAndShortTokens() {
        val dict = PersonalDictionary()
        dict.addManual("Mika")

        dict.seedFromMemory(
            listOf(
                memoryItem(
                    id = "1",
                    content = "The user lives in Baku and works with LiteRT and GraphQL",
                    keywords = listOf("the", "az", "SherpaOnnx", "mika"),
                    status = MemoryStatus.active,
                ),
                memoryItem(
                    id = "2",
                    content = "Pending SecretProject should not be seeded",
                    keywords = listOf("PendingKeyword"),
                    status = MemoryStatus.pending,
                ),
            ),
        )

        val terms = dict.terms()
        assertTrue("Mika" in terms)
        assertTrue("SherpaOnnx" in terms)
        assertTrue("Baku" in terms)
        assertTrue("LiteRT" in terms)
        assertTrue("GraphQL" in terms)
        assertFalse("the" in terms)
        assertFalse("az" in terms)
        assertFalse("PendingKeyword" in terms)
        assertFalse("SecretProject" in terms)

        // Manual entry must not be overwritten by memory
        val mikaEntry = dict.entries().first { it.term == "Mika" }
        assertEquals(EntrySource.Manual, mikaEntry.source)
    }

    @Test
    fun manualAddAndRemoveWorkCaseInsensitively() {
        val dict = PersonalDictionary()
        dict.addManual("Azerbaijan")
        assertEquals(listOf("Azerbaijan"), dict.terms())

        dict.remove("azerbaijan")
        assertTrue(dict.terms().isEmpty())
    }

    @Test
    fun autoLearnRequiresTwoConfirmations() {
        val dict = PersonalDictionary()

        val first = dict.recordUserEdit(
            before = "open wisper settings",
            after = "open Whisper settings",
            foregroundPackage = "com.google.android.apps.messaging",
        )
        assertNull(first)
        assertFalse("Whisper" in dict.terms())

        val second = dict.recordUserEdit(
            before = "use wisper today",
            after = "use Whisper today",
            foregroundPackage = "com.google.android.apps.messaging",
        )
        assertEquals("Whisper", second)
        assertTrue("Whisper" in dict.terms())

        val entry = dict.entries().first { it.term == "Whisper" }
        assertEquals(EntrySource.AutoLearned, entry.source)
        assertEquals(2, entry.confirmations)
    }

    @Test
    fun blocksAutoLearnWhenPausedOrSensitiveAppOrSensitivePackage() {
        val dict = PersonalDictionary()

        assertNull(dict.recordUserEdit("open gema", "open Gemma", paused = true))
        assertNull(dict.recordUserEdit("open gema", "open Gemma", paused = true))
        assertTrue(dict.terms().isEmpty())

        assertNull(dict.recordUserEdit("open gema", "open Gemma", isSensitiveApp = true))
        assertNull(dict.recordUserEdit("open gema", "open Gemma", isSensitiveApp = true))
        assertTrue(dict.terms().isEmpty())

        val sensitivePackages = listOf(
            "com.revolut.revolut",
            "com.x8bit.bitwarden",
            "com.paypal.android.p2pmobile",
            "com.google.android.apps.authenticator2",
            "uk.co.hsbc.hsbcukmobilebanking",
            "com.wise.transfer",
        )
        for (pkg in sensitivePackages) {
            assertTrue("Expected sensitive: $pkg", PersonalDictionary.isSensitivePackage(pkg))
            assertNull(dict.recordUserEdit("open gema", "open Gemma", foregroundPackage = pkg))
        }
        assertTrue(dict.terms().isEmpty())
    }

    @Test
    fun ignoresDigitsMultiWordEditsAndPlainLowercaseWords() {
        val dict = PersonalDictionary()

        // Digits (e.g., OTPs / codes)
        assertNull(dict.recordUserEdit("code is 1234", "code is A1234"))
        assertNull(dict.recordUserEdit("code is 1234", "code is A1234"))

        // Multi-word change
        assertNull(dict.recordUserEdit("hello world now", "Hello Mika now"))
        assertNull(dict.recordUserEdit("hello world now", "Hello Mika now"))

        // Plain lowercase word
        assertNull(dict.recordUserEdit("eat aplle", "eat apple"))
        assertNull(dict.recordUserEdit("eat aplle", "eat apple"))

        assertTrue(dict.terms().isEmpty())
    }
}
