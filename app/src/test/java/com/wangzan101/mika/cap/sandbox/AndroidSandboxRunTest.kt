package com.wangzan101.mika.cap.sandbox

import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.core.workspace.SandboxError
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
class AndroidSandboxRunTest {
    private val tmp: File = Files.createTempDirectory("android-sandbox-run").toFile()
    private val sb = AndroidSandbox(SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "cache"), File(tmp, "lib"), JVM_GATE, SandboxTree()), { SandboxStatus.Ready(false) }, { emptyList() })

    @Test fun cwdOutsideWorkspaceRejected() = runBlocking {
        for (cwd in listOf("../..", "/etc", "/opt/mika/skills/x", "a/../../b")) {
            try {
                sb.run("c1", listOf("true"), cwd, 1_000) {}
                fail("cwd $cwd was accepted")
            } catch (e: SandboxError) {
                assertEquals(cwd, "path_outside_workspace", e.code)
            }
        }
    }

    /** 技能目录还没同步也先建好再绑:源目录缺了 PRoot 会往命令输出里写警告。 */
    @Test fun bindSourcesExistBeforeLaunch() = runBlocking {
        val dirs = SandboxDirs(File(tmp, "s3/files/sandbox"), File(tmp, "s3/cache"), File(tmp, "s3/lib"), JVM_GATE, SandboxTree())
        val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() })
        assertFalse(dirs.skills.exists())
        runCatching { sb.run("c1", listOf("true"), null, 1_000) {} } // JVM 上没有启动器,启动本身会失败
        assertTrue(dirs.skills.isDirectory)
        assertTrue(dirs.workspace(WorkspaceKey.Conversation("c1")).isDirectory)
        assertTrue(dirs.tmp.isDirectory)
    }

    @Test fun existingSandboxGetsUpdatedClientScript() = runBlocking {
        val dirs = SandboxDirs(File(tmp, "client/files/sandbox"), File(tmp, "client/cache"), File(tmp, "client/lib"), JVM_GATE, SandboxTree())
        val client = File(dirs.rootfs, "usr/local/bin/mika")
        client.parentFile!!.mkdirs()
        client.writeText("old bridge")
        val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() },
            clientScript = { "new bridge".toByteArray() })
        runCatching { sb.run("c1", listOf("true"), null, 1_000) {} } // JVM 上不启动 PRoot
        assertEquals("new bridge", client.readText())
        assertTrue(client.canExecute())
    }

    /** 工具调用时运行环境还没好:开始准备并等它;准备完成就就绪,超时返回当时的状态,不支持不等。 */
    @Test fun awaitReadyStartsPreparationAndWaits() = runBlocking {
        var status: SandboxStatus = SandboxStatus.NotInstalled
        var starts = 0
        val dirs = SandboxDirs(File(tmp, "s4/files/sandbox"), File(tmp, "s4/cache"), File(tmp, "s4/lib"), JVM_GATE, SandboxTree())
        val sb = AndroidSandbox(dirs, { status }, { emptyList() }, startPreparing = {
            starts++
            kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(50); status = SandboxStatus.Ready(false) }
        })
        assertEquals(SandboxStatus.Ready(false), sb.awaitReady(5_000))
        assertEquals(1, starts)
        assertEquals(SandboxStatus.Ready(false), sb.awaitReady(5_000))
        assertEquals(1, starts) // 已就绪不再准备

        status = SandboxStatus.Installing(10, "解包")
        val slow = AndroidSandbox(dirs, { status }, { emptyList() }, startPreparing = { kotlinx.coroutines.GlobalScope.launch { kotlinx.coroutines.delay(60_000) } })
        assertEquals(SandboxStatus.Installing(10, "解包"), slow.awaitReady(100))

        status = SandboxStatus.Unsupported("x86")
        assertEquals(SandboxStatus.Unsupported("x86"), AndroidSandbox(dirs, { status }, { emptyList() }, startPreparing = { fail("must not prepare"); null }).awaitReady(100))
        status = SandboxStatus.Broken("坏了")
        assertEquals(SandboxStatus.Broken("坏了"), AndroidSandbox(dirs, { status }, { emptyList() }).awaitReady(100))
    }

    @Test fun preparerNeedsWork() {
        assertTrue(RuntimePreparer.needsWork(SandboxStatus.NotInstalled, null, "v2", skipBroken = false))
        assertTrue(RuntimePreparer.needsWork(SandboxStatus.Ready(false), "v1", "v2", skipBroken = false)) // Mika 升级了
        assertFalse(RuntimePreparer.needsWork(SandboxStatus.Ready(true), "v2", "v2", skipBroken = false))
        assertFalse(RuntimePreparer.needsWork(SandboxStatus.Ready(false), "v2", "v2", skipBroken = false, pendingPackages = true))
        assertTrue(RuntimePreparer.needsWork(SandboxStatus.Ready(true), "v2", "v2", skipBroken = false, pendingPackages = true))
        assertTrue(RuntimePreparer.needsWork(SandboxStatus.Broken("x"), "v2", "v2", skipBroken = false))
        assertFalse(RuntimePreparer.needsWork(SandboxStatus.Broken("x"), "v2", "v2", skipBroken = true))
        assertFalse(RuntimePreparer.needsWork(SandboxStatus.Installing(5, "解包"), null, "v2", skipBroken = false))
        assertFalse(RuntimePreparer.needsWork(SandboxStatus.Unsupported("x86"), null, "v2", skipBroken = false))
    }

    @Test fun exit124OnlyCountsAsTimeoutAtTheLimit() {
        assertFalse(sb.launcherTimedOut(124, 200, 60))
        assertTrue(sb.launcherTimedOut(124, 59_600, 60))
        assertFalse(sb.launcherTimedOut(1, 60_000, 60))
    }

    /** 用脚本冒充启动器跑一条命令;[launcher] 里 `$last` 是命令行最后一个参数。 */
    private fun runWith(launcher: String, network: Boolean = false) = runBlocking {
        val root = Files.createTempDirectory(tmp.toPath(), "launch").toFile()
        val dirs = SandboxDirs(File(root, "files/sandbox"), File(root, "cache"), File(root, "lib"), JVM_GATE, SandboxTree())
        dirs.lib("libmikarun.so").apply {
            parentFile!!.mkdirs()
            writeText("#!/bin/sh\nfor last; do :; done\n$launcher\n")
            setExecutable(true)
        }
        AndroidSandbox(dirs, { SandboxStatus.Ready(network) }, { emptyList() }).run("c1", listOf("/bin/sh", "-lc", "job"), null, 5_000) {}
    }

    @Test fun diagnosticEchoOfTheProbeCommandDoesNotCountAsStartingAShell() {
        val r = runWith("""
            if [ -z "${'$'}PROOT_NO_SECCOMP" ]; then
                echo "proot error: execve failed: ${'$'}last"
                exit 1
            fi
            [ "${'$'}last" = job ] && { echo done; exit 0; }
            exec /bin/sh -c "${'$'}last"
        """.trimIndent())
        assertEquals("done", r.output.trim())
    }

    @Test fun longLauncherDumpKeepsTheActualErrorAndExitCode() {
        val error = "proot error: execve(\"/bin/sh\"): Function not implemented"
        val failure = runCatching {
            runWith("echo 'proot warning: /dev/pts'; echo '$error'; echo 'proot info: " + "x".repeat(800) + "'; exit 1")
        }.exceptionOrNull() as SandboxError
        assertEquals("sandbox_launcher_failed", failure.code)
        assertTrue(failure.message, error in failure.message!!)
        assertTrue(failure.message, "exit code 1" in failure.message!!)
    }

    @Test fun bothAccelerationProbesUseTheCommandsNetworkSetting() {
        val launcher = """
            while [ "$#" -gt 0 ] && [ "$1" != --net ]; do shift; done
            echo "$2" >> "$0.net"
            if [ "${'$'}last" = job ]; then cat "$0.net"; exit 0; fi
            [ -z "${'$'}PROOT_NO_SECCOMP" ] && exit 1
            exec /bin/sh -c "${'$'}last"
        """.trimIndent()
        for (network in listOf(false, true)) {
            val result = runWith(launcher, network)
            // 加速探测、关闭加速再探测、实际命令，三次启动应使用同一个联网设置。
            val flag = if (network) "on" else "off"
            assertEquals(listOf(flag, flag, flag), result.output.trim().lines())
        }
    }

    /** 命令根本没跑起来:不管启动器用哪个退出码、有没有输出(#1429 无输出、#1602 报错退 1、#1612 只有警告退 255),都报启动失败并带上原话。 */
    @Test fun launcherThatStartsNothingIsReportedWhateverItPrints() {
        for ((out, code) in listOf(
            "" to 255,
            "proot error: execve(\"/bin/sh\"): Function not implemented" to 1,
            "proot warning: can't sanitize binding \"/dev/pts\": Permission denied" to 255,
        )) {
            try {
                val r = runWith("printf '%s' '${out.replace("'", "'\\''")}'; exit $code")
                fail("exit $code [$out] was returned as a command result: ${r.exitCode}")
            } catch (e: SandboxError) {
                assertEquals(out, "sandbox_launcher_failed", e.code)
                assertTrue(e.message, out in e.message!!)
            }
        }
    }

    /** 加速方式起不来、关掉加速起得来:命令照样跑成,不管加速失败时是哪种样子(#1429、#1602)。加速能用时不关。 */
    @Test fun fallsBackToPlainPtraceWhenAccelerationCannotStart() {
        for (failure in listOf("exit 255", "echo 'proot error: execve(\"/bin/sh\"): Function not implemented'; exit 1")) {
            val r = runWith("[ -z \"\$PROOT_NO_SECCOMP\" ] && { $failure; }\n[ \"\$last\" = job ] && { echo done; exit 0; }\nexec /bin/sh -c \"\$last\"")
            assertEquals(0, r.exitCode)
            assertEquals("done", r.output.trim())
        }
        val r = runWith("[ \"\$last\" = job ] && { echo \"off=\$PROOT_NO_SECCOMP\"; exit 0; }\nexec /bin/sh -c \"\$last\"")
        assertEquals("off=", r.output.trim())
    }

    /** 同样的退出码和输出,但别的命令跑得起来:是这条命令自己失败,原样交回。 */
    @Test fun commandFailuresStayCommandResultsWhenTheLauncherWorks() {
        for ((out, code) in listOf("" to 255, "proot error: no such program" to 1, "proot warning: x" to 255)) {
            val r = runWith("if [ \"\$last\" = job ]; then printf '%s' '$out'; exit $code; fi; exec /bin/sh -c \"\$last\"")
            assertEquals(code, r.exitCode)
            assertEquals(out, r.output)
        }
    }

    /** 工作区上限默认 4 GB(与设置默认档一致),注入档位后逐次现取。 */
    @Test fun workspaceMaxComesFromTheConfiguredTier() {
        assertEquals(com.wangzan101.mika.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES, sb.workspaceMaxBytes())
        var mb = 4L shl 30
        val tiered = AndroidSandbox(
            SandboxDirs(File(tmp, "tier/files/sandbox"), File(tmp, "tier/cache"), File(tmp, "tier/lib"), JVM_GATE, SandboxTree()),
            { SandboxStatus.Ready(false) }, { emptyList() }, workspaceMax = { mb },
        )
        assertEquals(4L shl 30, tiered.workspaceMaxBytes())
        mb = 32L shl 30
        assertEquals(32L shl 30, tiered.workspaceMaxBytes())
    }

    /** 渠道图片、电脑传来的文件判断工作区余量都走 hasRoom:跟当前档位,不是写死的默认值。 */
    @Test fun hasRoomFollowsTheConfiguredTier() {
        val dirs = SandboxDirs(File(tmp, "room/files/sandbox"), File(tmp, "room/cache"), File(tmp, "room/lib"), JVM_GATE, SandboxTree())
        val key = WorkspaceKey.Conversation("c1")
        dirs.workspace(key).apply { mkdirs() }.resolve("a.bin").writeBytes(ByteArray(4096))
        fun sandbox(max: Long) = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() }, workspaceMax = { max })
        assertFalse(sandbox(2048).hasRoom(key))
        assertTrue(sandbox(8192).hasRoom(key))
        assertTrue(sandbox(8192).hasRoom(key, incoming = 4096))
        assertFalse(sandbox(8192).hasRoom(key, incoming = 4097))
    }

    @Test fun shareGoesToExporterWithItsOwnWorkspace() = runBlocking {
        val dirs = SandboxDirs(File(tmp, "s2/files/sandbox"), File(tmp, "s2/cache"), File(tmp, "s2/lib"), JVM_GATE, SandboxTree())
        val calls = mutableListOf<Pair<String, String>>()
        var fail: Exception? = null
        val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() }, exporter = { g, n ->
            // 交给导出的是过了关口的句柄:内容从它读
            calls += String(g.read(0, 100)) to n; fail?.let { throw it }; com.wangzan101.mika.cap.sandbox.SharedFile(n, g.size, "Download/Mika/$n", "content://x")
        })
        val f = sb.hostPath("c1", "out/a.txt", forWrite = true)!!.apply { parentFile?.mkdirs(); writeText("a") }
        assertEquals("Download/Mika/a.txt", sb.share(f, "a.txt"))
        assertEquals("a" to "a.txt", calls.single())
        // 工作区里的硬链接(可能链着 Mika 的私有文件)不导出
        val private = File(tmp, "s2/private.db").apply { writeText("secret") }
        val linked = File(f.parentFile, "linked.db")
        Files.createLink(linked.toPath(), private.toPath())
        assertEquals("linked_file", runCatching { sb.share(linked, "linked.db") }.exceptionOrNull().let { (it as SandboxError).code })
        assertEquals(1, calls.size)
        fail = FileTooLarge(1L shl 30)
        assertEquals("file_too_large", runCatching { sb.share(f, "a.txt") }.exceptionOrNull().let { (it as SandboxError).code })
        val outside = File(tmp, "elsewhere.txt").apply { writeText("x") }
        assertEquals("path_outside_workspace", runCatching { sb.share(outside, "x.txt") }.exceptionOrNull().let { (it as SandboxError).code })
        val none = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() })
        assertEquals("share_unavailable", runCatching { none.share(f, "a.txt") }.exceptionOrNull().let { (it as SandboxError).code })
    }

    // 网页上传与沙箱同一套路径规则:只认本对话工作区里的普通文件
    @Test fun uploadCheckUsesWorkspaceRules() {
        val ok = sb.hostPath("c1", "in/a.pdf", forWrite = true)!!.apply { parentFile?.mkdirs(); writeText("a") }
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.Ok, sb.uploadCheck("c1", "/workspace/in/a.pdf"))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.NotFound, sb.uploadCheck("c1", "/workspace/in/none.pdf"))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.NotFound, sb.uploadCheck("c1", "/workspace/in"))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.Outside, sb.uploadCheck("c1", "/opt/mika/skills/skills/x/SKILL.md"))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.Outside, sb.uploadCheck("c1", "/workspace/../etc/passwd"))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.NotFound, sb.uploadCheck("c2", "/workspace/in/a.pdf")) // 别的对话看不到
        // 指向工作区外的链接不跟过去
        val outside = File(tmp, "secret.txt").apply { writeText("s") }
        Files.createSymbolicLink(File(ok.parentFile, "link.txt").toPath(), outside.toPath())
        assertTrue(sb.uploadCheck("c1", "/workspace/in/link.txt") != com.wangzan101.mika.core.workspace.WorkspacePathCheck.Ok)
    }

    @Test fun projectWorkspaceWireMapsToPDirAndSharesMetrics() {
        val dirs = SandboxDirs(File(tmp, "proj/files/sandbox"), File(tmp, "proj/cache"), File(tmp, "proj/lib"), JVM_GATE, SandboxTree())
        val sb = AndroidSandbox(dirs, { SandboxStatus.Ready(false) }, { emptyList() })
        val projectKey = WorkspaceKey.Project("proj-alpha")
        val ws = dirs.workspace(projectKey)
        assertEquals("p-proj-alpha", ws.name)

        val file = sb.hostPath(projectKey.wire, "notes/plan.md", forWrite = true)!!
            .apply { parentFile?.mkdirs(); writeText("hello") }
        assertTrue(file.canonicalPath.startsWith(ws.canonicalPath))
        assertEquals(com.wangzan101.mika.core.workspace.WorkspacePathCheck.Ok, sb.uploadCheck(projectKey, "/workspace/notes/plan.md"))
        assertEquals(5L, sb.workspaceBytes(projectKey))
        val outPath = sb.saveOutput(projectKey.wire, "saved")
        assertTrue(File(ws, outPath.removePrefix("/workspace/")).isFile)
    }
}
