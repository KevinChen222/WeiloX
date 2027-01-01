package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics

/**
 * Pure GPU transform positioning a fixed full-width × stage-height dynamic artwork canvas inside
 * [MiniPlayerMorphFrame.artworkRect] with strictly uniform scaling (`scaleX == scaleY`) and a
 * portrait-safe vertical anchor (`pivotY`: `0.38f` at `p = 0f` -> `0f` at `p = 1f`).
 */
@Immutable
data class DynamicStageTransform(
    val translationX: Float,
    val translationY: Float,
    val scale: Float,
    val pivotY: Float,
)

/**
 * Synchronized full-bleed dynamic collapse geometry keeping `artworkRect` naturally nested inside
 * the shrinking Liquid Glass vessel without top-edge hard-clamping.
 */
@Immutable
data class DynamicCollapseGeometry(
    val containerTopT: Float,
    val containerSideT: Float,
    val artworkRect: Rect,
    val sizeT: Float,
)

/**
 * Single-frame 120Hz material and handoff alpha state for the unified Liquid Glass dynamic
 * artwork MiniPlayer <-> Now Playing morph (geometry is owned by [MiniPlayerMorphEngine]).
 */
@Immutable
data class MiniPlayerDynamicMorphFrame(
    val meltBackdropAlpha: Float,
    val solidCoverAlpha: Float,
    val launchThumbCrossfadeAlpha: Float,
    val settledBackdropAlpha: Float,
    val dynamicLayerHandoffAlpha: Float,
)

/**
 * Pure-Kotlin 120Hz unified dynamic artwork morph math sharing [MiniPlayerMorphEngine.computeFrame]'s
 * single Liquid Glass morphing vessel (`containerRect`) and flying artwork slot (`artworkRect`).
 */
@Immutable
object MiniPlayerDynamicMorphMath {
    const val MAX_DYNAMIC_ARTWORK_CORNER_RATIO: Float = 0.24f
    const val DYNAMIC_ARTWORK_TARGET_CORNER_DP: Float = 14f
    const val DYNAMIC_STAGE_MINI_PIVOT_Y: Float = 0.38f
    const val DEFAULT_STAGE_FRACTION: Float = 0.64f

    const val SOLID_COVER_START_PROGRESS: Float = 0.88f
    const val SOLID_COVER_FULL_PROGRESS: Float = 0.44f

    const val LAUNCH_THUMB_EXPAND_END: Float = 0.22f
    const val LAUNCH_THUMB_COLLAPSE_HIGH: Float = 0.28f
    const val LAUNCH_THUMB_COLLAPSE_LOW: Float = 0.04f

    const val SETTLED_BACKDROP_FADE_START: Float = 0.94f
    const val SETTLED_BACKDROP_FADE_END: Float = 0.985f
    const val DYNAMIC_LAYER_HANDOFF_START: Float = 0.985f
    const val DYNAMIC_LAYER_HANDOFF_END: Float = MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS

    const val VESSEL_DRAG_LENS_MAX_PROGRESS: Float = 0.25f
    const val VESSEL_COLLAPSE_LENS_MAX_PROGRESS: Float = 0.24f
    const val VESSEL_LENS_MIN_ALPHA: Float = 0.02f

    const val COLLAPSE_CONTAINER_TOP_C1: Float = 0.30f
    const val COLLAPSE_CONTAINER_TOP_C2: Float = 0.88f
    const val COLLAPSE_CONTAINER_SIDE_C1: Float = 0.28f
    const val COLLAPSE_CONTAINER_SIDE_C2: Float = 0.90f
    const val COLLAPSE_ARTWORK_C1: Float = 0.36f
    const val COLLAPSE_ARTWORK_C2: Float = 0.94f

    private val SETTLED_LATCHED_FRAME = MiniPlayerDynamicMorphFrame(
        meltBackdropAlpha = 1f,
        solidCoverAlpha = 0f,
        launchThumbCrossfadeAlpha = 0f,
        settledBackdropAlpha = 1f,
        dynamicLayerHandoffAlpha = 0f,
    )

