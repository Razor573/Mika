package com.wangzan101.mika.voice.model

import com.wangzan101.mika.settings.VoiceChoice
import com.wangzan101.mika.voice.BailianProtocol
import com.wangzan101.mika.voice.BailianRegion
import com.wangzan101.mika.voice.FunAsrProtocol
import com.wangzan101.mika.voice.SpeechChoice
import com.wangzan101.mika.voice.TranscribeMethod
import java.security.MessageDigest

/** 旧语音设置投影出来的目录条目,和这些条目自带账号的密钥(按凭据编号)。 */
class LegacyVoiceProjection internal constructor(
    val snapshot: VoiceCatalogSnapshot,
    val credentials: Map<String, VoiceCredentials>,
) {
    companion object {
        /**
         * 「旧档案 → 目录条目」的转换:纯函数,不读不写任何存储,同样的旧数据每次算出同样的条目和编号。
         * 一次性迁移把它的结果写进目录([LegacyVoiceMigration]);迁移没成、或落盘的目录读不出时,
         * [VoiceModelEnvironment] 把它的结果放进内存里的目录,运行路径照样只认 [VoiceModel] 和 binding。
         *
         * [lenient] 为假(迁移用)时旧数据有一处不合规就抛,整次迁移不写;为真(运行时投影用)时跳过不合规的那一条,
         * 指向它的选择落回「不用 / 系统朗读 / 没选」,其余照常可用。
         */
        fun of(legacy: LegacyVoiceSnapshot, lenient: Boolean = false): LegacyVoiceProjection {
            val credentials = LinkedHashMap<String, VoiceCredentials>()
            legacy.speech.doubaoCredentials?.let { credentials[migrationSecretId(DOUBAO_SERVICE)] = it }
            legacy.speech.bailianCredentials.forEach { (region, value) ->
                credentials[migrationSecretId(bailianServiceId(region))] = value
            }
            legacy.realtime.profiles.forEach { profile ->
                profile.credentials?.let { credentials[migrationSecretId(realtimeServiceId(profile.profile.id))] = it }
            }
            return LegacyVoiceProjection(CatalogBuilder(legacy, lenient).build(), credentials)
        }

        /** 迁移给自带账号起的凭据编号都带这个前缀。 */
        const val SECRET_PREFIX = "legacy-migration:"
    }
}

sealed interface MigrationResult {
    data object AlreadyMigrated : MigrationResult
    data object Migrated : MigrationResult
    data class Failed(val error: VoiceModelError) : MigrationResult
}

/** Builds the complete new catalog first, writes owned secrets, then atomically activates it. */
class LegacyVoiceMigration(
    private val source: LegacyVoiceSnapshotSource,
    private val catalog: VoiceCatalogStore,
    private val credentials: VoiceCredentialStore,
) {
    @Synchronized
    fun migrateIfNeeded(): MigrationResult {
        if (catalog.state.value.legacyMigrationComplete) return MigrationResult.AlreadyMigrated
        return try {
            val projection = LegacyVoiceProjection.of(source.readSnapshot())
            projection.credentials.forEach { (secretId, value) -> credentials.save(secretId, value) }
            catalog.replaceAfterMigration(projection.snapshot.copy(legacyMigrationComplete = true))
            MigrationResult.Migrated
        } catch (error: Exception) {
            MigrationResult.Failed(VoiceModelError.from(error))
        }
    }
}

private class CatalogBuilder(legacy: LegacyVoiceSnapshot, private val lenient: Boolean) {
    private val legacySpeech = legacy.speech
    private val legacyTts = legacy.tts
    private val legacyRealtime = legacy.realtime
    private val services = LinkedHashMap<String, VoiceService>()
    private val models = LinkedHashMap<ModelKey, VoiceModel>()
    private val verifications = mutableListOf<VoiceVerificationRecord>()

    /** 宽松时一条旧数据不合规只丢这一条。 */
    private inline fun entry(add: () -> Unit) {
        try {
            add()
        } catch (error: VoiceModelError) {
            if (!lenient) throw error
        }
    }

    private fun has(ref: VoiceModelRef): Boolean = models[ModelKey(ref.serviceId, ref.modelId)]?.let {
        when (ref.capability) {
            VoiceCapability.STT -> it.stt != null
            VoiceCapability.TTS -> it.tts != null
            VoiceCapability.REALTIME -> it.realtime != null
        }
    } == true

