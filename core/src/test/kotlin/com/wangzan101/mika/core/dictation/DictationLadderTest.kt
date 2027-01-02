package com.wangzan101.mika.core.dictation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DictationLadderTest {
    private val sampleAudio = shortArrayOf(1, 2, 3, 4)

    @Test
    fun hardBlocksWhenPaused() = runTest {
        var called = false
        val ladder = DictationLadder(
            engines = mapOf(
                DictationTier.MlKitGenAi to DictationEngine { _, _, _ ->
                    called = true
                    "hello"
                },
            ),
            isPaused = { true },
        )

        try {
            ladder.transcribe(sampleAudio)
            fail("Expected IllegalStateException when paused")
        } catch (e: IllegalStateException) {
            assertEquals("mika_paused", e.message)
        }
        assertFalse(called)
    }

    @Test
    fun executesInDefaultOrderWithGooglePreferred() = runTest {
        val visited = mutableListOf<DictationTier>()
        val engines = mapOf(
            DictationTier.MlKitGenAi to DictationEngine { _, _, _ ->
                visited += DictationTier.MlKitGenAi
                throw RuntimeException("mlkit unavailable")
            },
            DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                visited += DictationTier.CloudGoogle
                throw RuntimeException("gemini 503")
            },
            DictationTier.CloudGroq to DictationEngine { _, _, _ ->
                visited += DictationTier.CloudGroq
                "   "
            },
            DictationTier.LocalOnDevice to DictationEngine { _, _, onPartial ->
                visited += DictationTier.LocalOnDevice
                onPartial("hel")
                "  hello world  "
            },
            DictationTier.AndroidRecognizer to DictationEngine { _, _, _ ->
                visited += DictationTier.AndroidRecognizer
                "should not run"
            },
        )

        val partials = mutableListOf<String>()
        val ladder = DictationLadder(engines = engines)
        val result = ladder.transcribe(sampleAudio, language = "en", onPartial = { partials += it })

        assertEquals("hello world", result.text)
        assertEquals(DictationTier.LocalOnDevice, result.tier)
        assertEquals("en", result.language)
        assertEquals(listOf("hel"), partials)
        assertEquals(
            listOf(
                DictationTier.MlKitGenAi,
                DictationTier.CloudGoogle,
                DictationTier.CloudGroq,
                DictationTier.LocalOnDevice,
            ),
            visited,
        )
        assertEquals(4, result.attempts.size)
        assertFalse(result.attempts[0].ok)
        assertEquals("mlkit unavailable", result.attempts[0].error)
        assertEquals("empty_transcript", result.attempts[2].error)
        assertTrue(result.attempts[3].ok)
        assertNull(result.attempts[3].error)
    }

    @Test
    fun prefersGroqWhenConfigured() = runTest {
        val visited = mutableListOf<DictationTier>()
        val ladder = DictationLadder(
            engines = mapOf(
                DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                    visited += DictationTier.CloudGoogle
                    "from gemini"
                },
                DictationTier.CloudGroq to DictationEngine { _, _, _ ->
                    visited += DictationTier.CloudGroq
                    throw RuntimeException("groq rate limit")
                },
            ),
            preferredCloud = DictationTier.CloudGroq,
        )

        val result = ladder.transcribe(sampleAudio)
        assertEquals("from gemini", result.text)
        assertEquals(DictationTier.CloudGoogle, result.tier)
        assertEquals(listOf(DictationTier.CloudGroq, DictationTier.CloudGoogle), visited)
    }

    @Test
    fun cloudTimeoutFallsBackOnDevice() = runTest {
        var fakeTime = 1_000L
        val ladder = DictationLadder(
            engines = mapOf(
                DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                    delay(10_000L)
                    "too late"
                },
                DictationTier.CloudGroq to DictationEngine { _, _, _ ->
                    delay(10_000L)
                    "also late"
                },
                DictationTier.LocalOnDevice to DictationEngine { _, _, _ ->
                    fakeTime += 42L
                    "on device success"
                },
            ),
            cloudTimeoutMs = 500L,
            clock = { fakeTime },
        )

        val result = ladder.transcribe(sampleAudio)
        assertEquals("on device success", result.text)
        assertEquals(DictationTier.LocalOnDevice, result.tier)
        assertEquals(3, result.attempts.size)
        assertTrue(result.attempts[0].timedOut)
        assertFalse(result.attempts[0].ok)
        assertTrue(result.attempts[1].timedOut)
        assertFalse(result.attempts[1].ok)
        assertTrue(result.attempts[2].ok)
        assertEquals(42L, result.attempts[2].latencyMs)
    }

    @Test
    fun androidRecognizerWithoutCallbackTimesOut() = runTest {
        var cancelled = false
        val engine = DictationEngine { _, _, _ ->
            try { kotlinx.coroutines.awaitCancellation() } finally { cancelled = true }
        }
        val ladder = DictationLadder(mapOf(DictationTier.AndroidRecognizer to engine))
        try {
            ladder.transcribe(sampleAudio)
            fail("Expected a timeout")
        } catch (e: DictationException) {
            assertTrue(cancelled)
            assertTrue(e.attempts.single().timedOut)
            assertEquals(DictationTier.AndroidRecognizer, e.attempts.single().tier)
        }
    }

    @Test
    fun rethrowsCancellationException() = runTest {
        val ladder = DictationLadder(
            engines = mapOf(
                DictationTier.MlKitGenAi to DictationEngine { _, _, _ ->
                    throw CancellationException("user cancelled")
                },
                DictationTier.AndroidRecognizer to DictationEngine { _, _, _ ->
                    "should never be reached"
                },
            ),
        )

        try {
            ladder.transcribe(sampleAudio)
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun throwsDictationExceptionWhenAllTiersFail() = runTest {
        val ladder = DictationLadder(
            engines = mapOf(
                DictationTier.CloudGoogle to DictationEngine { _, _, _ -> "" },
                DictationTier.AndroidRecognizer to DictationEngine { _, _, _ ->
                    throw IllegalStateException("mic busy")
                },
            ),
        )

        try {
            ladder.transcribe(sampleAudio)
            fail("Expected DictationException")
        } catch (e: DictationException) {
            assertEquals(2, e.attempts.size)
            assertEquals(DictationTier.CloudGoogle, e.attempts[0].tier)
            assertEquals("empty_transcript", e.attempts[0].error)
            assertEquals(DictationTier.AndroidRecognizer, e.attempts[1].tier)
            assertEquals("mic busy", e.attempts[1].error)
        }
    }
}
