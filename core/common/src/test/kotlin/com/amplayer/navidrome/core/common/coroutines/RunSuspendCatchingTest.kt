package com.amplayer.navidrome.core.common.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `parent coroutine cancellation does not write stale state or invoke error callback`() = runTest {
        val started = CompletableDeferred<Unit>()
        var wroteStaleState = false
        var errorCallbackInvoked = false
        val parentJob = Job()

        val childJob = launch(parentJob) {
            val result = runSuspendCatching {
                started.complete(Unit)
                delay(Long.MAX_VALUE)
                "stale-payload"
            }
            result.onSuccess {
                wroteStaleState = true
            }.onFailure {
                errorCallbackInvoked = true
            }
            wroteStaleState = true
        }

        started.await()
        parentJob.cancel()
        childJob.join()

        assertTrue(parentJob.isCancelled)
        assertTrue(childJob.isCancelled)
        assertFalse("Cancellation must not write stale state", wroteStaleState)
        assertFalse("Cancellation must not trigger error callbacks", errorCallbackInvoked)
    }

    @Test
    fun `rethrows TimeoutCancellationException from withTimeout instead of capturing as failure`() = runTest {
        var failureCallbackInvoked = false
        try {
            runSuspendCatching {
                withTimeout(10L) {
                    delay(1_000L)
                    "late"
                }
            }.onFailure {
                failureCallbackInvoked = true
            }
            fail("Expected TimeoutCancellationException to propagate")
        } catch (_: TimeoutCancellationException) {
            assertFalse("TimeoutCancellationException must not enter onFailure", failureCallbackInvoked)
        }
    }

    @Test
    fun `distinguishes business Result failure from thrown exception and preserves nested Result`() = runTest {
        val businessFailure = IllegalArgumentException("business rejected")

        val nestedFailure: Result<Result<String>> = runSuspendCatching {
            delay(1)
            Result.failure(businessFailure)
        }
        assertTrue(nestedFailure.isSuccess)
        assertNull(nestedFailure.exceptionOrNull())
        val innerFailure = nestedFailure.getOrThrow()
        assertTrue(innerFailure.isFailure)
        assertSame(businessFailure, innerFailure.exceptionOrNull())

        val nestedSuccess: Result<Result<String>> = runSuspendCatching {
            delay(1)
            Result.success("nested-ok")
        }
        assertTrue(nestedSuccess.isSuccess)
        assertEquals("nested-ok", nestedSuccess.getOrThrow().getOrNull())

        val thrownFromBusinessResult = runSuspendCatching {
            Result.failure<String>(businessFailure).getOrThrow()
        }
        assertTrue(thrownFromBusinessResult.isFailure)
        assertSame(businessFailure, thrownFromBusinessResult.exceptionOrNull())
    }
}
