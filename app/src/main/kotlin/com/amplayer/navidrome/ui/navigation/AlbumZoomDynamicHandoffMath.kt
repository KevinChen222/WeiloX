package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.jelly.JellyZoomFrame

internal const val DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS: Float = 0.92f
internal const val DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS: Float = 0.48f
internal const val DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS: Float = 0.76f
internal const val DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS: Float = 0.26f
internal const val DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS: Float = 0.08f
internal const val DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS: Float = 0.46f
internal const val DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS: Float = 0.16f
internal const val DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS: Float = 0.56f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_START_OPEN_PROGRESS: Float = 0.94f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_END_OPEN_PROGRESS: Float = 0.72f
internal const val CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS: Float = 0.40f
internal const val CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS: Float = 0.60f

/**
 * Decoupled UI-02 opaque-base handoff channels for `AlbumZoomTransitionHost`:
 * - Bottom C2 (`sharedCoverAlpha`) stays `1.0f` throughout dynamic `CLOSING` and `OPENING`,
 *   mathematically guaranteeing `combinedCoverOpacity == 1.0f` (zero see-through cutouts).
 * - Top C0 dark melt tail (`meltOverlayAlpha`) clears early on `CLOSING` (`0.92 -> 0.48`) and
 *   enters cleanly on `OPENING` (`0.16 -> 0.56`).
 * - Top C0 frozen dynamic frame (`dynamicFrameAlpha`) dissolves over a wide smoothstep window on
 *   `CLOSING` (`0.76 -> 0.26`, leaving `p < 0.26` 100% pure 1:1 static) and enters smoothly on
 *   `OPENING` (`0.08 -> 0.46`).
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
    return when {
        isClosing -> {
            val meltT = smoothWindow(
                value = p,
                lowZero = DYNAMIC_CLOSE_MELT_OUT_END_OPEN_PROGRESS,
                highOne = DYNAMIC_CLOSE_MELT_OUT_START_OPEN_PROGRESS,
            )
            val frameT = smoothWindow(
                value = p,
                lowZero = DYNAMIC_CLOSE_FRAME_OUT_END_OPEN_PROGRESS,
                highOne = DYNAMIC_CLOSE_FRAME_OUT_START_OPEN_PROGRESS,
            )
            AlbumZoomDynamicHandoffAlphas(
                sharedCoverAlpha = 1f,
                dynamicFrameAlpha = (blendWeight * frameT).coerceIn(0f, 1f),
                meltOverlayAlpha = (blendWeight * meltT).coerceIn(0f, 1f),
            )
        }
        isDraggingOrCanceling -> AlbumZoomDynamicHandoffAlphas(
            sharedCoverAlpha = (1f - blendWeight).coerceIn(0f, 1f),
            dynamicFrameAlpha = blendWeight,
            meltOverlayAlpha = blendWeight,
        )
        isOpening -> {
            val frameT = smoothWindow(
                value = p,
                lowZero = DYNAMIC_OPEN_FRAME_IN_START_OPEN_PROGRESS,
                highOne = DYNAMIC_OPEN_FRAME_IN_END_OPEN_PROGRESS,
            )
            val meltT = smoothWindow(
                value = p,
                lowZero = DYNAMIC_OPEN_MELT_IN_START_OPEN_PROGRESS,
                highOne = DYNAMIC_OPEN_MELT_IN_END_OPEN_PROGRESS,
            )
            AlbumZoomDynamicHandoffAlphas(
                sharedCoverAlpha = 1f,
                dynamicFrameAlpha = (blendWeight * frameT).coerceIn(0f, 1f),
                meltOverlayAlpha = (blendWeight * meltT).coerceIn(0f, 1f),
            )
        }
        else -> AlbumZoomDynamicHandoffAlphas(
            sharedCoverAlpha = 1f,
            dynamicFrameAlpha = blendWeight,
            meltOverlayAlpha = blendWeight,
        )
    }
}

private fun smoothWindow(value: Float, lowZero: Float, highOne: Float): Float {
    if (highOne <= lowZero) return if (value >= highOne) 1f else 0f
    return AnimatedArtworkTransitionMath.smoothstep(((value - lowZero) / (highOne - lowZero)).coerceIn(0f, 1f))
}

/**
 * Top C0 frozen dynamic frame alpha (`CLOSING`: smoothstep `1 -> 0` over `0.76 -> 0.26`;
 * `OPENING`: smoothstep `0 -> 1` over `0.08 -> 0.46`).
 */
internal fun computeAlbumZoomDynamicTallCardAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
): Float = evaluateAlbumZoomDynamicHandoff(
    openProgress = openProgress,
    dynamicBlend = dynamicBlend,
    isOpening = isOpening,
    isDraggingOrCanceling = isDraggingOrCanceling,
    isClosing = isClosing,
).dynamicFrameAlpha

/**
 * Bottom C2 1:1 static artwork alpha: remains `1.0f` opaque throughout dynamic `CLOSING` and
 * `OPENING` so SrcOver compositing under C0 guarantees `alphaTotal == 1.0f` everywhere.
 */
internal fun computeAlbumZoomDynamicSharedCoverAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
): Float = evaluateAlbumZoomDynamicHandoff(
    openProgress = openProgress,
    dynamicBlend = dynamicBlend,
    isOpening = isOpening,
    isDraggingOrCanceling = isDraggingOrCanceling,
    isClosing = isClosing,
).sharedCoverAlpha

