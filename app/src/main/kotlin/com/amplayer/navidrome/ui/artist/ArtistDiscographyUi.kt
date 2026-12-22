package com.amplayer.navidrome.ui.artist

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import ui.feice.mochi.basic.Text

/**
 * Splits albums returned by `getArtist` into primary artist releases vs non-primary-artist albums
 * (e.g. featured compilations returned by Navidrome) and merges the latter with Room's
 * `observeAppearsOnAlbumsByArtist` result, deduplicated by [Album.id].
 *
 * Plugin sources retain all detail albums as primary because plugin album IDs and artist references
 * may use platform-specific synthetic IDs.
 */
internal fun partitionArtistAlbumsAndAppearsOn(
    artistId: String?,
    isPluginSource: Boolean,
    detailAlbums: List<Album>,
    roomAppearsOnAlbums: List<Album>,
): Pair<List<Album>, List<Album>> {
    val dedupedDetail = detailAlbums.distinctBy { it.id }
    if (isPluginSource || artistId.isNullOrBlank()) {
        val primaryIds = dedupedDetail.mapTo(HashSet(dedupedDetail.size)) { it.id }
        val dedupedAppearsOn = if (isPluginSource) {
            emptyList()
        } else {
            roomAppearsOnAlbums.filter { it.id !in primaryIds }.distinctBy { it.id }
        }
        return dedupedDetail to dedupedAppearsOn
    }

    val primary = ArrayList<Album>(dedupedDetail.size)
    val extraAppearsOn = ArrayList<Album>()
    for (album in dedupedDetail) {
        val hasExplicitPrimaryMismatch = when {
            album.albumArtists.isNotEmpty() ->
                album.albumArtists.none { it.id == artistId } && album.artistId != artistId
            !album.artistId.isNullOrBlank() ->
                album.artistId != artistId && album.artists.none { it.id == artistId }
            else -> false
        }
        if (hasExplicitPrimaryMismatch) {
            extraAppearsOn += album
        } else {
            primary += album
        }
    }

    val primaryIds = primary.mapTo(HashSet(primary.size)) { it.id }
    val combinedAppearsOn = (extraAppearsOn + roomAppearsOnAlbums)
        .filter { it.id !in primaryIds }
        .distinctBy { it.id }
    return primary to combinedAppearsOn
}

@StringRes
internal fun artistReleaseCategoryTitleRes(category: ArtistReleaseCategory): Int = when (category) {
    ArtistReleaseCategory.ALBUM -> R.string.artist_category_albums
    ArtistReleaseCategory.EP -> R.string.artist_category_eps
    ArtistReleaseCategory.SINGLE -> R.string.artist_category_singles
    ArtistReleaseCategory.LIVE -> R.string.artist_category_live
    ArtistReleaseCategory.COMPILATION -> R.string.artist_category_compilations
    ArtistReleaseCategory.REMIX -> R.string.artist_category_remixes
    ArtistReleaseCategory.MIXTAPE -> R.string.artist_category_mixtapes
    ArtistReleaseCategory.APPEARS_ON -> R.string.artist_category_appears_on
    ArtistReleaseCategory.OTHER -> R.string.artist_category_other
}

@StringRes
internal fun artistUiSectionTitleRes(kind: ArtistUiSectionKind): Int = when (kind) {
    ArtistUiSectionKind.ALBUMS -> R.string.artist_category_albums
    ArtistUiSectionKind.SINGLES_AND_EPS -> R.string.artist_category_singles_and_eps
    ArtistUiSectionKind.LIVE -> R.string.artist_category_live
    ArtistUiSectionKind.COMPILATIONS -> R.string.artist_category_compilations
    ArtistUiSectionKind.REMIXES -> R.string.artist_category_remixes
    ArtistUiSectionKind.MIXTAPES -> R.string.artist_category_mixtapes
    ArtistUiSectionKind.APPEARS_ON -> R.string.artist_category_appears_on
    ArtistUiSectionKind.OTHER -> R.string.artist_category_other
}

@Composable
internal fun ArtistSectionHeader(
    title: String, showChevron: Boolean, onClick: (() -> Unit)?, metrics: ArtistLayoutMetrics,
    primaryInk: Color, secondaryInk: Color,
    modifier: Modifier = Modifier,
) {
    val canClick = showChevron && onClick != null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = metrics.horizontalPadding, end = metrics.horizontalPadding, top = 18.dp, bottom = 14.dp)
            .then(if (canClick) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .testTag("artist_section_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = AmTheme.typography.title2.copy(fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold),
            color = primaryInk,
        )
        if (canClick) {
            Image(
                painter = rememberVectorPainter(WeiloMochiIcons.chevronForward()),
                contentDescription = null,
                modifier = Modifier.padding(start = 4.dp).size(16.dp),
                colorFilter = ColorFilter.tint(secondaryInk),
            )
        }
    }
}

@Composable
internal fun ArtistDiscographySectionHeader(
    category: ArtistReleaseCategory,
    albumCount: Int,
    hasMoreAlbums: Boolean,
    primaryInk: Color,
    secondaryInk: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                top = 18.dp,
                bottom = 14.dp,
            )
            .testTag("artist_discography_header_${category.name}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(
            text = stringResource(artistReleaseCategoryTitleRes(category)),
            style = AmTheme.typography.title2.copy(
                fontSize = 21.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
            color = primaryInk,
        )
        if (albumCount > 0) {
            val countText = if (hasMoreAlbums) {
                stringResource(R.string.artist_albums_loaded_count, albumCount)
            } else {
                stringResource(R.string.artist_albums_total_count, albumCount)
            }
            Text(
                text = countText,
                style = AmTheme.typography.caption1.tabularNumbers.copy(fontWeight = FontWeight.Medium),
                color = secondaryInk,
                modifier = Modifier.testTag("artist_discography_count_${category.name}"),
            )
        }
    }
}
