package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualFrameClockTest {

    /**
     * Bounded counterexample clock that drains waiters continuously inside a single [advanceFrame]
     * without taking a batch snapshot, demonstrating why snapshotting is required to prevent
     * re-entrant waiters from waking prematurely on the same frame.
     */
    private class ContinuousDrainFrameClock(
        private val maxResumesPerFrame: Int,
    ) : MonotonicFrameClock {
        private var frameTimeNanos: Long = 1_000_000_000L
        private val waiters = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                waiters.addLast(entry)
                cont.invokeOnCancellation { waiters.remove(entry) }
            }

        fun advanceFrame(deltaMs: Long = 8L): Int {
            frameTimeNanos += deltaMs * 1_000_000L
            var resumed = 0
            while (waiters.isNotEmpty() && resumed < maxResumesPerFrame) {
                val (cont, cb) = waiters.removeFirst()
                if (cont.isActive) {
                    resumed += 1
                    cont.resume(cb(frameTimeNanos))
                }
            }
            return resumed
        }
    }

    @Test
    fun cancelledWaiterIsNotResumedOnAdvanceFrame() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            var preCancelledInvoked = false
            var midBatchCancelledInvoked = false
            val activeTimes = mutableListOf<Long>()

            val preCancelledJob = scope.launch {
                clock.withFrameNanos {
                    preCancelledInvoked = true
                }
            }
            lateinit var midBatchCancelledJob: Job
            val cancellerJob = scope.launch {
                clock.withFrameNanos { nanos ->
                    activeTimes += nanos
                    midBatchCancelledJob.cancel()
                }
            }
            midBatchCancelledJob = scope.launch {
                clock.withFrameNanos {
                    midBatchCancelledInvoked = true
                }
            }
            val survivorJob = scope.launch {
                clock.withFrameNanos { nanos ->
                    activeTimes += nanos
                }
            }

            // Cancel before advanceFrame -> removed via invokeOnCancellation.
            preCancelledJob.cancel()

            clock.advanceFrame()

            assertFalse("Pre-cancelled waiter must not be resumed", preCancelledInvoked)
            assertFalse("Waiter cancelled mid-batch must not be resumed", midBatchCancelledInvoked)
            assertTrue(preCancelledJob.isCancelled)
            assertTrue(midBatchCancelledJob.isCancelled)
            assertTrue(cancellerJob.isCompleted)
            assertTrue(survivorJob.isCompleted)
            assertEquals(listOf(1_008_000_000L, 1_008_000_000L), activeTimes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun waitersInSameFrameBatchReceiveIdenticalFrameTimeNanos() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val firstBatchTimes = mutableListOf<Long>()
            repeat(3) {
                scope.launch {
                    clock.withFrameNanos { nanos ->
                        firstBatchTimes += nanos
                    }
                }
            }

            clock.advanceFrame()
            assertEquals(
                listOf(1_008_000_000L, 1_008_000_000L, 1_008_000_000L),
                firstBatchTimes,
            )

            val secondBatchTimes = mutableListOf<Long>()
            repeat(2) {
                scope.launch {
                    clock.withFrameNanos { nanos ->
                        secondBatchTimes += nanos
                    }
                }
            }

            clock.advanceFrame(deltaMs = 16L)
            assertEquals(
                listOf(1_024_000_000L, 1_024_000_000L),
                secondBatchTimes,
            )

            val steppedTimes = mutableListOf<Long>()
            val steppedJob = scope.launch {
                repeat(3) {
                    steppedTimes += clock.withFrameNanos { it }
                }
            }

            clock.advanceFrames(count = 3, deltaMs = 8L)
            assertTrue(steppedJob.isCompleted)
            assertEquals(
                listOf(1_032_000_000L, 1_040_000_000L, 1_048_000_000L),
                steppedTimes,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun waiterRegisteredInsideWithFrameNanosResumesOnlyOnNextAdvanceFrame() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val events = mutableListOf<Pair<String, Long>>()
            var innerJob: Job? = null

            val outerJob = scope.launch {
                clock.withFrameNanos { outerNanos ->
                    events += "outer" to outerNanos
                    innerJob = scope.launch {
                        clock.withFrameNanos { innerNanos ->
                            events += "inner" to innerNanos
                        }
                    }
                }
            }

            clock.advanceFrame(deltaMs = 8L)
            assertTrue(outerJob.isCompleted)
            assertTrue(
                "Waiter registered inside withFrameNanos must stay suspended until next frame",
                innerJob?.isActive == true,
            )
            assertEquals(listOf("outer" to 1_008_000_000L), events)

            clock.advanceFrame(deltaMs = 8L)
            assertTrue(innerJob?.isCompleted == true)
            assertEquals(
                listOf(
                    "outer" to 1_008_000_000L,
                    "inner" to 1_016_000_000L,
                ),
                events,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun continuousDrainCounterexamplePrematurelyWakesReentrantWaitersInSameFrame() {
        val bound = 4
        val buggyClock = ContinuousDrainFrameClock(maxResumesPerFrame = bound)
        val buggyScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + buggyClock)
        val snapshotClock = ManualFrameClock()
        val snapshotScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + snapshotClock)
        try {
            fun registerChain(
                scope: CoroutineScope,
                clock: MonotonicFrameClock,
                remaining: Int,
                out: MutableList<Pair<Int, Long>>,
            ) {
                if (remaining <= 0) return
                scope.launch {
                    clock.withFrameNanos { nanos ->
                        out += remaining to nanos
                        registerChain(scope, clock, remaining - 1, out)
                    }
                }
            }

            val buggyEvents = mutableListOf<Pair<Int, Long>>()
            val snapshotEvents = mutableListOf<Pair<Int, Long>>()
            registerChain(buggyScope, buggyClock, bound, buggyEvents)
            registerChain(snapshotScope, snapshotClock, bound, snapshotEvents)

            val buggyResumedInSingleFrame = buggyClock.advanceFrame(deltaMs = 8L)
            snapshotClock.advanceFrame(deltaMs = 8L)

            // Counterexample: continuously draining waiters wakes every re-entrant waiter up to the
            // bound within the same single frame and feeds all of them the identical frame timestamp.
            assertEquals(bound, buggyResumedInSingleFrame)
            assertEquals(
                listOf(
                    4 to 1_008_000_000L,
                    3 to 1_008_000_000L,
                    2 to 1_008_000_000L,
                    1 to 1_008_000_000L,
                ),
                buggyEvents,
            )

            // By contrast, ManualFrameClock's batch snapshot wakes exactly 1 waiter per frame.
            assertEquals(listOf(4 to 1_008_000_000L), snapshotEvents)

            snapshotClock.advanceFrames(count = bound - 1, deltaMs = 8L)
            assertEquals(
                listOf(
                    4 to 1_008_000_000L,
                    3 to 1_016_000_000L,
                    2 to 1_024_000_000L,
                    1 to 1_032_000_000L,
                ),
                snapshotEvents,
            )
        } finally {
            buggyScope.cancel()
            snapshotScope.cancel()
        }
    }
}
