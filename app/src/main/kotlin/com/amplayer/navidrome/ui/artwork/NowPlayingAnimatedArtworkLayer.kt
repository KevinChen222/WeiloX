package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner

/**
 * Full-screen Now Playing animated artwork layer calibrated to Issue #12 F340:
 * - Claims exclusive foreground ownership when expanded, immediately pausing occluded Album Detail.
 * - Waits until `isExpanded && isMorphSettled && firstFrameRendered && edgeGradientReady` so
 *   `MiniPlayerMorph` entry is always carried cleanly by the static cover.
 * - Immediately stops decoding and smoothly rolls back to static cover + fluid background on
 *   audio pause, Lyrics/Queue switch, collapse, background, or Reduce Motion.
 */
@Composable
internal fun rememberNowPlayingAnimatedArtworkState(
    currentSong: Song?,
    staticBitmap: Bitmap?,
    isExpanded: Boolean,
    isMorphSettled: Boolean,
    isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean,
): Pair<AnimatedArtworkRuntime?, AnimatedArtworkPageState> {
    val runtime = rememberAnimatedArtworkRuntime()
    LaunchedEffect(runtime, isExpanded) {
        runtime?.setNowPlayingExpanded(isExpanded)
    }
    DisposableEffect(runtime) {
        onDispose {
            runtime?.setNowPlayingExpanded(false)
        }
    }

    val syntheticAlbum = remember(currentSong?.serverId, currentSong?.albumId, currentSong?.albumTitle, currentSong?.coverArtId, currentSong?.id) {
        currentSong?.let { song ->
            Album(
                id = song.albumId?.takeIf { it.isNotBlank() } ?: song.id,
                serverId = song.serverId,
                title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
                displayArtist = song.displayArtist,
                artistId = song.artistId,
                coverArtId = song.coverArtId,
                year = song.year,
                sourcePayloadJson = song.sourcePayloadJson,
            )
        }
    }
    val songsList = remember(currentSong) { listOfNotNull(currentSong) }

    val state = rememberAnimatedArtworkPageState(
        runtime = runtime,
        owner = AnimatedArtworkOwner.PLAYER,
        album = syntheticAlbum,
        songs = songsList,
        staticBitmap = staticBitmap,
        pageTransitionSettled = isExpanded && isMorphSettled,
        isVisible = isExpanded,
        isAudioPlaying = isAudioPlaying,
        isSubViewBlocking = isSubViewBlocking,
    )
    return runtime to state
}

@Composable
internal fun NowPlayingAnimatedArtworkBackdropLayer(
    runtime: AnimatedArtworkRuntime?,
    pageState: AnimatedArtworkPageState,
    modifier: Modifier = Modifier,
) {
    if (runtime == null || !pageState.transition.hasAsset) return
    val meltSpec = pageState.nowPlayingMeltSpec
    val snapshot = pageState.snapshot

    BoxWithConstraints(modifier = modifier.fillMaxSize().clipToBounds()) {
        val viewportAspect = if (maxHeight.value > 1f) maxWidth.value / maxHeight.value else 0.45f
        val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
            videoAspectRatio = pageState.videoAspectRatio,
            viewportAspectRatio = viewportAspect,
            isNowPlaying = true,
        )
        val videoStageHeight = maxHeight * stageFraction

        // Base edge-melt canvas mounted BEHIND the hardware-feathered video so the bottom 26%
        // DST_IN alpha feather dissolves directly into the matching sampled edge colors with zero
        // horizontal brightness jump or hard cutoff line.
        if (meltSpec != null && snapshot.shouldRenderDynamicLayer) {
            val baseStops = remember(meltSpec) {
                arrayOf(
                    0.00f to meltSpec.midBridgeColor,
                    0.46f to meltSpec.midBridgeColor,
                    0.78f to meltSpec.bottomAnchorColor,
                    1.00f to meltSpec.bottomAnchorColor,
                )
            }
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = snapshot.backgroundBlendProgress.coerceIn(0f, 1f) },
            ) {
                if (size.width <= 1f || size.height <= 1f) return@Canvas
                drawRect(brush = Brush.verticalGradient(colorStops = baseStops, startY = 0f, endY = size.height))
                if (meltSpec.hasHorizontalHueSplit) {
                    val glowRadius = maxOf(size.width * 0.90f, size.height * 0.52f)
                    val centerY = size.height * 0.68f
                    drawRect(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0.00f to meltSpec.leftBottomColor.copy(alpha = 0.52f),
                                0.55f to meltSpec.leftBottomColor.copy(alpha = 0.20f),
                                1.00f to Color.Transparent,
                            ),
                            center = Offset(0f, centerY),
                            radius = glowRadius,
                        ),
                    )
                    drawRect(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0.00f to meltSpec.rightBottomColor.copy(alpha = 0.52f),
                                0.55f to meltSpec.rightBottomColor.copy(alpha = 0.20f),
                                1.00f to Color.Transparent,
                            ),
                            center = Offset(size.width, centerY),
                            radius = glowRadius,
                        ),
                    )
                }
            }
        }

        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.PLAYER,
            videoAspectRatio = pageState.videoAspectRatio,
            featherBottomFraction = AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
            alphaProvider = { snapshot.dynamicArtworkAlpha },
            modifier = Modifier
                .fillMaxWidth()
                .height(videoStageHeight)
                .align(Alignment.TopCenter)
                .graphicsLayer {
                    val scale = 0.96f + 0.04f * snapshot.viewportExpandProgress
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
                topScrimStops = meltSpec.topScrimStops,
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
