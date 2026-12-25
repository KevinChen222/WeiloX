package com.amplayer.navidrome.ui.artist.ios27

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.artist.ArtistHeroPlayIcon
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.effect.elastic.mochiPressDeform

@Immutable
internal data class ArtistIos27HeroForegroundState(
    val artistName: String,
    val canPlay: Boolean,
    val hasBioOrProfile: Boolean,
    val isFavorite: Boolean,
    val canToggleFavorite: Boolean,
    val primaryInk: Color,
    val sideButtonFill: Color,
    val playIconTint: Color,
    val isDarkSurface: Boolean,
)

@Immutable
internal data class ArtistIos27HeroForegroundActions(
    val onOpenInfo: () -> Unit,
    val onPlayPrimary: () -> Unit,
    val onToggleFavorite: (() -> Unit)?,
)

@Composable
internal fun ArtistIos27HeroForeground(
    state: ArtistIos27HeroForegroundState,
    metrics: ArtistIos27LayoutMetrics,
    actions: ArtistIos27HeroForegroundActions,
    modifier: Modifier = Modifier,
) {
    val infoLabel = stringResource(R.string.artist_action_info)
    val playLabel = stringResource(R.string.bm_play)
    val favoriteLabel = stringResource(
        if (state.isFavorite) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
    )
    val infoIcon = WeiloMochiIcons.infoCircle(selected = false)
    val starIcon = WeiloMochiIcons.star(selected = state.isFavorite)
    val favoriteActiveTint = AmTheme.colors.brandPrimary
    val playCircleColor = if (state.isDarkSurface) Color.White else favoriteActiveTint
    val playCircleShadow = if (state.isDarkSurface) {
        Modifier.shadow(
            elevation = 6.dp,
            shape = CircleShape,
            ambientColor = Color.Black.copy(alpha = 0.24f),
            spotColor = Color.Black.copy(alpha = 0.28f),
        )
    } else {
        Modifier.shadow(
            elevation = 6.dp,
            shape = CircleShape,
            ambientColor = favoriteActiveTint.copy(alpha = 0.26f),
            spotColor = favoriteActiveTint.copy(alpha = 0.34f),
        )
    }
    val titleShadow = if (state.isDarkSurface) {
        Shadow(
            color = Color.Black.copy(alpha = 0.28f),
            offset = Offset(0f, 1.5f),
            blurRadius = 10f,
        )
    } else {
        null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("artist_ios27_hero_foreground"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(metrics.heroTitleTopOffset))

        Text(
            text = state.artistName,
            style = AmTheme.typography.largeTitle.copy(
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                shadow = titleShadow,
            ),
            color = state.primaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.horizontalPadding)
                .testTag("artist_ios27_title"),
        )

        Spacer(modifier = Modifier.height(15.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.horizontalPadding)
                .testTag("artist_ios27_action_row"),
            horizontalArrangement = Arrangement.spacedBy(
                space = IOS27_ACTION_ROW_SPACING,
                alignment = Alignment.CenterHorizontally,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Ios27SideActionCircle(
                size = IOS27_ACTION_SIDE_BUTTON_SIZE,
                fillColor = state.sideButtonFill,
                enabled = state.hasBioOrProfile,
                contentDescription = infoLabel,
                testTag = "artist_ios27_info_btn",
                onClick = actions.onOpenInfo,
                modifier = Modifier.automationTarget(
                    id = "library.artist.detail.info",
                    type = AutomationTargetType.BUTTON,
                    label = infoLabel,
                    enabled = state.hasBioOrProfile,
                    onClick = actions.onOpenInfo,
                ),
            ) {
                Image(
                    painter = rememberVectorPainter(infoIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(state.primaryInk),
                    modifier = Modifier.size(22.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(IOS27_ACTION_PLAY_BUTTON_SIZE)
                    .testTag("artist_hero_play")
                    .automationTarget(
                        id = "library.artist.detail.play",
                        type = AutomationTargetType.BUTTON,
                        label = playLabel,
                        enabled = state.canPlay,
                        onClick = actions.onPlayPrimary,
                    )
                    .then(if (state.canPlay) Modifier.mochiPressDeform(scale = 0.94f) else Modifier)
                    .graphicsLayer { alpha = if (state.canPlay) 1f else 0.45f }
                    .then(playCircleShadow)
                    .clip(CircleShape)
                    .background(playCircleColor, CircleShape)
                    .clickable(
                        enabled = state.canPlay,
                        role = Role.Button,
                        onClick = actions.onPlayPrimary,
                    )
                    .semantics { contentDescription = playLabel },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(ArtistHeroPlayIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(state.playIconTint),
                    modifier = Modifier
                        .size(39.dp)
                        .offset(x = 2.5.dp),
                )
            }

            Ios27SideActionCircle(
                size = IOS27_ACTION_SIDE_BUTTON_SIZE,
                fillColor = state.sideButtonFill,
                enabled = state.canToggleFavorite && actions.onToggleFavorite != null,
                contentDescription = favoriteLabel,
                testTag = "artist_detail_favorite",
                onClick = { actions.onToggleFavorite?.invoke() },
                modifier = Modifier.automationTarget(
                    id = "library.artist.detail.favorite",
                    type = AutomationTargetType.BUTTON,
                    label = favoriteLabel,
                    enabled = state.canToggleFavorite && actions.onToggleFavorite != null,
                    checked = state.isFavorite,
                    onClick = { actions.onToggleFavorite?.invoke() },
                ),
            ) {
                Image(
                    painter = rememberVectorPainter(starIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (state.isFavorite) favoriteActiveTint else state.primaryInk,
                    ),
                    modifier = Modifier
                        .size(22.dp)
                        .mochiBounce(trigger = state.isFavorite),
                )
            }
        }
    }
}

@Composable
private fun Ios27SideActionCircle(
    size: Dp,
    fillColor: Color,
    enabled: Boolean,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .testTag(testTag)
            .then(if (enabled) Modifier.mochiPressDeform(scale = 0.94f) else Modifier)
            .graphicsLayer { alpha = if (enabled) 1f else 0.36f }
            .clip(CircleShape)
            .background(fillColor, CircleShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        icon()
    }
}
