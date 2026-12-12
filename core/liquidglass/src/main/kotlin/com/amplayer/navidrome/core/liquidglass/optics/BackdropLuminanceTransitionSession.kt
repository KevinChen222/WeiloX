package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Discrete luminance classification of the real scrolling content directly behind a floating
 * Liquid Glass dock surface.
 */
@Immutable
enum class AdaptiveBackdropTone {
    /** Bright, white, or pale neutral content behind the dock. */
    LIGHT_BACKDROP,
    /** Dark, dim, or richly saturated artwork/imagery behind the dock. */
    DARK_BACKDROP,
}

/**
 * Discrete event that scheduled a settled behind-dock luminance sample.
 */
@Immutable
enum class BackdropSampleTriggerReason {
    /** First settled sample once the dock probe has valid layout bounds. */
    INITIAL_SETTLE,
    /** Settled sample triggered strictly after active scrolling / flinging stops. */
    SCROLL_SETTLE,
    /** Settled sample triggered by a route, tab, modal, theme, or dock state change. */
    DISCRETE_CHANGE,
    /** Settled sample triggered after the full-screen player sheet finishes closing. */
    SHEET_CLOSED,
}

/**
 * Decision produced by [BackdropSamplingGate.evaluate] determining whether a one-shot settled
 * luminance sample should run and how long to wait for motion/transitions to finish settling.
 */
@Immutable
data class BackdropSampleSchedule(
    val shouldSample: Boolean,
    val settleDelayMs: Long = 0L,
    val reason: BackdropSampleTriggerReason? = null,
) {
    companion object {
        val Idle: BackdropSampleSchedule = BackdropSampleSchedule(shouldSample = false)
    }
}

/**
 * Smooth, unhurried cubic ease-in-out curve shared by both the Dock resting mask / capsule tint
 * and the bottom edge gradient scrim so light/dark backdrop shifts feel organic and lockstep.
 */
val AdaptiveBackdropTransitionEasing: Easing = CubicBezierEasing(0.42f, 0.0f, 0.24f, 1.0f)

/**
 * Calibrated thresholds, settle delays, and transition constants for behind-dock luminance
 * classification.
 *
 * The symmetric Schmitt-trigger deadband (`[enterDarkThreshold, enterLightThreshold]` = `[0.46, 0.55]`)
 * over WCAG dark-vs-light ink contrast preference (`0.50` = equal contrast) prevents flickering
 * across mixed album rows while switching promptly whenever the opposite ink gains a clear
 * readability advantage. Event-driven scroll-idle sampling avoids continuous GPU/CPU wakeups.
 */
@Immutable
data class BackdropLuminanceConfig(
    /** Effective contrast-preference score at or below which LIGHT switches to DARK. */
    val enterDarkThreshold: Float = DEFAULT_ENTER_DARK_THRESHOLD,
    /** Effective contrast-preference score at or above which DARK switches to LIGHT. */
    val enterLightThreshold: Float = DEFAULT_ENTER_LIGHT_THRESHOLD,
    /** Legacy lower-quartile weight kept for [computeEffectiveBackdropBrightness] compatibility. */
    val lowerQuartileWeight: Float = DEFAULT_LOWER_QUARTILE_WEIGHT,
    /** Legacy saturation penalty kept for [computeEffectiveBackdropBrightness] compatibility. */
    val saturationDarknessPenalty: Float = DEFAULT_SATURATION_DARKNESS_PENALTY,
    /** Temporal exponential moving average factor (`0 < emaAlpha <= 1`) for continuous update callers. */
    val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    /** Minimum debounce interval (ms) floor for settled behind-dock samples. */
    val sampleIntervalMs: Long = DEFAULT_SAMPLE_INTERVAL_MS,
    /** Unified crossfade duration (ms) for scroll settle, route/tab switches, sheet close, and previews. */
    val transitionDurationMs: Int = DEFAULT_TRANSITION_DURATION_MS,
    /** Fast crossfade duration (ms) used only on initial cold-start layout settle. */
    val discreteTransitionDurationMs: Int = DEFAULT_DISCRETE_TRANSITION_DURATION_MS,
    /** Wait duration (ms) after scroll stops or player sheet closes before taking one settled sample. */
    val scrollSettleDelayMs: Long = DEFAULT_SCROLL_SETTLE_DELAY_MS,
    /** Wait duration (ms) after a tab/route/theme change so enter transitions finish before sampling. */
    val discreteTriggerSettleDelayMs: Long = DEFAULT_DISCRETE_TRIGGER_SETTLE_DELAY_MS,
) {
    companion object {
        const val DEFAULT_ENTER_DARK_THRESHOLD: Float = 0.46f
        const val DEFAULT_ENTER_LIGHT_THRESHOLD: Float = 0.55f
        const val DEFAULT_LOWER_QUARTILE_WEIGHT: Float = 0.0f
        const val DEFAULT_SATURATION_DARKNESS_PENALTY: Float = 0.0f
        const val DEFAULT_EMA_ALPHA: Float = 0.42f
        const val DEFAULT_SAMPLE_INTERVAL_MS: Long = 140L
        const val DEFAULT_TRANSITION_DURATION_MS: Int = 760
        const val DEFAULT_DISCRETE_TRANSITION_DURATION_MS: Int = 160
        const val DEFAULT_SCROLL_SETTLE_DELAY_MS: Long = 140L
        const val DEFAULT_DISCRETE_TRIGGER_SETTLE_DELAY_MS: Long = 32L

        val Default: BackdropLuminanceConfig = BackdropLuminanceConfig()
    }
}

