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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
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
 * Continuous foreground ink palette interpolated smoothly across `inkPolarityBlendProgress ∈ [0, 1]`
 * so titles, buttons, dividers, and icons transition without a 1-frame black/white invert pop.
 */
@Immutable
internal data class AlbumDetailInkPalette(
    val primaryInk: Color,
    val artistInk: Color,
    val metaInk: Color,
    val descriptionInk: Color,
    val secondaryInk: Color,
    val trackMoreInk: Color,
    val hairlineDivider: Color,
    val actionCircleFill: Color,
    val actionCircleBorder: Color,
)

private fun staticInkPaletteFor(isLightBackdrop: Boolean, tone: Float): AlbumDetailInkPalette {
    val darkInk = Color(0xFF0A0A0C)
    return if (isLightBackdrop) {
        val bright = tone >= 88f
        AlbumDetailInkPalette(
            primaryInk = darkInk,
            artistInk = darkInk.copy(alpha = 0.92f),
            metaInk = darkInk.copy(alpha = if (bright) 0.52f else 0.64f),
            descriptionInk = darkInk.copy(alpha = 0.84f),
            secondaryInk = darkInk.copy(alpha = if (bright) 0.48f else 0.62f),
            trackMoreInk = darkInk.copy(alpha = if (bright) 0.52f else 0.66f),
            hairlineDivider = darkInk.copy(alpha = if (bright) 0.10f else 0.13f),
            actionCircleFill = Color.Black.copy(alpha = if (bright) 0.075f else 0.095f),
            actionCircleBorder = Color.Black.copy(alpha = 0.06f),
        )
    } else {
        AlbumDetailInkPalette(
            primaryInk = Color.White,
            artistInk = Color.White.copy(alpha = 0.96f),
            metaInk = Color.White.copy(alpha = 0.76f),
            descriptionInk = Color.White.copy(alpha = 0.80f),
            secondaryInk = Color.White.copy(alpha = 0.66f),
            trackMoreInk = Color.White.copy(alpha = 0.72f),
            hairlineDivider = Color.White.copy(alpha = 0.14f),
            actionCircleFill = Color.White.copy(alpha = 0.14f),
            actionCircleBorder = Color.White.copy(alpha = 0.10f),
        )
    }
}

/**
 * Smoothly interpolates every Album Detail foreground color between [staticBackdrop] and the
 * animated melt backdrop using continuous [blend] (`0f` = pure static, `1f` = full animated).
 */
internal fun resolveAlbumDetailInkPalette(
    staticBackdrop: AlbumBackdropPalette,
    pageState: AnimatedArtworkPageState,
): AlbumDetailInkPalette = resolveAlbumDetailInkPaletteForBlend(
    staticBackdrop = staticBackdrop,
    meltIsLightBackdrop = pageState.albumMeltSpec?.isLightBackdrop,
    blend = pageState.snapshot.inkPolarityBlendProgress,
)

internal fun resolveAlbumDetailInkPaletteForBlend(
    staticBackdrop: AlbumBackdropPalette,
    meltIsLightBackdrop: Boolean?,
    blend: Float,
): AlbumDetailInkPalette {
    val staticPalette = staticInkPaletteFor(staticBackdrop.isLightBackdrop, staticBackdrop.tone)
    if (meltIsLightBackdrop == null || blend <= 0.002f) return staticPalette
    val t = blend.coerceIn(0f, 1f)
    val animatedPalette = staticInkPaletteFor(meltIsLightBackdrop, tone = 24f)
    if (t >= 0.999f) return animatedPalette
    return AlbumDetailInkPalette(
        primaryInk = lerp(staticPalette.primaryInk, animatedPalette.primaryInk, t),
        artistInk = lerp(staticPalette.artistInk, animatedPalette.artistInk, t),
        metaInk = lerp(staticPalette.metaInk, animatedPalette.metaInk, t),
        descriptionInk = lerp(staticPalette.descriptionInk, animatedPalette.descriptionInk, t),
        secondaryInk = lerp(staticPalette.secondaryInk, animatedPalette.secondaryInk, t),
        trackMoreInk = lerp(staticPalette.trackMoreInk, animatedPalette.trackMoreInk, t),
        hairlineDivider = lerp(staticPalette.hairlineDivider, animatedPalette.hairlineDivider, t),
        actionCircleFill = lerp(staticPalette.actionCircleFill, animatedPalette.actionCircleFill, t),
        actionCircleBorder = lerp(staticPalette.actionCircleBorder, animatedPalette.actionCircleBorder, t),
    )
}

