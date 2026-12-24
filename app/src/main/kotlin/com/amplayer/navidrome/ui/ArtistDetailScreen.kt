package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographyGrouper
import com.amplayer.navidrome.core.source.PluginArtistActionCapabilities
import com.amplayer.navidrome.core.source.PluginArtistFollowCapability
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.ui.artist.ArtistAlbumCardActions
import com.amplayer.navidrome.ui.artist.ArtistBiographyDialog
import com.amplayer.navidrome.ui.artist.ArtistDetailActions
import com.amplayer.navidrome.ui.artist.ArtistDetailAlbumsPaginationState
import com.amplayer.navidrome.ui.artist.ArtistDetailContentState
import com.amplayer.navidrome.ui.artist.ArtistDetailSongsState
import com.amplayer.navidrome.ui.artist.ArtistDiscographyRailUiState
import com.amplayer.navidrome.ui.artist.ArtistFullListDestination
import com.amplayer.navidrome.ui.artist.ArtistIos26Content
import com.amplayer.navidrome.ui.artist.ArtistPluginSectionActions
import com.amplayer.navidrome.ui.artist.ArtistSectionAllOverlay
import com.amplayer.navidrome.ui.artist.ArtistSharedShellActions
import com.amplayer.navidrome.ui.artist.ArtistSharedShellState
import com.amplayer.navidrome.ui.artist.ArtistSongRowActions
import com.amplayer.navidrome.ui.artist.ArtistTopSongsUiState
import com.amplayer.navidrome.ui.artist.buildArtistUiDiscographySections
import com.amplayer.navidrome.ui.artist.ios27.ArtistIos27Content
import com.amplayer.navidrome.ui.artist.partitionArtistAlbumsAndAppearsOn
import com.amplayer.navidrome.ui.artist.resolveArtistLayoutMetrics
import com.amplayer.navidrome.ui.artist.resolveArtistPageSections
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import kotlinx.collections.immutable.toImmutableList

