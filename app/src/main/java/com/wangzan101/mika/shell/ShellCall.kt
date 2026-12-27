package com.wangzan101.mika.shell

import android.os.DeadObjectException
import android.os.RemoteException
import com.wangzan101.mika.core.workspace.FailureLog
import com.wangzan101.mika.diag.MikaLog
import java.util.concurrent.ConcurrentHashMap

/** 一次助手调用为什么没成:助手进程没了、系统拒绝、别的。调用方照旧拿到默认值,这里只负责分清原因、留一行日志。 */
enum class ShellFailure(val code: String) {
    /** Binder 断了:助手进程已经不在。 */
    HelperLost("helper_lost"),
    /** 系统不让做(权限、策略)。 */
    Refused("refused"),
    /** 助手还在,这次调用在它那边出了错。 */
    Remote("remote_error"),
    Other("error"),
    ;

    companion object {
        fun of(error: Throwable): ShellFailure = when (error) {
            is DeadObjectException -> HelperLost
            is SecurityException -> Refused
            is RemoteException -> Remote
            else -> Other
        }
    }
}

/**
 * 调一次内置助手:成了给结果,失败给 [default](和原来的 `runCatching { shell.xxx }.getOrDefault(default)` 一样),
 * 同时记下是哪个调用、哪一类失败([ShellFailure])、什么异常。[name] 写助手接口的方法名。
 */
inline fun <T> shellCall(name: String, default: T, block: () -> T): T =
    try {
        block()
    } catch (e: Throwable) {
        ShellCalls.note(name, e)
        default
    }

object ShellCalls {
    private const val TAG = "MikaShell"
    /** 同一个调用、同一类失败在这段时间里只记一行:助手没了以后轮询里的每一次都会失败。 */
    private const val QUIET_MS = 10_000L

    private val last = ConcurrentHashMap<String, Long>()
    internal var clock: () -> Long = System::currentTimeMillis
    internal var log: (String) -> Unit = { MikaLog.w(TAG, it) }

    fun note(name: String, error: Throwable) {
        val failure = ShellFailure.of(error)
        val now = clock()
        val key = "$name/${failure.code}"
        val before = last.put(key, now)
        if (before != null && now - before < QUIET_MS) {
            last[key] = before
            return
        }
        log(FailureLog.line("shell call $name (${failure.code})", error))
    }

    internal fun reset() = last.clear()
}
