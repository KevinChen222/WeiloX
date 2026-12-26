package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner

/**
 * Full-bleed Album Detail animated artwork backdrop layer calibrated to Issue #12 F000:
 * - Mounted behind the scrolling `LazyColumn` and invisible (`t == 0f`) while static entry plays.
 * - Once `pageTransitionSettled && firstFrameRendered && edgeGradientReady`, expands into a
 *   full-bleed edge-to-edge top hero canvas with the F000 melt gradient (top `0%..35%` crisp,
 *   `35%..63%` smooth melt across lower edge, `63%..100%` solid stable backdrop behind title,
 *   actions, description, and tracklist).
 */
@Composable
internal fun rememberAlbumDetailAnimatedArtworkState(
    album: Album?,
    songs: List<Song>,
    staticBitmap: Bitmap?,
    isZoomTransitioning: Boolean,
    isNavTransitioning: Boolean,
): Pair<AnimatedArtworkRuntime?, AnimatedArtworkPageState> {
    val runtime = rememberAnimatedArtworkRuntime()
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val isBrowseUnoccluded by remember(browseBackdropAllowed) {
        derivedStateOf { browseBackdropAllowed() }
    }
    val state = rememberAnimatedArtworkPageState(
        runtime = runtime,
        owner = AnimatedArtworkOwner.ALBUM,
        album = album,
        songs = songs,
        staticBitmap = staticBitmap,
        pageTransitionSettled = !isZoomTransitioning && !isNavTransitioning,
        isVisible = album != null && isBrowseUnoccluded,
        isAudioPlaying = true,
        isSubViewBlocking = false,
    )
    return runtime to state
}

/**
 * Interpolates [staticBackdrop] toward the F000 animated melt stable backdrop in exact lockstep
 * with `handoffProgress` (`t ∈ [0, 1]`), returning [staticBackdrop] untouched when `t == 0f`.
 */
internal fun resolveAlbumBackdropWithAnimatedHandoff(
    staticBackdrop: AlbumBackdropPalette,
    pageState: AnimatedArtworkPageState,
): AlbumBackdropPalette {
    val meltSpec = pageState.albumMeltSpec ?: return staticBackdrop
    val blend = pageState.snapshot.inkPolarityBlendProgress
    if (blend <= 0.002f) return staticBackdrop
    val blendedBg = lerp(staticBackdrop.backgroundColor, meltSpec.stableBackdropColor, blend)
    val effectiveIsLight = if (blend >= 0.45f) meltSpec.isLightBackdrop else staticBackdrop.isLightBackdrop
    return staticBackdrop.copy(
        backgroundColor = blendedBg,
        isLightBackdrop = effectiveIsLight,
        tone = staticBackdrop.tone + (17.5f - staticBackdrop.tone) * blend,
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
) {
    if (runtime == null || !pageState.transition.hasAsset) return
    val meltSpec = pageState.albumMeltSpec
    val snapshot = pageState.snapshot
    val viewportAspect = if (viewportHeight.value > 1f) viewportWidth.value / viewportHeight.value else 0.45f
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = pageState.videoAspectRatio,
        viewportAspectRatio = viewportAspect,
        isNowPlaying = false,
    )
    val heroStageHeight = viewportHeight * stageFraction

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.ALBUM,
            videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
            alphaProvider = { snapshot.dynamicArtworkAlpha },
            modifier = Modifier
                .fillMaxWidth()
                .height(heroStageHeight)
                .align(Alignment.TopCenter)
                .graphicsLayer {
                    val scrollShift = (scrollOffsetPxProvider() * 0.45f).coerceAtLeast(0f)
                    translationY = -scrollShift
                    val scale = 0.94f + 0.06f * snapshot.viewportExpandProgress
                    scaleX = scale
                    scaleY = scale
                },
        )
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
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}
