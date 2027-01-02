package com.wangzan101.mika.plugin

import com.wangzan101.mika.core.tool.ScriptRunner
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 提示词钩子:把拼好的系统提示词依次过每个启用了 `promptTransform` 的插件脚本(stdin 进原提示词、stdout 出改写后)。
 * 单个脚本 3 秒超时或非零退出就用原提示词继续;`MIKA_MODEL` 进脚本环境,按模型作用域。结果按(内容 + 模型)缓存。
 */
class PluginPromptHook(
    private val registry: PluginRegistry,
    private val runner: ScriptRunner,
    private val modelName: () -> String,
    private val env: () -> Map<String, String> = { emptyMap() },
    private val timeoutMs: Long = 3000,
) {
    private val cache = mutableMapOf<String, String>()

    /** 只把当前任务本轮命中的资料交给模型。每次复核插件启用状态,不进入 transform 的缓存。 */
    suspend fun requestContext(words: String): String? = withContext(Dispatchers.IO) {
        if (words.isBlank()) return@withContext null
        val records = registry.enabledPlugins().filter { "rewrite-prompt" in it.permissions }
        val hits = linkedSetOf<String>()
        for (record in records) {
            ensureActive()
            val manifest = registry.manifest(record.id) ?: continue
            if (manifest.id != record.id || "rewrite-prompt" !in manifest.permissions || manifest.requestContext.size > 32) continue
            val best = manifest.requestContext.filter { entry ->
                entry.valid() && entry.terms.all { words.contains(it.trim(), ignoreCase = true) }
            }.maxByOrNull { it.terms.size } ?: continue
            if (registry.record(record.id) != record) continue
            hits += buildJsonObject { put("plugin", record.id); put("reference", best.text) }.toString()
            if (hits.size == 3) break
        }
        hits.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    suspend fun transform(prompt: String): String {
        val key = "$prompt\u0000${modelName()}"
        cache[key]?.let { return it }
        var out = prompt
        for (record in registry.enabledPlugins()) {
            val m = registry.manifest(record.id) ?: continue
            val scriptPath = m.promptTransform ?: continue
            val dir = registry.pluginDir(record.id) ?: continue
            val result = runner.runStdin(File(dir, scriptPath), out, env() + ("MIKA_MODEL" to modelName()), timeoutMs)
            if (!result.timedOut && result.exitCode == 0) out = result.stdout
        }
        cache[key] = out
        return out
    }
}
