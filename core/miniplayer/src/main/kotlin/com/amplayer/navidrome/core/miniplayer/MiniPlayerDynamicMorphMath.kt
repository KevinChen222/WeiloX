package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics

/**
 * Single-frame 120Hz geometry and zero-gap alpha state for the double-layer nested dynamic
 * tall-card MiniPlayer <-> Now Playing morph.
 */
@Immutable
data class MiniPlayerDynamicMorphFrame(
    /** Inner rounded tall-card clip rect growing from resting `miniArtworkRect` -> `fullRect`. */
    val innerCardRect: Rect,
    /** Hardware corner radius (px) for [innerCardRect], settling smoothly to `0f` at `p == 1f`. */
    val cardCornerPx: Float,
    /** Uniform top-center content scale (`max(w/fullW, h/fullH)`) covering [innerCardRect]. */
    val contentScale: Float,
    /** Horizontal translation (px) aligning the top-center pivot to `innerCardRect.center.x`. */
    val contentTranslationX: Float,
    /** Vertical translation (px) aligning the top edge (`y = 0`) to `innerCardRect.top`. */
    val contentTranslationY: Float,
    /** Outer frosted glass capsule, shadow, and highlight multiplier (`1f -> 0f` on expand). */
    val outerVesselAlpha: Float,
    /** Brief `1:1` launch/landing thumbnail crossfade alpha painted over the opaque tall card. */
    val launchThumbCrossfadeAlpha: Float,
    /** Layer 2.5 tall-card opacity (`1f` through `p = 0.985f`, handing off `1f -> 0f` by `0.996f`). */
    val tallCardLayerAlpha: Float,
    /** Layer 3 settled backdrop opacity (`0f -> 1f` over `p in [0.94f, 0.985f]`). */
    val settledBackdropAlpha: Float,
    /** Whether [innerCardRect] + [cardCornerPx] hardware clip should be active on this frame. */
    val clipCard: Boolean,
    /** Dark melt gradient overlay opacity (clears early on collapse, blooms in smoothly on expand). */
    val meltTailAlpha: Float = 1f,
    /** Dedicated compact outer Liquid Glass vessel rect (never reuses static `550px` `containerRect`). */
    val outerVesselRect: Rect = innerCardRect,
    /** Pill corner radius (px) for [outerVesselRect]. */
    val outerVesselCornerPx: Float = cardCornerPx,
)

/**
 * Pure-Kotlin 120Hz single-source `sheetState.progress` (`p in 0f..1f`) math for iOS-style
 * double-layer nested dynamic tall-card MiniPlayer <-> Now Playing morphing.
 *
 * Invariants:
 * 1. **0px anchor parity**: At `p = 0f`, `innerCardRect == miniArtworkRect` and
 *    `cardCornerPx == 6.5dp`; at `p = 1f`, `innerCardRect == fullContainerRect`,
 *    `cardCornerPx == 0f`, `contentScale == 1f`, and `contentTranslation == (0, 0)`.
 * 2. **Strict envelope containment & bottom-dock avoidance**: Throughout collapse and during early
 *    expand (`p <= 0.16f` bottom hold + `p < 0.55f` envelope clamp), `innerCardRect ⊆ outerContainerRect`
 *    (covering both regular and `compactMode = true` docks) so the tall card never pokes through
 *    bottom dock icons.
 * 3. **Zero opacity vacuum & zero-displacement handoff**: Synchronized `(centerX, width)` and `top`
 *    curves converge cleanly into `fullContainerRect` by `p = 0.96f` (`< 2px` error at `p = 0.94f`).
 *    Layer 3's settled backdrop ramps `0f -> 1f` across `[0.94f, 0.985f]` while Layer 2.5 stays
 *    `1f` opaque, then Layer 2.5 hands off `1f -> 0f` across `[0.985f, 0.996f]`.
 */
@Immutable
object MiniPlayerDynamicMorphMath {
    const val EXPAND_CONVERGE_END_PROGRESS: Float = 0.96f
    const val INNER_CENTER_X_C1: Float = 0.56f
    const val INNER_CENTER_X_C2: Float = 1.0f
    const val INNER_WIDTH_C1: Float = 0.34f
    const val INNER_WIDTH_C2: Float = 1.0f
    const val INNER_TOP_C1: Float = 0.32f
    const val INNER_TOP_C2: Float = 1.0f
    const val EXPAND_BOTTOM_DELAY_START: Float = 0.16f
    const val EXPAND_BOTTOM_END: Float = 0.78f

