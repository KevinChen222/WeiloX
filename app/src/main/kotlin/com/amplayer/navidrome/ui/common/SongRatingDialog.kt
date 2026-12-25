package com.amplayer.navidrome.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationOverlay
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiDialog
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloDialogAction
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.player.NowPlayingAnchoredGlassOverlay
import com.kyant.capsule.ContinuousRoundedRectangle
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce

private const val MAX_SONG_RATING_STARS = 5
private val RatingStarActiveGold = Color(0xFFFFB800)

/**
 * Compact iOS 26 / Mochi 1–5 star rating dialog used by song `•••` context menus across browse,
 * search, and detail screens.
 */
@Composable
internal fun SongRatingDialog(
    song: Song,
    visible: Boolean,
    onSelectRating: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AmTheme.colors
    val currentRating = song.userRating?.takeIf { it in 1..MAX_SONG_RATING_STARS }
    val actions = buildList {
        if (currentRating != null) {
            add(
                weiloDialogAction(
                    label = stringResource(R.string.song_rating_dialog_clear),
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        onSelectRating(0)
                        onDismiss()
                    },
                ),
            )
        }
        add(
            weiloDialogAction(
                label = stringResource(R.string.song_rating_dialog_cancel),
                role = MochiDialogActionRole.Cancel,
                onClick = onDismiss,
            ),
        )
    }

    if (visible) {
        RegisterAutomationOverlay("dialog.song_rating", "*", onDismiss, listOf("dialog.song_rating."))
    }

    WeiloMochiDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = stringResource(R.string.song_rating_dialog_title),
        message = "${song.title} · ${song.displayArtist}",
        actions = actions,
        modifier = Modifier
            .automationTarget("dialog.song_rating", AutomationTargetType.DIALOG, interactive = false)
            .testTag("song_rating_dialog"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SongRatingStarBar(
                currentRating = currentRating,
                onDarkGlass = false,
                onSelectStar = { star ->
                    val next = resolveNextSongRating(currentRating, star)
                    onSelectRating(next)
                    onDismiss()
                },
            )
            Text(
                text = if (currentRating != null) {
                    stringResource(R.string.song_rating_tap_again_hint)
                } else {
                    stringResource(R.string.song_rating_unrated)
                },
                style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                color = colors.labelSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Compact floating Liquid Glass 1–5 star rating popover anchored to the Now Playing `☆` Favorite
 * button when long-pressed. Samples [backdrop] live with Jelly bloom and zero idle frames.
 */
@Composable
internal fun NowPlayingRatingPopover(
    song: Song?,
    visible: Boolean,
    anchorBoundsInRoot: Rect?,
    backdrop: LiquidBackdrop?,
    interceptBack: Boolean = true,
    onSelectRating: (Song, Int) -> Unit,
    onDismiss: () -> Unit,
    onMountedChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val latestVisible by rememberUpdatedState(visible)
    val isPopoverVisible = visible && song != null
    if (isPopoverVisible) {
        RegisterAutomationOverlay("player.rating.popover", "*", onDismiss, listOf("player.rating."))
    }
    NowPlayingAnchoredGlassOverlay(
        visible = isPopoverVisible,
        onDismiss = onDismiss,
        anchorBoundsInRoot = anchorBoundsInRoot,
        backdrop = backdrop,
        alignment = Alignment.Center,
        cardMaxWidth = 336.dp,
        interceptBack = interceptBack,
        onMountedChanged = onMountedChanged,
        modifier = modifier.automationTarget("player.rating.popover", AutomationTargetType.DIALOG, interactive = false),
    ) {
        val activeSong = song ?: return@NowPlayingAnchoredGlassOverlay
        val currentRating = activeSong.userRating?.takeIf { it in 1..MAX_SONG_RATING_STARS }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("now_playing_rating_popover"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = activeSong.title,
                style = AmTheme.typography.headline.copy(
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = activeSong.displayArtist,
                style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                color = Color.White.copy(alpha = 0.68f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(14.dp))

            SongRatingStarBar(
                currentRating = currentRating,
                onDarkGlass = true,
                targetPrefix = "player.rating",
                onSelectStar = { star ->
                    if (!latestVisible) return@SongRatingStarBar
                    val next = resolveNextSongRating(currentRating, star)
                    onSelectRating(activeSong, next)
                    onDismiss()
                },
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (currentRating != null) {
                    "${stringResource(R.string.song_rating_star_count, currentRating)} · ${stringResource(R.string.song_rating_tap_again_hint)}"
                } else {
                    stringResource(R.string.song_rating_unrated)
                },
                style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                color = Color.White.copy(alpha = 0.64f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            if (currentRating != null) {
                Spacer(modifier = Modifier.height(10.dp))
                val clearAction = {
                    if (latestVisible) {
                        onSelectRating(activeSong, 0)
                        onDismiss()
                    }
                }
                WeiloMochiButton(
                    onClick = clearAction,
                    style = MochiButtonStyle.Text,
                    minHeight = 32.dp,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier
                        .automationTarget("player.rating.clear", AutomationTargetType.BUTTON, onClick = clearAction)
                        .testTag("now_playing_rating_clear"),
                ) {
                    Text(
                        text = stringResource(R.string.song_rating_dialog_clear),
                        style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
                        color = Color(0xFFFF6961),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SongRatingStarBar(
    currentRating: Int?,
    onDarkGlass: Boolean,
    onSelectStar: (Int) -> Unit,
    modifier: Modifier = Modifier,
    targetPrefix: String = "dialog.song_rating",
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val containerColor = if (onDarkGlass) {
        Color.White.copy(alpha = 0.10f)
    } else if (colors.isDark) {
        Color.White.copy(alpha = 0.08f)
    } else {
        Color.Black.copy(alpha = 0.05f)
    }
    val inactiveTint = if (onDarkGlass) {
        Color.White.copy(alpha = 0.44f)
    } else {
        colors.labelTertiary
    }

    val barShape = remember { ContinuousRoundedRectangle(18.dp) }
    Row(
        modifier = modifier
            .clip(barShape)
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (star in 1..MAX_SONG_RATING_STARS) {
            val isActive = currentRating != null && star <= currentRating
            val isCurrentExact = currentRating == star
            var bounceTick by remember(star) { mutableIntStateOf(0) }
            val starDescription = if (isCurrentExact) {
                stringResource(R.string.song_rating_a11y_clear_star, star)
            } else {
                stringResource(R.string.song_rating_a11y_star, star)
            }

            val starClick = {
                haptics.tick()
                bounceTick += 1
                onSelectStar(star)
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .mochiBounce(trigger = bounceTick, depth = 0.22f)
                    .clip(CircleShape)
                    .automationTarget("$targetPrefix.star", AutomationTargetType.BUTTON, label = starDescription, entryId = star.toString(), selected = isActive, onClick = starClick)
                    .testTag("song_rating_star_$star")
                    .semantics {
                        role = Role.Button
                        selected = isActive
                        contentDescription = starDescription
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = starClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.star(selected = isActive)),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (isActive) RatingStarActiveGold else inactiveTint,
                    ),
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}
