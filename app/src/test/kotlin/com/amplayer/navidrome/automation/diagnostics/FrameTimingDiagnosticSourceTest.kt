package com.amplayer.navidrome.automation.diagnostics

import android.app.Activity
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FrameTimingDiagnosticSourceTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `start waits for main-thread listener attachment barrier before returning`() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val mainThreadId = AtomicLong(-1L)
        val attached = AtomicBoolean(false)
        val mainReady = CountDownLatch(1)
        mainExecutor.submit {
            mainThreadId.set(Thread.currentThread().id)
            mainReady.countDown()
        }
        assertTrue(mainReady.await(2, TimeUnit.SECONDS))

        val transport = object : FrameMetricsTransport {
            override fun isMainThread(): Boolean = Thread.currentThread().id == mainThreadId.get()
            override fun postToMain(action: Runnable): Boolean {
                mainExecutor.execute(action)
                return true
            }

            override fun createHandle(
                activity: Activity?,
                onSample: FrameMetricsSampleCallback,
            ): FrameMetricsRegistrationHandle = object : FrameMetricsRegistrationHandle {
                override fun attachOnMain() {
                    Thread.sleep(35L)
                    attached.set(true)
                }

                override fun unregisterOnMain() = Unit
                override fun postFlushBarrier(barrier: Runnable): Boolean {
                    barrier.run()
                    return true
                }

                override fun isOnMetricsThread(): Boolean = false
                override fun quitSafely() = Unit
            }
        }

        try {
            DiagnosticsGate.enable(DiagnosticsGate.BIT_RENDER_METRICS)
            val source = FrameTimingDiagnosticSource(
                activityProvider = { null },
                transport = transport,
                monoClockNanos = { 100_000_000L },
                registerBarrierTimeoutMs = 250L,
            )
            val ring = DiagnosticsFrameRingBuffer()

            source.start(ring)
            assertTrue("start(sink) must block until main-thread attachment completes", attached.get())
            source.stop()
        } finally {
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun `start attachment barrier is strictly bounded when main thread is stalled`() {
        val stalledMain = Executors.newSingleThreadExecutor()
        val releaseMain = CountDownLatch(1)
        val mainBusy = CountDownLatch(1)
        stalledMain.execute {
            mainBusy.countDown()
            releaseMain.await(2, TimeUnit.SECONDS)
        }
        assertTrue(mainBusy.await(2, TimeUnit.SECONDS))

        val transport = object : FrameMetricsTransport {
            override fun isMainThread(): Boolean = false
            override fun postToMain(action: Runnable): Boolean {
                stalledMain.execute(action)
                return true
            }

            override fun createHandle(
                activity: Activity?,
                onSample: FrameMetricsSampleCallback,
            ): FrameMetricsRegistrationHandle = object : FrameMetricsRegistrationHandle {
                override fun attachOnMain() = Unit
                override fun unregisterOnMain() = Unit
                override fun postFlushBarrier(barrier: Runnable): Boolean = false
                override fun isOnMetricsThread(): Boolean = false
                override fun quitSafely() = Unit
            }
        }

        try {
            val source = FrameTimingDiagnosticSource(
                activityProvider = { null },
                transport = transport,
                registerBarrierTimeoutMs = 40L,
                unregisterBarrierTimeoutMs = 20L,
                flushBarrierTimeoutMs = 20L,
            )
            val startedNs = System.nanoTime()
            source.start(DiagnosticsFrameRingBuffer())
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs)
            assertTrue("Expected bounded wait (~40ms), was ${elapsedMs}ms", elapsedMs in 20L..500L)
            source.stop()
        } finally {
            releaseMain.countDown()
            stalledMain.shutdownNow()
        }
    }

    @Test
    fun `stop unregisters on main then flushes in-flight metrics callbacks before deactivating and quitting`() {
        val mainExecutor = Executors.newSingleThreadExecutor()
        val metricsExecutor = Executors.newSingleThreadExecutor()
        val mainThreadId = AtomicLong(-1L)
        val metricsThreadId = AtomicLong(-1L)
        val initLatch = CountDownLatch(2)
        mainExecutor.execute { mainThreadId.set(Thread.currentThread().id); initLatch.countDown() }
        metricsExecutor.execute { metricsThreadId.set(Thread.currentThread().id); initLatch.countDown() }
        assertTrue(initLatch.await(2, TimeUnit.SECONDS))

        val events = Collections.synchronizedList(mutableListOf<String>())
        var capturedCallback: FrameMetricsSampleCallback? = null
        val clockNs = AtomicLong(1_000_000_000L)

        val transport = object : FrameMetricsTransport {
            override fun isMainThread(): Boolean = Thread.currentThread().id == mainThreadId.get()
            override fun postToMain(action: Runnable): Boolean {
                mainExecutor.execute(action)
                return true
            }

            override fun createHandle(
                activity: Activity?,
                onSample: FrameMetricsSampleCallback,
            ): FrameMetricsRegistrationHandle {
                capturedCallback = onSample
                return object : FrameMetricsRegistrationHandle {
                    override fun attachOnMain() {
                        events += "attach"
                    }

                    override fun unregisterOnMain() {
                        events += "unregister"
                    }

                    override fun postFlushBarrier(barrier: Runnable): Boolean {
                        metricsExecutor.execute {
                            events += "flush"
                            barrier.run()
                        }
                        return true
                    }

                    override fun isOnMetricsThread(): Boolean = Thread.currentThread().id == metricsThreadId.get()

                    override fun quitSafely() {
                        events += "quit"
                    }
                }
            }
        }

        try {
            DiagnosticsGate.enable(DiagnosticsGate.BIT_RENDER_METRICS)
            val source = FrameTimingDiagnosticSource(
                activityProvider = { null },
                transport = transport,
                monoClockNanos = { clockNs.get() },
                registerBarrierTimeoutMs = 250L,
                unregisterBarrierTimeoutMs = 250L,
                flushBarrierTimeoutMs = 150L,
            )
            val ring = DiagnosticsFrameRingBuffer()
            source.start(ring)

            // Queue an in-flight FrameMetrics callback on the metrics thread that finishes slowly.
            val callbackStarted = CountDownLatch(1)
            metricsExecutor.execute {
                callbackStarted.countDown()
                Thread.sleep(35L)
                clockNs.set(1_016_000_000L)
                capturedCallback?.invoke(
                    1_012_000_000L, // vsyncNs
                    6_500_000L, // totalDurationNs (6.5ms)
                    8_333_333L, // deadlineNs (120Hz)
                    1_000_000L,
                    2_000_000L,
                    500_000L,
                    1_000_000L,
                    0,
                )
                events += "inflight_committed"
            }
            assertTrue(callbackStarted.await(2, TimeUnit.SECONDS))

            // stop() must unregister first, wait for metrics flush barrier so inflight commits, then quit.
            source.stop()

            // Late callback arriving after stop() must be ignored (active == false).
            clockNs.set(1_050_000_000L)
            capturedCallback?.invoke(1_045_000_000L, 7_000_000L, 8_333_333L, 0L, 0L, 0L, 0L, 0)

            assertEquals(
                listOf("attach", "unregister", "inflight_committed", "flush", "quit"),
                events.toList(),
            )

            val records = drainRecords(ring, t0MonoNanos = 1_000_000_000L)
            assertEquals("Only the in-flight frame flushed during stop() should be committed", 1, records.size)
            assertEquals(12L, records[0].tMs)
            assertEquals(6.5f, records[0].frameDurationMs ?: 0f, 1e-3f)
            assertFalse(records[0].janky)
        } finally {
            mainExecutor.shutdownNow()
            metricsExecutor.shutdownNow()
        }
    }

    @Test
    fun `timestamp normalization guards invalid zero negative pre-anchor stale and out-of-order VSYNC values`() {
        val anchorNs = 500_000_000_000L
        val lastCommitted = AtomicLong(anchorNs)

        // 1. VSYNC slightly earlier than session anchor -> clamped to anchorNs (prevents PRE_SESSION).
        val preAnchor = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = anchorNs - 6_000_000L,
            nowMonoNanos = anchorNs + 4_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs, preAnchor)

        // 2. Anomalous VSYNC <= 0 -> falls back to nowMonoNanos.
        val zeroVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = 0L,
            nowMonoNanos = anchorNs + 12_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 12_000_000L, zeroVsync)

        val negativeVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = -42L,
            nowMonoNanos = anchorNs + 18_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 18_000_000L, negativeVsync)

        // 3. Wildly stale (off-epoch > 5s behind) or future (> 50ms ahead) VSYNC -> falls back to nowMonoNanos.
        val staleVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = 1_000_000L,
            nowMonoNanos = anchorNs + 26_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 26_000_000L, staleVsync)

        val futureVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = anchorNs + 500_000_000L,
            nowMonoNanos = anchorNs + 34_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 34_000_000L, futureVsync)

        // 4. Out-of-order earlier VSYNC -> monotonically clamped to lastCommitted.
        val regressedVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = anchorNs + 20_000_000L,
            nowMonoNanos = anchorNs + 40_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 34_000_000L, regressedVsync)

        // 5. Normal advancing VSYNC -> preserved verbatim.
        val validVsync = FrameTimingDiagnosticSource.resolveNormalizedMonoNanos(
            rawVsyncNs = anchorNs + 42_000_000L,
            nowMonoNanos = anchorNs + 48_000_000L,
            sessionAnchorMonoNanos = anchorNs,
            lastCommittedMonoNanos = lastCommitted,
        )
        assertEquals(anchorNs + 42_000_000L, validVsync)
    }

    private fun drainRecords(
        ring: DiagnosticsFrameRingBuffer,
        t0MonoNanos: Long,
    ): List<DiagnosticsFrameDeltaRecord> {
        val encoder = DiagnosticsFrameDeltaEncoder(t0MonoNanos = t0MonoNanos)
        val out = mutableListOf<DiagnosticsFrameDeltaRecord>()
        ring.drainAll(encoder) { out += it }
        return out
    }
}
