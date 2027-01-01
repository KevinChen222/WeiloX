package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp as lerpFloat
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import kotlin.math.abs

internal const val DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS: Float = 0.46f
internal const val DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS: Float = 0.20f
internal const val DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS: Float = 0.86f
internal const val DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS: Float = 0.38f
internal const val DYNAMIC_DRAG_CLOSE_FRAME_OUT_END_OPEN_PROGRESS: Float = 0.38f
internal const val DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS: Float = 0.08f
internal const val DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS: Float = 0.54f
internal const val DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS: Float = 0.12f
internal const val DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS: Float = 0.58f
internal const val DYNAMIC_MORPH_CLOSE_START_OPEN_PROGRESS: Float = 0.90f
internal const val DYNAMIC_MORPH_CLOSE_END_OPEN_PROGRESS: Float = 0.36f
internal const val DYNAMIC_MORPH_DRAG_CLOSE_END_OPEN_PROGRESS: Float = 0.36f
internal const val DYNAMIC_MORPH_OPEN_START_OPEN_PROGRESS: Float = 0.06f
internal const val DYNAMIC_MORPH_OPEN_END_OPEN_PROGRESS: Float = 0.58f
internal const val DYNAMIC_OPEN_STAGE_HANDOFF_PROGRESS: Float = 0.64f
internal const val DYNAMIC_CLOSE_BACKING_OUT_START_OPEN_PROGRESS: Float = 0.28f
internal const val DYNAMIC_CLOSE_BACKING_OUT_END_OPEN_PROGRESS: Float = 0.08f
internal const val DYNAMIC_DRAG_CLOSE_BACKING_OUT_END_OPEN_PROGRESS: Float = 0.08f
internal const val DYNAMIC_OPEN_BACKING_IN_START_OPEN_PROGRESS: Float = 0.04f
internal const val DYNAMIC_OPEN_BACKING_IN_END_OPEN_PROGRESS: Float = 0.40f
internal const val DYNAMIC_CLOSE_SHADOW_FADE_START_OPEN_PROGRESS: Float = 0.78f
internal const val DYNAMIC_CLOSE_SHADOW_FADE_END_OPEN_PROGRESS: Float = 0.62f
internal const val DYNAMIC_CROSSFADE_BLUR_PEAK_DP: Float = 3.5f
internal const val CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS: Float = 0.40f
internal const val CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS: Float = 0.60f

/**
 * Resolves Layer C's `zIndex` for sub-layer C1 (`closingDetailLayer`):
 * - Dynamic closing (`true`): `3f` strictly ABOVE C0 (`2f`) so transparent foreground detail
 *   content clears cleanly over the single-contour morph cover without occluding it.
 * - Static closing (`false`): `0.5f` strictly BEHIND static shadow & C2 (`1f`) so C1's opaque
 *   detail background (with blanked hero cover) never blackouts/obscures the flying static cover.
 */
internal fun resolveAlbumZoomClosingDetailZIndex(hasDynamicClosingCard: Boolean): Float =
    if (hasDynamicClosingCard) 3f else 0.5f

/**
 * Symmetric bell-curve crossfade blur (dp, peaking at `3.5dp` at `dynamicFrameAlpha == 0.5f`)
 * masking the peak-velocity `C0 <-> C2` handoff inside the shared single-contour `morphCoverRect`.
 * Strictly `0f` outside `(0.04, 0.96)` and under [reduceMotion] so rest and landing frames stay
 * razor-sharp with zero `RenderEffect` allocation.
 */
internal fun computeDynamicCrossfadeBlurDp(
    dynamicFrameAlpha: Float,
    reduceMotion: Boolean = false,
): Float {
    if (reduceMotion || !dynamicFrameAlpha.isFinite()) return 0f
    val a = dynamicFrameAlpha.coerceIn(0f, 1f)
    if (a <= 0.04f || a >= 0.96f) return 0f
    return (DYNAMIC_CROSSFADE_BLUR_PEAK_DP * 4f * a * (1f - a)).coerceIn(0f, DYNAMIC_CROSSFADE_BLUR_PEAK_DP)
}

/** Compatibility alias delegating to [computeDynamicCrossfadeBlurDp]. */
internal fun computeDynamicCloseCrossfadeBlurDp(
    dynamicFrameAlpha: Float,
    reduceMotion: Boolean = false,
): Float = computeDynamicCrossfadeBlurDp(dynamicFrameAlpha = dynamicFrameAlpha, reduceMotion = reduceMotion)

