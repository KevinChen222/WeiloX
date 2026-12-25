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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.browse.PluginArtistSectionsLoadState
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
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

private fun PluginArtistSectionKind.toMatchingDiscographyKind(): ArtistUiSectionKind? = when (this) {
    PluginArtistSectionKind.ALBUMS -> ArtistUiSectionKind.ALBUMS
    PluginArtistSectionKind.SINGLES_AND_EPS,
    PluginArtistSectionKind.SINGLES,
    PluginArtistSectionKind.EPS,
    -> ArtistUiSectionKind.SINGLES_AND_EPS
    PluginArtistSectionKind.LIVE -> ArtistUiSectionKind.LIVE
    PluginArtistSectionKind.COMPILATIONS -> ArtistUiSectionKind.COMPILATIONS
    PluginArtistSectionKind.REMIXES -> ArtistUiSectionKind.REMIXES
    PluginArtistSectionKind.MIXTAPES -> ArtistUiSectionKind.MIXTAPES
    PluginArtistSectionKind.APPEARS_ON -> ArtistUiSectionKind.APPEARS_ON
    else -> null
}

/**
 * Pure JVM merger combining declarative [PluginArtistSectionsLoadState] sections with default
 * discography, top songs, similar artists, highlights, and hero image candidates.
 *
 * Standard kinds declared by a plugin override matching default rails; empty plugin sections
 * collapse completely; authoritative `TOP_SONGS` / `PluginArtistInfo.topSongs` are distinguished
 * from plain unranked plugin tracks.
 */