    /** Top-aligned full-width dynamic video stage rect passed to [MiniPlayerMorphEngine.computeFrame]. */
    fun computeDynamicStageRect(fullContainerRect: Rect, stageFraction: Float): Rect {
        val left = sanitizeCoord(fullContainerRect.left)
        val top = sanitizeCoord(fullContainerRect.top)
        val right = sanitizeCoord(fullContainerRect.right).coerceAtLeast(left + 1f)
        val fullHeight = (sanitizeCoord(fullContainerRect.bottom) - top).coerceAtLeast(1f)
        val safeFraction = if (stageFraction.isFinite()) stageFraction.coerceIn(0.1f, 1f) else DEFAULT_STAGE_FRACTION
        return Rect(left, top, right, top + (fullHeight * safeFraction).coerceAtLeast(1f))
    }

    /**
     * Computes synchronized full-bleed dynamic collapse curves (`artT` leads `containerTopT` and
     * `containerSideT` across `u in (0, 1)`) and linearly interpolates all 4 edges from
     * [targetRect] to [miniArtworkRect] before applying landing cushion [coverDipYPx].
     */
    fun computeDynamicCollapseGeometry(
        u: Float,
        targetRect: Rect,
        miniArtworkRect: Rect,
        coverDipYPx: Float = 0f,
    ): DynamicCollapseGeometry {
        val safeU = sanitizeUnit(u)
        val safeDipY = sanitizeCoord(coverDipYPx)
        val containerTopT = AmJellyPhysics.cubicBezier1D(safeU, COLLAPSE_CONTAINER_TOP_C1, COLLAPSE_CONTAINER_TOP_C2)
        val containerSideT = AmJellyPhysics.cubicBezier1D(safeU, COLLAPSE_CONTAINER_SIDE_C1, COLLAPSE_CONTAINER_SIDE_C2)
        val artT = AmJellyPhysics.cubicBezier1D(safeU, COLLAPSE_ARTWORK_C1, COLLAPSE_ARTWORK_C2)
        val left = lerp(sanitizeCoord(targetRect.left), sanitizeCoord(miniArtworkRect.left), artT)
        val top = lerp(sanitizeCoord(targetRect.top), sanitizeCoord(miniArtworkRect.top), artT) + safeDipY
        val right = lerp(sanitizeCoord(targetRect.right), sanitizeCoord(miniArtworkRect.right), artT)
        val bottom = lerp(sanitizeCoord(targetRect.bottom), sanitizeCoord(miniArtworkRect.bottom), artT) + safeDipY
        return DynamicCollapseGeometry(
            containerTopT = containerTopT,
            containerSideT = containerSideT,
            artworkRect = Rect(
                left = left,
                top = top,
                right = right.coerceAtLeast(left + 1f),
                bottom = bottom.coerceAtLeast(top + 1f),
            ),
            sizeT = (1f - artT).coerceIn(0f, 1f),
        )
    }

    /**
     * Uniform GPU scale and translation (for `TransformOrigin(0.5f, 0f)`) mapping a fixed
     * `stageWidthPx × stageHeightPx` canvas edge-to-edge into [artworkRect] with `pivotY`
     * morphing smoothly from `0.38f` (portrait-safe 1:1 crop) to `0f` (0px top-edge parity at `p = 1f`).
     */
    fun computeDynamicStageTransform(
        artworkRect: Rect,
        stageWidthPx: Float,
        stageHeightPx: Float,
        progress: Float,
    ): DynamicStageTransform {
        val safeStageW = sanitizePositive(stageWidthPx)
        val safeStageH = sanitizePositive(stageHeightPx)
        val targetW = sanitizePositive(artworkRect.width)
        val targetH = sanitizePositive(artworkRect.height)
        val p = sanitizeUnit(progress)
        val scale = maxOf(targetW / safeStageW, targetH / safeStageH).coerceIn(0.01f, 4f)
        val pivotY = lerp(DYNAMIC_STAGE_MINI_PIVOT_Y, 0f, AmJellyPhysics.smoothstep(p))
        val artLeft = sanitizeCoord(artworkRect.left)
        val artTop = sanitizeCoord(artworkRect.top)
        return DynamicStageTransform(
            translationX = (artLeft + targetW * 0.5f) - safeStageW * 0.5f,
            translationY = artTop + (targetH - safeStageH * scale) * pivotY,
            scale = scale,
            pivotY = pivotY,
        )
    }

