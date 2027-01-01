package com.amplayer.navidrome.ui.artwork

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp as lerpFloat
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase

internal const val DRAG_DEFER_MIN_DECODER_POSITION_MS: Long = 120L
internal const val COLD_WARM_CAPTURE_MIN_HANDOFF_PROGRESS: Float = 0.25f
internal const val MAX_WARM_POSTER_CAPTURE_ATTEMPTS: Int = 3
internal const val WARM_POSTER_CAPTURE_RETRY_DELAY_MS: Long = 180L
internal const val COLD_WARM_HANDOFF_WAIT_MAX_FRAMES: Int = 45

@Immutable
internal data class ColdBloomClipMetrics(val shouldClip: Boolean, val bottomPx: Float, val bottomCornerRadiusPx: Float)

@Immutable
internal data class ColdBloomTallCardShape(val bottomPx: Float, val bottomCornerRadiusPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width.coerceAtLeast(1f); val fullH = size.height.coerceAtLeast(1f)
        val h = bottomPx.coerceIn(1f, fullH); val r = bottomCornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return if (r <= 0.5f && h >= fullH - 0.5f) Outline.Rectangle(Rect(0f, 0f, w, fullH))
        else Outline.Rounded(RoundRect(0f, 0f, w, h, CornerRadius.Zero, CornerRadius.Zero, CornerRadius(r, r), CornerRadius(r, r)))
    }
}

/** Pure clip envelope for cold dynamic bloom: keeps `y = 0` & sides flush while expanding downward. */
internal fun computeColdBloomClipMetrics(
    isCachedHit: Boolean, handoffProgress: Float, stageHeightPx: Float, viewportHeightPx: Float, densityPxPerDp: Float,
): ColdBloomClipMetrics {
    val safeH = if (viewportHeightPx.isFinite()) viewportHeightPx.coerceAtLeast(1f) else 1f
    if (isCachedHit) return ColdBloomClipMetrics(false, safeH, 0f)
    val t = if (handoffProgress.isFinite()) handoffProgress.coerceIn(0f, 1f) else 0f
    if (t <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || t >= AnimatedArtworkTransitionMath.COMPLETE_THRESHOLD) return ColdBloomClipMetrics(false, safeH, 0f)
    val eased = AnimatedArtworkTransitionMath.smoothstep(t)
    val startBottom = maxOf(if (stageHeightPx.isFinite()) stageHeightPx.coerceAtLeast(1f) else safeH * 0.60f, safeH * 0.68f).coerceIn(1f, safeH)
    val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
    return ColdBloomClipMetrics(shouldClip = true, bottomPx = lerpFloat(startBottom, safeH, eased), bottomCornerRadiusPx = (28f * dp) * (1f - eased))
}

/** Resolves Layer C's shared cover rect (static `artworkRect`, top-anchored on dynamic `OPENING`, full `containerRect` on dynamic `CLOSING`). */
internal fun resolveAlbumZoomSharedArtworkRect(
    frame: JellyZoomFrame, sourceBoundsInRoot: Rect, dynamicBlend: Float, phase: JellyZoomPhase,
): Rect {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || (phase != JellyZoomPhase.OPENING && phase != JellyZoomPhase.CLOSING)) return frame.artworkRect
    val c = frame.containerRect
    val targetRect = if (phase == JellyZoomPhase.CLOSING) c else {
        val srcAspect = (sourceBoundsInRoot.height.coerceAtLeast(1f) / sourceBoundsInRoot.width.coerceAtLeast(1f)).coerceIn(0.5f, 1.6f)
        Rect(c.left, c.top, c.right, c.top + minOf(c.height, c.width * srcAspect).coerceAtLeast(1f))
    }
    val t = AnimatedArtworkTransitionMath.smoothstep(blend)
    return if (t >= 0.999f) targetRect else Rect(
        lerpFloat(frame.artworkRect.left, targetRect.left, t), lerpFloat(frame.artworkRect.top, targetRect.top, t),
        lerpFloat(frame.artworkRect.right, targetRect.right, t), lerpFloat(frame.artworkRect.bottom, targetRect.bottom, t),
    )
}

/** Resolves Layer C's shared cover corner radius in px matching [resolveAlbumZoomSharedArtworkRect]. */
internal fun resolveAlbumZoomSharedArtworkCornerPx(
    frame: JellyZoomFrame, densityPxPerDp: Float, dynamicBlend: Float, phase: JellyZoomPhase,
): Float {
    val dp = if (densityPxPerDp.isFinite()) densityPxPerDp.coerceAtLeast(1f) else 1f
    val basePx = (if (frame.artworkCornerDp.isFinite()) frame.artworkCornerDp.coerceAtLeast(0f) else 0f) * dp
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || (phase != JellyZoomPhase.OPENING && phase != JellyZoomPhase.CLOSING)) return basePx
    val containerPx = if (frame.containerCornerRadiusPx.isFinite()) frame.containerCornerRadiusPx.coerceAtLeast(0f) else basePx
    return lerpFloat(basePx, containerPx, AnimatedArtworkTransitionMath.smoothstep(blend))
}

/**
 * Interpolates [staticBackdrop] toward the animated melt stable backdrop in exact lockstep with
 * `handoffProgress` (`t ∈ [0, 1]`), returning [staticBackdrop] untouched when `t == 0f`.
 */
