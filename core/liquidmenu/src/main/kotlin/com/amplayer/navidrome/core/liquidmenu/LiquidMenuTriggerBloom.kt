package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.tokens.effectiveLiquidStiffness
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidPressHighlightTuning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ReusableBloomClipPath: ThreadLocal<Path> = object : ThreadLocal<Path>() {
    override fun initialValue(): Path = Path()
}

/**
 * Tracks a Liquid Menu trigger button's tactile press glass bloom and lift state:
 * - [pressProgress]: smooth scale lift (`0f..1f`) on touch down.
 * - [glowProgress]: fast translucent radial glass diffusion (`~100ms` attack, `~400ms` decay).
 * - [dissipationProgress]: expands the bloom radius gently as it fades on release.
 * - [freezeForOpen]: freezes the lifted bloom briefly during the trigger-to-droplet handoff.
 */
@Stable
class LiquidMenuTriggerBloomState(
    private val scope: CoroutineScope,
    private val timeScaleProvider: () -> Float = { JellyTimeScale.DEFAULT_TIME_SCALE },
) {
    private val pressAnim = Animatable(0f)
    private val glowAnim = Animatable(0f)
    private val dissipationAnim = Animatable(0f)

    var touchLocalOffset: Offset by mutableStateOf(Offset.Unspecified)
        private set

    var isFrozenForOpen: Boolean by mutableStateOf(false)
        private set

    private var pressJob: Job? = null
    private var glowJob: Job? = null
    private var dissipationJob: Job? = null
    private var autoUnfreezeJob: Job? = null

    val pressProgress: Float
        get() = pressAnim.value.coerceIn(0f, 1.15f)

    val glowProgress: Float
        get() = glowAnim.value.coerceIn(0f, 1f)

    val dissipationProgress: Float
        get() = dissipationAnim.value.coerceIn(0f, 1f)

    /**
     * Transition-only boolean (`false <-> true` strictly at press start and full rebound settle)
     * so `LayoutModifierNode` placement mounts `placeWithLayer` on Frame 0 and drops back to
     * zero-layer `place(0, 0)` at rest with zero intermediate 120Hz placement invalidations.
     */
    internal val isPressActive: Boolean by derivedStateOf {
        pressAnim.isRunning || pressAnim.value > 0.0005f
    }

    fun onPressDown(localOffset: Offset) {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = false
        touchLocalOffset = localOffset

        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            pressAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.62f,
                    stiffness = effectiveLiquidStiffness(480f, scale),
                ),
            )
        }

        glowJob?.cancel()
        glowJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            glowAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_ATTACK_STIFFNESS, scale),
                ),
            )
        }

        dissipationJob?.cancel()
        if (dissipationAnim.isRunning || dissipationAnim.value != 0f) {
            dissipationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                dissipationAnim.snapTo(0f)
            }
        }
    }

    fun updateTouchOffset(localOffset: Offset) {
        if (localOffset.x.isFinite() && localOffset.y.isFinite()) {
            touchLocalOffset = localOffset
        }
    }

    /**
     * Freezes the lifted bloom peak at the moment the menu begins expanding so the glass droplet
     * launches directly from the pressed trigger. When [autoReleaseAfterMs] > 0, smoothly
     * dissipates once the droplet has emerged (used for quick tap opens) — or snaps immediately to
     * rest if [isHiddenProvider] reports the overlay is already hiding this trigger so invisible
     * triggers never animate or dirty ancestor `LiquidBackdrop` captures.
     */
    fun freezeForOpen(
        autoReleaseAfterMs: Long = 0L,
        isHiddenProvider: () -> Boolean = { false },
    ) {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = true

        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.85f,
                    stiffness = effectiveLiquidStiffness(900f, scale),
                ),
            )
        }
        glowJob?.cancel()
        glowJob = scope.launch {
            glowAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_ATTACK_STIFFNESS, scale),
                ),
            )
        }
        dissipationJob?.cancel()
        dissipationJob = scope.launch {
            dissipationAnim.snapTo(0f)
        }

        if (autoReleaseAfterMs > 0L) {
            val scaledDelay = JellyTimeScale.scaleDurationMs(
                baseDurationMs = autoReleaseAfterMs.toInt(),
                timeScale = scale,
                minMs = 40,
                maxMs = 1500,
            ).toLong()
            autoUnfreezeJob = scope.launch {
                delay(scaledDelay)
                if (isHiddenProvider()) {
                    snapReset()
                } else {
                    releaseFreeze()
                }
            }
        }
    }

    /**
     * Immediately stops all running bloom springs and snaps back to rest (`0f`).
     * Used when the overlay already hides this trigger (`alpha = 0f`) so hidden triggers never
     * run 400ms release springs or dirty ancestor `LiquidBackdrop` captures during menu expansion.
     */
    fun snapReset() {
        autoUnfreezeJob?.cancel()
        pressJob?.cancel()
        glowJob?.cancel()
        dissipationJob?.cancel()
        isFrozenForOpen = false
        if (pressAnim.isRunning || pressAnim.value != 0f) {
            pressJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { pressAnim.snapTo(0f) }
        }
        if (glowAnim.isRunning || glowAnim.value != 0f) {
            glowJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { glowAnim.snapTo(0f) }
        }
        if (dissipationAnim.isRunning || dissipationAnim.value != 0f) {
            dissipationJob = scope.launch(start = CoroutineStart.UNDISPATCHED) { dissipationAnim.snapTo(0f) }
        }
    }

    internal fun cancelJobsOnDetach() {
        autoUnfreezeJob?.cancel()
        autoUnfreezeJob = null
        pressJob?.cancel()
        pressJob = null
        glowJob?.cancel()
        glowJob = null
        dissipationJob?.cancel()
        dissipationJob = null
        isFrozenForOpen = false
    }

    /**
     * Releases a previously frozen bloom, gently expanding and fading out.
     */
    fun releaseFreeze() {
        autoUnfreezeJob?.cancel()
        if (!isFrozenForOpen && pressAnim.value <= 0.001f && glowAnim.value <= 0.001f) return
        isFrozenForOpen = false
        animateRelease()
    }

    fun onPressCancel() {
        autoUnfreezeJob?.cancel()
        isFrozenForOpen = false
        animateRelease()
    }

    private fun animateRelease() {
        val scale = timeScaleProvider()
        pressJob?.cancel()
        pressJob = scope.launch {
            pressAnim.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.56f,
                    stiffness = effectiveLiquidStiffness(280f, scale),
                ),
            )
        }

        glowJob?.cancel()
        glowJob = scope.launch {
            glowAnim.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_RELEASE_STIFFNESS, scale),
                ),
            )
        }

        dissipationJob?.cancel()
        dissipationJob = scope.launch {
            dissipationAnim.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 1f,
                    stiffness = effectiveLiquidStiffness(GLOW_RELEASE_STIFFNESS, scale),
                ),
            )
        }
    }

    companion object {
        /** Critical spring `response = 0.10s` (`(2*pi/0.10)^2`). */
        private const val GLOW_ATTACK_STIFFNESS: Float = 3947.84f

        /** Critical spring `response = 0.40s` (`(2*pi/0.40)^2`). */
        private const val GLOW_RELEASE_STIFFNESS: Float = 246.74f
    }
}

