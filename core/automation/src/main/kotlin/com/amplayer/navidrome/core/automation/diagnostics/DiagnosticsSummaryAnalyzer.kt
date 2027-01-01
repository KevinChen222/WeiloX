package com.amplayer.navidrome.core.automation.diagnostics

import com.amplayer.navidrome.core.automation.capture.ShotWaitWindow
import java.util.Locale

/**
 * Pure rule-based analyzer generating `summary.json` from captured diagnostics streams.
 *
 * Strictly separates measured [DiagnosticsSummary.observations] from suspect visual
 * [DiagnosticsSummary.inferences] tagged `requiresPixelVerification = true`, and never
 * auto-upgrades capture mode or re-runs actions.
 */
object DiagnosticsSummaryAnalyzer {

    const val OVERLAY_TITLE_ELEMENT: String = "library.title.overlay"
    const val INLINE_TITLE_ELEMENT: String = "library.title.inline"
    const val DUAL_TITLE_ALPHA_THRESHOLD: Float = 0.15f
    const val JANK_BURST_THRESHOLD: Int = 3

    const val CODE_DUAL_TITLE_OVERLAP: String = "dual_title_overlap_suspect"
    const val CODE_JANK_BURST: String = "jank_burst_suspect"
    const val CODE_TELEMETRY_GAP: String = "telemetry_sampling_gap"

    private val OVERLAY_ALPHA_KEYS: Set<String> = setOf(
        OVERLAY_TITLE_ELEMENT,
        "$OVERLAY_TITLE_ELEMENT.alpha",
    )
    private val INLINE_ALPHA_KEYS: Set<String> = setOf(
        INLINE_TITLE_ELEMENT,
        "$INLINE_TITLE_ELEMENT.alpha",
    )

