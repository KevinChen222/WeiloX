package com.amplayer.navidrome.core.liquidglass.optics

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.Window
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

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
 * The Schmitt-trigger deadband (`[enterDarkThreshold, enterLightThreshold]` = `[0.50, 0.64]`)
 * prevents light/dark flickering across mixed album rows and card gutters, while event-driven
 * scroll-idle sampling avoids continuous GPU/CPU wakeups while scrolling or sitting static.
 */
@Immutable
data class BackdropLuminanceConfig(
    /** Effective brightness at or below which [AdaptiveBackdropTone.LIGHT_BACKDROP] switches to DARK. */
    val enterDarkThreshold: Float = DEFAULT_ENTER_DARK_THRESHOLD,
    /** Effective brightness at or above which [AdaptiveBackdropTone.DARK_BACKDROP] switches to LIGHT. */
    val enterLightThreshold: Float = DEFAULT_ENTER_LIGHT_THRESHOLD,
    /** Weight given to the 25th-percentile darker pixels so card gutters don't wash out artwork. */
    val lowerQuartileWeight: Float = DEFAULT_LOWER_QUARTILE_WEIGHT,
    /** Darkness penalty applied to vivid saturated artwork so colorful covers count as deep content. */
    val saturationDarknessPenalty: Float = DEFAULT_SATURATION_DARKNESS_PENALTY,
    /** Temporal exponential moving average factor (`0 < emaAlpha <= 1`) for continuous update callers. */
    val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    /** Minimum debounce interval (ms) floor for settled behind-dock samples. */
    val sampleIntervalMs: Long = DEFAULT_SAMPLE_INTERVAL_MS,
    /** Unified crossfade duration (ms) when transitioning between light and dark backdrop regimes after scroll settle. */
    val transitionDurationMs: Int = DEFAULT_TRANSITION_DURATION_MS,
    /** Faster crossfade duration (ms) on discrete route/tab/sheet switches to prevent white-on-white lag. */
    val discreteTransitionDurationMs: Int = DEFAULT_DISCRETE_TRANSITION_DURATION_MS,
    /** Wait duration (ms) after scroll stops or player sheet closes before taking one settled sample. */
    val scrollSettleDelayMs: Long = DEFAULT_SCROLL_SETTLE_DELAY_MS,
    /** Wait duration (ms) after a tab/route/theme change so enter transitions finish before sampling. */
    val discreteTriggerSettleDelayMs: Long = DEFAULT_DISCRETE_TRIGGER_SETTLE_DELAY_MS,
) {
    companion object {
        const val DEFAULT_ENTER_DARK_THRESHOLD: Float = 0.50f
        const val DEFAULT_ENTER_LIGHT_THRESHOLD: Float = 0.64f
        const val DEFAULT_LOWER_QUARTILE_WEIGHT: Float = 0.30f
        const val DEFAULT_SATURATION_DARKNESS_PENALTY: Float = 0.22f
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
 * Live adaptive behind-dock state consumed jointly by the bottom gradient shadow and the dock's
 * resting active-tab mask / capsule tint.
 *
 * Prefer reading [darknessFactorProvider], [brightnessFactorProvider], and [richnessFactorProvider]
 * inside draw or `graphicsLayer` phases to avoid composition-phase recompositions across the
 * 760ms crossfade. The direct float properties ([darknessFactor], [smoothedBrightness],
 * [contentRichness]) delegate to those providers for backward compatibility.
 */
@Stable
class AdaptiveDockBackdropState(
    val tone: AdaptiveBackdropTone,
    val darknessFactorProvider: () -> Float,
    val brightnessFactorProvider: () -> Float,
    val richnessFactorProvider: () -> Float = { 0f },
) {
    constructor(
        tone: AdaptiveBackdropTone,
        darknessFactor: Float,
        smoothedBrightness: Float,
        contentRichness: Float = 0f,
    ) : this(
        tone = tone,
        darknessFactorProvider = { darknessFactor },
        brightnessFactorProvider = { smoothedBrightness },
        richnessFactorProvider = { contentRichness },
    )

    val darknessFactor: Float
        get() = darknessFactorProvider()

    val smoothedBrightness: Float
        get() = brightnessFactorProvider()

    val contentRichness: Float
        get() = richnessFactorProvider()
}

/**
 * Optional override for [rememberAdaptiveDockBackdropState] (primarily for deterministic previews
 * or tests). When `null`, event-driven behind-dock luminance sampling is active.
 */
val LocalAdaptiveBackdropDarknessOverride: ProvidableCompositionLocal<Float?> =
    compositionLocalOf { null }

/**
 * Mutable coordinate holder updated in `onGloballyPositioned` with zero ongoing Compose
 * recompositions; [hasValidBounds] flips once from `false` to `true` after first layout so the
 * initial settled sample triggers without polling.
 */
@Stable
class DockBackdropProbeBounds internal constructor() {
    @Volatile
    internal var rootRect: Rect = Rect.Zero

    @Volatile
    internal var windowRect: Rect = Rect.Zero

    /**
     * Optional outer-dock window top (`px`) recorded from the full dock wrapper (including stacked
     * MiniPlayer) so the API 29-32 `PixelCopy` fallback samples cleanly above the entire dock
     * rather than self-sampling a stacked MiniPlayer directly above the TabBar row.
     */
    @Volatile
    internal var outerWindowTopPx: Float = Float.NaN

    internal var hasValidBounds: Boolean by mutableStateOf(false)
        private set

    internal fun updateBounds(root: Rect, window: Rect) {
        rootRect = root
        windowRect = window
        if (!hasValidBounds && ((root.width >= 8f && root.height >= 8f) || (window.width >= 16f && window.height >= 8f))) {
            hasValidBounds = true
        }
    }

    internal fun updateOuterWindowTop(topPx: Float) {
        if (topPx.isFinite()) {
            outerWindowTopPx = topPx
        }
    }
}

/**
 * Remembers a [DockBackdropProbeBounds] instance for [Modifier.dockBackdropProbeTarget] and
 * [rememberAdaptiveDockBackdropState].
 */
@Composable
fun rememberDockBackdropProbeBounds(): DockBackdropProbeBounds = remember {
    DockBackdropProbeBounds()
}

/**
 * Records the layout bounds of a floating dock container for behind-dock luminance sampling
 * without triggering recomposition on scroll or layout ticks.
 */
fun Modifier.dockBackdropProbeTarget(bounds: DockBackdropProbeBounds): Modifier =
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            bounds.updateBounds(
                root = coords.boundsInRoot(),
                window = coords.boundsInWindow(),
            )
        }
    }

