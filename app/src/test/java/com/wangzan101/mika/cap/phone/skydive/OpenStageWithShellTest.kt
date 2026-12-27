package com.wangzan101.mika.cap.phone.skydive

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenStageWithShellTest {
    private var references = 0
    private var closed = 0

    private fun close(stage: String) {
        assertEquals("display", stage)
        closed++
        references--
    }

    private suspend fun open(create: suspend (Unit) -> String?) =
        openStageWithShell({ references++; Unit }, { references-- }, ::close, create)

    @Test fun cancelWhileWaitingForShellReleasesOnce() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val job = launch { open { waiting.complete(Unit); awaitCancellation() } }
        withTimeout(3000) { waiting.await() }
        job.cancelAndJoin()
        assertEquals(0, references)
        assertEquals(0, closed)
    }

    @Test fun cancellationBeforeDeliveryClosesNewDisplayOnce() = runBlocking {
        val job = launch {
            val caller = coroutineContext[kotlinx.coroutines.Job]!!
            open {
                // 模拟不可中断的建屏调用在用户离开后返回。
                caller.cancel()
                "display"
            }
        }
        job.join()
        assertEquals(1, closed)
        assertEquals(0, references)
    }

    @Test fun noDisplayAndCreationErrorBothReleaseShell() = runBlocking {
        assertNull(open { null })
        assertEquals(0, references)
        val error = runCatching { open { error("create failed") } }.exceptionOrNull()
        assertEquals("create failed", error?.message)
        assertEquals(0, references)
        assertEquals(0, closed)
    }

    @Test fun deliveredDisplayOwnsReferenceUntilClosed() = runBlocking {
        val stage = checkNotNull(open { "display" })
        assertEquals(1, references)
        assertEquals(0, closed)
        close(stage)
        assertEquals(0, references)
    }
}
