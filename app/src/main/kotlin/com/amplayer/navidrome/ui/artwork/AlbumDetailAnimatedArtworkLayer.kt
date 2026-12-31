package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkFeatheredFrozenFrame
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkMeltGradientCanvas
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.diagnostics.ActiveBackdropOwner
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.jelly.JellyZoomFrame
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.ui.navigation.AlbumZoomController

private data class AlbumDetailWarmContext(val album: Album, val songs: List<Song>)
private val albumWarmContexts = HashMap<String, Pair<Any, AlbumDetailWarmContext>>()

@Immutable
internal data class ColdBloomClipMetrics(val shouldClip: Boolean, val bottomPx: Float, val bottomCornerRadiusPx: Float)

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

/** Resolves Layer C's shared cover rect (static `artworkRect` when `dynamicBlend == 0f`, top-anchored on dynamic morphs). */
internal fun resolveAlbumZoomSharedArtworkRect(
    frame: JellyZoomFrame, sourceBoundsInRoot: Rect, dynamicBlend: Float, phase: JellyZoomPhase,
): Rect {
    val blend = if (dynamicBlend.isFinite()) dynamicBlend.coerceIn(0f, 1f) else 0f
    if (blend <= AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || (phase != JellyZoomPhase.OPENING && phase != JellyZoomPhase.CLOSING)) return frame.artworkRect
    val c = frame.containerRect
    val srcAspect = (sourceBoundsInRoot.height.coerceAtLeast(1f) / sourceBoundsInRoot.width.coerceAtLeast(1f)).coerceIn(0.5f, 1.6f)
    val topAnchored = Rect(c.left, c.top, c.right, c.top + minOf(c.height, c.width * srcAspect).coerceAtLeast(1f))
    val t = AnimatedArtworkTransitionMath.smoothstep(blend)
    return if (t >= 0.999f) topAnchored else Rect(
        lerpFloat(frame.artworkRect.left, topAnchored.left, t), lerpFloat(frame.artworkRect.top, topAnchored.top, t),
        lerpFloat(frame.artworkRect.right, topAnchored.right, t), lerpFloat(frame.artworkRect.bottom, topAnchored.bottom, t),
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

@Immutable
private data class ColdBloomTallCardShape(val bottomPx: Float, val bottomCornerRadiusPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width.coerceAtLeast(1f)
        val fullH = size.height.coerceAtLeast(1f)
        val h = bottomPx.coerceIn(1f, fullH)
        val r = bottomCornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
        return if (r <= 0.5f && h >= fullH - 0.5f) {
            Outline.Rectangle(Rect(0f, 0f, w, fullH))
        } else {
            Outline.Rounded(
                RoundRect(
                    left = 0f, top = 0f, right = w, bottom = h,
                    topLeftCornerRadius = CornerRadius.Zero, topRightCornerRadius = CornerRadius.Zero,
                    bottomLeftCornerRadius = CornerRadius(r, r), bottomRightCornerRadius = CornerRadius(r, r),
                ),
            )
        }
    }
}

/**
 * Full-bleed Album Detail animated artwork backdrop state supporting Frame-0 cached poster +
 * edge-margin rendering during `OPENING` and continuity across drag/close/preemption.
 */
@Composable
internal fun rememberAlbumDetailAnimatedArtworkState(
    album: Album?,
    songs: List<Song>,
    staticBitmap: Bitmap?,
    isZoomTransitioning: Boolean,
    isNavTransitioning: Boolean,
    zoomPhase: JellyZoomPhase? = null,
): Pair<AnimatedArtworkRuntime?, AnimatedArtworkPageState> {
    val runtime = rememberAnimatedArtworkRuntime()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isBrowseUnoccluded by remember(browseBackdropAllowed) { derivedStateOf { browseBackdropAllowed() } }
    val isOpeningZoom = isZoomTransitioning && (zoomPhase == null || zoomPhase == JellyZoomPhase.OPENING)
    val isDismissOrDragZoom = zoomPhase == JellyZoomPhase.DRAGGING ||
        zoomPhase == JellyZoomPhase.CANCELING ||
        zoomPhase == JellyZoomPhase.CLOSING
    val state = rememberAnimatedArtworkPageState(
        runtime = runtime, owner = AnimatedArtworkOwner.ALBUM, album = album, songs = songs,
        staticBitmap = staticBitmap, pageTransitionSettled = !isOpeningZoom && !isNavTransitioning,
        isVisible = album != null && isBrowseUnoccluded, isAudioPlaying = true, isSubViewBlocking = false,
        preserveActivePlaybackDuringTransition = isDismissOrDragZoom || isNavTransitioning,
        isExiting = zoomPhase == JellyZoomPhase.CLOSING,
    )
    val warmKey = album?.let { "${it.serverId.value}:${it.id}:${AnimatedArtworkOwner.ALBUM.wireKey}" }
    val contextToken = remember { Any() }
    SideEffect {
        if (album != null && warmKey != null) {
            albumWarmContexts[warmKey] = contextToken to AlbumDetailWarmContext(album, songs)
        }
    }
    DisposableEffect(warmKey, contextToken) {
        onDispose { if (warmKey != null && albumWarmContexts[warmKey]?.first === contextToken) albumWarmContexts.remove(warmKey) }
    }
    return runtime to state
}

/**
 * Interpolates [staticBackdrop] toward the animated melt stable backdrop in exact lockstep with
 * `handoffProgress` (`t ∈ [0, 1]`), returning [staticBackdrop] untouched when `t == 0f`.
 */
internal fun resolveAlbumBackdropWithAnimatedHandoff(
    staticBackdrop: AlbumBackdropPalette,
    pageState: AnimatedArtworkPageState,
): AlbumBackdropPalette {
    val meltSpec = pageState.albumMeltSpec ?: return staticBackdrop
    val blend = pageState.snapshot.inkPolarityBlendProgress
    if (blend <= 0.002f) return staticBackdrop
    val blendedBg = lerp(staticBackdrop.backgroundColor, meltSpec.stableBackdropColor, blend)
    val meltTone = HctColorMath.argbToHct(meltSpec.stableBackdropColor.toArgb()).tone.toFloat()
    val effectiveIsLight = if (blend >= 0.50f) meltSpec.isLightBackdrop else staticBackdrop.isLightBackdrop
    return staticBackdrop.copy(
        backgroundColor = blendedBg, isLightBackdrop = effectiveIsLight,
        tone = staticBackdrop.tone + (meltTone - staticBackdrop.tone) * blend,
    )
}

/**
 * Resolves the dynamic artwork blend published to [AlbumZoomController], gating it to `0f` once
 * the hero artwork stage has scrolled completely off-screen so sticky-header exits degrade cleanly
 * to a static list close without flashing an empty melt backdrop or re-capturing an off-screen frame.
 */
internal fun resolvePublishedDynamicArtworkBlend(
    stageClearedOffScreen: Boolean,
    isCachedHit: Boolean,
    hasRenderableDynamicFrame: Boolean,
    isOpening: Boolean,
    backgroundBlendProgress: Float,
): Float {
    if (stageClearedOffScreen) return 0f
    return when {
        isCachedHit && hasRenderableDynamicFrame -> 1f
        !hasRenderableDynamicFrame && isOpening -> 0f
        else -> if (backgroundBlendProgress.isFinite()) backgroundBlendProgress.coerceIn(0f, 1f) else 0f
    }
}

@Composable
internal fun AlbumDetailAnimatedArtworkBackdropLayer(
    runtime: AnimatedArtworkRuntime?,
    pageState: AnimatedArtworkPageState,
    viewportWidth: Dp,
    viewportHeight: Dp,
    scrollOffsetPxProvider: () -> Float,
    modifier: Modifier = Modifier,
    zoomController: AlbumZoomController? = null,
) {
    if (runtime == null || !pageState.transition.hasAsset) {
        SideEffect {
            if (zoomController != null) {
                zoomController.activeDynamicArtworkProgress = 0f
                zoomController.activeDynamicBackdropColor = null
                zoomController.activeDynamicFrameBitmap = null
                zoomController.activeDynamicEdgeMargins = VideoEdgeMargins()
            }
        }
        return
    }
    val snapshot = pageState.snapshot
    val viewportAspect = if (viewportHeight.value > 1f) viewportWidth.value / viewportHeight.value else 0.45f
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = pageState.videoAspectRatio, viewportAspectRatio = viewportAspect, isNowPlaying = false,
    )
    val meltSpec = remember(pageState.edgeSample, stageFraction, pageState.albumMeltSpec) {
        pageState.edgeSample?.let { AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(it, stageFraction = stageFraction) }
            ?: pageState.albumMeltSpec
    }
    val topScrimTint = remember(pageState.edgeSample) {
        pageState.edgeSample?.let(AnimatedArtworkEdgeSampler::deriveTopScrimColor) ?: Color(0xFF1F1F1F)
    }
    val density = LocalDensity.current
    val heroStageHeight = viewportHeight * stageFraction
    val heroStageHeightPx = with(density) { heroStageHeight.toPx().coerceAtLeast(1f) }
    val viewportHeightPx = with(density) { viewportHeight.toPx().coerceAtLeast(1f) }
    val rootView = LocalView.current
    var layerWindowBounds by remember { mutableStateOf<Rect?>(null) }
    val requestKey = pageState.transition.requestKey
    val nowPlayingExpanded by runtime.nowPlayingExpanded.collectAsStateWithLifecycle()
    var retainedFrozenFrame by remember(requestKey) { mutableStateOf<ImageBitmap?>(null) }
    var warmRecordedForKey by remember(requestKey) { mutableStateOf(false) }
    val prevDecoderLive = remember(requestKey) { booleanArrayOf(false) }
    val prevNowPlayingExpanded = remember(requestKey) { booleanArrayOf(false) }
    val prevIsClosing = remember(requestKey) { booleanArrayOf(false) }
    val liveHandoffToken = remember { Any() }

    DisposableEffect(requestKey) { onDispose { retainedFrozenFrame = null } }
    DisposableEffect(runtime, liveHandoffToken) { onDispose { runtime.liveHandoff.unregister(liveHandoffToken) } }

    fun captureLiveTextureNow(): ImageBitmap? =
        captureVisibleTextureFrame(rootView, layerWindowBounds, pageState.videoAspectRatio)

    val isActiveVisualPhase = pageState.transition.phase == AnimatedArtworkTransitionPhase.HANDOFF ||
        pageState.transition.phase == AnimatedArtworkTransitionPhase.PLAYING
    val needsWarmRecord = !warmRecordedForKey &&
        (!pageState.isCachedHit || pageState.cachedPosterBitmap == null || pageState.edgeSample == null)

    // Capture the first live frame, detect baked top/bottom borders and 3:4 video bottom edge
    // off-main, apply immediately, and warm-persist for subsequent Frame-0 cached visits.
    LaunchedEffect(requestKey, pageState.isDecoderFirstFrameLive, isActiveVisualPhase, pageState.spec, needsWarmRecord, layerWindowBounds != null) {
        if (requestKey == null || !pageState.isDecoderFirstFrameLive || !isActiveVisualPhase) return@LaunchedEffect
        if (retainedFrozenFrame == null) withFrameNanos { }
        val captured = retainedFrozenFrame ?: captureLiveTextureNow()
        if (captured != null && retainedFrozenFrame == null) retainedFrozenFrame = captured
        if (needsWarmRecord && captured != null) {
            val warmCtx = albumWarmContexts[requestKey]?.second
            val spec = pageState.spec
            if (warmCtx != null && spec != null) {
                val analysis = runtime.recordWarmArtwork(
                    album = warmCtx.album, songs = warmCtx.songs, spec = spec, capturedImageBitmap = captured, edgeSample = null,
                )
                warmRecordedForKey = true
                pageState.onVideoArtworkAnalyzed(analysis)
            }
        }
    }

    val zoomPhase = zoomController?.phase
    val isOpening = zoomPhase == JellyZoomPhase.OPENING
    val isClosing = zoomPhase == JellyZoomPhase.CLOSING
    val isDragging = zoomPhase == JellyZoomPhase.DRAGGING
    val isInFlightOrDragging = isOpening || isDragging || isClosing || zoomPhase == JellyZoomPhase.CANCELING
    val latestScrollOffsetPxProvider by rememberUpdatedState(scrollOffsetPxProvider)
    val stageClearedOffScreen by remember(heroStageHeightPx) {
        derivedStateOf {
            isAlbumDetailStageClearedOffScreen(latestScrollOffsetPxProvider(), heroStageHeightPx)
        }
    }
    val albumKey = requestKey?.removeSuffix(":${AnimatedArtworkOwner.ALBUM.wireKey}")
    val enteringNowPlayingPreemption = nowPlayingExpanded && !prevNowPlayingExpanded[0]
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive
    val enteringClosing = !prevIsClosing[0] && isClosing
    val cachedHandoffFrame = if (enteringNowPlayingPreemption && retainedFrozenFrame == null && pageState.cachedPosterBitmap == null && albumKey != null) {
        runtime.liveHandoff.peekFor(albumKey = albumKey, captureFrame = false)?.frameBitmap
    } else null
    val hasPreexistingFrame = retainedFrozenFrame != null || pageState.cachedPosterBitmap != null || cachedHandoffFrame != null
    val needsImmediateCapture = !stageClearedOffScreen && snapshot.shouldRenderDynamicLayer && (
        (enteringNowPlayingPreemption && !hasPreexistingFrame && (pageState.isDecoderFirstFrameLive || prevDecoderLive[0])) ||
            (justLostLiveDecoder && !hasPreexistingFrame) ||
            (enteringClosing && pageState.isDecoderFirstFrameLive) ||
            ((isDragging || isClosing) && zoomController.activeDynamicFrameBitmap == null && pageState.isDecoderFirstFrameLive)
        )
    val immediateCaptured = if (needsImmediateCapture) captureLiveTextureNow() else null
    val activeFrozenFrame = immediateCaptured
        ?: zoomController?.activeDynamicFrameBitmap?.takeIf { isClosing }
        ?: cachedHandoffFrame ?: retainedFrozenFrame ?: pageState.cachedPosterBitmap

    val hasRenderableDynamicFrame = pageState.isDecoderFirstFrameLive || activeFrozenFrame != null
    val publishedBlend = resolvePublishedDynamicArtworkBlend(
        stageClearedOffScreen, pageState.isCachedHit, hasRenderableDynamicFrame, isOpening, snapshot.backgroundBlendProgress,
    )
    val isSettledWithLiveDecoder = zoomPhase == JellyZoomPhase.SETTLED && pageState.isDecoderFirstFrameLive
    SyncAnimatedArtworkFluidTelemetry(
        ActiveBackdropOwner.ALBUM, albumKey, resolveAnimatedBackdropSeedArgb(pageState.edgeSample, meltSpec?.stableBackdropColor),
        pageState.edgeSample?.isAchromatic ?: false, snapshot.shouldRenderDynamicLayer && !stageClearedOffScreen && !nowPlayingExpanded,
    )

    SideEffect {
        if (immediateCaptured != null) {
            retainedFrozenFrame = immediateCaptured
            if (albumKey != null) runtime.liveHandoff.cacheCapturedFrame(albumKey, immediateCaptured)
        } else if (cachedHandoffFrame != null && retainedFrozenFrame == null) {
            retainedFrozenFrame = cachedHandoffFrame
        }
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive
        prevNowPlayingExpanded[0] = nowPlayingExpanded
        prevIsClosing[0] = isClosing
        if (albumKey != null && hasRenderableDynamicFrame && !isClosing) {
            val liveDecoder = pageState.isDecoderFirstFrameLive
            val fallbackFrame = activeFrozenFrame
            runtime.liveHandoff.register(
                liveHandoffToken, albumKey, pageState.spec?.preferredVideoUrl(preferTall = true),
                { if (liveDecoder) captureLiveTextureNow() ?: fallbackFrame else fallbackFrame },
                pageState.edgeSample, pageState.edgeMargins, pageState.videoAspectRatio,
            )
        } else runtime.liveHandoff.unregister(liveHandoffToken)
        if (zoomController != null) {
            if (stageClearedOffScreen) {
                zoomController.activeDynamicArtworkProgress = 0f; zoomController.activeDynamicBackdropColor = null
                zoomController.activeDynamicFrameBitmap = null; zoomController.activeDynamicEdgeMargins = VideoEdgeMargins()
            } else {
                zoomController.activeDynamicArtworkProgress = publishedBlend
                zoomController.activeDynamicBackdropColor = if (publishedBlend > 0.002f) meltSpec?.stableBackdropColor else null
                zoomController.activeDynamicEdgeMargins = if (publishedBlend > 0.002f) pageState.edgeMargins else VideoEdgeMargins()
                when {
                    isSettledWithLiveDecoder -> if (zoomController.activeDynamicFrameBitmap != null) zoomController.activeDynamicFrameBitmap = null
                    publishedBlend > 0.02f && (isInFlightOrDragging || pageState.isCachedHit) -> {
                        val resolved = immediateCaptured ?: zoomController.activeDynamicFrameBitmap ?: activeFrozenFrame
                        if (resolved != null && zoomController.activeDynamicFrameBitmap !== resolved) zoomController.activeDynamicFrameBitmap = resolved
                    }
                }
            }
        }
    }

    val shouldShowFrozenFrame = activeFrozenFrame != null &&
        snapshot.shouldRenderDynamicLayer &&
        (isClosing || !pageState.isDecoderFirstFrameLive)

    val coldBloomModifier = if (!pageState.isCachedHit) {
        Modifier.graphicsLayer {
            val m = computeColdBloomClipMetrics(false, pageState.handoffProgressProvider(), heroStageHeightPx, viewportHeightPx, this.density)
            if (m.shouldClip) {
                shape = ColdBloomTallCardShape(m.bottomPx, m.bottomCornerRadiusPx)
                clip = true
            } else {
                clip = false
            }
        }
    } else Modifier

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .then(coldBloomModifier)
            .onGloballyPositioned { coords -> if (coords.isAttached) layerWindowBounds = coords.boundsInWindow() },
    ) {
        val stageTransformModifier = Modifier
            .fillMaxWidth()
            .height(heroStageHeight)
            .align(Alignment.TopCenter)
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 0f)
                translationY = -computeAlbumDetailStageScrollTranslationPx(scrollOffsetPxProvider(), heroStageHeightPx)
                scaleX = 1f; scaleY = 1f
            }
        AnimatedArtworkTextureLayer(
            runtime = runtime, owner = AnimatedArtworkOwner.ALBUM, videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION, edgeMargins = pageState.edgeMargins,
            alphaProvider = {
                if (shouldShowFrozenFrame || isAlbumDetailStageClearedOffScreen(scrollOffsetPxProvider(), heroStageHeightPx)) 0f
                else snapshot.dynamicArtworkAlpha
            },
            modifier = stageTransformModifier,
        )
        val frozenFrameToRender = activeFrozenFrame?.takeIf { shouldShowFrozenFrame }
        if (frozenFrameToRender != null) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender, featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
                edgeMargins = pageState.edgeMargins,
                alphaProvider = {
                    if (isAlbumDetailStageClearedOffScreen(scrollOffsetPxProvider(), heroStageHeightPx)) 0f
                    else snapshot.dynamicArtworkAlpha
                },
                modifier = stageTransformModifier,
            )
        }
        if (meltSpec != null && snapshot.shouldRenderDynamicLayer) {
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops, leftStops = meltSpec.leftSideStops, rightStops = meltSpec.rightSideStops,
                hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit, alphaProvider = { snapshot.backgroundBlendProgress },
                scrollOffsetPxProvider = scrollOffsetPxProvider,
                splitGlowAlphaMultiplierProvider = { computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx) },
                modifier = Modifier.fillMaxSize(),
            )
            AnimatedArtworkTopStatusBarScrim(
                topLuminance = pageState.edgeSample?.topLuminance ?: 0.5f,
                alphaProvider = {
                    snapshot.backgroundBlendProgress * computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx)
                },
                tintColor = topScrimTint, modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