/**
 * Records the outer top edge of a multi-row dock wrapper (e.g. stacked MiniPlayer + TabBar) so the
 * `PixelCopy` fallback probes unobstructed content above the entire dock chrome.
 */
fun Modifier.dockBackdropOuterExclusionBounds(bounds: DockBackdropProbeBounds): Modifier =
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            bounds.updateOuterWindowTop(coords.boundsInWindow().top)
        }
    }

internal fun computePixelCopyProbeRect(
    windowRect: Rect,
    outerWindowTopPx: Float,
    probeBandHeightPx: Float,
): Rect? {
    if (windowRect.width < 16f || !probeBandHeightPx.isFinite() || probeBandHeightPx < 4f) return null
    val effectiveTop = if (outerWindowTopPx.isFinite() && outerWindowTopPx > 0f) {
        min(windowRect.top, outerWindowTopPx)
    } else {
        windowRect.top
    }
    if (effectiveTop < probeBandHeightPx + 4f) return null
    val horizontalInset = windowRect.width * 0.08f
    val left = (windowRect.left + horizontalInset).coerceAtLeast(0f)
    val right = (windowRect.right - horizontalInset).coerceAtLeast(left + 1f)
    val top = (effectiveTop - probeBandHeightPx - 2f).coerceAtLeast(0f)
    val bottom = (effectiveTop - 2f).coerceAtLeast(top + 1f)
    if (right - left < 8f || bottom - top < 4f) return null
    return Rect(left = left, top = top, right = right, bottom = bottom)
}

/**
 * Computes perceptual brightness (`0f..1f`), lower-quartile luma, mean saturation, and effective
 * color-depth brightness from an ARGB pixel buffer in `O(N)` time using a fixed 32-bin histogram.
 */
