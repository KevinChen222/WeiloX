package com.amplayer.navidrome.core.automation.diagnostics

import com.amplayer.navidrome.core.automation.capture.ShotWaitWindow
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.serialization.Serializable

/**
 * Aggregated frame-timing and VSync-miss metrics for a single execution phase
 * (`pre_session`, `pre_roll`, `action`, `post_roll`, or combined active session).
 */
@Serializable
data class DiagnosticsPhaseFrameMetrics(
    val timedFrameCount: Int = 0,
    val jankyFrameCount: Int = 0,
    val missedVsyncFrames: Int = 0,
    val p50FrameMs: Float? = null,
    val p95FrameMs: Float? = null,
    val p99FrameMs: Float? = null,
    val maxFrameMs: Float? = null,
    val maxFrameIntervalMs: Long = 0L,
)

internal enum class DiagnosticsExecutionPhase {
    PRE_SESSION,
    PRE_ROLL,
    ACTION,
    POST_ROLL,
}

/**
 * Pure Kotlin accumulator and percentile/missed-VSync calculator for frame telemetry streams.
 */
internal object DiagnosticsPhaseMetricsCalculator {

    const val KEY_FRAME_BUDGET_MS: String = "frame.budget.ms"
    const val KEY_FRAME_REFRESH_HZ: String = "frame.refresh.hz"
    const val DEFAULT_120HZ_BUDGET_MS: Float = 8.333f
    const val DEFAULT_60HZ_BUDGET_MS: Float = 16.667f

    private const val ACTION_PRE_ROLL: String = "pre_roll"
    private const val ACTION_POST_ROLL: String = "post_roll"

    fun resolveFrameBudgetMs(
        state: Map<String, Float>,
        frameDurationMs: Float,
        janky: Boolean,
    ): Float {
        val explicitBudget = state[KEY_FRAME_BUDGET_MS]
        if (explicitBudget != null && explicitBudget.isFinite() && explicitBudget > 0f) {
            return explicitBudget
        }
        val refreshHz = state[KEY_FRAME_REFRESH_HZ]
        if (refreshHz != null && refreshHz.isFinite() && refreshHz > 0f) {
            return 1_000f / refreshHz
        }
        return if (janky && frameDurationMs < DEFAULT_60HZ_BUDGET_MS) {
            DEFAULT_120HZ_BUDGET_MS
        } else {
            DEFAULT_60HZ_BUDGET_MS
        }
    }

    fun computeMissedVsyncs(durationMs: Float, budgetMs: Float): Int {
        if (!durationMs.isFinite() || !budgetMs.isFinite() || budgetMs <= 0f || durationMs <= budgetMs) {
            return 0
        }
        return (ceil((durationMs / budgetMs).toDouble()).toInt() - 1).coerceAtLeast(0)
    }

    fun classifyPhase(
        record: DiagnosticsFrameDeltaRecord,
        resolvedStep: Int?,
        stepsByIndex: Map<Int, DiagnosticsStepEntry>,
        effectiveRunStartMs: Long?,
    ): DiagnosticsExecutionPhase {
        if (record.stepIndex == null && effectiveRunStartMs != null && record.tMs < effectiveRunStartMs) {
            return DiagnosticsExecutionPhase.PRE_SESSION
        }
        val action = resolvedStep?.let { stepsByIndex[it]?.action }
        return when (action) {
            ACTION_PRE_ROLL -> DiagnosticsExecutionPhase.PRE_ROLL
            ACTION_POST_ROLL -> DiagnosticsExecutionPhase.POST_ROLL
            else -> DiagnosticsExecutionPhase.ACTION
        }
    }

    fun percentile(sortedValues: List<Float>, fraction: Double): Float? {
        if (sortedValues.isEmpty()) return null
        if (sortedValues.size == 1) return sortedValues[0]
        val clamped = fraction.coerceIn(0.0, 1.0)
        val pos = clamped * (sortedValues.size - 1)
        val low = floor(pos).toInt().coerceIn(0, sortedValues.lastIndex)
        val high = ceil(pos).toInt().coerceIn(0, sortedValues.lastIndex)
        if (low == high) return sortedValues[low]
        val weight = (pos - low).toFloat()
        return sortedValues[low] + (sortedValues[high] - sortedValues[low]) * weight
    }

    internal class PhaseAccumulator {
        private val durations = ArrayList<Float>()
        private var jankyCount: Int = 0
        private var missedVsyncSum: Int = 0
        private var maxFrameIntervalMs: Long = 0L
        private var lastTimedFrameMs: Long? = null

        fun onGap() {
            lastTimedFrameMs = null
        }

        fun recordFrame(
            tMs: Long,
            frameDurationMs: Float?,
            janky: Boolean,
            budgetMs: Float,
            duringHostWait: Boolean,
            shotWaitWindows: List<ShotWaitWindow>,
        ) {
            if (duringHostWait) {
                lastTimedFrameMs = null
                return
            }
            if (janky) {
                jankyCount++
            }
            val duration = frameDurationMs?.takeIf { it.isFinite() && it > 0f } ?: return
            durations += duration
            missedVsyncSum += computeMissedVsyncs(duration, budgetMs)
            val prevTMs = lastTimedFrameMs
            if (prevTMs != null && tMs >= prevTMs && !spansShotWaitWindow(prevTMs, tMs, shotWaitWindows)) {
                val delta = tMs - prevTMs
                if (delta > maxFrameIntervalMs) {
                    maxFrameIntervalMs = delta
                }
            }
            lastTimedFrameMs = tMs
        }

        fun hasData(): Boolean = durations.isNotEmpty() || jankyCount > 0

        fun buildOrNull(): DiagnosticsPhaseFrameMetrics? = if (hasData()) build() else null

        fun build(): DiagnosticsPhaseFrameMetrics {
            if (durations.isEmpty()) {
                return DiagnosticsPhaseFrameMetrics(
                    timedFrameCount = 0,
                    jankyFrameCount = jankyCount,
                    missedVsyncFrames = missedVsyncSum,
                    maxFrameIntervalMs = maxFrameIntervalMs,
                )
            }
            val sorted = durations.sorted()
            return DiagnosticsPhaseFrameMetrics(
                timedFrameCount = sorted.size,
                jankyFrameCount = jankyCount,
                missedVsyncFrames = missedVsyncSum,
                p50FrameMs = percentile(sorted, 0.50),
                p95FrameMs = percentile(sorted, 0.95),
                p99FrameMs = percentile(sorted, 0.99),
                maxFrameMs = sorted.last(),
                maxFrameIntervalMs = maxFrameIntervalMs,
            )
        }

        private fun spansShotWaitWindow(
            prevTMs: Long,
            currTMs: Long,
            windows: List<ShotWaitWindow>,
        ): Boolean = windows.any { w -> w.tEndMs >= prevTMs && w.tStartMs <= currTMs }
    }
}
