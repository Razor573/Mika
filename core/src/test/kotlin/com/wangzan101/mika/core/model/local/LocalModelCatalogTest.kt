package com.wangzan101.mika.core.model.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalModelCatalogTest {
    @Test
    fun bundledDefaultsContainAllExpectedModelsWithAccurateMetadata() {
        val defaults = LocalModelCatalog.bundledDefaults()
        val byId = defaults.associateBy { it.id }

        val expectedIds = listOf(
            "whisper-tiny-int8",
            "whisper-base-int8",
            "dolphin-base-ctc-int8",
            "sensevoice-small-int8",
            "cohere-transcribe-2-nano-int8",
            "parakeet-tdt-0.6b-int8",
            "gemma-3-1b-it-int4",
            "gemma-3n-e2b-it-int4",
        )
        assertEquals(expectedIds.size, defaults.size)
        for (id in expectedIds) {
            assertTrue("Missing model $id", id in byId)
        }

        val whisperTiny = byId.getValue("whisper-tiny-int8")
        assertEquals(75, whisperTiny.sizeMb)
        assertEquals(0.5, whisperTiny.ramGb, 0.001)
        assertEquals(DeviceSuitability.WeakPhoneFriendly, whisperTiny.suitability)
        assertTrue(whisperTiny.recommendedForWeakPhones)
        assertEquals(LocalModelRole.Stt, whisperTiny.role)

        val gemma1b = byId.getValue("gemma-3-1b-it-int4")
        assertEquals(550, gemma1b.sizeMb)
        assertEquals(1.5, gemma1b.ramGb, 0.001)
        assertEquals(".litertlm", gemma1b.format)
        assertEquals(LocalModelRole.Llm, gemma1b.role)
        assertTrue(gemma1b.recommendedForWeakPhones)

        val gemma3n = byId.getValue("gemma-3n-e2b-it-int4")
        assertEquals(1600, gemma3n.sizeMb)
        assertEquals(3.0, gemma3n.ramGb, 0.001)
        assertEquals(".litertlm", gemma3n.format)
        assertEquals(DeviceSuitability.MidRange, gemma3n.suitability)
        assertFalse(gemma3n.recommendedForWeakPhones)
    }

    @Test
    fun parsesJsonArrayAndWrappedModelsObject() {
        val json = """
            {
              "models": [
                {
                  "id": "whisper-tiny-int8",
                  "name": "Whisper Tiny",
                  "family": "whisper",
                  "role": "stt",
                  "format": "onnx",
                  "sizeMb": 75,
                  "ramGb": 0.5,
                  "languages": ["en", "az"],
                  "suitability": "weak_phone",
                  "downloadUrl": "https://example.com/tiny.tar.bz2",
                  "sha256": "abc123",
                  "license": "MIT",
                  "summary": "Tiny STT"
                },
                {
                  "id": "gemma-3n-e2b-it-int4",
                  "name": "Gemma 3n E2B",
                  "family": "gemma3n",
                  "role": "llm",
                  "format": ".litertlm",
                  "size_mb": 1600,
                  "ram_gb": 3.0,
                  "languages": ["en", "ru"],
                  "suitability": "mid_range",
                  "download_url": "https://example.com/gemma.litertlm",
                  "sha256": "def456",
                  "license": "Gemma",
                  "summary": "Mid-range LLM"
                }
              ]
            }
        """.trimIndent()

        val parsed = LocalModelCatalog.parse(json)
        assertEquals(2, parsed.size)
        assertEquals("whisper-tiny-int8", parsed[0].id)
        assertTrue(parsed[0].recommendedForWeakPhones)
        assertEquals(listOf("en", "az"), parsed[0].languages)

        assertEquals("gemma-3n-e2b-it-int4", parsed[1].id)
        assertEquals(LocalModelRole.Llm, parsed[1].role)
        assertEquals(1600, parsed[1].sizeMb)
        assertFalse(parsed[1].recommendedForWeakPhones)
    }
}