fun analyzeBackdropPixels(
    argbPixels: IntArray,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): BackdropLuminanceSample? {
    if (argbPixels.isEmpty()) return null
    val hist = IntArray(LUMA_HISTOGRAM_BINS)
    var count = 0
    var sumLuma = 0f
    var sumSat = 0f
    var sumR = 0f
    var sumG = 0f
    var sumB = 0f

    for (pixel in argbPixels) {
        val alpha = (pixel ushr 24) and 0xFF
        if (alpha < 16) continue
        val r = ((pixel ushr 16) and 0xFF) / 255f
        val g = ((pixel ushr 8) and 0xFF) / 255f
        val b = (pixel and 0xFF) / 255f
        val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val sat = (cMax - cMin).coerceIn(0f, 1f)
        val bin = (luma * (LUMA_HISTOGRAM_BINS - 1)).roundToInt().coerceIn(0, LUMA_HISTOGRAM_BINS - 1)
        hist[bin]++
        sumLuma += luma
        sumSat += sat
        sumR += r
        sumG += g
        sumB += b
        count++
    }

    if (count == 0) return null
    val invCount = 1f / count.toFloat()
    val meanLuma = (sumLuma * invCount).coerceIn(0f, 1f)
    val meanSat = (sumSat * invCount).coerceIn(0f, 1f)

    // 25th & 75th-percentile luma from the fixed 32-bin histogram (O(32), zero allocations)
    val targetP25Rank = max(1, (count * 0.25f).roundToInt())
    val targetP75Rank = max(1, (count * 0.75f).roundToInt())
    var cumulative = 0
    var p25Bin = -1
    var p75Bin = LUMA_HISTOGRAM_BINS - 1
    for (bin in 0 until LUMA_HISTOGRAM_BINS) {
        cumulative += hist[bin]
        if (p25Bin < 0 && cumulative >= targetP25Rank) {
            p25Bin = bin
        }
        if (cumulative >= targetP75Rank) {
            p75Bin = bin
            break
        }
    }
    val lowerQuartileLuma = p25Bin.coerceAtLeast(0).toFloat() / (LUMA_HISTOGRAM_BINS - 1).toFloat()
    val upperQuartileLuma = p75Bin.coerceAtLeast(0).toFloat() / (LUMA_HISTOGRAM_BINS - 1).toFloat()
    val effectiveBrightness = computeEffectiveBackdropBrightness(
        meanLuma = meanLuma,
        lowerQuartileLuma = lowerQuartileLuma,
        meanSaturation = meanSat,
        config = config,
    )
    val contentRichness = computeBackdropContentRichness(
        lowerQuartileLuma = lowerQuartileLuma,
        upperQuartileLuma = upperQuartileLuma,
        meanSaturation = meanSat,
    )
    return BackdropLuminanceSample(
        meanLuma = meanLuma,
        lowerQuartileLuma = lowerQuartileLuma,
        meanSaturation = meanSat,
        effectiveBrightness = effectiveBrightness,
        averageColor = Color(
            red = (sumR * invCount).coerceIn(0f, 1f),
            green = (sumG * invCount).coerceIn(0f, 1f),
            blue = (sumB * invCount).coerceIn(0f, 1f),
            alpha = 1f,
        ),
        contentRichness = contentRichness,
    )
}

/**
 * Computes `[0f, 1f]` visual content richness behind the dock from luma interquartile dispersion
 * (`upperQuartileLuma - lowerQuartileLuma`) and chroma saturation (`meanSaturation`):
 * - Flat solid white/black canvas -> `0f` (clearer resting glass).
 * - Rich/high-contrast album artwork contacting the dock -> smoothly approaches `1f` (full frosted material).
 */
fun computeBackdropContentRichness(
    lowerQuartileLuma: Float,
    upperQuartileLuma: Float,
    meanSaturation: Float,
): Float {
    val safeLow = if (lowerQuartileLuma.isFinite()) lowerQuartileLuma.coerceIn(0f, 1f) else 0f
    val safeHigh = if (upperQuartileLuma.isFinite()) upperQuartileLuma.coerceIn(safeLow, 1f) else safeLow
    val safeSat = if (meanSaturation.isFinite()) meanSaturation.coerceIn(0f, 1f) else 0f
    val lumaSpread = (safeHigh - safeLow).coerceIn(0f, 1f)
    return (lumaSpread * 1.45f + safeSat * 0.95f).coerceIn(0f, 1f)
}

/**
 * Combines mean luminance, lower-quartile luminance, and chroma saturation into a single
 * `[0f, 1f]` perceptual brightness score where dark or richly colored imagery scores low and
 * bright white/light neutral pages score high.
 */
fun computeEffectiveBackdropBrightness(
    meanLuma: Float,
    lowerQuartileLuma: Float = meanLuma,
    meanSaturation: Float = 0f,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): Float {
    val safeMean = if (meanLuma.isFinite()) meanLuma.coerceIn(0f, 1f) else 0.5f
    val safeQ25 = if (lowerQuartileLuma.isFinite()) lowerQuartileLuma.coerceIn(0f, 1f) else safeMean
    val safeSat = if (meanSaturation.isFinite()) meanSaturation.coerceIn(0f, 1f) else 0f
    val qWeight = config.lowerQuartileWeight.coerceIn(0f, 0.7f)
    val satPenalty = config.saturationDarknessPenalty.coerceIn(0f, 0.5f)
    val weightedLuma = safeMean * (1f - qWeight) + safeQ25 * qWeight
    return (weightedLuma - safeSat * satPenalty).coerceIn(0f, 1f)
}

/**
 * Pure Schmitt-trigger hysteresis classifier preventing flicker between [AdaptiveBackdropTone.LIGHT_BACKDROP]
 * and [AdaptiveBackdropTone.DARK_BACKDROP] across the deadband `[enterDarkThreshold, enterLightThreshold]`.
 */
