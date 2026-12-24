package com.amplayer.navidrome.ui.artist.ios27

import android.graphics.Bitmap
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.ui.artist.ArtistAlbumCardActions
import com.amplayer.navidrome.ui.artist.ArtistAlbumsEmptyBlock
import com.amplayer.navidrome.ui.artist.ArtistAlbumsErrorBlock
import com.amplayer.navidrome.ui.artist.ArtistBiographySection
import com.amplayer.navidrome.ui.artist.ArtistDetailContentState
import com.amplayer.navidrome.ui.artist.ArtistDiscographyRail
import com.amplayer.navidrome.ui.artist.ArtistDiscographyRailUiState
import com.amplayer.navidrome.ui.artist.ArtistDiscographySkeletonRail
import com.amplayer.navidrome.ui.artist.ArtistFullListDestination
import com.amplayer.navidrome.ui.artist.ArtistPluginSectionActions
import com.amplayer.navidrome.ui.artist.ArtistPluginSectionRail
import com.amplayer.navidrome.ui.artist.ArtistPluginSectionsRetryBanner
import com.amplayer.navidrome.ui.artist.ArtistResolvedPageData
import com.amplayer.navidrome.ui.artist.ArtistSharedShellActions
import com.amplayer.navidrome.ui.artist.ArtistSharedShellState
import com.amplayer.navidrome.ui.artist.ArtistSimilarArtistsSection
import com.amplayer.navidrome.ui.artist.ArtistSongRowActions
import com.amplayer.navidrome.ui.artist.ArtistTopChromeActions
import com.amplayer.navidrome.ui.artist.ArtistTopChromeUiState
import com.amplayer.navidrome.ui.artist.ArtistTopSongsUiState
import com.amplayer.navidrome.ui.artist.ArtistUiSectionKind
import com.amplayer.navidrome.ui.artist.rememberPluginSectionListState
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import kotlinx.coroutines.launch

