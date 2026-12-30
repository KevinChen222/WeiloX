package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.jelly.JellyZoomFrame

internal const val DYNAMIC_CLOSE_TALL_OUT_START_OPEN_PROGRESS: Float = 0.76f
internal const val DYNAMIC_CLOSE_TALL_OUT_END_OPEN_PROGRESS: Float = 0.46f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_START_OPEN_PROGRESS: Float = 0.94f
internal const val DYNAMIC_CLOSE_DETAIL_FADE_END_OPEN_PROGRESS: Float = 0.72f
internal const val CLOSING_VIEWPORT_TOP_LOCK_END_PROGRESS: Float = 0.40f
internal const val CLOSING_VIEWPORT_TOP_RAMP_START_PROGRESS: Float = 0.60f

/**
 * True while `AlbumZoomTransitionHost` is in dynamic-artwork `CLOSING` mode (valid dynamic blend
 * above `VISIBLE_THRESHOLD` with a captured dynamic frame bitmap).
 */
internal fun isAlbumZoomDynamicClosingActive(
    isClosing: Boolean,
    dynamicBlend: Float,
    hasDynamicFrame: Boolean,
): Boolean = isClosing &&
    hasDynamicFrame &&
    dynamicBlend.isFinite() &&
    dynamicBlend > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD

/**
 * Keeps parked Layer B (`AlbumDetailScreen` at `zIndex = -1f`) mounted throughout dynamic `CLOSING`
 * until landing `clearState()` so `TextureView` destruction and `releaseOwner(ALBUM)` never cause a
 * mid-flight 1-frame stall at `p = 0.24f` (the `ALBUM` decoder is already paused on `isExiting`).
 */
internal fun shouldKeepAlbumZoomDetailMounted(
    isClosing: Boolean,
    isClosingDetailFadeActive: Boolean,
    dynamicBlend: Float,
    hasDynamicFrame: Boolean,
): Boolean = !isClosing ||
    isClosingDetailFadeActive ||
    isAlbumZoomDynamicClosingActive(isClosing, dynamicBlend, hasDynamicFrame)

/**
 * Resolves Layer C's C2 static-cover rect during dynamic `CLOSING`: fills and shares
 * [JellyZoomFrame.containerRect] (`ContentScale.Crop`) inside the same parent
 * `AnalyticZoomCardShape` clip as C0, eliminating the 1:1 `topAnchored` H/W cliff, bottom-edge
 * upward rebound, and double-rounded-corner edge artifact.
 */
internal fun resolveAlbumZoomDynamicClosingCoverRect(
    frame: JellyZoomFrame,
    dynamicBlend: Float,
    isClosing: Boolean = true,
): Rect {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (!isClosing || blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD) return frame.artworkRect
    return frame.containerRect
}

/**
 * One-way C0 tall-card fade-out during dynamic `CLOSING` (`0.76 -> 0.46`) above the 100% opaque
 * C2 static-cover backing so combined opacity stays identically `1.0f` across the entire flight.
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
    val tallAlpha = AnimatedArtworkTransitionMath.smoothstep(t)
    return (AnimatedArtworkTransitionMath.smoothstep(blend) * tallAlpha).coerceIn(0f, 1f)
}

/**
 * One-way opaque C2 static-cover backing during dynamic `CLOSING`: returns `1f` directly beneath
 * the fading C0 tall card so `1 - (1 - tallAlpha) * (1 - sharedCoverAlpha) == 1.0f` everywhere
 * (eliminating V-shaped luminance dips and background text bleed-through).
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
    return 1f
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