    fun analyze(
        requestId: String,
        captureMode: DiagnosticsCaptureMode,
        navigationStatus: String,
        captureStatus: String,
        durationMs: Long,
        steps: List<DiagnosticsStepEntry>,
        frames: List<DiagnosticsFrameDeltaRecord>,
        droppedFrames: Int,
        metricsCallbacksDropped: Int,
        shotCount: Int,
        shotWaitWindows: List<ShotWaitWindow> = emptyList(),
        runStartedAtRelativeMs: Long? = null,
    ): DiagnosticsSummary {
        var frameCount = 0
        var jankyFrameCount = 0
        var gapEventCount = 0
        var gapDroppedSum = 0
        var hostWaitDroppedSum = 0
        var hostWaitGapEvents = 0
        val hostWaitDurationMs = shotWaitWindows.sumOf { (it.tEndMs - it.tStartMs).coerceAtLeast(0L) }
        val effectiveRunStartMs = runStartedAtRelativeMs ?: steps.minOfOrNull { it.tStartMs }
        val stepsByIndex = steps.associateBy { it.step }

        val activeAcc = DiagnosticsPhaseMetricsCalculator.PhaseAccumulator()
        val preSessionAcc = DiagnosticsPhaseMetricsCalculator.PhaseAccumulator()
        val preRollAcc = DiagnosticsPhaseMetricsCalculator.PhaseAccumulator()
        val actionAcc = DiagnosticsPhaseMetricsCalculator.PhaseAccumulator()
        val postRollAcc = DiagnosticsPhaseMetricsCalculator.PhaseAccumulator()

        val state = LinkedHashMap<String, Float>()
        val overlapWindows = mutableListOf<OverlapWindow>()
        var currentOverlap: MutableOverlapWindow? = null
        val jankyTimestampsByStep = LinkedHashMap<Int?, MutableList<Long>>()

        for (record in frames) {
            if (record.gap) {
                val duringHostWait = shotWaitWindows.any { w ->
                    record.tMs in (w.tStartMs - HOST_WAIT_MARGIN_BEFORE_MS)..(w.tEndMs + HOST_WAIT_MARGIN_AFTER_MS)
                }
                gapEventCount++
                gapDroppedSum += record.droppedFrames
                if (duringHostWait) {
                    hostWaitGapEvents++
                    hostWaitDroppedSum += record.droppedFrames
                }
                activeAcc.onGap()
                preSessionAcc.onGap()
                preRollAcc.onGap()
                actionAcc.onGap()
                postRollAcc.onGap()
                state.clear()
                currentOverlap?.let {
                    overlapWindows += it.toImmutable()
                    currentOverlap = null
                }
                continue
            }

            frameCount++
            if (record.keyframe) {
                state.clear()
                state.putAll(record.changed)
            } else {
                for (removedKey in record.removed) state.remove(removedKey)
                state.putAll(record.changed)
            }

            val resolvedStep = record.stepIndex ?: resolveStepIndexForTime(steps, record.tMs)
            val duringHostWait = shotWaitWindows.any { w ->
                record.tMs in w.tStartMs..(w.tEndMs + HOST_WAIT_MARGIN_AFTER_MS)
            }
            val phase = DiagnosticsPhaseMetricsCalculator.classifyPhase(
                record = record,
                resolvedStep = resolvedStep,
                stepsByIndex = stepsByIndex,
                effectiveRunStartMs = effectiveRunStartMs,
            )
            val budgetMs = DiagnosticsPhaseMetricsCalculator.resolveFrameBudgetMs(
                state = state,
                frameDurationMs = record.frameDurationMs ?: 0f,
                janky = record.janky,
            )

            if (phase == DiagnosticsExecutionPhase.PRE_SESSION) {
                preSessionAcc.recordFrame(
                    tMs = record.tMs,
                    frameDurationMs = record.frameDurationMs,
                    janky = record.janky,
                    budgetMs = budgetMs,
                    duringHostWait = duringHostWait,
                    shotWaitWindows = shotWaitWindows,
                )
            } else {
                activeAcc.recordFrame(
                    tMs = record.tMs,
                    frameDurationMs = record.frameDurationMs,
                    janky = record.janky,
                    budgetMs = budgetMs,
                    duringHostWait = duringHostWait,
                    shotWaitWindows = shotWaitWindows,
                )
                val phaseAcc = when (phase) {
                    DiagnosticsExecutionPhase.PRE_ROLL -> preRollAcc
                    DiagnosticsExecutionPhase.POST_ROLL -> postRollAcc
                    else -> actionAcc
                }
                phaseAcc.recordFrame(
                    tMs = record.tMs,
                    frameDurationMs = record.frameDurationMs,
                    janky = record.janky,
                    budgetMs = budgetMs,
                    duringHostWait = duringHostWait,
                    shotWaitWindows = shotWaitWindows,
                )
                if (record.janky && !duringHostWait) {
                    jankyFrameCount++
                    jankyTimestampsByStep.getOrPut(resolvedStep) { mutableListOf() }.add(record.tMs)
                }
            }

            val overlayAlpha = resolveMaxMetric(state, OVERLAY_ALPHA_KEYS)
            val inlineAlpha = resolveMaxMetric(state, INLINE_ALPHA_KEYS)
            val bothVisible = overlayAlpha != null &&
                inlineAlpha != null &&
                overlayAlpha > DUAL_TITLE_ALPHA_THRESHOLD &&
                inlineAlpha > DUAL_TITLE_ALPHA_THRESHOLD

            if (bothVisible) {
                val active = currentOverlap
                if (active != null && active.stepIndex == resolvedStep) {
                    active.tEndMs = record.tMs
                    active.frameCount++
                    if (overlayAlpha!! > active.maxOverlayAlpha) active.maxOverlayAlpha = overlayAlpha
                    if (inlineAlpha!! > active.maxInlineAlpha) active.maxInlineAlpha = inlineAlpha
                } else {
                    if (active != null) overlapWindows += active.toImmutable()
                    currentOverlap = MutableOverlapWindow(
                        stepIndex = resolvedStep,
                        tStartMs = record.tMs,
                        tEndMs = record.tMs,
                        maxOverlayAlpha = overlayAlpha!!,
                        maxInlineAlpha = inlineAlpha!!,
                        frameCount = 1,
                    )
                }
            } else if (currentOverlap != null) {
                overlapWindows += currentOverlap!!.toImmutable()
                currentOverlap = null
            }
        }
        currentOverlap?.let { overlapWindows += it.toImmutable() }

        val activeMetrics = activeAcc.build()
        val effectiveDropped = maxOf(droppedFrames, gapDroppedSum)
        val telemetryDroppedFrames = (effectiveDropped - hostWaitDroppedSum).coerceAtLeast(0)
        val uiDroppedFrames = activeMetrics.missedVsyncFrames + telemetryDroppedFrames
        val observations = buildObservations(
            durationMs = durationMs,
            steps = steps,
            frameCount = frameCount,
            droppedFrames = effectiveDropped,
            telemetryDroppedFrames = telemetryDroppedFrames,
            uiDroppedFrames = uiDroppedFrames,
            activeMetrics = activeMetrics,
            hostWaitDurationMs = hostWaitDurationMs,
            hostWaitDroppedFrames = hostWaitDroppedSum,
            hostWaitGapEvents = hostWaitGapEvents,
            metricsCallbacksDropped = metricsCallbacksDropped,
            jankyFrameCount = jankyFrameCount,
            shotCount = shotCount,
            gapEventCount = gapEventCount,
            overlapWindows = overlapWindows,
        )
        val inferences = buildInferences(
            captureMode = captureMode,
            overlapWindows = overlapWindows,
            jankyTimestampsByStep = jankyTimestampsByStep,
            droppedFrames = telemetryDroppedFrames,
            metricsCallbacksDropped = metricsCallbacksDropped,
        )
        val suggestedNext = resolveSuggestedNextMode(captureMode, inferences)

        return DiagnosticsSummary(
            requestId = requestId,
            captureMode = captureMode,
            navigationStatus = navigationStatus,
            captureStatus = captureStatus,
            durationMs = durationMs.coerceAtLeast(0L),
            stepCount = steps.size,
            frameCount = frameCount,
            droppedFrames = effectiveDropped,
            metricsCallbacksDropped = metricsCallbacksDropped.coerceAtLeast(0),
            jankyFrameCount = jankyFrameCount,
            shotCount = shotCount.coerceAtLeast(0),
            hostWaitDurationMs = hostWaitDurationMs,
            hostWaitDroppedFrames = hostWaitDroppedSum,
            hostWaitGapEvents = hostWaitGapEvents,
            uiDroppedFrames = uiDroppedFrames,
            timedFrameCount = activeMetrics.timedFrameCount,
            missedVsyncFrames = activeMetrics.missedVsyncFrames,
            telemetryDroppedFrames = telemetryDroppedFrames,
            p50FrameMs = activeMetrics.p50FrameMs,
            p95FrameMs = activeMetrics.p95FrameMs,
            p99FrameMs = activeMetrics.p99FrameMs,
            maxFrameMs = activeMetrics.maxFrameMs,
            maxFrameIntervalMs = activeMetrics.maxFrameIntervalMs,
            preSessionMetrics = preSessionAcc.buildOrNull(),
            preRollMetrics = preRollAcc.buildOrNull(),
            actionMetrics = actionAcc.buildOrNull(),
            postRollMetrics = postRollAcc.buildOrNull(),
            observations = observations,
            inferences = inferences,
            suggestedNextCaptureMode = suggestedNext,
        )
    }