internal fun resolveArtistPageSections(
    pluginSectionsState: PluginArtistSectionsLoadState,
    defaultTopSongs: ImmutableList<Song>,
    pluginInfoTopSongs: ImmutableList<Song>,
    defaultDiscographySections: ImmutableList<ArtistUiDiscographySection>,
    defaultSimilarArtists: ImmutableList<Artist>,
    infoHeroImages: ImmutableList<PluginArtistHeroImage>,
    infoLatestRelease: Album?,
    infoFeaturedRelease: Album?,
    isPluginSource: Boolean,
): ArtistResolvedPageData {
    val fallbackTopSongs: ImmutableList<Song>
    val fallbackIsRanked: Boolean
    if (isPluginSource) {
        if (pluginInfoTopSongs.isNotEmpty()) {
            fallbackTopSongs = pluginInfoTopSongs
            fallbackIsRanked = true
        } else {
            fallbackTopSongs = defaultTopSongs
            fallbackIsRanked = false
        }
    } else {
        fallbackTopSongs = defaultTopSongs
        fallbackIsRanked = true
    }

    if (pluginSectionsState !is PluginArtistSectionsLoadState.Loaded) {
        val errorMsg = (pluginSectionsState as? PluginArtistSectionsLoadState.Error)?.message
        return ArtistResolvedPageData(
            topSongs = fallbackTopSongs,
            isRankedTopSongs = fallbackIsRanked,
            discographySections = defaultDiscographySections,
            similarArtists = defaultSimilarArtists,
            latestRelease = infoLatestRelease,
            featuredRelease = infoFeaturedRelease,
            heroImages = infoHeroImages,
            pluginSectionsError = errorMsg,
        )
    }

    val result = pluginSectionsState.result
    val mergedHeroImages = (result.heroImages + infoHeroImages)
        .filter { it.url.isNotBlank() }
        .distinctBy { it.url }
        .toImmutableList()

    var resolvedTopSongs = fallbackTopSongs
    var resolvedIsRanked = fallbackIsRanked
    var topSongsSection: ArtistResolvedPluginSection? = null
    var resolvedSimilar = defaultSimilarArtists
    var similarSection: ArtistResolvedPluginSection? = null
    var resolvedLatest = result.latestRelease ?: infoLatestRelease
    val resolvedFeatured = result.featuredRelease ?: infoFeaturedRelease
    val overriddenDiscographyKinds = HashSet<ArtistUiSectionKind>()
    val resolvedCustomSections = ArrayList<ArtistResolvedPluginSection>()

    for (spec in result.sections) {
        val pageState = pluginSectionsState.sectionStates[spec.id]
        val items = pageState?.items ?: spec.items
        val hasMore = pageState?.let { !it.isEnd } ?: (!spec.isEnd && spec.hasMore)
        val isLoadingMore = pageState?.isLoadingMore == true
        val loadMoreError = pageState?.loadMoreError

        val sectionModel = ArtistResolvedPluginSection(
            id = spec.id,
            kind = spec.kind,
            title = spec.title,
            subtitle = spec.subtitle,
            itemType = spec.itemType,
            items = items,
            hasMore = hasMore,
            isLoadingMore = isLoadingMore,
            loadMoreError = loadMoreError,
        )

        spec.kind.toMatchingDiscographyKind()?.let { overriddenDiscographyKinds += it }

        if (items.isEmpty() && !isLoadingMore && loadMoreError == null) {
            if (spec.kind == PluginArtistSectionKind.TOP_SONGS) {
                resolvedTopSongs = persistentListOf()
                resolvedIsRanked = true
            } else if (spec.kind == PluginArtistSectionKind.SIMILAR_ARTISTS) {
                resolvedSimilar = persistentListOf()
            }
            continue
        }

        when (spec.kind) {
            PluginArtistSectionKind.TOP_SONGS -> {
                val songs = items.mapNotNull { (it as? PluginShelfItem.SongItem)?.song }.toImmutableList()
                if (songs.isNotEmpty()) {
                    resolvedTopSongs = songs
                    resolvedIsRanked = true
                    topSongsSection = sectionModel
                }
            }
            PluginArtistSectionKind.SIMILAR_ARTISTS -> {
                val artists = items.mapNotNull { (it as? PluginShelfItem.ArtistItem)?.artist }.toImmutableList()
                if (artists.isNotEmpty()) {
                    resolvedSimilar = artists
                    similarSection = sectionModel
                }
            }
            PluginArtistSectionKind.LATEST_RELEASE -> {
                val albums = items.mapNotNull { (it as? PluginShelfItem.AlbumItem)?.album }
                if (resolvedLatest == null && albums.isNotEmpty()) {
                    resolvedLatest = albums.first()
                }
                if (albums.size > 1) {
                    resolvedCustomSections += sectionModel
                }
            }
            else -> {
                resolvedCustomSections += sectionModel
            }
        }
    }

    val remainingDiscography = defaultDiscographySections
        .filter { it.kind !in overriddenDiscographyKinds }
        .toImmutableList()

    return ArtistResolvedPageData(
        topSongs = resolvedTopSongs,
        isRankedTopSongs = resolvedIsRanked,
        topSongsPluginSection = topSongsSection,
        discographySections = remainingDiscography,
        pluginSections = resolvedCustomSections.toImmutableList(),
        similarArtists = resolvedSimilar,
        similarArtistsPluginSection = similarSection,
        latestRelease = resolvedLatest,
        featuredRelease = resolvedFeatured,
        heroImages = mergedHeroImages,
    )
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
    title: String,
    showChevron: Boolean,
    onClick: (() -> Unit)?,
    metrics: ArtistLayoutMetrics,
    primaryInk: Color,
    secondaryInk: Color,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = metrics.horizontalPadding,
    topPadding: Dp = metrics.sectionInterGroupGap,
    bottomPadding: Dp = metrics.sectionHeaderToContentGap,
    sectionId: String? = null,
) {
    val canClick = showChevron && onClick != null
    val resolvedSectionId = sectionId ?: title
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (canClick) {
                    Modifier.automationTarget(
                        id = "library.artist.detail.section_header",
                        type = AutomationTargetType.SECTION,
                        label = title,
                        dataId = resolvedSectionId,
                        entryId = resolvedSectionId,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(
                start = horizontalPadding,
                end = horizontalPadding,
                top = topPadding,
                bottom = bottomPadding,
            )
            .then(if (canClick) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .testTag("artist_section_header"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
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