    fun computeFrame(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean = false,
        expandedHandoffLatched: Boolean = false,
    ): MiniPlayerDynamicMorphFrame {
        if (expandedHandoffLatched && !isDragging) return SETTLED_LATCHED_FRAME
        val p = AmJellyPhysics.decomposeOvershoot(rawProgress).clamped
        return MiniPlayerDynamicMorphFrame(
            meltBackdropAlpha = computeMeltBackdropAlpha(p, expandedHandoffLatched = false, isDragging = isDragging),
            solidCoverAlpha = computeSolidCoverAlpha(p),
            launchThumbCrossfadeAlpha = computeLaunchThumbCrossfadeAlpha(p, direction),
            settledBackdropAlpha = computeSettledBackdropAlpha(p),
            dynamicLayerHandoffAlpha = computeDynamicLayerHandoffAlpha(p),
        )
    }

    /** Direction-independent full-screen melt backdrop opacity matching static `[0.74, 0.14]`. */
    fun computeMeltBackdropAlpha(
        progress: Float,
        expandedHandoffLatched: Boolean = false,
        isDragging: Boolean = false,
    ): Float = MiniPlayerMorphEngine.computeFullBackgroundAlpha(
        progress = progress,
        expandedHandoffLatched = expandedHandoffLatched,
        isDragging = isDragging,
        useCompactArtworkAnchor = false,
    )

    /** Direction-independent C2 feather-to-solid blend (`0f` at `>= 0.88`, `1f` at `<= 0.44`). */
    fun computeSolidCoverAlpha(progress: Float): Float {
        val p = sanitizeUnit(progress)
        val span = (SOLID_COVER_START_PROGRESS - SOLID_COVER_FULL_PROGRESS).coerceAtLeast(1e-4f)
        return (1f - AmJellyPhysics.smootherstep(((p - SOLID_COVER_FULL_PROGRESS) / span).coerceIn(0f, 1f)))
            .coerceIn(0f, 1f)
    }