    private fun buildObservations(
        durationMs: Long,
        steps: List<DiagnosticsStepEntry>,
        frameCount: Int,
        droppedFrames: Int,
        telemetryDroppedFrames: Int,
        uiDroppedFrames: Int,
        activeMetrics: DiagnosticsPhaseFrameMetrics,
        hostWaitDurationMs: Long,
        hostWaitDroppedFrames: Int,
        hostWaitGapEvents: Int,
        metricsCallbacksDropped: Int,
        jankyFrameCount: Int,
        shotCount: Int,
        gapEventCount: Int,
        overlapWindows: List<OverlapWindow>,
    ): List<DiagnosticsObservation> = buildList {
        add(DiagnosticsObservation(key = "duration_ms", value = durationMs.coerceAtLeast(0L).toString(), unit = "ms"))
        add(DiagnosticsObservation(key = "step_count", value = steps.size.toString(), unit = "steps"))
        add(DiagnosticsObservation(key = "frame_count", value = frameCount.toString(), unit = "frames"))
        add(DiagnosticsObservation(key = "dropped_frames", value = droppedFrames.coerceAtLeast(0).toString(), unit = "frames"))
        if (uiDroppedFrames > 0 || hostWaitDurationMs > 0L || hostWaitDroppedFrames > 0 || hostWaitGapEvents > 0) {
            add(DiagnosticsObservation(key = "ui_dropped_frames", value = uiDroppedFrames.toString(), unit = "frames"))
        }
        if (hostWaitDurationMs > 0L || hostWaitDroppedFrames > 0 || hostWaitGapEvents > 0) {
            add(DiagnosticsObservation(key = "host_wait_duration_ms", value = hostWaitDurationMs.toString(), unit = "ms"))
            add(DiagnosticsObservation(key = "host_wait_dropped_frames", value = hostWaitDroppedFrames.toString(), unit = "frames"))
            add(DiagnosticsObservation(key = "host_wait_gap_events", value = hostWaitGapEvents.toString(), unit = "events"))
        }
        if (activeMetrics.timedFrameCount > 0) {
            add(DiagnosticsObservation(key = "timed_frame_count", value = activeMetrics.timedFrameCount.toString(), unit = "frames"))
            add(DiagnosticsObservation(key = "missed_vsync_frames", value = activeMetrics.missedVsyncFrames.toString(), unit = "frames"))
            add(DiagnosticsObservation(key = "telemetry_dropped_frames", value = telemetryDroppedFrames.toString(), unit = "frames"))
            activeMetrics.p50FrameMs?.let { add(DiagnosticsObservation(key = "p50_frame_ms", value = formatFloat(it), unit = "ms")) }
            activeMetrics.p95FrameMs?.let { add(DiagnosticsObservation(key = "p95_frame_ms", value = formatFloat(it), unit = "ms")) }
            activeMetrics.p99FrameMs?.let { add(DiagnosticsObservation(key = "p99_frame_ms", value = formatFloat(it), unit = "ms")) }
            activeMetrics.maxFrameMs?.let { add(DiagnosticsObservation(key = "max_frame_ms", value = formatFloat(it), unit = "ms")) }
            add(DiagnosticsObservation(key = "max_frame_interval_ms", value = activeMetrics.maxFrameIntervalMs.toString(), unit = "ms"))
        }
        add(
            DiagnosticsObservation(
                key = "metrics_callbacks_dropped",
                value = metricsCallbacksDropped.coerceAtLeast(0).toString(),
                unit = "callbacks",
            ),
        )
        add(DiagnosticsObservation(key = "janky_frame_count", value = jankyFrameCount.toString(), unit = "frames"))
        add(DiagnosticsObservation(key = "shot_count", value = shotCount.coerceAtLeast(0).toString(), unit = "shots"))
        if (gapEventCount > 0) {
            add(DiagnosticsObservation(key = "ring_gap_events", value = gapEventCount.toString(), unit = "events"))
        }
        val slowestStep = steps.maxByOrNull { it.durationMs }
        if (slowestStep != null) {
            add(
                DiagnosticsObservation(
                    key = "max_step_duration_ms",
                    value = slowestStep.durationMs.toString(),
                    unit = "ms",
                    stepIndex = slowestStep.step,
                    tStartMs = slowestStep.tStartMs,
                    tEndMs = slowestStep.tEndMs,
                ),
            )
        }
        if (overlapWindows.isNotEmpty()) {
            val worst = overlapWindows.maxBy { it.frameCount }
            add(
                DiagnosticsObservation(
                    key = "dual_title_alpha_overlap_frames",
                    value = overlapWindows.sumOf { it.frameCount }.toString(),
                    unit = "frames",
                    stepIndex = worst.stepIndex,
                    tStartMs = worst.tStartMs,
                    tEndMs = worst.tEndMs,
                ),
            )
        }
    }

