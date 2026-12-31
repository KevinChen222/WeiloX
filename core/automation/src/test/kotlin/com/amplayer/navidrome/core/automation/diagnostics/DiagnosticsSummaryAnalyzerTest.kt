package com.amplayer.navidrome.core.automation.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsSummaryAnalyzerTest {

    @Test
    fun `detects dual title ghosting overlap from delta frames and separates observations from pixel-verification inferences`() {
        val steps = listOf(
            DiagnosticsStepEntry(
                step = 1,
                action = "open_library",
                from = "home",
                to = "library.albums",
                tStartMs = 0L,
                tEndMs = 80L,
                durationMs = 80L,
            ),
            DiagnosticsStepEntry(
                step = 2,
                action = "scroll_sticky",
                from = "library.albums",
                to = "library.albums",
                tStartMs = 80L,
                tEndMs = 240L,
                durationMs = 160L,
            ),
        )

        val frames = listOf(
            // Frame 0 (keyframe): only inline title visible.
            DiagnosticsFrameDeltaRecord(
                seq = 0,
                tMs = 40L,
                keyframe = true,
                stepIndex = 1,
                changed = mapOf(
                    "library.title.overlay.alpha" to 0.0f,
                    "library.title.inline.alpha" to 1.0f,
                ),
            ),
            // Frame 1 (delta): overlay rises to 0.55 while inline stays at 1.0 -> dual-title overlap!
            DiagnosticsFrameDeltaRecord(
                seq = 1,
                tMs = 100L,
                stepIndex = 2,
                changed = mapOf("library.title.overlay.alpha" to 0.55f),
            ),
            // Frame 2 (delta): inline drops to 0.42 while overlay rises to 0.85 -> still overlapping.
            DiagnosticsFrameDeltaRecord(
                seq = 2,
                tMs = 132L,
                stepIndex = 2,
                changed = mapOf(
                    "library.title.overlay.alpha" to 0.85f,
                    "library.title.inline.alpha" to 0.42f,
                ),
            ),
            // Frame 3 (delta): inline drops below 0.15 -> overlap ends cleanly.
            DiagnosticsFrameDeltaRecord(
                seq = 3,
                tMs = 164L,
                stepIndex = 2,
                changed = mapOf("library.title.inline.alpha" to 0.05f),
            ),
        )

        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = "diag-dual-1",
            captureMode = DiagnosticsCaptureMode.TRACE,
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            durationMs = 240L,
            steps = steps,
            frames = frames,
            droppedFrames = 0,
            metricsCallbacksDropped = 0,
            shotCount = 0,
        )

        // Capture mode is never mutated/auto-upgraded.
        assertEquals(DiagnosticsCaptureMode.TRACE, summary.captureMode)
        assertEquals(2, summary.stepCount)
        assertEquals(4, summary.frameCount)
        assertEquals(0, summary.droppedFrames)

        // Observations contain strictly measured values.
        val obsByKey = summary.observations.associateBy { it.key }
        assertEquals("240", obsByKey["duration_ms"]?.value)
        assertEquals("2", obsByKey["step_count"]?.value)
        assertEquals("4", obsByKey["frame_count"]?.value)
        assertEquals("2", obsByKey["dual_title_alpha_overlap_frames"]?.value)

        // Inferences flag the suspect overlap with requiresPixelVerification = true and exact window/step/elements.
        val overlap = summary.inferences.firstOrNull { it.code == DiagnosticsSummaryAnalyzer.CODE_DUAL_TITLE_OVERLAP }
        assertNotNull(overlap)
        assertTrue(overlap!!.requiresPixelVerification)
        assertEquals(2, overlap.stepIndex)
        assertEquals(100L, overlap.tStartMs)
        assertEquals(132L, overlap.tEndMs)
        assertEquals(
            listOf(DiagnosticsSummaryAnalyzer.OVERLAY_TITLE_ELEMENT, DiagnosticsSummaryAnalyzer.INLINE_TITLE_ELEMENT),
            overlap.elements,
        )
        assertEquals(DiagnosticsCaptureMode.SHOTS, overlap.suggestedNextCaptureMode)
        assertEquals(DiagnosticsCaptureMode.SHOTS, summary.suggestedNextCaptureMode)
    }

    @Test
    fun `mutually exclusive title alphas produce zero visual overlap inferences and report telemetry drops`() {
        val frames = listOf(
            DiagnosticsFrameDeltaRecord(
                seq = 0,
                tMs = 10L,
                keyframe = true,
                stepIndex = 1,
                changed = mapOf("library.title.overlay" to 0.0f, "library.title.inline" to 1.0f),
            ),
            DiagnosticsFrameDeltaRecord(
                seq = 1,
                tMs = 26L,
                stepIndex = 1,
                changed = mapOf("library.title.inline" to 0.10f, "library.title.overlay" to 0.90f),
            ),
        )

        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = "diag-clean-1",
            captureMode = DiagnosticsCaptureMode.TRACE,
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            durationMs = 50L,
            steps = emptyList(),
            frames = frames,
            droppedFrames = 2,
            metricsCallbacksDropped = 1,
            shotCount = 0,
        )

        assertNull(summary.inferences.firstOrNull { it.code == DiagnosticsSummaryAnalyzer.CODE_DUAL_TITLE_OVERLAP })
        val gapInf = summary.inferences.firstOrNull { it.code == DiagnosticsSummaryAnalyzer.CODE_TELEMETRY_GAP }
        assertNotNull(gapInf)
        assertTrue(gapInf!!.requiresPixelVerification)
        assertEquals("2", summary.observations.first { it.key == "dropped_frames" }.value)
        assertEquals("1", summary.observations.first { it.key == "metrics_callbacks_dropped" }.value)
    }

    @Test
    fun `computes missedVsyncFrames percentiles phase breakdown and isolates pre_session jank noise`() {
        val steps = listOf(
            DiagnosticsStepEntry(0, "pre_roll", "home", "home", tStartMs = 2_000L, tEndMs = 2_300L, durationMs = 300L, preRollMs = 300L),
            DiagnosticsStepEntry(1, "act:click", "home", "player.controls", tStartMs = 2_300L, tEndMs = 2_700L, durationMs = 400L),
            DiagnosticsStepEntry(2, "post_roll", "player.controls", "player.controls", tStartMs = 2_700L, tEndMs = 3_200L, durationMs = 500L, postRollMs = 500L),
        )
        val frames = listOf(
            // pre_session noise (stepIndex == null && tMs < 2000ms): 4 severe janky frames during screenrecord init
            DiagnosticsFrameDeltaRecord(
                seq = 0, tMs = 100L, keyframe = true, stepIndex = null, janky = true, frameDurationMs = 50.0f,
                changed = mapOf("frame.budget.ms" to 8.333f, "frame.refresh.hz" to 120f),
            ),
            DiagnosticsFrameDeltaRecord(seq = 1, tMs = 160L, stepIndex = null, janky = true, frameDurationMs = 42.0f),
            DiagnosticsFrameDeltaRecord(seq = 2, tMs = 220L, stepIndex = null, janky = true, frameDurationMs = 35.0f),
            DiagnosticsFrameDeltaRecord(seq = 3, tMs = 280L, stepIndex = null, janky = true, frameDurationMs = 30.0f),
            // pre_roll: 2 smooth frames
            DiagnosticsFrameDeltaRecord(seq = 4, tMs = 2_050L, stepIndex = 0, janky = false, frameDurationMs = 4.0f),
            DiagnosticsFrameDeltaRecord(seq = 5, tMs = 2_058L, stepIndex = 0, janky = false, frameDurationMs = 5.0f),
            // action: 2 frames including 1 spike (25.0ms @ 8.333ms budget -> ceil(3.0001) - 1 = 3 missed vsyncs)
            DiagnosticsFrameDeltaRecord(seq = 6, tMs = 2_320L, stepIndex = 1, janky = false, frameDurationMs = 6.0f),
            DiagnosticsFrameDeltaRecord(seq = 7, tMs = 2_350L, stepIndex = 1, janky = true, frameDurationMs = 25.0f),
            // post_roll: 2 smooth frames
            DiagnosticsFrameDeltaRecord(seq = 8, tMs = 2_750L, stepIndex = 2, janky = false, frameDurationMs = 4.5f),
            DiagnosticsFrameDeltaRecord(seq = 9, tMs = 2_759L, stepIndex = 2, janky = false, frameDurationMs = 4.8f),
        )

        val summary = DiagnosticsSummaryAnalyzer.analyze(
            requestId = "diag-phase-1",
            captureMode = DiagnosticsCaptureMode.VIDEO,
            navigationStatus = "succeeded",
            captureStatus = DiagnosticsCaptureStatuses.COMPLETE,
            durationMs = 3_200L,
            steps = steps,
            frames = frames,
            droppedFrames = 1,
            metricsCallbacksDropped = 0,
            shotCount = 0,
            runStartedAtRelativeMs = 2_000L,
        )

        // pre_session 4 janky frames are isolated into preSessionMetrics and excluded from top-level jank & jank_burst_suspect.
        assertNotNull(summary.preSessionMetrics)
        assertEquals(4, summary.preSessionMetrics!!.timedFrameCount)
        assertEquals(4, summary.preSessionMetrics!!.jankyFrameCount)
        assertTrue(summary.preSessionMetrics!!.missedVsyncFrames > 0)
        assertNull(summary.inferences.firstOrNull { it.code == DiagnosticsSummaryAnalyzer.CODE_JANK_BURST })

        // Top-level active metrics reflect only pre_roll + action + post_roll (6 timed frames, 1 janky, 3 missed vsyncs).
        assertEquals(6, summary.timedFrameCount)
        assertEquals(1, summary.jankyFrameCount)
        assertEquals(3, summary.missedVsyncFrames)
        assertEquals(1, summary.telemetryDroppedFrames)
        assertEquals(4, summary.uiDroppedFrames) // 3 missed VSyncs + 1 non-host-wait ring drop
        assertEquals(25.0f, summary.maxFrameMs ?: 0f, 1e-3f)
        assertNotNull(summary.p50FrameMs)
        assertNotNull(summary.p95FrameMs)
        assertNotNull(summary.p99FrameMs)
        assertTrue(summary.maxFrameIntervalMs > 0L)

        assertEquals(2, summary.preRollMetrics?.timedFrameCount)
        assertEquals(0, summary.preRollMetrics?.missedVsyncFrames)
        assertEquals(2, summary.actionMetrics?.timedFrameCount)
        assertEquals(3, summary.actionMetrics?.missedVsyncFrames)
        assertEquals(25.0f, summary.actionMetrics?.maxFrameMs ?: 0f, 1e-3f)
        assertEquals(2, summary.postRollMetrics?.timedFrameCount)
        assertEquals(0, summary.postRollMetrics?.missedVsyncFrames)
    }
}