/**
 * Normalized `[0f, 1f]` sub-rectangle inside the behind-dock probe bounds, weighted to focus
 * luminance sampling directly on the regions where bottom-bar text and icons render.
 */
@Immutable
data class BackdropSampleRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val weight: Float = 1f,
) {
    fun contains(u: Float, v: Float): Boolean =
        weight > 0f && u >= left && u <= right && v >= top && v <= bottom
}

/**
 * Effective translucent glass veil composited between Layer 0 content and dock foreground ink in
 * the two candidate polarity states:
 * - [overBright]: veil active when dark ink (`#0A0A0C`) is rendered (`backdropDarkness = 0f`).
 * - [overDark]: veil active when light ink (`#F7F7FA`) is rendered (`backdropDarkness = 1f`).
 */
@Immutable
data class BackdropSurfaceVeil(
    val overBright: Color,
    val overDark: Color,
) {
    companion object {
        val None: BackdropSurfaceVeil = BackdropSurfaceVeil(
            overBright = Color.Transparent,
            overDark = Color.Transparent,
        )
    }
}

/**
 * Resolves the inversion crossfade duration (ms) for a given sample trigger.
 *
 * Route/tab switches (`DISCRETE_CHANGE`), sheet closes (`SHEET_CLOSED`), scroll settles
 * (`SCROLL_SETTLE`), and transition previews (`null`) all share the same unhurried `760ms`
 * glide; only cold startup (`INITIAL_SETTLE`) uses the shorter settle duration.
 */
fun resolveBackdropTransitionDurationMs(
    reason: BackdropSampleTriggerReason?,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): Int = when (reason) {
    BackdropSampleTriggerReason.INITIAL_SETTLE ->
        config.discreteTransitionDurationMs.coerceAtLeast(100)
    else ->
        config.transitionDurationMs.coerceAtLeast(120)
}

/**
 * Snapshot-backed transition preview and parent-backdrop snapshot signal consumed by
 * [rememberAdaptiveDockBackdropState] so route/zoom transitions can drive smooth `760ms`
 * inversion crossfades in sync with motion using zero GPU readbacks.
 */
@Stable
class BackdropTransitionPreviewState {
    internal sealed interface Command {
        data object SnapshotParent : Command
        data class PreviewSolidColor(val color: Color) : Command
        data object RestoreParent : Command
        data object ClearParentSnapshot : Command
    }

    internal var commandVersion: Int by mutableIntStateOf(0)
        private set

    private val pendingCommands = ArrayDeque<Command>()

    fun snapshotParentBackdrop() {
        enqueue(Command.SnapshotParent)
    }

    fun previewSolidBackdropColor(color: Color) {
        enqueue(Command.PreviewSolidColor(color))
    }

    fun restoreParentBackdropPreview() {
        enqueue(Command.RestoreParent)
    }

    fun clearParentBackdropSnapshot() {
        enqueue(Command.ClearParentSnapshot)
    }

    private fun enqueue(command: Command) {
        if (pendingCommands.size >= MAX_PENDING_COMMANDS) {
            pendingCommands.removeFirst()
        }
        pendingCommands.addLast(command)
        commandVersion += 1
    }

    internal fun drainCommands(): List<Command> {
        if (pendingCommands.isEmpty()) return emptyList()
        val drained = pendingCommands.toList()
        pendingCommands.clear()
        return drained
    }