@Composable
fun rememberLiquidMenuTriggerBloomState(): LiquidMenuTriggerBloomState {
    val scope = rememberCoroutineScope()
    val timeScale by rememberUpdatedState(LocalJellyTimeScale.current)
    return remember(scope) {
        LiquidMenuTriggerBloomState(
            scope = scope,
            timeScaleProvider = { timeScale },
        )
    }
}

/**
 * Resolved scale & alpha visuals for a [Modifier.liquidMenuTrigger] frame.
 */
@Immutable
internal data class LiquidMenuTriggerPressVisuals(
    val scale: Float,
    val alpha: Float,
)

/**
 * Pure, unit-testable press visual math supporting both lifted glass-button triggers
 * (`bloomLiftScale > 1f`, `pressedAlpha = 1f`) and borderless text-only triggers
 * (`drawBuiltInBloom = false`, subtle press-down scale `< 1f` and soft opacity dim).
 */
internal object LiquidMenuTriggerPressVisualsMath {
    const val MIN_PRESSED_SCALE: Float = 0.85f
    const val MAX_PRESSED_SCALE: Float = 1.35f
    const val MIN_PRESSED_ALPHA: Float = 0.20f

    fun resolve(
        pressProgress: Float,
        bloomLiftScale: Float,
        pressedAlpha: Float,
        hiddenByOverlay: Boolean,
    ): LiquidMenuTriggerPressVisuals {
        if (hiddenByOverlay) {
            return LiquidMenuTriggerPressVisuals(scale = 1f, alpha = 0f)
        }
        val safeProgress = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1.15f) else 0f
        val safeScale = if (bloomLiftScale.isFinite()) {
            bloomLiftScale.coerceIn(MIN_PRESSED_SCALE, MAX_PRESSED_SCALE)
        } else {
            1f
        }
        val safeAlpha = if (pressedAlpha.isFinite()) {
            pressedAlpha.coerceIn(MIN_PRESSED_ALPHA, 1f)
        } else {
            1f
        }
        val unitProgress = safeProgress.coerceIn(0f, 1f)
        val scaleProgress = if (safeScale < 1f) unitProgress else safeProgress
        return LiquidMenuTriggerPressVisuals(
            scale = lerp(1f, safeScale, scaleProgress),
            alpha = lerp(1f, safeAlpha, unitProgress).coerceIn(0f, 1f),
        )
    }
}

