package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.basic.Text

private val DEFAULT_SIMILAR_ARTIST_AVATAR_SIZE = 88.dp

@Immutable
internal data class ArtistSimilarArtistsStyle(
    val horizontalPadding: Dp = ARTIST_CONTENT_HORIZONTAL_PADDING,
    val avatarSize: Dp = DEFAULT_SIMILAR_ARTIST_AVATAR_SIZE,
    val tileWidth: Dp = avatarSize + 8.dp,
    val itemSpacing: Dp = 12.dp,
    val headerTopPadding: Dp = 38.dp,
    val secondaryInk: Color = Color.Unspecified,
)

/**
 * Horizontal Apple Music-style Similar Artists rail supporting both iOS 26 (`88dp` avatar) and
 * iOS 27 (`100dp` avatar with 3-full + 4th-peek alignment and header chevron) without idle animations.
 */
@Composable
internal fun ArtistSimilarArtistsSection(
    similarArtists: ImmutableList<Artist>,
    isNavTransitioning: Boolean,
    primaryInk: Color,
    artworkBorder: Color,
    secondaryCircleFill: Color,
    onOpenSimilarArtist: (Artist) -> Unit,
    modifier: Modifier = Modifier,
    style: ArtistSimilarArtistsStyle = ArtistSimilarArtistsStyle(),
    listState: LazyListState = rememberLazyListState(),
    showChevron: Boolean = false,
    onHeaderClick: (() -> Unit)? = null,
    titleOverride: String? = null,
    sectionId: String = "similar_artists",
) {
    if (similarArtists.isEmpty()) return
    val canClickHeader = showChevron && onHeaderClick != null
    val chevronTint = if (style.secondaryInk != Color.Unspecified) {
        style.secondaryInk
    } else {
        AmTheme.colors.labelSecondary
    }
    val sectionTitle = titleOverride?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.artist_similar_artists_section)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = style.headerTopPadding, bottom = 6.dp)
            .testTag("artist_similar_artists_section"),
        verticalArrangement = Arrangement.spacedBy(15.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (canClickHeader) {
                        Modifier.automationTarget(
                            id = "library.artist.detail.section_header",
                            type = AutomationTargetType.SECTION,
                            label = sectionTitle,
                            dataId = sectionId,
                            entryId = sectionId,
                            onClick = onHeaderClick,
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = style.horizontalPadding)
                .then(
                    if (canClickHeader) {
                        Modifier.clickable(role = Role.Button, onClick = onHeaderClick)
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = sectionTitle,
                style = AmTheme.typography.title2.copy(
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (canClickHeader) {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                    contentDescription = null,
                    modifier = Modifier.padding(start = 4.dp).size(16.dp),
                    colorFilter = ColorFilter.tint(chevronTint),
                )
            }
        }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = style.horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(style.itemSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("artist_similar_artists_row"),
        ) {
            items(
                items = similarArtists,
                key = { similar -> "similar_${similar.serverId.value}_${similar.id}" },
                contentType = { "similar_artist_item" },
            ) { similar ->
                SimilarArtistAvatarTile(
                    artist = similar,
                    avatarSize = style.avatarSize,
                    isNavTransitioning = isNavTransitioning,
                    primaryInk = primaryInk,
                    artworkBorder = artworkBorder,
                    secondaryCircleFill = secondaryCircleFill,
                    onClick = { onOpenSimilarArtist(similar) },
                    tileWidth = style.tileWidth,
                )
            }
        }
    }
}

@Composable
internal fun SimilarArtistAvatarTile(
    artist: Artist,
    avatarSize: Dp,
    isNavTransitioning: Boolean,
    primaryInk: Color,
    artworkBorder: Color,
    secondaryCircleFill: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tileWidth: Dp = avatarSize + 8.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .width(tileWidth)
            .testTag("artist_similar_item_${artist.id}")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ArtistAvatarArtwork(
            artist = artist,
            tier = CoverArtTier.THUMBNAIL_240,
            contentDescription = artist.name,
            shape = CircleShape,
            placeholderColor = secondaryCircleFill,
            borderColor = artworkBorder,
            deferColdLoad = isNavTransitioning,
            modifier = Modifier
                .size(avatarSize)
                .weiloCardPressFeedback(shape = CircleShape),
            placeholderContent = {
                Text(
                    text = artist.name.trim().take(1).uppercase().ifEmpty { "♪" },
                    style = AmTheme.typography.title2.copy(fontWeight = FontWeight.Bold),
                    color = primaryInk.copy(alpha = 0.72f),
                )
            },
        )
        Text(
            text = artist.name,
            style = AmTheme.typography.caption1.copy(
                fontSize = 13.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            ),
            color = primaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
