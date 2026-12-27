package com.wangzan101.mika.core.workspace

import com.wangzan101.mika.core.model.takeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 被接住、不往外抛的失败留一行日志的地方。core 不认识安卓的日志,App 启动时把 [sink] 接到自己的日志(同 `RoleCall.log`)。
 * 一行只有「哪件事、异常类型、异常说明的第一行」,不带正文、文件内容这类用户数据。
 */
object FailureLog {
    private const val MESSAGE_MAX = 200

    @Volatile var sink: (String) -> Unit = { System.err.println(it) }

    fun note(what: String, error: Throwable) = sink(line(what, error))

    fun line(what: String, error: Throwable): String {
        val message = error.message?.lineSequence()?.firstOrNull()?.trim().orEmpty().takeWhole(MESSAGE_MAX)
        return "$what failed: ${error::class.java.simpleName}" + if (message.isEmpty()) "" else ": $message"
    }
}

/**
 * 和 `runCatching` 一样接住失败、返回值不变,只多记一行([what] 写哪件事)。
 * 用在失败了用户会看到东西没了、却没有任何痕迹的地方(写盘);「文件不存在就是没有」这种正常分支不用它。
 */
inline fun <T> runCatchingLogged(what: String, block: () -> T): Result<T> =
    runCatching(block).onFailure { FailureLog.note(what, it) }

/**
 * suspend 里用的 `runCatching`:调用方自己被取消时照常往外抛,不当成一次普通失败吞掉;
 * 别的失败(含里面自己设的超时、连接被对方打断冒出来的取消)照旧收进 [Result]。给了 [what] 就同时记一行。
 */
suspend inline fun <T> runSuspendCatching(what: String? = null, block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: Throwable) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        if (what != null) FailureLog.note(what, e)
        Result.failure(e)
    }
