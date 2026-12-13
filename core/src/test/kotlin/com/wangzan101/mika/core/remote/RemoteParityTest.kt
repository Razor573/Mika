package com.wangzan101.mika.core.remote

import com.wangzan101.mika.core.calls.PhoneCallPort
import com.wangzan101.mika.core.calls.PhoneCallTask
import com.wangzan101.mika.core.device.CredentialKind
import com.wangzan101.mika.core.device.CredentialProbe
import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.device.DeviceAccessPort
import com.wangzan101.mika.core.device.DeviceAccessStore
import com.wangzan101.mika.core.device.DeviceCredential
import com.wangzan101.mika.core.device.DeviceState
import com.wangzan101.mika.core.mcp.FakeRemoteTasks
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.Base64

/** MCP 与 HTTP(CLI)两个入口能力对等:同一份服务方法和手机工具,同样的字段名。 */
class RemoteParityTest {
    @get:Rule val temp = TemporaryFolder()
    private var paused = false
    private val writes = mutableListOf<String>()
    private val calls = object : PhoneCallPort {
        override suspend fun state() = buildJsonObject { put("phase", "idle") }
        override suspend fun dial(number: String, simId: String?, task: PhoneCallTask?, ownerConversationId: String?): JsonObject {
            writes += "dial:$number"; return buildJsonObject { put("ok", true) }
        }
        override suspend fun answer(callId: String) = buildJsonObject { put("ok", true) }
        override suspend fun hangup(callId: String) = buildJsonObject { put("ok", true) }
        override suspend fun takeover() = buildJsonObject { put("ok", true) }
    }
    private val store = object : DeviceAccessStore {
        override val enabled = true
        override val credentialConfigured = false
        override val attemptBlocked = false
        override fun credential(): DeviceCredential? = null
        override fun beginAttempt(credential: DeviceCredential) = false
        override fun completeAttempt(credential: DeviceCredential) = Unit
    }
    private val device = object : DeviceAccessPort {
        override suspend fun state() = DeviceState(false, true, false, false, true, true)
        override suspend fun wake(): Boolean { writes += "wake"; return true }
        override suspend fun dismiss() = true
        override suspend fun probeCredential(kind: CredentialKind) = CredentialProbe(false)
        override suspend fun enter(credential: DeviceCredential) = false
    }

    private val fake = FakeRemoteTasks()
    private val attached = mutableListOf<List<String>>()
    private val files = object : RemoteTaskFiles {
        override val uploads by lazy { PendingUploads(temp.newFolder()) }
        override fun start(conversation: String, goal: String, files: List<Upload>, launch: (String) -> RemoteTask) = error("unused")
        override fun read(taskId: String, file: TaskFile, offset: Long) = "hello".toByteArray().copyOfRange(offset.toInt(), 5)
    }
    private val tasks = object : RemoteTasks by fake {
        override val fileAccess = files
        override fun scope(owner: String): RemoteTasks {
            val scoped = fake.scope(owner)
            return object : RemoteTasks by scoped {
                override val fileAccess = files.scope(owner)
                override fun start(goal: String, conversation: String?, requestId: String?, attachments: List<String>): StartOutcome {
                    attached += attachments
                    return scoped.start(goal, conversation, requestId, emptyList())
                }
            }
        }
    }
    private var events: List<com.wangzan101.mika.core.run.record.RunEvent> = emptyList()
    private val records = object : RunExportSource {
        override fun load(id: String) = if (fake.tasks.containsKey(id))
            RunExportLookup.Found(RunExportRecord(id, "mcp-c", null, null, events)) else RunExportLookup.Missing
    }
    private val endpoints by lazy { RemoteEndpoints(tasks, "test", device = DeviceAccess(device, store), calls = calls,
        records = records, paused = PauseFlag { paused }) }

    private fun http(method: String, path: String, body: String? = null): Pair<Int, JsonObject> {
        val r = endpoints.handle(HttpRequest(method, "/api/v1$path", mapOf("content-type" to "application/json"),
            (body ?: "").toByteArray(), InetAddress.getLoopbackAddress()))
        return r.status to Json.parseToJsonElement(r.body.decodeToString()).jsonObject
    }

