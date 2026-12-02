package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * Shared transition stack hosting Live Lyrics (`progress = 0f`) and Up Next Queue (`progress = 1f`)
 * for both wide and compact Now Playing layouts.
 *
 * Reads [detailProgressProvider] exclusively inside [derivedStateOf] (for threshold-gated mount
 * state) and [graphicsLayer] (for per-frame alpha, parallax, and depth scale) so 120Hz switches
 * cause zero per-frame recompositions.
 */
@Composable
internal fun NowPlayingDetailPanelStack(
    targetPanel: NowPlayingDetailSwitchMath.Panel,
    detailProgressProvider: () -> Float,
    modifier: Modifier = Modifier,
    lyricsContent: @Composable BoxScope.() -> Unit,
    queueContent: @Composable BoxScope.() -> Unit,
) {
    val progressProviderState = rememberUpdatedState(detailProgressProvider)
    val isQueueProgressMounted by remember {
        derivedStateOf {
            NowPlayingDetailSwitchMath.isQueueMounted(progressProviderState.value())
        }
    }
    val isLyricsProgressMounted by remember {
        derivedStateOf {
            NowPlayingDetailSwitchMath.isLyricsMounted(progressProviderState.value())
        }
    }

    val queueLayer = NowPlayingDetailSwitchMath.panelLayerPolicy(
        panel = NowPlayingDetailSwitchMath.Panel.QUEUE,
        target = targetPanel,
    )
    val lyricsLayer = NowPlayingDetailSwitchMath.panelLayerPolicy(
        panel = NowPlayingDetailSwitchMath.Panel.LYRICS,
        target = targetPanel,
    )
    val showQueue = isQueueProgressMounted || queueLayer.isTarget
    val showLyrics = isLyricsProgressMounted || lyricsLayer.isTarget

    Box(modifier = modifier) {
        if (showQueue) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(queueLayer.zIndex)
                    .blockPointersWhenOutgoing(isOutgoing = queueLayer.isOutgoing)
                    .graphicsLayer {
                        val frame = NowPlayingDetailSwitchMath.computeFrame(
                            progressProviderState.value(),
                        )
                        alpha = frame.queueAlpha
                        translationX = frame.queueOffsetDp.dp.toPx()
                        scaleX = frame.queueScale
                        scaleY = frame.queueScale
                    },
                content = queueContent,
            )
        }
        if (showLyrics) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(lyricsLayer.zIndex)
                    .blockPointersWhenOutgoing(isOutgoing = lyricsLayer.isOutgoing)
                    .graphicsLayer {
                        val frame = NowPlayingDetailSwitchMath.computeFrame(
                            progressProviderState.value(),
                        )
                        alpha = frame.lyricsAlpha
                        translationX = frame.lyricsOffsetDp.dp.toPx()
                        scaleX = frame.lyricsScale
                        scaleY = frame.lyricsScale
                    },
                content = lyricsContent,
            )
        }
    }
}

/**
 * Prevents accidental taps or drags from hitting an outgoing panel while it is fading out
 * behind the newly selected Lyrics or Queue panel.
 */
internal fun Modifier.blockPointersWhenOutgoing(isOutgoing: Boolean): Modifier =
    if (!isOutgoing) {
        this
    } else {
        pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }
