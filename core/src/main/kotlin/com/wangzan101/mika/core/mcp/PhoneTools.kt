package com.wangzan101.mika.core.mcp

import com.wangzan101.mika.core.calls.PhoneCallPort
import com.wangzan101.mika.core.device.DeviceAccess
import com.wangzan101.mika.core.miniapp.InstallResult
import com.wangzan101.mika.core.miniapp.MiniAppPort
import com.wangzan101.mika.core.miniapp.PackageContent
import com.wangzan101.mika.core.remote.refuseRemote
import com.wangzan101.mika.core.run.PauseFlag
import kotlinx.serialization.json.JsonObject

/**
 * 任务之外电脑能直接用的手机能力:亮屏/解锁、通话、小应用。MCP(`mika_*` 工具)和 HTTP 接口(`/api/v1/device`、
 * `/calls`、`/miniapps`,CLI 用)调的是这同一份,参数名、校验、结果和暂停时的拒法都一样,两边不各写一套。
 * 某项能力没传进来(比如经网关又没开屏幕能力)时对应工具不存在。
 */
class PhoneTools(
    device: DeviceAccess? = null,
    calls: PhoneCallPort? = null,
    miniapps: MiniAppPort? = null,
    /** 装一个 .mikaapp（和导入页同一条路）；为 null 时没有 mika_miniapp_import。 */
    miniappInstall: (suspend (PackageContent) -> InstallResult)? = null,
    private val paused: PauseFlag = PauseFlag.Never,
) {
    private val deviceTools = device?.let(::McpDeviceTools)
    private val callTools = calls?.let(::McpCallTools)
    private val miniAppTools = miniapps?.let { McpMiniAppTools(it, miniappInstall) }

    val tools: List<McpTaskTools.Tool> = deviceTools?.tools.orEmpty() + callTools?.tools.orEmpty() + miniAppTools?.tools.orEmpty()

    fun has(name: String) = tools.any { it.name == name }

    /** 参数不对抛 [McpTaskTools.ToolError];暂停时会动手机的那几个抛 RemoteTaskError(UNAVAILABLE)。 */
    suspend fun call(name: String, args: JsonObject): JsonObject {
        // 会动手机的设备、通话工具和小应用写入:暂停时和任务工具同样拒;读状态、挂断、交还听筒、列出和查询小应用照常
        if (name in PAUSE_REFUSED) paused.refuseRemote()
        return when {
            deviceTools?.tools?.any { it.name == name } == true -> deviceTools.call(name, args)
            callTools?.tools?.any { it.name == name } == true -> callTools.call(name, args)
            miniAppTools?.tools?.any { it.name == name } == true -> miniAppTools.call(name, args)
            else -> throw McpTaskTools.ToolError("Unknown tool: $name")
        }
    }

    companion object {
        /** 暂停时拒绝的设备、通话与小应用写入工具(任务工具的拒绝在 RemoteTaskService 与任务入口里)。 */
        private val PAUSE_REFUSED = setOf(McpDeviceTools.WAKE, McpDeviceTools.UNLOCK, McpCallTools.DIAL, McpCallTools.ANSWER,
            McpMiniAppTools.RUN, McpMiniAppTools.SAVE, McpMiniAppTools.IMPORT)

        /** HTTP 接口上的路径(在 /api/v1 下)→ 方法与同名的 MCP 工具。 */
        val HTTP_ROUTES: Map<String, Pair<String, String>> = mapOf(
            "/device/wake" to ("POST" to McpDeviceTools.WAKE),
            "/device/unlock" to ("POST" to McpDeviceTools.UNLOCK),
            "/calls" to ("GET" to McpCallTools.STATE),
            "/calls/dial" to ("POST" to McpCallTools.DIAL),
            "/calls/answer" to ("POST" to McpCallTools.ANSWER),
            "/calls/hangup" to ("POST" to McpCallTools.HANGUP),
            "/calls/takeover" to ("POST" to McpCallTools.TAKEOVER),
            "/miniapps" to ("GET" to McpMiniAppTools.LIST),
            "/miniapps/authoring" to ("GET" to McpMiniAppTools.AUTHORING),
            "/miniapps/open" to ("POST" to McpMiniAppTools.OPEN),
            "/miniapps/query" to ("POST" to McpMiniAppTools.QUERY),
            "/miniapps/run" to ("POST" to McpMiniAppTools.RUN),
            "/miniapps/save" to ("POST" to McpMiniAppTools.SAVE),
            "/miniapps/import" to ("POST" to McpMiniAppTools.IMPORT),
        )
    }
}
