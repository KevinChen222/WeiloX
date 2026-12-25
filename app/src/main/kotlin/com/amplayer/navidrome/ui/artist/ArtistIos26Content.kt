package com.amplayer.navidrome.ui.artist

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.ui.DetailCornerChromeMetrics
import com.amplayer.navidrome.ui.DetailCornerGlassSpec
import com.amplayer.navidrome.ui.LocalAlbumBackdropPolarityRegistry
import com.amplayer.navidrome.ui.computeAlbumTopScrimAlpha
import com.amplayer.navidrome.ui.lerpDetailCornerGlassSpec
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
    chromeBridge: ArtistRootChromeBridge,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val amColors = AmTheme.colors
    val density = LocalDensity.current
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val primaryInk = amColors.labelPrimary
    val secondaryInk = amColors.labelSecondary
    val artworkBorder = if (amColors.isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
    val secondaryCircleFill = primaryInk.copy(alpha = 0.10f)

    val selectedHeroImage = remember(resolvedPage.heroImages) {
        selectBestArtistHeroImage(resolvedPage.heroImages, targetAspectRatio = 1f)
    }
    val heroAlignment = remember(selectedHeroImage?.focalPoint) {
        resolveHeroImageAlignment(selectedHeroImage?.focalPoint)
    }
    val hasHeroImage = !shellState.customArtistImagePath.isNullOrBlank() ||
        !selectedHeroImage?.url.isNullOrBlank() ||
        !shellState.artist?.artistImageUrl.isNullOrBlank() ||
        !shellState.artist?.coverArtId.isNullOrBlank() ||
        !shellState.heroPlayableAlbums.firstOrNull()?.coverArtId.isNullOrBlank()

    var heroBitmap by remember(shellState.artistKey) { mutableStateOf<Bitmap?>(null) }
    var heroLuminanceGrid by remember(shellState.artistKey) { mutableStateOf<ArtistHeroLuminanceGrid?>(null) }
    val heroGridReadyAnim = remember(shellState.artistKey) { Animatable(0f) }
    LaunchedEffect(heroBitmap, heroAlignment) {
        if (heroBitmap == null) {
            heroLuminanceGrid = null
            heroGridReadyAnim.snapTo(0f)
        } else {
            val extracted = extractHeroLuminanceGrid(
                bitmap = heroBitmap!!,
                targetAspectRatio = 1f,
                alignment = heroAlignment,
            )
            heroLuminanceGrid = extracted
            if (extracted != null) {
                heroGridReadyAnim.animateTo(1f, animationSpec = tween(durationMillis = 220))
            }
        }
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
        val scrimHeightPx = with(density) { AmTopChromeMetrics.progressiveScrimHeight(statusBarTopDp).toPx() }
        val topScrimRampPx = with(density) { 18.dp.toPx() }
        val scrollDistanceProvider: () -> Float = remember(listState, heroHeightPx) {
            {
                computeArtistHeroScrollDistancePx(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffsetPx = listState.firstVisibleItemScrollOffset,
                    heroHeightPx = heroHeightPx,
                )
            }
        }
        val darkHeroSpec = remember {
            resolveDetailCornerGlassSpec(isLightSurface = false, palette = null, isOverHeroArtwork = true)
        }
        val lightHeroSpec = remember {
            resolveDetailCornerGlassSpec(isLightSurface = true, palette = null, isOverHeroArtwork = true)
        }
        val canvasSpec = remember(amColors.isDark) {
            resolveDetailCornerGlassSpec(isLightSurface = !amColors.isDark, palette = null, isOverHeroArtwork = false)
        }
        val resolveCornerSpec: (Float, Float) -> DetailCornerGlassSpec = remember(
            darkHeroSpec,
            lightHeroSpec,
            canvasSpec,
            hasHeroImage,
            amColors.isDark,
            heroHeightPx,
            scrimHeightPx,
            topBarTopPx,
            topBarBottomPx,
            scrollDistanceProvider,
            heroGridReadyAnim,
        ) {
            { leftFraction, rightFraction ->
                val scrollPx = scrollDistanceProvider()
                val exitProgress = computeArtistIos26HeroExitProgress(
                    scrollDistancePx = scrollPx,
                    heroHeightPx = heroHeightPx,
                    scrimHeightPx = scrimHeightPx,
                    topBarTopPx = topBarTopPx,
                )
                if (exitProgress >= 0.999f) {
                    canvasSpec
                } else {
                    val heroWeight = computeArtistIos26HeroLightWeight(
                        grid = heroLuminanceGrid,
                        hasHeroImage = hasHeroImage,
                        heroGridReadyFraction = heroGridReadyAnim.value,
                        isDarkTheme = amColors.isDark,
                        scrollDistancePx = scrollPx,
                        heroHeightPx = heroHeightPx,
                        topBarTopPx = topBarTopPx,
                        topBarBottomPx = topBarBottomPx,
                        leftFraction = leftFraction,
                        rightFraction = rightFraction,
                    )
                    val heroSpec = lerpDetailCornerGlassSpec(darkHeroSpec, lightHeroSpec, heroWeight)
                    lerpDetailCornerGlassSpec(heroSpec, canvasSpec, exitProgress)
                }
            }
        }
        val leftSpecProvider = remember(resolveCornerSpec) { { resolveCornerSpec(0.04f, 0.18f) } }
        val rightSpecProvider = remember(resolveCornerSpec) { { resolveCornerSpec(0.70f, 0.96f) } }
        val scrimAlphaProvider = remember(listState, topScrimRampPx) {
            {
                computeAlbumTopScrimAlpha(
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                    firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                    rampPx = topScrimRampPx,
                )
            }
        }
        val scrimOverlayAlphaProvider = remember(scrollDistanceProvider, heroHeightPx, scrimHeightPx, topBarTopPx) {
            {
                computeArtistIos26HeroExitProgress(
                    scrollDistancePx = scrollDistanceProvider(),
                    heroHeightPx = heroHeightPx,
                    scrimHeightPx = scrimHeightPx,
                    topBarTopPx = topBarTopPx,
                )
            }
        }
        val scrimBaseColorProvider = remember(amColors.bgCanvas) { { amColors.bgCanvas } }
        val statusBarBottomPx = with(density) { statusBarTopDp.toPx().coerceAtLeast(24.dp.toPx()) }
        val statusBarIsLight by remember(
            hasHeroImage, amColors.isDark, heroHeightPx, scrimHeightPx, topBarTopPx, statusBarBottomPx, scrollDistanceProvider, heroGridReadyAnim,
        ) {
            derivedStateOf {
                val scrollPx = scrollDistanceProvider()
                val exitProgress = computeArtistIos26HeroExitProgress(scrollPx, heroHeightPx, scrimHeightPx, topBarTopPx)
                val heroWeight = computeArtistIos26HeroLightWeight(
                    grid = heroLuminanceGrid, hasHeroImage = hasHeroImage, heroGridReadyFraction = heroGridReadyAnim.value,
                    isDarkTheme = amColors.isDark, scrollDistancePx = scrollPx, heroHeightPx = heroHeightPx,
                    topBarTopPx = 0f, topBarBottomPx = statusBarBottomPx, leftFraction = 0.05f, rightFraction = 0.95f,
                )
                resolveArtistStatusBarIsLight(heroWeight, exitProgress, amColors.isDark)
            }
        }
        val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
        val polarityToken = remember { Any() }
        SideEffect {
            polarityRegistry?.update(
                token = polarityToken,
                isLight = statusBarIsLight,
                backgroundColor = amColors.bgCanvas,
                hasExtractedBackdrop = true,
                isArtist = true,
            )
            chromeBridge.updateRoot(
                leftSpecProvider = leftSpecProvider,
                rightSpecProvider = rightSpecProvider,
                scrimAlphaProvider = scrimAlphaProvider,
                scrimOverlayAlphaProvider = scrimOverlayAlphaProvider,
                scrimBaseColorProvider = scrimBaseColorProvider,
            )
        }
        DisposableEffect(polarityRegistry, polarityToken) { onDispose { polarityRegistry?.clear(polarityToken) } }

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
        val hasTopSongs = resolvedPage.topSongs.isNotEmpty()
        val hasPluginSections = resolvedPage.pluginSections.isNotEmpty()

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
                        style = ArtistSimilarArtistsStyle(
                            horizontalPadding = metrics.horizontalPadding,
                            secondaryInk = secondaryInk,
                        ),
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
