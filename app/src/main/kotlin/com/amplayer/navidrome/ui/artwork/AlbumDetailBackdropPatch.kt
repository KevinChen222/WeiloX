package com.amplayer.navidrome.ui.artwork

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import kotlin.math.roundToInt

/**
 * Pure invalidation epoch for `AlbumDetailScreen`'s top-band `activeGlassBackdrop` patch:
 * - Returns `0` when Layer A is not suppressed (`SETTLED`, static albums, un-suppressed opening).
 * - Returns a deterministic non-zero positive `Int` bound to the active frozen frame identity and
 *   backdrop color whenever Layer A is suppressed (`DRAGGING` / `CANCELING` / `CLOSING` / early
 *   hot-cache `OPENING`), guaranteeing exactly 1 offscreen top-band re-record on suppression entry,
 *   frame/theme update, and 1 clean live re-record on suppression exit (`CANCELING -> SETTLED`).
 */
internal fun computeAlbumDetailBackdropPatchEpoch(
    isDynamicBackingSuppressed: Boolean,
    activeDynamicFrameIdentity: Int,
    backdropColorArgb: Int = 0,
): Int {
    if (!isDynamicBackingSuppressed) return 0
    val mixed = (activeDynamicFrameIdentity * 31) xor backdropColorArgb
    val positive = mixed and 0x7FFFFFFF
    return if (positive == 0) 1 else positive
}

@Immutable
internal data class SuppressedDynamicBackdropFramePlacement(
    val stageHeightPx: Float,
    val stageVisibleBottomPx: Float,
    val dstLeftPx: Float,
    val dstTopPx: Float,
    val dstWidthPx: Float,
    val dstHeightPx: Float,
)

/**
 * Pure geometry solver aligning the patched frozen dynamic frame inside `activeGlassBackdrop`'s
 * offscreen top band 1:1 with `AlbumDetailAnimatedArtworkBackdropLayer` (trimmed center-crop
 * overscan + scroll-locked upward translation).
 */
internal fun computeSuppressedDynamicBackdropFramePlacement(
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    bitmapWidth: Int,
    bitmapHeight: Int,
    videoAspectRatio: Float?,
    edgeMargins: VideoEdgeMargins,
    scrollOffsetPx: Float = 0f,
): SuppressedDynamicBackdropFramePlacement? {
    if (
        !viewportWidthPx.isFinite() || !viewportHeightPx.isFinite() ||
        viewportWidthPx <= 1f || viewportHeightPx <= 1f ||
        bitmapWidth <= 0 || bitmapHeight <= 0
    ) {
        return null
    }
    val viewportAspect = viewportWidthPx / viewportHeightPx
    val effectiveRatio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f }
        ?: (bitmapWidth.toFloat() / bitmapHeight.toFloat())
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = effectiveRatio,
        viewportAspectRatio = viewportAspect,
        isNowPlaying = false,
    )
    val stageHeightPx = (viewportHeightPx * stageFraction).coerceAtLeast(1f)
    val scrollTranslationPx = computeAlbumDetailStageScrollTranslationPx(scrollOffsetPx, stageHeightPx)
    val stageVisibleBottomPx = stageHeightPx - scrollTranslationPx
    if (stageVisibleBottomPx <= 0.5f) return null
    val trim = AnimatedArtworkTopBorderDetector.computeTrimmedCenterCropTransform(
        viewWidth = viewportWidthPx.roundToInt(),
        viewHeight = stageHeightPx.roundToInt(),
        videoAspectRatio = effectiveRatio,
        margins = edgeMargins,
    )
    val dstWidthPx = (viewportWidthPx * trim.scaleX).coerceAtLeast(1f)
    val dstHeightPx = (stageHeightPx * trim.scaleY).coerceAtLeast(1f)
    val dstLeftPx = viewportWidthPx * 0.5f * (1f - trim.scaleX)
    val dstTopPx = stageHeightPx * 0.5f * (1f - trim.scaleY) + trim.translateYPx - scrollTranslationPx
    return SuppressedDynamicBackdropFramePlacement(
        stageHeightPx = stageHeightPx,
        stageVisibleBottomPx = stageVisibleBottomPx,
        dstLeftPx = dstLeftPx,
        dstTopPx = dstTopPx,
        dstWidthPx = dstWidthPx,
        dstHeightPx = dstHeightPx,
    )
}

