package com.wangzan101.mika.core.self

import com.wangzan101.mika.core.assembly.toolDispatcher
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.run.Attendance
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunOrigin
import com.wangzan101.mika.core.run.RunProvenance
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.tool.ActionPass
import com.wangzan101.mika.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginAccessPolicyTest {

    private fun spec(
        origin: RunOrigin = RunOrigin.Ui,
        attendance: Attendance = Attendance.Present,
        groupChat: Boolean = false,
        ownerParent: Boolean = false,
        readOnly: Boolean = false,
        guest: Boolean = false,
    ): RunSpec = RunSpec(
        id = RunId("test"),
        goal = "test goal",
        threadId = "thread-1",
        provenance = RunProvenance(
            origin = origin,
            attendance = attendance,
            groupChat = groupChat,
            ownerParent = ownerParent,
        ),
        readOnly = readOnly,
        guest = guest,
    )

    @Test
    fun defaultsMatchSecureBaseline() {
        val policy = OriginAccessPolicy()

        val mcp = policy.capabilitiesFor(AccessOrigin.ExternalMcp)
        assertTrue(mcp.normalTasks)
        assertTrue(mcp.phoneControl)
        assertTrue(mcp.fileAccess)
        assertFalse(mcp.settingsRead)
        assertFalse(mcp.settingsWrite)
        assertFalse(mcp.diagnosticsRead)

        val trigger = policy.capabilitiesFor(AccessOrigin.Trigger)
        assertTrue(trigger.normalTasks)
        assertTrue(trigger.phoneControl)
        assertTrue(trigger.fileAccess)
        assertFalse(trigger.settingsRead)
        assertFalse(trigger.settingsWrite)
        assertFalse(trigger.diagnosticsRead)

        val guest = policy.capabilitiesFor(AccessOrigin.GuestChat)
        assertTrue(guest.normalTasks)
        assertFalse(guest.phoneControl)
        assertFalse(guest.fileAccess)
        assertFalse(guest.settingsRead)
        assertFalse(guest.settingsWrite)
        assertFalse(guest.diagnosticsRead)

        val readOnly = policy.capabilitiesFor(AccessOrigin.ReadOnly)
        assertTrue(readOnly.normalTasks)
        assertFalse(readOnly.phoneControl)
        assertTrue(readOnly.fileAccess)
        assertFalse(readOnly.settingsRead)
        assertFalse(readOnly.settingsWrite)
        assertFalse(readOnly.diagnosticsRead)
    }

    @Test
    fun everyToggleWorksOnAndOffPerOrigin() {
        val runSpecs = mapOf(
            AccessOrigin.ExternalMcp to spec(origin = RunOrigin.Mcp, attendance = Attendance.Unattended),
            AccessOrigin.Trigger to spec(origin = RunOrigin.Trigger, attendance = Attendance.Unattended),
            AccessOrigin.GuestChat to spec(origin = RunOrigin.Channel, guest = true),
            AccessOrigin.ReadOnly to spec(origin = RunOrigin.Ui, readOnly = true),
        )

        for (origin in AccessOrigin.entries) {
            val runSpec = runSpecs.getValue(origin)
            for (cap in AccessCapability.entries) {
                val enabledPolicy = OriginAccessPolicy().withToggle(origin, cap, true)
                val enabled = enabledPolicy.resolve(runSpec, conditionCheck = false)
                assertFalse(enabled.isOwner)
                assertEquals(origin, enabled.origin)
                assertTrue("$origin / $cap should be enabled", enabled.allows(cap))
                assertTrue(cap in enabled.grants)
                assertFalse(cap in enabled.denials)

                val disabledPolicy = enabledPolicy.withToggle(origin, cap, false)
                val disabled = disabledPolicy.resolve(runSpec, conditionCheck = false)
                assertFalse(disabled.isOwner)
                assertEquals(origin, disabled.origin)
                assertFalse("$origin / $cap should be disabled", disabled.allows(cap))
                assertFalse(cap in disabled.grants)
                assertTrue(cap in disabled.denials)
            }
        }
    }

    @Test
    fun classifyAndResolveHandleOwnerChildAndConditionCheckInvariants() {
        val allEnabled = OriginAccessPolicy(
            origins = AccessOrigin.entries.associateWith {
                OriginCapabilitySet(
                    normalTasks = true,
                    phoneControl = true,
                    settingsRead = true,
                    settingsWrite = true,
                    diagnosticsRead = true,
                    fileAccess = true,
                )
            },
        )

        // Owner UI & private channel
        assertNull(allEnabled.classify(spec(origin = RunOrigin.Ui), conditionCheck = false))
        val ownerUi = allEnabled.resolve(spec(origin = RunOrigin.Ui), conditionCheck = false)
        assertTrue(ownerUi.isOwner)
        assertNull(ownerUi.origin)
        assertEquals(AccessCapability.entries.toSet(), ownerUi.grants)
        assertTrue(ownerUi.denials.isEmpty())

        val ownerChannel = allEnabled.resolve(spec(origin = RunOrigin.Channel), conditionCheck = false)
        assertTrue(ownerChannel.isOwner)
        assertNull(ownerChannel.origin)

        // Unattended UI -> Trigger; group chat -> GuestChat
        assertEquals(
            AccessOrigin.Trigger,
            allEnabled.classify(spec(origin = RunOrigin.Ui, attendance = Attendance.Unattended), conditionCheck = false),
        )
        assertEquals(
            AccessOrigin.GuestChat,
            allEnabled.classify(spec(origin = RunOrigin.Channel, groupChat = true), conditionCheck = false),
        )
        assertEquals(
            AccessOrigin.GuestChat,
            allEnabled.classify(spec(origin = RunOrigin.Trigger, groupChat = true), conditionCheck = false),
        )

        // Child and conditionCheck NEVER get settings or diagnostics even if policy enables all toggles.
        val child = allEnabled.resolve(spec(origin = RunOrigin.Child, ownerParent = true), conditionCheck = false)
        assertFalse(child.isOwner)
        assertTrue(child.normalTasks)
        assertTrue(child.phoneControl)
        assertTrue(child.fileAccess)
        assertFalse(child.settingsRead)
        assertFalse(child.settingsWrite)
        assertFalse(child.diagnosticsRead)

        val condition = allEnabled.resolve(spec(origin = RunOrigin.Ui), conditionCheck = true)
        assertFalse(condition.isOwner)
        assertEquals(AccessOrigin.ReadOnly, condition.origin)
        assertFalse(condition.settingsRead)
        assertFalse(condition.settingsWrite)
        assertFalse(condition.diagnosticsRead)
    }

    @Test
    fun readOnlySelfConfigDelegatesReadsAndBlocksWrites() {
        var pace = "standard"
        val audit = mutableListOf<SettingsAuditEntry>()
        val backing = SettingsRegistry(
            entriesProvider = {
                listOf(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "phone.operating_pace",
                            name = "Phone operating pace",
                            category = "phone",
                            description = "Speed",
                            type = SettingType.Enum,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.NextTask,
                            choices = listOf("fast", "standard"),
                        ),
                        read = { pace },
                        write = { n -> pace = n; SettingActionResult(pace) },
                    ),
                )
            },
            audit = SettingsAuditSink { audit += it },
        )

        val readOnly = ReadOnlySelfConfig(backing)
        assertEquals(listOf("phone"), readOnly.categories())
        assertEquals(1, readOnly.list("phone").size)
        assertEquals(1, readOnly.search("pace").size)
        assertEquals("standard", readOnly.get("phone.operating_pace")?.currentValue)
        assertEquals(1, readOnly.options().size)

        val applyOut = readOnly.apply("phone.operating_pace", "fast", confirmed = true, source = "external_mcp")
        assertTrue(applyOut is SettingWriteOutcome.Blocked)
        assertEquals("standard", pace)

        val setErr = readOnly.set("phone.operating_pace", "fast")
        assertEquals("Settings write is disabled for this origin.", setErr)
        assertEquals("standard", pace)
        assertTrue(audit.isEmpty())

        val writeOnly = WriteOnlySelfConfig(backing)
        val write = writeOnly.apply("phone.operating_pace", "fast", source = "external_mcp")
        assertTrue(write is SettingWriteOutcome.Applied)
        assertEquals("fast", pace)
        assertEquals("[hidden]", (write as SettingWriteOutcome.Applied).oldDisplay)
        assertEquals("[hidden]", write.newDisplay)
        assertEquals("external_mcp", audit.single().source)
    }

    @Test
    fun settingsRegistryBlocksAccessToggleWritesFromNonOwnerSourcesAndTagsMcpToolWrites() = runBlocking {
        var mcpSettingsWrite = false
        var pace = "standard"
        val audit = mutableListOf<SettingsAuditEntry>()
        val reg = SettingsRegistry(
            entriesProvider = {
                listOf(
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "access.external_mcp.settings_write",
                            name = "External MCP settings write",
                            category = "access",
                            description = "Allow MCP to write settings",
                            type = SettingType.Boolean,
                            sensitivity = SettingSensitivity.Destructive,
                            effect = SettingEffect.Immediate,
                            aliases = listOf("mcp_settings_write"),
                        ),
                        read = { mcpSettingsWrite.toString() },
                        write = { n ->
                            mcpSettingsWrite = SettingsRegistry.parseBoolean(n) == true
                            SettingActionResult(mcpSettingsWrite.toString())
                        },
                    ),
                    SettingEntry(
                        definition = SettingDefinition(
                            id = "phone.operating_pace",
                            name = "Phone operating pace",
                            category = "phone",
                            description = "Speed",
                            type = SettingType.Enum,
                            sensitivity = SettingSensitivity.Normal,
                            effect = SettingEffect.NextTask,
                            choices = listOf("fast", "standard"),
                        ),
                        read = { pace },
                        write = { n -> pace = n; SettingActionResult(pace) },
                    ),
                )
            },
            audit = SettingsAuditSink { audit += it },
            clock = { 1_700_000_000_000L },
        )

        for (src in listOf("external_mcp", "trigger", "guest_chat", "read_only")) {
            val direct = reg.apply("access.external_mcp.settings_write", "true", confirmed = true, source = src)
            assertTrue("$src should be blocked", direct is SettingWriteOutcome.Blocked)
            assertEquals(SettingsAuditOutcome.BlockedGuardrail.wire, audit.last().outcome)
            assertEquals(src, audit.last().source)

            val alias = reg.apply("mcp_settings_write", "true", confirmed = true, source = src)
            assertTrue("$src alias should be blocked", alias is SettingWriteOutcome.Blocked)
            assertEquals(SettingsAuditOutcome.BlockedGuardrail.wire, audit.last().outcome)
            assertEquals(src, audit.last().source)

            val probe = reg.apply("access.unknown.flag", "true", confirmed = true, source = src)
            assertTrue("$src probe should be blocked", probe is SettingWriteOutcome.Blocked)
            assertEquals(SettingsAuditOutcome.BlockedGuardrail.wire, audit.last().outcome)
            assertEquals(src, audit.last().source)
        }
        assertFalse(mcpSettingsWrite)

        for (ownerSrc in listOf("chat", "ui", "owner")) {
            val toggle = ownerSrc == "ui"
            val allowed = reg.apply("access.external_mcp.settings_write", toggle.toString(), confirmed = true, source = ownerSrc)
            assertTrue("$ownerSrc should be allowed", allowed is SettingWriteOutcome.Applied)
            assertEquals(toggle, mcpSettingsWrite)
            assertEquals(ownerSrc, audit.last().source)
        }

        // SettingsSet tags RunOrigin.Mcp writes as external_mcp and blocks access.* writes.
        val mcpTools = toolDispatcher(
            FakeScreen(),
            runSpec = spec(origin = RunOrigin.Mcp, attendance = Attendance.Unattended),
            selfConfig = reg,
        )
        val mcpPace = mcpTools.execute(
            Part.ToolCall("1", SETTINGS_SET, """{"id":"phone.operating_pace","value":"fast"}"""),
            ActionPass(),
        ).content
        assertTrue(mcpPace["ok"]!!.jsonPrimitive.boolean)
        assertEquals("external_mcp", audit.last().source)
        assertEquals("fast", pace)

        val mcpAccess = mcpTools.execute(
            Part.ToolCall("2", SETTINGS_SET, """{"id":"access.external_mcp.settings_write","value":"true"}"""),
            ActionPass(),
        ).content
        assertFalse(mcpAccess["ok"]!!.jsonPrimitive.boolean)
        assertEquals("blocked", mcpAccess["error"]!!.jsonPrimitive.content)
        assertEquals("external_mcp", audit.last().source)
        assertEquals(SettingsAuditOutcome.BlockedGuardrail.wire, audit.last().outcome)
    }
}
