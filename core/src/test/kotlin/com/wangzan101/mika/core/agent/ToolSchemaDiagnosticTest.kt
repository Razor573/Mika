package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.model.ModelAccessErrors
import com.wangzan101.mika.core.model.ModelHttp
import com.wangzan101.mika.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ToolSchemaDiagnosticTest {
    @Test fun structuredPathSelectsOnlyTheRejectedTool() {
        val specs = listOf(ToolSpec("settings_list", "List", "{}"), ToolSpec("mcp_demo__list", "List", "{}"))
        val body = """{"error":{"message":"Invalid schema","param":"tools[1].function.parameters","code":"invalid_function_parameters","other":"private"}}"""
        val error = ModelHttp.chatError(400, null, body, "demo")
        val excluded = ToolSchemaGuard.identifyOffendingTools(error, specs, { null }, { false }, emptySet())
        assertEquals("mcp_demo__list", excluded.single().name)
        assertEquals("Invalid schema", ModelAccessErrors.detail(body))
        assertFalse(ModelAccessErrors.diagnosticDetail(body).contains("private"))
        assertEquals("Invalid schema", ModelAccessErrors.diagnosticDetail(body.replace("tools[1]", "private")))
    }
}
