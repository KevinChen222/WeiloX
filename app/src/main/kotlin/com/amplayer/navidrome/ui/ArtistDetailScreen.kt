package com.amplayer.navidrome.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.*
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.*
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographyGrouper
import com.amplayer.navidrome.ui.artist.*
import com.amplayer.navidrome.ui.common.*
import com.amplayer.navidrome.ui.navigation.*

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
    val density = LocalDensity.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val albumZoomController = LocalAlbumZoomController.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current
    val primaryInk = amColors.labelPrimary
    val secondaryInk = amColors.labelSecondary
    val artworkBorder = if (amColors.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val secondaryCircleFill = primaryInk.copy(alpha = 0.10f)
    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = actions.onScrollMinimizedChanged ?: {},
        allowUpwardExpand = false,
    )
    val activeGlassBackdrop = rememberLiquidBackdrop()
    val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()
    val artistTopChromeKey = remember { AlbumZoomTopChromeKey() }
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val polarityToken = remember { Any() }
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken, isLight = !amColors.isDark,
            backgroundColor = amColors.bgCanvas, hasExtractedBackdrop = true, isArtist = true,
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
    var heroBitmap by remember(artistKey) { mutableStateOf<Bitmap?>(null) }
    var heroLuminanceGrid by remember(artistKey) { mutableStateOf<ArtistHeroLuminanceGrid?>(null) }
    LaunchedEffect(heroBitmap) { heroLuminanceGrid = heroBitmap?.let { extractHeroLuminanceGrid(it) } }
    var localSortOrder by rememberSaveable(artistKey, albumsPaginationState.initialSortOrder) {
        mutableStateOf(albumsPaginationState.initialSortOrder)
    }
    val selectedSortOrder = albumsPaginationState.selectedSortOrderOverride ?: localSortOrder
    val updateSortOrder: (ArtistAlbumSortOrder) -> Unit = { next ->
        localSortOrder = next
        actions.onSelectedSortOrderChange?.invoke(next)
    }
    val (primaryAlbums, combinedAppearsOnAlbums) = remember(
        artist?.id, isPluginSource, contentState.artistDetail?.albums, contentState.appearsOnAlbums,
    ) {
        partitionArtistAlbumsAndAppearsOn(
            artistId = artist?.id, isPluginSource = isPluginSource,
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
    val discographySections = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums, selectedSortOrder) {
        buildArtistUiDiscographySections(
            sections = ArtistDiscographyGrouper.group(
                primaryAlbums = sortedPrimaryAlbums, appearsOnAlbums = sortedAppearsOnAlbums,
            ),
            sortOrder = selectedSortOrder,
        )
    }
    val sortedAlbums = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums) {
        if (sortedAppearsOnAlbums.isEmpty()) sortedPrimaryAlbums
        else (sortedPrimaryAlbums + sortedAppearsOnAlbums).distinctBy { it.id }
    }
    val heroPlayableAlbums = if (sortedPrimaryAlbums.isNotEmpty()) sortedPrimaryAlbums else sortedAlbums
    val displayedSongs = if (songsState.pluginSongs.isNotEmpty() || isPluginSource) {
        songsState.pluginSongs
    } else {
        songsState.topSongs
    }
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
    val sectionRailStates = remember(artistKey) {
        mutableStateMapOf<ArtistUiSectionKind, LazyListState>().apply {
            ArtistUiSectionKind.entries.forEach { kind -> put(kind, LazyListState()) }
        }
    }
    val topSongsUiState = ArtistTopSongsUiState(
        songs = displayedSongs, isRankedTopSongs = !isPluginSource,
        currentPlayingSongId = songsState.currentPlayingSongId, isPlaying = songsState.isPlaying,
        hasMoreSongs = songsState.hasMoreSongs, isLoadingMoreSongs = songsState.isLoadingMoreSongs,
        loadMoreSongsError = songsState.loadMoreSongsError, isDarkSurface = amColors.isDark,
        primaryInk = primaryInk, secondaryInk = secondaryInk,
        dividerColor = amColors.separatorHairline, artworkBorder = artworkBorder,
    )
    val songRowActions = ArtistSongRowActions(
        onPlaySongAtIndex = { index -> onPlayArtistSongs?.invoke(displayedSongs, index); Unit },
        onOpenAllSongs = { activeFullListDestination = ArtistFullListDestination.Songs },
        onGoToAlbum = actions.onOpenAlbum, onGoToArtists = actions.onGoToArtists,
        onLoadMoreSongs = actions.onLoadMoreSongs,
    )
    val albumCardActions = ArtistAlbumCardActions(
        onOpenAlbum = actions.onOpenAlbum, onOpenAlbumWithAnchor = actions.onOpenAlbumWithAnchor,
        onPlayAlbumQuick = actions.onPlayAlbumQuick, onGoToArtists = actions.onGoToArtists,
        onOpenSectionAll = { kind -> activeFullListDestination = ArtistFullListDestination.Discography(kind) },
        onLoadMoreAlbums = actions.onLoadMoreAlbums,
    )
    val discographyBaseState = ArtistDiscographyRailUiState(
        artistKey = artistKey, selectedSortOrder = selectedSortOrder,
        hasMoreAlbums = albumsPaginationState.hasMoreAlbums,
        isLoadingMoreAlbums = albumsPaginationState.isLoadingMoreAlbums,
        loadMoreAlbumsError = albumsPaginationState.loadMoreAlbumsError,
        showPaginationControls = isPluginSource, isDarkSurface = amColors.isDark,
        primaryInk = primaryInk, secondaryInk = secondaryInk, artworkBorder = artworkBorder,
    )
    LaunchedEffect(artistKey, selectedSortOrder, displayedSongs.size, discographySections.size) {
        dockBackdropSignal?.requestSettledSample()
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
            .drawBehind { drawRect(color = amColors.bgCanvas) }
            .testTag("artist_detail_screen"),
    ) {
        val metrics = resolveArtistLayoutMetrics(maxWidth)
        val heroHeightPx = with(density) { metrics.heroHeight.toPx().coerceAtLeast(1f) }
        val topBarTopPx = with(density) { (statusBarTopDp + DetailCornerChromeMetrics.TopOffset).toPx() }
        val topBarBottomPx = with(density) {
            (statusBarTopDp + DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight).toPx()
        }
        val topBarMidYPx = with(density) {
            (statusBarTopDp + DetailCornerChromeMetrics.TopBarCenterOffsetFromStatusBar).toPx()
        }
        val scrollDistanceProvider: () -> Float = remember(listState, heroHeightPx) {
            { computeArtistHeroScrollDistancePx(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, heroHeightPx) }
        }
        val isOverHero by remember(listState, heroHeightPx, topBarMidYPx) {
            derivedStateOf {
                resolveArtistTopBarIsOverHero(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                    heroHeightPx = heroHeightPx, topBarCenterYPx = topBarMidYPx,
                )
            }
        }
        val topFeatherAlphaState = animateFloatAsState(
            targetValue = if (isOverHero) 0f else 1f,
            animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
            label = "artist_topbar_feather_alpha",
        )
        var leftIsLightHero by remember(artistKey) { mutableStateOf(!amColors.isDark) }
        var rightIsLightHero by remember(artistKey) { mutableStateOf(!amColors.isDark) }
        LaunchedEffect(
            listState, heroHeightPx, topBarTopPx, topBarBottomPx, heroLuminanceGrid, isOverHero, amColors.isDark,
        ) {
            var leftPrevious = leftIsLightHero
            var rightPrevious = rightIsLightHero
            snapshotFlow { scrollDistanceProvider() }.collect { scrollDistancePx ->
                fun resolve(start: Float, end: Float, previous: Boolean): Boolean = resolveCornerIsLightSurface(
                    isOverHero = isOverHero, isDarkTheme = amColors.isDark, grid = heroLuminanceGrid,
                    scrollDistancePx = scrollDistancePx, heroHeightPx = heroHeightPx,
                    topBarTopPx = topBarTopPx, topBarBottomPx = topBarBottomPx,
                    leftFraction = start, rightFraction = end, previousIsLight = previous,
                )
                val nextLeft = resolve(0.04f, 0.18f, leftPrevious)
                val nextRight = resolve(0.70f, 0.96f, rightPrevious)
                leftPrevious = nextLeft; rightPrevious = nextRight
                if (leftIsLightHero != nextLeft) leftIsLightHero = nextLeft
                if (rightIsLightHero != nextRight) rightIsLightHero = nextRight
            }
        }
        val leftGlassSpec = remember(leftIsLightHero, isOverHero) {
            resolveDetailCornerGlassSpec(isLightSurface = leftIsLightHero, palette = null, isOverHeroArtwork = isOverHero)
        }
        val rightGlassSpec = remember(rightIsLightHero, isOverHero) {
            resolveDetailCornerGlassSpec(isLightSurface = rightIsLightHero, palette = null, isOverHeroArtwork = isOverHero)
        }
        val shouldFreezeBackdrop = isNavTransitioning && albumZoomController?.isActive != true
        val heroState = ArtistHeroUiState(
            artist = artist, customArtistImagePath = customArtistImagePath,
            fallbackAlbum = heroPlayableAlbums.firstOrNull(),
            canPlay = heroPlayableAlbums.isNotEmpty() || (displayedSongs.isNotEmpty() && onPlayArtistSongs != null),
            isNavTransitioning = isNavTransitioning,
        )
        val heroActions = ArtistHeroActions(
            onPrimaryPlay = heroPrimaryPlay,
            onHeroBitmapLoaded = { heroBitmap = it },
        )
        val topChromeState = ArtistTopChromeUiState(
            artist = artist, isFavorite = artist?.isStarred == true,
            canToggleFavorite = artist != null && actions.onToggleFavoriteArtist != null,
            hasCustomPhoto = !customArtistImagePath.isNullOrBlank(), selectedSortOrder = selectedSortOrder,
            hasPlayableContent = heroState.canPlay, isNavTransitioning = isNavTransitioning,
            leftGlassSpec = leftGlassSpec, rightGlassSpec = rightGlassSpec,
            topFeatherAlphaProvider = { topFeatherAlphaState.value }, topChromeKey = artistTopChromeKey,
            backdrop = activeGlassBackdrop,
            canSampleBackdrop = { !isNavTransitioning && activeFullListDestination == null && !showFullBiographyDialog },
        )
        val topChromeActions = ArtistTopChromeActions(
            onBack = actions.onBack,
            onToggleFavorite = actions.onToggleFavoriteArtist?.let { callback ->
                artist?.let { target -> { callback(target) } }
            },
            onPlay = heroPrimaryPlay,
            onShuffle = { artist?.let { target -> actions.onShuffleArtist(target, sortedAlbums, displayedSongs) } },
            onPickCustomPhoto = launchArtistPhotoPicker,
            onResetCustomPhoto = {
                artist?.let { target -> customArtworkController?.resetArtistImage(target.serverId, target.id) }
            },
            onSelectSortOrder = updateSortOrder,
        )

        CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides artistTopChromeKey) {
            Box(
                modifier = Modifier.fillMaxSize()
                    .drawBehind { drawRect(color = amColors.bgCanvas) }
                    .liquidGlassSource(
                        backdrop = activeGlassBackdrop,
                        enabled = true,
                        freezeRecording = { shouldFreezeBackdrop },
                        onDrawOverlay = if (albumZoomController?.isActive == true) {
                            { backdropOriginInRoot ->
                                albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                    key = artistTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                            }
                        } else {
                            null
                        },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                    ),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = bottomClearance + 28.dp),
                ) {
                    item(key = "artist_hero", contentType = "artist_hero") {
                        ArtistHeroSection(
                            state = heroState, metrics = metrics,
                            scrollDistanceProvider = scrollDistanceProvider, actions = heroActions,
                        )
                    }
                    if (displayedSongs.isNotEmpty()) {
                        item(key = "artist_top_songs", contentType = "artist_top_songs") {
                            ArtistTopSongsRail(
                                state = topSongsUiState, metrics = metrics,
                                listState = songsRailListState, actions = songRowActions,
                            )
                        }
                    }
                    itemsIndexed(
                        items = discographySections,
                        key = { _, section -> "artist_discography_${section.kind.name}" },
                        contentType = { _, _ -> "artist_discography_rail" },
                    ) { index, section ->
                        ArtistDiscographyRail(
                            section = section,
                            state = discographyBaseState.copy(
                                showPaginationControls = index == discographySections.lastIndex && isPluginSource,
                            ),
                            metrics = metrics,
                            listState = sectionRailStates.getValue(section.kind),
                            actions = albumCardActions,
                        )
                    }
                    if (discographySections.isEmpty()) {
                        item(key = "artist_discography_fallback", contentType = "artist_discography_fallback") {
                            when {
                                !contentState.errorMessage.isNullOrBlank() -> ArtistAlbumsErrorBlock(
                                    errorMessage = contentState.errorMessage.orEmpty(),
                                    errorRemediation = contentState.errorRemediation,
                                    onOpenPluginAuth = actions.onOpenPluginAuth, onRetry = actions.onRetry,
                                    primaryInk = primaryInk, secondaryInk = secondaryInk,
                                    secondaryCircleFill = secondaryCircleFill,
                                )
                                contentState.isLoading -> ArtistDiscographySkeletonRail(
                                    metrics = metrics, surfaceColor = amColors.surfaceElevated,
                                )
                                else -> ArtistAlbumsEmptyBlock(secondaryInk = secondaryInk)
                            }
                        }
                    }
                    if (contentState.similarArtists.isNotEmpty() && actions.onOpenSimilarArtist != null) {
                        item(key = "artist_similar_artists", contentType = "artist_similar_artists") {
                            ArtistSimilarArtistsSection(
                                similarArtists = contentState.similarArtists,
                                isNavTransitioning = isNavTransitioning, primaryInk = primaryInk,
                                artworkBorder = artworkBorder, secondaryCircleFill = secondaryCircleFill,
                                onOpenSimilarArtist = actions.onOpenSimilarArtist,
                            )
                        }
                    }
                    if (!contentState.biography.isNullOrBlank()) {
                        item(key = "artist_biography", contentType = "artist_biography") {
                            ArtistBiographySection(
                                biography = contentState.biography, metrics = metrics,
                                onOpenFullBiography = { showFullBiographyDialog = true },
                                artistName = artist?.name,
                            )
                        }
                    }
                }
            }
        }
        ArtistDetailTopChrome(
            state = topChromeState, actions = topChromeActions,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        activeFullListDestination?.let { destination ->
            ArtistSectionAllOverlay(
                destination = destination, metrics = metrics,
                songsState = topSongsUiState, songActions = songRowActions,
                discographySections = discographySections, discographyState = discographyBaseState,
                albumActions = albumCardActions, onDismiss = { activeFullListDestination = null },
            )
        }
        ArtistBiographyDialog(
            visible = showFullBiographyDialog, artistName = artist?.name,
            biography = contentState.biography, onDismiss = { showFullBiographyDialog = false },
        )
    }
}
