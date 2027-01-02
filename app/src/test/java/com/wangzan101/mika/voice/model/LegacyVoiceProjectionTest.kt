package com.wangzan101.mika.voice.model

import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.OpenAiCallProtocol
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.VoiceChoice
import com.wangzan101.mika.settings.VoiceSettingsState
import com.wangzan101.mika.voice.DoubaoProtocol
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.TranscribeMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 运行路径只认目录。这里钉住的规则:同一份旧设置,不管迁移成功、迁移失败还是迁移过但落盘的目录读不出,
 * 各个入口解析出的语音身份(选中的模型、binding、账号和密钥、通话档案)都一样;后两种情况靠内存里的投影,不写盘。
 */
class LegacyVoiceProjectionTest {
    private class MemoryCredentials : VoiceCredentialBackend {
        val values = mutableMapOf<String, String>()
        var failWrites = false
        override fun read(secretId: String): String? = values[secretId]
        override fun write(secretId: String, value: String): Boolean {
            if (failWrites) return false
            values[secretId] = value
            return true
        }
        override fun delete(secretId: String) { values.remove(secretId) }
    }

    private object ReverseCipher : KeyCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(data: ByteArray): ByteArray = data.reversedArray()
    }

    private class Setup(
        val backend: MemoryVoiceCatalogBackend,
        migrated: Boolean,
        val secrets: MemoryCredentials = MemoryCredentials(),
    ) {
        val catalog = VoiceCatalogStore(backend, migrated = migrated)
        private val store = VoiceCredentialStore(secrets, ReverseCipher)
        private val owned = LegacyAwareCredentials(store)
        val environment = VoiceModelEnvironment(
            catalog = catalog,
            accountResolver = VoiceAccountResolver(FakeVoiceProviderAccountSource(voiceTestProvider("p1")), owned),
            registry = VoiceAdapterRegistry(),
            credentials = owned,
            credentialStore = store,
            legacyCredentials = owned,
        )
    }

    private val legacy = LegacyVoiceSnapshot(
        speech = LegacySpeechSnapshot(
            selection = SpeechChoice.Doubao(DoubaoProtocol.CONCURRENT),
            savedChoices = listOf(SpeechChoice.Provider("p1", "whisper-1", TranscribeMethod.AudioTranscriptions)),
            doubaoCredentials = VoiceCredentials(appId = "doubao-app", accessKey = "doubao-access"),
        ),
        tts = VoiceSettingsState(choice = VoiceChoice("p1", "tts-1", TtsProtocol.OpenAiSpeech, "alloy", 1.25f)),
        realtime = LegacyRealtimeSnapshot(
            profiles = listOf(
                LegacyRealtimeProfileSnapshot(
                    CallVoiceProfile(id = "default", name = "默认实时语音", credentialsConfigured = true, connectionTested = true),
                    VoiceCredentials(appId = "volc-app", accessKey = "volc-access"),
                ),
                LegacyRealtimeProfileSnapshot(
                    CallVoiceProfile(
                        id = "openai", name = "OpenAI", protocol = RealtimeProtocol.OpenAiRealtime,
                        endpoint = OpenAiCallProtocol.ENDPOINT, model = "gpt-realtime", speaker = "marin",
                        credentialsConfigured = true,
                    ),
                    VoiceCredentials(apiKey = "sk-openai"),
                ),
            ),
            activeProfileId = "default",
        ),
    )

    /** 运行路径各入口看到的身份;密钥摊开成字符串比(VoiceCredentials 不是 data class)。 */
    private fun identity(environment: VoiceModelEnvironment): List<Any?> {
        fun ResolvedVoiceModel.flat() = listOf(
            service, model, account.credentials.apiKey, account.credentials.appId, account.credentials.accessKey,
            account.credentialsConfigured,
        )
        val selections = environment.catalog.state.value.selections
        val stt = (environment.stt.current() as SttSelection.Model).ref
        val tts = environment.tts.current()!!
        val realtime = environment.realtime.current()!!
        // 没选中的那份旧档案;它的模型名可能已被换成服务商的替代型号,换没换三种状态也得一样
        val other = environment.catalog.state.value.models.single { it.serviceId == "realtime:openai" }
            .let { VoiceModelRef(it.serviceId, it.id, VoiceCapability.REALTIME) }
        return listOf(
            other,
            selections.stt, selections.tts, selections.realtime, selections.resolvedEngine, selections.resolvedCallEngine,
            environment.stt.requireModel(stt).flat(),
            environment.stt.spec(stt),
            environment.stt.batchModel(),
            environment.tts.requireModel(tts).flat(),
            environment.realtime.requireModel(realtime).flat(),
            environment.realtime.callProfile(),
            environment.realtime.profile(other),
            environment.realtime.requireModel(other).flat(),
            environment.realtime.credentialsConfigured(other),
            environment.realtime.callCredentials().valid,
        )
    }

    private fun migratedOk(): VoiceModelEnvironment {
        val setup = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        setup.environment.migrateLegacy { legacy }
        assertTrue(setup.catalog.state.value.legacyMigrationComplete)
        assertFalse(setup.catalog.state.value.projected)
        return setup.environment
    }

    @Test fun `migration success, migration failure and a corrupt catalog resolve the same voice identity`() {
        val expected = identity(migratedOk())

        // 迁移失败:目录写不进去
        val writeFails = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        val onDisk = writeFails.backend.value
        writeFails.backend.failWrites = true
        writeFails.environment.migrateLegacy { legacy }
        assertNotNull(writeFails.environment.migrationError)
        assertFalse(writeFails.catalog.state.value.legacyMigrationComplete)
        assertEquals(expected, identity(writeFails.environment))
        assertEquals("the projection never reaches disk", onDisk, writeFails.backend.value)

        // 迁移失败:密钥存不进去(目录这次没有换)
        val secretFails = Setup(MemoryVoiceCatalogBackend(), migrated = false, secrets = MemoryCredentials().apply { failWrites = true })
        secretFails.environment.migrateLegacy { legacy }
        assertNotNull(secretFails.environment.migrationError)
        assertEquals(expected, identity(secretFails.environment))
        assertTrue(secretFails.secrets.values.isEmpty())

        // 迁移失败:严格读旧设置抛了,宽松读还读得出
        val strictReadFails = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        strictReadFails.environment.migrateLegacy(object : LegacyVoiceSnapshotSource {
            override fun readSnapshot(): LegacyVoiceSnapshot = throw IOException("unreadable")
            override fun readForProjection(): LegacyVoiceSnapshot = legacy
        })
        assertNotNull(strictReadFails.environment.migrationError)
        assertEquals(expected, identity(strictReadFails.environment))

        // 迁移过,落盘的目录读不出:身份照旧可用,错误照旧报给目录页,目录照旧不让写
        val corrupt = Setup(MemoryVoiceCatalogBackend("not-json {{{"), migrated = true)
        corrupt.environment.migrateLegacy { legacy }
        assertEquals(VoiceCatalogError.ReadFailed, corrupt.catalog.state.value.error)
        assertTrue(corrupt.catalog.state.value.legacyMigrationComplete)
        assertEquals(expected, identity(corrupt.environment))
        assertEquals("not-json {{{", corrupt.backend.value)
        assertEquals(0, corrupt.backend.writes)
        assertTrue(runCatching { corrupt.environment.tts.select(null) }.isFailure)
    }

    @Test fun `the projection is recomputed from the legacy settings and never overrides a migrated catalog`() {
        var current = legacy
        val setup = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        setup.backend.failWrites = true
        setup.environment.migrateLegacy { current }
        assertEquals(RealtimeSelectionController.legacyProfileRef("default", CallVoiceProfile().model), setup.environment.realtime.current())

        // 没迁成时设置页改的还是旧设置:改完重算,运行路径跟着变,密钥也现取
        current = legacy.copy(
            speech = legacy.speech.copy(selection = SpeechChoice.Off),
            realtime = legacy.realtime.copy(
                profiles = legacy.realtime.profiles.map {
                    if (it.profile.id == "openai") it.copy(credentials = VoiceCredentials(apiKey = "sk-rotated")) else it
                },
                activeProfileId = "openai",
            ),
        )
        setup.environment.projectLegacy()
        assertEquals(SttSelection.Off, setup.environment.stt.current())
        assertEquals("realtime:openai", setup.environment.realtime.current()?.serviceId)
        assertTrue(setup.environment.realtime.credentials().valid)
        assertEquals("sk-rotated", setup.environment.realtime.requireModel(setup.environment.realtime.current()!!).account.credentials.apiKey)

        // 迁移成功的目录才是准的:之后旧设置再变也不动它
        val ok = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        ok.environment.migrateLegacy { current }
        val before = ok.catalog.state.value
        current = legacy
        ok.environment.projectLegacy()
        assertEquals(before, ok.catalog.state.value)
    }

    @Test fun removingALegacyProfileDropsItsProjection() {
        var current = legacy
        val setup = Setup(MemoryVoiceCatalogBackend(), migrated = false, secrets = MemoryCredentials().apply { failWrites = true })
        setup.environment.migrateLegacy { current }
        assertTrue(setup.catalog.state.value.models.any { it.serviceId == "realtime:openai" })

        current = legacy.copy(realtime = legacy.realtime.copy(profiles = legacy.realtime.profiles.take(1)))
        setup.environment.projectLegacy()
        val visible = setup.catalog.state.value
        assertTrue(visible.services.none { it.id == "realtime:openai" })
        assertTrue(visible.models.none { it.serviceId == "realtime:openai" })
        assertTrue(visible.verifications.none { it.ref.serviceId == "realtime:openai" })
        assertEquals("realtime:default", visible.selections.realtime?.serviceId)
    }

    @Test fun unrelatedWritesPersistOnlyTheBaseCatalogUntilMigrationSucceeds() {
        val setup = Setup(MemoryVoiceCatalogBackend(), migrated = false, secrets = MemoryCredentials().apply { failWrites = true })
        val before = setup.catalog.state.value
        setup.environment.migrateLegacy { legacy }
        val projected = setup.catalog.state.value
        assertEquals(before, setup.catalog.editableState.value)
        val enabled = !before.selections.thinkUseFallbackChain
        setup.backend.failWrites = true
        assertTrue(runCatching { setup.catalog.setThinkUseFallbackChain(enabled) }.isFailure)
        assertEquals(projected, setup.catalog.state.value)
        setup.backend.failWrites = false
        setup.catalog.setThinkUseFallbackChain(enabled)
        val saved = VoiceCatalogStore(setup.backend).state.value
        assertEquals(before.copy(selections = before.selections.copy(thinkUseFallbackChain = enabled)), saved)
        assertEquals(projected.copy(selections = projected.selections.copy(thinkUseFallbackChain = enabled)), setup.catalog.state.value)

        setup.secrets.failWrites = false
        setup.environment.migrateLegacy { legacy }
        assertTrue(setup.catalog.state.value.legacyMigrationComplete)
        assertFalse(setup.catalog.state.value.projected)
    }

    @Test fun `a legacy entry that cannot be converted is dropped from the projection but fails the migration`() {
        val broken = legacy.copy(
            speech = LegacySpeechSnapshot(selection = SpeechChoice.FunAsr("not a url")),
        )
        assertTrue(runCatching { LegacyVoiceProjection.of(broken) }.isFailure)

        val projected = LegacyVoiceProjection.of(broken, lenient = true).snapshot
        assertEquals(SttSelection.Off, projected.selections.stt)
        assertEquals(VoiceModelRef("provider:p1", "tts-1", VoiceCapability.TTS), projected.selections.tts)
        assertEquals(RealtimeSelectionController.legacyProfileRef("default", CallVoiceProfile().model), projected.selections.realtime)
    }

    @Test fun `an unmigrated catalog keeps its own entries under the projection`() {
        val setup = Setup(MemoryVoiceCatalogBackend(), migrated = false)
        // 还没迁移时目录里已有的:系统朗读选的引擎、通话思考要不要用备援链
        setup.environment.tts.setSystemEngine("com.example.tts")
        setup.catalog.setThinkUseFallbackChain(false)
        setup.backend.failWrites = true

        setup.environment.migrateLegacy { legacy }

        assertEquals("com.example.tts", setup.environment.tts.systemEngine())
        assertFalse(setup.catalog.state.value.selections.thinkUseFallbackChain)
        assertEquals(VoiceModelRef("provider:p1", "tts-1", VoiceCapability.TTS), setup.environment.tts.current())
    }
}
