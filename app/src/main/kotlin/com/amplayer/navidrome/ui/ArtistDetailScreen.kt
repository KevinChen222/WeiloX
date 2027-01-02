package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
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
import com.amplayer.navidrome.ui.artist.ArtistRootChromeBridge
import com.amplayer.navidrome.ui.artist.ArtistSectionAllBody
import com.amplayer.navidrome.ui.artist.ArtistSectionAutomationAndBackGuard
import com.amplayer.navidrome.ui.artist.ArtistSectionNavHolder
import com.amplayer.navidrome.ui.artist.ArtistSectionNavStage
import com.amplayer.navidrome.ui.artist.ArtistSectionTopChromeHost
import com.amplayer.navidrome.ui.artist.ArtistSharedShellActions
import com.amplayer.navidrome.ui.artist.ArtistSharedShellState
import com.amplayer.navidrome.ui.artist.ArtistSongRowActions
import com.amplayer.navidrome.ui.artist.ArtistTopChromeActions
import com.amplayer.navidrome.ui.artist.ArtistTopChromeUiState
import com.amplayer.navidrome.ui.artist.ArtistTopSongsUiState
import com.amplayer.navidrome.ui.artist.buildArtistUiDiscographySections
import com.amplayer.navidrome.ui.artist.createArtistTopChromeOverlayPatch
import com.amplayer.navidrome.ui.artist.ios27.ArtistIos27Content
import com.amplayer.navidrome.ui.artist.partitionArtistAlbumsAndAppearsOn
import com.amplayer.navidrome.ui.artist.resolveArtistLayoutMetrics
import com.amplayer.navidrome.ui.artist.resolveArtistPageSections
import com.amplayer.navidrome.ui.artist.shouldEnableArtistTopChromeBackdrop
import com.amplayer.navidrome.ui.artist.shouldFreezeArtistTopChromeBackdrop
import com.amplayer.navidrome.ui.artist.shouldSampleArtistTopChromeGlass
import com.amplayer.navidrome.ui.artist.shouldSuppressArtistTopChromeBackdropForAlbumZoom
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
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
    isOuterBackBlocked: () -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val isNavTransitioning = LocalIsNavTransitioning.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val albumZoomController = LocalAlbumZoomController.current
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

    val artist = contentState.artistDetail?.artist ?: contentState.artistSummary
    val artistKey = artist?.id ?: contentState.artistSummary?.id
    val isPluginSource = artist?.serverId?.isPluginId == true
    val customArtistImagePath = artist?.let { customArtworkState.artistImagePath(it.serverId, it.id) }
    val launchArtistPhotoPicker = rememberCustomImagePicker { uri ->
        artist?.let { target -> customArtworkController?.importArtistImage(target.serverId, target.id, uri) }
    }

    val sectionAllCanvasSpec = remember(amColors.isDark) {
        resolveDetailCornerGlassSpec(isLightSurface = !amColors.isDark, palette = null, isOverHeroArtwork = false)
    }
    val chromeBridge = remember(artistKey) {
        ArtistRootChromeBridge(defaultSpec = sectionAllCanvasSpec, defaultBaseColor = amColors.bgCanvas)
    }

    var showFullBiographyDialog by rememberSaveable(artistKey) { mutableStateOf(false) }

    var localSortOrder by rememberSaveable(artistKey, albumsPaginationState.initialSortOrder) {
        mutableStateOf(albumsPaginationState.initialSortOrder)
    }
    val selectedSortOrder = albumsPaginationState.selectedSortOrderOverride ?: localSortOrder
    val updateSortOrder: (ArtistAlbumSortOrder) -> Unit = remember(artistKey, actions.onSelectedSortOrderChange) {
        { next ->
            localSortOrder = next
            actions.onSelectedSortOrderChange?.invoke(next)
        }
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
    val heroPrimaryPlay: () -> Unit = remember(displayedSongs, onPlayArtistSongs, heroPlayableAlbums, actions.onPlayAlbumQuick) {
        {
            if (displayedSongs.isNotEmpty() && onPlayArtistSongs != null) {
                onPlayArtistSongs(displayedSongs, 0)
            } else {
                heroPlayableAlbums.firstOrNull()?.let {
                    actions.onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NOW)
                }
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

    key(artistKey) {
        val activeSectionRouteKeyState = rememberSaveable(artistKey) { mutableStateOf<String?>(null) }
        val sectionNavHolder = remember(artistKey) { ArtistSectionNavHolder() }
        val destinationRegistry = remember(artistKey) { mutableStateMapOf<String, ArtistFullListDestination>() }
        val openFullList: (ArtistFullListDestination) -> Unit = remember(artistKey) {
            { destination ->
                if (activeSectionRouteKeyState.value == null) {
                    destinationRegistry[destination.routeKey] = destination
                    activeSectionRouteKeyState.value = destination.routeKey
                }
            }
        }
        val popSection: () -> Unit = remember(artistKey) { { activeSectionRouteKeyState.value = null } }
        val isNavTransitioningState = rememberUpdatedState(isNavTransitioning)
        val showBioState = rememberUpdatedState(showFullBiographyDialog)
        val isOccludedByAlbumZoomState = remember(albumZoomController) {
            derivedStateOf { shouldSuppressArtistTopChromeBackdropForAlbumZoom(albumZoomController) }
        }
        val topBarBackdropEnabledState = remember(isOccludedByAlbumZoomState, browseBackdropAllowed) {
            derivedStateOf { shouldEnableArtistTopChromeBackdrop(isOccludedByAlbumZoomState.value, browseBackdropAllowed()) }
        }
        val freezeBackdropProvider = remember(sectionNavHolder, albumZoomController, artistTopChromeKey) {
            { shouldFreezeArtistTopChromeBackdrop(isNavTransitioningState.value, sectionNavHolder.isTransitioning, albumZoomController?.shouldFreezeSourceTopChromeBackdrop(artistTopChromeKey) == true) }
        }
        val scrimCanSampleProvider = remember(sectionNavHolder, topBarBackdropEnabledState) {
            { shouldSampleArtistTopChromeGlass(topBarBackdropEnabledState.value, showBioState.value, isNavTransitioningState.value || sectionNavHolder.isTransitioning) }
        }
        val buttonsCanSampleProvider = remember(topBarBackdropEnabledState) {
            { shouldSampleArtistTopChromeGlass(topBarBackdropEnabledState.value, showBioState.value) }
        }
        val isNavTransitioningProvider = remember { { isNavTransitioningState.value } }

        ArtistSectionAutomationAndBackGuard(
            activeSectionRouteKeyState = activeSectionRouteKeyState,
            handleSystemBack = handleSystemBack,
            onRootBack = actions.onBack,
            onPopSection = popSection,
        )

        val songRowActions = remember(displayedSongs, onPlayArtistSongs, openFullList, actions, topSongsPluginSection) {
            ArtistSongRowActions(
                onPlaySongAtIndex = { index -> onPlayArtistSongs?.invoke(displayedSongs, index); Unit },
                onOpenAllSongs = { openFullList(ArtistFullListDestination.Songs) },
                onGoToAlbum = actions.onOpenAlbum,
                onGoToArtists = actions.onGoToArtists,
                onLoadMoreSongs = topSongsPluginSection?.let { sec ->
                    {
                        if (!sec.loadMoreError.isNullOrBlank()) actions.onRetryPluginSection(sec.id)
                        else actions.onLoadMorePluginSection(sec.id)
                    }
                } ?: actions.onLoadMoreSongs,
            )
        }
        val albumCardActions = remember(actions, openFullList) {
            ArtistAlbumCardActions(
                onOpenAlbum = actions.onOpenAlbum,
                onOpenAlbumWithAnchor = actions.onOpenAlbumWithAnchor,
                onPlayAlbumQuick = actions.onPlayAlbumQuick,
                onGoToArtists = actions.onGoToArtists,
                onOpenSectionAll = { kind -> openFullList(ArtistFullListDestination.Discography(kind)) },
                onLoadMoreAlbums = actions.onLoadMoreAlbums,
            )
        }
        val pluginSectionActions = remember(actions, openFullList, onPlayArtistSongs) {
            ArtistPluginSectionActions(
                onOpenSectionAll = { sectionId, title -> openFullList(ArtistFullListDestination.PluginSection(sectionId, title)) },
                onLoadMoreSection = actions.onLoadMorePluginSection,
                onRetrySection = actions.onRetryPluginSection,
                onPlaylistClick = actions.onPlaylistClick,
                onPlaySongs = { songs, idx -> onPlayArtistSongs?.invoke(songs, idx); Unit },
                onOpenArtist = actions.onOpenSimilarArtist,
            )
        }
        val shellState = ArtistSharedShellState(
            artist = artist, artistKey = artistKey, isPluginSource = isPluginSource,
            customArtistImagePath = customArtistImagePath, selectedSortOrder = selectedSortOrder,
            sortedAlbums = sortedAlbums, heroPlayableAlbums = heroPlayableAlbums,
            displayedSongs = displayedSongs, canPlay = canPlay, isFavorite = isFavorite,
            canToggleFavorite = canToggleFavorite, canShare = canShare,
            activeGlassBackdrop = activeGlassBackdrop,
            topBarMaxRecordHeightProvider = topBarMaxRecordHeightProvider,
            artistTopChromeKey = artistTopChromeKey, bottomClearance = bottomClearance,
            isNavTransitioning = isNavTransitioning, hasActiveOverlay = showFullBiographyDialog,
            songsRailListState = songsRailListState,
        )
        val shellActions = remember(
            actions, artist, sortedAlbums, displayedSongs, heroPrimaryPlay,
            launchArtistPhotoPicker, customArtworkController, updateSortOrder, openFullList,
        ) {
            ArtistSharedShellActions(
                onBack = actions.onBack,
                onPrimaryPlay = heroPrimaryPlay,
                onShuffle = { artist?.let { target -> actions.onShuffleArtist(target, sortedAlbums, displayedSongs) } },
                onToggleFavorite = actions.onToggleFavoriteArtist?.let { cb -> artist?.let { target -> { cb(target) } } },
                onShareArtist = actions.onShareArtist,
                onPickCustomPhoto = launchArtistPhotoPicker,
                onResetCustomPhoto = { artist?.let { target -> customArtworkController?.resetArtistImage(target.serverId, target.id) } },
                onSelectSortOrder = updateSortOrder,
                onOpenFullList = openFullList,
                onOpenFullBiography = { showFullBiographyDialog = true },
                onOpenSimilarArtist = actions.onOpenSimilarArtist,
                onPlaylistClick = actions.onPlaylistClick,
                onLoadMorePluginSection = actions.onLoadMorePluginSection,
                onRetryPluginSection = actions.onRetryPluginSection,
                onRetryPluginSections = actions.onRetryPluginSections,
                onRetry = actions.onRetry,
                onOpenPluginAuth = actions.onOpenPluginAuth,
            )
        }
        val baseTopChromeState = ArtistTopChromeUiState(
            artist = artist, isFavorite = isFavorite, canToggleFavorite = canToggleFavorite,
            canShare = canShare, hasCustomPhoto = !customArtistImagePath.isNullOrBlank(),
            selectedSortOrder = selectedSortOrder, hasPlayableContent = canPlay,
            isIos27Style = contentState.artistPageStyle == ArtistPageStyle.IOS_27,
            chromeBridge = chromeBridge, staticFallbackSpec = sectionAllCanvasSpec,
            sectionAllCanvasSpec = sectionAllCanvasSpec,
            slideCoverProvider = sectionNavHolder.readSlideCover,
            isNavTransitioningProvider = isNavTransitioningProvider,
            isSectionTransitioningProvider = sectionNavHolder.readIsTransitioning,
            topChromeKey = artistTopChromeKey, backdrop = activeGlassBackdrop,
            scrimCanSampleBackdrop = scrimCanSampleProvider,
            buttonsCanSampleBackdrop = buttonsCanSampleProvider,
        )
        val topChromeActions = remember(shellActions, actions.onBack, popSection) {
            ArtistTopChromeActions(
                onBack = { if (activeSectionRouteKeyState.value != null) popSection() else actions.onBack() },
                onToggleFavorite = shellActions.onToggleFavorite,
                onShareArtist = shellActions.onShareArtist,
                onPlay = shellActions.onPrimaryPlay,
                onShuffle = shellActions.onShuffle,
                onPickCustomPhoto = shellActions.onPickCustomPhoto,
                onResetCustomPhoto = shellActions.onResetCustomPhoto,
                onSelectSortOrder = shellActions.onSelectSortOrder,
            )
        }

        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .drawBehind { drawRect(color = amColors.bgCanvas) }
                .testTag("artist_detail_screen"),
        ) {
            val metrics = resolveArtistLayoutMetrics(maxWidth)
            val overlayPatch = remember(albumZoomController, artistTopChromeKey) {
                createArtistTopChromeOverlayPatch(albumZoomController, artistTopChromeKey)
            }
            CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides artistTopChromeKey) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .liquidGlassSource(
                            backdrop = activeGlassBackdrop,
                            enabled = topBarBackdropEnabledState.value,
                            freezeRecording = freezeBackdropProvider,
                            onDrawOverlay = overlayPatch,
                            maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                        ),
                ) {
                    ArtistSectionNavStage(
                        activeSectionRouteKeyState = activeSectionRouteKeyState,
                        destinationRegistry = destinationRegistry,
                        showFullBiographyDialog = showFullBiographyDialog,
                        isOuterBackBlocked = isOuterBackBlocked,
                        sectionNavHolder = sectionNavHolder,
                        bgCanvas = amColors.bgCanvas,
                        resolvedPage = resolvedPage,
                        onPopSection = popSection,
                        rootContent = {
                            when (contentState.artistPageStyle) {
                                ArtistPageStyle.IOS_26 -> ArtistIos26Content(
                                    contentState, resolvedPage, topSongsUiState, songRowActions,
                                    discographyBaseState, albumCardActions, pluginSectionActions,
                                    shellState, shellActions, chromeBridge, listState,
                                )
                                ArtistPageStyle.IOS_27 -> ArtistIos27Content(
                                    contentState, resolvedPage, topSongsUiState, songRowActions,
                                    discographyBaseState, albumCardActions, pluginSectionActions,
                                    shellState, shellActions, chromeBridge, listState,
                                )
                            }
                        },
                        sectionBodyContent = { destination, isTopRoute ->
                            ArtistSectionAllBody(
                                destination, metrics, resolvedPage, topSongsUiState, songRowActions,
                                discographyBaseState, albumCardActions, pluginSectionActions,
                                chromeBridge, isTopRoute,
                            )
                        },
                    )
                }
            }

            ArtistSectionTopChromeHost(
                activeSectionRouteKeyState = activeSectionRouteKeyState,
                destinationRegistry = destinationRegistry,
                resolvedPage = resolvedPage,
                isRankedTopSongs = topSongsUiState.isRankedTopSongs,
                baseChromeState = baseTopChromeState,
                actions = topChromeActions,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            if (activeSectionRouteKeyState.value != null) {
                val sectionPolarityToken = remember { Any() }
                SideEffect {
                    polarityRegistry?.update(
                        token = sectionPolarityToken,
                        isLight = !amColors.isDark,
                        backgroundColor = amColors.bgCanvas,
                        hasExtractedBackdrop = true,
                        isArtist = true,
                    )
                }
                DisposableEffect(polarityRegistry, sectionPolarityToken) {
                    onDispose { polarityRegistry?.clear(sectionPolarityToken) }
                }
            }
            ArtistBiographyDialog(showFullBiographyDialog, artist?.name, contentState.biography) { showFullBiographyDialog = false }
        }
    }
}

internal fun resolveArtistIsFavorite(artistIsStarred: Boolean, actionCapabilities: PluginArtistActionCapabilities?): Boolean {
    if (artistIsStarred) return true
    val followCap = actionCapabilities?.followCapability
    return (followCap == PluginArtistFollowCapability.READ_ONLY || followCap == PluginArtistFollowCapability.READ_WRITE) &&
        actionCapabilities.isFollowed == true
}
