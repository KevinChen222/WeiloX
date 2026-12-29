package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.jelly.JellyZoomFrame

internal const val DYNAMIC_CLOSE_TALL_OUT_START_OPEN_PROGRESS: Float = 0.26f
internal const val DYNAMIC_CLOSE_TALL_OUT_END_OPEN_PROGRESS: Float = 0.14f
internal const val DYNAMIC_CLOSE_COVER_IN_START_OPEN_PROGRESS: Float = 0.22f
internal const val DYNAMIC_CLOSE_COVER_IN_END_OPEN_PROGRESS: Float = 0.12f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_START_OPEN_PROGRESS: Float = 0.94f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_END_OPEN_PROGRESS: Float = 0.72f
internal const val CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS: Float = 0.40f
internal const val CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS: Float = 0.60f

/**
 * Tightened C0 tall-card exit alpha during dynamic `CLOSING` (`0.26 -> 0.14`) so the overlap
 * with C2 (`0.22 -> 0.12`) stays within 2–3 frames without any transparency dip.
 */
internal fun computeAlbumZoomDynamicTallCardAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
): Float {
    if (!isClosing) {
        return AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(
            openProgress = openProgress,
            dynamicBlend = dynamicBlend,
            isOpening = isOpening,
            isDraggingOrCanceling = isDraggingOrCanceling,
            isClosing = false,
        )
    }
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 0f
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val t = ((p - DYNAMIC_CLOSE_TALL_OUT_END_OPEN_PROGRESS) /
        (DYNAMIC_CLOSE_TALL_OUT_START_OPEN_PROGRESS - DYNAMIC_CLOSE_TALL_OUT_END_OPEN_PROGRESS)).coerceIn(0f, 1f)
    val tallAlpha = 1f - (1f - t) * (1f - t)
    return (AnimatedArtworkTransitionMath.smoothstep(blend) * tallAlpha).coerceIn(0f, 1f)
}

/**
 * Tightened C2 1:1 shared-cover take-over alpha during dynamic `CLOSING` (`0.22 -> 0.12`) so
 * the handoff from C0 (`0.26 -> 0.14`) finishes within 2–3 frames with zero triple-layer ghosting.
 */
internal fun computeAlbumZoomDynamicSharedCoverAlpha(
    openProgress: Float,
    dynamicBlend: Float,
    isOpening: Boolean,
    isDraggingOrCanceling: Boolean,
    isClosing: Boolean,
): Float {
    if (!isClosing) {
        return AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(
            openProgress = openProgress,
            dynamicBlend = dynamicBlend,
            isOpening = isOpening,
            isDraggingOrCanceling = isDraggingOrCanceling,
            isClosing = false,
        )
    }
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return 1f
    val p = if (openProgress.isFinite()) openProgress.coerceIn(0f, 1f) else 0f
    val u = ((DYNAMIC_CLOSE_COVER_IN_START_OPEN_PROGRESS - p) /
        (DYNAMIC_CLOSE_COVER_IN_START_OPEN_PROGRESS - DYNAMIC_CLOSE_COVER_IN_END_OPEN_PROGRESS)).coerceIn(0f, 1f)
    val squareAlpha = 1f - (1f - u) * (1f - u)
    return (1f - AnimatedArtworkTransitionMath.smoothstep(blend) * (1f - squareAlpha)).coerceIn(0f, 1f)
}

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
