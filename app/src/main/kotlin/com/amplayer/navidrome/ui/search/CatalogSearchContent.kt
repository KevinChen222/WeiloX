package com.amplayer.navidrome.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.ui.common.RootTabLargeTitleHeader
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.AmPinnedGlassTopBar
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcon
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandParentRoute
import com.amplayer.navidrome.ui.navigation.LocalMochiCardExpandRegistry
import com.amplayer.navidrome.ui.navigation.MochiCardExpandKey
import com.amplayer.navidrome.ui.navigation.mochiCardExpandSource
import com.amplayer.navidrome.ui.UserAvatarButton
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.ArtistAvatarArtwork
import com.amplayer.navidrome.ui.common.SongActions
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.common.captureEntityPreviewTriggerBounds
import com.amplayer.navidrome.ui.common.rateSongCallbackFor
import com.amplayer.navidrome.ui.common.toPreviewCard
import com.amplayer.navidrome.ui.navigation.BindDockBackdropScrollState
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.playlists.PlaylistActions
import com.amplayer.navidrome.ui.server.avatarInitial
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.showAlbumMenu
import com.amplayer.navidrome.ui.showSongMenu
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import ui.feice.mochi.basic.MochiEmptyState
import ui.feice.mochi.basic.Text

@Composable
internal fun SearchBrowseContent(
    activeServer: ServerConfig?,
    genres: ImmutableList<Genre>,
    genreCoverLookup: Map<String, SubsonicCoverRequest>,
    onEnsureGenreCovers: (List<String>) -> Unit = {},
    listState: LazyListState,
    isPageActive: Boolean,
    onOpenSettings: (() -> Unit)?,
    onOpenGenre: (String) -> Unit,
) {
    val colors = AmTheme.colors
    val bottomClearance = LocalAmBottomChromePadding.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val albumZoomController = LocalAlbumZoomController.current
    val isOccludedByAlbumZoom = albumZoomController != null &&
        albumZoomController.isActive &&
        albumZoomController.phase == JellyZoomPhase.SETTLED
    val collapseState = rememberLargeTitleCollapseState(listState)
    RegisterAutomationScrollContainer("search.browse", listState = listState, collapseState = collapseState)
    BindDockBackdropScrollState(listState)
    val density = LocalDensity.current
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                AmTopChromeMetrics.backdropMaxRecordContentHeight().roundToPx()
            }
        }
    }
    val topBarBackdrop = rememberLiquidBackdrop()
    var isTopBarGlassVisible by remember { mutableStateOf(false) }
    val topBarBackdropEnabled = (collapseState.isPinned || isTopBarGlassVisible) &&
        isPageActive &&
        !isOccludedByAlbumZoom &&
        browseBackdropAllowed()

    val displayGenres = remember(activeServer?.id, genres) {
        if (activeServer == null || activeServer.isPlugin) {
            emptyList()
        } else {
            genres.ifEmpty {
                listOf("Electronic", "Pop", "Jazz", "Classical", "Rock", "Ambient").map {
                    Genre(name = it, serverId = activeServer.id)
                }
            }
        }
    }
    val genreRows = remember(displayGenres) { displayGenres.chunked(2) }
    val latestOnEnsureGenreCovers by rememberUpdatedState(onEnsureGenreCovers)
    LaunchedEffect(activeServer?.id, activeServer?.musicFolderId, isPageActive, genreRows) {
        if (activeServer == null || activeServer.isPlugin || !isPageActive || genreRows.isEmpty()) {
            return@LaunchedEffect
        }
        snapshotFlow {
            if (listState.isScrollInProgress) {
                null
            } else {
                val visibleRowIndices = listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    val key = info.key as? String ?: return@mapNotNull null
                    if (!key.startsWith("genre_row_")) return@mapNotNull null
                    key.removePrefix("genre_row_").substringBefore('_').toIntOrNull()
                }
                val firstRow = visibleRowIndices.minOrNull() ?: 0
                val lastRow = (visibleRowIndices.maxOrNull() ?: minOf(5, genreRows.lastIndex))
                    .plus(2)
                    .coerceAtMost(genreRows.lastIndex)
                if (firstRow > lastRow) {
                    emptyList<String>()
                } else {
                    buildList<String> {
                        for (rowIdx in firstRow..lastRow) {
                            genreRows[rowIdx].forEach { add(it.name) }
                        }
                    }
                }
            }
        }
            .filterNotNull()
            .distinctUntilChanged()
            .collect { visibleGenreNames ->
                if (visibleGenreNames.isNotEmpty()) {
                    latestOnEnsureGenreCovers(visibleGenreNames)
                }
            }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgCanvas),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .liquidGlassSource(
                    backdrop = topBarBackdrop,
                    enabled = topBarBackdropEnabled,
                    freezeRecording = { isNavTransitioning },
                    maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                )
                .background(colors.bgCanvas)
                .testTag("search_list"),
            contentPadding = PaddingValues(bottom = bottomClearance + 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "search_large_header") {
                RootTabLargeTitleHeader(
                    title = stringResource(R.string.bm_search_title),
                    collapseState = collapseState,
                    trailingContent = if (activeServer != null && onOpenSettings != null) {
                        {
                            UserAvatarButton(
                                initial = activeServer.avatarInitial(),
                                onClick = onOpenSettings,
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            if (activeServer == null) {
                item(key = "search_no_server") {
                    Text(
                        text = stringResource(R.string.bm_search_connect_subsonic_prompt),
                        style = AmTheme.typography.subhead,
                        color = colors.labelSecondary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }
            } else if (activeServer.isPlugin) {
                item(key = "search_plugin_browse_hint") {
                    MochiEmptyState(
                        title = activeServer.name,
                        message = stringResource(R.string.plugin_search_empty_body),
                        icon = {
                            WeiloMochiIcon(
                                spec = WeiloMochiIcons.ExtensionPuzzle,
                                size = 40.dp,
                                tint = colors.labelTertiary,
                            )
                        },
                        modifier = Modifier
                            .padding(top = 48.dp)
                            .testTag("search_plugin_browse_hint"),
                    )
                }
            } else {
                itemsIndexed(items = genreRows, key = { idx, pair -> "genre_row_${idx}_${pair.first().name}" }) { _, pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { genre ->
                            GenreBrowseCard(
                                genre = genre,
                                coverRequest = genreCoverLookup[genre.name.trim().lowercase(Locale.ROOT)],
                                onClick = { onOpenGenre(genre.name) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        AmPinnedGlassTopBar(
            title = stringResource(R.string.bm_search_title), visible = collapseState.isPinned,
            backdrop = topBarBackdrop,
            canSampleBackdrop = { topBarBackdropEnabled }, onGlassVisibleChanged = { isTopBarGlassVisible = it },
            useProgressiveScrim = true, showCollapsedTitle = false,
        )
    }
}

internal fun LazyListScope.catalogActiveSearchItems(
    colors: AmColors,
    activeServer: ServerConfig,
    searchQuery: String,
    scopeFilter: SearchScopeFilter,
    onScopeFilterChange: (SearchScopeFilter) -> Unit,
    searchState: SearchUiResult,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    contextMenu: AmContextMenuState?,
    playlistActions: PlaylistActions,
    songActions: SongActions,
    dismissKeyboard: () -> Unit,
    onCommitSearch: (String) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenArtist: (Artist) -> Unit,
    onPlaySong: (Song) -> Unit,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onPlayLaterSong: (Song) -> Unit,
) {
    item(key = "search_meta_row", contentType = "search_meta") {
        val sourceLabel = when (searchState.source) {
            SearchSource.ONLINE_SUBSONIC -> stringResource(R.string.bm_search_source_online)
            SearchSource.OFFLINE_FTS -> stringResource(R.string.bm_search_source_offline)
        }
        val statusLabel = if (searchState.isLoading) stringResource(R.string.bm_search_searching) else sourceLabel
        SearchSourceMetaRow(
            sourceName = activeServer.displayName(),
            statusLabel = statusLabel,
        )
    }

    item(key = "search_filters_and_source", contentType = "search_filters") {
        val scopeLabels = SearchScopeFilter.entries.map { stringResource(it.labelRes) }
        val selectedScopeIndex = SearchScopeFilter.entries.indexOf(scopeFilter).coerceAtLeast(0)
        val scopeAutoMod = SearchScopeFilter.entries.indices.fold(Modifier as Modifier) { acc, idx ->
            val filter = SearchScopeFilter.entries[idx]
            val key = filter.name.lowercase()
            acc.automationTarget("search.tab", AutomationTargetType.BUTTON, label = scopeLabels[idx], dataId = key, entryId = key, selected = idx == selectedScopeIndex, onClick = { onScopeFilterChange(filter) })
        }
        WeiloMochiSegmentedControl(
            items = scopeLabels, selectedIndex = selectedScopeIndex,
            onSelect = { idx -> SearchScopeFilter.entries.getOrNull(idx)?.let(onScopeFilterChange) },
            height = 34.dp, optionTestTag = { idx -> "search_filter_${SearchScopeFilter.entries[idx].name.lowercase()}" },
            modifier = Modifier.fillMaxWidth().then(scopeAutoMod).padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
        )
    }

    if (searchState.isLoading) {
        item(key = "search_loading", contentType = "search_status") {
            WeiloMochiTrackListSkeleton(
                loading = true,
                rowCount = 6,
                showRankSlot = false,
                showArtwork = true,
                artworkSize = 46.dp,
                artworkShape = if (scopeFilter == SearchScopeFilter.ARTISTS) CircleShape else AmShapes.ArtworkThumb,
                firstRowCircularArtwork = scopeFilter == SearchScopeFilter.ALL,
                showSubtitle = true,
                showTrailingActionSlot = false,
                rowMinHeight = 62.dp,
                horizontalPadding = 20.dp,
                verticalRowPadding = 8.dp,
                itemSpacing = 12.dp,
                dividerStartIndent = 78.dp,
            )
        }
    } else if (searchState.results.isEmpty) {
        item(key = "search_empty", contentType = "search_status") {
            Text(
                text = stringResource(R.string.bm_search_no_results, searchState.query),
                style = AmTheme.typography.subhead,
                color = colors.labelSecondary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
        }
    } else {
        val showArtists = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ARTISTS
        if (showArtists && searchState.results.artists.isNotEmpty()) {
            item(key = "search_artists_header", contentType = "section_header") {
                Text(
                    text = stringResource(R.string.bm_search_scope_artists),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            itemsIndexed(
                items = searchState.results.artists,
                key = { _, a -> "sr_ar_${a.id}" },
                contentType = { _, _ -> "search_artist_row" },
            ) { index, artist ->
                val artistRowInteraction = remember { MutableInteractionSource() }
                val mochiCardRegistry = LocalMochiCardExpandRegistry.current
                val parentRoute = LocalMochiCardExpandParentRoute.current
                val artistExpandKey = remember(artist.serverId, artist.id) { MochiCardExpandKey.ArtistRow(artist.serverId, artist.id) }
                val artistSourceId = "catalog_search_artist_${artist.id}"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .mochiCardExpandSource(artistExpandKey, artistSourceId, 14.dp, colors.bgCanvas)
                        .weiloTrackRowPressFeedback(interactionSource = artistRowInteraction)
                        .clickable(interactionSource = artistRowInteraction, indication = null) {
                            dismissKeyboard(); onCommitSearch(searchQuery)
                            mochiCardRegistry?.selectSourceForNextTransition(artistExpandKey, parentRoute, artistSourceId)
                            onOpenArtist(artist)
                        }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ArtistAvatarArtwork(
                        artist = artist, tier = CoverArtTier.THUMBNAIL_240, contentDescription = artist.name,
                        shape = CircleShape, modifier = Modifier.size(44.dp),
                        placeholderContent = { Text(text = artist.name.take(1).uppercase(), style = AmTheme.typography.headline, color = colors.brandText) },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = artist.name, style = AmTheme.typography.body, color = colors.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(text = pluralStringResource(R.plurals.bm_search_artist_albums_subtitle_plural, artist.albumCount, artist.albumCount), style = AmTheme.typography.caption1, color = colors.labelSecondary)
                    }
                }
                if (index < searchState.results.artists.lastIndex) { AmHairlineDivider(startIndent = 76.dp) }
            }
        }

        val showAlbums = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.ALBUMS
        if (showAlbums && searchState.results.albums.isNotEmpty()) {
            item(key = "search_albums_header", contentType = "section_header") {
                Text(
                    text = stringResource(R.string.bm_search_scope_albums),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            itemsIndexed(
                items = searchState.results.albums,
                key = { _, al -> "sr_al_${al.id}" },
                contentType = { _, _ -> "search_album_row" },
            ) { index, album ->
                val sourceKey = "catalog_search_album_${index}_${album.id}"
                val coverCoordsRef = remember(sourceKey) { arrayOfNulls<LayoutCoordinates>(1) }
                val anticipationState = rememberLiquidMenuPressAnticipationState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weiloTrackRowPressFeedback()
                        .amContextMenuAnchorTrigger(
                            onTap = { dismissKeyboard(); onCommitSearch(searchQuery); onOpenAlbum(album) },
                            anchorId = sourceKey,
                            anticipationState = anticipationState,
                            onOpenMenu = { anchorY, anchorBounds ->
                                val triggerBounds = captureEntityPreviewTriggerBounds(
                                    anchorY, anchorBounds, coverCoordsRef[0], anticipationState, squareFallbackFromTop = false,
                                )
                                contextMenu?.showAlbumMenu(
                                    album = album,
                                    anchorYFraction = triggerBounds.anchorY,
                                    anchorBoundsInRoot = triggerBounds.restingAnchorBounds,
                                    anchorId = sourceKey,
                                    previewCard = triggerBounds.toPreviewCard(
                                        title = album.title,
                                        subtitle = album.displayArtist,
                                        coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                                        sourceCornerRadiusDp = AmArtworkRadii.ListThumbDp,
                                        onPreviewClick = { _ -> dismissKeyboard(); onCommitSearch(searchQuery); onOpenAlbum(album); false },
                                    ),
                                    onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                    onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                    onOpenDetail = onOpenAlbum,
                                    onToggleFavorite = songActions::toggleStarAlbum,
                                    onAddToPlaylist = { target -> dismissKeyboard(); playlistActions.addAlbum(target) },
                                    onGoToArtists = songActions::goToArtists,
                                )
                            },
                        )
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AmCoverArtwork(
                        request = SubsonicCoverRequest.from(album, CoverArtTier.THUMBNAIL_240),
                        contentDescription = album.title,
                        shape = AmShapes.ArtworkThumb,
                        modifier = Modifier
                            .size(46.dp)
                            .onPlaced { coords -> if (coords.isAttached) coverCoordsRef[0] = coords }
                            .liquidMenuPressAnticipation(anticipationState, AmShapes.ArtworkThumb, colors.isDark),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = album.title,
                            style = AmTheme.typography.body.copy(fontWeight = FontWeight.Medium),
                            color = colors.labelPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.bm_search_album_subtitle, album.displayArtist),
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (index < searchState.results.albums.lastIndex) {
                    AmHairlineDivider(startIndent = 78.dp)
                }
            }
        }

        val showSongs = scopeFilter == SearchScopeFilter.ALL || scopeFilter == SearchScopeFilter.SONGS
        if (showSongs && searchState.results.songs.isNotEmpty()) {
            item(key = "search_songs_header", contentType = "section_header") {
                Text(
                    text = stringResource(R.string.bm_search_scope_songs),
                    style = AmTheme.typography.headline,
                    color = colors.labelPrimary,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            itemsIndexed(
                items = searchState.results.songs,
                key = { _, s -> "sr_sg_${s.id}" },
                contentType = { _, _ -> "search_song_row" },
            ) { index, song ->
                val isCurrent = song.id == currentPlayingSongId
                val rowInteraction = remember { MutableInteractionSource() }
                val rowIndication = amTrackRowPressIndication()
                val moreActionsLabel = stringResource(R.string.bm_more_actions)
                val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                    contextMenu?.showSongMenu(
                        song = song,
                        anchorYFraction = anchorY,
                        anchorBoundsInRoot = anchorBounds,
                        onPlayNext = onPlayNextSong,
                        onPlayLater = onPlayLaterSong,
                        showQueueActions = true,
                        onToggleStar = songActions::toggleStar,
                        onAddToPlaylist = { target ->
                            dismissKeyboard()
                            playlistActions.add(listOf(target))
                        },
                        onGoToAlbum = songActions::goToAlbum,
                        onGoToArtists = songActions::goToArtists,
                        onShowMediaInfo = songActions::showMediaInfo,
                        onRateSong = songActions.rateSongCallbackFor(song),
                    )
                }
                TrackSwipeActionRow(
                    itemKey = "sr_sg_${index}_${song.id}",
                    song = song,
                    onPlayNext = { onPlayNextSong(song) },
                    onPlayLater = { onPlayLaterSong(song) },
                    onToggleFavorite = { songActions.toggleStar(song) },
                    onAddToPlaylist = {
                        dismissKeyboard()
                        playlistActions.add(listOf(song))
                    },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(AmHardwareShapes.SearchField)
                                .clickable(
                                    interactionSource = rowInteraction,
                                    indication = rowIndication,
                                    onClick = {
                                        dismissKeyboard()
                                        onCommitSearch(searchQuery)
                                        onPlaySong(song)
                                    },
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AmCoverArtwork(
                                request = SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240),
                                contentDescription = song.title,
                                shape = AmShapes.ArtworkThumb,
                                modifier = Modifier.size(44.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = song.title,
                                    style = AmTheme.typography.body.copy(
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = if (isCurrent) colors.brandText else colors.labelPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.bm_search_song_subtitle, song.displayArtist),
                                    style = AmTheme.typography.caption1,
                                    color = colors.labelSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isCurrent) {
                                AmNowPlayingEqualizerBars(isPlaying = isPlaying)
                            }
                        }
                        AmTrackMoreButton(
                            tint = colors.labelSecondary,
                            anchorId = "catalog_search_song_more_${song.id}",
                            testTag = "catalog_search_song_more_${song.id}",
                            contentDescription = moreActionsLabel,
                            onClickLabel = moreActionsLabel,
                            onOpenMenu = openSongMenu,
                        )
                    }
                }
                if (index < searchState.results.songs.lastIndex) {
                    AmHairlineDivider(startIndent = 76.dp)
                }
            }
        }
    }
}
