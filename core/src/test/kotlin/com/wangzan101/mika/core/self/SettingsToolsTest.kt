package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.record.Redactor
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.AskPort
import com.wangzan101.mika.core.tool.FakeScreen
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.Verb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsToolsTest {

    private fun testRegistry(auditOut: MutableList<SettingsAuditEntry> = mutableListOf()): SettingsRegistry {
        var pace = "standard"
        var secret = ""
        var memoryCount = 5
        return SettingsRegistry(
            entriesProvider = {
                listOf(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "phone.operating_pace",
                            name = "Phone operating pace",
                            category = "phone",
                            description = "Speed of taps and gestures",
                            type = SettingType.Enum,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.NextTask,
                            choices = listOf("fast", "standard", "human"),
                            aliases = listOf("operating_pace"),
                        ),
                        read = { pace },
                        write = { n -> pace = n; SettingActionResult(pace) },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "provider.openai.key",
                            name = "OpenAI API key",
                            category = "credentials",
                            description = "Encrypted OpenAI API key",
                            type = SettingType.Secret,
                            sensitivity = SettingSensitivity.Sensitive,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { if (secret.isBlank()) "not set" else "set (1 key)" },
                        write = { n ->
                            val had = secret.isNotBlank()
                            secret = n
                            SettingActionResult(if (had) "key replaced" else "key set", skipReadBack = true)
                        },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "memory.clear_all",
                            name = "Clear all memory",
                            category = "memory",
                            description = "Erase all memories",
                            type = SettingType.Action,
                            sensitivity = SettingSensitivity.Destructive,
                            effect = SettingEffect.Immediate,
                        ),
                        read = { "$memoryCount memories" },
                        validate = { _, raw ->
                            if (raw.trim().equals("clear", ignoreCase = true)) SettingValidation.Ok("clear")
                            else SettingValidation.Invalid("Pass 'clear' to wipe memory.")
                        },
                        confirmationSummary = { cur, _ -> "Permanently wipe $cur." },
                        write = {
                            memoryCount = 0
                            SettingActionResult("cleared", skipReadBack = true)
                        },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "updates.status",
                            name = "App version",
                            category = "updates",
                            description = "Current version",
                            type = SettingType.String,
                            sensitivity = SettingSensitivity.ReadOnly,
                            effect = SettingEffect.ReadOnly,
                            readOnlyReason = "Version is immutable.",
                        ),
                        read = { "0.1.75 (76)" },
                    ),
                )
            },
            audit = SettingsAuditSink { auditOut += it },
            clock = { 1_700_000_000_000L },
        )
    }

    private fun askReturning(reply: String?, captured: MutableList<String>? = null): AskPort = object : AskPort {
        override suspend fun awaitAnswer(prompt: String, options: List<String>?): String? = error("use phone confirmation")
        override suspend fun awaitOwnerAnswer(prompt: String, options: List<String>?): String? {
            captured?.add(prompt)
            return reply
        }
    }

    @Test fun readToolsAreReadAndSetIsWriteAndNoConfirmedParam() = runBlocking {
        val reg = testRegistry()
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)
        assertEquals(Risk.Read, SettingsList.risk)
        assertEquals(Risk.Read, SettingsSearch.risk)
        assertEquals(Risk.Read, SettingsGet.risk)
        assertEquals(Risk.Write, SettingsSet.risk)
        assertTrue(SettingsSet.offScreen)
        // executeRead accepts read tools and rejects settings_set
        val setViaRead = tools.executeRead(Part.ToolCall("s", SETTINGS_SET, """{"id":"phone.operating_pace","value":"fast"}""")).content.toString()
        assertTrue(setViaRead, setViaRead.contains("not_a_read"))
        assertEquals("standard", reg.get("phone.operating_pace")!!.currentValue)
        // LLM must never have a 'confirmed' parameter on settings_set to bypass confirmation
        assertFalse("confirmed" in SettingsSet.def.props.keys)
    }

    @Test fun listSearchGetAndSetFlowWorks() = runBlocking {
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = testRegistry(audit)
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)

        val listed = tools.executeRead(Part.ToolCall("1", SETTINGS_LIST, """{"category":"phone"}""")).content
        assertEquals(1, listed["settings"]!!.jsonArray.size)

        val searched = tools.executeRead(Part.ToolCall("2", SETTINGS_SEARCH, """{"query":"operating pace"}""")).content
        assertEquals("phone.operating_pace", searched["settings"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)

        val got = tools.executeRead(Part.ToolCall("3", SETTINGS_GET, """{"id":"phone.operating_pace"}""")).content
        assertEquals("standard", got["value"]!!.jsonPrimitive.content)

        val changed = tools.execute(Part.ToolCall("4", SETTINGS_SET, """{"id":"phone.operating_pace","value":"fast"}"""), ActionPass()).content
        assertTrue(changed["ok"]!!.jsonPrimitive.boolean)
        assertEquals("standard", changed["old_value"]!!.jsonPrimitive.content)
        assertEquals("fast", changed["new_value"]!!.jsonPrimitive.content)
        assertEquals("next_task", changed["effect"]!!.jsonPrimitive.content)
        assertEquals(1, audit.size)
        assertEquals("applied", audit[0].outcome)
    }

    @Test fun failedReadBackNeverReportsSuccessfulWrite() {
        var written = false
        val reg = SettingsRegistry(entriesProvider = {
            listOf(SettingEntry(
                definition = SettingDefinition("phone.example", "Example", "phone", "Example",
                    SettingType.Boolean, SettingSensitivity.Normal, SettingEffect.Immediate),
                read = { if (written) error("private failure") else "false" },
                write = { written = true; SettingActionResult("true") },
            ))
        })
        val result = reg.apply("phone.example", "true")
        assertTrue(written)
        assertTrue(result is SettingWriteOutcome.Blocked)
        assertFalse(result.toString().contains("private failure"))
    }

    @Test fun cancellingModelSwitchStopsTheBlockingProbeBeforeWrite() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var selected = "old"
        val reg = SettingsRegistry(entriesProvider = {
            listOf(SettingEntry(
                definition = SettingDefinition("model.main", "Main model", "models", "Change model",
                    SettingType.String, SettingSensitivity.Normal, SettingEffect.NextTask, aliases = listOf("chat_model")),
                read = { selected },
                validate = { _, raw -> SettingValidation.Ok(raw) },
                write = {
                    runBlocking {
                        started.complete(Unit)
                        withTimeout(5000) { release.await() }
                    }
                    selected = it
                    SettingActionResult(it)
                },
            ))
        })
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)
        val job = launch(Dispatchers.Default) {
            tools.execute(Part.ToolCall("1", SETTINGS_SET, """{"id":"chat_model","value":"new"}"""), ActionPass())
        }
        try {
            withTimeout(5000) { started.await() }
            withTimeout(5000) { job.cancelAndJoin() }
        } finally {
            release.complete(Unit)
        }
        assertEquals("old", selected)
    }

    @Test fun secretIsNeverReturnedEchoedOrLogged() = runBlocking {
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = testRegistry(audit)
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)
        val secret1 = "sk-test-super-secret-value-99999"
        val secret2 = "sk-test-second-secret-value-88888"

        val r1 = tools.execute(Part.ToolCall("1", SETTINGS_SET, """{"id":"provider.openai.key","value":"$secret1"}"""), ActionPass()).content
        assertTrue(r1["ok"]!!.jsonPrimitive.boolean)
        assertEquals("not set", r1["old_value"]!!.jsonPrimitive.content)
        assertEquals("key set", r1["new_value"]!!.jsonPrimitive.content)
        assertFalse(r1.toString().contains(secret1))
        assertFalse(r1.toString().contains("99999"))

        val r2 = tools.execute(Part.ToolCall("2", SETTINGS_SET, """{"id":"provider.openai.key","value":"$secret2"}"""), ActionPass()).content
        assertTrue(r2["ok"]!!.jsonPrimitive.boolean)
        assertEquals("key replaced", r2["new_value"]!!.jsonPrimitive.content)
        assertFalse(r2.toString().contains(secret2))
        assertFalse(r2.toString().contains("88888"))

        val readBack = tools.executeRead(Part.ToolCall("3", SETTINGS_GET, """{"id":"provider.openai.key"}""")).content
        assertEquals("set (1 key)", readBack["value"]!!.jsonPrimitive.content)
        assertFalse(readBack.toString().contains(secret2))

        for (entry in audit) {
            assertFalse(entry.toString().contains(secret1))
            assertFalse(entry.toString().contains(secret2))
        }

        // Redactor must always mask settings_set value args and PEM private keys
        val redactedArgs = Redactor.args(Verb.SettingsSet, """{"id":"provider.openai.key","value":"my-custom-raw-secret"}""", false)
        assertFalse(redactedArgs.contains("my-custom-raw-secret"))
        assertTrue(redactedArgs.contains(Redactor.MASK))

        val pem = "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQE\n-----END PRIVATE KEY-----"
        assertFalse(Redactor.text(pem).contains("MIIEvQ"))
    }

    @Test fun destructiveChangeRequiresExplicitUserConfirmation() = runBlocking {
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = testRegistry(audit)
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)

        // 1. Without AskPort (unattended): blocked, zero state change
        val unattended = tools.execute(Part.ToolCall("1", SETTINGS_SET, """{"id":"memory.clear_all","value":"clear"}"""), ActionPass()).content
        assertFalse(unattended["ok"]!!.jsonPrimitive.boolean)
        assertEquals("confirmation_unavailable", unattended["error"]!!.jsonPrimitive.content)
        assertEquals("5 memories", reg.get("memory.clear_all")!!.currentValue)

        // 2. User cancels / replies negatively: blocked, zero state change
        val prompts = mutableListOf<String>()
        tools.ctx.ask = askReturning("Cancel", prompts)
        val declined = tools.execute(Part.ToolCall("2", SETTINGS_SET, """{"id":"memory.clear_all","value":"clear"}"""), ActionPass()).content
        assertFalse(declined["ok"]!!.jsonPrimitive.boolean)
        assertEquals("confirmation_declined", declined["error"]!!.jsonPrimitive.content)
        assertEquals("5 memories", reg.get("memory.clear_all")!!.currentValue)
        assertTrue(prompts.last().contains("Permanently wipe 5 memories"))

        // 3. Ambiguous / negative reply mentioning confirm is NOT accepted
        tools.ctx.ask = askReturning("no, do not confirm")
        val ambiguous = tools.execute(Part.ToolCall("3", SETTINGS_SET, """{"id":"memory.clear_all","value":"clear"}"""), ActionPass()).content
        assertFalse(ambiguous["ok"]!!.jsonPrimitive.boolean)
        assertEquals("5 memories", reg.get("memory.clear_all")!!.currentValue)

        // 4. Explicit positive confirmation applies the change
        tools.ctx.ask = askReturning("Confirm")
        val approved = tools.execute(Part.ToolCall("4", SETTINGS_SET, """{"id":"memory.clear_all","value":"clear"}"""), ActionPass()).content
        assertTrue(approved["ok"]!!.jsonPrimitive.boolean)
        assertTrue(approved["confirmed"]!!.jsonPrimitive.boolean)
        assertEquals("0 memories", reg.get("memory.clear_all")!!.currentValue)
        assertEquals("confirmed_and_applied", audit.last().outcome)
    }

    @Test fun confirmationCannotBeReusedForAnotherTarget() = runBlocking {
        var target = "A"
        var removed: String? = null
        val reg = SettingsRegistry(entriesProvider = {
            listOf(SettingEntry(
                definition = SettingDefinition("schedules.remove", "Remove", "schedules", "Remove by goal",
                    SettingType.Action, SettingSensitivity.Destructive, SettingEffect.Immediate),
                read = { target },
                validate = { _, _ -> SettingValidation.Ok(target) },
                write = { removed = it; SettingActionResult(it) },
            ))
        })
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)
        tools.ctx.ask = object : AskPort {
            override suspend fun awaitAnswer(prompt: String, options: List<String>?) = error("expected owner")
            override suspend fun awaitOwnerAnswer(prompt: String, options: List<String>?): String {
                target = "B"
                return "Confirm"
            }
        }
        val reply = tools.execute(Part.ToolCall("1", SETTINGS_SET, """{"id":"schedules.remove","value":"daily"}"""), ActionPass())
        assertFalse(reply.content["ok"]!!.jsonPrimitive.boolean)
        assertEquals(null, removed)
    }

    @Test fun readOnlyIsBlocked() = runBlocking {
        val reg = testRegistry()
        val tools = toolDispatcher(FakeScreen(), selfConfig = reg)

        val roBlocked = tools.execute(Part.ToolCall("1", SETTINGS_SET, """{"id":"updates.status","value":"9.9.9"}"""), ActionPass()).content
        assertFalse(roBlocked["ok"]!!.jsonPrimitive.boolean)
        assertEquals("blocked", roBlocked["error"]!!.jsonPrimitive.content)
    }

    @Test fun toolsAreOmittedWhenPortIsNull() {
        val names = toolDispatcher(FakeScreen(), selfConfig = null).definitions().map { it.name }
        assertFalse(SETTINGS_LIST in names)
        assertFalse(SETTINGS_SEARCH in names)
        assertFalse(SETTINGS_GET in names)
        assertFalse(SETTINGS_SET in names)
    }

    @Test fun safeReadRedactsEmbeddedSecretsAndAuditRedactsValidationReasons() {
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = SettingsRegistry(
            entriesProvider = {
                listOf(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "mcp.custom.url",
                            name = "Custom URL",
                            category = "mcp",
                            description = "URL that may contain embedded credentials",
                            type = SettingType.String,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.NextTask,
                        ),
                        read = { "https://alice:top-secret-pw@mcp.example.com/sse" },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "mcp.custom.config",
                            name = "Custom Config",
                            category = "mcp",
                            description = "Sensitive JSON config",
                            type = SettingType.Json,
                            sensitivity = SettingSensitivity.Sensitive,
                            effect = SettingEffect.NextTask,
                        ),
                        read = { """{"url":"https://bob:pw123@host/mcp"}""" },
                        validate = { _, raw ->
                            if ("block" in raw) SettingValidation.Blocked("Blocked input: $raw")
                            else SettingValidation.Invalid("Rejected payload: $raw")
                        },
                        write = { SettingActionResult("ok") },
                    ),
                )
            },
            audit = SettingsAuditSink { audit += it },
            clock = { 1_700_000_000_000L },
        )

        // safeRead redacts URL credentials on both normal and sensitive entries
        val urlSnap = reg.get("mcp.custom.url")!!
        assertFalse(urlSnap.currentValue.contains("top-secret-pw"))
        assertTrue(urlSnap.currentValue.contains("***"))

        val cfgSnap = reg.get("mcp.custom.config")!!
        assertFalse(cfgSnap.currentValue.contains("pw123"))

        // Invalid validation reason and raw attempt are sanitized in BOTH return value and audit log
        val badSecret = """{"headers":{"Authorization":"Bearer sk-leak-test-1234567890123456"}}"""
        val invalid = reg.apply("mcp.custom.config", badSecret)
        assertTrue(invalid is SettingWriteOutcome.Invalid)
        assertFalse((invalid as SettingWriteOutcome.Invalid).reason.contains("sk-leak-test-1234567890123456"))
        assertFalse(audit.last().toString().contains("sk-leak-test-1234567890123456"))
        assertEquals("[redacted]", audit.last().newValue)

        // Blocked validation reason is also sanitized in BOTH return value and audit log
        val blockedSecret = """{"block":true,"token":"sk-blocked-secret-9876543210987654"}"""
        val blocked = reg.apply("mcp.custom.config", blockedSecret)
        assertTrue(blocked is SettingWriteOutcome.Blocked)
        assertFalse((blocked as SettingWriteOutcome.Blocked).reason.contains("sk-blocked-secret-9876543210987654"))
        assertFalse(audit.last().toString().contains("sk-blocked-secret-9876543210987654"))
    }
}