    fun build(): VoiceCatalogSnapshot {
        addService(SttSelectionController.SYSTEM_STT_SERVICE)
        addModel(SttSelectionController.SYSTEM_STT_MODEL)
        addModel(TtsSelectionController.SYSTEM_TTS_MODEL)
        entry { addChoice(legacySpeech.selection) }
        legacySpeech.savedChoices.forEach { entry { addChoice(it) } }
        if (legacySpeech.doubaoCredentials != null) entry { addService(doubaoService()) }
        entry { addTts(legacyTts.choice) }
        legacyRealtime.profiles.forEach { entry { addRealtime(it) } }
        val stt = try {
            legacySpeech.selection.toSttSelection()
        } catch (error: VoiceModelError) {
            if (!lenient) throw error
            SttSelection.Off
        }
        return VoiceCatalogSnapshot(
            services = services.values.toList(),
            models = models.values.toList(),
            selections = VoiceSelections(
                stt = if (stt is SttSelection.Model && !has(stt.ref)) SttSelection.Off else stt,
                // 全新安装(没有旧朗读选择)默认落在内置系统 TTS;已有的云端选择原样保留。
                tts = legacyTts.choice?.ref()?.takeIf(::has) ?: TtsSelectionController.SYSTEM_TTS_REF,
                realtime = legacyRealtime.profiles.firstOrNull {
                    it.profile.id == legacyRealtime.activeProfileId
                }?.let { realtimeRef(it.profile) }?.takeIf(::has),
            ),
            verifications = verifications.filter { has(it.ref) },
        )
    }

    private fun addChoice(choice: SpeechChoice) {
        when (choice) {
            SpeechChoice.Auto, SpeechChoice.System, SpeechChoice.Off -> Unit
            is SpeechChoice.Provider -> {
                addService(providerService(choice.providerId))
                addModel(
                    VoiceModel(
                        serviceId = providerServiceId(choice.providerId),
                        id = choice.model,
                        displayName = choice.model,
                        stt = choice.method.binding(),
                    ),
                )
            }
            is SpeechChoice.Doubao -> {
                addService(doubaoService())
                addModel(
                    VoiceModel(
                        serviceId = DOUBAO_SERVICE,
                        id = DOUBAO_MODEL,
                        displayName = "Doubao Streaming",
                        stt = SttBinding(SttProtocol.DoubaoStreaming, resourceId = choice.resourceId),
                    ),
                )
            }
            is SpeechChoice.FunAsr -> {
                val endpoint = FunAsrProtocol.normalize(choice.url)
                    ?: throw VoiceModelError.IncompleteConfig("Legacy Fun-ASR endpoint is invalid")
                val serviceId = funAsrServiceId(endpoint)
                addService(VoiceService(serviceId, "Fun-ASR", VoiceAccount.None))
                addModel(
                    VoiceModel(
                        serviceId = serviceId,
                        id = FUNASR_MODEL,
                        displayName = "Fun-ASR Streaming",
                        stt = SttBinding(
                            SttProtocol.FunAsrStreaming,
                            endpoint = endpoint,
                            language = choice.language.code,
                        ),
                    ),
                )
            }
            is SpeechChoice.Bailian -> {
                val workspace = BailianProtocol.workspace(choice.workspace)
                    ?: throw VoiceModelError.IncompleteConfig("Legacy Bailian business space is invalid")
                val serviceId = bailianServiceId(choice.region)
                addService(
                    VoiceService(
                        id = serviceId,
                        name = "Bailian ${choice.region.name}",
                        account = VoiceAccount.VoiceOwned(migrationSecretId(serviceId)),
                    ),
                )
                addModel(
                    VoiceModel(
                        serviceId = serviceId,
                        id = choice.model,
                        displayName = choice.model,
                        stt = SttBinding(
                            SttProtocol.BailianStreaming,
                            endpoint = choice.region.endpoint(workspace),
                            region = choice.region.name,
                            businessSpace = workspace,
                            language = choice.language.code,
                        ),
                    ),
                )
            }
        }
    }

    private fun addTts(choice: VoiceChoice?) {
        if (choice == null) return
        addService(providerService(choice.providerId))
        addModel(
            VoiceModel(
                serviceId = providerServiceId(choice.providerId),
                id = choice.model,
                displayName = choice.model,
                tts = TtsBinding(
                    when (choice.protocol) {
                        TtsProtocol.OpenAiSpeech, TtsProtocol.GeminiTts -> choice.protocol
                        // 旧朗读选择只有这两种接口
                        else -> throw VoiceModelError.IncompleteConfig("Legacy TTS choice has an unsupported protocol")
                    },
                ),
            ),
        )
    }

    private fun addRealtime(snapshot: LegacyRealtimeProfileSnapshot) {
        val profile = snapshot.profile
        val serviceId = realtimeServiceId(profile.id)
        addService(
            VoiceService(
                id = serviceId,
                name = profile.name,
                account = VoiceAccount.VoiceOwned(migrationSecretId(serviceId)),
            ),
        )
        addModel(
            VoiceModel(
                serviceId = serviceId,
                id = profile.model,
                displayName = profile.name,
                realtime = RealtimeBinding(
                    protocol = profile.protocol,
                    endpoint = profile.endpoint,
                    speaker = profile.speaker,
                ),
            ),
        )
        val ref = realtimeRef(profile)
        if (profile.connectionTested) {
            verifications += VoiceVerificationRecord(ref, VoiceVerification.Verified)
        }
        profile.audioVerifications.sorted().forEach { key ->
            verifications += VoiceVerificationRecord(ref, VoiceVerification.Verified, key)
        }
    }