fun classifyBackdropTone(
    effectiveBrightness: Float,
    currentTone: AdaptiveBackdropTone,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): AdaptiveBackdropTone {
    if (!effectiveBrightness.isFinite()) return currentTone
    val enterDark = config.enterDarkThreshold.coerceIn(0.05f, 0.90f)
    val enterLight = config.enterLightThreshold.coerceIn(enterDark + 0.02f, 0.98f)
    return when (currentTone) {
        AdaptiveBackdropTone.LIGHT_BACKDROP ->
            if (effectiveBrightness <= enterDark) AdaptiveBackdropTone.DARK_BACKDROP else AdaptiveBackdropTone.LIGHT_BACKDROP
        AdaptiveBackdropTone.DARK_BACKDROP ->
            if (effectiveBrightness >= enterLight) AdaptiveBackdropTone.LIGHT_BACKDROP else AdaptiveBackdropTone.DARK_BACKDROP
    }
}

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

/**
 * Low-power, event-driven behind-dock luminance observer driving both the bottom edge gradient
 * scrim and the dock's resting active-tab mask / capsule tint from a single synchronized animated
 * progress value.
 *
 * Sampling runs strictly after scrolling stops ([isScrolling] transitions `true -> false`) and on
 * discrete UI settles (initial layout, [sampleTriggerKey] change, theme switch, or player sheet
 * close) — never continuously while scrolling or sitting static.
 *
 * Sampling strategy (in priority order):
 * 1. **API 33+ with [backdrop]**: downsamples the exact behind-dock rectangle from
 *    `backdrop.raw.graphicsLayer` (Layer 0 content strictly behind the dock — zero self-sampling
 *    feedback loop) into a tiny `16×6` offscreen probe.
 * 2. **API 29-32 or missing [backdrop]**: uses asynchronous `PixelCopy` on a dedicated background
 *    `HandlerThread` into a single pre-allocated `24×6` bitmap over an unobstructed strip
 *    immediately above the dock bounds.
 * 3. **Headless / preview fallback**: derives brightness from [LocalLiquidGlassPalette] or theme
 *    polarity (`isDarkTheme`).
 */