/**
 * Smoothly dissolves the full-`containerRect` dynamic melt backing near tile landing (`0.28 -> 0.08`
 * on `CLOSING`, `0.04 -> 0.40` on `OPENING`) while keeping `1.0f` throughout mid-flight, settled,
 * drag, and static album paths with exact `0.000` C0 reversal continuity across Light/Dark/OLED.
 */
internal fun computeAlbumZoomDynamicBackingAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
    isDragDismissClosing: Boolean = false,
    reversingFromTightClose: Boolean = false,
    closingFromMidOpen: Boolean = false,
): Float {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 1f
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    val useCloseCurve = (isClosing && !closingFromMidOpen) || (isOpening && reversingFromTightClose)
    val useOpenCurve = (isOpening && !reversingFromTightClose) || (isClosing && closingFromMidOpen)
    val dynamicT = when {
        useCloseCurve -> {
            val end = if (isClosing && isDragDismissClosing) {
                DYNAMIC_DRAG_CLOSE_BACKING_OUT_END_OPEN_PROGRESS
            } else {
                DYNAMIC_CLOSE_BACKING_OUT_END_OPEN_PROGRESS
            }
            smoothWindow(p, end, DYNAMIC_CLOSE_BACKING_OUT_START_OPEN_PROGRESS)
        }
        isDraggingOrCanceling -> 1f
        useOpenCurve -> smoothWindow(p, DYNAMIC_OPEN_BACKING_IN_START_OPEN_PROGRESS, DYNAMIC_OPEN_BACKING_IN_END_OPEN_PROGRESS)
        else -> 1f
    }
    return lerpFloat(1f, dynamicT, blendWeight).coerceIn(0f, 1f)
}

/**
 * Smoothly fades in the static Gaussian drop shadow behind `morphCoverRect` during the tail of
 * the dynamic `CLOSING` handoff (`0.78 -> 0.62`), reaching `1.0f` by `p <= 0.62` so the rest of
 * the flight is visually identical to the original static album close animation.
 */
internal fun computeAlbumZoomDynamicClosingShadowAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isClosing: Boolean,
): Float {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 1f
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    if (!isClosing) return (1f - blendWeight).coerceIn(0f, 1f)
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val fadeInT = 1f - smoothWindow(
        value = p,
        lowZero = DYNAMIC_CLOSE_SHADOW_FADE_END_OPEN_PROGRESS,
        highOne = DYNAMIC_CLOSE_SHADOW_FADE_START_OPEN_PROGRESS,
    )
    return lerpFloat(1f, fadeInT, blendWeight).coerceIn(0f, 1f)
}

/**
 * Draw-phase predicate determining when `AlbumDetailScreen` suppresses its full-bleed backdrop
 * (`AmImmersiveColorBackdrop` + `AlbumDetailAnimatedArtworkBackdropLayer` set to `alpha = 0f`)
 * while preserving its transparent `LazyColumn` foreground with zero recomposition:
 * - Dynamic `CLOSING` or `DRAGGING`/`CANCELING` (when a valid frozen frame is ready for Layer A/C):
 *   keeps recorded C1 / live Layer B purely transparent foreground without double-rendering.
 * - Hot-cached dynamic `OPENING` (`p < 0.64`, or `p < 0.99` on tight-close reversal): lets Layer A
 *   render the clean single-contour `C2 -> C0` morph before handing off to Layer B ahead of
 *   `topChromeAlpha` fade-in (`p = 0.64`).
 */
internal fun shouldSuppressAlbumDetailDynamicStageBacking(
    hasDynamicClosingCard: Boolean,
    hasDynamicOpeningCard: Boolean,
    openProgress: Float,
    reversingFromTightClose: Boolean = false,
    hasDynamicDragCard: Boolean = false,
): Boolean {
    if (hasDynamicClosingCard || hasDynamicDragCard) return true
    if (!hasDynamicOpeningCard) return false
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    return if (reversingFromTightClose) p < 0.99f else p < DYNAMIC_OPEN_STAGE_HANDOFF_PROGRESS
}

