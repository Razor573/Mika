package com.wangzan101.mika.core.dictation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DictationCleanupTest {
    private val cleanup = DictationCleanup()

    @Test
    fun deterministicLightCleanStripsMultilingualFillersAndAppliesDictionaryCasing() {
        val en = cleanup.deterministicLightClean(
            "um, hello   uh   mika on   sherpaonnx",
            dictionaryTerms = listOf("Mika", "SherpaOnnx"),
        )
        assertEquals("Hello Mika on SherpaOnnx", en)

        val ru = cleanup.deterministicLightClean("ээ ну типа привет мир")
        assertEquals("Привет мир", ru)

        val az = cleanup.deterministicLightClean("şey salam baki", dictionaryTerms = listOf("Baki"))
        assertEquals("Salam Baki", az)

        val es = cleanup.deterministicLightClean("compra este libro")
        assertEquals("Compra este libro", es)
    }

    @Test
    fun cleanupPromptHasNoTargetLanguageInstructionAndCoversSelfCorrections() {
        val prompt = cleanup.buildCleanupPrompt(dictionaryTerms = listOf("Mika", "SherpaOnnx"))
        assertFalse(prompt.contains("Keep the output in language", ignoreCase = true))
        assertTrue(prompt.contains("exact spoken language", ignoreCase = true))
        assertTrue(prompt.contains("never translate", ignoreCase = true))
        assertTrue(prompt.contains("mixed-language", ignoreCase = true))
        assertTrue(prompt.contains("never add new content", ignoreCase = true))
        assertTrue(prompt.contains("xeyr"))
        assertTrue(prompt.contains("bağışlayın"))
        assertTrue(prompt.contains("подожди"))
        assertTrue(prompt.contains("perdón"))
        assertTrue(prompt.contains("Mika"))
        assertTrue(prompt.contains("SherpaOnnx"))
    }

    @Test
    fun offProviderOrBlankInputReturnsRawUnchanged() = runTest {
        var llmCalled = false
        val offResult = cleanup.clean(
            raw = "um hello off",
            provider = CleanupProvider.Off,
            llmCall = { _, _ ->
                llmCalled = true
                "Hello off."
            },
        )
        assertEquals("um hello off", offResult.text)
        assertFalse(offResult.cleanupRan)
        assertFalse(offResult.fellBackToRaw)
        assertNull(offResult.gateName)
        assertFalse(llmCalled)

        val blankResult = cleanup.clean(
            raw = "   ",
            provider = CleanupProvider.Google,
            llmCall = { _, _ ->
                llmCalled = true
                "nope"
            },
        )
        assertEquals("   ", blankResult.text)
        assertEquals(CleanupProvider.Off, blankResult.providerUsed)
        assertFalse(blankResult.cleanupRan)
        assertFalse(blankResult.fellBackToRaw)
        assertNull(blankResult.gateName)
        assertFalse(llmCalled)
    }

    @Test
    fun nullLlmCallUsesDeterministicLightClean() = runTest {
        val result = cleanup.clean(
            raw = "um send message to mika",
            provider = CleanupProvider.Groq,
            dictionaryTerms = listOf("Mika"),
            llmCall = null,
        )

        assertEquals("Send message to Mika", result.text)
        assertEquals(CleanupProvider.Off, result.providerUsed)
        assertTrue(result.cleanupRan)
        assertFalse(result.fellBackToRaw)
        assertNull(result.rejectionReason)
        assertNull(result.gateName)
    }

    @Test
    fun llmOutputAcceptedWhenPassingSafetyGates() = runTest {
        var capturedSystem = ""
        val result = cleanup.clean(
            raw = "meet at 3 actually make it 4 with mika",
            provider = CleanupProvider.Google,
            dictionaryTerms = listOf("Mika"),
            llmCall = { system, _ ->
                capturedSystem = system
                "Meet at 4 with Mika."
            },
        )

        assertFalse(capturedSystem.contains("Keep the output in language", ignoreCase = true))
        assertTrue(capturedSystem.contains("Mika"))
        assertEquals("Meet at 4 with Mika.", result.text)
        assertEquals(CleanupProvider.Google, result.providerUsed)
        assertTrue(result.cleanupRan)
        assertFalse(result.fellBackToRaw)
        assertNull(result.rejectionReason)
        assertNull(result.gateName)
    }

    @Test
    fun llmOutputRejectedBySafetyGatesFallsBackToRaw() = runTest {
        val raw = "do not pay 500 dollars"
        val result = cleanup.clean(
            raw = raw,
            provider = CleanupProvider.Groq,
            llmCall = { _, _ -> "Pay 500 dollars." },
        )

        assertEquals(raw, result.text)
        assertTrue(result.cleanupRan)
        assertTrue(result.fellBackToRaw)
        assertEquals("negation_flipped", result.rejectionReason)
        assertEquals("negation_flipped", result.gateName)
    }

    @Test
    fun llmErrorFallsBackToRawAndRethrowsCancellation() = runTest {
        val raw = "hello world"
        val errResult = cleanup.clean(
            raw = raw,
            provider = CleanupProvider.Groq,
            llmCall = { _, _ -> throw RuntimeException("rate limited") },
        )
        assertEquals(raw, errResult.text)
        assertFalse(errResult.cleanupRan)
        assertTrue(errResult.fellBackToRaw)
        assertTrue(errResult.rejectionReason!!.startsWith("llm_error:"))
        assertNull(errResult.gateName)

        try {
            cleanup.clean(
                raw = raw,
                provider = CleanupProvider.Google,
                llmCall = { _, _ -> throw CancellationException("cancelled") },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }
}