@Composable
internal fun ArtistIos27Content(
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
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val albumZoomController = LocalAlbumZoomController.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val paletteTheme = rememberArtistIos27PaletteTheme(contentState, resolvedPage, shellState)
    val overscroll = rememberArtistIos27OverscrollController(shellState.artistKey, listState)
    var heroBitmap by remember(shellState.artistKey) { mutableStateOf<Bitmap?>(null) }
    val sectionRailStates = remember(shellState.artistKey) {
        mutableStateMapOf<ArtistUiSectionKind, LazyListState>().apply {
            ArtistUiSectionKind.entries.forEach { kind -> put(kind, LazyListState()) }
        }
    }
    RegisterAutomationScrollContainer(containerId = "library.artist.detail", listState = listState)

    val effectiveCanPlay = shellState.canPlay
    val effectiveCanToggleFavorite = shellState.canToggleFavorite
    val effectiveIsFavorite = shellState.isFavorite
    val effectiveCanShare = shellState.canShare
    val hasBiography = !contentState.biography.isNullOrBlank()
    val hasBioOrProfile = hasBiography ||
        !contentState.origin.isNullOrBlank() ||
        !contentState.birthDate.isNullOrBlank() ||
        contentState.aliases.isNotEmpty() ||
        !contentState.region.isNullOrBlank() ||
        contentState.genres.isNotEmpty()

    val spotlightRelease = remember(
        resolvedPage.latestRelease,
        resolvedPage.featuredRelease,
        shellState.heroPlayableAlbums,
        discographyBaseState.hasMoreAlbums,
    ) {
        resolveIos27SpotlightRelease(
            explicitLatest = resolvedPage.latestRelease,
            explicitFeatured = resolvedPage.featuredRelease,
            primaryAlbums = shellState.heroPlayableAlbums,
            hasMoreAlbums = discographyBaseState.hasMoreAlbums,
        )
    }
    val mergedRails = remember(resolvedPage.discographySections, resolvedPage.pluginSections) {
        mergeIos27DiscographyAndPluginRails(
            discographySections = resolvedPage.discographySections,
            pluginSections = resolvedPage.pluginSections,
        )
    }
    val ios27TopSongsState = remember(topSongsUiState, paletteTheme) {
        topSongsUiState.copy(
            isDarkSurface = paletteTheme.isDarkSurface,
            primaryInk = paletteTheme.primaryInk,
            secondaryInk = paletteTheme.secondaryInk,
            dividerColor = paletteTheme.dividerColor,
            artworkBorder = paletteTheme.artworkBorder,
        )
    }
    val ios27DiscographyState = remember(discographyBaseState, shellState.isPluginSource, paletteTheme) {
        discographyBaseState.copy(
            showPaginationControls = shellState.isPluginSource,
            isDarkSurface = paletteTheme.isDarkSurface,
            primaryInk = paletteTheme.primaryInk,
            secondaryInk = paletteTheme.secondaryInk,
            artworkBorder = paletteTheme.artworkBorder,
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .drawBehind { drawRect(color = paletteTheme.backdropColor) },
    ) {
        val metrics = remember(maxWidth) { resolveArtistIos27LayoutMetrics(maxWidth.value) }
        val sharedMetrics = remember(metrics) { metrics.toSharedArtistLayoutMetrics() }
        val screenWidthPx = with(density) { metrics.screenWidth.toPx().coerceAtLeast(1f) }
        val heroHeightPx = with(density) { metrics.heroHeight.toPx().coerceAtLeast(1f) }
        val avgSectionHeightPx = with(density) { 260.dp.toPx() }
        val scrollOffsetProvider: () -> Float = remember(listState, heroHeightPx, avgSectionHeightPx) {
            {
                computeIos27ScrollOffsetPx(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                    heroForegroundHeightPx = heroHeightPx,
                    averageSectionHeightPx = avgSectionHeightPx,
                )
            }
        }
        val chromeGlass = rememberArtistIos27ChromeGlassState(
            artistKey = shellState.artistKey,
            listState = listState,
            heroBitmap = heroBitmap,
            heroHeightPx = heroHeightPx,
            screenWidthPx = screenWidthPx,
            statusBarTopDp = statusBarTopDp,
            scrollOffsetProvider = scrollOffsetProvider,
            isDarkSurface = paletteTheme.isDarkSurface,
            glassPalette = paletteTheme.glassPalette,
        )
        val shouldFreezeBackdrop = shellState.isNavTransitioning && albumZoomController?.isActive != true
        val heroVisualState = ArtistIos27HeroVisualState(
            artist = shellState.artist,
            customArtistImagePath = shellState.customArtistImagePath,
            heroImages = resolvedPage.heroImages,
            fallbackAlbum = shellState.heroPlayableAlbums.firstOrNull(),
            backdropColor = paletteTheme.backdropColor,
            isDarkSurface = paletteTheme.isDarkSurface,
            primaryInk = paletteTheme.primaryInk,
            sideButtonFill = paletteTheme.sideButtonFill,
            playIconTint = paletteTheme.playIconTint,
        )
        val heroForegroundState = ArtistIos27HeroForegroundState(
            artistName = shellState.artist?.name ?: stringResource(R.string.bm_artist),
            canPlay = effectiveCanPlay,
            hasBioOrProfile = hasBioOrProfile,
            isFavorite = effectiveIsFavorite,
            canToggleFavorite = effectiveCanToggleFavorite,
            primaryInk = paletteTheme.primaryInk,
            sideButtonFill = paletteTheme.sideButtonFill,
            playIconTint = paletteTheme.playIconTint,
            isDarkSurface = paletteTheme.isDarkSurface,
        )
        val heroForegroundActions = ArtistIos27HeroForegroundActions(
            onOpenInfo = {
                if (hasBiography) {
                    shellActions.onOpenFullBiography()
                } else if (hasBioOrProfile) {
                    val lastIndex = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                    coroutineScope.launch { listState.animateScrollToItem(lastIndex) }
                }
            },
            onPlayPrimary = shellActions.onPrimaryPlay,
            onToggleFavorite = shellActions.onToggleFavorite,
        )
        val topChromeState = ArtistTopChromeUiState(
            artist = shellState.artist,
            isFavorite = effectiveIsFavorite,
            canToggleFavorite = effectiveCanToggleFavorite,
            canShare = effectiveCanShare,
            hasCustomPhoto = !shellState.customArtistImagePath.isNullOrBlank(),
            selectedSortOrder = shellState.selectedSortOrder,
            hasPlayableContent = effectiveCanPlay,
            isNavTransitioning = shellState.isNavTransitioning,
            leftGlassSpec = chromeGlass.leftSpec,
            rightGlassSpec = chromeGlass.rightSpec,
            topFeatherAlphaProvider = chromeGlass.topFeatherAlphaProvider,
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

        CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides shellState.artistTopChromeKey) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val depth = computeIos27BackdropDepthDarkening(scrollOffsetProvider(), screenWidthPx)
                        val darkened = if (paletteTheme.isDarkSurface) {
                            lerp(paletteTheme.backdropColor, Color.Black, depth * 0.30f)
                        } else {
                            lerp(paletteTheme.backdropColor, Color.Black, depth * 0.03f)
                        }
                        drawRect(color = darkened)
                    }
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
                ArtistIos27HeroBackgroundLayer(
                    state = heroVisualState,
                    metrics = metrics,
                    scrollOffsetProvider = scrollOffsetProvider,
                    overscrollStateProvider = overscroll.stateProvider,
                    onHeroBitmapLoaded = { heroBitmap = it },
                    modifier = Modifier.align(Alignment.TopCenter),
                )

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(overscroll.connection)
                        .graphicsLayer {
                            translationY = overscroll.stateProvider().foregroundShiftPx
                        },
                    contentPadding = PaddingValues(bottom = shellState.bottomClearance + 26.dp),
                ) {
                    item(key = "artist_ios27_hero", contentType = "artist_ios27_hero") {
                        ArtistIos27HeroForeground(
                            state = heroForegroundState,
                            metrics = metrics,
                            actions = heroForegroundActions,
                        )
                    }
                    if (spotlightRelease != null) {
                        item(key = "artist_ios27_latest_release", contentType = "artist_ios27_latest_release") {
                            ArtistIos27LatestReleaseCard(
                                spotlight = spotlightRelease,
                                artistKey = shellState.artistKey,
                                metrics = metrics,
                                style = paletteTheme.latestCardStyle,
                                actions = albumCardActions,
                            )
                        }
                    }
                    if (resolvedPage.topSongs.isNotEmpty()) {
                        item(key = "artist_ios27_top_songs", contentType = "artist_ios27_top_songs") {
                            ArtistIos27TopSongsSection(
                                state = ios27TopSongsState,
                                metrics = metrics,
                                actions = songRowActions,
                                topPadding = 25.dp,
                                titleOverride = resolvedPage.topSongsPluginSection?.title,
                            )
                        }
                    }
                    itemsIndexed(
                        items = mergedRails,
                        key = { _, rail -> rail.stableKey },
                        contentType = { _, rail ->
                            when (rail) {
                                is Ios27ContentRailItem.Discography -> "ios27_discography_rail"
                                is Ios27ContentRailItem.Plugin -> "ios27_plugin_rail"
                            }
                        },
                    ) { _, rail ->
                        when (rail) {
                            is Ios27ContentRailItem.Discography -> ArtistDiscographyRail(
                                section = rail.section,
                                state = ios27DiscographyState,
                                metrics = sharedMetrics,
                                listState = sectionRailStates.getValue(rail.section.kind),
                                actions = albumCardActions,
                                sourceKeyPrefix = "ios27_rail_${rail.section.kind.name}",
                                cardWidth = metrics.squareCardSize,
                                cardCornerRadius = metrics.cardCornerRadius,
                                horizontalPadding = metrics.horizontalPadding,
                                cardSpacing = metrics.cardSpacing,
                                headerTopPadding = metrics.sectionInterGroupGap,
                                headerBottomPadding = metrics.sectionHeaderToContentGap,
                            )
                            is Ios27ContentRailItem.Plugin -> ArtistPluginSectionRail(
                                section = rail.section,
                                discographyState = ios27DiscographyState,
                                topSongsBaseState = ios27TopSongsState,
                                songRowActions = songRowActions,
                                albumActions = albumCardActions,
                                pluginActions = pluginSectionActions,
                                metrics = sharedMetrics,
                                listState = rememberPluginSectionListState(rail.section.id, shellState.artistKey),
                                cardWidth = metrics.squareCardSize,
                                cardCornerRadius = metrics.cardCornerRadius,
                                horizontalPadding = metrics.horizontalPadding,
                                cardSpacing = metrics.cardSpacing,
                                headerTopPadding = metrics.sectionInterGroupGap,
                                headerBottomPadding = metrics.sectionHeaderToContentGap,
                            )
                        }
                    }
                    if (!resolvedPage.pluginSectionsError.isNullOrBlank()) {
                        item(key = "artist_plugin_sections_error", contentType = "artist_plugin_sections_error") {
                            ArtistPluginSectionsRetryBanner(
                                errorMessage = resolvedPage.pluginSectionsError,
                                onRetry = shellActions.onRetryPluginSections,
                                primaryInk = paletteTheme.primaryInk,
                                secondaryInk = paletteTheme.secondaryInk,
                                secondaryCircleFill = paletteTheme.sideButtonFill,
                                horizontalPadding = metrics.horizontalPadding,
                            )
                        }
                    }
                    if (mergedRails.isEmpty() && resolvedPage.topSongs.isEmpty()) {
                        item(key = "artist_discography_fallback", contentType = "artist_discography_fallback") {
                            when {
                                !contentState.errorMessage.isNullOrBlank() -> ArtistAlbumsErrorBlock(
                                    errorMessage = contentState.errorMessage,
                                    errorRemediation = contentState.errorRemediation,
                                    onOpenPluginAuth = shellActions.onOpenPluginAuth,
                                    onRetry = shellActions.onRetry,
                                    primaryInk = paletteTheme.primaryInk,
                                    secondaryInk = paletteTheme.secondaryInk,
                                    secondaryCircleFill = paletteTheme.sideButtonFill,
                                )
                                contentState.isLoading -> ArtistDiscographySkeletonRail(
                                    metrics = sharedMetrics,
                                    surfaceColor = paletteTheme.sideButtonFill,
                                )
                                else -> ArtistAlbumsEmptyBlock(secondaryInk = paletteTheme.secondaryInk)
                            }
                        }
                    }
                    if (resolvedPage.similarArtists.isNotEmpty() && shellActions.onOpenSimilarArtist != null) {
                        item(key = "artist_similar_artists", contentType = "artist_similar_artists") {
                            ArtistSimilarArtistsSection(
                                similarArtists = resolvedPage.similarArtists,
                                isNavTransitioning = shellState.isNavTransitioning,
                                primaryInk = paletteTheme.primaryInk,
                                artworkBorder = paletteTheme.artworkBorder,
                                secondaryCircleFill = paletteTheme.sideButtonFill,
                                onOpenSimilarArtist = shellActions.onOpenSimilarArtist,
                                horizontalPadding = metrics.horizontalPadding,
                                avatarSize = metrics.similarAvatarSize,
                                itemSpacing = metrics.cardSpacing,
                                showChevron = resolvedPage.similarArtists.size > 3 ||
                                    resolvedPage.similarArtistsPluginSection?.hasMore == true,
                                onHeaderClick = {
                                    shellActions.onOpenFullList(ArtistFullListDestination.SimilarArtists)
                                },
                                headerTopPadding = metrics.sectionInterGroupGap,
                                titleOverride = resolvedPage.similarArtistsPluginSection?.title,
                            )
                        }
                    }
                    if (hasBioOrProfile) {
                        item(key = "artist_biography", contentType = "artist_biography") {
                            ArtistBiographySection(
                                biography = contentState.biography,
                                metrics = sharedMetrics,
                                onOpenFullBiography = shellActions.onOpenFullBiography,
                                artistName = shellState.artist?.name,
                                origin = contentState.origin,
                                birthDate = contentState.birthDate,
                                aliases = contentState.aliases,
                                region = contentState.region,
                                genres = contentState.genres,
                                topSpacing = metrics.sectionInterGroupGap,
                            )
                        }
                    }
                }
            }
        }

        ArtistIos27TopChrome(
            state = topChromeState,
            actions = topChromeActions,
            scrimBaseColor = paletteTheme.backdropColor,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