/**
 * Draws an opaque solid [backdropColor] (`sampled.a == 1.0`), accurately top-aligned
 * [dynamicFrameBitmap], and matching bright-cover status-bar protective scrim strictly into
 * `activeGlassBackdrop`'s height-capped offscreen top band while Layer A is suppressed on the
 * main screen (zero main-screen double-blending, 1:1 luminance continuity across drag/rebound/settle).
 */
internal fun DrawScope.drawSuppressedDynamicBackdropTopBand(
    backdropColor: Color,
    dynamicFrameBitmap: ImageBitmap?,
    edgeMargins: VideoEdgeMargins,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    videoAspectRatio: Float? = null,
    scrollOffsetPx: Float = 0f,
    dynamicArtworkAlpha: Float = 1f,
    edgeSample: AnimatedArtworkEdgeSample? = null,
    topScrimHeightPx: Float = 0f,
    topScrimBlendAlpha: Float = 1f,
) {
    if (size.width <= 0.5f || size.height <= 0.5f) return
    drawRect(color = backdropColor.copy(alpha = 1f))

    val safeArtAlpha = if (dynamicArtworkAlpha.isFinite()) dynamicArtworkAlpha.coerceIn(0f, 1f) else 0f
    if (dynamicFrameBitmap != null && safeArtAlpha > 0.001f) {
        val placement = computeSuppressedDynamicBackdropFramePlacement(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            bitmapWidth = dynamicFrameBitmap.width,
            bitmapHeight = dynamicFrameBitmap.height,
            videoAspectRatio = videoAspectRatio,
            edgeMargins = edgeMargins,
            scrollOffsetPx = scrollOffsetPx,
        )
        if (placement != null) {
            val clipBottom = minOf(size.height, placement.stageVisibleBottomPx)
            if (clipBottom > 0.5f) {
                clipRect(0f, 0f, size.width, clipBottom) {
                    drawImage(
                        image = dynamicFrameBitmap,
                        dstOffset = IntOffset(placement.dstLeftPx.roundToInt(), placement.dstTopPx.roundToInt()),
                        dstSize = IntSize(
                            placement.dstWidthPx.roundToInt().coerceAtLeast(1),
                            placement.dstHeightPx.roundToInt().coerceAtLeast(1),
                        ),
                        alpha = safeArtAlpha,
                        filterQuality = FilterQuality.Low,
                    )
                }
            }
            if (edgeSample != null && topScrimHeightPx > 1f) {
                val peakAlpha = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(edgeSample.topLuminance)
                val accentVisibility = computeAlbumDetailStageAccentVisibility(scrollOffsetPx, placement.stageHeightPx)
                val scrimAlpha = (if (topScrimBlendAlpha.isFinite()) topScrimBlendAlpha.coerceIn(0f, 1f) else 0f) * accentVisibility
                if (peakAlpha > 0.001f && scrimAlpha > 0.001f) {
                    val tint = AnimatedArtworkEdgeSampler.deriveTopScrimColor(edgeSample)
                    val effectivePeak = (peakAlpha * scrimAlpha).coerceIn(0f, 1f)
                    val scrimH = minOf(size.height, topScrimHeightPx)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.00f to tint.copy(alpha = effectivePeak),
                            0.35f to tint.copy(alpha = effectivePeak * 0.58f),
                            0.72f to tint.copy(alpha = effectivePeak * 0.18f),
                            1.00f to Color.Transparent,
                            startY = 0f,
                            endY = topScrimHeightPx,
                        ),
                        topLeft = Offset.Zero,
                        size = Size(size.width, scrimH),
                    )
                }
            }
        }
    }
}