    const val COLLAPSE_INNER_CONVERGE_END_U: Float = 0.92f
    const val COLLAPSE_INNER_CENTER_X_C1: Float = 0.30f
    const val COLLAPSE_INNER_CENTER_X_C2: Float = 1.0f
    const val COLLAPSE_INNER_WIDTH_C1: Float = 0.24f
    const val COLLAPSE_INNER_WIDTH_C2: Float = 1.0f
    const val COLLAPSE_INNER_BOTTOM_END_U: Float = 0.46f
    const val COLLAPSE_INNER_TOP_C1: Float = 0.745f
    const val COLLAPSE_INNER_TOP_C2: Float = 1.0f

    const val ENVELOPE_CLAMP_EXPAND_END_PROGRESS: Float = 0.55f
    const val ENVELOPE_CLAMP_EXPAND_RELEASE_END_PROGRESS: Float = 0.72f

    const val CORNER_FLUSH_START_PROGRESS: Float = 0.80f

    const val OUTER_VESSEL_EXPAND_START: Float = 0.04f
    const val OUTER_VESSEL_EXPAND_END: Float = 0.22f
    const val OUTER_VESSEL_COLLAPSE_HIGH: Float = MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_START_PROGRESS
    const val OUTER_VESSEL_COLLAPSE_LOW: Float = MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_END_PROGRESS
    const val VESSEL_COLLAPSE_PREMOUNT_PROGRESS: Float = MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_PREMOUNT_PROGRESS
    const val VESSEL_DRAG_LENS_MAX_PROGRESS: Float = 0.25f
    const val VESSEL_COLLAPSE_LENS_MAX_PROGRESS: Float = 0.24f
    const val VESSEL_LENS_MIN_ALPHA: Float = 0.02f

    const val LAUNCH_THUMB_EXPAND_END: Float = 0.20f
    const val LAUNCH_THUMB_COLLAPSE_HIGH: Float = 0.22f
    const val LAUNCH_THUMB_COLLAPSE_LOW: Float = 0.02f

    const val MELT_TAIL_EXPAND_START: Float = 0.16f
    const val MELT_TAIL_EXPAND_END: Float = 0.54f
    const val MELT_TAIL_COLLAPSE_HIGH: Float = 0.86f
    const val MELT_TAIL_COLLAPSE_LOW: Float = 0.42f

    const val SETTLED_BACKDROP_FADE_START: Float = 0.94f
    const val SETTLED_BACKDROP_FADE_END: Float = 0.985f
    const val TALL_CARD_HANDOFF_START: Float = 0.985f
    const val TALL_CARD_HANDOFF_END: Float = MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS

