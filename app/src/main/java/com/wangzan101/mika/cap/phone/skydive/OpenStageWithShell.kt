package com.wangzan101.mika.cap.phone.skydive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 建屏成功后由屏持有 shell 引用。清理放在 withContext 外,也覆盖建好屏却在切回调用方时取消的情况。 */
internal suspend fun <C : Any, S : Any> openStageWithShell(
    acquire: () -> C,
    release: () -> Unit,
    close: (S) -> Unit,
    create: suspend (C) -> S?,
): S? {
    var acquired = false
    var pending: S? = null
    try {
        withContext(Dispatchers.IO) {
            val connection = acquire()
            acquired = true
            pending = create(connection)
        }
        return pending?.also { acquired = false }
    } finally {
        if (acquired) {
            val stage = pending
            if (stage == null) release() else close(stage)
        }
    }
}