@Composable
fun rememberAdaptiveDockBackdropState(
    isDarkTheme: Boolean,
    backdrop: LiquidBackdrop?,
    probeBounds: DockBackdropProbeBounds,
    sheetExpandProgress: () -> Float = { 0f },
    isScrolling: Boolean = false,
    sampleTriggerKey: Any = Unit,
    config: BackdropLuminanceConfig = BackdropLuminanceConfig.Default,
): AdaptiveDockBackdropState {
    val overrideDarkness = LocalAdaptiveBackdropDarknessOverride.current
    val dynamicPalette = LocalLiquidGlassPalette.current
    val view = LocalView.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val probeLayer = rememberGraphicsLayer()

    val currentSheetExpandProgress by rememberUpdatedState(sheetExpandProgress)
    val currentBackdrop by rememberUpdatedState(backdrop)
    val currentPalette by rememberUpdatedState(dynamicPalette)
    val currentIsDarkTheme by rememberUpdatedState(isDarkTheme)
    val currentIsScrolling by rememberUpdatedState(isScrolling)
    val lastGpuSampleUptimeMs = remember { LongArray(1) { 0L } }

    val initialTone = if (isDarkTheme || dynamicPalette != null) {
        AdaptiveBackdropTone.DARK_BACKDROP
    } else {
        AdaptiveBackdropTone.LIGHT_BACKDROP
    }
    val initialBrightness = dynamicPalette?.anchorColor?.luminance()
        ?: if (isDarkTheme) 0.08f else 0.94f
    val initialDarkness = if (initialTone == AdaptiveBackdropTone.DARK_BACKDROP) 1f else 0f

    val tracker = remember(config) {
        BackdropLuminanceHysteresis(
            initialTone = initialTone,
            initialBrightness = initialBrightness,
            config = config,
        )
    }
    val samplingGate = remember { BackdropSamplingGate() }

    var currentTone by remember { mutableStateOf(initialTone) }
    var targetBrightness by remember { mutableFloatStateOf(initialBrightness) }
    var targetRichness by remember { mutableFloatStateOf(if (dynamicPalette != null) 0.75f else 0f) }
    var lastTriggerReason by remember { mutableStateOf<BackdropSampleTriggerReason?>(null) }
    val darknessAnim = remember { Animatable(initialDarkness) }
    val brightnessAnim = remember { Animatable(initialBrightness) }
    val richnessAnim = remember { Animatable(targetRichness) }

    // Snap baseline cleanly on explicit theme polarity switch so there is no stale cross-theme flash.
    var lastAppliedDarkTheme by remember { mutableStateOf(isDarkTheme) }
    LaunchedEffect(isDarkTheme) {
        if (lastAppliedDarkTheme != isDarkTheme) {
            lastAppliedDarkTheme = isDarkTheme
            val baselineTone = if (isDarkTheme || currentPalette != null) {
                AdaptiveBackdropTone.DARK_BACKDROP
            } else {
                AdaptiveBackdropTone.LIGHT_BACKDROP
            }
            val baselineBrightness = currentPalette?.anchorColor?.luminance()
                ?: if (isDarkTheme) 0.08f else 0.94f
            val baselineDarkness = if (baselineTone == AdaptiveBackdropTone.DARK_BACKDROP) 1f else 0f
            tracker.reset(baselineTone, baselineBrightness)
            currentTone = tracker.tone
            targetBrightness = tracker.smoothedBrightness
            darknessAnim.snapTo(baselineDarkness)
            brightnessAnim.snapTo(baselineBrightness)
        }
    }

    // Observe discrete player sheet open/close transitions without recomposing on every drag frame.
    var isSheetBlockingSample by remember {
        mutableStateOf(currentSheetExpandProgress() >= SHEET_SAMPLING_PAUSE_THRESHOLD)
    }
    var sheetClosedEpoch by remember { mutableIntStateOf(0) }
    LaunchedEffect(overrideDarkness) {
        if (overrideDarkness != null) return@LaunchedEffect
        var sheetWasOpen = currentSheetExpandProgress() >= SHEET_SAMPLING_PAUSE_THRESHOLD
        snapshotFlow { currentSheetExpandProgress() }.collect { progress ->
            val safeP = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            if (!sheetWasOpen && safeP >= SHEET_SAMPLING_PAUSE_THRESHOLD) {
                sheetWasOpen = true
                isSheetBlockingSample = true
            } else if (sheetWasOpen && safeP <= SHEET_SAMPLING_RESUME_THRESHOLD) {
                sheetWasOpen = false
                isSheetBlockingSample = false
                sheetClosedEpoch++
            }
        }
    }

    // Reusable background HandlerThread + tiny 24x6 PixelCopy buffer (allocated lazily, freed on dispose).
    val pixelCopyResources = remember {
        PixelCopyProbeResources(width = PIXEL_COPY_PROBE_WIDTH, height = PIXEL_COPY_PROBE_HEIGHT)
    }
    DisposableEffect(pixelCopyResources) {
        onDispose { pixelCopyResources.release() }
    }

    val layerProbeBuffer = remember { IntArray(LAYER_PROBE_WIDTH * LAYER_PROBE_HEIGHT) }
    val probeBandHeightPx = with(density) { PIXEL_COPY_PROBE_BAND_DP.dp.toPx() }

    // Event-driven one-shot settled sampler: runs strictly after scroll stops or discrete triggers.
    LaunchedEffect(
        overrideDarkness,
        view,
        config,
        isScrolling,
        isSheetBlockingSample,
        sheetClosedEpoch,
        isDarkTheme,
        sampleTriggerKey,
        probeBounds.hasValidBounds,
    ) {
        val sheetProgressNow = if (isSheetBlockingSample) 1f else currentSheetExpandProgress()
        val schedule = samplingGate.evaluate(
            isScrolling = isScrolling,
            sheetExpandProgress = sheetProgressNow,
            isDarkTheme = isDarkTheme,
            sampleTriggerKey = sampleTriggerKey,
            hasValidBounds = probeBounds.hasValidBounds,
            hasOverride = overrideDarkness != null,
            config = config,
        )
        if (!schedule.shouldSample) return@LaunchedEffect

        // Aggressive settle debounce & cooldown on scroll-settle so rapid up/down scroll
        // reversals NEVER trigger repeated 16x6 ImageReader GPU readbacks.
        val effectiveDelayMs = when (schedule.reason) {
            BackdropSampleTriggerReason.SCROLL_SETTLE ->
                max(schedule.settleDelayMs, SCROLL_SETTLE_GPU_DEBOUNCE_MS)
            else -> schedule.settleDelayMs
        }
        delay(effectiveDelayMs)
        if (currentIsScrolling) return@LaunchedEffect

        if (schedule.reason == BackdropSampleTriggerReason.SCROLL_SETTLE) {
            val elapsedSinceLastMs = SystemClock.uptimeMillis() - lastGpuSampleUptimeMs[0]
            if (lastGpuSampleUptimeMs[0] > 0L && elapsedSinceLastMs < MIN_SCROLL_GPU_READBACK_INTERVAL_MS) {
                delay(MIN_SCROLL_GPU_READBACK_INTERVAL_MS - elapsedSinceLastMs)
                if (currentIsScrolling) return@LaunchedEffect
            }
        }

        if (!view.isAttachedToWindow || view.windowVisibility != View.VISIBLE) {
            return@LaunchedEffect
        }
        if (currentSheetExpandProgress() >= SHEET_SAMPLING_PAUSE_THRESHOLD) {
            return@LaunchedEffect
        }

        val sample = captureSettledBackdropSample(
            view = view,
            activeBackdrop = currentBackdrop,
            probeBounds = probeBounds,
            probeLayer = probeLayer,
            layerProbeBuffer = layerProbeBuffer,
            pixelCopyResources = pixelCopyResources,
            probeBandHeightPx = probeBandHeightPx,
            density = density,
            layoutDirection = layoutDirection,
            config = config,
            isScrollingProvider = { currentIsScrolling },
        )
        if (currentIsScrolling) return@LaunchedEffect
        lastGpuSampleUptimeMs[0] = SystemClock.uptimeMillis()
        samplingGate.onSampleCompleted()
        lastTriggerReason = schedule.reason

        if (sample != null) {
            val nextTone = tracker.updateSettled(sample)
            currentTone = nextTone
            targetBrightness = tracker.smoothedBrightness
            targetRichness = sample.contentRichness
        } else {
            val fallbackBrightness = currentPalette?.anchorColor?.luminance()
                ?: if (currentIsDarkTheme) 0.08f else 0.94f
            val nextTone = tracker.updateSettledBrightness(fallbackBrightness)
            currentTone = nextTone
            targetBrightness = tracker.smoothedBrightness
            targetRichness = if (currentPalette != null) 0.75f else 0f
        }
    }

    val targetDarkness = when {
        overrideDarkness != null -> overrideDarkness.coerceIn(0f, 1f)
        currentTone == AdaptiveBackdropTone.DARK_BACKDROP -> 1f
        else -> 0f
    }

    // Single unified smooth animation driving darknessFactor, smoothedBrightness, and contentRichness in lockstep.
    // Discrete route/tab/sheet transitions use a snappier duration (220ms) so closing a dark album
    // page back to a white Home screen never leaves white-on-white dock chrome, while scroll settles
    // retain the unhurried 760ms glide.
    LaunchedEffect(
        targetDarkness,
        targetBrightness,
        targetRichness,
        overrideDarkness,
        lastTriggerReason,
        config.transitionDurationMs,
        config.discreteTransitionDurationMs,
    ) {
        if (overrideDarkness != null) {
            val clampedOverride = overrideDarkness.coerceIn(0f, 1f)
            darknessAnim.snapTo(clampedOverride)
            brightnessAnim.snapTo(1f - clampedOverride)
            richnessAnim.snapTo(clampedOverride)
            return@LaunchedEffect
        }
        val effectiveDurationMs = when (lastTriggerReason) {
            BackdropSampleTriggerReason.DISCRETE_CHANGE,
            BackdropSampleTriggerReason.SHEET_CLOSED,
            BackdropSampleTriggerReason.INITIAL_SETTLE,
            -> config.discreteTransitionDurationMs.coerceAtLeast(100)
            else -> config.transitionDurationMs.coerceAtLeast(120)
        }
        val animSpec = tween<Float>(
            durationMillis = effectiveDurationMs,
            easing = AdaptiveBackdropTransitionEasing,
        )
        coroutineScope {
            launch { darknessAnim.animateTo(targetDarkness, animSpec) }
            launch { brightnessAnim.animateTo(targetBrightness, animSpec) }
            launch { richnessAnim.animateTo(targetRichness, animSpec) }
        }
    }

    val effectiveTone = when {
        overrideDarkness != null ->
            if (overrideDarkness >= 0.5f) AdaptiveBackdropTone.DARK_BACKDROP else AdaptiveBackdropTone.LIGHT_BACKDROP
        else -> currentTone
    }

    return remember(effectiveTone, overrideDarkness, darknessAnim, brightnessAnim, richnessAnim) {
        AdaptiveDockBackdropState(
            tone = effectiveTone,
            darknessFactorProvider = {
                overrideDarkness?.coerceIn(0f, 1f) ?: darknessAnim.value.coerceIn(0f, 1f)
            },
            brightnessFactorProvider = {
                overrideDarkness?.let { 1f - it.coerceIn(0f, 1f) }
                    ?: brightnessAnim.value.coerceIn(0f, 1f)
            },
            richnessFactorProvider = {
                overrideDarkness?.coerceIn(0f, 1f) ?: richnessAnim.value.coerceIn(0f, 1f)
            },
        )
    }
}

