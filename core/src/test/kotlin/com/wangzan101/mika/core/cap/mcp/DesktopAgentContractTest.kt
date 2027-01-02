package com.wangzan101.mika.core.cap.mcp

import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real phone-side HTTP client and desktop bridge. Only the desktop agent itself is simulated. */
class DesktopAgentContractTest {
    @Test(timeout = 30_000) fun pairsAndRequiresDesktopConsentForEveryTask() = runBlocking {
        val agent = MockWebServer()
        agent.start()
        val script = File("../tools/mcp/desktop_agent.py").absolutePath
        val process = ProcessBuilder(System.getProperty("mika.python", "python3"), script,
            "--port", "0", "--agent-port", agent.port.toString()).apply {
            environment()["MIKA_DESKTOP_AGENT_KEY"] = "desktop-only"
            environment()["PYTHONIOENCODING"] = "utf-8"
            redirectError(ProcessBuilder.Redirect.INHERIT)
        }.start()
        try {
            val terminal = process.inputStream.bufferedReader()
            val input = process.outputStream.bufferedWriter()
            val url = terminal.readLine()
            val token = terminal.readLine().substringAfter("Token: ")
            val http = OkHttpClient()
            val endpoint = HttpMcpEndpoint.connect("desktop", url, http,
                headers = mapOf("Authorization" to "Bearer $token"), timeoutSec = 10).getOrThrow()
            try {
                val tool = endpoint.tools().single()
                assertEquals("desktop_task", tool.name)
                assertEquals(true, tool.annotations.destructiveHint)
                val args = buildJsonObject { put("task", "整理本次会议") }
                suspend fun call(allow: Boolean): McpResult {
                    val response = async(Dispatchers.IO) { endpoint.call(tool.name, args) }
                    assertEquals("", terminal.readLine())
                    assertEquals("Desktop task: 整理本次会议", terminal.readLine())
                    val code = terminal.readLine().substringAfter("Type ").substringBefore(" ")
                    input.write(if (allow) code else "deny")
                    input.newLine()
                    input.flush()
                    return response.await()
                }
                assertTrue(call(false).isError)
                assertEquals(0, agent.requestCount)
                agent.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"已整理"}}]}"""))
                assertEquals("已整理", call(true).text)
                val request = agent.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/v1/chat/completions", request.path)
                assertEquals("Bearer desktop-only", request.getHeader("Authorization"))
                val data = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                assertEquals("整理本次会议", data.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
                assertEquals(1, agent.requestCount)
            } finally {
                endpoint.close()
            }
        } finally {
            process.destroyForcibly().waitFor(3, TimeUnit.SECONDS)
            agent.shutdown()
        }
    }
}
