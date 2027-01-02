package com.wangzan101.mika.cap.sandbox

import com.wangzan101.mika.diag.MikaLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * PRoot 默认用 seccomp 加速:只在要转换的系统调用上停下来。它按内核版本号猜事件的先后,有的系统猜不对(老内核移植了新行为、
 * 版本号不是 Linux 的写法),有的系统不把 seccomp 事件交给它;两种情况下一条命令都起不来,报错还各不相同(#1429、#1602、#1612)。
 * 关掉加速(`PROOT_NO_SECCOMP`)改为每个系统调用都停,慢一些,但不依赖这些行为。
 *
 * 不按机型、版本判断:进程里第一次用沙箱时试跑一句,加速起不来、关掉能起来,之后就一直关着。两种都起不来时不下结论,照原样启动、照实报错。
 */
internal object ProotAcceleration {
    private const val TAG = "MikaSandbox"
    private const val MARK = "mika-proot-ok"
    private const val TIMEOUT_SEC = 10

    /** 按沙箱程序所在的目录记(手机上只有一份):要不要关掉加速。 */
    private val decided = ConcurrentHashMap<String, Boolean>()
    private val lock = Mutex()

    fun isOff(dirs: SandboxDirs): Boolean = decided[dirs.nativeDir.path] == true

    /** 还没试过就试。调用方要保证这期间根文件系统不会被换掉。 */
    suspend fun settle(dirs: SandboxDirs, network: Boolean) {
        val key = dirs.nativeDir.path
        if (decided.containsKey(key) || !dirs.lib("libmikarun.so").exists()) return
        lock.withLock {
            if (decided.containsKey(key)) return
            // 探测期间不发布临时结论。协程被取消或两次都失败时,下次仍可重新探测。
            if (starts(dirs, network, plain = false)) {
                decided[key] = false
            } else if (starts(dirs, network, plain = true)) {
                decided[key] = true
                MikaLog.w(TAG, "PRoot cannot start commands with seccomp acceleration here; using plain ptrace")
            }
        }
    }

    /** 按指定模式起一个 shell,再由它起一个程序。 */
    private suspend fun starts(dirs: SandboxDirs, network: Boolean, plain: Boolean): Boolean = try {
        val ws = File(dirs.tmp, "probe")
        dirs.ensureBindSources(ws)
        val cmd = ProcRunner.argv(dirs, ws, "", TIMEOUT_SEC, network, emptyList(), listOf("/bin/sh", "-c", "/bin/echo $MARK; exit 0"))
        val env = ProcRunner.env(dirs, null, null, "", plain = plain)
        AndroidSandbox.launch(cmd, env, TIMEOUT_SEC * 1000L + 5_000).printedMarker(MARK)
    } catch (e: IOException) {
        MikaLog.w(TAG, "could not probe the sandbox", e)
        false
    }
}
