package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.HctColorMath
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.ui.navigation.AlbumZoomController

/**
 * Full-bleed Album Detail animated artwork backdrop layer:
 * - Waits until `OPENING` settles before starting handoff, while preserving active playback/frame
 *   continuity across `DRAGGING`, `CANCELING`, `CLOSING`, and overlay occlusion pauses.
 * - Anchors scale to top-center (`TransformOrigin(0.5f, 0f)`) so the top edge stays flush at `y = 0`.
 * - Captures the last live `TextureView` frame on drag/close entry so `AlbumZoomTransitionHost`
 *   replays the dynamic artwork continuously without stamping the static card or flashing white.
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
    val isBrowseUnoccluded by remember(browseBackdropAllowed) {
        derivedStateOf { browseBackdropAllowed() }
    }
    val isOpeningZoom = isZoomTransitioning && (zoomPhase == null || zoomPhase == JellyZoomPhase.OPENING)
    val isDismissOrDragZoom = zoomPhase == JellyZoomPhase.DRAGGING ||
        zoomPhase == JellyZoomPhase.CANCELING ||
        zoomPhase == JellyZoomPhase.CLOSING
    val state = rememberAnimatedArtworkPageState(
        runtime = runtime,
        owner = AnimatedArtworkOwner.ALBUM,
        album = album,
        songs = songs,
        staticBitmap = staticBitmap,
        pageTransitionSettled = !isOpeningZoom && !isNavTransitioning,
        isVisible = album != null && isBrowseUnoccluded,
        isAudioPlaying = true,
        isSubViewBlocking = false,
        preserveActivePlaybackDuringTransition = isDismissOrDragZoom || isNavTransitioning,
        isExiting = zoomPhase == JellyZoomPhase.CLOSING,
    )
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
        backgroundColor = blendedBg,
        isLightBackdrop = effectiveIsLight,
        tone = staticBackdrop.tone + (meltTone - staticBackdrop.tone) * blend,
    )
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
            }
        }
        return
    }
    val snapshot = pageState.snapshot
    val viewportAspect = if (viewportHeight.value > 1f) viewportWidth.value / viewportHeight.value else 0.45f
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = pageState.videoAspectRatio,
        viewportAspectRatio = viewportAspect,
        isNowPlaying = false,
    )
    val meltSpec = remember(pageState.edgeSample, stageFraction, pageState.albumMeltSpec) {
        pageState.edgeSample?.let {
            AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(it, stageFraction = stageFraction)
        } ?: pageState.albumMeltSpec
    }
    val topScrimTint = remember(pageState.edgeSample) {
        pageState.edgeSample?.let(AnimatedArtworkEdgeSampler::deriveTopScrimColor) ?: Color(0xFF1F1F1F)
    }
    val heroStageHeight = viewportHeight * stageFraction
    val heroStageHeightPx = with(LocalDensity.current) { heroStageHeight.toPx().coerceAtLeast(1f) }
    val rootView = LocalView.current
    var layerWindowBounds by remember { mutableStateOf<Rect?>(null) }
    val requestKey = pageState.transition.requestKey
    val nowPlayingExpanded by runtime.nowPlayingExpanded.collectAsStateWithLifecycle()
    var retainedFrozenFrame by remember(requestKey) { mutableStateOf<ImageBitmap?>(null) }
    val prevDecoderLive = remember(requestKey) { booleanArrayOf(false) }
    val prevNowPlayingExpanded = remember(requestKey) { booleanArrayOf(false) }

    DisposableEffect(requestKey) {
        onDispose { retainedFrozenFrame = null }
    }

    fun captureLiveTextureNow(): ImageBitmap? =
        captureVisibleTextureFrame(rootView, layerWindowBounds, pageState.videoAspectRatio)

    // Warm-capture once after entry handoff completes so sudden preemption or direct system-back
    // exit always has a crisp frame ready on Frame 0 without running readback during 120Hz scroll.
    LaunchedEffect(requestKey, pageState.isDecoderFirstFrameLive, pageState.transition.phase) {
        if (pageState.isDecoderFirstFrameLive &&
            pageState.transition.phase == AnimatedArtworkTransitionPhase.PLAYING &&
            retainedFrozenFrame == null
        ) {
            captureLiveTextureNow()?.let { retainedFrozenFrame = it }
        }
    }

    val zoomPhase = zoomController?.phase
    val isClosing = zoomPhase == JellyZoomPhase.CLOSING
    val isDragging = zoomPhase == JellyZoomPhase.DRAGGING
    val enteringNowPlayingPreemption = nowPlayingExpanded && !prevNowPlayingExpanded[0]
    val justLostLiveDecoder = prevDecoderLive[0] && !pageState.isDecoderFirstFrameLive
    val needsImmediateCapture = snapshot.shouldRenderDynamicLayer && (
        (enteringNowPlayingPreemption && (pageState.isDecoderFirstFrameLive || prevDecoderLive[0])) ||
            (justLostLiveDecoder && retainedFrozenFrame == null) ||
            ((isDragging || isClosing) && zoomController.activeDynamicFrameBitmap == null &&
                (pageState.isDecoderFirstFrameLive || retainedFrozenFrame == null))
        )
    val immediateCaptured = if (needsImmediateCapture) captureLiveTextureNow() else null
    val activeFrozenFrame = zoomController?.activeDynamicFrameBitmap?.takeIf { isClosing }
        ?: immediateCaptured
        ?: retainedFrozenFrame

    SideEffect {
        if (immediateCaptured != null) {
            retainedFrozenFrame = immediateCaptured
        }
        prevDecoderLive[0] = pageState.isDecoderFirstFrameLive
        prevNowPlayingExpanded[0] = nowPlayingExpanded
        if (zoomController != null) {
            val blend = snapshot.backgroundBlendProgress.coerceIn(0f, 1f)
            zoomController.activeDynamicArtworkProgress = blend
            zoomController.activeDynamicBackdropColor = if (blend > 0.002f) meltSpec?.stableBackdropColor else null
            if (zoomPhase == JellyZoomPhase.SETTLED && zoomController.activeDynamicFrameBitmap != null) {
                zoomController.activeDynamicFrameBitmap = null
            } else if ((isDragging || isClosing) && blend > 0.02f && zoomController.activeDynamicFrameBitmap == null) {
                zoomController.activeDynamicFrameBitmap = activeFrozenFrame ?: captureLiveTextureNow()
            }
        }
    }

    val shouldShowFrozenFrame = activeFrozenFrame != null &&
        snapshot.shouldRenderDynamicLayer &&
        (isClosing || !pageState.isDecoderFirstFrameLive)

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    layerWindowBounds = coords.boundsInWindow()
                }
            },
    ) {
        val stageTransformModifier = Modifier
            .fillMaxWidth()
            .height(heroStageHeight)
            .align(Alignment.TopCenter)
            .graphicsLayer {
                transformOrigin = TransformOrigin(0.5f, 0f)
                translationY = -computeAlbumDetailStageScrollTranslationPx(
                    scrollOffsetPx = scrollOffsetPxProvider(),
                    stageHeightPx = heroStageHeightPx,
                )
                val scale = 0.94f + 0.06f * snapshot.viewportExpandProgress
                scaleX = scale
                scaleY = scale
            }
        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.ALBUM,
            videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
            alphaProvider = {
                if (shouldShowFrozenFrame || isAlbumDetailStageClearedOffScreen(scrollOffsetPxProvider(), heroStageHeightPx)) {
                    0f
                } else {
                    snapshot.dynamicArtworkAlpha
                }
            },
            modifier = stageTransformModifier,
        )
        // Replays the retained last live frame with identical 34% DST_IN bottom feathering during
        // CLOSING (where GraphicsLayer.record cannot sample TextureView) and across NowPlaying /
        // modal preemption until ExoPlayer fires onRenderedFirstFrame() for ALBUM again.
        val frozenFrameToRender = activeFrozenFrame?.takeIf { shouldShowFrozenFrame }
        if (frozenFrameToRender != null) {
            AnimatedArtworkFeatheredFrozenFrame(
                bitmap = frozenFrameToRender,
                featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
                alphaProvider = {
                    if (isAlbumDetailStageClearedOffScreen(scrollOffsetPxProvider(), heroStageHeightPx)) {
                        0f
                    } else {
                        snapshot.dynamicArtworkAlpha
                    }
                },
                modifier = stageTransformModifier,
            )
        }
        if (meltSpec != null && snapshot.shouldRenderDynamicLayer) {
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops,
                leftStops = meltSpec.leftSideStops,
                rightStops = meltSpec.rightSideStops,
                hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                alphaProvider = { snapshot.backgroundBlendProgress },
                scrollOffsetPxProvider = scrollOffsetPxProvider,
                splitGlowAlphaMultiplierProvider = {
                    computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx)
                },
                modifier = Modifier.fillMaxSize(),
            )
            AnimatedArtworkTopStatusBarScrim(
                topLuminance = pageState.edgeSample?.topLuminance ?: 0.5f,
                alphaProvider = {
                    snapshot.backgroundBlendProgress *
                        computeAlbumDetailStageAccentVisibility(scrollOffsetPxProvider(), heroStageHeightPx)
                },
                tintColor = topScrimTint,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

@Composable
internal fun AnimatedArtworkFeatheredFrozenFrame(
    bitmap: ImageBitmap,
    featherBottomFraction: Float,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val clampedFeather = featherBottomFraction.coerceIn(0f, 0.45f)
    Box(
        modifier = modifier
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = alphaProvider().coerceIn(0f, 1f)
            }
            .drawWithCache {
                val maskBrush = if (clampedFeather > 0.005f && size.height > 1f) {
                    val startFrac = (1f - clampedFeather).coerceIn(0f, 1f)
                    val stops = Array(FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS.size + 1) { idx ->
                        if (idx == 0) {
                            0f to Color.White
                        } else {
                            val sIdx = idx - 1
                            val frac = (startFrac + FeatheredAnimatedArtworkView.FEATHER_STOP_FRACTIONS[sIdx] * clampedFeather)
                                .coerceIn(0f, 1f)
                            frac to Color.White.copy(alpha = FeatheredAnimatedArtworkView.FEATHER_STOP_ALPHAS[sIdx])
                        }
                    }
                    Brush.verticalGradient(colorStops = stops, startY = 0f, endY = size.height)
                } else {
                    null
                }
                onDrawWithContent {
                    drawContent()
                    if (maskBrush != null) {
                        drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
                    }
                }
            },
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal fun computeFrozenFrameCaptureSize(
    viewWidth: Int,
    viewHeight: Int,
    videoAspectRatio: Float?,
    maxDim: Int = 720,
): Pair<Int, Int> {
    val safeW = viewWidth.coerceAtLeast(1)
    val safeH = viewHeight.coerceAtLeast(1)
    val ratio = videoAspectRatio?.takeIf { it.isFinite() && it > 0.05f }
        ?: (safeW.toFloat() / safeH.toFloat())
    val cap = maxDim.coerceAtLeast(1)
    return if (ratio >= 1f) {
        val targetW = minOf(safeW, cap)
        val targetH = (targetW / ratio).toInt().coerceAtLeast(1)
        targetW to targetH
    } else {
        val targetH = minOf(safeH, cap)
        val targetW = (targetH * ratio).toInt().coerceAtLeast(1)
        targetW to targetH
    }
}

internal fun captureVisibleTextureFrame(
    rootView: View,
    targetWindowBounds: Rect?,
    videoAspectRatio: Float?,
): ImageBitmap? {
    val texture = findMatchingTextureView(rootView, targetWindowBounds) ?: return null
    if (!texture.isAvailable || texture.width <= 0 || texture.height <= 0) return null
    val (targetW, targetH) = computeFrozenFrameCaptureSize(
        viewWidth = texture.width,
        viewHeight = texture.height,
        videoAspectRatio = videoAspectRatio,
    )
    return try {
        texture.getBitmap(targetW, targetH)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

internal fun findMatchingTextureView(view: View, targetWindowBounds: Rect?): TextureView? {
    if (view is TextureView && view.isAvailable && view.isShown && view.width > 0 && view.height > 0) {
        if (targetWindowBounds == null || targetWindowBounds.isEmpty) return view
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val viewRect = Rect(
            left = loc[0].toFloat(),
            top = loc[1].toFloat(),
            right = (loc[0] + view.width).toFloat(),
            bottom = (loc[1] + view.height).toFloat(),
        )
        if (viewRect.overlaps(targetWindowBounds)) return view
    }
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            val found = findMatchingTextureView(view.getChildAt(i), targetWindowBounds)
            if (found != null) return found
        }
    }
    return null
}