    /** Resting `1:1` thumbnail crossfade inside `artworkRect` (expand `[0.00, 0.22]`, collapse `[0.28, 0.04]`). */
    fun computeLaunchThumbCrossfadeAlpha(progress: Float, direction: MiniPlayerMorphDirection): Float {
        val p = sanitizeUnit(progress)
        return if (direction == MiniPlayerMorphDirection.EXPANDING) {
            (1f - AmJellyPhysics.smoothstep((p / LAUNCH_THUMB_EXPAND_END).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        } else {
            val span = (LAUNCH_THUMB_COLLAPSE_HIGH - LAUNCH_THUMB_COLLAPSE_LOW).coerceAtLeast(1e-4f)
            (1f - AmJellyPhysics.smoothstep(((p - LAUNCH_THUMB_COLLAPSE_LOW) / span).coerceIn(0f, 1f))).coerceIn(0f, 1f)
        }
    }

    /** Layer 3 settled `NowPlayingFullScreen` backdrop opacity (`0f -> 1f` over `p in [0.94, 0.985]`). */
    fun computeSettledBackdropAlpha(progress: Float): Float {
        val p = sanitizeUnit(progress)
        val span = (SETTLED_BACKDROP_FADE_END - SETTLED_BACKDROP_FADE_START).coerceAtLeast(1e-4f)
        return AmJellyPhysics.smoothstep(((p - SETTLED_BACKDROP_FADE_START) / span).coerceIn(0f, 1f)).coerceIn(0f, 1f)
    }

    /** Dynamic sub-layer handoff opacity (`1f` through `0.985f`, then `1f -> 0f` over `[0.985, 0.996]`). */
    fun computeDynamicLayerHandoffAlpha(progress: Float): Float {
        val p = sanitizeUnit(progress)
        val span = (DYNAMIC_LAYER_HANDOFF_END - DYNAMIC_LAYER_HANDOFF_START).coerceAtLeast(1e-4f)
        return (1f - AmJellyPhysics.smoothstep(((p - DYNAMIC_LAYER_HANDOFF_START) / span).coerceIn(0f, 1f)))
            .coerceIn(0f, 1f)
    }

    /** Unified static/dynamic vessel backdrop mount gate (`p < VESSEL_BACKDROP_ENGAGE_PROGRESS = 0.80f`). */
    fun shouldMountVesselBackdrop(
        progress: Float,
        isVesselVisibleOwner: Boolean,
        isDragging: Boolean,
        reduceMotion: Boolean,
    ): Boolean {
        if (reduceMotion && !isDragging) return false
        if (!isVesselVisibleOwner || !progress.isFinite()) return false
        return progress < MiniPlayerMorphEngine.VESSEL_BACKDROP_ENGAGE_PROGRESS
    }

    /** Unified static/dynamic live edge-refraction lens weight (drag `p < 0.25f`, collapse `p < 0.24f`). */
    fun resolveMorphVesselLensWeight(
        progress: Float,
        opticalLensWeight: Float,
        vesselAlpha: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean,
        reduceMotion: Boolean = false,
    ): Float {
        if ((reduceMotion && !isDragging) || (!isDragging && direction != MiniPlayerMorphDirection.COLLAPSING)) return 0f
        if (!progress.isFinite() || !opticalLensWeight.isFinite() || !vesselAlpha.isFinite()) return 0f
        if (vesselAlpha <= VESSEL_LENS_MIN_ALPHA || opticalLensWeight <= 0.002f) return 0f
        val clampedP = progress.coerceIn(0f, 1f)
        val maxProgress = if (isDragging) VESSEL_DRAG_LENS_MAX_PROGRESS else VESSEL_COLLAPSE_LENS_MAX_PROGRESS
        if (clampedP >= maxProgress) return 0f
        val window = 1f - AmJellyPhysics.smootherstep((clampedP / maxProgress).coerceIn(0f, 1f))
        return (opticalLensWeight.coerceIn(0f, 1f) * window).coerceIn(0f, 1f)
    }

    /** Symmetric LTR/RTL `coverClearanceShift` horizontal origin for [MorphMiniChromeLayer]. */
    internal fun computeMorphMiniChromeTranslationX(
        containerRect: Rect,
        artworkRect: Rect,
        rowWidthPx: Float,
        miniChromeStartPx: Float,
        artworkGapPx: Float,
        isRtl: Boolean = false,
    ): Float {
        val safeRowW = if (rowWidthPx.isFinite()) rowWidthPx.coerceAtLeast(0f) else 0f
        val safeStart = if (miniChromeStartPx.isFinite()) miniChromeStartPx.coerceAtLeast(0f) else 0f
        val safeGap = if (artworkGapPx.isFinite()) artworkGapPx.coerceAtLeast(0f) else 0f
        val extraW = (containerRect.width - safeRowW).coerceAtLeast(0f)
        val baseRowLeft = containerRect.left + extraW * 0.5f
        val coverClearanceShift = if (isRtl) {
            val textStartX = baseRowLeft + safeRowW - safeStart
            (artworkRect.left - safeGap - textStartX).coerceAtMost(0f)
        } else {
            val textStartX = baseRowLeft + safeStart
            (artworkRect.right + safeGap - textStartX).coerceAtLeast(0f)
        }
        return baseRowLeft + coverClearanceShift
    }

    private fun sanitizeUnit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    private fun sanitizePositive(value: Float): Float = if (value.isFinite()) value.coerceAtLeast(1f) else 1f
    private fun sanitizeCoord(value: Float): Float = if (value.isFinite()) value else 0f
}

/** Per-frame zero-allocation memo cache for [MiniPlayerDynamicMorphMath.computeFrame]. */
internal class DynamicMorphFrameMemo {
    private var lastRawProgressBits: Int = 0
    private var lastDirection: MiniPlayerMorphDirection? = null
    private var lastIsDragging: Boolean = false
    private var lastLatched: Boolean = false
    private var lastFrame: MiniPlayerDynamicMorphFrame? = null

    fun getOrCompute(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean,
        latched: Boolean,
    ): MiniPlayerDynamicMorphFrame {
        val cached = lastFrame
        val progressBits = rawProgress.toRawBits()
        if (
            cached != null &&
            progressBits == lastRawProgressBits &&
            direction == lastDirection &&
            isDragging == lastIsDragging &&
            latched == lastLatched
        ) {
            return cached
        }
        val computed = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = rawProgress,
            direction = direction,
            isDragging = isDragging,
            expandedHandoffLatched = latched,
        )
        lastRawProgressBits = progressBits
        lastDirection = direction
        lastIsDragging = isDragging
        lastLatched = latched
        lastFrame = computed
        return computed
    }
}