/**
 * Draw-phase freeze gate for `AlbumDetailScreen`'s `activeGlassBackdrop`:
 * - Unconditionally freezes whenever `isSuppressed == true` (`OPENING < 0.64`, `DRAGGING`,
 *   `CANCELING`, `CLOSING`) so transparent suppressed backings are never recorded into glass.
 * - Unfreezes for a single capture frame right when dynamic `OPENING` lifts suppression (`p >= 0.64`).
 * - Freezes idle dynamic albums resting at scroll top (`isIdleDynamicAtTop`) to prevent 30-60fps
 *   video frames from re-recording the top bar backdrop, immediately unfreezing on scroll/crossfade.
 */
internal fun resolveAlbumDetailBackdropFreezeState(
    shouldFreezeBackdrop: Boolean,
    isSuppressed: Boolean,
    isOpeningPhase: Boolean,
    wasSuppressedDuringOpening: BooleanArray,
    isIdleDynamicAtTop: Boolean = false,
): Boolean {
    if (isSuppressed) {
        if (isOpeningPhase) wasSuppressedDuringOpening[0] = true
        return true
    }
    if (wasSuppressedDuringOpening[0]) {
        wasSuppressedDuringOpening[0] = false
        return false
    }
    return shouldFreezeBackdrop || isIdleDynamicAtTop
}

/**
 * Resolves the full-bleed top dynamic artwork stage rectangle inside [frame.containerRect] matching
 * `AlbumZoomDynamicTallCardBackdrop`'s scaled stage geometry.
 */
internal fun resolveAlbumZoomDynamicStageRect(
    frame: JellyZoomFrame,
    fullViewportHeightPx: Float,
    stageFraction: Float = 0.60f,
): Rect {
    val c = frame.containerRect
    val safeW = c.width.coerceAtLeast(1f)
    val safeH = c.height.coerceAtLeast(1f)
    val safeFullH = if (fullViewportHeightPx.isFinite()) fullViewportHeightPx.coerceAtLeast(1f) else safeH
    val safeFrac = if (stageFraction.isFinite()) stageFraction.coerceIn(0.35f, 0.85f) else 0.60f
    // Use container-matched contentScale (excluding transient opening portal contentZoom) so the
    // stage clip preserves exact 3:4 aspect and 0px continuity across mid-open reversals.
    val stageScale = if (frame.contentScale.isFinite()) frame.contentScale.coerceAtLeast(0.05f) else 1f
    val stageH = minOf(safeH, safeFullH * safeFrac * stageScale).coerceAtLeast(1f)
    val clampedBottom = (c.top + stageH).coerceIn(c.top + 1f, maxOf(c.top + 1f, c.bottom))
    return Rect(left = c.left, top = c.top, right = c.left + safeW, bottom = clampedBottom)
}

/**
 * Single-contour full-bleed cover rect shared by BOTH opaque 1:1 static `C2` and dynamic `C0` for
 * dynamic albums: left/right/top edges stay strictly flush with `frame.containerRect` across
 * `OPENING`, `CLOSING`, `DRAG_DISMISS`, and `DRAGGING`/`CANCELING` (zero virtual 67.7% inset, zero
 * right-jump, zero dual-scale ghosting), while only `bottom` morphs smoothly between `tileBottom`
 * and `stageRect.bottom` (`CLOSING`: `0.90 -> 0.36`, `OPENING`: `0.06 -> 0.58`) with `0.000px`
 * midpoint reversal continuity. Static albums (`dynamicBlend <= VISIBLE_THRESHOLD`) return
 * `frame.artworkRect` untouched.
 */