internal fun resolveAlbumBackdropWithAnimatedHandoff(
    staticBackdrop: AlbumBackdropPalette, pageState: AnimatedArtworkPageState,
): AlbumBackdropPalette {
    val meltSpec = pageState.albumMeltSpec ?: return staticBackdrop
    val blend = pageState.snapshot.inkPolarityBlendProgress
    if (blend <= 0.002f) return staticBackdrop
    val blendedBg = lerp(staticBackdrop.backgroundColor, meltSpec.stableBackdropColor, blend)
    val meltTone = HctColorMath.argbToHct(meltSpec.stableBackdropColor.toArgb()).tone.toFloat()
    return staticBackdrop.copy(
        backgroundColor = blendedBg, isLightBackdrop = if (blend >= 0.50f) meltSpec.isLightBackdrop else staticBackdrop.isLightBackdrop,
        tone = staticBackdrop.tone + (meltTone - staticBackdrop.tone) * blend,
    )
}

/** Resolves the dynamic artwork blend published to [AlbumZoomController], gating to `0f` once hero clears off-screen. */
internal fun resolvePublishedDynamicArtworkBlend(
    stageClearedOffScreen: Boolean, isCachedHit: Boolean, hasRenderableDynamicFrame: Boolean,
    isOpening: Boolean, backgroundBlendProgress: Float,
): Float {
    if (stageClearedOffScreen) return 0f
    return when {
        isCachedHit && hasRenderableDynamicFrame -> 1f
        !hasRenderableDynamicFrame && isOpening -> 0f
        else -> if (backgroundBlendProgress.isFinite()) backgroundBlendProgress.coerceIn(0f, 1f) else 0f
    }
}

/** Defers `AndroidView(FeatheredAnimatedArtworkView)` inflation until `SETTLED` (or non-zoom entry), then keeps it mounted. */
internal fun shouldMountAlbumDetailLiveTextureStage(
    hasMountedLiveTexture: Boolean,
    isOpening: Boolean,
    isDragging: Boolean,
    isClosing: Boolean,
): Boolean = hasMountedLiveTexture || (!isOpening && !isDragging && !isClosing)

/** Waits until cold bloom reaches `>= 25%` (or warm hit) before initial warm-poster `TextureView.getBitmap()` readback. */
internal fun shouldAttemptColdWarmPosterCapture(
    isCachedHit: Boolean,
    handoffProgress: Float,
): Boolean = isCachedHit || (handoffProgress.isFinite() && handoffProgress >= COLD_WARM_CAPTURE_MIN_HANDOFF_PROGRESS)

@Immutable
internal data class AlbumDetailFrozenFrameResolution<T>(val activeFrozenFrame: T?, val shouldShowFrozenFrame: Boolean)

/**
 * Pure Album Detail frozen-frame selector with bounded 3-tier drag fallback (BUG-05 + NEW-01),
 * top-priority matching [playerHandoffFrame] on Player -> Album exposure / `OCCLUSION_RECOVERY`,
 * last-resort [staticCoverFallback] (Issue 1 MTK zero-blank guarantee), and fresh-paused priority
 * over stale `closingControllerFrame` during `CLOSING` (Issue 4).
 */
internal fun <T> resolveAlbumDetailFrozenFrameState(
    displayFrameRole: AnimatedArtworkDisplayFrameRole, isClosing: Boolean, isDragging: Boolean,
    shouldRenderDynamicLayer: Boolean, isDecoderFirstFrameLive: Boolean, shouldDecodeNow: Boolean,
    hasFreshPausedFrame: Boolean, immediateCaptured: T?, closingControllerFrame: T?,
    cachedHandoffFrame: T?, pausedCurrentFrame: T?, firstFramePoster: T?,
    hasCommittedLiveFrame: Boolean = isDecoderFirstFrameLive, dragCaptureExhausted: Boolean = false,
    decoderCurrentPositionMs: Long = Long.MAX_VALUE,
    staticCoverFallback: T? = null,
    playerHandoffFrame: T? = null,
): AlbumDetailFrozenFrameResolution<T> {
    val freshPaused = immediateCaptured ?: pausedCurrentFrame?.takeIf { hasFreshPausedFrame }
    val dragFallback = pausedCurrentFrame ?: closingControllerFrame ?: cachedHandoffFrame ?: firstFramePoster ?: staticCoverFallback
    val deferFrozenDuringDrag = isDragging && !isClosing && freshPaused == null &&
        isDecoderFirstFrameLive && hasCommittedLiveFrame && !dragCaptureExhausted &&
        decoderCurrentPositionMs > DRAG_DEFER_MIN_DECODER_POSITION_MS
    val active = when {
        displayFrameRole == AnimatedArtworkDisplayFrameRole.FIRST_FRAME && !isClosing && !isDragging ->
            firstFramePoster ?: pausedCurrentFrame ?: staticCoverFallback
        isDragging && !isClosing ->
            freshPaused ?: if (deferFrozenDuringDrag) null else dragFallback
        playerHandoffFrame != null && !isClosing ->
            playerHandoffFrame
        else ->
            freshPaused ?: closingControllerFrame?.takeIf { isClosing } ?: cachedHandoffFrame ?: pausedCurrentFrame ?: firstFramePoster ?: staticCoverFallback
    }
    val showFrozen = !deferFrozenDuringDrag && active != null && shouldRenderDynamicLayer &&
        (isClosing || isDragging || !isDecoderFirstFrameLive || !hasCommittedLiveFrame || !shouldDecodeNow)
    return AlbumDetailFrozenFrameResolution(activeFrozenFrame = active, shouldShowFrozenFrame = showFrozen)
}