internal class TriggerBloomOutlineCache {
    private var lastShape: Shape? = null
    private var lastSize: Size = Size.Unspecified
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastDensity: Float = Float.NaN
    private var lastFontScale: Float = Float.NaN
    private var cachedOutline: Outline? = null

    private var lastHaloAlphaBits: Int = 0
    private var lastHaloCenterXBits: Int = 0
    private var lastHaloCenterYBits: Int = 0
    private var lastHaloRadiusBits: Int = 0
    private var cachedHaloBrush: Brush? = null

    private var lastCoreAlphaBits: Int = 0
    private var lastCoreCenterXBits: Int = 0
    private var lastCoreCenterYBits: Int = 0
    private var lastCoreRadiusBits: Int = 0
    private var cachedCoreBrush: Brush? = null

    fun outlineFor(
        shape: Shape,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val prev = cachedOutline
        if (
            prev != null &&
            shape == lastShape &&
            size == lastSize &&
            layoutDirection == lastLayoutDirection &&
            density.density == lastDensity &&
            density.fontScale == lastFontScale
        ) {
            return prev
        }
        return shape.createOutline(size, layoutDirection, density).also {
            lastShape = shape
            lastSize = size
            layoutDirection.also { lastLayoutDirection = it }
            lastDensity = density.density
            lastFontScale = density.fontScale
            cachedOutline = it
        }
    }

    fun haloBrushFor(outerHaloAlpha: Float, center: Offset, radius: Float): Brush {
        val aBits = outerHaloAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedHaloBrush
        if (
            prev != null &&
            aBits == lastHaloAlphaBits &&
            cxBits == lastHaloCenterXBits &&
            cyBits == lastHaloCenterYBits &&
            rBits == lastHaloRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to Color.White.copy(alpha = outerHaloAlpha),
            0.60f to Color.White.copy(alpha = outerHaloAlpha * 0.35f),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lastHaloAlphaBits = aBits
            lastHaloCenterXBits = cxBits
            lastHaloCenterYBits = cyBits
            lastHaloRadiusBits = rBits
            cachedHaloBrush = it
        }
    }

    fun coreBrushFor(coreAlpha: Float, center: Offset, radius: Float): Brush {
        val aBits = coreAlpha.toRawBits()
        val cxBits = center.x.toRawBits()
        val cyBits = center.y.toRawBits()
        val rBits = radius.toRawBits()
        val prev = cachedCoreBrush
        if (
            prev != null &&
            aBits == lastCoreAlphaBits &&
            cxBits == lastCoreCenterXBits &&
            cyBits == lastCoreCenterYBits &&
            rBits == lastCoreRadiusBits
        ) {
            return prev
        }
        return Brush.radialGradient(
            0.0f to Color.White.copy(alpha = coreAlpha),
            0.48f to Color(0xFFEAF3FF).copy(alpha = coreAlpha * 0.42f),
            1.0f to Color.Transparent,
            center = center,
            radius = radius,
        ).also {
            lastCoreAlphaBits = aBits
            lastCoreCenterXBits = cxBits
            lastCoreCenterYBits = cyBits
            lastCoreRadiusBits = rBits
            cachedCoreBrush = it
        }
    }
}

/**
 * Calibrated translucent trigger glass bloom routed through [LiquidPressHighlightTuning.scaledAlpha].
 * Uses normal [BlendMode.SrcOver] and soft [BlendMode.Screen] passes (never stacked `BlendMode.Plus`)
 * with tight halo bounds so the `...` glyph stays 100% crisp and never collides with adjacent labels.
 */
