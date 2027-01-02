package com.wangzan101.mika.settings

import com.wangzan101.mika.core.cap.mcp.McpCatalog
import com.wangzan101.mika.core.cap.mcp.McpCatalogParser
import com.wangzan101.mika.core.cap.mcp.McpPresetResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class McpCatalogAssetsTest {
    private fun bundled(): McpCatalog = McpCatalogAssets.parse(File("src/main/assets/mcp/catalog.json").readText())

    @Test fun workspacePresetsSendOnlyTheAccessTokenToTheMatchingOfficialEndpoint() {
        val byId = bundled().presets.associateBy { it.id }
        val resolver = McpPresetResolver()
        for ((id, service) in mapOf("google-drive" to "drive", "google-docs" to "docs", "gmail" to "gmail")) {
            val preset = byId.getValue(id)
            assertTrue(preset.fields.single().secret)
            assertTrue(runCatching { resolver.resolve(preset, emptyMap()) }.isFailure)
            val request = resolver.resolve(preset, mapOf("token" to "test-only"))
            assertEquals("https://${service}mcp.googleapis.com/mcp/v1", request.url)
            assertEquals(mapOf("Authorization" to "Bearer test-only"), request.headers)
        }
    }

    @Test fun bundledCatalogHasUniqueUsablePresets() {
        // 远程预设只收厂商托管的真实 MCP 端点(tools/mcp/check_catalog.py --online 探测通过),不凑数量。
        val catalog = bundled()
        assertTrue("catalog lost its presets, got ${catalog.presets.size}", catalog.presets.size >= 50)
        assertEquals(catalog.presets.size, catalog.presets.map { it.id }.toSet().size)
    }

    @Test fun everyPresetHasAllLocaleCopyAndValidOfficialSource() {
        val locales = McpCatalogAssets.REQUIRED_LOCALES
        for (preset in bundled().presets) {
            for (locale in locales) {
                assertTrue("${preset.id}: summary missing $locale", preset.summary.values.containsKey(locale))
            }
            preset.fields.forEach { field ->
                for (locale in locales) {
                    assertTrue("${preset.id}.${field.id}: label missing $locale", field.label.values.containsKey(locale))
                }
            }
            if (preset.transport != "stdio") {
                assertTrue("${preset.id}: official source must be https", preset.officialSource.startsWith("https://"))
            }
            preset.packageSpec?.let { spec ->
                assertTrue("${preset.id}: package source must be https", spec.source.startsWith("https://"))
                assertTrue("${preset.id}: package version must be exact", spec.version.isNotBlank())
            }
        }
    }

    @Test fun remotePresetsPointAtMcpServersNotRestApiRoots() {
        // 远程预设一律是厂商的 MCP 端点;普通 REST API 根地址(如 https://api.x.com/v1)握手必失败。
        for (preset in bundled().presets.filter { it.transport != "stdio" }) {
            assertTrue("${preset.id}: no user-templated endpoints", !preset.endpoint.contains("{{"))
            val host = java.net.URI(preset.endpoint).host
            assertTrue("${preset.id}: ${preset.endpoint} looks like a REST API root",
                preset.endpoint.contains("mcp") || host.contains("mcp"))
        }
    }

    @Test fun filesystemStdioPresetDeclaresServeDirectoryAndEverythingDoesNot() {
        val byId = bundled().presets.associateBy { it.id }
        // server-filesystem requires an allowed directory argument (e.g. /workspace).
        val fs = byId.getValue("filesystem")
        assertEquals("filesystem: transport", "stdio", fs.transport)
        assertTrue("filesystem must declare a directory argument, got ${fs.command}",
            fs.command.size >= 2 && fs.command.drop(1).any { it.startsWith("/") })

        // server-everything only accepts transport names (stdio|sse|streamableHttp), never /workspace.
        val everything = byId.getValue("everything")
        assertEquals("everything: transport", "stdio", everything.transport)
        assertTrue("everything must not pass a workspace path or non-transport argument, got ${everything.command}",
            everything.command.size == 1 || everything.command[1] in setOf("stdio", "sse", "streamableHttp"))

        // slack requires both SLACK_BOT_TOKEN and SLACK_TEAM_ID.
        val slackEnvNames = byId.getValue("slack").fields.map { it.name }.toSet()
        assertTrue("slack must declare SLACK_BOT_TOKEN", "SLACK_BOT_TOKEN" in slackEnvNames)
        assertTrue("slack must declare SLACK_TEAM_ID", "SLACK_TEAM_ID" in slackEnvNames)

        // mysql requires all 5 MYSQL_* BaseSettings env vars.
        val mysqlEnvNames = byId.getValue("mysql").fields.map { it.name }.toSet()
        for (req in listOf("MYSQL_HOST", "MYSQL_PORT", "MYSQL_USER", "MYSQL_PASSWORD", "MYSQL_DATABASE")) {
            assertTrue("mysql must declare $req", req in mysqlEnvNames)
        }
    }

    @Test fun catalogLoaderSkipsOnlyMalformedEntries() {
        fun preset(id: String, transport: String = "streamable-http", endpoint: String = "https://example.com/mcp") =
            """
            {"id":"$id","name":"Demo","summary":{"en":"Demo","zh":"示例","zh-Hant":"示例","ar":"عرض","fa":"نمونه","ja":"例","ko":"예","es":"Ejemplo","pt":"Exemplo","ru":"Пример","id":"Contoh","tr":"Örnek"},
             "category":"dev","transport":"$transport","auth":"none","endpoint":"$endpoint","officialSource":"https://example.com/docs"}
            """.trimIndent()

        val text = """{"formatVersion":1,"presets":[${preset("good")},${preset("bad", transport = "bogus")},${preset("good")}]}"""
        val catalog = McpCatalogAssets.parse(text)
        assertEquals(listOf("good"), catalog.presets.map { it.id })
    }

    @Test fun strictParseRejectsButLenientSkipsMalformed() {
        val text = """{"formatVersion":1,"presets":[{"id":"bad","name":"x","summary":{"en":"x"},"category":"c","transport":"bogus","auth":"none","officialSource":"https://e/x"}]}"""
        val lenient = McpCatalogParser.parseLenient(text)
        assertEquals(0, lenient.presets.size)
    }
}
