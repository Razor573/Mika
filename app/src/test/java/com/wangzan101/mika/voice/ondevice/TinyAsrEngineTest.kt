package com.wangzan101.mika.voice.ondevice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TinyAsrEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeBackend(
        override val isAvailable: Boolean = true,
        private val langsByFile: Map<String, List<String>> = emptyMap(),
        private val detectedLang: String = "",
        private val transcriptByCall: (handle: Long, lang: String) -> String = { _, _ -> "[]" },
    ) : TinyAsrEngine.Backend {
        private var nextHandle = 1L
        private val handleToLangs = mutableMapOf<Long, List<String>>()
        val calls = mutableListOf<Pair<Long, String>>()
        var freedModels = 0
        var freedLid = 0

        override fun loadModel(asrPath: String, vadPath: String, threads: Int): Long {
            val h = nextHandle++
            handleToLangs[h] = langsByFile[File(asrPath).name].orEmpty()
            return h
        }

        override fun modelLanguages(handle: Long): List<String> = handleToLangs[handle].orEmpty()

        override fun transcribeFile(handle: Long, pcm: FloatArray, lang: String, beam: Int): String {
            calls += handle to lang
            return transcriptByCall(handle, lang)
        }

        override fun freeModel(handle: Long) { freedModels++ }
        override fun loadLid(lidPath: String, threads: Int): Long = 99L
        override fun detectLanguage(lidHandle: Long, pcm: FloatArray, candidates: String): String = detectedLang
        override fun freeLid(lidHandle: Long) { freedLid++ }
    }

    @Test
    fun parseTranscriptJsonJoinsWordsAndParagraphBreaks() {
        val raw = """[[{"text":"Hello,","start":0.1,"end":0.4},{"text":"world.","start":0.5,"end":0.8}],[{"text":"\n\n"},{"text":"Next","start":1.0,"end":1.2},{"text":"line.","start":1.3,"end":1.6}]]"""
        assertEquals("Hello, world.\n\nNext line.", TinyAsrEngine.parseTranscriptJson(raw))
        assertEquals("", TinyAsrEngine.parseTranscriptJson("[]"))
    }

    @Test
    fun routesToModelMatchingDetectedLanguageViaTinyLid() {
        val root = tmp.newFolder("local-models")
        File(root, "tinyasr-vad").apply { mkdirs(); File(this, "silero_vad.onnx").writeBytes(byteArrayOf(1)) }
        File(root, "tinyasr-tinylid").apply { mkdirs(); File(this, "tinylid.bin").writeBytes(byteArrayOf(2)) }
        File(root, "tinyasr-en-es-it-pt").apply { mkdirs(); File(this, "en-es-it-pt.tzf").writeBytes(byteArrayOf(3)) }
        File(root, "tinyasr-tr-az").apply { mkdirs(); File(this, "tr-az.tzf").writeBytes(byteArrayOf(4)) }

        val backend = FakeBackend(
            langsByFile = mapOf(
                "en-es-it-pt.tzf" to listOf("en", "es", "it", "pt"),
                "tr-az.tzf" to listOf("tr", "az"),
            ),
            detectedLang = "tr",
            transcriptByCall = { _, lang -> """[[{"text":"Merhaba"},{"text":"($lang)."}]]""" },
        )
        val engine = TinyAsrEngine(root, native = backend)
        assertTrue(engine.hasInstalledModels())

        val text = engine.transcribe(ShortArray(1600) { 1000 })
        assertEquals("Merhaba (tr).", text)
        assertEquals(1, backend.calls.size)
        assertEquals("tr", backend.calls.single().second)

        engine.close()
        assertEquals(2, backend.freedModels)
        assertEquals(1, backend.freedLid)
    }

    @Test
    fun failsCleanlyWhenNativeUnavailableSoLadderFallsBack() {
        val root = tmp.newFolder("empty")
        val engine = TinyAsrEngine(root, native = FakeBackend(isAvailable = false))
        assertFalse(engine.isAvailable)
        val err = runCatching { engine.transcribe(ShortArray(1600)) }.exceptionOrNull()
        assertEquals("tinyasr_native_unavailable", err?.message)
    }
}
