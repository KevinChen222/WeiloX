package com.amplayer.navidrome.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.shape.CircleShape
import ui.feice.mochi.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import androidx.paging.ItemSnapshotList
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.EntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.pillLabelRes
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.library.buildLibraryAlbumLongClickAction
import com.amplayer.navidrome.ui.library.libraryAlbumCardAutomationTarget
import com.amplayer.navidrome.ui.local.LocalFolderBrowserLogic
import com.amplayer.navidrome.ui.local.LocalTechFilterBar
import com.amplayer.navidrome.ui.local.LocalTechSongRow
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.settings.MenuAlignmentIcons
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

internal sealed interface LibraryAlbumSortPill {
    val testTagSuffix: String

    data class ServerList(
        val type: AlbumListType,
        val sortOrder: LibraryAlbumSortOrder,
    ) : LibraryAlbumSortPill {
        override val testTagSuffix: String = type.name.lowercase()
    }

    data object ReleaseYear : LibraryAlbumSortPill {
        override val testTagSuffix: String = "release_year"
    }
}

internal val LibraryAlbumSortPills: ImmutableList<LibraryAlbumSortPill> = persistentListOf(
    LibraryAlbumSortPill.ServerList(AlbumListType.NEWEST, LibraryAlbumSortOrder.RECENTLY_ADDED),
    LibraryAlbumSortPill.ReleaseYear,
    LibraryAlbumSortPill.ServerList(
        AlbumListType.ALPHABETICAL_BY_NAME,
        LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME,
    ),
    LibraryAlbumSortPill.ServerList(AlbumListType.FREQUENT, LibraryAlbumSortOrder.FREQUENT),
    LibraryAlbumSortPill.ServerList(AlbumListType.RECENT, LibraryAlbumSortOrder.RECENT),
    LibraryAlbumSortPill.ServerList(AlbumListType.STARRED, LibraryAlbumSortOrder.STARRED),
    LibraryAlbumSortPill.ServerList(AlbumListType.RANDOM, LibraryAlbumSortOrder.RANDOM),
)

internal fun AlbumListType.toLibraryAlbumSortOrder(): LibraryAlbumSortOrder = when (this) {
    AlbumListType.NEWEST -> LibraryAlbumSortOrder.RECENTLY_ADDED
    AlbumListType.ALPHABETICAL_BY_NAME -> LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME
    AlbumListType.FREQUENT -> LibraryAlbumSortOrder.FREQUENT
    AlbumListType.RECENT -> LibraryAlbumSortOrder.RECENT
    AlbumListType.STARRED -> LibraryAlbumSortOrder.STARRED
    AlbumListType.RANDOM -> LibraryAlbumSortOrder.RANDOM
    AlbumListType.BY_GENRE -> LibraryAlbumSortOrder.RECENTLY_ADDED
}

internal fun LibraryAlbumSortOrder.toAlbumListType(
    fallback: AlbumListType = AlbumListType.NEWEST,
): AlbumListType = when (this) {
    LibraryAlbumSortOrder.RECENTLY_ADDED -> AlbumListType.NEWEST
    LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME -> AlbumListType.ALPHABETICAL_BY_NAME
    LibraryAlbumSortOrder.FREQUENT -> AlbumListType.FREQUENT
    LibraryAlbumSortOrder.RECENT -> AlbumListType.RECENT
    LibraryAlbumSortOrder.STARRED -> AlbumListType.STARRED
    LibraryAlbumSortOrder.RANDOM -> AlbumListType.RANDOM
    LibraryAlbumSortOrder.RELEASE_YEAR_DESC,
    LibraryAlbumSortOrder.RELEASE_YEAR_ASC,
    -> fallback
}

internal fun buildLibraryAlbumLetterIndexMap(
    useLocalReleaseYearFallback: Boolean,
    fallbackReleaseYearAlbums: List<Album>,
    albumSnapshot: ItemSnapshotList<Album>?,
): Map<Char, Int> {
    // Index 0 is the full-span sort header item; album items start at index 1.
    if (useLocalReleaseYearFallback) {
        if (fallbackReleaseYearAlbums.isEmpty()) return emptyMap()
        val map = mutableMapOf<Char, Int>()
        fallbackReleaseYearAlbums.forEachIndexed { idx, album ->
            val letter = indexLetterFor(album.title)
            if (letter !in map) {
                map[letter] = 1 + idx
            }
        }
        return map
    }
    if (albumSnapshot == null || albumSnapshot.isEmpty()) return emptyMap()
    val map = mutableMapOf<Char, Int>()
    albumSnapshot.forEachIndexed { idx, album ->
        val title = album?.title ?: return@forEachIndexed
        val letter = indexLetterFor(title)
        if (letter !in map) {
            map[letter] = 1 + idx
        }
    }
    return map
}

