package com.wangzan101.mika.core.model.local

import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class LightProviderMode(val id: String) {
    Local("local"),
    Cloud("cloud"),
    Auto("auto"),
}

enum class SmallTaskKind(val id: String) {
    Title("title"),
    Triage("triage"),
    Classification("classification"),
    DictationCleanup("dictation_cleanup"),
    OfflineFallback("offline_fallback"),
}

class LocalLightRouter(
    private val mode: () -> LightProviderMode,
    private val localModel: () -> ChatModel?,
    private val cloudModel: () -> ChatModel?,
    private val localTimeoutMs: Long = 8_000L,
    private val onEscalation: (SmallTaskKind, String) -> Unit = { _, _ -> },
) {
    suspend fun askSmallTask(
        kind: SmallTaskKind,
        system: String,
        messages: List<Message>,
    ): ModelReply {
        return when (mode()) {
            LightProviderMode.Auto -> askAuto(kind, system, messages)
            LightProviderMode.Local -> askLocal(kind, system, messages)
            LightProviderMode.Cloud -> askCloud(kind, system, messages)
        }
    }

    fun isUncertain(reply: ModelReply): Boolean {
        val text = reply.parts
            .filterIsInstance<Part.Text>()
            .joinToString(" ") { it.text }
            .trim()
        if (text.isEmpty()) return true
        val lower = text.lowercase(Locale.ROOT)
        return UNCERTAINTY_MARKERS.any { it in lower }
    }

    private suspend fun askAuto(
        kind: SmallTaskKind,
        system: String,
        messages: List<Message>,
    ): ModelReply {
        val local = localModel()
        val cloud = cloudModel()
        if (local == null) {
            onEscalation(kind, "local_unavailable")
            return callCloudOrThrow(cloud, system, messages, "no_model_available")
        }

        val localOutcome = callLocal(local, system, messages)
        if (localOutcome.reply != null) {
            if (isUncertain(localOutcome.reply)) {
                onEscalation(kind, "local_uncertain")
                return cloud?.complete(system, messages, emptyList()) ?: localOutcome.reply
            }
            return localOutcome.reply
        }

        val reason = localOutcome.failureReason ?: "local_error"
        onEscalation(kind, reason)
        if (cloud != null) {
            return cloud.complete(system, messages, emptyList())
        }
        throw localOutcome.error ?: IllegalStateException(reason)
    }

    private suspend fun askLocal(
        kind: SmallTaskKind,
        system: String,
        messages: List<Message>,
    ): ModelReply {
        val local = localModel()
        val cloud = cloudModel()
        if (local == null) {
            if (cloud != null) {
                onEscalation(kind, "local_unavailable")
                return cloud.complete(system, messages, emptyList())
            }
            throw IllegalStateException("local_model_unavailable")
        }

        val localOutcome = callLocal(local, system, messages)
        if (localOutcome.reply != null) {
            return localOutcome.reply
        }

        val reason = localOutcome.failureReason ?: "local_error"
        if (cloud != null) {
            onEscalation(kind, reason)
            return cloud.complete(system, messages, emptyList())
        }
        throw localOutcome.error ?: IllegalStateException(reason)
    }

    private suspend fun askCloud(
        kind: SmallTaskKind,
        system: String,
        messages: List<Message>,
    ): ModelReply {
        val cloud = cloudModel()
        val local = localModel()
        if (cloud == null) {
            if (kind == SmallTaskKind.OfflineFallback && local != null) {
                return local.complete(system, messages, emptyList())
            }
            throw IllegalStateException("cloud_model_unavailable")
        }

        return try {
            cloud.complete(system, messages, emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (kind == SmallTaskKind.OfflineFallback && local != null) {
                val fallback = callLocal(local, system, messages)
                fallback.reply ?: throw (fallback.error ?: e)
            } else {
                throw e
            }
        }
    }

    private suspend fun callLocal(
        local: ChatModel,
        system: String,
        messages: List<Message>,
    ): LocalOutcome {
        return try {
            val reply = withTimeoutOrNull(localTimeoutMs) {
                local.complete(system, messages, emptyList())
            }
            if (reply == null) {
                LocalOutcome(reply = null, failureReason = "local_timeout", error = null)
            } else {
                LocalOutcome(reply = reply, failureReason = null, error = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val msg = e.message ?: e::class.simpleName ?: "error"
            LocalOutcome(reply = null, failureReason = "local_error:$msg", error = e)
        }
    }

    private suspend fun callCloudOrThrow(
        cloud: ChatModel?,
        system: String,
        messages: List<Message>,
        missingMessage: String,
    ): ModelReply {
        val target = cloud ?: throw IllegalStateException(missingMessage)
        return target.complete(system, messages, emptyList())
    }

    private data class LocalOutcome(
        val reply: ModelReply?,
        val failureReason: String?,
        val error: Throwable?,
    )

    companion object {
        private val UNCERTAINTY_MARKERS = listOf(
            "i'm not sure",
            "i am not sure",
            "cannot determine",
            "uncertain",
            "unsure",
            "unable to decide",
        )
    }
}