internal fun resolveAlbumZoomDynamicMorphCoverRect(
    frame: JellyZoomFrame,
    openProgress: Float,
    dynamicBlend: Float,
    phase: JellyZoomPhase,
    fullViewportHeightPx: Float,
    stageFraction: Float = 0.60f,
    sourceBoundsInRoot: Rect = Rect.Zero,
    isDragDismissClosing: Boolean = false,
    reversingFromTightClose: Boolean = false,
    closingFromMidOpen: Boolean = false,
): Rect {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return frame.artworkRect
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    val c = frame.containerRect
    val tileW = c.width.coerceAtLeast(1f)
    val maxBottom = maxOf(c.top + 1f, c.bottom)
    val stageRect = resolveAlbumZoomDynamicStageRect(frame, fullViewportHeightPx, stageFraction)
    val srcW = sourceBoundsInRoot.width.takeIf { it.isFinite() && it > 0.5f } ?: 1f
    val srcH = sourceBoundsInRoot.height.takeIf { it.isFinite() && it > 0.5f } ?: 1f
    val srcAspect = (srcH / srcW).coerceIn(0.5f, 1.5f)
    val tileBottom = (c.top + minOf(c.height.coerceAtLeast(1f), tileW * srcAspect)).coerceIn(c.top + 1f, maxBottom)

    val useCloseCurve = (phase == JellyZoomPhase.CLOSING && !closingFromMidOpen) ||
        (phase == JellyZoomPhase.OPENING && reversingFromTightClose)
    val useOpenCurve = (phase == JellyZoomPhase.OPENING && !reversingFromTightClose) ||
        (phase == JellyZoomPhase.CLOSING && closingFromMidOpen)

    val targetBottom = when {
        phase == JellyZoomPhase.DRAGGING || phase == JellyZoomPhase.CANCELING -> stageRect.bottom
        useCloseCurve -> {
            val shapeT = smoothWindow(p, DYNAMIC_MORPH_CLOSE_END_OPEN_PROGRESS, DYNAMIC_MORPH_CLOSE_START_OPEN_PROGRESS)
            lerpFloat(tileBottom, stageRect.bottom, shapeT)
        }
        useOpenCurve -> {
            val shapeT = smoothWindow(p, DYNAMIC_MORPH_OPEN_START_OPEN_PROGRESS, DYNAMIC_MORPH_OPEN_END_OPEN_PROGRESS)
            lerpFloat(tileBottom, stageRect.bottom, shapeT)
        }
        else -> return frame.artworkRect
    }.coerceIn(c.top + 1f, maxBottom)

    val targetRect = Rect(left = c.left, top = c.top, right = c.left + tileW, bottom = targetBottom)
    return if (blendWeight >= 0.999f) targetRect else lerpRect(frame.artworkRect, targetRect, blendWeight)
}

/**
 * Single-contour cover corner radius in px synchronized with [resolveAlbumZoomDynamicMorphCoverRect],
 * continuously tracking `frame.containerCornerRadiusPx` across dynamic open/close/drag transitions.
 */
internal fun resolveAlbumZoomDynamicMorphCornerPx(
    frame: JellyZoomFrame,
    openProgress: Float,
    densityPxPerDp: Float,
    dynamicBlend: Float,
    phase: JellyZoomPhase,
    isDragDismissClosing: Boolean = false,
    reversingFromTightClose: Boolean = false,
    closingFromMidOpen: Boolean = false,
): Float {
    val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
    val baseCornerPx = (if (frame.artworkCornerDp.isFinite()) frame.artworkCornerDp.coerceAtLeast(0f) else 0f) * dp
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return baseCornerPx
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    val containerCornerPx = if (frame.containerCornerRadiusPx.isFinite()) {
        frame.containerCornerRadiusPx.coerceAtLeast(0f)
    } else {
        baseCornerPx
    }
    return when (phase) {
        JellyZoomPhase.OPENING,
        JellyZoomPhase.CLOSING,
        JellyZoomPhase.DRAGGING,
        JellyZoomPhase.CANCELING -> lerpFloat(baseCornerPx, containerCornerPx, blendWeight)
        JellyZoomPhase.SETTLED -> baseCornerPx
    }
}

/**
 * Decoupled opaque-base handoff channels for `AlbumZoomTransitionHost`:
 * - Bottom C2 (`sharedCoverAlpha`) stays `1.0f` throughout dynamic `CLOSING` and `OPENING`,
 *   mathematically guaranteeing `combinedCoverOpacity == 1.0f` (zero see-through cutouts).
 * - Top C0 frozen dynamic frame (`dynamicFrameAlpha`) dissolves over the peak-velocity window on
 *   `CLOSING` (`0.86 -> 0.38`) and enters smoothly on `OPENING` (`0.08 -> 0.54`).
 * - Top C0 melt overlay (`meltOverlayAlpha`) feathers C2's bottom edge into the backing through
 *   `CLOSING` (`0.46 -> 0.20`) and enters on `OPENING` (`0.12 -> 0.58`).
 */