internal fun LazyGridScope.libraryAllAlbumsGridItems(
    colors: AmColors,
    effectiveAlbumSortOrder: LibraryAlbumSortOrder,
    usesExternalAlbumSort: Boolean,
    useLocalReleaseYearFallback: Boolean,
    albumCount: Int,
    pagedAlbums: LazyPagingItems<Album>,
    fallbackReleaseYearAlbums: List<Album>,
    scrollStates: LibrarySubPageScrollStates,
    isNavTransitioning: Boolean,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    onSelectAlbumListType: (AlbumListType) -> Unit,
    onSelectAlbumSortOrder: ((LibraryAlbumSortOrder) -> Unit)?,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onToggleFavoriteAlbum: ((Album) -> Unit)? = null,
    isLocalServer: Boolean = false,
    localTechFilter: LibraryTechFilter = LibraryTechFilter(),
    localTechFacets: LocalTechFacets = LocalTechFacets(),
    filteredLocalSongs: ImmutableList<Song> = persistentListOf(),
    currentPlayingSongId: String? = null,
    isPlaying: Boolean = false,
    onUpdateLocalTechFilter: (LibraryTechFilter) -> Unit = {},
    onPlayLocalFilteredSong: (songs: List<Song>, index: Int) -> Unit = { _, _ -> },
    onOpenSongContextMenu: (song: Song, anchorY: Float, anchorBounds: Rect) -> Unit = { _, _, _ -> },
    albumViewMode: LibraryAlbumViewMode = LibraryAlbumViewMode.GRID,
) {
    if (isLocalServer) {
        item(
            key = "local_tech_filter_bar",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            LocalTechFilterBar(
                filter = localTechFilter,
                facets = localTechFacets,
                onFilterChange = onUpdateLocalTechFilter,
            )
        }
        if (LocalFolderBrowserLogic.isFilterActive(localTechFilter)) {
            item(
                key = "local_tech_filter_count",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = stringResource(R.string.local_tech_filter_tracks_title, filteredLocalSongs.size),
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.labelSecondary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (filteredLocalSongs.isEmpty()) {
                item(
                    key = "local_tech_filter_empty",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Text(
                        text = stringResource(R.string.bm_library_local_no_tech_match),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            } else {
                items(
                    count = filteredLocalSongs.size,
                    span = { GridItemSpan(maxLineSpan) },
                    key = { idx -> "filtered_local_song_${filteredLocalSongs[idx].id}" },
                    contentType = { "filtered_local_song_row" },
                ) { idx ->
                    val song = filteredLocalSongs[idx]
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LocalTechSongRow(
                            song = song,
                            isCurrent = song.id == currentPlayingSongId,
                            isPlaying = isPlaying,
                            deferColdLoad = isNavTransitioning,
                            onClick = { onPlayLocalFilteredSong(filteredLocalSongs, idx) },
                            onOpenMenu = { anchorY, anchorBounds ->
                                onOpenSongContextMenu(song, anchorY, anchorBounds)
                            },
                        )
                        if (idx < filteredLocalSongs.lastIndex) {
                            AmHairlineDivider(startIndent = 56.dp)
                        }
                    }
                }
            }
            return
        }
    }

    if (albumCount == 0) {
        val isRefreshing = pagedAlbums.loadState.refresh is LoadState.Loading
        item(
            key = "all_albums_empty_${effectiveAlbumSortOrder.name}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRefreshing) {
                    WeiloMochiActivityIndicator(
                        size = 18.dp,
                        color = colors.brandPrimary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.bm_library_loading_albums),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.bm_library_empty_albums),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                }
            }
        }
    } else {
        items(
            count = albumCount,
            span = if (albumViewMode == LibraryAlbumViewMode.LIST) {
                { GridItemSpan(maxLineSpan) }
            } else {
                null
            },
            key = { index ->
                if (useLocalReleaseYearFallback) {
                    "all_al_${effectiveAlbumSortOrder.name}_${albumViewMode.name}_${fallbackReleaseYearAlbums[index].id}"
                } else {
                    "all_al_${effectiveAlbumSortOrder.name}_${albumViewMode.name}_$index"
                }
            },
            contentType = {
                if (albumViewMode == LibraryAlbumViewMode.LIST) {
                    "library_album_list_row"
                } else {
                    "library_album_grid_card"
                }
            },
        ) { index ->
            val album = if (useLocalReleaseYearFallback) {
                if (index == fallbackReleaseYearAlbums.lastIndex &&
                    pagedAlbums.itemCount > 0
                ) {
                    pagedAlbums.safeGet(pagedAlbums.itemCount - 1)
                }
                fallbackReleaseYearAlbums.getOrNull(index)
            } else {
                pagedAlbums.safeGet(index)
            }
            if (album != null) {
                if (albumViewMode == LibraryAlbumViewMode.LIST) {
                    val listSourceKey = "library_all_albums_list_${effectiveAlbumSortOrder.name}_${album.id}"
                    LibraryListAlbumRow(
                        album = album,
                        sourceKey = listSourceKey,
                        showDivider = index < albumCount - 1,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        deferColdLoad = isNavTransitioning,
                        onLongPress = { triggerBounds, openDetail, openFromPreview ->
                            contextMenu?.showAlbumMenu(
                                album = album,
                                anchorYFraction = triggerBounds.anchorY,
                                anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                anchorId = listSourceKey,
                                previewCard = triggerBounds.toPreviewCard(
                                    title = album.title,
                                    subtitle = formatLibraryListAlbumSubtitle(album),
                                    coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                    sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                    onPreviewClick = openFromPreview,
                                ),
                                onAddToPlaylist = playlistActions::addAlbum,
                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                onOpenDetail = openDetail,
                                onToggleFavorite = onToggleFavoriteAlbum,
                                onGoToArtists = onGoToArtists,
                            )
                        },
                        onMoreClick = { anchorY, anchorBounds, openDetail ->
                            contextMenu?.showAlbumMenu(
                                album = album,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                previewCard = null,
                                onAddToPlaylist = playlistActions::addAlbum,
                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                onOpenDetail = openDetail,
                                onToggleFavorite = onToggleFavoriteAlbum,
                                onGoToArtists = onGoToArtists,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val gridSourceKey = "library_all_albums_${effectiveAlbumSortOrder.name}_${album.id}"
                    LibraryGridAlbumCard(
                        album = album,
                        sourceKey = gridSourceKey,
                        onOpenAlbum = onOpenAlbum,
                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                        deferColdLoad = isNavTransitioning,
                        onLongPress = { triggerBounds, openDetail, openFromPreview ->
                            contextMenu?.showAlbumMenu(
                                album = album,
                                anchorYFraction = triggerBounds.anchorY,
                                anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                anchorId = gridSourceKey,
                                previewCard = triggerBounds.toPreviewCard(
                                    title = album.title,
                                    subtitle = formatLibraryGridAlbumSubtitle(album),
                                    coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                    sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                    onPreviewClick = openFromPreview,
                                ),
                                onAddToPlaylist = playlistActions::addAlbum,
                                onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                onOpenDetail = openDetail,
                                onToggleFavorite = onToggleFavoriteAlbum,
                                onGoToArtists = onGoToArtists,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else if (albumViewMode == LibraryAlbumViewMode.LIST) {
                LibraryListAlbumRowPlaceholder(
                    showDivider = index < albumCount - 1,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LibraryGridAlbumCardPlaceholder(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

internal fun LazyGridScope.libraryGenreAlbumsGridItems(
    colors: AmColors,
    pageTitle: String,
    selectedGenreName: String?,
    pagedGenreAlbums: LazyPagingItems<Album>?,
    isNavTransitioning: Boolean,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onToggleFavoriteAlbum: ((Album) -> Unit)? = null,
) {
    val count = pagedGenreAlbums?.itemCount ?: 0
    if (count == 0) {
        val isRefreshing = pagedGenreAlbums?.loadState?.refresh is LoadState.Loading
        item(
            key = "genre_empty_${selectedGenreName.orEmpty()}",
            span = { GridItemSpan(maxLineSpan) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isRefreshing) {
                    WeiloMochiActivityIndicator(
                        size = 18.dp,
                        color = colors.brandPrimary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.bm_library_loading_scoped_albums, pageTitle),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.bm_library_empty_scoped_albums, pageTitle),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                    )
                }
            }
        }
    } else {
        items(
            count = count,
            key = { index -> "genre_al_${selectedGenreName.orEmpty()}_$index" },
            contentType = { "library_album_grid_card" },
        ) { index ->
            val album = pagedGenreAlbums?.safeGet(index)
            if (album != null) {
                val genreSourceKey = "library_genre_${selectedGenreName.orEmpty()}_album_${album.id}"
                LibraryGridAlbumCard(
                    album = album,
                    sourceKey = genreSourceKey,
                    onOpenAlbum = onOpenAlbum,
                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                    deferColdLoad = isNavTransitioning,
                    onLongPress = { triggerBounds, openDetail, openFromPreview ->
                        contextMenu?.showAlbumMenu(
                            album = album,
                            anchorYFraction = triggerBounds.anchorY,
                            anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                            anchorId = genreSourceKey,
                            previewCard = triggerBounds.toPreviewCard(
                                title = album.title,
                                subtitle = formatLibraryGridAlbumSubtitle(album),
                                coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                onPreviewClick = openFromPreview,
                            ),
                            onAddToPlaylist = playlistActions::addAlbum,
                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                            onOpenDetail = openDetail,
                            onToggleFavorite = onToggleFavoriteAlbum,
                            onGoToArtists = onGoToArtists,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LibraryGridAlbumCardPlaceholder(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun LibraryGridAlbumCardPlaceholder(
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(AmArtworkRadii.GridCardShape)
                .background(colors.surfaceElevated),
        )
        Spacer(modifier = Modifier.height(18.dp))
        Spacer(modifier = Modifier.height(14.dp))
    }
}

@Composable
internal fun LibraryListAlbumRowPlaceholder(
    showDivider: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(60.dp)
                    .clip(AmArtworkRadii.ListThumbShape)
                    .background(colors.surfaceElevated),
            )
            Spacer(modifier = Modifier.weight(1f))
        }
        if (showDivider) {
            AmHairlineDivider(startIndent = 72.dp)
        }
    }
}

internal const val LIBRARY_ALBUM_SORT_ANCHOR_ID = "library_album_sort_menu_anchor"
private const val LIBRARY_ALBUM_SORT_ACTION_PREFIX = "library_album_sort:"
private const val LIBRARY_ALBUM_VIEW_MODE_ACTION_PREFIX = "library_album_view_mode:"

internal fun buildLibraryAlbumSortMenuActions(
    effectiveAlbumSortOrder: LibraryAlbumSortOrder,
    activeTint: Color,
    albumViewMode: LibraryAlbumViewMode = LibraryAlbumViewMode.GRID,
    includeViewModeToggle: Boolean = true,
    selectedIcon: ImageVector = MenuAlignmentIcons.FallbackCheckmark,
    unselectedIcon: ImageVector = MenuAlignmentIcons.EmptySlot,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> {
    val actions = buildList {
        if (includeViewModeToggle) {
            LibraryAlbumViewMode.entries.forEach { mode ->
                val isSelected = albumViewMode == mode
                add(
                    AmContextMenuAction(
                        id = "$LIBRARY_ALBUM_VIEW_MODE_ACTION_PREFIX${mode.name}",
                        label = context?.getString(mode.labelRes) ?: mode.label,
                        icon = if (isSelected) selectedIcon else unselectedIcon,
                        isActive = isSelected,
                        activeTint = activeTint,
                        groupId = 0,
                    ),
                )
            }
        }
        val sortGroupId = if (includeViewModeToggle) 1 else 0
        LibraryAlbumSortPills.forEach { pill ->
            val selected = when (pill) {
                is LibraryAlbumSortPill.ServerList -> effectiveAlbumSortOrder == pill.sortOrder
                LibraryAlbumSortPill.ReleaseYear -> effectiveAlbumSortOrder.isReleaseYearSort
            }
            val label = when (pill) {
                is LibraryAlbumSortPill.ServerList ->
                    context?.getString(pill.sortOrder.pillLabelRes(selected))
                        ?: pill.sortOrder.pillLabel(selected)
                LibraryAlbumSortPill.ReleaseYear ->
                    if (selected) {
                        context?.getString(effectiveAlbumSortOrder.pillLabelRes(selected = true))
                            ?: effectiveAlbumSortOrder.pillLabel(selected = true)
                    } else {
                        context?.getString(LibraryAlbumSortOrder.RELEASE_YEAR_DESC.pillLabelRes(selected = false))
                            ?: LibraryAlbumSortOrder.RELEASE_YEAR_DESC.pillLabel(selected = false)
                    }
            }
            add(
                AmContextMenuAction(
                    id = "$LIBRARY_ALBUM_SORT_ACTION_PREFIX${pill.testTagSuffix}",
                    label = label,
                    icon = if (selected) selectedIcon else unselectedIcon,
                    isActive = selected,
                    activeTint = activeTint,
                    groupId = sortGroupId,
                ),
            )
        }
    }
    return kotlinx.collections.immutable.persistentListOf<AmContextMenuAction>().builder().apply {
        addAll(actions)
    }.build()
}

internal fun resolveLibraryAlbumViewModeFromMenuAction(actionId: String): LibraryAlbumViewMode? {
    if (!actionId.startsWith(LIBRARY_ALBUM_VIEW_MODE_ACTION_PREFIX)) return null
    val rawName = actionId.removePrefix(LIBRARY_ALBUM_VIEW_MODE_ACTION_PREFIX)
    return LibraryAlbumViewMode.entries.firstOrNull { it.name == rawName }
}

internal fun resolveLibraryAlbumSortPillFromMenuAction(actionId: String): LibraryAlbumSortPill? {
    if (!actionId.startsWith(LIBRARY_ALBUM_SORT_ACTION_PREFIX)) return null
    val suffix = actionId.removePrefix(LIBRARY_ALBUM_SORT_ACTION_PREFIX)
    return LibraryAlbumSortPills.firstOrNull { it.testTagSuffix == suffix }
}

internal fun formatLibraryGridAlbumSubtitle(album: Album): String = buildString {
    append(album.displayArtist)
    album.year?.takeIf { it > 0 }?.let { append(" · $it") }
}

internal fun formatLibraryListAlbumSubtitle(
    album: Album,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): String = buildString {
    append(album.displayArtist)
    album.year?.takeIf { it > 0 }?.let { append(" · $it") }
    if (album.songCount > 0) {
        append(
            context?.getString(R.string.bm_library_album_tracks_suffix, album.songCount)
                ?: " · ${album.songCount} tracks",
        )
    }
}

@Composable
internal fun LibraryListAlbumRow(
    album: Album,
    sourceKey: String,
    showDivider: Boolean,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onLongPress: (EntityPreviewTriggerBounds, (Album) -> Unit, (Rect) -> Boolean) -> Unit,
    onMoreClick: (Float, Rect, (Album) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    deferColdLoad: Boolean = false,
) {
    val colors = AmTheme.colors
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.ListThumbDp)
        if (onOpenAlbumWithAnchor != null && anchor != null) onOpenAlbumWithAnchor(target, anchor) else onOpenAlbum(target)
    }
    val openAlbumFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.ListThumbDp)
            ?.withFloatingPreviewOpening(liveArtworkBounds, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP)
        if (onOpenAlbumWithAnchor != null && anchor != null) { onOpenAlbumWithAnchor(album, anchor); true } else { onOpenAlbum(album); false }
    }
    val onAlbumLongClick = buildLibraryAlbumLongClickAction(boundsRef, anticipationState, false, onLongPress, openAlbumTile, openAlbumFromPreview)
    val subtitle = remember(album.displayArtist, album.year, album.songCount) { formatLibraryListAlbumSubtitle(album) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("library_album_list_row_${album.id}")
                .libraryAlbumCardAutomationTarget(album = album, occurrence = 1, onOpen = { openAlbumTile(album) }, onLongClick = onAlbumLongClick)
                .amContextMenuAnchorTrigger(
                    onTap = { openAlbumTile(album) },
                    anchorId = sourceKey,
                    anticipationState = anticipationState,
                    onOpenMenu = { anchorY, anchorBounds ->
                        val triggerBounds = captureEntityPreviewTriggerBounds(
                            anchorY, anchorBounds, boundsRef, anticipationState, squareFallbackFromTop = false,
                        )
                        onLongPress(triggerBounds, openAlbumTile, openAlbumFromPreview)
                    },
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val zoomController = LocalAlbumZoomController.current
            AmCoverArtwork(
                request = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                contentDescription = album.title,
                shape = AmArtworkRadii.ListThumbShape,
                deferColdLoad = deferColdLoad,
                onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
                modifier = Modifier
                    .size(60.dp)
                    .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                    .liquidMenuPressAnticipation(anticipationState, AmArtworkRadii.ListThumbShape, colors.isDark),
                placeholderContent = {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.labelTertiary),
                        modifier = Modifier.size(24.dp),
                    )
                },
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = album.title,
                    style = AmTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.labelPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = AmTheme.typography.caption1,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val moreActionsLabel = stringResource(R.string.bm_more_actions)
            AmTrackMoreButton(
                tint = colors.labelSecondary,
                onOpenMenu = { anchorY, anchorBounds -> onMoreClick(anchorY, anchorBounds, openAlbumTile) },
                testTag = "library_album_list_more_${album.id}",
                contentDescription = moreActionsLabel,
                onClickLabel = moreActionsLabel,
            )
        }
        if (showDivider) AmHairlineDivider(startIndent = 72.dp)
    }
}

@Composable
internal fun LibraryGridAlbumCard(
    album: Album,
    sourceKey: String,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)?,
    onLongPress: (EntityPreviewTriggerBounds, (Album) -> Unit, (Rect) -> Boolean) -> Unit,
    modifier: Modifier = Modifier,
    deferColdLoad: Boolean = false,
) {
    val colors = AmTheme.colors
    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val openAlbumTile: (Album) -> Unit = { target ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.GridCardDp)
        if (onOpenAlbumWithAnchor != null && anchor != null) onOpenAlbumWithAnchor(target, anchor) else onOpenAlbum(target)
    }
    val openAlbumFromPreview: (Rect) -> Boolean = { liveArtworkBounds ->
        val anchor = boundsRef.toAnchor(sourceKey = sourceKey, cornerRadiusDp = AmArtworkRadii.GridCardDp)
            ?.withFloatingPreviewOpening(liveArtworkBounds, AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP)
        if (onOpenAlbumWithAnchor != null && anchor != null) { onOpenAlbumWithAnchor(album, anchor); true } else { onOpenAlbum(album); false }
    }
    val onAlbumLongClick = buildLibraryAlbumLongClickAction(boundsRef, anticipationState, true, onLongPress, openAlbumTile, openAlbumFromPreview)
    Column(
        modifier = modifier
            .testTag("library_album_card_${album.id}")
            .libraryAlbumCardAutomationTarget(album = album, occurrence = 1, onOpen = { openAlbumTile(album) }, onLongClick = onAlbumLongClick)
            .amContextMenuAnchorTrigger(
                onTap = { openAlbumTile(album) },
                anchorId = sourceKey,
                anticipationState = anticipationState,
                onOpenMenu = { anchorY, anchorBounds ->
                    val triggerBounds = captureEntityPreviewTriggerBounds(
                        anchorY, anchorBounds, boundsRef, anticipationState, squareFallbackFromTop = true,
                    )
                    onLongPress(triggerBounds, openAlbumTile, openAlbumFromPreview)
                },
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val zoomController = LocalAlbumZoomController.current
        AmCoverArtwork(
            request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
            contentDescription = album.title,
            shape = AmArtworkRadii.GridCardShape,
            deferColdLoad = deferColdLoad,
            onPainterLoaded = { painter -> zoomController?.registerSourceCoverPainter(sourceKey, painter) },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
                .liquidMenuPressAnticipation(anticipationState, AmArtworkRadii.GridCardShape, colors.isDark),
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(28.dp),
                )
            },
        )
        Text(
            text = album.title,
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.labelPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = formatLibraryGridAlbumSubtitle(album),
            style = AmTheme.typography.caption1,
            color = colors.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
