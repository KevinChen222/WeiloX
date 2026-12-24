package com.amplayer.navidrome.ui.artist

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.resolveArtistTopBarIsOverHero
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec

@Composable
internal fun ArtistIos26Content(
    contentState: ArtistDetailContentState,
    resolvedPage: ArtistResolvedPageData,
    topSongsUiState: ArtistTopSongsUiState,
    songRowActions: ArtistSongRowActions,
    discographyBaseState: ArtistDiscographyRailUiState,
    albumCardActions: ArtistAlbumCardActions,
    pluginSectionActions: ArtistPluginSectionActions,
    shellState: ArtistSharedShellState,
    shellActions: ArtistSharedShellActions,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val density = LocalDensity.current
    val albumZoomController = LocalAlbumZoomController.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val primaryInk = amColors.labelPrimary
    val secondaryInk = amColors.labelSecondary
    val artworkBorder = if (amColors.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val secondaryCircleFill = primaryInk.copy(alpha = 0.10f)

    var heroBitmap by remember(shellState.artistKey) { mutableStateOf<Bitmap?>(null) }
    var heroLuminanceGrid by remember(shellState.artistKey) { mutableStateOf<ArtistHeroLuminanceGrid?>(null) }
    LaunchedEffect(heroBitmap) {
        heroLuminanceGrid = heroBitmap?.let { extractHeroLuminanceGrid(it) }
    }
    val sectionRailStates = remember(shellState.artistKey) {
        mutableStateMapOf<ArtistUiSectionKind, LazyListState>().apply {
            ArtistUiSectionKind.entries.forEach { kind -> put(kind, LazyListState()) }
        }
    }
    RegisterAutomationScrollContainer(containerId = "library.artist.detail", listState = listState)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawRect(color = amColors.bgCanvas) },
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
                    heroHeightPx = heroHeightPx,
                    topBarCenterYPx = topBarMidYPx,
                )
            }
        }
        val topFeatherAlphaState = animateFloatAsState(
            targetValue = if (isOverHero) 0f else 1f,
            animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
            label = "artist_topbar_feather_alpha",
        )
        var leftIsLightHero by remember(shellState.artistKey) { mutableStateOf(!amColors.isDark) }
        var rightIsLightHero by remember(shellState.artistKey) { mutableStateOf(!amColors.isDark) }
        LaunchedEffect(
            listState,
            heroHeightPx,
            topBarTopPx,
            topBarBottomPx,
            heroLuminanceGrid,
            isOverHero,
            amColors.isDark,
        ) {
            // Skip scroll observation completely once scrolled past the hero so lower-page scrolling
            // does zero luminance work.
            if (!isOverHero) {
                val themeIsLight = !amColors.isDark
                if (leftIsLightHero != themeIsLight) leftIsLightHero = themeIsLight
                if (rightIsLightHero != themeIsLight) rightIsLightHero = themeIsLight
                return@LaunchedEffect
            }
            var leftPrevious = leftIsLightHero
            var rightPrevious = rightIsLightHero
            snapshotFlow { scrollDistanceProvider() }.collect { scrollDistancePx ->
                fun resolve(start: Float, end: Float, previous: Boolean): Boolean = resolveCornerIsLightSurface(
                    isOverHero = true,
                    isDarkTheme = amColors.isDark,
                    grid = heroLuminanceGrid,
                    scrollDistancePx = scrollDistancePx,
                    heroHeightPx = heroHeightPx,
                    topBarTopPx = topBarTopPx,
                    topBarBottomPx = topBarBottomPx,
                    leftFraction = start,
                    rightFraction = end,
                    previousIsLight = previous,
                )
                val nextLeft = resolve(0.04f, 0.18f, leftPrevious)
                val nextRight = resolve(0.70f, 0.96f, rightPrevious)
                leftPrevious = nextLeft
                rightPrevious = nextRight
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
        val shouldFreezeBackdrop = shellState.isNavTransitioning && albumZoomController?.isActive != true
        val heroState = ArtistHeroUiState(
            artist = shellState.artist,
            customArtistImagePath = shellState.customArtistImagePath,
            heroImages = resolvedPage.heroImages,
            fallbackAlbum = shellState.heroPlayableAlbums.firstOrNull(),
            canPlay = shellState.canPlay,
        )
        val heroActions = ArtistHeroActions(
            onPrimaryPlay = shellActions.onPrimaryPlay,
            onHeroBitmapLoaded = { heroBitmap = it },
        )
        val topChromeState = ArtistTopChromeUiState(
            artist = shellState.artist,
            isFavorite = shellState.isFavorite,
            canToggleFavorite = shellState.canToggleFavorite,
            canShare = shellState.canShare,
            hasCustomPhoto = !shellState.customArtistImagePath.isNullOrBlank(),
            selectedSortOrder = shellState.selectedSortOrder,
            hasPlayableContent = shellState.canPlay,
            isNavTransitioning = shellState.isNavTransitioning,
            leftGlassSpec = leftGlassSpec,
            rightGlassSpec = rightGlassSpec,
            topFeatherAlphaProvider = { topFeatherAlphaState.value },
            topChromeKey = shellState.artistTopChromeKey,
            backdrop = shellState.activeGlassBackdrop,
            canSampleBackdrop = { !shellState.isNavTransitioning && !shellState.hasActiveOverlay },
        )
        val topChromeActions = ArtistTopChromeActions(
            onBack = shellActions.onBack,
            onToggleFavorite = shellActions.onToggleFavorite,
            onShareArtist = shellActions.onShareArtist,
            onPlay = shellActions.onPrimaryPlay,
            onShuffle = shellActions.onShuffle,
            onPickCustomPhoto = shellActions.onPickCustomPhoto,
            onResetCustomPhoto = shellActions.onResetCustomPhoto,
            onSelectSortOrder = shellActions.onSelectSortOrder,
        )
        val hasTopSongs = resolvedPage.topSongs.isNotEmpty()
        val hasPluginSections = resolvedPage.pluginSections.isNotEmpty()

        CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides shellState.artistTopChromeKey) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind { drawRect(color = amColors.bgCanvas) }
                    .liquidGlassSource(
                        backdrop = shellState.activeGlassBackdrop,
                        enabled = true,
                        freezeRecording = { shouldFreezeBackdrop },
                        onDrawOverlay = if (albumZoomController?.isActive == true) {
                            { backdropOriginInRoot ->
                                albumZoomController.drawPatchedSourceArtworkInBackdrop(
                                    key = shellState.artistTopChromeKey,
                                    backdropOriginInRoot = backdropOriginInRoot,
                                    drawScope = this,
                                )
                            }
                        } else {
                            null
                        },
                        maxRecordHeightPxProvider = shellState.topBarMaxRecordHeightProvider,
                    ),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = shellState.bottomClearance + 28.dp),
                ) {
                    item(key = "artist_hero", contentType = "artist_hero") {
                        ArtistHeroSection(
                            state = heroState,
                            metrics = metrics,
                            scrollDistanceProvider = scrollDistanceProvider,
                            actions = heroActions,
                        )
                    }
                    if (hasTopSongs) {
                        item(key = "artist_top_songs", contentType = "artist_top_songs") {
                            ArtistTopSongsRail(
                                state = topSongsUiState,
                                metrics = metrics,
                                listState = shellState.songsRailListState,
                                actions = songRowActions,
                                headerTopPadding = 18.dp,
                                titleOverride = resolvedPage.topSongsPluginSection?.title,
                            )
                        }
                    }
                    itemsIndexed(
                        items = resolvedPage.pluginSections,
                        key = { _, section -> "artist_plugin_section_${section.id}" },
                        contentType = { _, _ -> "artist_plugin_section_rail" },
                    ) { index, section ->
                        val topGap = if (!hasTopSongs && index == 0) 18.dp else metrics.sectionInterGroupGap
                        val railState = rememberPluginSectionListState(section.id, shellState.artistKey)
                        ArtistPluginSectionRail(
                            section = section,
                            discographyState = discographyBaseState,
                            topSongsBaseState = topSongsUiState,
                            songRowActions = songRowActions,
                            albumActions = albumCardActions,
                            pluginActions = pluginSectionActions,
                            metrics = metrics,
                            listState = railState,
                            headerTopPadding = topGap,
                        )
                    }
                    itemsIndexed(
                        items = resolvedPage.discographySections,
                        key = { _, section -> "artist_discography_${section.kind.name}" },
                        contentType = { _, _ -> "artist_discography_rail" },
                    ) { index, section ->
                        val topGap = if (!hasTopSongs && !hasPluginSections && index == 0) 18.dp else metrics.sectionInterGroupGap
                        ArtistDiscographyRail(
                            section = section,
                            state = discographyBaseState.copy(
                                showPaginationControls = shellState.isPluginSource,
                            ),
                            metrics = metrics,
                            listState = sectionRailStates.getValue(section.kind),
                            actions = albumCardActions,
                            sourceKeyPrefix = "rail_${section.kind.name}",
                            headerTopPadding = topGap,
                        )
                    }
                    if (!resolvedPage.pluginSectionsError.isNullOrBlank()) {
                        item(key = "artist_plugin_sections_error", contentType = "artist_plugin_sections_error") {
                            ArtistPluginSectionsRetryBanner(
                                errorMessage = resolvedPage.pluginSectionsError,
                                onRetry = shellActions.onRetryPluginSections,
                                primaryInk = primaryInk,
                                secondaryInk = secondaryInk,
                                secondaryCircleFill = secondaryCircleFill,
                                horizontalPadding = metrics.horizontalPadding,
                            )
                        }
                    }
                    if (resolvedPage.discographySections.isEmpty() && resolvedPage.pluginSections.isEmpty()) {
                        item(key = "artist_discography_fallback", contentType = "artist_discography_fallback") {
                            when {
                                !contentState.errorMessage.isNullOrBlank() -> ArtistAlbumsErrorBlock(
                                    errorMessage = contentState.errorMessage,
                                    errorRemediation = contentState.errorRemediation,
                                    onOpenPluginAuth = shellActions.onOpenPluginAuth,
                                    onRetry = shellActions.onRetry,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    secondaryCircleFill = secondaryCircleFill,
                                )
                                contentState.isLoading -> ArtistDiscographySkeletonRail(
                                    metrics = metrics,
                                    surfaceColor = amColors.surfaceElevated,
                                )
                                else -> ArtistAlbumsEmptyBlock(secondaryInk = secondaryInk)
                            }
                        }
                    }
                    if (resolvedPage.similarArtists.isNotEmpty() && shellActions.onOpenSimilarArtist != null) {
                        item(key = "artist_similar_artists", contentType = "artist_similar_artists") {
                            ArtistSimilarArtistsSection(
                                similarArtists = resolvedPage.similarArtists,
                                isNavTransitioning = shellState.isNavTransitioning,
                                primaryInk = primaryInk,
                                artworkBorder = artworkBorder,
                                secondaryCircleFill = secondaryCircleFill,
                                onOpenSimilarArtist = shellActions.onOpenSimilarArtist,
                                horizontalPadding = metrics.horizontalPadding,
                                titleOverride = resolvedPage.similarArtistsPluginSection?.title,
                            )
                        }
                    }
                    item(key = "artist_biography", contentType = "artist_biography") {
                        ArtistBiographySection(
                            biography = contentState.biography,
                            metrics = metrics,
                            onOpenFullBiography = shellActions.onOpenFullBiography,
                            artistName = shellState.artist?.name,
                            origin = contentState.origin,
                            birthDate = contentState.birthDate,
                            aliases = contentState.aliases,
                            region = contentState.region,
                            genres = contentState.genres,
                        )
                    }
                }
            }
        }
        ArtistDetailTopChrome(
            state = topChromeState,
            actions = topChromeActions,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