@Immutable
internal data class AlbumZoomDynamicHandoffAlphas(
    val sharedCoverAlpha: Float,
    val dynamicFrameAlpha: Float,
    val meltOverlayAlpha: Float,
) {
    /** Combined SrcOver opacity of top C0 frozen dynamic frame over bottom C2 1:1 static cover. */
    val combinedCoverOpacity: Float
        get() = (dynamicFrameAlpha + sharedCoverAlpha * (1f - dynamicFrameAlpha)).coerceIn(0f, 1f)
}

/**
 * Evaluates all three decoupled dynamic handoff channels (`sharedCoverAlpha`, `dynamicFrameAlpha`,
 * `meltOverlayAlpha`) in open-progress coordinates (`0f` = 1:1 grid card, `1f` = full screen).
 */
internal fun evaluateAlbumZoomDynamicHandoff(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
    isDragDismissClosing: Boolean = false,
    reversingFromTightClose: Boolean = false,
    closingFromMidOpen: Boolean = false,
): AlbumZoomDynamicHandoffAlphas {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) {
        return AlbumZoomDynamicHandoffAlphas(
            sharedCoverAlpha = 1f,
            dynamicFrameAlpha = 0f,
            meltOverlayAlpha = 0f,
        )
    }
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    val useCloseCurve = (isClosing && !closingFromMidOpen) || (isOpening && reversingFromTightClose)
    val useOpenCurve = (isOpening && !reversingFromTightClose) || (isClosing && closingFromMidOpen)
    return when {
        useCloseCurve -> {
            val frameEnd = if (isClosing && isDragDismissClosing) DYNAMIC_DRAG_CLOSE_FRAME_OUT_END_OPEN_PROGRESS else DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS
            val meltT = smoothWindow(p, DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS, DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS)
            val frameT = smoothWindow(p, frameEnd, DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS)
            AlbumZoomDynamicHandoffAlphas(1f, (blendWeight * frameT).coerceIn(0f, 1f), (blendWeight * meltT).coerceIn(0f, 1f))
        }
        isDraggingOrCanceling -> AlbumZoomDynamicHandoffAlphas((1f - blendWeight).coerceIn(0f, 1f), blendWeight, blendWeight)
        useOpenCurve -> {
            val frameT = smoothWindow(p, DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS, DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS)
            val meltT = smoothWindow(p, DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS, DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS)
            AlbumZoomDynamicHandoffAlphas(1f, (blendWeight * frameT).coerceIn(0f, 1f), (blendWeight * meltT).coerceIn(0f, 1f))
        }
        else -> AlbumZoomDynamicHandoffAlphas(1f, blendWeight, blendWeight)
    }
}

private fun smoothWindow(value: Float, lowZero: Float, highOne: Float): Float {
    if (highOne <= lowZero) return if (value >= highOne) 1f else 0f
    return AnimatedArtworkTransitionMath.smoothstep(((value - lowZero) / (highOne - lowZero)).coerceIn(0f, 1f))
}

private fun lerpRect(start: Rect, stop: Rect, fraction: Float): Rect = Rect(
    lerpFloat(start.left, stop.left, fraction), lerpFloat(start.top, stop.top, fraction),
    lerpFloat(start.right, stop.right, fraction), lerpFloat(start.bottom, stop.bottom, fraction),
)

/** Top C0 frozen dynamic frame alpha (`CLOSING`: `0.86 -> 0.38`; `OPENING`: `0.08 -> 0.54`). */
internal fun computeAlbumZoomDynamicTallCardAlpha(
    openProgress: Float, dynamicBlend: Float, isOpening: Boolean, isDraggingOrCanceling: Boolean, isClosing: Boolean, isDragDismissClosing: Boolean = false,
): Float = evaluateAlbumZoomDynamicHandoff(openProgress, dynamicBlend, isOpening, isDraggingOrCanceling, isClosing, isDragDismissClosing).dynamicFrameAlpha

/** Bottom C2 1:1 static artwork alpha: remains `1.0f` opaque throughout dynamic `CLOSING` and `OPENING`. */
internal fun computeAlbumZoomDynamicSharedCoverAlpha(
    openProgress: Float, dynamicBlend: Float, isOpening: Boolean, isDraggingOrCanceling: Boolean, isClosing: Boolean, isDragDismissClosing: Boolean = false,
): Float = evaluateAlbumZoomDynamicHandoff(openProgress, dynamicBlend, isOpening, isDraggingOrCanceling, isClosing, isDragDismissClosing).sharedCoverAlpha