    private fun buildInferences(
        captureMode: DiagnosticsCaptureMode,
        overlapWindows: List<OverlapWindow>,
        jankyTimestampsByStep: Map<Int?, List<Long>>,
        droppedFrames: Int,
        metricsCallbacksDropped: Int,
    ): List<DiagnosticsInference> = buildList {
        for (window in overlapWindows) {
            val nextMode = suggestNextForVisualOverlap(captureMode, window)
            val stepDesc = window.stepIndex?.let { "step $it" } ?: "transition"
            add(
                DiagnosticsInference(
                    code = CODE_DUAL_TITLE_OVERLAP,
                    severity = "suspect",
                    summary = "Both $OVERLAY_TITLE_ELEMENT and $INLINE_TITLE_ELEMENT held alpha > " +
                        "$DUAL_TITLE_ALPHA_THRESHOLD simultaneously during $stepDesc " +
                        "(${window.tStartMs}ms..${window.tEndMs}ms); pixel verification required.",
                    requiresPixelVerification = true,
                    stepIndex = window.stepIndex,
                    tStartMs = window.tStartMs,
                    tEndMs = window.tEndMs,
                    elements = listOf(OVERLAY_TITLE_ELEMENT, INLINE_TITLE_ELEMENT),
                    suggestedNextCaptureMode = nextMode,
                    evidence = mapOf(
                        "maxOverlayAlpha" to formatFloat(window.maxOverlayAlpha),
                        "maxInlineAlpha" to formatFloat(window.maxInlineAlpha),
                        "overlappingFrames" to window.frameCount.toString(),
                    ),
                ),
            )
        }

        for ((stepIndex, timestamps) in jankyTimestampsByStep) {
            if (timestamps.size < JANK_BURST_THRESHOLD) continue
            val tStart = timestamps.first()
            val tEnd = timestamps.last()
            val nextMode = if (captureMode != DiagnosticsCaptureMode.VIDEO) DiagnosticsCaptureMode.VIDEO else null
            add(
                DiagnosticsInference(
                    code = CODE_JANK_BURST,
                    severity = "suspect",
                    summary = "Detected ${timestamps.size} janky frames in ${stepIndex?.let { "step $it" } ?: "session"} " +
                        "(${tStart}ms..${tEnd}ms); visual frame pacing verification recommended.",
                    requiresPixelVerification = true,
                    stepIndex = stepIndex,
                    tStartMs = tStart,
                    tEndMs = tEnd,
                    suggestedNextCaptureMode = nextMode,
                    evidence = mapOf("jankyFrames" to timestamps.size.toString()),
                ),
            )
        }

        if (droppedFrames > 0 || metricsCallbacksDropped > 0) {
            add(
                DiagnosticsInference(
                    code = CODE_TELEMETRY_GAP,
                    severity = "warning",
                    summary = "Telemetry sampling experienced drops (ringDropped=$droppedFrames, " +
                        "metricsCallbacksDropped=$metricsCallbacksDropped); transient visual artifacts may be unrecorded.",
                    requiresPixelVerification = true,
                    suggestedNextCaptureMode = if (captureMode == DiagnosticsCaptureMode.TRACE) {
                        DiagnosticsCaptureMode.SHOTS
                    } else {
                        null
                    },
                    evidence = mapOf(
                        "droppedFrames" to droppedFrames.toString(),
                        "metricsCallbacksDropped" to metricsCallbacksDropped.toString(),
                    ),
                ),
            )
        }
    }

