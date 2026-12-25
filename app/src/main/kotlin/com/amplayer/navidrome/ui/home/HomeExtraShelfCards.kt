package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.ui.HomeCarouselCardLayoutMetrics
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import kotlin.math.abs
import ui.feice.mochi.basic.Text

private val GenreFallbackGradients = listOf(
    listOf(Color(0xFFFA2D48), Color(0xFFFF6B81)),
    listOf(Color(0xFF5856D6), Color(0xFF8E8CF0)),
    listOf(Color(0xFF0A84FF), Color(0xFF5AC8FA)),
    listOf(Color(0xFF30B0C7), Color(0xFF5EEAD4)),
    listOf(Color(0xFFFF9F0A), Color(0xFFFFCC00)),
    listOf(Color(0xFFBF5AF2), Color(0xFFFF375F)),
    listOf(Color(0xFF34C759), Color(0xFF30D158)),
)

@Composable
internal fun HomeShelfGenreCard(
    item: HomeShelfItem.GenreItem,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    onOpenGenre: (String) -> Unit,
    occurrence: Int? = null,
) {
    val genre = item.genre
    val sourceKey = remember(section.testTagPrefix, genre.name) {
        "${section.testTagPrefix}genre_${genre.name}"
    }
    val cardInteraction = remember { MutableInteractionSource() }
    val coverRequest = remember(item.serverId, item.coverArtId) {
        item.coverArtId?.takeIf { it.isNotBlank() }?.let { artId ->
            SubsonicCoverRequest(
                serverId = item.serverId,
                coverArtId = artId,
                tier = CoverArtTier.GRID_400,
            )
        }
    }
    val fallbackGradient = remember(genre.name) {
        val idx = abs(genre.name.lowercase().hashCode()) % GenreFallbackGradients.size
        GenreFallbackGradients[idx]
    }
    val musicalNotesIcon = WeiloMochiIcons.musicalNotes(selected = true)

    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .automationTarget("home.section.item", AutomationTargetType.BUTTON, label = item.title, dataId = genre.name, entryId = sourceKey, occurrence = occurrence, onClick = { onOpenGenre(genre.name) })
            .testTag(sourceKey)
            .clickable(
                interactionSource = cardInteraction,
                indication = null,
            ) { onOpenGenre(genre.name) },
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        if (coverRequest != null) {
            AmCoverArtwork(
                request = coverRequest,
                contentDescription = genre.name,
                shape = HomeArtworkCardShape,
                modifier = Modifier
                    .size(cardMetrics.coverSize)
                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                placeholderContent = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.linearGradient(fallbackGradient)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(musicalNotesIcon),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.88f)),
                            modifier = Modifier
                                .size(38.dp)
                                .clearAndSetSemantics {},
                        )
                    }
                },
            )
        } else {
            Box(
                modifier = Modifier
                    .size(cardMetrics.coverSize)
                    .clip(HomeArtworkCardShape)
                    .background(Brush.linearGradient(fallbackGradient), HomeArtworkCardShape)
                    .weiloCardPressFeedback(shape = HomeArtworkCardShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(musicalNotesIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.9f)),
                    modifier = Modifier
                        .size(40.dp)
                        .clearAndSetSemantics {},
                )
            }
        }
        HomeCarouselSingleLineText(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
        )
        HomeCarouselSingleLineText(
            text = item.subtitle,
            style = cardArtistStyle,
            slotHeight = cardMetrics.artistSlotHeight,
        )
    }
}

@Composable
internal fun HomeShelfArtistRadioCard(
    item: HomeShelfItem.ArtistRadioItem,
    section: HomeSectionSpec,
    cardMetrics: HomeCarouselCardLayoutMetrics,
    cardTitleStyle: TextStyle,
    cardArtistStyle: TextStyle,
    onPlayArtistRadio: (Artist) -> Unit,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val artist = item.artist
    val sourceKey = remember(section.testTagPrefix, artist.id) {
        "${section.testTagPrefix}radio_${artist.id}"
    }
    val cardInteraction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .width(cardMetrics.coverSize)
            .height(cardMetrics.rowHeight)
            .automationTarget("home.section.item", AutomationTargetType.BUTTON, label = item.title, dataId = artist.id, entryId = sourceKey, occurrence = occurrence, onClick = { onPlayArtistRadio(artist) })
            .testTag(sourceKey)
            .clickable(
                interactionSource = cardInteraction,
                indication = null,
            ) { onPlayArtistRadio(artist) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(cardMetrics.verticalSpacing),
    ) {
        Box(
            modifier = Modifier.size(cardMetrics.coverSize),
            contentAlignment = Alignment.Center,
        ) {
            ArtistAvatarArtwork(
                artist = artist,
                tier = CoverArtTier.GRID_400,
                contentDescription = artist.name,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxSize()
                    .weiloCardPressFeedback(shape = CircleShape),
                placeholderContent = {
                    Text(
                        text = artist.name.take(1).uppercase(),
                        style = AmTheme.typography.title1,
                        color = colors.brandText,
                    )
                },
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(colors.brandPrimary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(AmIcons.Play),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.onBrandPrimary),
                    modifier = Modifier
                        .size(16.dp)
                        .clearAndSetSemantics {},
                )
            }
        }
        HomeCarouselSingleLineText(
            text = item.title,
            style = cardTitleStyle,
            slotHeight = cardMetrics.titleSlotHeight,
        )
        HomeCarouselSingleLineText(
            text = item.subtitle,
            style = cardArtistStyle,
            slotHeight = cardMetrics.artistSlotHeight,
        )
    }
}

/**
 * Subtle, Apple Music-style bottom footer affordance on Listen Now (Home) for customizing visible
 * sections and order without adding any button to the Home top bar.
 */
@Composable
internal fun HomeCustomizeFooterButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val pillColor = if (colors.isDark) {
        colors.surfaceElevated
    } else {
        colors.bgGroupedPrimary
    }
    val customizeLabel = stringResource(R.string.home_customize_button)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .testTag("home_customize_footer_button")
                .automationTarget(
                    id = "home.customize",
                    type = AutomationTargetType.BUTTON,
                    label = customizeLabel,
                    onClick = onClick,
                )
                .clip(AmHardwareShapes.Capsule)
                .background(pillColor, AmHardwareShapes.Capsule)
                .weiloTrackRowPressFeedback(
                    shape = AmHardwareShapes.Capsule,
                    interactionSource = interactionSource,
                    tint = colors.brandPrimary,
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WeiloMochiIcon(
                spec = WeiloMochiIcons.Options,
                size = 16.dp,
                tint = colors.brandText,
            )
            Text(
                text = customizeLabel,
                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                color = colors.brandText,
            )
        }
    }
}