/** Top C0 melt gradient overlay alpha (`CLOSING`: `0.46 -> 0.20`; `OPENING`: `0.12 -> 0.58`). */
internal fun computeAlbumZoomDynamicMeltOverlayAlpha(
    openProgress: Float, dynamicBlend: Float, isOpening: Boolean, isDraggingOrCanceling: Boolean, isClosing: Boolean, isDragDismissClosing: Boolean = false,
): Float = evaluateAlbumZoomDynamicHandoff(openProgress, dynamicBlend, isOpening, isDraggingOrCanceling, isClosing, isDragDismissClosing).meltOverlayAlpha

/**
 * Preserves the original static album's [baseDetailAlpha] cadence (`0.60 -> 0.24` on back-close,
 * `0.58 -> 0.14` on drag-dismiss) for C1 (`closingDetailLayer`) in both static and dynamic closing
 * paths now that dynamic C1 is recorded as a purely transparent foreground layer.
 */
internal fun computeAlbumZoomDynamicClosingDetailAlpha(
    openProgress: Float, dynamicBlend: Float, baseDetailAlpha: Float,
): Float = if (baseDetailAlpha.isFinite()) baseDetailAlpha.coerceIn(0f, 1f) else 0f

/**
 * Keeps `viewportClipRect.top` strictly aligned with the target grid viewport's top edge during
 * `CLOSING` (locked for `effectiveVisualProgress <= 0.40f` with a smooth `0.60 -> 0.40` entry
 * ramp) so the shrinking card never protrudes over headers like "最近播放".
 */
internal fun resolveAlbumZoomClosingViewportClipRect(
    baseViewportClipRect: Rect?, sourceBoundsInHost: Rect, sourceVisibleBoundsInHost: Rect?,
    fullViewportRect: Rect, effectiveVisualProgress: Float,
): Rect? {
    val visibleTop = sourceVisibleBoundsInHost
        ?.takeIf { !it.isEmpty && it.top.isFinite() && sourceBoundsInHost.top.isFinite() && it.top > sourceBoundsInHost.top + 1f }
        ?.top?.coerceIn(fullViewportRect.top, fullViewportRect.bottom)
        ?: return baseViewportClipRect
    val p = if (effectiveVisualProgress.isFinite()) effectiveVisualProgress.coerceIn(0f, 1f) else 0f
    val enforcedTop = when {
        p <= CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS -> visibleTop
        p >= CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS -> fullViewportRect.top
        else -> {
            val t = AnimatedArtworkTransitionMath.smoothstep(
                (p - CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS) / (CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS - CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS),
            )
            visibleTop + (fullViewportRect.top - visibleTop) * t
        }
    }
    return when {
        baseViewportClipRect != null -> {
            val clampedTop = maxOf(baseViewportClipRect.top, enforcedTop).coerceAtMost(baseViewportClipRect.bottom)
            if (clampedTop == baseViewportClipRect.top) baseViewportClipRect else baseViewportClipRect.copy(top = clampedTop)
        }
        enforcedTop > fullViewportRect.top + 0.5f -> Rect(fullViewportRect.left, enforcedTop, fullViewportRect.right, fullViewportRect.bottom)
        else -> null
    }
}

internal fun applyClosingViewportTopClip(
    frame: JellyZoomFrame, sourceBoundsInRoot: Rect, sourceVisibleBoundsInRoot: Rect?,
    hostOriginInRoot: Offset, fullViewportRect: Rect, effectiveVisualProgress: Float,
): JellyZoomFrame {
    val alignedClip = resolveAlbumZoomClosingViewportClipRect(
        baseViewportClipRect = frame.viewportClipRect,
        sourceBoundsInHost = Rect(
            sourceBoundsInRoot.left - hostOriginInRoot.x, sourceBoundsInRoot.top - hostOriginInRoot.y,
            sourceBoundsInRoot.right - hostOriginInRoot.x, sourceBoundsInRoot.bottom - hostOriginInRoot.y,
        ),
        sourceVisibleBoundsInHost = sourceVisibleBoundsInRoot?.let { v ->
            Rect(v.left - hostOriginInRoot.x, v.top - hostOriginInRoot.y, v.right - hostOriginInRoot.x, v.bottom - hostOriginInRoot.y)
        },
        fullViewportRect = fullViewportRect, effectiveVisualProgress = effectiveVisualProgress,
    )
    return if (alignedClip == frame.viewportClipRect) frame else frame.copy(viewportClipRect = alignedClip)
}