internal fun DrawScope.drawTriggerGlassBloom(
    shape: Shape,
    glowProgress: Float,
    dissipationProgress: Float,
    touchOffset: Offset,
    isDarkSurface: Boolean,
    tuning: LiquidPressHighlightTuning,
    outlineCache: TriggerBloomOutlineCache? = null,
) {
    if (size.width <= 1f || size.height <= 1f) return
    val clampedGlow = glowProgress.coerceIn(0f, 1f)
    if (clampedGlow <= 0.004f) return

    val center = if (touchOffset != Offset.Unspecified &&
        touchOffset.x.isFinite() &&
        touchOffset.y.isFinite()
    ) {
        Offset(
            x = touchOffset.x.coerceIn(0f, size.width),
            y = touchOffset.y.coerceIn(0f, size.height),
        )
    } else {
        Offset(size.width * 0.5f, size.height * 0.5f)
    }

    val dissipation = dissipationProgress.coerceIn(0f, 1f)
    // Keep outer halo tight so track-row "..." never collides with adjacent duration text.
    val haloRadius = minOf(size.minDimension * 0.60f, 34.dp.toPx()).coerceAtLeast(16.dp.toPx()) *
        (1f + 0.55f * dissipation)
    val coreRadius = minOf(size.minDimension * 0.72f, 52.dp.toPx()).coerceAtLeast(18.dp.toPx()) *
        (1f + 1.50f * dissipation)

    val outerHaloAlpha = tuning.scaledAlpha(
        (if (isDarkSurface) BLOOM_HALO_DARK_ALPHA else BLOOM_HALO_LIGHT_ALPHA) * clampedGlow,
    )
    if (outerHaloAlpha > 0.002f) {
        val haloBrush = outlineCache?.haloBrushFor(outerHaloAlpha, center, haloRadius)
            ?: Brush.radialGradient(
                0.0f to Color.White.copy(alpha = outerHaloAlpha),
                0.60f to Color.White.copy(alpha = outerHaloAlpha * 0.35f),
                1.0f to Color.Transparent,
                center = center,
                radius = haloRadius,
            )
        drawCircle(
            brush = haloBrush,
            radius = haloRadius,
            center = center,
            blendMode = BlendMode.SrcOver,
        )
    }

    val outline = outlineCache?.outlineFor(shape, size, layoutDirection, this)
        ?: shape.createOutline(size, layoutDirection, this)
    fun DrawScope.drawClippedBloom() {
        // 1. Subtle translucent surface lift
        val liftAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_LIFT_DARK_ALPHA else BLOOM_LIFT_LIGHT_ALPHA) * clampedGlow,
        )
        if (liftAlpha > 0.002f) {
            drawRect(
                color = Color.White.copy(alpha = liftAlpha),
                blendMode = BlendMode.SrcOver,
            )
        }

        // 2. Soft touch-centered radial glass diffusion (Screen prevents whiteout over glyphs)
        val coreAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_CORE_DARK_ALPHA else BLOOM_CORE_LIGHT_ALPHA) * clampedGlow,
        )
        if (coreAlpha > 0.002f) {
            val coreBrush = outlineCache?.coreBrushFor(coreAlpha, center, coreRadius)
                ?: Brush.radialGradient(
                    0.0f to Color.White.copy(alpha = coreAlpha),
                    0.48f to Color(0xFFEAF3FF).copy(alpha = coreAlpha * 0.42f),
                    1.0f to Color.Transparent,
                    center = center,
                    radius = coreRadius,
                )
            drawCircle(
                brush = coreBrush,
                radius = coreRadius,
                center = center,
                blendMode = BlendMode.Screen,
            )
        }

        // 3. Refined specular perimeter rim glint
        val rimAlpha = tuning.scaledAlpha(
            (if (isDarkSurface) BLOOM_RIM_DARK_ALPHA else BLOOM_RIM_LIGHT_ALPHA) * clampedGlow,
        )
        if (rimAlpha > 0.002f) {
            drawOutline(
                outline = outline,
                color = Color.White.copy(alpha = rimAlpha),
                style = Stroke(width = 0.9.dp.toPx()),
                blendMode = BlendMode.Screen,
            )
        }
    }

    when (outline) {
        is Outline.Rectangle -> {
            clipRect(
                left = outline.rect.left,
                top = outline.rect.top,
                right = outline.rect.right,
                bottom = outline.rect.bottom,
            ) {
                drawClippedBloom()
            }
        }

        else -> {
            val path = (ReusableBloomClipPath.get() ?: Path()).apply {
                rewind()
                addOutline(outline)
            }
            clipPath(path) {
                drawClippedBloom()
            }
        }
    }
}

internal const val BLOOM_HALO_DARK_ALPHA: Float = 0.05f
internal const val BLOOM_HALO_LIGHT_ALPHA: Float = 0.04f
internal const val BLOOM_LIFT_DARK_ALPHA: Float = 0.06f
internal const val BLOOM_LIFT_LIGHT_ALPHA: Float = 0.05f
internal const val BLOOM_CORE_DARK_ALPHA: Float = 0.20f
internal const val BLOOM_CORE_LIGHT_ALPHA: Float = 0.16f
internal const val BLOOM_RIM_DARK_ALPHA: Float = 0.24f
internal const val BLOOM_RIM_LIGHT_ALPHA: Float = 0.24f
