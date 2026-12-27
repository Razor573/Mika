package com.wangzan101.mika.core.workspace

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class CatchingTest {
    private val lines = mutableListOf<String>()
    private val before = FailureLog.sink

    @Before fun setUp() { FailureLog.sink = { lines += it } }
    @After fun tearDown() { FailureLog.sink = before }

    @Test fun `a logged catch keeps the result and leaves one line naming the call and the exception`() {
        val failed = runCatchingLogged("title write") { throw IOException("No space left on device\nsecond line") }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(listOf("title write failed: IOException: No space left on device"), lines)

        assertEquals(7, runCatchingLogged("pin write") { 7 }.getOrNull())
        assertEquals(1, lines.size)
    }

    @Test fun `a suspend catch lets the caller's cancellation through`() = runBlocking {
        var wentOn = false
        val started = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            runSuspendCatching("wait") { started.complete(Unit); awaitCancellation() }
            wentOn = true
        }
        started.await()
        job.cancelAndJoin()
        assertFalse(wentOn)
        assertTrue(lines.isEmpty())
    }

    @Test fun `a suspend catch still turns its own timeout and other failures into a result`() = runBlocking {
        val timedOut = runSuspendCatching { withTimeout(10) { delay(10_000) } }
        assertTrue(timedOut.exceptionOrNull() is CancellationException)

        val inner = async { awaitCancellation() }.also { it.cancel() }
        assertTrue(runSuspendCatching { inner.await() }.exceptionOrNull() is CancellationException)

        assertTrue(runSuspendCatching("save") { throw IOException("disk") }.isFailure)
        assertEquals(listOf("save failed: IOException: disk"), lines)
        assertEquals("ok", runSuspendCatching { "ok" }.getOrNull())
    }
}