private suspend fun captureSettledBackdropSample(
    view: View,
    activeBackdrop: LiquidBackdrop?,
    probeBounds: DockBackdropProbeBounds,
    probeLayer: GraphicsLayer,
    layerProbeBuffer: IntArray,
    pixelCopyResources: PixelCopyProbeResources,
    probeBandHeightPx: Float,
    density: Density,
    layoutDirection: LayoutDirection,
    config: BackdropLuminanceConfig,
    isScrollingProvider: () -> Boolean = { false },
): BackdropLuminanceSample? {
    // 1. Primary path (API 33+): bounded retry (max 3 frames) in case layer is mid-recording or first-paint
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && activeBackdrop != null) {
        repeat(MAX_LAYER_CAPTURE_ATTEMPTS) { attempt ->
            withFrameNanos { }
            if (isScrollingProvider()) return null
            val rootRect = probeBounds.rootRect
            if (
                rootRect.width >= 8f &&
                rootRect.height >= 8f &&
                !activeBackdrop.raw.graphicsLayer.isReleased &&
                !LiquidBackdropRecordingGuard.isRecording()
            ) {
                val layerSize = activeBackdrop.raw.graphicsLayer.size
                if (layerSize.width > 0 && layerSize.height > 0) {
                    val sample = runCatching {
                        val sampleWidth = rootRect.width.coerceAtLeast(8f)
                        val sampleHeight = rootRect.height.coerceAtLeast(8f)
                        probeLayer.record(
                            density = density,
                            layoutDirection = layoutDirection,
                            size = IntSize(LAYER_PROBE_WIDTH, LAYER_PROBE_HEIGHT),
                        ) {
                            scale(
                                scaleX = LAYER_PROBE_WIDTH.toFloat() / sampleWidth,
                                scaleY = LAYER_PROBE_HEIGHT.toFloat() / sampleHeight,
                                pivot = Offset.Zero,
                            ) {
                                translate(left = -rootRect.left, top = -rootRect.top) {
                                    drawLayer(activeBackdrop.raw.graphicsLayer)
                                }
                            }
                        }
                        if (isScrollingProvider()) return@runCatching null
                        val hwOrSw = probeLayer.toImageBitmap().asAndroidBitmap()
                        withContext(Dispatchers.Default) {
                            val readable = if (
                                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                hwOrSw.config == Bitmap.Config.HARDWARE
                            ) {
                                val copied = hwOrSw.copy(Bitmap.Config.ARGB_8888, false)
                                hwOrSw.recycle()
                                copied
                            } else {
                                hwOrSw
                            }
                            if (readable == null) return@withContext null
                            try {
                                if (readable.width == LAYER_PROBE_WIDTH && readable.height == LAYER_PROBE_HEIGHT) {
                                    readable.getPixels(
                                        layerProbeBuffer,
                                        0,
                                        LAYER_PROBE_WIDTH,
                                        0,
                                        0,
                                        LAYER_PROBE_WIDTH,
                                        LAYER_PROBE_HEIGHT,
                                    )
                                    analyzeBackdropPixels(layerProbeBuffer, config)
                                } else {
                                    null
                                }
                            } finally {
                                readable.recycle()
                            }
                        }
                    }.getOrNull()
                    if (sample != null) return sample
                }
            }
            if (attempt < MAX_LAYER_CAPTURE_ATTEMPTS - 1) {
                delay(16L)
            }
        }
    }

    // 2. Secondary path (API 29-32 or backdrop unavailable): single async PixelCopy strip above entire dock
    val window = view.context.findHostWindow()
    val probeRect = computePixelCopyProbeRect(
        windowRect = probeBounds.windowRect,
        outerWindowTopPx = probeBounds.outerWindowTopPx,
        probeBandHeightPx = probeBandHeightPx,
    )
    if (window != null && probeRect != null) {
        val srcRect = AndroidRect(
            probeRect.left.roundToInt().coerceAtLeast(0),
            probeRect.top.roundToInt().coerceAtLeast(0),
            probeRect.right.roundToInt().coerceAtLeast(1),
            probeRect.bottom.roundToInt().coerceAtLeast(1),
        )
        if (srcRect.width() >= 8 && srcRect.height() >= 4) {
            return pixelCopyResources.sampleWindowRect(window, srcRect, config)
        }
    }
    return null
}

