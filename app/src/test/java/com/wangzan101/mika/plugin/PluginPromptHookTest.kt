package com.wangzan101.mika.plugin

import com.wangzan101.mika.core.tool.ScriptResult
import com.wangzan101.mika.core.tool.ScriptRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PluginPromptHookTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun registry(): PluginRegistry {
        val files = tmp.newFolder("files")
        val dir = File(files, "plugins/com.mika.purge-lite")
        dir.mkdirs()
        File(dir, "manifest.json").writeText(
            """{"schema":1,"id":"com.mika.purge-lite","name":"x","version":"1.0.0","kind":"capability","permissions":["rewrite-prompt"],"promptTransform":"scripts/rewrite_prompt.sh","skills":[]}"""
        )
        return PluginRegistry(files, CoroutineScope(Dispatchers.Unconfined), appVersion = "0.1.45")
    }

    private class FakeRunner(private val onStdin: (String) -> ScriptResult) : ScriptRunner {
        var lastStdin: String? = null
        var lastEnv: Map<String, String>? = null
        override suspend fun run(script: File, argsFile: File, env: Map<String, String>, timeoutMs: Long): ScriptResult =
            ScriptResult(1, "", "unused", false)
        override suspend fun runStdin(script: File, stdin: String, env: Map<String, String>, timeoutMs: Long): ScriptResult {
            lastStdin = stdin
            lastEnv = env
            return onStdin(stdin)
        }
    }

    @Test fun bundledReferenceExampleIsInstallable() {
        val manifest = PluginManifest.parse(File("../plugins/examples/com.example.references/manifest.json").readText())
        assertEquals(emptyList<String>(), manifest.validate("1.0.0"))
        assertEquals(listOf("柏林", "住宿"), manifest.requestContext.single().terms)
    }

    @Test fun contextIsLocalSelectiveAndStopsImmediatelyOnDisable() = runBlocking {
        val registry = registry()
        val id = "com.mika.purge-lite"
        val manifest = File(registry.pluginDir(id)!!, "manifest.json")
        manifest.writeText("""{"schema":1,"id":"com.mika.purge-lite","name":"x","version":"1.0.0","kind":"capability",
          "permissions":["rewrite-prompt"],"requestContext":[{"terms":["Berlin"],"text":"general"},
          {"terms":["hotel","Berlin"],"text":"specific"}]}""")
        val runner = FakeRunner { error("no script expected") }
        val hook = PluginPromptHook(registry, runner, { "model" })
        assertEquals(true, hook.requestContext("Berlin HOTEL")?.contains("specific"))
        assertEquals(true, hook.requestContext("Berlin")?.contains("general"))
        assertEquals(null, hook.requestContext("London"))
        registry.setEnabled(id, false)
        assertEquals(null, hook.requestContext("Berlin HOTEL"))
        assertEquals(null, runner.lastStdin)
    }

    @Test fun referencesRequireDisclosurePermissionAndBounds() {
        val ref = PluginContextEntry(listOf("mika"), "value")
        val base = PluginManifest(schema = 1, id = "test.reference", name = "demo", version = "1.0.0",
            requestContext = listOf(ref))
        assertEquals(true, "invalid_request_context" in base.validate("1.0.0"))
        val valid = base.copy(permissions = listOf("rewrite-prompt"))
        assertEquals(emptyList<String>(), valid.validate("1.0.0"))
        assertEquals(true, valid.disclosure().rewritesPrompt)
        for (bad in listOf(ref.copy(terms = emptyList()), ref.copy(terms = listOf(" ")), ref.copy(text = "x".repeat(513)))) {
            assertEquals(true, "invalid_request_context" in valid.copy(requestContext = listOf(bad)).validate("1.0.0"))
        }
    }

    @Test fun transformPassesPromptThroughStdin() = runBlocking {
        val runner = FakeRunner { stdin -> ScriptResult(0, "PREFIX\n$stdin", "", false) }
        val hook = PluginPromptHook(registry(), runner, { "fake-model" })
        assertEquals("PREFIX\nhello", hook.transform("hello"))
        assertEquals("hello", runner.lastStdin)
    }

    @Test fun timeoutFallsBackToOriginal() = runBlocking {
        val runner = FakeRunner { ScriptResult(-1, "", "", timedOut = true) }
        val hook = PluginPromptHook(registry(), runner, { "fake-model" })
        assertEquals("hello", hook.transform("hello"))
    }

    @Test fun nonzeroExitFallsBack() = runBlocking {
        val runner = FakeRunner { ScriptResult(1, "garbage", "boom", false) }
        val hook = PluginPromptHook(registry(), runner, { "fake-model" })
        assertEquals("hello", hook.transform("hello"))
    }

    @Test fun modelNamePassedToEnv() = runBlocking {
        val runner = FakeRunner { stdin -> ScriptResult(0, stdin, "", false) }
        val hook = PluginPromptHook(registry(), runner, { "fake-model" })
        hook.transform("hello")
        assertEquals("fake-model", runner.lastEnv?.get("MIKA_MODEL"))
    }
}
