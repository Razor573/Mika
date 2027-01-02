package com.wangzan101.mika.core.dictation

import com.wangzan101.mika.core.run.record.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

enum class DictationTier(val id: String) {
    MlKitGenAi("mlkit_genai"),
    CloudGoogle("google"),
    CloudGroq("groq"),
    LocalOnDevice("local_ondevice"),
    AndroidRecognizer("android_recognizer");

    fun displayName(): String = when (this) {
        MlKitGenAi -> "ML Kit"
        CloudGoogle -> "Gemini"
        CloudGroq -> "Groq"
        LocalOnDevice -> "local model"
        AndroidRecognizer -> "Android recognizer"
    }
}

data class DictationAttempt(
    val tier: DictationTier,
    val ok: Boolean,
    val timedOut: Boolean = false,
    val error: String? = null,
    val latencyMs: Long = 0L,
)

data class DictationTranscript(
    val text: String,
    val tier: DictationTier,
    val language: String?,
    val attempts: List<DictationAttempt>,
)

class DictationException(
    val attempts: List<DictationAttempt>,
    message: String = formatMessage(attempts),
) : RuntimeException(message) {
    companion object {
        fun formatMessage(attempts: List<DictationAttempt>): String {
            val tried = attempts.map { it.tier.displayName() }.distinct().joinToString(", ")
            return if (tried.isEmpty()) {
                "Could not transcribe speech (no dictation engines configured). Check network or install an offline voice pack in Settings -> Models -> Speech input."
            } else {
                "Could not transcribe speech (tried: $tried). Check network or install an offline voice pack in Settings -> Models -> Speech input."
            }
        }
    }
}

fun interface DictationEngine {
    suspend fun transcribe(
        audioPcm16kMono: ShortArray,
        language: String?,
        onPartial: (String) -> Unit,
    ): String
}

class DictationLadder(
    private val engines: Map<DictationTier, DictationEngine>,
    private val cloudTimeoutMs: Long = DEFAULT_CLOUD_TIMEOUT_MS,
    private val preferredCloud: DictationTier = DictationTier.CloudGoogle,
    private val isPaused: () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun transcribe(
        audioPcm16kMono: ShortArray,
        language: String? = null,
        onPartial: (String) -> Unit = {},
    ): DictationTranscript {
        if (isPaused()) {
            throw IllegalStateException("mika_paused")
        }

        val attempts = mutableListOf<DictationAttempt>()
        for (tier in executionOrder()) {
            val engine = engines[tier] ?: continue
            val startMs = clock()
            try {
                val timeoutMs = when {
                    tier.isCloud() -> cloudTimeoutMs
                    tier == DictationTier.AndroidRecognizer -> RECOGNIZER_TIMEOUT_MS
                    else -> null
                }
                val rawText = if (timeoutMs != null) {
                    val result = withTimeoutOrNull(timeoutMs) {
                        engine.transcribe(audioPcm16kMono, language, onPartial)
                    }
                    if (result == null) {
                        attempts += DictationAttempt(
                            tier = tier,
                            ok = false,
                            timedOut = true,
                            error = "timeout",
                            latencyMs = elapsedSince(startMs),
                        )
                        continue
                    }
                    result
                } else {
                    engine.transcribe(audioPcm16kMono, language, onPartial)
                }

                val trimmed = rawText.trim()
                if (trimmed.isEmpty()) {
                    attempts += DictationAttempt(
                        tier = tier,
                        ok = false,
                        timedOut = false,
                        error = "empty_transcript",
                        latencyMs = elapsedSince(startMs),
                    )
                    continue
                }

                attempts += DictationAttempt(
                    tier = tier,
                    ok = true,
                    timedOut = false,
                    error = null,
                    latencyMs = elapsedSince(startMs),
                )
                return DictationTranscript(
                    text = trimmed,
                    tier = tier,
                    language = language,
                    attempts = attempts.toList(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                attempts += DictationAttempt(
                    tier = tier,
                    ok = false,
                    timedOut = false,
                    error = Redactor.text(e.message ?: e::class.simpleName ?: "error"),
                    latencyMs = elapsedSince(startMs),
                )
            }
        }

        throw DictationException(attempts.toList())
    }

    private fun executionOrder(): List<DictationTier> {
        val firstCloud = if (preferredCloud == DictationTier.CloudGroq) {
            DictationTier.CloudGroq
        } else {
            DictationTier.CloudGoogle
        }
        val secondCloud = if (firstCloud == DictationTier.CloudGroq) {
            DictationTier.CloudGoogle
        } else {
            DictationTier.CloudGroq
        }
        return listOf(
            DictationTier.MlKitGenAi,
            firstCloud,
            secondCloud,
            DictationTier.LocalOnDevice,
            DictationTier.AndroidRecognizer,
        )
    }

    private fun DictationTier.isCloud(): Boolean =
        this == DictationTier.CloudGoogle || this == DictationTier.CloudGroq

    private fun elapsedSince(startMs: Long): Long = (clock() - startMs).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_CLOUD_TIMEOUT_MS: Long = 4_500L
        // Some system recognizers never report a final result or an error.
        private const val RECOGNIZER_TIMEOUT_MS = 30_000L
    }
}