/**
 * Keeps idle-at-top dynamic backdrop freeze latched while Now Playing occludes Album Detail
 * (expand, settled, and collapse) so pausing `ALBUM` on Frame 0 of Now Playing expand never
 * unfreezes and re-records `activeGlassBackdrop` or `AppShellBrowseHost.liquidBackdrop`.
 */
internal fun isAlbumDetailIdleDynamicSignalActive(
    pageState: AnimatedArtworkPageState,
    hasPredictiveBackPreCapturedFrame: Boolean,
    runtimeNowPlayingExpanded: Boolean = false,
): Boolean = pageState.isDecoderActivelyDecoding ||
    hasPredictiveBackPreCapturedFrame ||
    runtimeNowPlayingExpanded ||
    pageState.gateDecision.pauseReason == AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING

/**
 * Pure gate deciding whether `AlbumDetailScreen` is eligible to latch Layer-0 idle dynamic freeze:
 * requires settled non-handoff `SETTLED` zoom, list settled at top, no palette crossfade, no active
 * initial/pagination track loading (Plugin-First), no artwork viewer, and live decoding at handoff >= 0.99f.
 */
internal fun shouldAllowAlbumDetailIdleDynamicFreeze(
    hasZoomController: Boolean,
    zoomPhase: JellyZoomPhase?,
    settledHandoffLatched: Boolean,
    isHandingOffToNavPush: Boolean,
    isScrollInProgress: Boolean,
    isListSettledAtTop: Boolean,
    isBackdropCrossfading: Boolean,
    isNavTransitioning: Boolean,
    showArtworkViewer: Boolean,
    isLoading: Boolean,
    isLoadingMoreSongs: Boolean,
    isDecoderActivelyDecoding: Boolean,
    handoffProgress: Float,
): Boolean = hasZoomController &&
    zoomPhase == JellyZoomPhase.SETTLED &&
    settledHandoffLatched &&
    !isHandingOffToNavPush &&
    !isScrollInProgress &&
    isListSettledAtTop &&
    !isBackdropCrossfading &&
    !isNavTransitioning &&
    !showArtworkViewer &&
    !isLoading &&
    !isLoadingMoreSongs &&
    isDecoderActivelyDecoding &&
    handoffProgress.isFinite() &&
    handoffProgress >= 0.99f

/**
 * Synchronizes `AlbumDetailScreen`'s idle-at-top dynamic playback flag into [AlbumZoomController]
 * with a 1-frame settle grace (so bottom-dock Liquid Glass completes its final settled blur before
 * Layer 0 freezes) while immediately clearing on scroll, crossfade, theme/content change, exit, or dispose.
 */
@Composable
internal fun SyncAlbumDetailIdleDynamicAtTop(
    zoomController: AlbumZoomController?,
    isCandidateIdleDynamicAtTopProvider: () -> Boolean,
    isDarkTheme: Boolean,
    isOledMode: Boolean,
    backdropColor: Color,
    contentKey: Any? = null,
) {
    if (zoomController == null) return
    val latestCandidateProvider by rememberUpdatedState(isCandidateIdleDynamicAtTopProvider)
    val isCandidate by remember(zoomController) {
        derivedStateOf { latestCandidateProvider() }
    }
    SideEffect {
        if (!isCandidate && zoomController.activeDetailIdleDynamicAtTop) {
            zoomController.activeDetailIdleDynamicAtTop = false
        }
    }
    LaunchedEffect(zoomController, isCandidate, isDarkTheme, isOledMode, backdropColor, contentKey) {
        zoomController.activeDetailIdleDynamicAtTop = false
        if (!isCandidate) return@LaunchedEffect
        withFrameNanos { }
        if (latestCandidateProvider()) {
            zoomController.activeDetailIdleDynamicAtTop = true
        }
    }
    DisposableEffect(zoomController) {
        onDispose {
            zoomController.activeDetailIdleDynamicAtTop = false
        }
    }
}