/**
 * Tracks exclusive occupancy of a reusable `PixelCopy` destination bitmap across cancellable
 * coroutines, asynchronous `PixelCopy` callbacks, and `release()` lifecycle teardown.
 *
 * - An in-flight bitmap lease is never handed to another request and never recycled while in-flight.
 * - If a new sample starts while a prior request is still in-flight (e.g. after coroutine
 *   cancellation), a fresh bitmap is allocated and the superseded bitmap is recycled once its late
 *   callback finishes.
 * - `release()` recycles any idle pooled bitmap immediately and defers recycling in-flight leases
 *   until their callbacks (or synchronous submission failures) complete.
 */
internal class PixelCopyBitmapLeasePool<B : Any>(
    private val createBitmap: () -> B,
    private val isRecycled: (B) -> Boolean,
    private val recycleBitmap: (B) -> Unit,
    private val onAllDrainedAfterRelease: () -> Unit = {},
) {
    internal class Lease<B : Any> internal constructor(
        val bitmap: B,
        private val pool: PixelCopyBitmapLeasePool<B>,
    ) {
        private var finished = false

        internal fun markFinishedLocked(): Boolean {
            if (finished) return false
            finished = true
            return true
        }

        fun complete() {
            pool.completeLease(this)
        }
    }

    private val lock = Any()
    private var released = false
    private var idleBitmap: B? = null
    private val activeLeases = LinkedHashSet<Lease<B>>()

    fun acquire(): Lease<B>? = synchronized(lock) {
        if (released) return null
        val candidate = idleBitmap?.also { idleBitmap = null }?.takeUnless(isRecycled)
            ?: createBitmap()
        val lease = Lease(candidate, this)
        activeLeases.add(lease)
        lease
    }

    fun <R> withBitmapIfValid(lease: Lease<B>, block: (B) -> R): R? = synchronized(lock) {
        if (released || !activeLeases.contains(lease) || isRecycled(lease.bitmap)) {
            return null
        }
        block(lease.bitmap)
    }

    private fun completeLease(lease: Lease<B>) {
        var bitmapToRecycle: B? = null
        var notifyDrained = false
        synchronized(lock) {
            if (!lease.markFinishedLocked()) return
            activeLeases.remove(lease)
            val bmp = lease.bitmap
            if (!isRecycled(bmp)) {
                if (released || idleBitmap != null || activeLeases.isNotEmpty()) {
                    bitmapToRecycle = bmp
                } else {
                    idleBitmap = bmp
                }
            }
            if (released && activeLeases.isEmpty()) {
                notifyDrained = true
            }
        }
        bitmapToRecycle?.let { bmp ->
            if (!isRecycled(bmp)) {
                recycleBitmap(bmp)
            }
        }
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    fun release() {
        var bitmapToRecycle: B? = null
        var notifyDrained = false
        synchronized(lock) {
            if (released) return
            released = true
            bitmapToRecycle = idleBitmap
            idleBitmap = null
            if (activeLeases.isEmpty()) {
                notifyDrained = true
            }
        }
        bitmapToRecycle?.let { bmp ->
            if (!isRecycled(bmp)) {
                recycleBitmap(bmp)
            }
        }
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    internal fun activeLeaseCount(): Int = synchronized(lock) { activeLeases.size }

    internal fun hasIdleBitmap(): Boolean = synchronized(lock) { idleBitmap != null }
}

/**
 * Pre-allocated reusable `PixelCopy` bitmap & background `HandlerThread` so fallback sampling
 * never allocates per frame and never blocks the 120Hz UI thread.
 */
private class PixelCopyProbeResources(
    private val width: Int,
    private val height: Int,
) {
    private val threadLock = Any()
    private var released = false
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private val bitmapPool = PixelCopyBitmapLeasePool(
        createBitmap = { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) },
        isRecycled = { it.isRecycled },
        recycleBitmap = { it.recycle() },
        onAllDrainedAfterRelease = ::quitHandlerThreadSafely,
    )

    private fun ensureHandler(): Handler? = synchronized(threadLock) {
        if (released) return null
        handler ?: HandlerThread(
            "am-dock-luma",
            Process.THREAD_PRIORITY_BACKGROUND,
        ).let { ht ->
            ht.start()
            thread = ht
            Handler(ht.looper).also { handler = it }
        }
    }

    private fun quitHandlerThreadSafely() {
        synchronized(threadLock) {
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }

    suspend fun sampleWindowRect(
        window: Window,
        srcRect: AndroidRect,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? {
        val bgHandler = ensureHandler() ?: return null
        val lease = bitmapPool.acquire() ?: return null
        val copiedPixels = suspendCancellableCoroutine<IntArray?> { cont ->
            val started = runCatching {
                PixelCopy.request(
                    window,
                    srcRect,
                    lease.bitmap,
                    { resultCode ->
                        val pixels = try {
                            if (resultCode == PixelCopy.SUCCESS && cont.isActive) {
                                bitmapPool.withBitmapIfValid(lease) { bmp ->
                                    IntArray(width * height).also { buf ->
                                        bmp.getPixels(buf, 0, width, 0, 0, width, height)
                                    }
                                }
                            } else {
                                null
                            }
                        } finally {
                            lease.complete()
                        }
                        if (cont.isActive) {
                            cont.resume(pixels)
                        }
                    },
                    bgHandler,
                )
            }
            if (started.isFailure) {
                lease.complete()
                if (cont.isActive) {
                    cont.resume(null)
                }
            }
        }
        val pixels = copiedPixels ?: return null
        return withContext(Dispatchers.Default) {
            analyzeBackdropPixels(pixels, config)
        }
    }

    fun release() {
        synchronized(threadLock) {
            if (released) return
            released = true
        }
        bitmapPool.release()
    }
}

private tailrec fun Context.findHostWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext?.findHostWindow()
    else -> null
}

private const val LUMA_HISTOGRAM_BINS: Int = 32
private const val LAYER_PROBE_WIDTH: Int = 16
private const val LAYER_PROBE_HEIGHT: Int = 6
private const val PIXEL_COPY_PROBE_WIDTH: Int = 24
private const val PIXEL_COPY_PROBE_HEIGHT: Int = 6
private const val PIXEL_COPY_PROBE_BAND_DP: Float = 14f
private const val SHEET_SAMPLING_PAUSE_THRESHOLD: Float = 0.25f
private const val SHEET_SAMPLING_RESUME_THRESHOLD: Float = 0.02f
private const val MAX_LAYER_CAPTURE_ATTEMPTS: Int = 3
private const val SCROLL_SETTLE_GPU_DEBOUNCE_MS: Long = 320L
private const val MIN_SCROLL_GPU_READBACK_INTERVAL_MS: Long = 650L
