package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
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

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        AnimatedArtworkTextureLayer(
            runtime = runtime,
            owner = AnimatedArtworkOwner.PLAYER,
            alphaProvider = { snapshot.dynamicArtworkAlpha },
            modifier = Modifier
                .fillMaxSize()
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
        }
    }
}