    fun computeFrame(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        miniArtworkRect: Rect,
        fullContainerRect: Rect,
        screenCornerRadiusPx: Float,
        densityPxPerDp: Float,
        isDragging: Boolean = false,
        expandedHandoffLatched: Boolean = false,
        outerContainerRect: Rect? = null,
        miniContainerRect: Rect? = null,
        miniCornerRadiusPx: Float = 0f,
        isRtl: Boolean = false,
    ): MiniPlayerDynamicMorphFrame {
        if (expandedHandoffLatched && !isDragging) {
            return MiniPlayerDynamicMorphFrame(
                innerCardRect = fullContainerRect, cardCornerPx = 0f, contentScale = 1f,
                contentTranslationX = 0f, contentTranslationY = 0f, outerVesselAlpha = 0f,
                launchThumbCrossfadeAlpha = 0f, tallCardLayerAlpha = 0f,
                settledBackdropAlpha = 1f, clipCard = false, meltTailAlpha = 1f,
                outerVesselRect = fullContainerRect, outerVesselCornerPx = 0f,
            )
        }

        val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
        val overshoot = AmJellyPhysics.decomposeOvershoot(rawProgress)
        val p = overshoot.clamped
        val upperBreach = overshoot.upperBreach
        val lowerBreach = overshoot.lowerBreach

        val coverDipYPx = if (direction == MiniPlayerMorphDirection.COLLAPSING && lowerBreach > 0f) {
            val rawBottomDipPx = lowerBreach * 84f * dp
            val maxBottomDipPx = MiniPlayerMorphEngine.MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP * dp
            val cushionScale = if (rawBottomDipPx > maxBottomDipPx && rawBottomDipPx > 0f) {
                maxBottomDipPx / rawBottomDipPx
            } else {
                1f
            }
            lowerBreach * 80f * dp * cushionScale
        } else {
            0f
        }

        val maxLeft = (fullContainerRect.right - 1f).coerceAtLeast(fullContainerRect.left)
        val rawLeft: Float
        val rawRight: Float
        val rawTop: Float
        val rawBottom: Float
        if (direction == MiniPlayerMorphDirection.EXPANDING) {
            val pn = (p / EXPAND_CONVERGE_END_PROGRESS).coerceIn(0f, 1f)
            val centerXT = AmJellyPhysics.cubicBezier1D(pn, INNER_CENTER_X_C1, INNER_CENTER_X_C2)
            val widthT = AmJellyPhysics.cubicBezier1D(pn, INNER_WIDTH_C1, INNER_WIDTH_C2)
            val topT = AmJellyPhysics.cubicBezier1D(pn, INNER_TOP_C1, INNER_TOP_C2)
            val bottomSpan = (EXPAND_BOTTOM_END - EXPAND_BOTTOM_DELAY_START).coerceAtLeast(1e-4f)
            val bottomT = AmJellyPhysics.smootherstep(
                ((p - EXPAND_BOTTOM_DELAY_START) / bottomSpan).coerceIn(0f, 1f),
            )

            val cx = lerp(miniArtworkRect.center.x, fullContainerRect.center.x, centerXT)
            val w = lerp(miniArtworkRect.width, fullContainerRect.width, widthT)
            rawLeft = (cx - w * 0.5f).coerceIn(fullContainerRect.left, maxLeft)
            rawRight = (cx + w * 0.5f)
                .coerceIn((rawLeft + 1f).coerceAtMost(fullContainerRect.right), fullContainerRect.right)
            rawTop = lerp(miniArtworkRect.top, fullContainerRect.top, topT)
            rawBottom = lerp(miniArtworkRect.bottom, fullContainerRect.bottom, bottomT)
        } else {
            val u = (1f - p).coerceIn(0f, 1f)
            val uc = (u / COLLAPSE_INNER_CONVERGE_END_U).coerceIn(0f, 1f)
            val centerXCollapseT = AmJellyPhysics.cubicBezier1D(
                uc, COLLAPSE_INNER_CENTER_X_C1, COLLAPSE_INNER_CENTER_X_C2,
            )
            val widthCollapseT = AmJellyPhysics.cubicBezier1D(
                uc, COLLAPSE_INNER_WIDTH_C1, COLLAPSE_INNER_WIDTH_C2,
            )
            val topCollapseT = AmJellyPhysics.cubicBezier1D(uc, COLLAPSE_INNER_TOP_C1, COLLAPSE_INNER_TOP_C2)
            val bottomCollapseT = AmJellyPhysics.smootherstep((u / COLLAPSE_INNER_BOTTOM_END_U).coerceIn(0f, 1f))

            val cx = lerp(fullContainerRect.center.x, miniArtworkRect.center.x, centerXCollapseT)
            val w = lerp(fullContainerRect.width, miniArtworkRect.width, widthCollapseT)
            rawLeft = (cx - w * 0.5f).coerceIn(fullContainerRect.left, maxLeft)
            rawRight = (cx + w * 0.5f)
                .coerceIn((rawLeft + 1f).coerceAtMost(fullContainerRect.right), fullContainerRect.right)
            rawTop = lerp(fullContainerRect.top, miniArtworkRect.top, topCollapseT) + coverDipYPx
            rawBottom = lerp(fullContainerRect.bottom, miniArtworkRect.bottom, bottomCollapseT) + coverDipYPx
        }
        val innerCardRect = clampInnerCardToEnvelope(
            rawLeft = rawLeft,
            rawTop = rawTop,
            rawRight = rawRight,
            rawBottom = rawBottom,
            progress = p,
            direction = direction,
            outerContainerRect = outerContainerRect,
        )

        val cardCornerPx = MiniPlayerDynamicVesselMath.computeSizeCoupledDynamicCardCornerPx(
            progress = p,
            innerCardRect = innerCardRect,
            miniArtworkRect = miniArtworkRect,
            fullContainerRect = fullContainerRect,
            screenCornerRadiusPx = screenCornerRadiusPx,
            densityPxPerDp = dp,
            upperBreach = upperBreach,
            isDragging = isDragging,
        )

        val resolvedMiniContainer = miniContainerRect ?: MiniPlayerDynamicVesselMath.inferFallbackMiniContainerRect(
            miniArtworkRect = miniArtworkRect,
            fullContainerRect = fullContainerRect,
            densityPxPerDp = dp,
        )
        val vesselGeometry = MiniPlayerDynamicVesselMath.computeDynamicOuterVesselGeometry(
            rawProgress = rawProgress,
            direction = direction,
            miniContainerRect = resolvedMiniContainer,
            miniArtworkRect = miniArtworkRect,
            innerCardRect = innerCardRect,
            miniCornerRadiusPx = miniCornerRadiusPx,
            coverDipYPx = coverDipYPx,
            isRtl = isRtl,
            fullContainerRect = fullContainerRect,
        )

        val fullW = if (fullContainerRect.width.isFinite()) fullContainerRect.width.coerceAtLeast(1f) else 1f
        val fullH = if (fullContainerRect.height.isFinite()) fullContainerRect.height.coerceAtLeast(1f) else 1f
        val contentScale = maxOf(innerCardRect.width / fullW, innerCardRect.height / fullH)
            .coerceIn(0.01f, 4f)
        val contentTranslationX = innerCardRect.center.x - fullContainerRect.center.x
        val contentTranslationY = innerCardRect.top - fullContainerRect.top

        val outerVesselAlpha = computeOuterVesselAlpha(progress = p, direction = direction)
        val launchThumbCrossfadeAlpha = computeLaunchThumbCrossfadeAlpha(progress = p, direction = direction)
        val tallCardLayerAlpha = computeTallCardLayerAlpha(progress = p)
        val settledBackdropAlpha = computeSettledBackdropAlpha(progress = p)
        val meltTailAlpha = computeMeltTailAlpha(progress = p, direction = direction)
        val clipCard = p < MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS || upperBreach > 0.0005f || lowerBreach > 0.0005f

        return MiniPlayerDynamicMorphFrame(
            innerCardRect = innerCardRect, cardCornerPx = cardCornerPx, contentScale = contentScale,
            contentTranslationX = contentTranslationX, contentTranslationY = contentTranslationY,
            outerVesselAlpha = outerVesselAlpha, launchThumbCrossfadeAlpha = launchThumbCrossfadeAlpha,
            tallCardLayerAlpha = tallCardLayerAlpha, settledBackdropAlpha = settledBackdropAlpha,
            clipCard = clipCard, meltTailAlpha = meltTailAlpha,
            outerVesselRect = vesselGeometry.rect, outerVesselCornerPx = vesselGeometry.cornerPx,
        )
    }

