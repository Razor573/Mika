package com.wangzan101.mika.voice.dictation

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.wangzan101.mika.core.dictation.DictationEngine
import com.wangzan101.mika.core.dictation.DictationTier
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.local.LightProviderMode
import com.wangzan101.mika.core.model.local.LocalModelCatalog
import com.wangzan101.mika.core.model.local.LocalLightRouter
import com.wangzan101.mika.core.model.local.SmallTaskKind
import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.self.HealthLevel
import com.wangzan101.mika.core.self.SettingWriteOutcome
import com.wangzan101.mika.diag.MikaDiagDeps
import com.wangzan101.mika.diag.SelfDiagImpl
import com.wangzan101.mika.localmodel.LiteRtLmChatModel
import com.wangzan101.mika.localmodel.LocalModelStore
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.MikaSettingsDeps
import com.wangzan101.mika.settings.SelfConfigImpl
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DictationSettingsAndControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(data: ByteArray): ByteArray = data.reversedArray()
    }

    private fun newDictationSettings(prefs: SharedPreferences = InMemPrefs()): DictationSettings =
        DictationSettings(
            prefs = prefs,
            keyFile = File(tmp.newFolder(), "dictation-groq-key.bin"),
            cipher = PlainCipher(),
        )

    @Test
    fun dictationSettingsDefaultsMatchSpec() {
        val ds = newDictationSettings()
        assertTrue(ds.enabled)
        assertEquals("hold", ds.inputMode)
        assertEquals("vertex", ds.cloudProvider)
        assertEquals(8_000L, ds.cloudTimeoutMs)
        assertEquals("vertex", ds.cleanupProvider)
        assertEquals("light", ds.cleanupLevel)
        assertEquals("az,en,ru,es", ds.languages)
        assertTrue(ds.reviewBeforeSend)
        assertFalse(ds.autoSend)
        assertFalse(ds.storeHistory)
        assertEquals(LightProviderMode.Auto, ds.lightProviderMode)
        assertFalse(ds.hasGroqApiKey())
    }

    @Test
    fun controllerStrictlyRefusesWhenMikaIsPaused() = runTest {
        val ds = newDictationSettings()
        var paused = true
        var engineCalled = false
        val controller = DictationController(
            settings = ds,
            isPaused = { paused },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudVertex to DictationEngine { _, _, _ ->
                        engineCalled = true
                        "hello"
                    },
                )
            },
        )

        assertFalse(controller.start())
        assertEquals(DictationController.PAUSED_ERROR, controller.uiState.value.error)
        assertFalse(controller.uiState.value.recording)

        val finished = controller.finish(ShortArray(1600))
        assertEquals(DictationController.PAUSED_ERROR, finished.error)
        assertFalse(engineCalled)

        paused = false
        assertTrue(controller.start())
        assertTrue(controller.uiState.value.recording)
    }

    @Test
    fun controllerUndoRevertsCleanedTextToRawText() = runTest {
        val ds = newDictationSettings()
        ds.cleanupProvider = DictationConfig.CLEANUP_VERTEX
        ds.cleanupLevel = DictationConfig.LEVEL_LIGHT

        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudVertex to DictationEngine { _, _, _ ->
                        "um hello world"
                    },
                )
            },
            cleanupLlmProvider = {
                { _, _ -> "Hello world." }
            },
        )

        assertTrue(controller.start())
        val state = controller.finish(ShortArray(1600), language = "en")
        assertNull(state.error)
        assertEquals("um hello world", state.rawText)
        assertEquals("Hello world.", state.cleanedText)
        assertTrue(state.canUndo)

        val reverted = controller.undo()
        assertEquals("um hello world", reverted.cleanedText)
        assertFalse(reverted.canUndo)
    }

    @Test
    fun groqApiKeyIsRedactedInSettingsRegistry() {
        val ds = newDictationSettings()
        val store = LocalModelStore(tmp.newFolder(), InMemPrefs())
        val selfConfig = SelfConfigImpl(
            MikaSettingsDeps(
                dictation = ds,
                localModels = store,
            ),
        )

        val secret = "gsk_super_secret_groq_token_987654321"
        val setResult = selfConfig.apply("dictation.groq_api_key", secret, confirmed = false)
        assertTrue(setResult is SettingWriteOutcome.Applied)
        assertFalse(setResult.toString().contains(secret))
        assertTrue(ds.hasGroqApiKey())

        val readSnap = selfConfig.get("dictation.groq_api_key")
        assertNotNull(readSnap)
        assertEquals("set", readSnap!!.currentValue)
        assertFalse(readSnap.currentValue.contains(secret))

        // Clearing requires confirmation
        val clearPending = selfConfig.apply("dictation.groq_api_key", "clear", confirmed = false)
        assertTrue(clearPending is SettingWriteOutcome.ConfirmationRequired)
        assertTrue(ds.hasGroqApiKey())

        val clearConfirmed = selfConfig.apply("dictation.groq_api_key", "clear", confirmed = true)
        assertTrue(clearConfirmed is SettingWriteOutcome.Applied)
        assertFalse(ds.hasGroqApiKey())
    }

    @Test
    fun localModelStoreChecksStorageImportsAndDeletes() {
        val folder = tmp.newFolder("models")
        var simulatedFreeBytes = 200L * 1024L * 1024L // 200 MB
        val store = LocalModelStore(
            defaultDir = folder,
            prefs = InMemPrefs(),
            freeBytesProvider = { simulatedFreeBytes },
        )

        // 75 MB + 100 MB margin = 175 MB <= 200 MB
        assertTrue(store.hasEnoughFreeSpace(75, marginMb = 100))
        // 150 MB + 100 MB margin = 250 MB > 200 MB
        assertFalse(store.hasEnoughFreeSpace(150, marginMb = 100))

        val src = File(tmp.newFolder("src"), "gemma3.litertlm").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val imported = store.importModel("gemma-3-1b-it-int4", src)
        assertTrue(imported.isFile)
        assertTrue("gemma-3-1b-it-int4" in store.installedIds())
        assertEquals(imported.absolutePath, store.fileFor("gemma-3-1b-it-int4")?.absolutePath)

        // Unsupported extension rejected
        val badSrc = File(tmp.newFolder("bad"), "notes.txt").apply { writeText("nope") }
        val badThrown = runCatching { store.importModel("bad-model", badSrc) }.isFailure
        assertTrue(badThrown)

        assertTrue(store.deleteModel("gemma-3-1b-it-int4"))
        assertFalse("gemma-3-1b-it-int4" in store.installedIds())
        assertNull(store.fileFor("gemma-3-1b-it-int4"))
    }

    @Test
    fun liteRtLmChatModelDeclaresLightOnlyCapabilitiesAndEscalatesWhenRuntimeAbsent() = runBlocking {
        val fakeModelFile = File(tmp.newFolder(), "gemma-3-1b-it-int4.litertlm").apply {
            writeBytes(byteArrayOf(0x01, 0x02))
        }
        val local = LiteRtLmChatModel(fakeModelFile)
        assertFalse(local.capabilities.toolCalls)
        assertFalse(local.capabilities.vision)
        assertFalse(local.capabilities.reasoning)
        assertEquals(8_192, local.capabilities.contextTokens)

        var escalatedReason: String? = null
        val cloudFallback = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
                ModelReply(listOf(Part.Text("Cloud cleaned text.")), StopReason.EndTurn, null)
        }
        val router = LocalLightRouter(
            mode = { LightProviderMode.Auto },
            localModel = { local },
            cloudModel = { cloudFallback },
            onEscalation = { _, reason -> escalatedReason = reason },
        )

        val reply = router.askSmallTask(
            kind = SmallTaskKind.DictationCleanup,
            system = "clean",
            messages = listOf(Message(Role.User, listOf(Part.Text("raw")), Author.User)),
        )
        assertEquals("Cloud cleaned text.", (reply.parts.first() as Part.Text).text)
        assertNotNull(escalatedReason)
        assertTrue(escalatedReason!!.contains("litertlm_runtime_unavailable"))
    }

    @Test
    fun diagHealthReportsDictationSubsystem() = runTest {
        val ds = newDictationSettings()
        val store = LocalModelStore(tmp.newFolder(), InMemPrefs())
        val selfConfig = SelfConfigImpl(MikaSettingsDeps(dictation = ds, localModels = store))

        val healthyController = DictationController(
            settings = ds,
            isPaused = { false },
            localModels = store,
        )
        val diagGreen = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = selfConfig,
                isPaused = { false },
                dictation = { healthyController.healthSnapshot() },
            ),
        )
        val greenReport = diagGreen.health()
        val greenSub = greenReport.subsystems.firstOrNull { it.subsystem == "dictation" }
        assertNotNull(greenSub)
        assertEquals(HealthLevel.Green, greenSub!!.status)

        val pausedController = DictationController(
            settings = ds,
            isPaused = { true },
            localModels = store,
        )
        val diagPaused = SelfDiagImpl(
            MikaDiagDeps(
                selfConfig = selfConfig,
                isPaused = { true },
                dictation = { pausedController.healthSnapshot() },
            ),
        )
        val pausedSub = diagPaused.health().subsystems.firstOrNull { it.subsystem == "dictation" }
        assertNotNull(pausedSub)
        assertEquals(HealthLevel.Degraded, pausedSub!!.status)
    }

    @Test
    fun bundledCatalogAssetParsesAllSevenVerifiedModels() {
        val assetFile = File("src/main/assets/local-models/catalog.json")
        assertTrue("Expected catalog.json at ${assetFile.absolutePath}", assetFile.isFile)
        val entries = LocalModelCatalog.parse(assetFile.readText())
        assertEquals(7, entries.size)
        assertTrue(LocalModelCatalog.validateCatalog(entries).isEmpty())
        val expectedIds = LocalModelCatalog.bundledDefaults().map { it.id }.toSet()
        assertEquals(expectedIds, entries.map { it.id }.toSet())
    }

    @Test
    fun vertexAudioModelSelectionNeverPicksDuplexLiveOrTts() {
        val onlyBad = listOf(
            ListedModel("gemini-live-duplex-1"),
            ListedModel("gemini-2.5-flash-live"),
            ListedModel("gemini-2.5-flash-tts"),
            ListedModel("gemini-embedding-001"),
            ListedModel("imagen-3.0"),
            ListedModel("veo-2.0"),
            ListedModel("gemini-decision-1"),
            ListedModel("gemini-audio-only"),
        )
        assertEquals("gemini-2.5-flash", DictationController.selectVertexAudioModel(onlyBad))
        assertEquals("gemini-2.5-flash", DictationController.selectVertexAudioModel(null))
        assertEquals("gemini-2.5-flash", DictationController.selectVertexAudioModel(emptyList()))

        val withPreferred = onlyBad + listOf(
            ListedModel("gemini-3.8-flash"),
            ListedModel("gemini-2.0-flash"),
            ListedModel("gemini-2.5-flash"),
        )
        assertEquals("gemini-2.5-flash", DictationController.selectVertexAudioModel(withPreferred))

        val without25 = onlyBad + listOf(
            ListedModel("gemini-3.8-flash"),
            ListedModel("gemini-2.0-flash"),
        )
        assertEquals("gemini-2.0-flash", DictationController.selectVertexAudioModel(without25))

        val customFlash = onlyBad + listOf(ListedModel("gemini-2.5-flash-preview-05-20"))
        assertEquals("gemini-2.5-flash-preview-05-20", DictationController.selectVertexAudioModel(customFlash))
    }

    @Test
    fun ladderFallsBackAcrossEveryTierToAndroidRecognizerAndRunsCleanup() = runTest {
        val ds = newDictationSettings()
        ds.cleanupProvider = DictationConfig.CLEANUP_VERTEX
        ds.cleanupLevel = DictationConfig.LEVEL_LIGHT

        val visited = mutableListOf<DictationTier>()
        var cleanupCalled = false
        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.MlKitGenAi to DictationEngine { _, _, _ ->
                        visited += DictationTier.MlKitGenAi
                        throw IllegalStateException("mlkit_unavailable")
                    },
                    DictationTier.CloudVertex to DictationEngine { _, _, _ ->
                        visited += DictationTier.CloudVertex
                        throw IllegalStateException("vertex_down")
                    },
                    DictationTier.CloudGroq to DictationEngine { _, _, _ ->
                        visited += DictationTier.CloudGroq
                        "   "
                    },
                    DictationTier.LocalOnDevice to DictationEngine { _, _, _ ->
                        visited += DictationTier.LocalOnDevice
                        throw IllegalStateException("local_missing")
                    },
                    DictationTier.AndroidRecognizer to DictationEngine { _, _, _ ->
                        visited += DictationTier.AndroidRecognizer
                        "um hello there"
                    },
                )
            },
            cleanupLlmProvider = {
                { _, _ ->
                    cleanupCalled = true
                    "Hello there."
                }
            },
        )

        val state = controller.finish(ShortArray(1600), language = "en")
        assertNull(state.error)
        assertTrue(cleanupCalled)
        assertEquals(DictationTier.AndroidRecognizer, state.tierUsed)
        assertEquals("um hello there", state.rawText)
        assertEquals("Hello there.", state.cleanedText)
        assertTrue(state.canUndo)
        assertEquals(
            listOf(
                DictationTier.MlKitGenAi,
                DictationTier.CloudVertex,
                DictationTier.CloudGroq,
                DictationTier.LocalOnDevice,
                DictationTier.AndroidRecognizer,
            ),
            visited,
        )
        val attempts = controller.healthSnapshot().recentAttempts
        assertEquals(5, attempts.size)
        assertTrue(attempts.last().ok)
        assertEquals(DictationTier.AndroidRecognizer.id, attempts.last().tier)
    }

    @Test
    fun allTiersFailedProducesPlainRedactedErrorNamingTriedTiers() = runTest {
        val ds = newDictationSettings()
        val leakedKey = "sk-1234567890abcdefghijklmnop"
        val leakedBearer = "Bearer eyJhbGciOiJIUzI1NiJ9.abcdef.ghijkl"
        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.MlKitGenAi to DictationEngine { _, _, _ ->
                        throw IllegalStateException("mlkit missing")
                    },
                    DictationTier.CloudVertex to DictationEngine { _, _, _ ->
                        throw IllegalStateException("""{"error":{"message":"Invalid key $leakedKey","code":401}}""")
                    },
                    DictationTier.LocalOnDevice to DictationEngine { _, _, _ ->
                        throw IllegalStateException("Authorization: $leakedBearer " + "x".repeat(200))
                    },
                    DictationTier.AndroidRecognizer to DictationEngine { _, _, _ ->
                        throw IllegalStateException("android_recognizer_unavailable")
                    },
                )
            },
        )

        repeat(4) {
            val state = controller.finish(ShortArray(1600), language = "en")
            val err = state.error
            assertNotNull(err)
            assertTrue(err!!.contains("ML Kit"))
            assertTrue(err.contains("Vertex"))
            assertTrue(err.contains("local model"))
            assertTrue(err.contains("Android recognizer"))
            assertTrue(err.contains("Settings -> Local Models"))
            assertFalse(err.contains("{"))
            assertFalse(err.contains("sk-"))
            assertFalse(err.contains("Bearer"))
        }

        val recent = controller.healthSnapshot().recentAttempts
        assertEquals(10, recent.size)
        recent.forEach { attempt ->
            assertFalse(attempt.ok)
            assertTrue(attempt.detail.length <= 120)
            assertFalse(attempt.detail.contains(leakedKey))
            assertFalse(attempt.detail.contains("eyJhbGciOiJIUzI1NiJ9"))
        }
    }

    @Test
    fun dictationVoiceSourceBlocksWhenPaused() = runTest {
        val fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_GRANTED
        }
        var controllerCalled = false
        val source = DictationVoiceSource(
            context = fakeContext,
            controllerProvider = {
                controllerCalled = true
                throw AssertionError("controllerProvider must not be called while paused")
            },
            isPaused = { true },
        )

        assertEquals(SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off), source.spec())
        val event = source.start("en").events.first()
        assertEquals(SpeechEvent.Failed(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off)), event)
        assertFalse(controllerCalled)
    }

    private class InMemPrefs : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val ops = mutableListOf<() -> Unit>()
            override fun putString(key: String?, value: String?) = apply { ops += { map[key!!] = value } }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { ops += { map[key!!] = values?.toSet() } }
            override fun putInt(key: String?, value: Int) = apply { ops += { map[key!!] = value } }
            override fun putLong(key: String?, value: Long) = apply { ops += { map[key!!] = value } }
            override fun putFloat(key: String?, value: Float) = apply { ops += { map[key!!] = value } }
            override fun putBoolean(key: String?, value: Boolean) = apply { ops += { map[key!!] = value } }
            override fun remove(key: String?) = apply { ops += { map.remove(key) } }
            override fun clear() = apply { ops += { map.clear() } }
            override fun commit(): Boolean { ops.forEach { it() }; return true }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
