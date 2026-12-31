package com.wangzan101.mika.core.model.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalModelCatalogTest {
    @Test
    fun bundledDefaultsContainAllExpectedModelsWithAccurateMetadata() {
        val defaults = LocalModelCatalog.bundledDefaults()
        val byId = defaults.associateBy { it.id }

        val expectedIds = listOf(
            "whisper-tiny-int8",
            "dolphin-base-ctc-int8",
            "sensevoice-small-int8",
            "whisper-base-int8",
            "parakeet-tdt-0.6b-v3-int8",
            "qwen3-0.6b-int4",
            "gemma-4-e2b-it",
            "tinyasr-vad",
            "tinyasr-tinylid",
            "tinyasr-en-ru-uk",
            "tinyasr-en-es-it-pt",
            "tinyasr-tr-az",
            "tinyasr-zh",
        )
        assertEquals(expectedIds.size, defaults.size)
        for (id in expectedIds) {
            assertTrue("Missing model $id", id in byId)
        }
        val errors = LocalModelCatalog.validateCatalog(defaults)
        assertTrue("Expected valid bundledDefaults, got: ${errors.joinToString("; ")}", errors.isEmpty())

        val whisperTiny = byId.getValue("whisper-tiny-int8")
        assertEquals(111, whisperTiny.sizeMb)
        assertEquals(0.5, whisperTiny.ramGb, 0.001)
        assertEquals("tar.bz2", whisperTiny.format)
        assertEquals(DeviceSuitability.WeakPhoneFriendly, whisperTiny.suitability)
        assertTrue(whisperTiny.recommendedForWeakPhones)
        assertEquals(LocalModelRole.Stt, whisperTiny.role)

        val senseVoice = byId.getValue("sensevoice-small-int8")
        assertEquals(155, senseVoice.sizeMb)
        assertEquals(DeviceSuitability.WeakPhoneFriendly, senseVoice.suitability)
        assertFalse(senseVoice.recommendedForWeakPhones)

        val qwen3 = byId.getValue("qwen3-0.6b-int4")
        assertEquals(328, qwen3.sizeMb)
        assertEquals(1.0, qwen3.ramGb, 0.001)
        assertEquals(".litertlm", qwen3.format)
        assertEquals(LocalModelRole.Llm, qwen3.role)
        assertTrue(qwen3.recommendedForWeakPhones)

        val gemma4 = byId.getValue("gemma-4-e2b-it")
        assertEquals(2367, gemma4.sizeMb)
        assertEquals(4.5, gemma4.ramGb, 0.001)
        assertEquals(".litertlm", gemma4.format)
        assertEquals(DeviceSuitability.Flagship, gemma4.suitability)
        assertFalse(gemma4.recommendedForWeakPhones)
    }

    @Test
    fun bundledAssetCatalogHasNoPlaceholdersAndValidUrls() {
        val catalogFile = File("../app/src/main/assets/local-models/catalog.json").takeIf { it.isFile }
            ?: File("app/src/main/assets/local-models/catalog.json")
        assertTrue("Could not locate catalog.json", catalogFile.isFile)

        val entries = LocalModelCatalog.parse(catalogFile.readText())
        assertTrue("Catalog must not be empty", entries.isNotEmpty())

        val errors = LocalModelCatalog.validateCatalog(entries)
        assertTrue("Catalog validation failed:\n${errors.joinToString("\n")}", errors.isEmpty())

        val ids = entries.map { it.id }.toSet()
        assertTrue("whisper-tiny-int8 must be present", "whisper-tiny-int8" in ids)
        assertTrue("qwen3-0.6b-int4 must be present", "qwen3-0.6b-int4" in ids)
        assertEquals("catalog.json and bundledDefaults() must match", LocalModelCatalog.bundledDefaults(), entries)
    }

    @Test
    fun validateCatalogRejectsPlaceholderSha256AndMalformedUrls() {
        val valid = LocalModelCatalog.bundledDefaults().first()

        assertTrue(LocalModelCatalog.validateEntry(valid).isEmpty())

        val leadingZeros = valid.copy(sha256 = "0".repeat(63) + "1")
        assertTrue(LocalModelCatalog.validateEntry(leadingZeros).isNotEmpty())

        val repeatedChar = valid.copy(sha256 = "a".repeat(64))
        assertTrue(LocalModelCatalog.validateEntry(repeatedChar).isNotEmpty())

        val sequential = valid.copy(sha256 = "0123456789abcdef".repeat(4))
        assertTrue(LocalModelCatalog.validateEntry(sequential).isNotEmpty())

        val shortHash = valid.copy(sha256 = "abc123")
        assertTrue(LocalModelCatalog.validateEntry(shortHash).isNotEmpty())

        val nonHex = valid.copy(sha256 = "g".repeat(64))
        assertTrue(LocalModelCatalog.validateEntry(nonHex).isNotEmpty())

        val uppercaseHex = valid.copy(sha256 = valid.sha256.uppercase())
        assertTrue(LocalModelCatalog.validateEntry(uppercaseHex).isNotEmpty())

        val httpUrl = valid.copy(downloadUrl = "http://example.com/model.tar.bz2")
        assertTrue(LocalModelCatalog.validateEntry(httpUrl).isNotEmpty())

        val malformedUrl = valid.copy(downloadUrl = "https://example.com/has space.tar.bz2")
        assertTrue(LocalModelCatalog.validateEntry(malformedUrl).isNotEmpty())

        val noHost = valid.copy(downloadUrl = "https:///only-path.tar.bz2")
        assertTrue(LocalModelCatalog.validateEntry(noHost).isNotEmpty())

        val noPath = valid.copy(downloadUrl = "https://example.com")
        assertTrue(LocalModelCatalog.validateEntry(noPath).isNotEmpty())

        val duplicateErrors = LocalModelCatalog.validateCatalog(listOf(valid, valid))
        assertTrue(duplicateErrors.any { "duplicate" in it })

        assertTrue(LocalModelCatalog.validateEntry(valid.copy(sizeMb = 0)).isNotEmpty())
        assertTrue(LocalModelCatalog.validateEntry(valid.copy(ramGb = 0.0)).isNotEmpty())
        assertTrue(LocalModelCatalog.validateEntry(valid.copy(languages = emptyList())).isNotEmpty())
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
                  "format": "tar.bz2",
                  "sizeMb": 111,
                  "ramGb": 0.5,
                  "languages": ["en", "az"],
                  "suitability": "weak_phone",
                  "downloadUrl": "https://example.com/tiny.tar.bz2",
                  "sha256": "c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1",
                  "license": "MIT",
                  "summary": "Tiny STT"
                },
                {
                  "id": "gemma-4-e2b-it",
                  "name": "Gemma 4 E2B",
                  "family": "gemma4",
                  "role": "llm",
                  "format": ".litertlm",
                  "size_mb": 2367,
                  "ram_gb": 4.5,
                  "languages": ["en", "ru"],
                  "suitability": "flagship",
                  "download_url": "https://example.com/gemma.litertlm",
                  "sha256": "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
                  "license": "Apache-2.0",
                  "summary": "Flagship LLM"
                }
              ]
            }
        """.trimIndent()

        val parsed = LocalModelCatalog.parse(json)
        assertEquals(2, parsed.size)
        assertEquals("whisper-tiny-int8", parsed[0].id)
        assertTrue(parsed[0].recommendedForWeakPhones)
        assertEquals(listOf("en", "az"), parsed[0].languages)

        assertEquals("gemma-4-e2b-it", parsed[1].id)
        assertEquals(LocalModelRole.Llm, parsed[1].role)
        assertEquals(2367, parsed[1].sizeMb)
        assertFalse(parsed[1].recommendedForWeakPhones)
    }
}