    companion object {
        private const val MAX_PENDING_COMMANDS: Int = 16
    }
}

/**
 * Pure Kotlin state machine pairing settled real behind-dock samples with pre-detail parent
 * snapshots so zoom enter, exit, cancellation, rapid reversal, and post-scroll settles remain
 * consistent without leaking stale parent snapshots.
 */
class BackdropTransitionPreviewSession {
    var lastSettledSample: BackdropLuminanceSample? = null
        private set

    var savedParentSample: BackdropLuminanceSample? = null
        private set

    fun onRealSample(
        sample: BackdropLuminanceSample,
        reason: BackdropSampleTriggerReason? = null,
    ) {
        @Suppress("UNUSED_VARIABLE")
        val unusedReason = reason
        lastSettledSample = sample
    }

    fun snapshotParent(): BackdropLuminanceSample? {
        if (savedParentSample == null) {
            savedParentSample = lastSettledSample
        }
        return savedParentSample
    }

    fun previewSolidColor(
        color: Color,
        surfaceVeil: BackdropSurfaceVeil = BackdropSurfaceVeil.None,
        config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
    ): BackdropLuminanceSample? = analyzeSolidBackdropColor(
        color = color,
        surfaceVeil = surfaceVeil,
        config = config,
    )

    fun restoreParent(): BackdropLuminanceSample? = savedParentSample

    fun clearParentSnapshot() {
        savedParentSample = null
    }

    fun reset() {
        lastSettledSample = null
        savedParentSample = null
    }
}

/**
 * Perceptual luminance and color-depth summary extracted from a low-resolution behind-dock sample.
 */
@Immutable
data class BackdropLuminanceSample(
    val meanLuma: Float,
    val lowerQuartileLuma: Float,
    val meanSaturation: Float,
    val effectiveBrightness: Float,
    val averageColor: Color,
    /**
     * Normalized `[0f, 1f]` visual content richness behind the dock (`0f` = uniform solid canvas,
     * `1f` = high-contrast / colorful album artwork) used to smoothly transition glass from airy
     * resting translucency to full frosted material when content contacts the dock.
     */
    val contentRichness: Float = 0f,
)

/**
 * Pure Kotlin stateful hysteresis + EMA tracker for behind-dock luminance samples.
 *
 * - [update] / [updateBrightness]: applies exponential smoothing before hysteresis (suitable for
 *   multi-sample streams).
 * - [updateSettled] / [updateSettledBrightness]: classifies a single settled stationary sample
 *   directly through the Schmitt-trigger deadband so scroll-idle sampling responds accurately on
 *   one sample without needing continuous polling.
 */
class BackdropLuminanceHysteresis(
    initialTone: AdaptiveBackdropTone,
    initialBrightness: Float = if (initialTone == AdaptiveBackdropTone.DARK_BACKDROP) 0.10f else 0.92f,
    private val config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
) {
    var tone: AdaptiveBackdropTone = initialTone
        private set

    var smoothedBrightness: Float = initialBrightness.coerceIn(0f, 1f)
        private set

    fun update(sample: BackdropLuminanceSample): AdaptiveBackdropTone =
        updateBrightness(sample.effectiveBrightness)

    fun updateBrightness(rawBrightness: Float): AdaptiveBackdropTone {
        if (!rawBrightness.isFinite()) return tone
        val clamped = rawBrightness.coerceIn(0f, 1f)
        val alpha = config.emaAlpha.coerceIn(0.05f, 1f)
        smoothedBrightness = (smoothedBrightness + (clamped - smoothedBrightness) * alpha).coerceIn(0f, 1f)
        tone = classifyBackdropTone(
            effectiveBrightness = smoothedBrightness,
            currentTone = tone,
            config = config,
        )
        return tone
    }

    fun updateSettled(sample: BackdropLuminanceSample): AdaptiveBackdropTone =
        updateSettledBrightness(sample.effectiveBrightness)

    fun updateSettledBrightness(rawBrightness: Float): AdaptiveBackdropTone {
        if (!rawBrightness.isFinite()) return tone
        val clamped = rawBrightness.coerceIn(0f, 1f)
        smoothedBrightness = clamped
        tone = classifyBackdropTone(
            effectiveBrightness = clamped,
            currentTone = tone,
            config = config,
        )
        return tone
    }

    fun reset(
        newTone: AdaptiveBackdropTone,
        newBrightness: Float = if (newTone == AdaptiveBackdropTone.DARK_BACKDROP) 0.10f else 0.92f,
    ) {
        tone = newTone
        smoothedBrightness = if (newBrightness.isFinite()) newBrightness.coerceIn(0f, 1f) else 0.5f
    }
}