internal const val BROWSE_BACKDROP_DYNAMIC_CLOSE_OCCLUDED_PROGRESS: Float = 0.85f
internal const val ALBUM_ZOOM_FULL_OCCLUSION_PROGRESS: Float = 0.99f

/**
 * Unified Layer-0 `liquidBackdrop` freeze gate for [AlbumZoomController]: freezes idle dynamic
 * `AlbumDetailScreen` at scroll top (or pending Frame-0 dynamic close), dynamic `CLOSING` full-
 * occlusion window (`p >= 0.85f`), and quiet close tails via [shouldFreezeBrowseBackdropDuringCloseTail].
 */
internal fun shouldFreezeBrowseBackdropForAlbumZoom(
    phase: JellyZoomPhase, hasRetiringFlights: Boolean, isHandingOffToNavPush: Boolean,
    activeDetailIdleDynamicAtTop: Boolean, pendingDynamicCloseDismiss: Boolean = false,
    hasDynamicClosingCard: Boolean, isOffscreenDissolving: Boolean, closeProgress: Float,
    isUserScrolling: Boolean, targetBottomInHostPx: Float, viewportHeightPx: Float, dockExclusionHeightPx: Float,
): Boolean {
    if (isUserScrolling || hasRetiringFlights || isHandingOffToNavPush) return false
    if (phase == JellyZoomPhase.SETTLED && (activeDetailIdleDynamicAtTop || pendingDynamicCloseDismiss)) return true
    if (phase != JellyZoomPhase.CLOSING) return false
    if (hasDynamicClosingCard && !isOffscreenDissolving && closeProgress.isFinite() &&
        closeProgress >= BROWSE_BACKDROP_DYNAMIC_CLOSE_OCCLUDED_PROGRESS
    ) return true
    return shouldFreezeBrowseBackdropDuringCloseTail(
        isClosing = true, closeProgress = closeProgress, isUserScrolling = false,
        targetBottomInHostPx = targetBottomInHostPx, viewportHeightPx = viewportHeightPx, dockExclusionHeightPx = dockExclusionHeightPx,
    )
}

/** Keeps dynamic Layer B parked through `CLOSING` until `clearState()` while preserving static/dissolve unmounts. */
internal fun shouldKeepAlbumDetailMountedDuringClose(
    isClosing: Boolean, isClosingDetailFadeActive: Boolean, hasDynamicClosingCard: Boolean, isOffscreenDissolving: Boolean,
): Boolean = !isClosing || isClosingDetailFadeActive || (hasDynamicClosingCard && !isOffscreenDissolving)

/** Delegates to [computeAlbumZoomUnderlayBlurDp], skipping `mochiBlur` FBO cold-start on 100%-occluded `CLOSING` Frame 0 (`p >= 0.99f`). */
internal fun computeEffectiveAlbumZoomUnderlayBlurDp(
    isActive: Boolean, phase: JellyZoomPhase, isHandingOffToNavPush: Boolean, progress: Float, dissolveAlpha: Float,
    reduceMotion: Boolean, retiringUnderlayFactor: Float = 0f, isOffscreenDissolving: Boolean = false, offsetPx: Offset = Offset.Zero,
): Float {
    val fullyOccludedClosing = isActive && phase == JellyZoomPhase.CLOSING && !isHandingOffToNavPush &&
        !reduceMotion && !isOffscreenDissolving && progress.isFinite() && progress >= ALBUM_ZOOM_FULL_OCCLUSION_PROGRESS &&
        dissolveAlpha.isFinite() && dissolveAlpha >= ALBUM_ZOOM_FULL_OCCLUSION_PROGRESS &&
        (!retiringUnderlayFactor.isFinite() || retiringUnderlayFactor <= 0.001f) &&
        offsetPx.x.isFinite() && offsetPx.y.isFinite() && abs(offsetPx.x) <= 0.5f && abs(offsetPx.y) <= 0.5f
    return if (fullyOccludedClosing) 0f else computeAlbumZoomUnderlayBlurDp(
        isActive, phase, isHandingOffToNavPush, progress, dissolveAlpha, reduceMotion, retiringUnderlayFactor,
    )
}