@Composable
fun ArtistDetailScreen(
    contentState: ArtistDetailContentState,
    songsState: ArtistDetailSongsState,
    albumsPaginationState: ArtistDetailAlbumsPaginationState,
    actions: ArtistDetailActions,
    listState: LazyListState = rememberLazyListState(),
    handleSystemBack: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val primaryInk = amColors.labelPrimary
    val secondaryInk = amColors.labelSecondary
    val artworkBorder = if (amColors.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = actions.onScrollMinimizedChanged ?: {},
        allowUpwardExpand = false,
    )
    val activeGlassBackdrop = rememberLiquidBackdrop()
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val artistTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val polarityToken = remember { Any() }
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken,
            isLight = !amColors.isDark,
            backgroundColor = amColors.bgCanvas,
            hasExtractedBackdrop = true,
            isArtist = true,
        )
    }
    DisposableEffect(polarityRegistry, polarityToken) { onDispose { polarityRegistry?.clear(polarityToken) } }

    val artist = contentState.artistDetail?.artist ?: contentState.artistSummary
    val artistKey = artist?.id ?: contentState.artistSummary?.id
    val isPluginSource = artist?.serverId?.isPluginId == true
    val customArtistImagePath = artist?.let { customArtworkState.artistImagePath(it.serverId, it.id) }
    val launchArtistPhotoPicker = rememberCustomImagePicker { uri ->
        artist?.let { target -> customArtworkController?.importArtistImage(target.serverId, target.id, uri) }
    }
    var activeFullListDestination by remember(artistKey) { mutableStateOf<ArtistFullListDestination?>(null) }
    BackHandler(enabled = handleSystemBack && activeFullListDestination == null, onBack = actions.onBack)
    var showFullBiographyDialog by rememberSaveable(artistKey) { mutableStateOf(false) }

    var localSortOrder by rememberSaveable(artistKey, albumsPaginationState.initialSortOrder) {
        mutableStateOf(albumsPaginationState.initialSortOrder)
    }
    val selectedSortOrder = albumsPaginationState.selectedSortOrderOverride ?: localSortOrder
    val updateSortOrder: (ArtistAlbumSortOrder) -> Unit = { next ->
        localSortOrder = next
        actions.onSelectedSortOrderChange?.invoke(next)
    }
    val (primaryAlbums, combinedAppearsOnAlbums) = remember(
        artist?.id,
        isPluginSource,
        contentState.artistDetail?.albums,
        contentState.appearsOnAlbums,
    ) {
        partitionArtistAlbumsAndAppearsOn(
            artistId = artist?.id,
            isPluginSource = isPluginSource,
            detailAlbums = contentState.artistDetail?.albums.orEmpty(),
            roomAppearsOnAlbums = contentState.appearsOnAlbums,
        )
    }
    val sortedPrimaryAlbums = remember(primaryAlbums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(albums = primaryAlbums, order = selectedSortOrder)
    }
    val sortedAppearsOnAlbums = remember(combinedAppearsOnAlbums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(albums = combinedAppearsOnAlbums, order = selectedSortOrder)
    }
    val defaultDiscographySections = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums, selectedSortOrder) {
        buildArtistUiDiscographySections(
            sections = ArtistDiscographyGrouper.group(
                primaryAlbums = sortedPrimaryAlbums,
                appearsOnAlbums = sortedAppearsOnAlbums,
            ),
            sortOrder = selectedSortOrder,
        )
    }
    val sortedAlbums = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums) {
        if (sortedAppearsOnAlbums.isEmpty()) sortedPrimaryAlbums.toImmutableList()
        else (sortedPrimaryAlbums + sortedAppearsOnAlbums).distinctBy { it.id }.toImmutableList()
    }
    val heroPlayableAlbums = if (sortedPrimaryAlbums.isNotEmpty()) sortedPrimaryAlbums.toImmutableList() else sortedAlbums
    val defaultSongs = if (songsState.pluginSongs.isNotEmpty() || isPluginSource) {
        songsState.pluginSongs
    } else {
        songsState.topSongs
    }
    val resolvedPage = remember(
        contentState.pluginArtistSectionsState,
        defaultSongs,
        songsState.topSongs,
        defaultDiscographySections,
        contentState.similarArtists,
        contentState.heroImages,
        contentState.latestRelease,
        contentState.featuredRelease,
        isPluginSource,
    ) {
        resolveArtistPageSections(
            pluginSectionsState = contentState.pluginArtistSectionsState,
            defaultTopSongs = defaultSongs,
            pluginInfoTopSongs = if (isPluginSource) songsState.topSongs else kotlinx.collections.immutable.persistentListOf(),
            defaultDiscographySections = defaultDiscographySections,
            defaultSimilarArtists = contentState.similarArtists,
            infoHeroImages = contentState.heroImages,
            infoLatestRelease = contentState.latestRelease,
            infoFeaturedRelease = contentState.featuredRelease,
            isPluginSource = isPluginSource,
        )
    }
    val displayedSongs = resolvedPage.topSongs
    val onPlayArtistSongs = actions.onPlayArtistSongs
    val heroPrimaryPlay: () -> Unit = {
        if (displayedSongs.isNotEmpty() && onPlayArtistSongs != null) {
            onPlayArtistSongs(displayedSongs, 0)
        } else {
            heroPlayableAlbums.firstOrNull()?.let {
                actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NOW)
            }
        }
    }
    val songsRailListState = rememberSaveable(artistKey, saver = LazyListState.Saver) { LazyListState() }
    val topSongsPluginSection = resolvedPage.topSongsPluginSection
    val topSongsUiState = ArtistTopSongsUiState(
        songs = displayedSongs,
        isRankedTopSongs = resolvedPage.isRankedTopSongs,
        currentPlayingSongId = songsState.currentPlayingSongId,
        isPlaying = songsState.isPlaying,
        hasMoreSongs = topSongsPluginSection?.hasMore ?: songsState.hasMoreSongs,
        isLoadingMoreSongs = topSongsPluginSection?.isLoadingMore ?: songsState.isLoadingMoreSongs,
        loadMoreSongsError = topSongsPluginSection?.loadMoreError ?: songsState.loadMoreSongsError,
        isDarkSurface = amColors.isDark,
        primaryInk = primaryInk,
        secondaryInk = secondaryInk,
        dividerColor = amColors.separatorHairline,
        artworkBorder = artworkBorder,
    )
    val songRowActions = ArtistSongRowActions(
        onPlaySongAtIndex = { index -> onPlayArtistSongs?.invoke(displayedSongs, index); Unit },
        onOpenAllSongs = { activeFullListDestination = ArtistFullListDestination.Songs },
        onGoToAlbum = actions.onOpenAlbum,
        onGoToArtists = actions.onGoToArtists,
        onLoadMoreSongs = if (topSongsPluginSection != null) {
            {
                if (!topSongsPluginSection.loadMoreError.isNullOrBlank()) {
                    actions.onRetryPluginSection(topSongsPluginSection.id)
                } else {
                    actions.onLoadMorePluginSection(topSongsPluginSection.id)
                }
            }
        } else {
            actions.onLoadMoreSongs
        },
    )
    val albumCardActions = ArtistAlbumCardActions(
        onOpenAlbum = actions.onOpenAlbum,
        onOpenAlbumWithAnchor = actions.onOpenAlbumWithAnchor,
        onPlayAlbumQuick = actions.onPlayAlbumQuick,
        onGoToArtists = actions.onGoToArtists,
        onOpenSectionAll = { kind -> activeFullListDestination = ArtistFullListDestination.Discography(kind) },
        onLoadMoreAlbums = actions.onLoadMoreAlbums,
    )
    val pluginSectionActions = ArtistPluginSectionActions(
        onOpenSectionAll = { sectionId, title ->
            activeFullListDestination = ArtistFullListDestination.PluginSection(sectionId, title)
        },
        onLoadMoreSection = actions.onLoadMorePluginSection,
        onRetrySection = actions.onRetryPluginSection,
        onPlaylistClick = actions.onPlaylistClick,
        onPlaySongs = { songs, idx -> onPlayArtistSongs?.invoke(songs, idx); Unit },
        onOpenArtist = actions.onOpenSimilarArtist,
    )
    val discographyBaseState = ArtistDiscographyRailUiState(
        artistKey = artistKey,
        selectedSortOrder = selectedSortOrder,
        hasMoreAlbums = albumsPaginationState.hasMoreAlbums,
        isLoadingMoreAlbums = albumsPaginationState.isLoadingMoreAlbums,
        loadMoreAlbumsError = albumsPaginationState.loadMoreAlbumsError,
        showPaginationControls = isPluginSource,
        isDarkSurface = amColors.isDark,
        primaryInk = primaryInk,
        secondaryInk = secondaryInk,
        artworkBorder = artworkBorder,
    )
    val actionCapabilities = contentState.actionCapabilities
    val followCap = actionCapabilities?.followCapability
    val canPlay = (heroPlayableAlbums.isNotEmpty() || (displayedSongs.isNotEmpty() && onPlayArtistSongs != null)) &&
        actionCapabilities?.canPlay != false
    val isFavorite = resolveArtistIsFavorite(
        artistIsStarred = artist?.isStarred == true,
        actionCapabilities = actionCapabilities,
    )
    val canToggleFavorite = artist != null &&
        actions.onToggleFavoriteArtist != null &&
        followCap != PluginArtistFollowCapability.NONE &&
        followCap != PluginArtistFollowCapability.READ_ONLY
    val canShare = artist != null && actions.onShareArtist != null && actionCapabilities?.canShare != false
    val shellState = ArtistSharedShellState(
        artist = artist,
        artistKey = artistKey,
        isPluginSource = isPluginSource,
        customArtistImagePath = customArtistImagePath,
        selectedSortOrder = selectedSortOrder,
        sortedAlbums = sortedAlbums,
        heroPlayableAlbums = heroPlayableAlbums,
        displayedSongs = displayedSongs,
        canPlay = canPlay,
        isFavorite = isFavorite,
        canToggleFavorite = canToggleFavorite,
        canShare = canShare,
        activeGlassBackdrop = activeGlassBackdrop,
        topBarMaxRecordHeightProvider = topBarMaxRecordHeightProvider,
        artistTopChromeKey = artistTopChromeKey,
        bottomClearance = bottomClearance,
        isNavTransitioning = isNavTransitioning,
        hasActiveOverlay = activeFullListDestination != null || showFullBiographyDialog,
        songsRailListState = songsRailListState,
    )
    val shellActions = ArtistSharedShellActions(
        onBack = actions.onBack,
        onPrimaryPlay = heroPrimaryPlay,
        onShuffle = { artist?.let { target -> actions.onShuffleArtist(target, sortedAlbums, displayedSongs) } },
        onToggleFavorite = actions.onToggleFavoriteArtist?.let { cb -> artist?.let { target -> { cb(target) } } },
        onShareArtist = actions.onShareArtist,
        onPickCustomPhoto = launchArtistPhotoPicker,
        onResetCustomPhoto = { artist?.let { target -> customArtworkController?.resetArtistImage(target.serverId, target.id) } },
        onSelectSortOrder = updateSortOrder,
        onOpenFullList = { destination -> activeFullListDestination = destination },
        onOpenFullBiography = { showFullBiographyDialog = true },
        onOpenSimilarArtist = actions.onOpenSimilarArtist,
        onPlaylistClick = actions.onPlaylistClick,
        onLoadMorePluginSection = actions.onLoadMorePluginSection,
        onRetryPluginSection = actions.onRetryPluginSection,
        onRetryPluginSections = actions.onRetryPluginSections,
        onRetry = actions.onRetry,
        onOpenPluginAuth = actions.onOpenPluginAuth,
    )

    LaunchedEffect(
        artistKey,
        selectedSortOrder,
        displayedSongs.size,
        resolvedPage.discographySections.size,
        resolvedPage.pluginSections.size,
        contentState.artistPageStyle,
    ) {
        dockBackdropSignal?.requestSettledSample()
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawRect(color = amColors.bgCanvas) }
            .testTag("artist_detail_screen"),
    ) {
        val metrics = resolveArtistLayoutMetrics(maxWidth)
        val contentSemantics = if (activeFullListDestination != null) {
            Modifier.clearAndSetSemantics {}
        } else {
            Modifier
        }
        Box(modifier = Modifier.fillMaxSize().then(contentSemantics)) {
            when (contentState.artistPageStyle) {
                ArtistPageStyle.IOS_26 -> ArtistIos26Content(
                    contentState = contentState,
                    resolvedPage = resolvedPage,
                    topSongsUiState = topSongsUiState,
                    songRowActions = songRowActions,
                    discographyBaseState = discographyBaseState,
                    albumCardActions = albumCardActions,
                    pluginSectionActions = pluginSectionActions,
                    shellState = shellState,
                    shellActions = shellActions,
                    listState = listState,
                )
                ArtistPageStyle.IOS_27 -> ArtistIos27Content(
                    contentState = contentState,
                    resolvedPage = resolvedPage,
                    topSongsUiState = topSongsUiState,
                    songRowActions = songRowActions,
                    discographyBaseState = discographyBaseState,
                    albumCardActions = albumCardActions,
                    pluginSectionActions = pluginSectionActions,
                    shellState = shellState,
                    shellActions = shellActions,
                    listState = listState,
                )
            }
        }
        activeFullListDestination?.let { destination ->
            ArtistSectionAllOverlay(
                destination = destination,
                metrics = metrics,
                resolvedPage = resolvedPage,
                songsState = topSongsUiState,
                songActions = songRowActions,
                discographyState = discographyBaseState,
                albumActions = albumCardActions,
                pluginActions = pluginSectionActions,
                topChromeKey = artistTopChromeKey,
                onDismiss = { activeFullListDestination = null },
            )
        }
        ArtistBiographyDialog(
            visible = showFullBiographyDialog,
            artistName = artist?.name,
            biography = contentState.biography,
            onDismiss = { showFullBiographyDialog = false },
        )
    }
}

internal fun resolveArtistIsFavorite(
    artistIsStarred: Boolean,
    actionCapabilities: PluginArtistActionCapabilities?,
): Boolean {
    if (artistIsStarred) return true
    val followCap = actionCapabilities?.followCapability
    return (followCap == PluginArtistFollowCapability.READ_ONLY ||
        followCap == PluginArtistFollowCapability.READ_WRITE) &&
        actionCapabilities.isFollowed == true
}
