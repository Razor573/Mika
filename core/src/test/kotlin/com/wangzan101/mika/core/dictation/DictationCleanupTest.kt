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

        val es = cleanup.deterministicLightClean("este hola mundo")
        assertEquals("Hola mundo", es)
    }

    @Test
    fun rawLevelOrOffProviderReturnsRawUnchanged() = runTest {
        var llmCalled = false
        val rawResult = cleanup.clean(
            raw = "um hello raw",
            level = CleanupLevel.Raw,
            provider = CleanupProvider.Vertex,
            llmCall = { _, _ ->
                llmCalled = true
                "Hello raw."
            },
        )
        assertEquals("um hello raw", rawResult.text)
        assertFalse(rawResult.fellBackToRaw)
        assertFalse(llmCalled)

        val offResult = cleanup.clean(
            raw = "um hello off",
            level = CleanupLevel.Full,
            provider = CleanupProvider.Off,
            llmCall = { _, _ ->
                llmCalled = true
                "Hello off."
            },
        )
        assertEquals("um hello off", offResult.text)
        assertFalse(offResult.fellBackToRaw)
        assertFalse(llmCalled)
    }

    @Test
    fun nullLlmCallUsesDeterministicLightClean() = runTest {
        val result = cleanup.clean(
            raw = "um send message to mika",
            level = CleanupLevel.Light,
            provider = CleanupProvider.LocalGemma,
            dictionaryTerms = listOf("Mika"),
            llmCall = null,
        )

        assertEquals("Send message to Mika", result.text)
        assertEquals(CleanupProvider.Off, result.providerUsed)
        assertFalse(result.fellBackToRaw)
        assertNull(result.rejectionReason)
    }

    @Test
    fun llmOutputAcceptedWhenPassingSafetyGates() = runTest {
        var capturedSystem = ""
        val result = cleanup.clean(
            raw = "meet at 3 actually make it 4 with mika",
            level = CleanupLevel.Full,
            provider = CleanupProvider.Vertex,
            language = "en",
            dictionaryTerms = listOf("Mika"),
            llmCall = { system, _ ->
                capturedSystem = system
                "Meet at 4 with Mika."
            },
        )

        assertTrue(capturedSystem.contains("en"))
        assertTrue(capturedSystem.contains("Mika"))
        assertEquals("Meet at 4 with Mika.", result.text)
        assertEquals(CleanupProvider.Vertex, result.providerUsed)
        assertFalse(result.fellBackToRaw)
        assertNull(result.rejectionReason)
    }

    @Test
    fun llmOutputRejectedBySafetyGatesFallsBackToRaw() = runTest {
        val raw = "do not pay 500 dollars"
        val result = cleanup.clean(
            raw = raw,
            level = CleanupLevel.Full,
            provider = CleanupProvider.Groq,
            llmCall = { _, _ -> "Pay 500 dollars." },
        )

        assertEquals(raw, result.text)
        assertTrue(result.fellBackToRaw)
        assertEquals("negation_flipped", result.rejectionReason)
    }

    @Test
    fun llmErrorFallsBackToRawAndRethrowsCancellation() = runTest {
        val raw = "hello world"
        val errResult = cleanup.clean(
            raw = raw,
            level = CleanupLevel.Full,
            provider = CleanupProvider.LocalGemma,
            llmCall = { _, _ -> throw RuntimeException("oom") },
        )
        assertEquals(raw, errResult.text)
        assertTrue(errResult.fellBackToRaw)
        assertTrue(errResult.rejectionReason!!.startsWith("llm_error:"))

        try {
            cleanup.clean(
                raw = raw,
                level = CleanupLevel.Full,
                provider = CleanupProvider.Vertex,
                llmCall = { _, _ -> throw CancellationException("cancelled") },
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }
}