    private fun addService(service: VoiceService) {
        val existing = services[service.id]
        if (existing == null) {
            services[service.id] = service
        } else if (existing.account != service.account && !lenient) {
            throw VoiceModelError.IncompleteConfig("Conflicting legacy voice accounts")
        }
    }

    private fun addModel(model: VoiceModel) {
        val key = ModelKey(model.serviceId, model.id)
        val existing = models[key]
        if (existing == null) {
            models[key] = model
            return
        }
        if (existing.stt != null && model.stt != null && existing.stt != model.stt ||
            existing.tts != null && model.tts != null && existing.tts != model.tts ||
            existing.realtime != null && model.realtime != null && existing.realtime != model.realtime
        ) {
            // 宽松时先登记的(当前选中的那个)留着
            if (lenient) return
            throw VoiceModelError.IncompleteConfig("Conflicting legacy voice model bindings")
        }
        models[key] = existing.copy(
            stt = existing.stt ?: model.stt,
            tts = existing.tts ?: model.tts,
            realtime = existing.realtime ?: model.realtime,
        )
    }
}


private data class ModelKey(val serviceId: String, val modelId: String)

private const val DOUBAO_SERVICE = "stt-doubao"
private const val DOUBAO_MODEL = "doubao"
private const val FUNASR_MODEL = "funasr"

private fun TranscribeMethod.binding(): SttBinding = when (this) {
    TranscribeMethod.AudioTranscriptions -> SttBinding(SttProtocol.AudioTranscriptions)
    TranscribeMethod.ChatInputAudio -> SttBinding(SttProtocol.ChatInputAudio)
    TranscribeMethod.GeminiInline -> SttBinding(SttProtocol.GeminiInline)
    TranscribeMethod.ChatInputAudioUri -> SttBinding(
        SttProtocol.ChatInputAudio,
        chatInputData = ChatInputAudioData.DataUri,
    )
    TranscribeMethod.ChatInputAudioOnly -> SttBinding(
        SttProtocol.ChatInputAudio,
        chatInputData = ChatInputAudioData.DataUri,
        includeTranscriptionInstruction = false,
    )
}

private fun SpeechChoice.toSttSelection(): SttSelection = when (this) {
    SpeechChoice.Auto -> SttSelection.Auto
    SpeechChoice.Off -> SttSelection.Off
    SpeechChoice.System -> SttSelection.Model(VoiceModelRef("android-system", "system-stt", VoiceCapability.STT))
    is SpeechChoice.Provider -> SttSelection.Model(
        VoiceModelRef(providerServiceId(providerId), model, VoiceCapability.STT),
    )
    is SpeechChoice.Doubao -> SttSelection.Model(
        VoiceModelRef("stt-doubao", "doubao", VoiceCapability.STT),
    )
    is SpeechChoice.FunAsr -> {
        val endpoint = FunAsrProtocol.normalize(url)
            ?: throw VoiceModelError.IncompleteConfig("Legacy Fun-ASR endpoint is invalid")
        SttSelection.Model(VoiceModelRef(funAsrServiceId(endpoint), "funasr", VoiceCapability.STT))
    }
    is SpeechChoice.Bailian -> SttSelection.Model(
        VoiceModelRef(bailianServiceId(region), model, VoiceCapability.STT),
    )
}

private fun VoiceChoice.ref() = VoiceModelRef(providerServiceId(providerId), model, VoiceCapability.TTS)

private fun realtimeRef(profile: com.wangzan101.mika.calls.CallVoiceProfile) =
    VoiceModelRef(realtimeServiceId(profile.id), profile.model, VoiceCapability.REALTIME)

private fun doubaoService() = VoiceService(
    id = "stt-doubao",
    name = "Doubao",
    account = VoiceAccount.VoiceOwned(migrationSecretId("stt-doubao")),
)

private fun providerService(providerId: String) = VoiceService(
    id = providerServiceId(providerId),
    name = providerId,
    account = VoiceAccount.ExistingProvider(providerId),
)

private fun providerServiceId(providerId: String) = "provider:$providerId"
private fun bailianServiceId(region: BailianRegion) = "stt-bailian:${region.name.lowercase()}"
private fun realtimeServiceId(profileId: String) = "realtime:$profileId"
private fun migrationSecretId(serviceId: String) = LegacyVoiceProjection.SECRET_PREFIX + serviceId

private fun funAsrServiceId(normalizedUrl: String): String {
    val hash = MessageDigest.getInstance("SHA-256").digest(normalizedUrl.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return "stt-funasr:$hash"
}
