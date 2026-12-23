package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.Build
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticsBridge
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    private var targetCoordinates: LayoutCoordinates? = null
    private var outerExclusionCoordinates: LayoutCoordinates? = null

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

    internal fun attachTargetCoordinates(coords: LayoutCoordinates) {
        if (!coords.isAttached) return
        targetCoordinates = coords
        val sz = coords.size
        if (!hasValidBounds && sz.width >= 8 && sz.height >= 8) {
            hasValidBounds = true
        }
    }

    internal fun detachTargetCoordinates(coords: LayoutCoordinates?) {
        if (coords == null || targetCoordinates === coords) {
            targetCoordinates = null
        }
    }

    internal fun attachOuterExclusionCoordinates(coords: LayoutCoordinates) {
        if (coords.isAttached) {
            outerExclusionCoordinates = coords
        }
    }

    internal fun detachOuterExclusionCoordinates(coords: LayoutCoordinates?) {
        if (coords == null || outerExclusionCoordinates === coords) {
            outerExclusionCoordinates = null
        }
    }

    internal fun resolveRootRect(): Rect {
        val coords = targetCoordinates?.takeIf { it.isAttached } ?: return rootRect
        return coords.boundsInRoot().also { rootRect = it }
    }

    internal fun resolveWindowRect(): Rect {
        val coords = targetCoordinates?.takeIf { it.isAttached } ?: return windowRect
        return coords.boundsInWindow().also { windowRect = it }
    }

    internal fun resolveOuterWindowTopPx(): Float {
        val coords = outerExclusionCoordinates?.takeIf { it.isAttached } ?: return outerWindowTopPx
        val top = coords.boundsInWindow().top
        if (top.isFinite()) {
            outerWindowTopPx = top
        }
        return outerWindowTopPx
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
 * Records the [LayoutCoordinates] of a floating dock container passively via `onPlaced` so
 * behind-dock luminance sampling resolves `boundsInRoot` / `boundsInWindow` lazily on settled
 * captures with zero per-frame `onGloballyPositioned` ancestor walks during 120Hz scrolling.
 */
fun Modifier.dockBackdropProbeTarget(bounds: DockBackdropProbeBounds): Modifier =
    this then DockBackdropProbeTargetElement(bounds = bounds, isOuterExclusion = false)

/**
 * Records the outer top edge [LayoutCoordinates] of a multi-row dock wrapper (e.g. stacked
 * MiniPlayer + TabBar) so the `PixelCopy` fallback probes unobstructed content above the entire
 * dock chrome lazily on settled captures.
 */
fun Modifier.dockBackdropOuterExclusionBounds(bounds: DockBackdropProbeBounds): Modifier =
    this then DockBackdropProbeTargetElement(bounds = bounds, isOuterExclusion = true)

private data class DockBackdropProbeTargetElement(
    val bounds: DockBackdropProbeBounds,
    val isOuterExclusion: Boolean,
) : ModifierNodeElement<DockBackdropProbeTargetNode>() {
    override fun create(): DockBackdropProbeTargetNode = DockBackdropProbeTargetNode(
        bounds = bounds,
        isOuterExclusion = isOuterExclusion,
    )

    override fun update(node: DockBackdropProbeTargetNode) {
        node.update(bounds = bounds, isOuterExclusion = isOuterExclusion)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (isOuterExclusion) "dockBackdropOuterExclusionBounds" else "dockBackdropProbeTarget"
    }
}

private class DockBackdropProbeTargetNode(
    private var bounds: DockBackdropProbeBounds,
    private var isOuterExclusion: Boolean,
) : Modifier.Node(),
    LayoutAwareModifierNode {
    private var placedCoords: LayoutCoordinates? = null

    fun update(bounds: DockBackdropProbeBounds, isOuterExclusion: Boolean) {
        if (this.bounds !== bounds || this.isOuterExclusion != isOuterExclusion) {
            clearCurrent()
            this.bounds = bounds
            this.isOuterExclusion = isOuterExclusion
            placedCoords?.takeIf { it.isAttached }?.let { onPlaced(it) }
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) return
        placedCoords = coordinates
        if (isOuterExclusion) {
            bounds.attachOuterExclusionCoordinates(coordinates)
        } else {
            bounds.attachTargetCoordinates(coordinates)
        }
    }

    override fun onDetach() {
        clearCurrent()
        placedCoords = null
    }

    private fun clearCurrent() {
        if (isOuterExclusion) {
            bounds.detachOuterExclusionCoordinates(placedCoords)
        } else {
            bounds.detachTargetCoordinates(placedCoords)
        }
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
 *    feedback loop) into a tiny `24×8` offscreen probe weighted over [sampleRegions].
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
    sampleRegions: List<BackdropSampleRegion> = emptyList(),
    surfaceVeil: BackdropSurfaceVeil = BackdropSurfaceVeil.None,
    transitionPreview: BackdropTransitionPreviewState? = null,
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
    val currentSampleRegions by rememberUpdatedState(sampleRegions)
    val currentSurfaceVeil by rememberUpdatedState(surfaceVeil)
    val lastGpuSampleUptimeMs = remember { LongArray(1) { 0L } }
    val wasScrollingOrTransitioning = remember { BooleanArray(1) { isScrolling } }
    val lastMotionEndUptimeMs = remember { LongArray(1) { 0L } }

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
    val previewSession = remember { BackdropTransitionPreviewSession() }

    var currentTone by remember { mutableStateOf(initialTone) }
    var targetBrightness by remember { mutableFloatStateOf(initialBrightness) }
    var targetRichness by remember { mutableFloatStateOf(if (dynamicPalette != null) 0.75f else 0f) }
    val lastTriggerReasonRef = remember { arrayOf<BackdropSampleTriggerReason?>(null) }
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
            previewSession.reset()
            tracker.reset(baselineTone, baselineBrightness)
            currentTone = tracker.tone
            targetBrightness = tracker.smoothedBrightness
            darknessAnim.snapTo(baselineDarkness)
            brightnessAnim.snapTo(baselineBrightness)
        }
    }

    // Consume zero-GPU-readback transition preview & parent-snapshot commands in FIFO order.
    val previewCommandVersion = transitionPreview?.commandVersion ?: 0
    LaunchedEffect(transitionPreview, previewCommandVersion, overrideDarkness, config) {
        val commands = transitionPreview?.drainCommands() ?: return@LaunchedEffect
        if (overrideDarkness != null || commands.isEmpty()) return@LaunchedEffect
        for (command in commands) {
            when (command) {
                BackdropTransitionPreviewState.Command.SnapshotParent -> {
                    previewSession.snapshotParent()
                }
                is BackdropTransitionPreviewState.Command.PreviewSolidColor -> {
                    val sample = previewSession.previewSolidColor(
                        color = command.color,
                        surfaceVeil = currentSurfaceVeil,
                        config = config,
                    )
                    if (sample != null) {
                        lastTriggerReasonRef[0] = null
                        val nextTone = tracker.updateSettled(sample)
                        currentTone = nextTone
                        targetBrightness = tracker.smoothedBrightness
                        targetRichness = sample.contentRichness
                    }
                }
                BackdropTransitionPreviewState.Command.RestoreParent -> {
                    val parentSample = previewSession.restoreParent()
                    if (parentSample != null) {
                        lastTriggerReasonRef[0] = null
                        val nextTone = tracker.updateSettled(parentSample)
                        currentTone = nextTone
                        targetBrightness = tracker.smoothedBrightness
                        targetRichness = parentSample.contentRichness
                    }
                }
                BackdropTransitionPreviewState.Command.ClearParentSnapshot -> {
                    previewSession.clearParentSnapshot()
                }
            }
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
        val nowUptimeMs = SystemClock.uptimeMillis()
        if (isScrolling) {
            wasScrollingOrTransitioning[0] = true
        } else if (wasScrollingOrTransitioning[0]) {
            wasScrollingOrTransitioning[0] = false
            lastMotionEndUptimeMs[0] = nowUptimeMs
        }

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

        // Aggressive settle debounce & cooldown on scroll-settle and post-transition landings so
        // rapid scroll reversals and route/zoom close tails NEVER trigger synchronous GPU readbacks
        // while final frames or dock bakes are still draining.
        val effectiveDelayMs = resolveEffectiveGpuSampleDelayMs(
            reason = schedule.reason,
            baseSettleDelayMs = schedule.settleDelayMs,
            nowUptimeMs = nowUptimeMs,
            lastMotionEndUptimeMs = lastMotionEndUptimeMs[0],
        )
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
            sampleRegions = currentSampleRegions,
            surfaceVeil = currentSurfaceVeil,
            config = config,
            isScrollingProvider = { currentIsScrolling },
        )
        if (currentIsScrolling) return@LaunchedEffect
        lastGpuSampleUptimeMs[0] = SystemClock.uptimeMillis()
        samplingGate.onSampleCompleted()
        lastTriggerReasonRef[0] = schedule.reason

        if (sample != null) {
            previewSession.onRealSample(sample, schedule.reason)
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
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordLuminanceSample(currentBackdrop?.let { LiquidGlassDiagnosticsBridge.backdropIdFor(it.recordingToken) } ?: "dock", schedule.reason?.name?.lowercase(), currentTone.name.lowercase())
    }

    val targetDarkness = when {
        overrideDarkness != null -> overrideDarkness.coerceIn(0f, 1f)
        currentTone == AdaptiveBackdropTone.DARK_BACKDROP -> 1f
        else -> 0f
    }

    // Drive darkness polarity independently from minor brightness/richness updates so a confirming
    // settled GPU readback never interrupts or restarts an already-converging 760ms crossfade.
    LaunchedEffect(
        targetDarkness,
        overrideDarkness,
        config.transitionDurationMs,
        config.discreteTransitionDurationMs,
    ) {
        if (overrideDarkness != null) {
            darknessAnim.snapTo(overrideDarkness.coerceIn(0f, 1f))
            return@LaunchedEffect
        }
        val effectiveDurationMs = resolveBackdropTransitionDurationMs(
            reason = lastTriggerReasonRef[0],
            config = config,
        )
        darknessAnim.animateTo(
            targetValue = targetDarkness,
            animationSpec = tween(
                durationMillis = effectiveDurationMs,
                easing = AdaptiveBackdropTransitionEasing,
            ),
        )
    }

    LaunchedEffect(
        targetBrightness,
        targetRichness,
        overrideDarkness,
        config.transitionDurationMs,
        config.discreteTransitionDurationMs,
    ) {
        if (overrideDarkness != null) {
            val clampedOverride = overrideDarkness.coerceIn(0f, 1f)
            brightnessAnim.snapTo(1f - clampedOverride)
            richnessAnim.snapTo(clampedOverride)
            return@LaunchedEffect
        }
        val effectiveDurationMs = resolveBackdropTransitionDurationMs(
            reason = lastTriggerReasonRef[0],
            config = config,
        )
        val animSpec = tween<Float>(
            durationMillis = effectiveDurationMs,
            easing = AdaptiveBackdropTransitionEasing,
        )
        coroutineScope {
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
    sampleRegions: List<BackdropSampleRegion>,
    surfaceVeil: BackdropSurfaceVeil,
    config: BackdropLuminanceConfig,
    isScrollingProvider: () -> Boolean = { false },
): BackdropLuminanceSample? {
    // 1. Primary path (API 33+): bounded retry (max 3 frames) in case layer is mid-recording or first-paint
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && activeBackdrop != null) {
        repeat(MAX_LAYER_CAPTURE_ATTEMPTS) { attempt ->
            withFrameNanos { }
            if (isScrollingProvider()) return null
            val rootRect = probeBounds.resolveRootRect()
            if (
                rootRect.width >= 8f &&
                rootRect.height >= 8f &&
                !activeBackdrop.raw.graphicsLayer.isReleased &&
                !LiquidBackdropRecordingGuard.isRecording()
            ) {
                val layerSize = activeBackdrop.raw.graphicsLayer.size
                if (layerSize.width > 0 && layerSize.height > 0) {
                    val sample = try {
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
                        if (isScrollingProvider()) {
                            null
                        } else {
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
                                        readable.getPixels(layerProbeBuffer, 0, LAYER_PROBE_WIDTH, 0, 0, LAYER_PROBE_WIDTH, LAYER_PROBE_HEIGHT)
                                        analyzeBackdropPixels(
                                            argbPixels = layerProbeBuffer,
                                            width = LAYER_PROBE_WIDTH,
                                            height = LAYER_PROBE_HEIGHT,
                                            sampleRegions = sampleRegions,
                                            surfaceVeil = surfaceVeil,
                                            config = config,
                                        )
                                    } else {
                                        null
                                    }
                                } finally {
                                    readable.recycle()
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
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
        windowRect = probeBounds.resolveWindowRect(),
        outerWindowTopPx = probeBounds.resolveOuterWindowTopPx(),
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
            val horizontalRegions = if (sampleRegions.isEmpty()) {
                emptyList()
            } else {
                sampleRegions.map { r ->
                    BackdropSampleRegion(left = r.left, top = 0f, right = r.right, bottom = 1f, weight = r.weight)
                }
            }
            return pixelCopyResources.sampleWindowRect(
                window = window,
                srcRect = srcRect,
                sampleRegions = horizontalRegions,
                surfaceVeil = surfaceVeil,
                config = config,
            )
        }
    }
    return null
}

/**
 * Resolves the effective debounce window (ms) before issuing a hardware `probeLayer.toImageBitmap()`
 * readback.
 *
 * - [BackdropSampleTriggerReason.SCROLL_SETTLE]: enforces [SCROLL_SETTLE_GPU_DEBOUNCE_MS] so rapid
 *   scroll reversals never trigger repeated readbacks.
 * - [BackdropSampleTriggerReason.DISCRETE_CHANGE]: when following a scroll or navigation/zoom
 *   transition (`isScrolling` transitioning `true -> false`), waits for the remainder of
 *   [POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS] so GPU readbacks run strictly after landing
 *   frames and dock bakes drain; idle discrete triggers keep [baseSettleDelayMs] unchanged.
 * - [BackdropSampleTriggerReason.SHEET_CLOSED]: waits at least
 *   [POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS] after the player sheet lands closed.
 */
internal fun resolveEffectiveGpuSampleDelayMs(
    reason: BackdropSampleTriggerReason?,
    baseSettleDelayMs: Long,
    nowUptimeMs: Long,
    lastMotionEndUptimeMs: Long,
): Long {
    val safeBase = baseSettleDelayMs.coerceAtLeast(0L)
    return when (reason) {
        BackdropSampleTriggerReason.SCROLL_SETTLE ->
            max(safeBase, SCROLL_SETTLE_GPU_DEBOUNCE_MS)
        BackdropSampleTriggerReason.SHEET_CLOSED ->
            max(safeBase, POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS)
        BackdropSampleTriggerReason.DISCRETE_CHANGE -> {
            val elapsedSinceMotionEndMs = nowUptimeMs - lastMotionEndUptimeMs
            val remainingPostMotionSettleMs = if (lastMotionEndUptimeMs > 0L && elapsedSinceMotionEndMs >= 0L) {
                (POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS - elapsedSinceMotionEndMs).coerceAtLeast(0L)
            } else {
                0L
            }
            max(safeBase, remainingPostMotionSettleMs)
        }
        else -> safeBase
    }
}

private const val LAYER_PROBE_WIDTH: Int = 24
private const val LAYER_PROBE_HEIGHT: Int = 8
private const val PIXEL_COPY_PROBE_WIDTH: Int = 24
private const val PIXEL_COPY_PROBE_HEIGHT: Int = 6
private const val PIXEL_COPY_PROBE_BAND_DP: Float = 14f
internal const val SHEET_SAMPLING_PAUSE_THRESHOLD: Float = 0.25f
internal const val SHEET_SAMPLING_RESUME_THRESHOLD: Float = 0.02f
private const val MAX_LAYER_CAPTURE_ATTEMPTS: Int = 3
internal const val SCROLL_SETTLE_GPU_DEBOUNCE_MS: Long = 320L
internal const val POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS: Long = 220L
private const val MIN_SCROLL_GPU_READBACK_INTERVAL_MS: Long = 650L