    private fun suggestNextForVisualOverlap(
        currentMode: DiagnosticsCaptureMode,
        window: OverlapWindow,
    ): DiagnosticsCaptureMode? = when (currentMode) {
        DiagnosticsCaptureMode.OFF, DiagnosticsCaptureMode.TRACE ->
            if (window.tEndMs - window.tStartMs >= 120L && window.frameCount >= 5) {
                DiagnosticsCaptureMode.VIDEO
            } else {
                DiagnosticsCaptureMode.SHOTS
            }
        DiagnosticsCaptureMode.SHOTS -> DiagnosticsCaptureMode.VIDEO
        DiagnosticsCaptureMode.VIDEO -> null
    }

    private fun resolveSuggestedNextMode(
        currentMode: DiagnosticsCaptureMode,
        inferences: List<DiagnosticsInference>,
    ): DiagnosticsCaptureMode? {
        val suggestions = inferences.mapNotNull { it.suggestedNextCaptureMode }
        if (suggestions.isEmpty() || currentMode == DiagnosticsCaptureMode.VIDEO) return null
        if (DiagnosticsCaptureMode.SHOTS in suggestions && currentMode == DiagnosticsCaptureMode.TRACE) {
            return if (DiagnosticsCaptureMode.VIDEO in suggestions && inferences.any { it.code == CODE_JANK_BURST }) {
                DiagnosticsCaptureMode.VIDEO
            } else {
                DiagnosticsCaptureMode.SHOTS
            }
        }
        return suggestions.first()
    }

    private fun resolveMaxMetric(state: Map<String, Float>, keys: Set<String>): Float? {
        var found: Float? = null
        for (key in keys) {
            val value = state[key] ?: continue
            if (found == null || value > found) found = value
        }
        return found
    }

    private fun resolveStepIndexForTime(steps: List<DiagnosticsStepEntry>, tMs: Long): Int? =
        steps.firstOrNull { tMs in it.tStartMs..it.tEndMs }?.step

    private fun formatFloat(value: Float): String = String.format(Locale.US, "%.3f", value)

    private const val HOST_WAIT_MARGIN_BEFORE_MS: Long = 16L
    private const val HOST_WAIT_MARGIN_AFTER_MS: Long = 100L

    private class MutableOverlapWindow(
        val stepIndex: Int?,
        val tStartMs: Long,
        var tEndMs: Long,
        var maxOverlayAlpha: Float,
        var maxInlineAlpha: Float,
        var frameCount: Int,
    ) {
        fun toImmutable(): OverlapWindow = OverlapWindow(
            stepIndex = stepIndex,
            tStartMs = tStartMs,
            tEndMs = tEndMs,
            maxOverlayAlpha = maxOverlayAlpha,
            maxInlineAlpha = maxInlineAlpha,
            frameCount = frameCount,
        )
    }

    private data class OverlapWindow(
        val stepIndex: Int?,
        val tStartMs: Long,
        val tEndMs: Long,
        val maxOverlayAlpha: Float,
        val maxInlineAlpha: Float,
        val frameCount: Int,
    )
}
