package com.wangzan101.mika.localmodel

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.ModelReply
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.model.StopReason
import com.wangzan101.mika.core.model.ToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Light-role-only [ChatModel] wrapper around a downloaded `.litertlm` Gemma file.
 *
 * Intentionally declares `toolCalls = false`, `vision = false`, `reasoning = false` so it can never
 * be selected as the main phone-control model. Loads `com.google.ai.edge.litertlm` reflectively at
 * runtime when present and throws `IllegalStateException("litertlm_runtime_unavailable")` when absent
 * so [com.wangzan101.mika.core.model.local.LocalLightRouter] cleanly escalates to cloud.
 */
class LiteRtLmChatModel(
    private val modelFile: File,
    override val name: String = modelFile.nameWithoutExtension,
    private val backendInvoke: ((File, String) -> String)? = null,
) : ChatModel {
    override val capabilities: Capabilities = Capabilities(
        toolCalls = false,
        vision = false,
        contextTokens = 8_192,
        reasoning = false,
    )

    override suspend fun complete(
        system: String,
        messages: List<Message>,
        tools: List<ToolSpec>,
    ): ModelReply = withContext(Dispatchers.Default) {
        if (!modelFile.isFile) {
            throw IllegalStateException("litertlm_model_missing")
        }
        val prompt = buildPrompt(system, messages)
        val output = if (backendInvoke != null) {
            backendInvoke.invoke(modelFile, prompt)
        } else {
            invokeLiteRtLmReflectively(modelFile, prompt)
        }
        ModelReply(
            parts = listOf(Part.Text(output.trim())),
            stopReason = StopReason.EndTurn,
            usage = null,
        )
    }

    private fun buildPrompt(system: String, messages: List<Message>): String = buildString {
        if (system.isNotBlank()) {
            append("System: ").append(system.trim()).append("\n\n")
        }
        for (message in messages) {
            val label = when (message.role) {
                Role.System -> "System"
                Role.User -> "User"
                Role.Assistant -> "Assistant"
                Role.Tool -> "Tool"
            }
            val text = message.parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }.trim()
            if (text.isNotEmpty()) {
                append(label).append(": ").append(text).append("\n")
            }
        }
        append("Assistant:")
    }

    private fun invokeLiteRtLmReflectively(file: File, prompt: String): String {
        val engineClass = try {
            Class.forName(LITERTLM_ENGINE_CLASS)
        } catch (_: Throwable) {
            throw IllegalStateException("litertlm_runtime_unavailable")
        }
        return try {
            val configClass = Class.forName(LITERTLM_CONFIG_CLASS)
            val configCtor = configClass.constructors.firstOrNull { ctor ->
                ctor.parameterTypes.size == 1 && ctor.parameterTypes[0] == String::class.java
            } ?: throw IllegalStateException("litertlm_runtime_unavailable")
            val config = configCtor.newInstance(file.absolutePath)
            val engineCtor = engineClass.constructors.firstOrNull { ctor ->
                ctor.parameterTypes.size == 1 && ctor.parameterTypes[0].isAssignableFrom(configClass)
            } ?: throw IllegalStateException("litertlm_runtime_unavailable")
            val engine = engineCtor.newInstance(config)
            try {
                engineClass.methods.firstOrNull { it.name == "initialize" && it.parameterTypes.isEmpty() }
                    ?.invoke(engine)
                val createSession = engineClass.methods.firstOrNull { it.name == "createSession" && it.parameterTypes.isEmpty() }
                    ?: throw IllegalStateException("litertlm_runtime_unavailable")
                val session = createSession.invoke(engine)
                val generate = session.javaClass.methods.firstOrNull {
                    it.name == "generateContent" && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java
                } ?: throw IllegalStateException("litertlm_runtime_unavailable")
                val response = generate.invoke(session, prompt)
                response?.toString().orEmpty()
            } finally {
                runCatching {
                    engineClass.methods.firstOrNull { it.name == "close" && it.parameterTypes.isEmpty() }?.invoke(engine)
                }
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: Throwable) {
            throw IllegalStateException("litertlm_runtime_unavailable: ${e.message ?: e::class.simpleName}", e)
        }
    }

    companion object {
        private const val LITERTLM_ENGINE_CLASS = "com.google.ai.edge.litertlm.Engine"
        private const val LITERTLM_CONFIG_CLASS = "com.google.ai.edge.litertlm.EngineConfig"

        fun isRuntimeAvailable(): Boolean = runCatching {
            Class.forName(LITERTLM_ENGINE_CLASS)
            true
        }.getOrDefault(false)
    }
}