/**
 * Full-bleed Album Detail animated artwork backdrop layer calibrated to Issue #65:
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
    val rootView = LocalView.current
    var layerWindowBounds by remember { mutableStateOf<Rect?>(null) }

    SideEffect {
        if (zoomController != null) {
            val blend = snapshot.backgroundBlendProgress.coerceIn(0f, 1f)
            zoomController.activeDynamicArtworkProgress = blend
            zoomController.activeDynamicBackdropColor = if (blend > 0.002f) meltSpec?.stableBackdropColor else null
            val phase = zoomController.phase
            if (phase == JellyZoomPhase.SETTLED && zoomController.activeDynamicFrameBitmap != null) {
                zoomController.activeDynamicFrameBitmap = null
            } else if (
                (phase == JellyZoomPhase.DRAGGING || phase == JellyZoomPhase.CLOSING) &&
                blend > 0.02f &&
                zoomController.activeDynamicFrameBitmap == null
            ) {
                zoomController.activeDynamicFrameBitmap = captureVisibleTextureFrame(rootView, layerWindowBounds)
            }
        }
    }

    val frozenClosingFrame = if (zoomController?.phase == JellyZoomPhase.CLOSING) {
        zoomController.activeDynamicFrameBitmap
    } else {
        null
    }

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
                val scrollShift = (scrollOffsetPxProvider() * 0.45f).coerceAtLeast(0f)
                translationY = -scrollShift
                val scale = 0.94f + 0.06f * snapshot.viewportExpandProgress
                scaleX = scale
                scaleY = scale
            }
        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.ALBUM,
            videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
            alphaProvider = { if (frozenClosingFrame != null) 0f else snapshot.dynamicArtworkAlpha },
            modifier = stageTransformModifier,
        )
        // Compose GraphicsLayer.record cannot capture TextureView hardware surfaces during CLOSING,
        // so replay the captured last frame inside the Compose tree while closingDetailLayer records.
        if (frozenClosingFrame != null && snapshot.shouldRenderDynamicLayer) {
            Image(
                bitmap = frozenClosingFrame,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = stageTransformModifier.graphicsLayer {
                    alpha = snapshot.dynamicArtworkAlpha.coerceIn(0f, 1f)
                },
            )
        }
        if (meltSpec != null && snapshot.shouldRenderDynamicLayer) {
            AnimatedArtworkMeltGradientCanvas(
                centerStops = meltSpec.centerStops,
                leftStops = meltSpec.leftSideStops,
                rightStops = meltSpec.rightSideStops,
                hasHorizontalHueSplit = meltSpec.hasHorizontalHueSplit,
                alphaProvider = { snapshot.backgroundBlendProgress },
                modifier = Modifier.fillMaxSize(),
            )
            AnimatedArtworkTopStatusBarScrim(
                topLuminance = pageState.edgeSample?.topLuminance ?: 0.5f,
                alphaProvider = { snapshot.backgroundBlendProgress },
                tintColor = topScrimTint,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

private fun captureVisibleTextureFrame(rootView: View, targetWindowBounds: Rect?): ImageBitmap? {
    val texture = findMatchingTextureView(rootView, targetWindowBounds) ?: return null
    if (!texture.isAvailable || texture.width <= 0 || texture.height <= 0) return null
    val maxDim = 720
    val scale = minOf(1f, maxDim.toFloat() / maxOf(texture.width, texture.height).toFloat())
    val targetW = (texture.width * scale).toInt().coerceAtLeast(1)
    val targetH = (texture.height * scale).toInt().coerceAtLeast(1)
    return try {
        texture.getBitmap(targetW, targetH)?.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

private fun findMatchingTextureView(view: View, targetWindowBounds: Rect?): TextureView? {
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
