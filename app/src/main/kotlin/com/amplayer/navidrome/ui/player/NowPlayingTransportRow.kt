package com.amplayer.navidrome.ui.player

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmPlayPauseMorphIcon
import com.amplayer.navidrome.core.designsystem.components.AmSkipRibbonIcon
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import ui.feice.mochi.basic.Text

internal val NOW_PLAYING_TRANSPORT_BUTTON_SIZE: Dp = 68.dp
internal val NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE: Dp = 42.dp
internal val NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE: Dp = 48.dp

internal const val PODCAST_SKIP_BACK_MS: Long = -15_000L
internal const val PODCAST_SKIP_FORWARD_MS: Long = 30_000L

/**
 * Reusable transport bar with 3-triangle ribbon skip icons and reversible play/pause morph.
 * For podcast episodes (`isPodcastEpisode = true`), switches the side transport buttons to
 * Apple Podcasts-style `-15s` / `+30s` skip controls on tap while retaining long-press to skip
 * previous/next episode.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NowPlayingTransportRow(
    isPlaying: Boolean,
    onSkipPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    isPodcastEpisode: Boolean = false,
    onSeekBy: (Long) -> Unit = {},
    testTagPrefix: String = "now_playing",
) {
    val haptics = rememberAmHaptics()
    var prevClicks by remember { mutableIntStateOf(0) }
    var nextClicks by remember { mutableIntStateOf(0) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(NOW_PLAYING_TRANSPORT_BUTTON_SIZE),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isPodcastEpisode) {
            PodcastSkipTransportButton(
                seconds = 15,
                forward = false,
                contentDescription = stringResource(R.string.player_a11y_skip_back_15_podcast),
                testTag = "${testTagPrefix}_skip_back_15",
                onClick = {
                    haptics.tick()
                    onSeekBy(PODCAST_SKIP_BACK_MS)
                },
                onLongClick = {
                    haptics.tick()
                    onSkipPrevious()
                },
            )
        } else {
            TransportSpringContainer(
                contentDescription = stringResource(R.string.player_a11y_previous_track),
                testTag = "${testTagPrefix}_prev",
                onClick = {
                    haptics.tick()
                    prevClicks += 1
                    onSkipPrevious()
                },
            ) {
                AmSkipRibbonIcon(
                    forward = false,
                    triggerCount = prevClicks,
                    size = NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE,
                    tint = Color.White,
                    contentDescription = null,
                    triangleIcon = NowPlayingIcons.SkipTriangle,
                    spacingFraction = NowPlayingIcons.SKIP_RIBBON_SPACING_FRACTION,
                )
            }
        }

        TransportSpringContainer(
            contentDescription = stringResource(
                if (isPlaying) R.string.player_a11y_pause else R.string.player_a11y_play,
            ),
            testTag = "${testTagPrefix}_play_pause",
            onClick = {
                haptics.tick()
                onTogglePlayPause()
            },
        ) {
            AmPlayPauseMorphIcon(
                isPlaying = isPlaying,
                size = NOW_PLAYING_TRANSPORT_PLAY_PAUSE_ICON_SIZE,
                tint = Color.White,
                contentDescription = null,
                playIcon = NowPlayingIcons.Play,
                pauseIcon = NowPlayingIcons.Pause,
            )
        }

        if (isPodcastEpisode) {
            PodcastSkipTransportButton(
                seconds = 30,
                forward = true,
                contentDescription = stringResource(R.string.player_a11y_skip_forward_30_podcast),
                testTag = "${testTagPrefix}_skip_forward_30",
                onClick = {
                    haptics.tick()
                    onSeekBy(PODCAST_SKIP_FORWARD_MS)
                },
                onLongClick = {
                    haptics.tick()
                    onSkipNext()
                },
            )
        } else {
            TransportSpringContainer(
                contentDescription = stringResource(R.string.player_a11y_next_track),
                testTag = "${testTagPrefix}_next",
                onClick = {
                    haptics.tick()
                    nextClicks += 1
                    onSkipNext()
                },
            ) {
                AmSkipRibbonIcon(
                    forward = true,
                    triggerCount = nextClicks,
                    size = NOW_PLAYING_TRANSPORT_SKIP_ICON_SIZE,
                    tint = Color.White,
                    contentDescription = null,
                    triangleIcon = NowPlayingIcons.SkipTriangle,
                    spacingFraction = NowPlayingIcons.SKIP_RIBBON_SPACING_FRACTION,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PodcastSkipTransportButton(
    seconds: Int,
    forward: Boolean,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val autoId = if (forward) "player.next" else "player.previous"
    Box(
        modifier = Modifier
            .size(NOW_PLAYING_TRANSPORT_BUTTON_SIZE)
            .automationTarget(autoId, AutomationTargetType.BUTTON, label = contentDescription, onClick = onClick, onLongClick = onLongClick)
            .testTag(testTag)
            .semantics {
                this.role = Role.Button
                this.contentDescription = contentDescription
            }
            .clip(CircleShape)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(38.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(
                    if (forward) {
                        NowPlayingIcons.SkipForwardCircularArrow
                    } else {
                        NowPlayingIcons.SkipBackCircularArrow
                    },
                ),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White),
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = seconds.toString(),
                style = AmTheme.typography.badgeMicro.tabularNumbers.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = Color.White,
                modifier = Modifier.offset(y = 2.dp),
            )
        }
    }
}

@Composable
private fun TransportSpringContainer(
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val autoId = when {
        testTag.endsWith("_prev") -> "player.previous"
        testTag.endsWith("_play_pause") -> "player.play_pause"
        testTag.endsWith("_next") -> "player.next"
        else -> null
    }
    Box(
        modifier = Modifier
            .size(NOW_PLAYING_TRANSPORT_BUTTON_SIZE)
            .then(if (autoId != null) Modifier.automationTarget(autoId, AutomationTargetType.BUTTON, label = contentDescription, onClick = onClick) else Modifier)
            .testTag(testTag)
            .liquidInteractiveGlass(
                onClick = onClick,
                shape = CircleShape,
                allowVerticalScrollYield = false,
                role = Role.Button,
                highlightColor = Color.White,
                isLightSurface = false,
                contentDescription = contentDescription,
            )
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
