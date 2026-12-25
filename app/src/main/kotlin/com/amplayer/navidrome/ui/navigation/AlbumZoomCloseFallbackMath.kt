package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

internal const val ALBUM_ZOOM_SAFE_MIN_VISIBLE_FRACTION: Float = 0.35f
internal const val ALBUM_ZOOM_SAFE_MIN_VISIBLE_DP: Float = 36f
internal const val ALBUM_ZOOM_FALLBACK_CENTER_SCALE: Float = 0.72f

@Immutable
internal data class AlbumZoomLiveAnchorSnapshot(
    val boundsInRoot: Rect,
    val visibleBoundsInRoot: Rect?,
)

/**
 * Returns `true` when the live source anchor remains visibly inside the unobstructed safe viewport
 * (not scrolled offscreen and not pushed behind the MiniPlayer / Bottom Dock chrome).
 */
internal fun isAlbumZoomAnchorInSafeViewport(
    boundsInRoot: Rect,
    visibleBoundsInRoot: Rect?,
    hostOriginInRoot: Offset,
    hostViewportSize: Size,
    bottomChromeExclusionPx: Float,
    densityPxPerDp: Float = 1f,
): Boolean {
    if (
        boundsInRoot.isEmpty ||
        !boundsInRoot.left.isFinite() ||
        !boundsInRoot.top.isFinite() ||
        !boundsInRoot.right.isFinite() ||
        !boundsInRoot.bottom.isFinite()
    ) {
        return false
    }
    val vw = hostViewportSize.width
    val vh = hostViewportSize.height
    if (!vw.isFinite() || !vh.isFinite() || vw <= 1f || vh <= 1f) {
        return true
    }
    val safeLeft = hostOriginInRoot.x
    val safeRight = safeLeft + vw
    val safeTop = hostOriginInRoot.y
    val clampedBottomExclusion = if (bottomChromeExclusionPx.isFinite()) {
        bottomChromeExclusionPx.coerceIn(0f, vh * 0.65f)
    } else {
        0f
    }
    val safeBottom = safeTop + vh - clampedBottomExclusion

    val effectiveBounds = visibleBoundsInRoot?.takeIf {
        !it.isEmpty &&
            it.left.isFinite() &&
            it.top.isFinite() &&
            it.right.isFinite() &&
            it.bottom.isFinite()
    } ?: boundsInRoot

    val overlapW = minOf(effectiveBounds.right, safeRight) - maxOf(effectiveBounds.left, safeLeft)
    val overlapH = minOf(effectiveBounds.bottom, safeBottom) - maxOf(effectiveBounds.top, safeTop)
    if (overlapW <= 1f || overlapH <= 1f) {
        return false
    }
    if (clampedBottomExclusion > 1f) {
        val dp = if (densityPxPerDp.isFinite() && densityPxPerDp > 0f) densityPxPerDp else 1f
        val minVisibleH = minOf(
            boundsInRoot.height.coerceAtLeast(1f) * ALBUM_ZOOM_SAFE_MIN_VISIBLE_FRACTION,
            ALBUM_ZOOM_SAFE_MIN_VISIBLE_DP * dp,
        )
        if (overlapH < minVisibleH || boundsInRoot.center.y > safeBottom) {
            return false
        }
    }
    return true
}

/**
 * Computes a centered root-space dismiss target inside the safe viewport so an [AlbumZoom] whose
 * source card moved behind the bottom dock or offscreen scales down and fades in place instead of
 * flying into the bottom dock.
 */
internal fun computeCenteredFallbackCloseAnchorRect(
    hostOriginInRoot: Offset,
    hostViewportSize: Size,
    heroRectInHost: Rect,
    bottomChromeExclusionPx: Float,
    fallbackSourceBoundsInRoot: Rect,
): Rect {
    val vw = hostViewportSize.width
    val vh = hostViewportSize.height
    if (!vw.isFinite() || !vh.isFinite() || vw <= 1f || vh <= 1f) {
        return fallbackSourceBoundsInRoot
    }
    val clampedBottomExclusion = if (bottomChromeExclusionPx.isFinite()) {
        bottomChromeExclusionPx.coerceIn(0f, vh * 0.65f)
    } else {
        0f
    }
    val safeH = (vh - clampedBottomExclusion).coerceAtLeast(1f)
    val baseW = heroRectInHost.width.takeIf { it.isFinite() && it > 1f }
        ?: fallbackSourceBoundsInRoot.width.takeIf { it.isFinite() && it > 1f }
        ?: (vw * 0.60f)
    val baseH = heroRectInHost.height.takeIf { it.isFinite() && it > 1f }
        ?: fallbackSourceBoundsInRoot.height.takeIf { it.isFinite() && it > 1f }
        ?: baseW
    val targetW = (baseW * ALBUM_ZOOM_FALLBACK_CENTER_SCALE).coerceIn(1f, vw * 0.85f)
    val targetH = (baseH * ALBUM_ZOOM_FALLBACK_CENTER_SCALE).coerceIn(1f, safeH * 0.85f)
    val cx = hostOriginInRoot.x + vw * 0.5f
    val desiredCenterY = if (!heroRectInHost.isEmpty && heroRectInHost.center.y.isFinite()) {
        hostOriginInRoot.y + heroRectInHost.center.y
    } else {
        hostOriginInRoot.y + safeH * 0.44f
    }
    val minCenterY = hostOriginInRoot.y + targetH * 0.5f
    val maxCenterY = (hostOriginInRoot.y + safeH - targetH * 0.5f).coerceAtLeast(minCenterY)
    val cy = desiredCenterY.coerceIn(minCenterY, maxCenterY)
    return Rect(
        left = cx - targetW * 0.5f,
        top = cy - targetH * 0.5f,
        right = cx + targetW * 0.5f,
        bottom = cy + targetH * 0.5f,
    )
}
