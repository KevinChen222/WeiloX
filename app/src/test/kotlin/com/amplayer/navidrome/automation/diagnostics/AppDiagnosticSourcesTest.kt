package com.amplayer.navidrome.automation.diagnostics

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsCaptureMode
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaEncoder
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameRingBuffer
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSummaryAnalyzer
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppDiagnosticSourcesTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `NavTransitionDiagnosticSource emits zero frames when gate disabled and feeds analyzer when active`() = runTest {
        var callback: ((Long) -> Unit)? = null
        var stopped = false
        val fakeScheduler = object : NavFrameScheduler {
            override fun start(onFrame: (Long) -> Unit) {
                callback = onFrame
                stopped = false
            }

            override fun stop() {
                callback = null
                stopped = true
            }
        }
        var currentSnap = NavTransitionSampleSnapshot(
            route = "library",
            libraryTitleOverlayAlpha = 0.85f,
            libraryTitleInlineAlpha = 0.72f,
            libraryTitleLargeAlpha = 0.10f,
            libraryScrollOffsetDp = 42f,
            libraryTitlePinned = true,
            libraryTitleZoomActive = true,
            libraryTitleZoomProgress = 0.5f,
            albumZoomActive = true,
            albumZoomProgress = 0.35f,
            albumZoomPhase = "OPENING",
            playerSheetProgress = 0f,
            navBackstackDepth = 2,
            scrollAnchorIndex = 0,
            scrollAnchorOffsetPx = 126,
        )

        val source = NavTransitionDiagnosticSource(
            sampleStateProvider = { currentSnap },
            frameScheduler = fakeScheduler,
        )
        val ring = DiagnosticsFrameRingBuffer()

        assertEquals(NavTransitionDiagnosticSource.SOURCE_ID, source.descriptor.id)
        assertEquals(NavTransitionDiagnosticSource.SOURCE_ID, source.samplerId)
        assertEquals(DiagnosticsGate.BIT_NAVIGATION, source.requiredGateBits)
        assertFalse(source.isActive())

        // Disabled gate produces zero samples even on sampleNow.
        source.sampleNow(ring, monoNanos = 1_000_000L, stepIndex = 1)
        val idleRecords = drainRecords(ring, t0MonoNanos = 1_000_000L)
        assertTrue(idleRecords.isEmpty())

        // Enable BIT_NAVIGATION and stream frames.
        DiagnosticsGate.enable(DiagnosticsGate.BIT_NAVIGATION)
        assertTrue(source.isActive())
        source.start(ring)
        callback?.invoke(10_000_000L)
        source.sampleNow(ring, monoNanos = 20_000_000L, stepIndex = 1)
        currentSnap = currentSnap.copy(libraryTitleOverlayAlpha = 0f)
        callback?.invoke(30_000_000L)

        val snapshotJson = source.collectSnapshotJson(correlationId = "req-nav-1")
        assertTrue(snapshotJson.contains("\"sourceId\":\"nav.transition\""))
        assertTrue(snapshotJson.contains("\"unitSummary\":\"dp/alpha/progress\""))
        assertTrue(snapshotJson.contains("\"albumZoomProgress\":0.35"))

        source.stop()
        assertTrue(stopped)

        val records = drainRecords(ring, t0MonoNanos = 10_000_000L)
        assertEquals(3, records.size)
        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = "req-nav-1",
            captureMode = DiagnosticsCaptureMode.TRACE,
            navigationStatus = "idle",
            captureStatus = "complete",
            durationMs = 20L,
            steps = emptyList(),
            frames = records,
            droppedFrames = ring.totalDroppedFrames(),
            metricsCallbacksDropped = ring.metricsCallbacksDroppedCount(),
            shotCount = 0,
        )
        assertTrue(summary.inferences.any { it.code == DiagnosticsSummaryAnalyzer.CODE_DUAL_TITLE_OVERLAP })
    }

    @Test
    fun `FrameTimingDiagnosticSource distinguishes janky frames from dropped callbacks`() = runTest {
        val source = FrameTimingDiagnosticSource(activityProvider = { null })
        val ring = DiagnosticsFrameRingBuffer()

        assertEquals(FrameTimingDiagnosticSource.SOURCE_ID, source.descriptor.id)
        assertEquals(FrameTimingDiagnosticSource.SOURCE_ID, source.samplerId)
        assertEquals(DiagnosticsGate.BIT_RENDER_METRICS, source.requiredGateBits)

        DiagnosticsGate.enable(DiagnosticsGate.BIT_RENDER_METRICS)
        val keys = source.registerKeys(ring)
        val state = FrameTimingDiagnosticSource.ActiveCaptureState(
            sink = ring,
            keys = keys,
            refreshHz = 120f,
            fallbackBudgetMs = 1_000f / 120f,
            windowRef = null,
            listener = null,
            handlerThread = null,
        )

        // Frame 1: smooth 6.0ms frame with 3 dropped callbacks -> NOT janky, dropCount recorded.
        source.recordRawFrameSample(
            state = state,
            monoNanos = 10_000_000L,
            totalDurationNs = 6_000_000L,
            deadlineNs = 8_333_333L,
            layoutMeasureNs = 1_500_000L,
            drawNs = 2_000_000L,
            syncNs = 500_000L,
            commandIssueNs = 1_000_000L,
            dropCountSinceLastInvocation = 3,
        )
        // Frame 2: janky 14.5ms frame exceeding 8.33ms deadline -> janky, 0 dropped callbacks.
        source.recordRawFrameSample(
            state = state,
            monoNanos = 20_000_000L,
            totalDurationNs = 14_500_000L,
            deadlineNs = 8_333_333L,
            layoutMeasureNs = 5_000_000L,
            drawNs = 6_000_000L,
            syncNs = 1_000_000L,
            commandIssueNs = 2_000_000L,
            dropCountSinceLastInvocation = 0,
        )

        val records = drainRecords(ring, t0MonoNanos = 10_000_000L)
        assertEquals(2, records.size)
        assertFalse(records[0].janky)
        assertTrue(records[1].janky)
        assertEquals(3, ring.metricsCallbacksDroppedCount())

        val snapshotJson = source.collectSnapshotJson(correlationId = "req-ft-1")
        assertTrue(snapshotJson.contains("\"sourceId\":\"ui.frame_timing\""))
        assertTrue(snapshotJson.contains("\"sampledFrames\":2"))
        assertTrue(snapshotJson.contains("\"jankyFrames\":1"))
        assertTrue(snapshotJson.contains("\"metricsCallbacksDropped\":3"))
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