    private fun mcp(name: String, args: String = "{}"): JsonObject {
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$args}}"""
        val r = endpoints.handle(HttpRequest("POST", "/mcp", mapOf("content-type" to "application/json", "accept" to "application/json, text/event-stream"),
            body.toByteArray(), InetAddress.getLoopbackAddress()))
        val result = Json.parseToJsonElement(r.body.decodeToString()).jsonObject.getValue("result").jsonObject
        val text = result.getValue("content").jsonArray[0].jsonObject.getValue("text").jsonPrimitive.content
        return if (result["isError"]?.jsonPrimitive?.content == "true") buildJsonObject { put("error", text) }
            else Json.parseToJsonElement(text).jsonObject
    }

    @Test fun httpReachesTheSamePhoneToolsAsMcp() {
        val caps = http("GET", "").second.getValue("capabilities").jsonArray.map { it.jsonPrimitive.content }
        assertTrue(caps.containsAll(listOf("device_control", "calls")))
        assertEquals(200, http("POST", "/device/wake", "{}").first)
        assertEquals(mcp("mika_call_state"), http("GET", "/calls").second)
        assertEquals(200, http("POST", "/calls/dial", """{"number":"10086"}""").first)
        assertEquals(listOf("wake", "dial:10086"), writes)
        // 参数校验是同一份:未知字段两边都拒
        assertEquals(400, http("POST", "/device/wake", """{"pin":"1234"}""").first)
        assertTrue(mcp("mika_wake_device", """{"pin":"1234"}""").containsKey("error"))
        // 暂停时同一句拒绝
        paused = true
        val (status, refused) = http("POST", "/calls/dial", """{"number":"10086"}""")
        assertEquals(503, status)
        assertEquals(PauseFlag.REMOTE_MESSAGE, refused.getValue("error").jsonObject.getValue("message").jsonPrimitive.content)
        assertEquals(PauseFlag.REMOTE_MESSAGE, mcp("mika_call_dial", """{"number":"10086"}""").getValue("error").jsonPrimitive.content)
    }

    @Test fun mcpUploadsAttachesDownloadsAndExportsLikeTheHttpApi() {
        val id = mcp("mika_upload_file", """{"name":"a.txt","size":2}""").getValue("upload_id").jsonPrimitive.content
        val data = Base64.getEncoder().encodeToString(byteArrayOf(1, 2))
        assertEquals("2", mcp("mika_upload_file", """{"upload_id":"$id","offset":0,"data":"$data"}""").getValue("next_offset").jsonPrimitive.content)
        val task = mcp("mika_run_task", """{"goal":"use it","attachments":["$id"]}""").getValue("task_id").jsonPrimitive.content
        assertEquals(listOf(listOf(id)), attached)

        fake.tasks[task] = fake.tasks.getValue(task).copy(files = listOf(TaskFile("out", "out.txt", 5)))
        val viaMcp = mcp("mika_download_file", """{"task_id":"$task","file_id":"out","offset":1}""")
        val viaHttp = endpoints.handle(HttpRequest("GET", "/api/v1/tasks/$task/files/out", emptyMap(), byteArrayOf(),
            InetAddress.getLoopbackAddress(), query = "offset=1")).body.decodeToString().let { Json.parseToJsonElement(it).jsonObject }
        assertEquals(viaHttp, viaMcp)
        assertEquals("ello", String(Base64.getDecoder().decode(viaMcp.getValue("data").jsonPrimitive.content)))

        assertEquals(task, mcp("mika_export_task", """{"task_id":"$task"}""").getValue("task_id").jsonPrimitive.content)
        assertEquals(http("GET", "/tasks/$task/export").second, mcp("mika_export_task", """{"task_id":"$task"}"""))
    }

    @Test fun largeExportsArriveInChunksUnderTheRelayLimitOverBothEntries() {
        val task = mcp("mika_run_task", """{"goal":"big"}""").getValue("task_id").jsonPrimitive.content
        events = List(300) { com.wangzan101.mika.core.run.record.RunEvent.Observed(it.toLong(), it, "屏幕".repeat(2000)) }
        val whole = http("GET", "/tasks/$task/export").second.toString().toByteArray()
        assertTrue(whole.size > 2 * RemoteTaskService.EXPORT_CHUNK_BYTES)

        val joined = java.io.ByteArrayOutputStream()
        var offset: Long? = 0
        var chunks = 0
        while (offset != null) {
            val raw = endpoints.handle(HttpRequest("GET", "/api/v1/tasks/$task/export", emptyMap(), byteArrayOf(),
                InetAddress.getLoopbackAddress(), query = "offset=$offset")).body
            assertTrue(raw.size < RelayLimit)
            val chunk = Json.parseToJsonElement(raw.decodeToString()).jsonObject
            assertEquals(chunk, mcp("mika_export_task", """{"task_id":"$task","offset":$offset}"""))
            joined.write(Base64.getDecoder().decode(chunk.getValue("data").jsonPrimitive.content))
            offset = chunk.getValue("next_offset").jsonPrimitive.content.toLongOrNull()
            chunks++
        }
        assertTrue(chunks > 2)
        assertEquals(Json.parseToJsonElement(whole.decodeToString()), Json.parseToJsonElement(joined.toByteArray().decodeToString()))
    }

    private companion object { const val RelayLimit = 1_048_576 }
}
