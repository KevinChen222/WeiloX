package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.lyrics.ui.LyricsUiState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.ui.common.PluginAndPodcastIcons
import com.amplayer.navidrome.ui.common.formatEpisodeMetaLine
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

internal fun shouldShowPodcastShowNotes(
    song: Song?,
    lyricsState: LyricsUiState,
): Boolean {
    if (song == null || !song.isPodcastEpisode) return false
    if (lyricsState.isLoading) return false
    return lyricsState.track == null || lyricsState.track!!.isEmpty
}

internal data class ShowNotesControlsFadeBand(
    val fadeStartPx: Float,
    val fadeEndPx: Float,
    val clearFromPx: Float,
)

/**
 * Resolves the vertical alpha-dissolve gradient and transparent clear region for portrait podcast
 * Show Notes so text reaches `alpha = 0f` strictly above the bottom playback console while
 * smoothly releasing to full-viewport scrolling when controls auto-hide.
 */
internal fun resolveShowNotesControlsFadeBand(
    rawRange: ClosedFloatingPointRange<Float>?,
    viewportHeightPx: Float,
    fadeBandPx: Float,
    clearancePx: Float,
): ShowNotesControlsFadeBand? {
    if (rawRange == null || !viewportHeightPx.isFinite() || viewportHeightPx <= 0f) return null
    if (!rawRange.start.isFinite() || !rawRange.endInclusive.isFinite()) return null
    if (rawRange.start >= viewportHeightPx || rawRange.endInclusive <= rawRange.start) return null
    val controlsVisibility = ((viewportHeightPx - rawRange.start) / (viewportHeightPx * 0.25f).coerceAtLeast(1f))
        .coerceIn(0f, 1f)
    val safeClearance = clearancePx.coerceAtLeast(0f) * controlsVisibility
    val safeBand = fadeBandPx.coerceAtLeast(0f)
    val fadeEnd = (rawRange.endInclusive - safeClearance).coerceIn(0f, viewportHeightPx)
    val fadeStart = (fadeEnd - safeBand).coerceIn(0f, fadeEnd)
    return ShowNotesControlsFadeBand(
        fadeStartPx = fadeStart,
        fadeEndPx = fadeEnd,
        clearFromPx = fadeEnd,
    )
}

