package com.amplayer.navidrome.core.common.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RunSuspendCatchingTest {

    @Test
    fun `returns success for normal value`() = runTest {
        val result = runSuspendCatching {
            delay(1)
            "ok"
        }
        assertTrue(result.isSuccess)
        assertEquals("ok", result.getOrNull())
    }

    @Test
    fun `captures non-cancellation exception as failure`() = runTest {
        val boom = IllegalStateException("network failed")
        val result = runSuspendCatching<String> {
            delay(1)
            throw boom
        }
        assertTrue(result.isFailure)
        assertSame(boom, result.exceptionOrNull())
    }

    @Test
    fun `captures non-cancellation throwable as failure`() {
        val err = AssertionError("invariant")
        val result = runSuspendCatching<Int> {
            throw err
        }
        assertTrue(result.isFailure)
        assertSame(err, result.exceptionOrNull())
    }

    @Test
    fun `rethrows explicit CancellationException without wrapping`() = runTest {
        val ce = CancellationException("cancelled explicitly")
        try {
            runSuspendCatching<Unit> {
                throw ce
            }
            fail("Expected CancellationException to be rethrown")
        } catch (caught: CancellationException) {
            assertSame(ce, caught)
        }
    }

    @Test
    fun `rethrows structured coroutine cancellation instead of swallowing it`() = runTest {
        val started = CompletableDeferred<Unit>()
        var swallowedCancellation = false
        val job = launch {
            val result = runSuspendCatching {
                started.complete(Unit)
                delay(Long.MAX_VALUE)
            }
            if (result.isFailure) {
                swallowedCancellation = true
            }
        }
        started.await()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse("runSuspendCatching must not swallow structured cancellation", swallowedCancellation)
    }
}
