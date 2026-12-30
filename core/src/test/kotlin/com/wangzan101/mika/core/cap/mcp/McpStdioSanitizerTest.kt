package com.wangzan101.mika.core.cap.mcp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class McpStdioSanitizerTest {

    @Test fun everythingPresetDropsWorkspaceAndFallsBackToStdio() {
        val bin = "/opt/mika/mcp-cache/npm-_modelcontextprotocol_server-everything-2.3.1/node_modules/.bin/mcp-server-everything"
        assertEquals(listOf(bin, "stdio"), McpStdioSanitizer.sanitizeArgv("everything", listOf(bin, "/workspace")))
        assertEquals(listOf(bin, "stdio"), McpStdioSanitizer.sanitizeArgv(null, listOf(bin, "/workspace", "--extra")))
        assertEquals(listOf(bin), McpStdioSanitizer.sanitizeArgv("everything", listOf(bin)))
        assertEquals(listOf(bin, "stdio"), McpStdioSanitizer.sanitizeArgv("everything", listOf(bin, "stdio")))
        assertEquals(listOf(bin, "sse"), McpStdioSanitizer.sanitizeArgv("everything", listOf(bin, "sse")))
        assertEquals(listOf(bin, "streamableHttp"), McpStdioSanitizer.sanitizeArgv("everything", listOf(bin, "streamableHttp")))
    }

    @Test fun filesystemPresetKeepsWorkspaceArg() {
        val bin = "/opt/mika/mcp-cache/npm-_modelcontextprotocol_server-filesystem-2.4.0/node_modules/.bin/mcp-server-filesystem"
        assertEquals(listOf(bin, "/workspace"), McpStdioSanitizer.sanitizeArgv("filesystem", listOf(bin, "/workspace")))
    }

    @Test fun postgresPresetBridgesDatabaseUrlWithoutExposingSecretInArgv() {
        val bin = "/opt/mika/mcp-cache/npm-_modelcontextprotocol_server-postgres-0.6.2/node_modules/.bin/mcp-server-postgres"
        val secretUrl = "postgresql://user:super-secret-pass@db.example.com:5432/prod"
        val sanitized = McpStdioSanitizer.sanitizeArgv("postgres", listOf(bin), mapOf("DATABASE_URL" to secretUrl))
        assertEquals("/bin/sh", sanitized[0])
        assertTrue(sanitized.any { it.contains("\$DATABASE_URL") })
        assertEquals(bin, sanitized.last())
        assertTrue("secret must never enter argv", sanitized.none { it.contains("super-secret-pass") })
    }

    @Test fun editedCustomCommandsUnderPresetIdsAreNotClobbered() {
        val customEverything = listOf("node", "/workspace/my-server.js", "--flag")
        assertEquals(
            customEverything,
            McpStdioSanitizer.sanitizeArgv("everything", customEverything),
        )

        val customPostgres = listOf("/usr/local/bin/my-pg-wrapper")
        assertEquals(
            customPostgres,
            McpStdioSanitizer.sanitizeArgv(
                "postgres",
                customPostgres,
                mapOf("DATABASE_URL" to "postgresql://user:pass@host/db"),
            ),
        )
    }

    @Test fun mergeEnvironmentPreservesAndPrependsPythonPath() {
        val merged = McpStdioSanitizer.mergeEnvironment(
            packageEnv = mapOf("PYTHONPATH" to "/opt/mika/mcp-cache/pypi-fetch/lib/python3.12/site-packages"),
            presetEnv = mapOf("PYTHONPATH" to "/custom/lib", "API_KEY" to "val"),
        )
        assertEquals("/opt/mika/mcp-cache/pypi-fetch/lib/python3.12/site-packages:/custom/lib", merged["PYTHONPATH"])
        assertEquals("val", merged["API_KEY"])
    }

    @Test fun stdioEndpointSurfacesRedactedStderrOnStartupExit() = runBlocking {
        val launcher = McpStdioLauncher { _, _, _ ->
            object : McpStdioProcess {
                override val stdin = ByteArrayOutputStream()
                override val stdout = ByteArrayInputStream(ByteArray(0))
                override val stderr = ByteArrayInputStream(
                    "Unknown transport: /workspace\nAuthorization: Bearer sk-supersecrettoken1234567890\n".toByteArray(),
                )
                override fun close() {}
            }
        }
        val result = StdioMcpEndpoint.connect("everything", listOf("mcp-server-everything", "/workspace"), launcher, "w")
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue("must keep standard prefix: $msg", "MCP stdio server closed its output" in msg)
        assertTrue("must include real stderr reason: $msg", "Unknown transport: /workspace" in msg)
        assertFalse("must redact secrets in stderr: $msg", "sk-supersecrettoken1234567890" in msg)
    }
}
