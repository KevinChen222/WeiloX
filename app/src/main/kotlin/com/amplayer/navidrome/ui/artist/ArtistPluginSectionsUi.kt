package com.amplayer.navidrome.ui.artist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.browse.stableArtistSectionItemId
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.first
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text

@Immutable
internal data class ArtistPluginSectionActions(
    val onOpenSectionAll: (sectionId: String, title: String) -> Unit,
    val onLoadMoreSection: (String) -> Unit,
    val onRetrySection: (String) -> Unit,
    val onPlaylistClick: (Playlist) -> Unit,
    val onPlaySongs: (List<Song>, Int) -> Unit,
    val onOpenArtist: ((com.amplayer.navidrome.core.model.Artist) -> Unit)? = null,
)

@Composable
internal fun ArtistPluginSectionRail(
    section: ArtistResolvedPluginSection,
    discographyState: ArtistDiscographyRailUiState,
    topSongsBaseState: ArtistTopSongsUiState,
    songRowActions: ArtistSongRowActions,
    albumActions: ArtistAlbumCardActions,
    pluginActions: ArtistPluginSectionActions,
    metrics: ArtistLayoutMetrics,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    cardWidth: Dp = if (section.kind == PluginArtistSectionKind.ESSENTIAL_ALBUMS) metrics.largeColumnWidth else metrics.regularCardWidth,
    cardCornerRadius: Dp = metrics.cardCornerRadius,
    horizontalPadding: Dp = metrics.horizontalPadding,
    cardSpacing: Dp = metrics.cardSpacing,
    headerTopPadding: Dp = metrics.sectionInterGroupGap,
    headerBottomPadding: Dp = metrics.sectionHeaderToContentGap,
) {
    if (section.items.isEmpty() && !section.isLoadingMore && section.loadMoreError == null) return

    when (section.itemType) {
        PluginItemType.SONG -> {
            val songs = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.SongItem)?.song }.toImmutableList()
            }
            if (songs.isEmpty()) return
            val sectionSongsState = remember(topSongsBaseState, songs, section.hasMore, section.isLoadingMore, section.loadMoreError) {
                topSongsBaseState.copy(
                    songs = songs,
                    isRankedTopSongs = false,
                    hasMoreSongs = section.hasMore,
                    isLoadingMoreSongs = section.isLoadingMore,
                    loadMoreSongsError = section.loadMoreError,
                )
            }
            val sectionSongActions = remember(songRowActions, pluginActions, section.id, section.title, songs) {
                songRowActions.copy(
                    onPlaySongAtIndex = { index -> pluginActions.onPlaySongs(songs, index) },
                    onOpenAllSongs = { pluginActions.onOpenSectionAll(section.id, section.title) },
                    onLoadMoreSongs = { pluginActions.onLoadMoreSection(section.id) },
                )
            }
            ArtistTopSongsRail(
                state = sectionSongsState,
                metrics = metrics,
                listState = listState,
                actions = sectionSongActions,
                headerTopPadding = headerTopPadding,
                titleOverride = section.title,
                modifier = modifier,
            )
            return
        }
        PluginItemType.ARTIST -> {
            val artists = remember(section.items) {
                section.items.mapNotNull { (it as? PluginShelfItem.ArtistItem)?.artist }.toImmutableList()
            }
            val onOpenArtist = pluginActions.onOpenArtist ?: return
            if (artists.isEmpty()) return
            ArtistSimilarArtistsSection(
                similarArtists = artists,
                isNavTransitioning = LocalIsNavTransitioning.current,
                primaryInk = discographyState.primaryInk,
                artworkBorder = discographyState.artworkBorder,
                secondaryCircleFill = discographyState.primaryInk.copy(alpha = 0.10f),
                onOpenSimilarArtist = onOpenArtist,
                style = ArtistSimilarArtistsStyle(
                    horizontalPadding = horizontalPadding,
                    itemSpacing = cardSpacing,
                    headerTopPadding = headerTopPadding,
                    secondaryInk = discographyState.secondaryInk,
                ),
                listState = listState,
                showChevron = artists.size > 3 || section.hasMore,
                onHeaderClick = { pluginActions.onOpenSectionAll(section.id, section.title) },
                titleOverride = section.title,
                sectionId = section.id,
                modifier = modifier,
            )
            return
        }
        else -> Unit
    }

    LaunchedEffect(listState, section.items.size, section.hasMore, section.isLoadingMore, section.loadMoreError) {
        if (!section.hasMore || section.isLoadingMore || section.loadMoreError != null) return@LaunchedEffect
        if (section.items.isEmpty()) return@LaunchedEffect
        var hasScrolled = false
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            val firstVisible = visible.firstOrNull()?.index ?: 0
            val lastVisible = visible.lastOrNull()?.index ?: -1
            Triple(listState.isScrollInProgress, firstVisible, lastVisible)
        }.first { (scrolling, firstVisible, lastVisible) ->
            if (scrolling || firstVisible > 0) hasScrolled = true
            val threshold = (section.items.lastIndex - 2).coerceAtLeast(0)
            (hasScrolled && lastVisible >= threshold) || (section.items.size > 3 && firstVisible > 0 && lastVisible >= threshold)
        }
        pluginActions.onLoadMoreSection(section.id)
    }

    val cardStyle = remember(
        cardCornerRadius,
        section.id,
        discographyState.isDarkSurface,
        discographyState.primaryInk,
        discographyState.secondaryInk,
        discographyState.artworkBorder,
    ) {
        ArtistAlbumCardStyle(
            cardCornerRadius = cardCornerRadius,
            sourceKeyPrefix = "plugin_${section.id}",
            isDarkSurface = discographyState.isDarkSurface,
            primaryInk = discographyState.primaryInk,
            secondaryInk = discographyState.secondaryInk,
            artworkBorder = discographyState.artworkBorder,
        )
    }

    Column(modifier = modifier.fillMaxWidth().testTag("artist_plugin_section_${section.id}")) {
        ArtistSectionHeader(
            title = section.title,
            showChevron = section.items.size > 2 || section.hasMore,
            onClick = { pluginActions.onOpenSectionAll(section.id, section.title) },
            metrics = metrics,
            primaryInk = discographyState.primaryInk,
            secondaryInk = discographyState.secondaryInk,
            horizontalPadding = horizontalPadding,
            topPadding = headerTopPadding,
            bottomPadding = headerBottomPadding,
            sectionId = section.id,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("artist_plugin_rail_${section.id}"),
            state = listState,
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(cardSpacing),
        ) {
            itemsIndexed(
                items = section.items,
                key = { index, item -> "artist_plugin_${section.id}_${index}_${item.stableArtistSectionItemId()}" },
                contentType = { _, item -> item::class.simpleName ?: "plugin_item" },
            ) { _, item ->
                when (item) {
                    is PluginShelfItem.AlbumItem -> ArtistAlbumCard(
                        album = item.album,
                        artistKey = discographyState.artistKey,
                        selectedSortOrder = discographyState.selectedSortOrder,
                        showPrimaryArtistSubtitle = section.kind == PluginArtistSectionKind.APPEARS_ON,
                        style = cardStyle,
                        actions = albumActions,
                        modifier = Modifier.width(cardWidth),
                    )
                    is PluginShelfItem.PlaylistItem -> ArtistPlaylistCard(
                        playlist = item.playlist,
                        cardCornerRadius = cardCornerRadius,
                        primaryInk = discographyState.primaryInk,
                        secondaryInk = discographyState.secondaryInk,
                        artworkBorder = discographyState.artworkBorder,
                        onClick = { pluginActions.onPlaylistClick(item.playlist) },
                        modifier = Modifier.width(cardWidth),
                    )
                    else -> Unit
                }
            }
            if (section.isLoadingMore || section.hasMore || !section.loadMoreError.isNullOrBlank()) {
                item(key = "artist_plugin_pagination_${section.id}", contentType = "artist_plugin_pagination") {
                    ArtistDiscographyRailPaginationCard(
                        isLoadingMore = section.isLoadingMore,
                        hasMore = section.hasMore || !section.loadMoreError.isNullOrBlank(),
                        loadMoreError = section.loadMoreError,
                        onLoadMore = {
                            if (!section.loadMoreError.isNullOrBlank()) {
                                pluginActions.onRetrySection(section.id)
                            } else {
                                pluginActions.onLoadMoreSection(section.id)
                            }
                        },
                        cardWidth = cardWidth.coerceAtMost(metrics.regularCardWidth),
                        cardCornerRadius = cardCornerRadius,
                        primaryInk = discographyState.primaryInk,
                        secondaryInk = discographyState.secondaryInk,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistPlaylistCard(
    playlist: Playlist,
    cardCornerRadius: Dp,
    primaryInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = remember(cardCornerRadius) { RoundedCornerShape(cardCornerRadius) }
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .testTag("artist_playlist_card_${playlist.id}")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(playlist, CoverArtTier.GRID_400),
            contentDescription = playlist.name,
            shape = shape,
            borderColor = artworkBorder,
            modifier = Modifier
                .fillMaxWidth()
                .weiloCardPressFeedback(shape = shape),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = playlist.name,
            style = AmTheme.typography.subhead.copy(fontSize = 14.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
            color = primaryInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = playlist.owner?.trim()?.takeIf { it.isNotEmpty() }
            ?: playlist.songCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.bm_tracks_count_plural, it, it) }
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = AmTheme.typography.caption1.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ArtistPlaylistGridRow(
    pair: List<Playlist>,
    cardCornerRadius: Dp,
    primaryInk: Color,
    secondaryInk: Color,
    artworkBorder: Color,
    onPlaylistClick: (Playlist) -> Unit,
    horizontalPadding: Dp = ARTIST_CONTENT_HORIZONTAL_PADDING,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(bottom = ARTIST_ALBUM_GRID_ROW_GAP),
        horizontalArrangement = Arrangement.spacedBy(ARTIST_ALBUM_GRID_COLUMN_GAP),
    ) {
        pair.forEach { playlist ->
            key(playlist.id) {
                ArtistPlaylistCard(
                    playlist = playlist,
                    cardCornerRadius = cardCornerRadius,
                    primaryInk = primaryInk,
                    secondaryInk = secondaryInk,
                    artworkBorder = artworkBorder,
                    onClick = { onPlaylistClick(playlist) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun ArtistPluginSectionsRetryBanner(
    errorMessage: String,
    onRetry: () -> Unit,
    primaryInk: Color,
    secondaryInk: Color,
    secondaryCircleFill: Color,
    horizontalPadding: Dp = ARTIST_CONTENT_HORIZONTAL_PADDING,
    modifier: Modifier = Modifier,
) {
    val buttonColors = artistTonalButtonColors(primaryInk, secondaryCircleFill)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 14.dp)
            .testTag("artist_plugin_sections_retry_banner"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = errorMessage,
            style = AmTheme.typography.caption1,
            color = secondaryInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        WeiloMochiButton(
            onClick = onRetry,
            style = MochiButtonStyle.Tonal,
            colors = buttonColors,
            yieldToScroll = true,
            minHeight = 34.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = Modifier.testTag("artist_plugin_sections_retry_btn"),
        ) {
            Text(
                text = stringResource(R.string.artist_section_retry),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
            )
        }
    }
}

@Composable
internal fun rememberPluginSectionListState(sectionId: String, artistKey: String?): LazyListState =
    rememberSaveable(artistKey, sectionId, saver = LazyListState.Saver) { LazyListState() }
