package com.wangzan101.mika.voice.dictation

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.wangzan101.mika.core.dictation.DictationAttemptStore
import com.wangzan101.mika.core.dictation.DictationEngine
import com.wangzan101.mika.core.dictation.DictationTier
import com.wangzan101.mika.core.dictation.CleanupProvider
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.connect
import com.wangzan101.mika.voice.Recorder
import com.wangzan101.mika.voice.SpeechEngineSpec
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class DictationSettingsAndControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test fun cancellationAfterHeadersStopsBodyRead() = runBlocking {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("late")
                .setBodyDelay(2, java.util.concurrent.TimeUnit.SECONDS))
            val call = okhttp3.OkHttpClient().newCall(okhttp3.Request.Builder().url(server.url("/")).build())
            val reading = CompletableDeferred<Unit>()
            val pending = async {
                with(DictationController) {
                    call.awaitCancellable { response ->
                        reading.complete(Unit)
                        response.body?.string()
                    }
                }
            }
            withTimeout(5_000L) { reading.await() }
            pending.cancel()
            withTimeout(1_000L) { pending.join() }
            assertTrue(call.isCanceled())
        }
    }

    private class PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(data: ByteArray): ByteArray = data.reversedArray()
    }

    private fun newDictationSettings(prefs: SharedPreferences = InMemPrefs()): DictationSettings =
        DictationSettings(
            prefs = prefs,
            cipher = PlainCipher(),
        )

    @Test
    fun missingGoogleCleanupNeverUsesLightModel() {
        val store = ProviderStore(tmp.newFolder(), PlainCipher())
        val p = store.connect("Other", ProviderConfig.Kind.OpenAiResponses, "https://other.example/v1",
            "test", listOf(ListedModel("m")))
        assertTrue(store.use(ModelRole.Light, p.id, "m", Capabilities(true, false, 128_000, false)))
        assertNull(DictationController.buildCleanupCaller(newDictationSettings(), store, CleanupProvider.Google))
    }

    @Test
    fun dictationSettingsDefaultsMatchSpec() {
        val ds = newDictationSettings()
        assertFalse(ds.enabled)
        assertEquals("hold", ds.inputMode)
        assertEquals("google", ds.cloudProvider)
        assertEquals(8_000L, ds.cloudTimeoutMs)
        assertEquals("google", ds.cleanupProvider)
        assertTrue(ds.autoDetectLanguage)
        assertEquals(emptyList<String>(), ds.state.value.selectedLanguages)
        assertEquals("", ds.languages)
        assertTrue(ds.reviewBeforeSend)
        assertFalse(ds.autoSend)
        assertFalse(ds.storeHistory)
        assertFalse(ds.hasGroqApiKey())
    }

    @Test
    fun groqApiKeyIsEncryptedInPrefsAndRoundTrips() {
        val prefs = InMemPrefs()
        val ds = newDictationSettings(prefs)
        val secret = "gsk_super_secret_groq_token_987654321"
        ds.setGroqApiKey(secret)

        assertTrue(ds.hasGroqApiKey())
        assertEquals(secret, ds.groqApiKey())
        val stored = prefs.getString(DictationSettings.KEY_GROQ_API_KEY_ENC, null)
        assertNotNull(stored)
        assertFalse(stored!!.contains(secret))

        ds.setGroqApiKey("")
        assertFalse(ds.hasGroqApiKey())
        assertEquals("", ds.groqApiKey())
    }

    @Test
    fun controllerStrictlyRefusesWhenPaused() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        var paused = true
        var engineCalled = false
        val controller = DictationController(
            settings = ds,
            isPaused = { paused },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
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
    fun legacyCleanupLevelRawMigratesToCleanupProviderOffOnce() {
        val prefs = InMemPrefs()
        prefs.edit()
            .putString("cleanup_provider", "google")
            .putString("cleanup_level", "raw")
            .putString("languages", "az,en,ru,es")
            .apply()

        val ds = newDictationSettings(prefs)
        assertEquals("off", ds.cleanupProvider)
        assertFalse(prefs.contains("cleanup_level"))
        assertTrue(ds.autoDetectLanguage)
        assertEquals(listOf("az", "en", "ru", "es"), ds.state.value.selectedLanguages)
        assertEquals("az,en,ru,es", ds.languages)

        ds.cleanupProvider = DictationConfig.CLEANUP_GOOGLE
        val reloaded = newDictationSettings(prefs)
        assertEquals("google", reloaded.cleanupProvider)

        val lightPrefs = InMemPrefs()
        lightPrefs.edit()
            .putString("cleanup_provider", "google")
            .putString("cleanup_level", "light")
            .apply()
        val lightDs = newDictationSettings(lightPrefs)
        assertEquals("google", lightDs.cleanupProvider)
        assertFalse(lightPrefs.contains("cleanup_level"))
    }

    @Test
    fun selectedLanguagesAndAutoDetectRoundTrip() {
        val prefs = InMemPrefs()
        val ds = newDictationSettings(prefs)
        ds.autoDetectLanguage = false
        ds.setSelectedLanguages(listOf("EN", "az", "en", "not-a-lang"))
        assertEquals(listOf("en", "az"), ds.state.value.selectedLanguages)
        assertEquals("en,az", ds.languages)

        val reloaded = newDictationSettings(prefs)
        assertFalse(reloaded.autoDetectLanguage)
        assertEquals(listOf("en", "az"), reloaded.state.value.selectedLanguages)
        assertEquals("en,az", reloaded.languages)

        reloaded.languages = "ru, es"
        assertEquals(listOf("ru", "es"), reloaded.state.value.selectedLanguages)
    }

    @Test
    fun controllerUndoRevertsCleanedTextToRawText() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        ds.cleanupProvider = DictationConfig.CLEANUP_GOOGLE

        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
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
    fun multilingualUtterancesSendNoLanguageHintAndLogDetectedLanguage() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        assertTrue(ds.autoDetectLanguage)
        assertEquals("", ds.languages)
        ds.languages = "az,en,ru,es"
        assertEquals("az,en,ru,es", ds.languages)
        val attemptFile = File(tmp.newFolder("dictation"), "attempts-v1.json")
        val attemptStore = DictationAttemptStore(attemptFile)

        val receivedSttLanguages = mutableListOf<String?>()
        val receivedCleanupPrompts = mutableListOf<String>()
        val utterances = listOf(
            "Hello team please check invoice 42" to "en",
            "Salam, bu gün görüşə gələcəyəm" to "az",
            "Привет, сегодня встреча в пять" to "ru",
        )
        var idx = 0
        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudGoogle to DictationEngine { _, lang, _ ->
                        receivedSttLanguages += lang
                        utterances[idx].first
                    },
                )
            },
            cleanupLlmProvider = {
                { system, user ->
                    receivedCleanupPrompts += system
                    user
                }
            },
            attemptStore = attemptStore,
        )

        for ((_, _) in utterances) {
            val state = controller.finish(ShortArray(1600), language = "es")
            assertNull(state.error)
            idx++
        }

        assertEquals(listOf<String?>(null, null, null), receivedSttLanguages)
        receivedCleanupPrompts.forEach { prompt ->
            assertFalse("Cleanup prompt must not include Language hint: $prompt", prompt.contains("Language hint", ignoreCase = true))
            assertFalse("Cleanup prompt must not force output language: $prompt", prompt.contains("keep output in", ignoreCase = true))
            assertFalse("Cleanup prompt must not force output language: $prompt", prompt.contains("output in language", ignoreCase = true))
        }

        val logged = controller.healthSnapshot().persistedAttempts
        assertEquals(3, logged.size)
        assertEquals(listOf("ru", "az", "en"), logged.map { it.detectedLanguage })
    }

    @Test
    fun selfCorrectionCleanupPassesSafetyGates() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        ds.cleanupProvider = DictationConfig.CLEANUP_GOOGLE
        val attemptStore = DictationAttemptStore(File(tmp.newFolder("dictation-sc"), "attempts-v1.json"))

        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                        "4 apples oh no wait 5 apples"
                    },
                )
            },
            cleanupLlmProvider = {
                { _, _ -> "5 apples." }
            },
            attemptStore = attemptStore,
        )

        val state = controller.finish(ShortArray(1600))
        assertNull(state.error)
        assertEquals("4 apples oh no wait 5 apples", state.rawText)
        assertEquals("5 apples.", state.cleanedText)
        assertTrue(state.canUndo)

        val record = attemptStore.recent().single()
        assertEquals("cleaned", record.cleanupOutcome)
        assertNull(record.gateRejected)
        assertNull(record.error)
        assertNull(record.transcriptPreview)
    }

    @Test
    fun rawTranscriptFiresBeforeCleanupCompletesAndRecordsStageLatency() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        ds.cleanupProvider = DictationConfig.CLEANUP_GOOGLE
        ds.storeHistory = true
        val attemptStore = DictationAttemptStore(File(tmp.newFolder("dictation-lat"), "attempts-v1.json"))
        val nowMs = AtomicLong(1_000L)
        val rawArrived = CompletableDeferred<String>()
        val cleanupGate = CompletableDeferred<String>()

        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                        nowMs.addAndGet(250L)
                        "um raw first"
                    },
                )
            },
            cleanupLlmProvider = {
                { _, _ ->
                    val result = cleanupGate.await()
                    nowMs.addAndGet(400L)
                    result
                }
            },
            attemptStore = attemptStore,
            clockMs = { nowMs.get() },
            wallClockMs = { 1_700_000_000_000L },
        )

        val job = async {
            controller.finish(
                audioPcm16kMono = ShortArray(1600),
                onRawTranscript = { raw -> rawArrived.complete(raw) },
            )
        }

        val raw = withTimeout(5_000L) { rawArrived.await() }
        assertEquals("um raw first", raw)
        assertFalse("Cleanup should still be blocked when raw callback fires", job.isCompleted)
        assertEquals("um raw first", controller.uiState.value.rawText)
        assertEquals("um raw first", controller.uiState.value.partial)

        cleanupGate.complete("Raw first.")
        val state = job.await()
        assertNull(state.error)
        assertEquals("Raw first.", state.cleanedText)

        val record = attemptStore.recent().single()
        assertEquals(250L, record.sttLatencyMs)
        assertEquals(400L, record.cleanupLatencyMs)
        assertEquals(650L, record.totalLatencyMs)
        assertEquals("cleaned", record.cleanupOutcome)
        assertEquals("en", record.detectedLanguage)
        assertEquals("Raw first.", record.transcriptPreview)
    }

    @Test
    fun googleTranscriptionOnlyHintsAnExplicitLanguage() {
        val auto = DictationController.googleTranscriptionPrompt(null)
        assertEquals(auto, DictationController.googleTranscriptionPrompt(" "))
        assertTrue(auto.contains("spoken language(s)"))
        assertTrue(DictationController.googleTranscriptionPrompt("zh-CN").contains("zh-CN"))
    }

    @Test
    fun googleAudioAndCleanupEndpointsNormalizeV1BetaPrefix() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            DictationController.googleGenerateContentUrl("https://generativelanguage.googleapis.com", "gemini-2.5-flash"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-lite:generateContent",
            DictationController.googleGenerateContentUrl("https://generativelanguage.googleapis.com/v1beta/", "models/gemini-2.5-flash-lite"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            DictationController.googleGenerateContentUrl("", "gemini-2.5-flash"),
        )
    }

    @Test
    fun googleAudioModelSelectionNeverPicksDuplexLiveOrTts() {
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
        assertEquals("gemini-2.5-flash", DictationController.selectGoogleAudioModel(onlyBad))
        assertEquals("gemini-2.5-flash", DictationController.selectGoogleAudioModel(null))
        assertEquals("gemini-2.5-flash", DictationController.selectGoogleAudioModel(emptyList()))
        assertEquals(
            "gemini-2.5-flash",
            DictationController.selectGoogleAudioModel(onlyBad + ListedModel("gemini-3.8-flash")),
        )

        val withPreferred = onlyBad + listOf(
            ListedModel("gemini-3.8-flash"),
            ListedModel("gemini-2.5-pro"),
            ListedModel("gemini-2.0-flash"),
            ListedModel("gemini-2.5-flash"),
        )
        assertEquals("gemini-2.5-flash", DictationController.selectGoogleAudioModel(withPreferred))

        val without25 = onlyBad + listOf(
            ListedModel("gemini-3.8-flash"),
            ListedModel("gemini-2.5-pro"),
            ListedModel("gemini-2.0-flash"),
        )
        assertEquals("gemini-2.0-flash", DictationController.selectGoogleAudioModel(without25))

        val onlyPro = onlyBad + listOf(
            ListedModel("gemini-3.8-flash"),
            ListedModel("gemini-2.5-pro"),
        )
        assertEquals("gemini-2.5-pro", DictationController.selectGoogleAudioModel(onlyPro))

        val customFlash = onlyBad + listOf(ListedModel("gemini-2.5-flash-preview-05-20"))
        assertEquals("gemini-2.5-flash-preview-05-20", DictationController.selectGoogleAudioModel(customFlash))
    }

    @Test
    fun googleFastCleanupModelSelectionPrefersFlashLiteAndExcludesHeavyModels() {
        val excludedOnly = listOf(
            ListedModel("gemini-live-duplex-1"),
            ListedModel("gemini-2.5-flash-live"),
            ListedModel("gemini-2.5-flash-tts"),
            ListedModel("gemini-embedding-001"),
            ListedModel("imagen-3.0"),
            ListedModel("veo-2.0"),
            ListedModel("gemini-decision-1"),
            ListedModel("gemini-2.5-pro"),
            ListedModel("gemini-neon-1"),
            ListedModel("gemini-hydrogen-1"),
        )
        assertEquals("gemini-2.5-flash-lite", DictationController.selectGoogleFastCleanupModel(excludedOnly))
        assertEquals("gemini-2.5-flash-lite", DictationController.selectGoogleFastCleanupModel(null))

        val allPreferred = excludedOnly + listOf(
            ListedModel("gemini-2.0-flash"),
            ListedModel("gemini-2.5-flash"),
            ListedModel("gemini-2.0-flash-lite"),
            ListedModel("gemini-2.5-flash-lite"),
        )
        assertEquals("gemini-2.5-flash-lite", DictationController.selectGoogleFastCleanupModel(allPreferred))

        val no25Lite = excludedOnly + listOf(
            ListedModel("gemini-2.0-flash"),
            ListedModel("gemini-2.5-flash"),
            ListedModel("gemini-2.0-flash-lite"),
        )
        assertEquals("gemini-2.0-flash-lite", DictationController.selectGoogleFastCleanupModel(no25Lite))

        val noLite = excludedOnly + listOf(
            ListedModel("gemini-2.0-flash"),
            ListedModel("gemini-2.5-flash"),
        )
        assertEquals("gemini-2.5-flash", DictationController.selectGoogleFastCleanupModel(noLite))

        val only20Flash = excludedOnly + listOf(ListedModel("gemini-2.0-flash"))
        assertEquals("gemini-2.0-flash", DictationController.selectGoogleFastCleanupModel(only20Flash))
    }

    @Test
    fun ladderFallsBackAcrossEveryTierToAndroidRecognizerAndRunsCleanup() = runTest {
        val ds = newDictationSettings().apply { enabled = true }
        ds.cleanupProvider = DictationConfig.CLEANUP_GOOGLE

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
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
                        visited += DictationTier.CloudGoogle
                        throw IllegalStateException("gemini_down")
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
                DictationTier.CloudGoogle,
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
        val ds = newDictationSettings().apply { enabled = true }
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
                    DictationTier.CloudGoogle to DictationEngine { _, _, _ ->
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
            assertTrue(err.contains("Gemini"))
            assertTrue(err.contains("local model"))
            assertTrue(err.contains("Android recognizer"))
            assertTrue(err.contains("Settings -> Models -> Speech input"))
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
    fun cloudDictationRequiresBothOptInAndAutomaticSelection() = runTest {
        val context = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
        }
        val ds = newDictationSettings()
        var auto = true
        val source = DictationVoiceSource(context, enabled = { ds.enabled }, autoSelected = { auto })
        val off = SpeechEngineSpec.Unavailable(SpeechEngineSpec.Why.Off)
        assertEquals(off, source.spec())
        ds.enabled = true
        assertEquals(SpeechEngineSpec.Dictation, source.spec())
        auto = false
        assertEquals(off, source.spec())
        assertEquals(SpeechEvent.Failed(SpeechFailure.Unavailable(SpeechEngineSpec.Why.Off)), source.start().events.first())
        ds.enabled = false
        val controller = DictationController(ds, isPaused = { false }, enginesProvider = { error("must not start") })
        assertEquals(DictationController.DISABLED_ERROR, controller.finish(ShortArray(1000)).error)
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

    @Test
    fun dictationVoiceSourceEmitsPartialRawBeforeFinalCleaned() = runBlocking {
        val fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun checkSelfPermission(permission: String): Int = PackageManager.PERMISSION_GRANTED
        }
        val ds = newDictationSettings().apply { enabled = true }
        val cleanupGate = CompletableDeferred<String>()
        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            enginesProvider = {
                mapOf(DictationTier.CloudGoogle to DictationEngine { _, _, _ -> "um raw text" })
            },
            cleanupLlmProvider = { { _, _ -> cleanupGate.await() } },
        )
        val fakeRecorder = object : Recorder {
            override val level: StateFlow<Float> = MutableStateFlow(0f)
            override fun start(): Boolean = true
            override fun stop(): ShortArray = ShortArray(16_000)
            override fun cancel() = Unit
        }
        val source = DictationVoiceSource(
            context = fakeContext,
            controllerProvider = { controller },
            isPaused = { false },
            recorderProvider = { fakeRecorder },
            enabled = { ds.enabled },
            autoSelected = { true },
        )

        assertEquals(SpeechEngineSpec.Dictation, source.spec())
        val session = source.start("en")
        session.release()
        val events = mutableListOf<SpeechEvent>()
        val collectJob = async {
            session.events.collect { event ->
                events += event
                if (event is SpeechEvent.Partial) {
                    cleanupGate.complete("Raw text.")
                }
            }
        }
        withTimeout(5_000L) { collectJob.await() }
        val partialIdx = events.indexOfFirst { it is SpeechEvent.Partial }
        val finalIdx = events.indexOfFirst { it is SpeechEvent.Final }
        assertTrue("Expected Partial before Final, got $events", partialIdx in 0 until finalIdx)
        assertEquals(SpeechEvent.Partial("um raw text", ""), events[partialIdx])
        assertEquals(SpeechEvent.Final("Raw text."), events[finalIdx])
    }

    @Test
    fun healthSnapshotReportsLocalSttAndSelectedLanguages() {
        val ds = newDictationSettings().apply { enabled = true }
        val controller = DictationController(
            settings = ds,
            isPaused = { false },
            localSttInstalledProvider = { true },
        )

        val snap = controller.healthSnapshot()
        assertTrue(snap.enabled)
        assertTrue(snap.autoDetectLanguage)
        assertEquals(emptyList<String>(), snap.selectedLanguages)
        assertTrue(snap.localSttInstalled)
        assertFalse(snap.paused)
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