@Composable
internal fun NowPlayingPodcastShowNotesView(
    song: Song,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    topPadding: Dp = 18.dp,
    topFadeHeight: Dp = 0.dp,
    bottomFadeHeight: Dp = 0.dp,
    controlsFadeRange: ((viewportHeightPx: Float) -> ClosedFloatingPointRange<Float>?)? = null,
    onLowerHalfTap: (() -> Unit)? = null,
    onUserVerticalPreScroll: ((availableY: Float) -> Unit)? = null,
) {
    val meta = song.podcastEpisodeMeta
    val scrollState = rememberScrollState()
    val overscroll = rememberMochiOverscrollEffect()
    val latestControlsFadeRange by rememberUpdatedState(controlsFadeRange)
    val latestOnLowerHalfTap by rememberUpdatedState(onLowerHalfTap)
    val latestOnUserVerticalPreScroll by rememberUpdatedState(onUserVerticalPreScroll)
    val context = LocalContext.current
    val metaLine = remember(song, context) {
        buildList {
            meta?.podcastTitle?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            val baseMeta = formatEpisodeMetaLine(song, includePodcastTitle = false, context = context)
            if (baseMeta.isNotEmpty()) add(baseMeta)
        }.joinToString(" · ")
    }
    val description = meta?.episodeDescription?.trim().orEmpty()

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    latestOnUserVerticalPreScroll?.invoke(available.y)
                }
                return Offset.Zero
            }
        }
    }

    val lowerHalfTapModifier = if (onLowerHalfTap != null) {
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial,
                )
                val isLowerHalf = down.position.y >= size.height / 2f
                var moved = false
                var released = false
                var pressed = true
                while (pressed && !released) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        moved = true
                    }
                    if (change.changedToUpIgnoreConsumed()) {
                        released = true
                        if (isLowerHalf && !moved) {
                            change.consume()
                            latestOnLowerHalfTap?.invoke()
                        }
                    }
                    pressed = event.changes.any { it.pressed }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .nestedScroll(nestedScrollConnection)
            .then(lowerHalfTapModifier),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithCache {
                    val topFadePx = topFadeHeight.toPx().coerceIn(0f, size.height * 0.35f)
                    val baseBottomFadePx = bottomFadeHeight.toPx().coerceIn(0f, (size.height - topFadePx).coerceAtLeast(0f))
                    val controlsClearancePx = 8.dp.toPx()
                    val topFadeBrush = if (topFadePx > 0.5f) {
                        Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            0.35f to Color.Black.copy(alpha = 0.28f),
                            0.72f to Color.Black.copy(alpha = 0.78f),
                            1.00f to Color.Black,
                            startY = 0f,
                            endY = topFadePx,
                        )
                    } else {
                        null
                    }
                    val baseBottomFadeStartY = (size.height - baseBottomFadePx).coerceAtLeast(topFadePx)
                    val baseBottomFadeBrush = if (baseBottomFadePx > 0.5f) {
                        Brush.verticalGradient(
                            0.00f to Color.Black,
                            0.25f to Color.Black.copy(alpha = 0.80f),
                            0.55f to Color.Black.copy(alpha = 0.36f),
                            0.82f to Color.Black.copy(alpha = 0.08f),
                            1.00f to Color.Transparent,
                            startY = baseBottomFadeStartY,
                            endY = size.height,
                        )
                    } else {
                        null
                    }
                    var cachedControlsStops = Offset.Unspecified
                    var cachedControlsBrush: Brush? = null
                    onDrawWithContent {
                        if (size.width <= 0f || size.height <= 0f) return@onDrawWithContent
                        clipRect {
                            this@onDrawWithContent.drawContent()
                            if (topFadeBrush != null) {
                                drawRect(
                                    brush = topFadeBrush,
                                    topLeft = Offset.Zero,
                                    size = Size(size.width, topFadePx),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                            val rawRange = latestControlsFadeRange?.invoke(size.height)
                            val controlsBand = resolveShowNotesControlsFadeBand(
                                rawRange = rawRange,
                                viewportHeightPx = size.height,
                                fadeBandPx = baseBottomFadePx.coerceAtLeast(48.dp.toPx()),
                                clearancePx = controlsClearancePx,
                            )
                            if (controlsBand != null) {
                                val fadeHeight = (controlsBand.fadeEndPx - controlsBand.fadeStartPx).coerceAtLeast(0f)
                                if (fadeHeight > 0.5f) {
                                    val stops = Offset(controlsBand.fadeStartPx, controlsBand.fadeEndPx)
                                    if (cachedControlsStops != stops) {
                                        cachedControlsStops = stops
                                        cachedControlsBrush = Brush.verticalGradient(
                                            0.00f to Color.Black,
                                            0.25f to Color.Black.copy(alpha = 0.80f),
                                            0.55f to Color.Black.copy(alpha = 0.36f),
                                            0.82f to Color.Black.copy(alpha = 0.08f),
                                            1.00f to Color.Transparent,
                                            startY = controlsBand.fadeStartPx,
                                            endY = controlsBand.fadeEndPx,
                                        )
                                    }
                                    cachedControlsBrush?.let { brush ->
                                        drawRect(
                                            brush = brush,
                                            topLeft = Offset(0f, controlsBand.fadeStartPx),
                                            size = Size(size.width, fadeHeight),
                                            blendMode = BlendMode.DstIn,
                                        )
                                    }
                                }
                                val clearHeight = (size.height - controlsBand.clearFromPx).coerceAtLeast(0f)
                                if (clearHeight > 0.5f) {
                                    drawRect(
                                        color = Color.Transparent,
                                        topLeft = Offset(0f, controlsBand.clearFromPx),
                                        size = Size(size.width, clearHeight),
                                        blendMode = BlendMode.Clear,
                                    )
                                }
                            } else if (baseBottomFadeBrush != null) {
                                drawRect(
                                    brush = baseBottomFadeBrush,
                                    topLeft = Offset(0f, baseBottomFadeStartY),
                                    size = Size(size.width, (size.height - baseBottomFadeStartY).coerceAtLeast(0f)),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                    }
                }
                .verticalScroll(scrollState, overscrollEffect = overscroll)
                .padding(
                    start = NOW_PLAYING_HORIZONTAL_PADDING,
                    end = NOW_PLAYING_HORIZONTAL_PADDING,
                    top = topPadding,
                    bottom = bottomPadding,
                )
                .testTag("now_playing_podcast_show_notes"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WeiloMochiIcon(
                    spec = PluginAndPodcastIcons.Podcast,
                    selected = false,
                    size = 16.dp,
                    tint = Color.White.copy(alpha = 0.72f),
                )
                Text(
                    text = stringResource(R.string.podcast_show_notes_title),
                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.72f),
                )
            }

            Text(
                text = song.title,
                style = AmTheme.typography.title2.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
            )

            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = AmTheme.typography.subhead,
                    color = Color.White.copy(alpha = 0.76f),
                )
            }

            AmHairlineDivider(color = Color(0x28FFFFFF))

            if (description.isNotEmpty()) {
                Text(
                    text = description,
                    style = AmTheme.typography.body.copy(lineHeight = 25.sp),
                    color = Color.White.copy(alpha = 0.88f),
                )
            } else {
                Text(
                    text = stringResource(R.string.podcast_show_notes_empty),
                    style = AmTheme.typography.subhead,
                    color = Color.White.copy(alpha = 0.62f),
                )
            }
        }
    }
}