/**
 * Pure Kotlin event-driven gate guaranteeing zero background luminance sampling while scrolling,
 * while the full-screen player sheet is open, or while the screen sits static/idle after settling.
 */
class BackdropSamplingGate {
    private var hasCompletedInitialSample: Boolean = false
    private var wasScrolling: Boolean = false
    private var wasSheetOpen: Boolean = false
    private var pendingReason: BackdropSampleTriggerReason? = null
    private var lastDiscreteKey: Any? = UNSET_KEY
    private var lastIsDarkTheme: Boolean? = null

    fun evaluate(
        isScrolling: Boolean,
        sheetExpandProgress: Float,
        isDarkTheme: Boolean,
        sampleTriggerKey: Any,
        hasValidBounds: Boolean,
        hasOverride: Boolean,
        config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
    ): BackdropSampleSchedule {
        val safeSheet = if (sheetExpandProgress.isFinite()) sheetExpandProgress.coerceIn(0f, 1f) else 0f

        if (hasOverride) {
            pendingReason = null
            wasScrolling = isScrolling
            wasSheetOpen = safeSheet >= SHEET_SAMPLING_PAUSE_THRESHOLD
            lastDiscreteKey = sampleTriggerKey
            lastIsDarkTheme = isDarkTheme
            return BackdropSampleSchedule.Idle
        }

        // Track sheet open/close with hysteresis so we only re-sample once the sheet fully settles closed.
        if (safeSheet >= SHEET_SAMPLING_PAUSE_THRESHOLD) {
            wasSheetOpen = true
        } else if (wasSheetOpen && safeSheet <= SHEET_SAMPLING_RESUME_THRESHOLD) {
            wasSheetOpen = false
            pendingReason = BackdropSampleTriggerReason.SHEET_CLOSED
        }

        // Track discrete theme & navigation/UI key changes (even if they occur mid-scroll or under a sheet).
        if (lastIsDarkTheme != null && lastIsDarkTheme != isDarkTheme) {
            pendingReason = BackdropSampleTriggerReason.DISCRETE_CHANGE
        }
        lastIsDarkTheme = isDarkTheme

        if (lastDiscreteKey !== UNSET_KEY && lastDiscreteKey != sampleTriggerKey) {
            pendingReason = BackdropSampleTriggerReason.DISCRETE_CHANGE
        }
        lastDiscreteKey = sampleTriggerKey

        // Strictly gate out all sampling while scrolling; arm a single post-scroll settle sample instead.
        if (isScrolling) {
            wasScrolling = true
            if (pendingReason == null || pendingReason == BackdropSampleTriggerReason.INITIAL_SETTLE) {
                pendingReason = BackdropSampleTriggerReason.SCROLL_SETTLE
            }
            return BackdropSampleSchedule.Idle
        }

        if (wasScrolling) {
            wasScrolling = false
            if (pendingReason == null) {
                pendingReason = BackdropSampleTriggerReason.SCROLL_SETTLE
            }
        }

        // Suppress sampling while the player sheet covers the dock.
        if (wasSheetOpen || safeSheet >= SHEET_SAMPLING_PAUSE_THRESHOLD) {
            return BackdropSampleSchedule.Idle
        }

        if (!hasCompletedInitialSample && pendingReason == null) {
            pendingReason = BackdropSampleTriggerReason.INITIAL_SETTLE
        }

        val reason = pendingReason ?: return BackdropSampleSchedule.Idle
        if (!hasValidBounds) {
            return BackdropSampleSchedule.Idle
        }

        val delayMs = when (reason) {
            BackdropSampleTriggerReason.INITIAL_SETTLE,
            BackdropSampleTriggerReason.SCROLL_SETTLE,
            BackdropSampleTriggerReason.SHEET_CLOSED,
            -> config.scrollSettleDelayMs.coerceAtLeast(40L)
            BackdropSampleTriggerReason.DISCRETE_CHANGE ->
                config.discreteTriggerSettleDelayMs.coerceAtLeast(16L)
        }
        return BackdropSampleSchedule(
            shouldSample = true,
            settleDelayMs = delayMs,
            reason = reason,
        )
    }

    fun onSampleCompleted() {
        hasCompletedInitialSample = true
        pendingReason = null
    }

    companion object {
        private val UNSET_KEY: Any = Any()
    }
}