/**
 * Pixel-aligned tall-card dynamic backdrop rendered inside `AlbumZoomTransitionHost`'s clipped
 * `containerRect` during cached `OPENING`, interactive `DRAGGING`/`CANCELING`, and `CLOSING`.
 */
@Composable
internal fun AlbumZoomDynamicTallCardBackdrop(
    frameBitmap: ImageBitmap,
    edgeMargins: VideoEdgeMargins,
    backingColor: Color,
    fullHeight: Dp,
    viewportAspect: Float,
    frameProvider: () -> JellyZoomFrame,
    alphaProvider: () -> Float,
    includeBacking: Boolean,
    modifier: Modifier = Modifier,
) {
    val videoAspect = remember(frameBitmap) {
        if (frameBitmap.height > 0) frameBitmap.width.toFloat() / frameBitmap.height.toFloat() else null
    }
    val stageFraction = remember(videoAspect, viewportAspect) {
        AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(videoAspect, viewportAspect, isNowPlaying = false)
    }
    val meltStops = remember(backingColor, stageFraction) {
        AnimatedArtworkEdgeSampler.buildAlbumStops(backingColor, stageFraction = stageFraction)
    }
    Box(modifier = modifier.fillMaxSize().graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) }) {
        if (includeBacking) Box(Modifier.fillMaxSize().background(backingColor))
        Box(
            modifier = Modifier.fillMaxSize().graphicsLayer {
                val frame = frameProvider()
                if (!frame.clipContainer) {
                    translationX = 0f; translationY = 0f; scaleX = 1f; scaleY = 1f
                } else {
                    val effectiveScale = frame.contentScale * frame.contentZoom
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    translationX = frame.containerRect.center.x - size.width * 0.5f
                    translationY = frame.containerRect.top
                    scaleX = effectiveScale; scaleY = effectiveScale
                }
            },
        ) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frameBitmap, featherBottomFraction = AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
                edgeMargins = edgeMargins, alphaProvider = { 1f },
                modifier = Modifier.fillMaxWidth().height(fullHeight * stageFraction).align(Alignment.TopCenter),
            )
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltStops, leftStops = meltStops, rightStops = meltStops,
                hasHorizontalHueSplit = false, alphaProvider = { 1f }, modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
