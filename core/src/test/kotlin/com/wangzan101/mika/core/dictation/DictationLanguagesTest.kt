package com.wangzan101.mika.core.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DictationLanguagesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun catalogHasAllExpectedLanguagesWithUniqueCodesAndHonestTierSupport() {
        assertEquals(22, DictationLanguages.ALL.size)
        assertEquals(22, DictationLanguages.ALL.map { it.code }.distinct().size)

        val az = DictationLanguages.byCode("az")!!
        assertEquals("Azerbaijani", az.englishName)
        assertEquals("Azərbaycan dili", az.nativeName)
        assertTrue(DictationTierSupport.Google in az.supportedTiers)
        assertTrue(DictationTierSupport.Groq in az.supportedTiers)
        assertTrue(DictationTierSupport.Whisper in az.supportedTiers)
        assertTrue(DictationTierSupport.Dolphin in az.supportedTiers)
        assertTrue(DictationTierSupport.Android in az.supportedTiers)
        assertFalse(DictationTierSupport.SenseVoice in az.supportedTiers)
        assertFalse(DictationTierSupport.Parakeet in az.supportedTiers)

        val en = DictationLanguages.byCode("en")!!
        assertTrue(DictationTierSupport.SenseVoice in en.supportedTiers)
        assertTrue(DictationTierSupport.Parakeet in en.supportedTiers)
        assertFalse(DictationTierSupport.Dolphin in en.supportedTiers)

        val ru = DictationLanguages.byCode("ru")!!
        assertTrue(DictationTierSupport.Dolphin in ru.supportedTiers)
        assertTrue(DictationTierSupport.Parakeet in ru.supportedTiers)
        assertFalse(DictationTierSupport.SenseVoice in ru.supportedTiers)

        val es = DictationLanguages.byCode("es")!!
        assertTrue(DictationTierSupport.Parakeet in es.supportedTiers)
        assertFalse(DictationTierSupport.Dolphin in es.supportedTiers)
        assertFalse(DictationTierSupport.SenseVoice in es.supportedTiers)

        val yue = DictationLanguages.byCode("yue")!!
        assertTrue(DictationTierSupport.Dolphin in yue.supportedTiers)
        assertTrue(DictationTierSupport.SenseVoice in yue.supportedTiers)
        assertFalse(DictationTierSupport.Whisper in yue.supportedTiers)

        assertTrue(DictationLanguages.isSupported("AZ"))
        assertFalse(DictationLanguages.isSupported("klingon"))
        assertNull(DictationLanguages.byCode("klingon"))
    }

    @Test
    fun parsesLanguageListAndReportsInvalidCodes() {
        assertEquals(
            listOf("az", "en", "ru", "es"),
            DictationLanguages.parseLanguageList("az,en,ru,es"),
        )
        assertEquals(
            listOf("az", "en", "ru", "es"),
            DictationLanguages.parseLanguageList("  AZ, en   ru,az, bogus, ES  "),
        )
        assertEquals(
            listOf("bogus", "xx"),
            DictationLanguages.invalidCodes("az, bogus, en, xx, BOGUS,  "),
        )
        assertTrue(DictationLanguages.invalidCodes("az,en,ru,es").isEmpty())
    }

    @Test
    fun computesOfflineTiersAndMissingOfflineModelWarnings() {
        val selected = listOf("az", "en", "ru", "es", "yue")

        // SenseVoice only covers en and yue among these.
        assertEquals(
            emptySet<DictationTierSupport>(),
            DictationLanguages.offlineTiersFor("az", setOf("sense_voice")),
        )
        assertEquals(
            setOf(DictationTierSupport.SenseVoice),
            DictationLanguages.offlineTiersFor("en", setOf("sense_voice")),
        )
        assertEquals(
            listOf("az", "ru", "es"),
            DictationLanguages.languagesMissingOfflineModel(selected, setOf("sense_voice")).map { it.code },
        )

        // Whisper covers az, en, ru, es, but NOT yue.
        assertEquals(
            listOf("yue"),
            DictationLanguages.languagesMissingOfflineModel(selected, setOf("whisper")).map { it.code },
        )

        // Whisper + Dolphin covers all 5.
        assertTrue(
            DictationLanguages.languagesMissingOfflineModel(selected, setOf("whisper", "dolphin")).isEmpty(),
        )
    }

    @Test
    fun detectLanguageHintForLogCoversScriptsAndDiacritics() {
        assertEquals("unknown", DictationLanguages.detectLanguageHintForLog(""))
        assertEquals("unknown", DictationLanguages.detectLanguageHintForLog("   "))
        assertEquals("az", DictationLanguages.detectLanguageHintForLog("Salam, beş alma istərdim"))
        assertEquals("ru", DictationLanguages.detectLanguageHintForLog("Привет, мир"))
        assertEquals("ar", DictationLanguages.detectLanguageHintForLog("مرحبا بالعالم"))
        assertEquals("ar", DictationLanguages.detectLanguageHintForLog("سلام دنیا"))
        assertEquals("zh", DictationLanguages.detectLanguageHintForLog("你好世界"))
        assertEquals("es", DictationLanguages.detectLanguageHintForLog("¿Mañana vamos?"))
        assertEquals("en", DictationLanguages.detectLanguageHintForLog("Hello world"))
    }

    @Test
    fun attemptStoreCapsAtTwentyRedactsSecretsAndOmitsTranscriptByDefault() {
        val file = File(tempFolder.root, "dictation/attempts.json")
        val store = DictationAttemptStore(file, maxEntries = 20)

        for (i in 1..25) {
            store.record(
                DictationAttemptRecord(
                    timestampMs = i.toLong(),
                    tier = "google",
                    detectedLanguage = "en",
                    sttLatencyMs = 100L + i,
                    totalLatencyMs = 120L + i,
                    error = if (i == 25) "fail Bearer secret-token-value-12345" else null,
                    transcriptPreview = "message $i sk-super-secret-api-key-999999",
                ),
            )
        }

        val recent = store.recent()
        assertEquals(20, recent.size)
        assertEquals(25L, recent.first().timestampMs)
        assertEquals(6L, recent.last().timestampMs)
        assertFalse(recent.first().error!!.contains("secret-token-value-12345"))
        assertTrue(recent.first().error!!.contains("***"))
        assertTrue(recent.all { it.transcriptPreview == null })

        // Opt-in transcript preview is redacted and truncated at 160 chars without splitting surrogate pairs.
        val longText = "a".repeat(159) + "\uD83D\uDE00" + "tail sk-another-secret-key-1234567890"
        store.record(
            DictationAttemptRecord(
                timestampMs = 26L,
                tier = "groq",
                error = "err sk-error-secret-key-1234567890",
                transcriptPreview = longText,
            ),
            storeTranscript = true,
        )

        val reloaded = DictationAttemptStore(file, maxEntries = 20).recent(1).single()
        assertEquals(26L, reloaded.timestampMs)
        assertNotNull(reloaded.transcriptPreview)
        assertEquals("a".repeat(159), reloaded.transcriptPreview)
        assertFalse(reloaded.error!!.contains("sk-error-secret-key-1234567890"))
        assertTrue(reloaded.error!!.contains("***"))
    }
}