/**
 * Top C0 dark melt gradient overlay alpha (`CLOSING`: smoothstep `1 -> 0` early over `0.92 -> 0.48`;
 * `OPENING`: smoothstep `0 -> 1` over `0.16 -> 0.56`).
 */
internal fun computeAlbumZoomDynamicMeltOverlayAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
): Float = evaluateAlbumZoomDynamicHandoff(
    openProgress = openProgress,
    dynamicBlend = dynamicBlend,
    isOpening = isOpening,
    isDraggingOrCanceling = isDraggingOrCanceling,
    isClosing = isClosing,
).meltOverlayAlpha

/**
 * Accelerates C1 (`closingDetailLayer`) convergence in dynamic closing mode (`0.94 -> 0.72`) so
 * recorded detail content clears well before the C0 -> C2 cover handoff.
 */
internal fun computeAlbumZoomDynamicClosingDetailAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    baseDetailAlpha: Float,
): Float {
    val safeBase = if (baseDetailAlpha.isFinite()) baseDetailAlpha.coerceIn(0f, 1f) else 0f
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || safeBase <= 0f) return safeBase
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val fastGate = AnimatedArtworkTransitionMath.smoothstep(
        ((p - DYNAMIC_CLOSE_DETAIL_FADE_END_OPEN_PROGRESS) /
            (DYNAMIC_CLOSE_DETAIL_FADE_START_OPEN_PROGRESS - DYNAMIC_CLOSE_DETAIL_FADE_END_OPEN_PROGRESS)).coerceIn(0f, 1f),
    )
    val blendWeight = AnimatedArtworkTransitionMath.smoothstep(blend)
    val multiplier = 1f + (fastGate - 1f) * blendWeight
    return (safeBase * multiplier).coerceIn(0f, 1f)
}

/**
 * Keeps `viewportClipRect.top` strictly aligned with the target grid viewport's top edge during
 * `CLOSING` (locked for `effectiveVisualProgress <= 0.40f` with a smooth `0.60 -> 0.40` entry
 * ramp) so the shrinking card never protrudes over headers like "最近播放".
 */
internal fun resolveAlbumZoomClosingViewportClipRect(
    baseViewportClipRect: Rect?,
    sourceBoundsInHost: Rect,
    sourceVisibleBoundsInHost: Rect?,
    fullViewportRect: Rect,
    effectiveVisualProgress: Float,
): Rect? {
    val visibleTop = sourceVisibleBoundsInHost
        ?.takeIf { !it.isEmpty && it.top.isFinite() && sourceBoundsInHost.top.isFinite() && it.top > sourceBoundsInHost.top + 1f }
        ?.top
        ?.coerceIn(fullViewportRect.top, fullViewportRect.bottom)
        ?: return baseViewportClipRect

    val p = if (effectiveVisualProgress.isFinite()) effectiveVisualProgress.coerceIn(0f, 1f) else 0f
    val enforcedTop = when {
        p <= CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS -> visibleTop
        p >= CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS -> fullViewportRect.top
        else -> {
            val t = AnimatedArtworkTransitionMath.smoothstep(
                (p - CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS) /
                    (CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS - CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS),
            )
            visibleTop + (fullViewportRect.top - visibleTop) * t
        }
    }
    return when {
        baseViewportClipRect != null -> {
            val clampedTop = maxOf(baseViewportClipRect.top, enforcedTop).coerceAtMost(baseViewportClipRect.bottom)
            if (clampedTop == baseViewportClipRect.top) baseViewportClipRect
            else baseViewportClipRect.copy(top = clampedTop)
        }
        enforcedTop > fullViewportRect.top + 0.5f -> Rect(
            left = fullViewportRect.left,
            top = enforcedTop,
            right = fullViewportRect.right,
            bottom = fullViewportRect.bottom,
        )
        else -> null
    }
}

internal fun applyClosingViewportTopClip(
    frame: JellyZoomFrame,
    sourceBoundsInRoot: Rect,
    sourceVisibleBoundsInRoot: Rect?,
    hostOriginInRoot: Offset,
    fullViewportRect: Rect,
    effectiveVisualProgress: Float,
): JellyZoomFrame {
    val alignedClip = resolveAlbumZoomClosingViewportClipRect(
        baseViewportClipRect = frame.viewportClipRect,
        sourceBoundsInHost = Rect(
            left = sourceBoundsInRoot.left - hostOriginInRoot.x,
            top = sourceBoundsInRoot.top - hostOriginInRoot.y,
            right = sourceBoundsInRoot.right - hostOriginInRoot.x,
            bottom = sourceBoundsInRoot.bottom - hostOriginInRoot.y,
        ),
        sourceVisibleBoundsInHost = sourceVisibleBoundsInRoot?.let { v ->
            Rect(
                left = v.left - hostOriginInRoot.x,
                top = v.top - hostOriginInRoot.y,
                right = v.right - hostOriginInRoot.x,
                bottom = v.bottom - hostOriginInRoot.y,
            )
        },
        fullViewportRect = fullViewportRect,
        effectiveVisualProgress = effectiveVisualProgress,
    )
    return if (alignedClip == frame.viewportClipRect) frame else frame.copy(viewportClipRect = alignedClip)
}