    /**
     * Outer frosted glass capsule opacity multiplier:
     * - Expand: recedes smoothly `1f -> 0f` over `p in [0.04f, 0.22f]`.
     * - Collapse: returns smoothly `0f -> 1f` over `p in [0.26f, 0.08f]` (zero mid-air slab).
     */
    fun computeOuterVesselAlpha(progress: Float, direction: MiniPlayerMorphDirection): Float {
        val p = sanitizeUnit(progress)
        return if (direction == MiniPlayerMorphDirection.EXPANDING) {
            val span = (OUTER_VESSEL_EXPAND_END - OUTER_VESSEL_EXPAND_START).coerceAtLeast(1e-4f)
            (1f - AmJellyPhysics.smoothstep(((p - OUTER_VESSEL_EXPAND_START) / span).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        } else {
            val span = (OUTER_VESSEL_COLLAPSE_HIGH - OUTER_VESSEL_COLLAPSE_LOW).coerceAtLeast(1e-4f)
            (1f - AmJellyPhysics.smoothstep(((p - OUTER_VESSEL_COLLAPSE_LOW) / span).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        }
    }

    /**
     * Brief `1:1` launch/landing thumbnail crossfade alpha painted over the opaque inner tall card:
     * - Expand: dissolves smoothly `1f -> 0f` over `p in [0.00f, 0.20f]`.
     * - Collapse: returns smoothly `0f -> 1f` over `p in [0.22f, 0.02f]`.
     */
    fun computeLaunchThumbCrossfadeAlpha(progress: Float, direction: MiniPlayerMorphDirection): Float {
        val p = sanitizeUnit(progress)
        return if (direction == MiniPlayerMorphDirection.EXPANDING) {
            (1f - AmJellyPhysics.smoothstep((p / LAUNCH_THUMB_EXPAND_END).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        } else {
            val span = (LAUNCH_THUMB_COLLAPSE_HIGH - LAUNCH_THUMB_COLLAPSE_LOW).coerceAtLeast(1e-4f)
            (1f - AmJellyPhysics.smoothstep(((p - LAUNCH_THUMB_COLLAPSE_LOW) / span).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        }
    }

    /**
     * Dark melt gradient overlay opacity inside Layer 2.5 so the compact `30dp` thumbnail never
     * shows a dark bottom block:
     * - Expand: blooms `0f -> 1f` over `p in [0.16f, 0.54f]` as the tall tail unfolds.
     * - Collapse: clears early `1f -> 0f` over `p in [0.86f, 0.42f]` before bottom retraction ends.
     */
    fun computeMeltTailAlpha(progress: Float, direction: MiniPlayerMorphDirection): Float {
        val p = sanitizeUnit(progress)
        return if (direction == MiniPlayerMorphDirection.EXPANDING) {
            val span = (MELT_TAIL_EXPAND_END - MELT_TAIL_EXPAND_START).coerceAtLeast(1e-4f)
            AmJellyPhysics.smoothstep(((p - MELT_TAIL_EXPAND_START) / span).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        } else {
            val span = (MELT_TAIL_COLLAPSE_HIGH - MELT_TAIL_COLLAPSE_LOW).coerceAtLeast(1e-4f)
            AmJellyPhysics.smoothstep(((p - MELT_TAIL_COLLAPSE_LOW) / span).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        }
    }

    /** Layer 3 settled `NowPlayingFullScreen` backdrop opacity (`0f -> 1f` over `p in [0.94f, 0.985f]`). */
    fun computeSettledBackdropAlpha(progress: Float): Float {
        val p = sanitizeUnit(progress)
        val span = (SETTLED_BACKDROP_FADE_END - SETTLED_BACKDROP_FADE_START).coerceAtLeast(1e-4f)
        return AmJellyPhysics.smoothstep(((p - SETTLED_BACKDROP_FADE_START) / span).coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }

    /**
     * Layer 2.5 tall-card opacity: stays `1f` opaque through `p = 0.985f` then hands off `1f -> 0f`
     * over `p in [0.985f, 0.996f]` onto the hot-swapped live `TextureView`.
     */
    fun computeTallCardLayerAlpha(progress: Float): Float {
        val p = sanitizeUnit(progress)
        val span = (TALL_CARD_HANDOFF_END - TALL_CARD_HANDOFF_START).coerceAtLeast(1e-4f)
        return (1f - AmJellyPhysics.smoothstep(((p - TALL_CARD_HANDOFF_START) / span).coerceIn(0f, 1f))).coerceIn(0f, 1f)
    }

    /**
     * Decides whether the morph vessel's `liquidMorphVesselBackdrop` should stay mounted:
     * - Suppresses backdrop blur when `reduceMotion && !isDragging`.
     * - Pre-mounts silently during dynamic collapse at `p <= 0.34f` (while `outerVesselAlpha == 0f`)
     *   so single-pass `0.5x` blur bakes ahead of capsule reveal (`p = 0.26f`).
     */
    fun shouldMountVesselBackdrop(
        progress: Float,
        direction: MiniPlayerMorphDirection,
        isVesselVisibleOwner: Boolean,
        isDynamicTallCardMode: Boolean,
        isDragging: Boolean,
        reduceMotion: Boolean,
    ): Boolean {
        if (reduceMotion && !isDragging) return false
        if (!isVesselVisibleOwner || !progress.isFinite()) return false
        if (progress >= MiniPlayerMorphEngine.VESSEL_BACKDROP_ENGAGE_PROGRESS) return false
        if (!isDynamicTallCardMode) return true
        if (direction == MiniPlayerMorphDirection.COLLAPSING && progress <= VESSEL_COLLAPSE_PREMOUNT_PROGRESS) {
            return true
        }
        return computeOuterVesselAlpha(progress, direction) > 0.002f
    }

    /** Live edge-refraction lens weight (`0f` uses pre-baked `0.5x` blur); active on drags (`p < 0.25f`) & collapse landings (`p < 0.24f`). */
    fun resolveMorphVesselLensWeight(
        progress: Float,
        opticalLensWeight: Float,
        vesselAlpha: Float,
        direction: MiniPlayerMorphDirection,
        isDynamicTallCardMode: Boolean,
        isDragging: Boolean,
        reduceMotion: Boolean = false,
    ): Float {
        if ((reduceMotion && !isDragging) || (!isDragging && direction != MiniPlayerMorphDirection.COLLAPSING)) return 0f
        if (!progress.isFinite() || !opticalLensWeight.isFinite() || !vesselAlpha.isFinite()) return 0f
        if (vesselAlpha <= VESSEL_LENS_MIN_ALPHA || opticalLensWeight <= 0.002f) return 0f
        val clampedP = progress.coerceIn(0f, 1f)
        val baseMax = if (isDragging) VESSEL_DRAG_LENS_MAX_PROGRESS else VESSEL_COLLAPSE_LENS_MAX_PROGRESS
        val maxProgress = if (isDynamicTallCardMode && direction == MiniPlayerMorphDirection.COLLAPSING) minOf(baseMax, OUTER_VESSEL_COLLAPSE_HIGH) else baseMax
        if (clampedP >= maxProgress) return 0f
        val window = 1f - AmJellyPhysics.smootherstep((clampedP / maxProgress).coerceIn(0f, 1f))
        return (opticalLensWeight.coerceIn(0f, 1f) * window).coerceIn(0f, 1f)
    }

    private fun clampInnerCardToEnvelope(
        rawLeft: Float,
        rawTop: Float,
        rawRight: Float,
        rawBottom: Float,
        progress: Float,
        direction: MiniPlayerMorphDirection,
        outerContainerRect: Rect?,
    ): Rect {
        val safeRight = rawRight.coerceAtLeast(rawLeft + 1f)
        val safeBottom = rawBottom.coerceAtLeast(rawTop + 1f)
        if (outerContainerRect == null) {
            return Rect(left = rawLeft, top = rawTop, right = safeRight, bottom = safeBottom)
        }
        val envLeft = outerContainerRect.left
        val envTop = outerContainerRect.top
        val envRight = outerContainerRect.right.coerceAtLeast(envLeft + 1f)
        val envBottom = outerContainerRect.bottom.coerceAtLeast(envTop + 1f)
        val clampedLeft = rawLeft.coerceIn(envLeft, (envRight - 1f).coerceAtLeast(envLeft))
        val clampedTop = rawTop.coerceIn(envTop, (envBottom - 1f).coerceAtLeast(envTop))
        val clampedRight = safeRight.coerceIn((clampedLeft + 1f).coerceAtMost(envRight), envRight)
        val clampedBottom = safeBottom.coerceIn((clampedTop + 1f).coerceAtMost(envBottom), envBottom)

        if (direction == MiniPlayerMorphDirection.COLLAPSING || progress < ENVELOPE_CLAMP_EXPAND_END_PROGRESS) {
            return Rect(left = clampedLeft, top = clampedTop, right = clampedRight, bottom = clampedBottom)
        }
        if (progress >= ENVELOPE_CLAMP_EXPAND_RELEASE_END_PROGRESS) {
            return Rect(left = rawLeft, top = rawTop, right = safeRight, bottom = safeBottom)
        }
        val releaseSpan = (ENVELOPE_CLAMP_EXPAND_RELEASE_END_PROGRESS - ENVELOPE_CLAMP_EXPAND_END_PROGRESS)
            .coerceAtLeast(1e-4f)
        val releaseT = AmJellyPhysics.smoothstep(
            ((progress - ENVELOPE_CLAMP_EXPAND_END_PROGRESS) / releaseSpan).coerceIn(0f, 1f),
        )
        val left = lerp(clampedLeft, rawLeft, releaseT)
        val top = lerp(clampedTop, rawTop, releaseT)
        val right = lerp(clampedRight, safeRight, releaseT).coerceAtLeast(left + 1f)
        val bottom = lerp(clampedBottom, safeBottom, releaseT).coerceAtLeast(top + 1f)
        return Rect(left = left, top = top, right = right, bottom = bottom)
    }

    private fun sanitizeUnit(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}

/**
 * Per-frame zero-allocation memo cache for [MiniPlayerDynamicMorphMath.computeFrame] shared across
 * Layer 1.5, Layer 2, Layer 2.5, Layer 3, and Layer 4 in [UnifiedMiniPlayerHost].
 */
internal class DynamicMorphFrameMemo {
    private var lastRawProgressBits: Int = 0
    private var lastDirection: MiniPlayerMorphDirection? = null
    private var lastIsDragging: Boolean = false
    private var lastLatched: Boolean = false
    private var lastMiniArtRect: Rect? = null
    private var lastFullRect: Rect? = null
    private var lastOuterContainerRect: Rect? = null
    private var lastMiniContainerRect: Rect? = null
    private var lastScreenCornerBits: Int = 0
    private var lastMiniCornerBits: Int = 0
    private var lastDensityBits: Int = 0
    private var lastIsRtl: Boolean = false
    private var lastFrame: MiniPlayerDynamicMorphFrame? = null

    fun getOrCompute(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean,
        latched: Boolean,
        miniArtRect: Rect,
        fullRect: Rect,
        screenCornerRadiusPx: Float,
        densityPxPerDp: Float,
        outerContainerRect: Rect? = null,
        miniContainerRect: Rect? = null,
        miniCornerRadiusPx: Float = 0f,
        isRtl: Boolean = false,
    ): MiniPlayerDynamicMorphFrame {
        val cached = lastFrame
        val progressBits = rawProgress.toRawBits()
        val cornerBits = screenCornerRadiusPx.toRawBits()
        val miniCornerBits = miniCornerRadiusPx.toRawBits()
        val densityBits = densityPxPerDp.toRawBits()
        if (
            cached != null &&
            progressBits == lastRawProgressBits &&
            direction == lastDirection &&
            isDragging == lastIsDragging &&
            latched == lastLatched &&
            miniArtRect == lastMiniArtRect &&
            fullRect == lastFullRect &&
            outerContainerRect == lastOuterContainerRect &&
            miniContainerRect == lastMiniContainerRect &&
            cornerBits == lastScreenCornerBits &&
            miniCornerBits == lastMiniCornerBits &&
            densityBits == lastDensityBits &&
            isRtl == lastIsRtl
        ) {
            return cached
        }
        val computed = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = rawProgress,
            direction = direction,
            miniArtworkRect = miniArtRect,
            fullContainerRect = fullRect,
            screenCornerRadiusPx = screenCornerRadiusPx,
            densityPxPerDp = densityPxPerDp,
            isDragging = isDragging,
            expandedHandoffLatched = latched,
            outerContainerRect = outerContainerRect,
            miniContainerRect = miniContainerRect,
            miniCornerRadiusPx = miniCornerRadiusPx,
            isRtl = isRtl,
        )
        lastRawProgressBits = progressBits
        lastDirection = direction
        lastIsDragging = isDragging
        lastLatched = latched
        lastMiniArtRect = miniArtRect
        lastFullRect = fullRect
        lastOuterContainerRect = outerContainerRect
        lastMiniContainerRect = miniContainerRect
        lastScreenCornerBits = cornerBits
        lastMiniCornerBits = miniCornerBits
        lastDensityBits = densityBits
        lastIsRtl = isRtl
        lastFrame = computed
        return computed
    }
}
