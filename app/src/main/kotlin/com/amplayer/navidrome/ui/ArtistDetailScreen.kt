package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiAlbumGridSkeleton
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographyGrouper
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.ui.artist.ARTIST_ALBUM_GRID_COLUMN_GAP
import com.amplayer.navidrome.ui.artist.ARTIST_ALBUM_GRID_ROW_GAP
import com.amplayer.navidrome.ui.artist.ARTIST_BACKDROP_CROSSFADE_MS
import com.amplayer.navidrome.ui.artist.ARTIST_CONTENT_HORIZONTAL_PADDING
import com.amplayer.navidrome.ui.artist.ARTIST_HERO_ASPECT_RATIO
import com.amplayer.navidrome.ui.artist.ArtistAlbumGridRow
import com.amplayer.navidrome.ui.artist.ArtistAlbumsEmptyBlock
import com.amplayer.navidrome.ui.artist.ArtistAlbumsErrorBlock
import com.amplayer.navidrome.ui.artist.ArtistAlbumsPaginationFooter
import com.amplayer.navidrome.ui.artist.ArtistAlbumsSectionHeader
import com.amplayer.navidrome.ui.artist.ArtistBiographyDialog
import com.amplayer.navidrome.ui.artist.ArtistBiographySection
import com.amplayer.navidrome.ui.artist.ArtistDetailTopChrome
import com.amplayer.navidrome.ui.artist.ArtistDiscographySectionHeader
import com.amplayer.navidrome.ui.artist.ArtistHeroBottomBlendCache
import com.amplayer.navidrome.ui.artist.ArtistHeroSection
import com.amplayer.navidrome.ui.artist.ArtistLatestReleaseCard
import com.amplayer.navidrome.ui.artist.ArtistSimilarArtistsSection
import com.amplayer.navidrome.ui.artist.ArtistSongRowItem
import com.amplayer.navidrome.ui.artist.ArtistSongsPaginationFooter
import com.amplayer.navidrome.ui.artist.ArtistSongsSectionHeader
import com.amplayer.navidrome.ui.artist.partitionArtistAlbumsAndAppearsOn
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.navigation.ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.ALBUM_PALETTE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.shouldHoldColdAlbumBackdropGate
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.effect.mask.MochiSmoothGradient

/**
 * Full-bleed theme-invariant Artist Detail screen:
 * - Full-bleed artist hero portrait (`0.92f` aspect ratio) extending behind the status bar and
 *   blending seamlessly into a muted editorial solid color extracted from the artist artwork
 *   (100% invariant across Light, Dark, and OLED theme modes).
 * - Centered ExtraBold white artist name and circular `[ Shuffle | Play | Favorite ]` triad with
 *   a crisp solid white Play circle and tinted knockout icon, followed by a translucent light-veil
 *   Latest Release card and 2-column Albums grid (`RELEASE_YEAR_DESC` by default).
 * - Floating smoked translucent Liquid Glass top controls (`44dp` `<` circle + `104×44dp`
 *   `[ ☆ | ••• ]` capsule) and matching progressive top scrim harmonized to the artist palette.
 */
@Composable
fun ArtistDetailScreen(
    artistSummary: Artist?,
    artistDetail: ArtistWithAlbums?,
    isLoading: Boolean,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, AlbumQuickPlayMode) -> Unit,
    onShuffleArtist: ((Artist, List<Album>, List<Song>) -> Unit)? = null,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onToggleFavoriteArtist: ((Artist) -> Unit)? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    initialSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    listState: LazyListState = rememberLazyListState(),
    selectedSortOrderOverride: ArtistAlbumSortOrder? = null,
    onSelectedSortOrderChange: ((ArtistAlbumSortOrder) -> Unit)? = null,
    hasMoreAlbums: Boolean = false,
    isLoadingMoreAlbums: Boolean = false,
    loadMoreAlbumsError: String? = null,
    onLoadMoreAlbums: (() -> Unit)? = null,
    pluginSongs: ImmutableList<Song> = persistentListOf(),
    topSongs: ImmutableList<Song> = persistentListOf(),
    appearsOnAlbums: ImmutableList<Album> = persistentListOf(),
    similarArtists: ImmutableList<Artist> = persistentListOf(),
    biography: String? = null,
    onOpenSimilarArtist: ((Artist) -> Unit)? = null,
    hasMoreSongs: Boolean = false,
    isLoadingMoreSongs: Boolean = false,
    loadMoreSongsError: String? = null,
    onLoadMoreSongs: (() -> Unit)? = null,
    onPlayArtistSongs: ((List<Song>, Int) -> Unit)? = null,
    currentPlayingSongId: String? = null,
    isPlaying: Boolean = false,
    errorMessage: String? = null,
    errorRemediation: PluginErrorRemediation? = null,
    onRetry: (() -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val context = LocalContext.current
    val density = LocalDensity.current
    val glassTier = LocalLiquidGlassTier.current
    val baseGlassEnv = LocalLiquidGlassEnvironment.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val albumZoomController = LocalAlbumZoomController.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current
    val songActions = LocalSongActions.current
    val customArtworkState = LocalCustomArtworkState.current
    val customArtworkController = LocalCustomArtworkController.current

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )

    // Single live LiquidBackdrop wrapping the scrollable canvas + hero + albums so the floating
    // top bar `<` circle and `[ ☆ | ••• ]` pill refract both the hero photo and scrolling covers.
    val activeGlassBackdrop = rememberLiquidBackdrop()

    val artist = artistDetail?.artist ?: artistSummary
    val artistKey = artist?.id ?: artistSummary?.id
    val customArtistImagePath = artist?.let {
        customArtworkState.artistImagePath(it.serverId, it.id)
    }
    val customArtistImageRequest = remember(context, customArtistImagePath) {
        customArtistImagePath?.let { path ->
            ImageRequest.Builder(context)
                .data(File(path))
                .memoryCacheKey("custom_artwork:HERO:$path")
                .placeholderMemoryCacheKey("custom_artwork:${CoverArtTier.THUMBNAIL_240.name}:$path")
                .crossfade(0)
                .build()
        }
    }
    var customArtistHeroFailed by remember(customArtistImagePath) { mutableStateOf(false) }
    val launchArtistPhotoPicker = rememberCustomImagePicker { uri ->
        artist?.let { target ->
            customArtworkController?.importArtistImage(target.serverId, target.id, uri)
        }
    }
    val customArtistPhotoLabel = stringResource(R.string.custom_artist_photo_action)
    val resetArtistPhotoLabel = stringResource(R.string.reset_artist_photo_action)
    var localSortOrder by rememberSaveable(artistKey, initialSortOrder) {
        mutableStateOf(initialSortOrder)
    }
    val selectedSortOrder = selectedSortOrderOverride ?: localSortOrder
    val updateSortOrder: (ArtistAlbumSortOrder) -> Unit = { next ->
        localSortOrder = next
        onSelectedSortOrderChange?.invoke(next)
    }

    val isPluginSource = artist?.serverId?.isPluginId == true
    val (primaryAlbums, combinedAppearsOnAlbums) = remember(
        artist?.id,
        isPluginSource,
        artistDetail?.albums,
        appearsOnAlbums,
    ) {
        partitionArtistAlbumsAndAppearsOn(
            artistId = artist?.id,
            isPluginSource = isPluginSource,
            detailAlbums = artistDetail?.albums.orEmpty(),
            roomAppearsOnAlbums = appearsOnAlbums,
        )
    }
    val defaultSortedPrimaryAlbums = remember(primaryAlbums) {
        AlbumSortComparators.sortArtistAlbums(
            albums = primaryAlbums,
            order = ArtistAlbumSortOrder.Default,
        )
    }
    val sortedPrimaryAlbums = remember(primaryAlbums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(
            albums = primaryAlbums,
            order = selectedSortOrder,
        )
    }
    val sortedAppearsOnAlbums = remember(combinedAppearsOnAlbums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(
            albums = combinedAppearsOnAlbums,
            order = selectedSortOrder,
        )
    }
    val discographySections = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums) {
        ArtistDiscographyGrouper.group(
            primaryAlbums = sortedPrimaryAlbums,
            appearsOnAlbums = sortedAppearsOnAlbums,
        )
    }
    val chunkedDiscographySections = remember(discographySections) {
        discographySections.map { section -> section to section.albums.chunked(2) }
    }
    val sortedAlbums = remember(sortedPrimaryAlbums, sortedAppearsOnAlbums) {
        if (sortedAppearsOnAlbums.isEmpty()) {
            sortedPrimaryAlbums
        } else {
            (sortedPrimaryAlbums + sortedAppearsOnAlbums).distinctBy { it.id }
        }
    }
    val albumById = remember(sortedAlbums) {
        sortedAlbums.associateBy { it.id }
    }
    val findAlbumById: (String) -> Album? = remember(albumById) {
        { albumId -> albumById[albumId] }
    }
    val heroPlayableAlbums = if (sortedPrimaryAlbums.isNotEmpty()) sortedPrimaryAlbums else sortedAlbums
    val displayedSongs = if (pluginSongs.isNotEmpty() || isPluginSource) pluginSongs else topSongs
    var isTopSongsExpanded by rememberSaveable(artistKey) { mutableStateOf(false) }
    var showFullBioDialog by rememberSaveable(artistKey) { mutableStateOf(false) }
    val canExpandSongs = displayedSongs.size > TOP_SONGS_COLLAPSED_COUNT
    val visibleSongs = remember(displayedSongs, isTopSongsExpanded) {
        if (isTopSongsExpanded || displayedSongs.size <= TOP_SONGS_COLLAPSED_COUNT) {
            displayedSongs
        } else {
            displayedSongs.take(TOP_SONGS_COLLAPSED_COUNT)
        }
    }

    val latestOnLoadMoreAlbums by rememberUpdatedState(onLoadMoreAlbums)
    val latestHasMoreAlbums by rememberUpdatedState(hasMoreAlbums)
    val latestIsLoadingMoreAlbums by rememberUpdatedState(isLoadingMoreAlbums)
    val latestLoadMoreAlbumsError by rememberUpdatedState(loadMoreAlbumsError)
    LaunchedEffect(listState, hasMoreAlbums, isLoadingMoreAlbums, loadMoreAlbumsError, sortedAlbums.size) {
        if (!hasMoreAlbums || isLoadingMoreAlbums || loadMoreAlbumsError != null || onLoadMoreAlbums == null) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (
                total > 0 &&
                lastVisible >= total - 4 &&
                latestHasMoreAlbums &&
                !latestIsLoadingMoreAlbums &&
                latestLoadMoreAlbumsError == null
            ) {
                latestOnLoadMoreAlbums?.invoke()
            }
        }
    }
    val heroFallbackAlbum = defaultSortedPrimaryAlbums.firstOrNull() ?: sortedAlbums.firstOrNull()
    val heroCoverRequest = remember(
        artist?.serverId,
        artist?.coverArtId,
        artist?.artistImageUrl,
        heroFallbackAlbum?.serverId,
        heroFallbackAlbum?.coverArtId,
    ) {
        val artistCoverId = artist?.let { resolved ->
            resolved.coverArtId?.takeUnless(String::isBlank)
                ?: resolved.artistImageUrl?.takeUnless(String::isBlank)
        }
        if (artist != null && artistCoverId != null) {
            SubsonicCoverRequest(artist.serverId, artistCoverId, CoverArtTier.DETAIL_640)
        } else {
            heroFallbackAlbum?.let { SubsonicCoverRequest.from(it, CoverArtTier.DETAIL_640) }
        }
    }
    val heroCoverStableKey = heroCoverRequest?.stableCacheKey
    val syncHeroHit = remember(context, heroCoverStableKey) {
        heroCoverRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val syncHeroPainter = remember(context, syncHeroHit) {
        syncHeroHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val syncCustomArtistPainter = remember(context, customArtistImagePath, customArtistHeroFailed) {
        val path = customArtistImagePath?.takeUnless { it.isBlank() || customArtistHeroFailed } ?: return@remember null
        val cache = runCatching { SingletonImageLoader.get(context).memoryCache }.getOrNull()
        val candidates = listOf(
            "custom_artwork:${CoverArtTier.DETAIL_640.name}:$path",
            "custom_artwork:${CoverArtTier.GRID_400.name}:$path",
            "custom_artwork:${CoverArtTier.THUMBNAIL_240.name}:$path",
        )
        resolveMemoryCacheHitForCandidates(cache, candidates, candidates.firstOrNull())
            ?.image
            ?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val heroImageRequest = remember(context, heroCoverStableKey, syncHeroHit?.isExactTier) {
        if (syncHeroHit?.isExactTier == true) {
            null
        } else {
            heroCoverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = 0,
                placeholderMemoryCacheKey = syncHeroHit?.key?.key,
            )
        }
    }

    val effectiveCustomArtistImagePath = customArtistImagePath?.takeUnless { customArtistHeroFailed }
    val artistBackdropState = rememberArtistBackdrop(
        artistKey = artistKey,
        customImagePath = effectiveCustomArtistImagePath,
        serverId = heroCoverRequest?.serverId,
        coverArtId = heroCoverRequest?.coverArtId,
        isLoadingArtist = isLoading,
    )
    val artistBackdrop = artistBackdropState.palette
    val hasExtractedBackdrop = artistBackdropState.isExtracted
    val hasHeroArtworkSource = effectiveCustomArtistImagePath != null || heroCoverRequest != null

    val polarityToken = remember { Any() }
    val extractedBackdropColor = if (hasExtractedBackdrop) artistBackdrop.backgroundColor else null
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken,
            isLight = false,
            backgroundColor = extractedBackdropColor,
            hasExtractedBackdrop = hasExtractedBackdrop,
            isArtist = true,
        )
    }
    DisposableEffect(polarityRegistry, polarityToken) {
        onDispose {
            polarityRegistry?.clear(polarityToken)
        }
    }

    val paletteGateKey = remember { Any() }
    val artistGateScopeKey = artist?.let { "${it.serverId.value}:${it.id}" } ?: artistKey
    var paletteGateTimedOut by remember(artistGateScopeKey) { mutableStateOf(false) }
    var lastBackdropColor by remember(artistGateScopeKey) { mutableStateOf(artistBackdrop.backgroundColor) }
    var isBackdropCrossfading by remember(artistGateScopeKey) { mutableStateOf(false) }

    if (artistBackdrop.backgroundColor != lastBackdropColor) {
        lastBackdropColor = artistBackdrop.backgroundColor
        isBackdropCrossfading = true
    }

    val awaitingColdPalette = (artist == null && isLoading) || (hasHeroArtworkSource && !hasExtractedBackdrop)
    LaunchedEffect(artistGateScopeKey, awaitingColdPalette) {
        if (awaitingColdPalette && !paletteGateTimedOut) {
            delay(ALBUM_PALETTE_GATE_TIMEOUT_MS)
            paletteGateTimedOut = true
        }
    }
    LaunchedEffect(isBackdropCrossfading, artistBackdrop.backgroundColor) {
        if (isBackdropCrossfading) {
            delay(ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS)
            isBackdropCrossfading = false
        }
    }

    val holdPaletteGate = shouldHoldColdAlbumBackdropGate(
        isZoomClosing = false,
        hasAlbum = artist != null,
        isLoadingAlbum = isLoading,
        hasCoverArt = hasHeroArtworkSource,
        hasExtractedBackdrop = hasExtractedBackdrop,
        isBackdropCrossfading = isBackdropCrossfading,
        paletteGateTimedOut = paletteGateTimedOut,
    )
    DisposableEffect(dockBackdropSignal, paletteGateKey, holdPaletteGate) {
        dockBackdropSignal?.setSourceScrolling(paletteGateKey, holdPaletteGate)
        onDispose {
            dockBackdropSignal?.clearSource(paletteGateKey)
        }
    }

    val animatedBackdropColorState = animateColorAsState(
        targetValue = artistBackdrop.backgroundColor,
        animationSpec = tween(
            durationMillis = ARTIST_BACKDROP_CROSSFADE_MS,
            easing = FastOutSlowInEasing,
        ),
        label = "artist_solid_backdrop_color",
        finishedListener = {
            isBackdropCrossfading = false
            dockBackdropSignal?.requestSettledSample()
        },
    )

    val artistGlassEnv = remember(baseGlassEnv) {
        baseGlassEnv.copy(
            isDark = true,
            isOled = false,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            defaultBorderHighlight = AmDarkColors.glassBorderHighlight,
            defaultBrandAccent = AmDarkColors.brandPrimary,
        )
    }
    val artistGlassPalette = remember(artistBackdrop) {
        artistBackdrop.toLiquidGlassPalette()
    }
    val artistArtworkPalette = remember(artistBackdrop) {
        artistBackdrop.toArtworkPalette()
    }

    val primaryInk = Color.White
    val eyebrowInk = Color.White.copy(alpha = 0.78f)
    val secondaryInk = Color.White.copy(alpha = 0.74f)
    val disabledInk = Color.White.copy(alpha = 0.42f)
    val artworkBorder = Color.White.copy(alpha = 0.14f)
    val secondaryCircleFill = Color.White.copy(alpha = 0.16f)
    val latestReleaseFill = Color.White.copy(alpha = 0.12f)
    val latestReleaseBorder = Color.White.copy(alpha = 0.16f)
    val skeletonColor = Color.White.copy(alpha = 0.14f)
    val favoriteActiveTint = AmDarkColors.brandPrimary
    val playButtonIconTint = remember(artistBackdrop.backgroundColor) {
        lerp(artistBackdrop.backgroundColor, Color.Black, 0.12f)
    }

    val topScrimBrush = remember {
        MochiSmoothGradient.vertical(
            from = Color.Black.copy(alpha = 0.34f),
            to = Color.Transparent,
            startY = 0f,
            endY = Float.POSITIVE_INFINITY,
        )
    }
    val bottomBlendCache = remember { ArtistHeroBottomBlendCache() }
    val latestRelease = remember(defaultSortedPrimaryAlbums, sortedAlbums) {
        defaultSortedPrimaryAlbums.maxByOrNull { it.year ?: 0 } ?: sortedAlbums.firstOrNull()
    }
    val heroTitleShadow = remember {
        Shadow(
            color = Color.Black.copy(alpha = 0.28f),
            offset = Offset(0f, 2f),
            blurRadius = 10f,
        )
    }

    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    CompositionLocalProvider(
        LocalLiquidGlassEnvironment provides artistGlassEnv,
        LocalLiquidGlassPalette provides artistGlassPalette,
    ) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(color = animatedBackdropColorState.value)
                }
                .testTag("artist_detail_screen"),
        ) {
            val heroHeightPx = with(density) { (maxWidth.toPx() / ARTIST_HERO_ASPECT_RATIO).coerceAtLeast(1f) }
            val topBarMidYPx = with(density) {
                (statusBarTopDp + DetailCornerChromeMetrics.TopBarCenterOffsetFromStatusBar).toPx()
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
            val pinnedTitleAlphaState = animateFloatAsState(
                targetValue = if (isOverHero) 0f else 1f,
                animationSpec = spring(dampingRatio = 1f, stiffness = 580f),
                label = "artist_pinned_title_alpha",
            )
            val artistTopChromeKey = remember { AlbumZoomTopChromeKey() }
            val cornerGlassSpec = remember(artistGlassPalette, isOverHero) {
                resolveDetailCornerGlassSpec(
                    isLightSurface = false,
                    palette = artistGlassPalette,
                    isOverHeroArtwork = isOverHero,
                )
            }
            val shouldFreezeBackdrop =
                isNavTransitioning && !isBackdropCrossfading && albumZoomController?.isActive != true
            val topBarMaxRecordHeightProvider = rememberTopChromeBackdropMaxRecordHeightPxProvider()

            // Layer A+B: Live LiquidBackdrop source wrapping the full-bleed extracted canvas + hero + albums grid
            CompositionLocalProvider(LocalAlbumZoomTopChromeKey provides artistTopChromeKey) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawRect(color = animatedBackdropColorState.value)
                        }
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
                                artist = artist,
                                sortedAlbums = heroPlayableAlbums,
                                pluginSongs = displayedSongs,
                                customArtistImageRequest = customArtistImageRequest,
                                customArtistHeroFailed = customArtistHeroFailed,
                                onCustomArtistHeroError = { customArtistHeroFailed = true },
                                heroImageRequest = heroImageRequest,
                                syncBackingPainter = syncCustomArtistPainter ?: syncHeroPainter,
                                animatedBackdropColorState = animatedBackdropColorState,
                                topScrimBrush = topScrimBrush,
                                bottomBlendCache = bottomBlendCache,
                                heroTitleShadow = heroTitleShadow,
                                primaryInk = primaryInk,
                                disabledInk = disabledInk,
                                secondaryCircleFill = secondaryCircleFill,
                                playButtonIconTint = playButtonIconTint,
                                favoriteActiveTint = favoriteActiveTint,
                                onPlayAlbumQuick = onPlayAlbumQuick,
                                onShuffleArtist = onShuffleArtist,
                                onPlayArtistSongs = onPlayArtistSongs,
                                onToggleFavoriteArtist = onToggleFavoriteArtist,
                            )
                        }

                        if (latestRelease != null) {
                            item(key = "artist_latest_release", contentType = "artist_latest_release") {
                                ArtistLatestReleaseCard(
                                    latestRelease = latestRelease,
                                    artistArtworkPalette = artistArtworkPalette,
                                    primaryInk = primaryInk,
                                    eyebrowInk = eyebrowInk,
                                    secondaryInk = secondaryInk,
                                    artworkBorder = artworkBorder,
                                    secondaryCircleFill = secondaryCircleFill,
                                    latestReleaseFill = latestReleaseFill,
                                    latestReleaseBorder = latestReleaseBorder,
                                    contextMenu = contextMenu,
                                    appMenuBackdrop = appMenuBackdrop,
                                    songActions = songActions,
                                    playlistActions = playlistActions,
                                    onOpenAlbum = onOpenAlbum,
                                    onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                    onPlayAlbumQuick = onPlayAlbumQuick,
                                    onGoToArtists = onGoToArtists,
                                )
                            }
                        }

                        if (displayedSongs.isNotEmpty()) {
                            item(key = "artist_songs_header", contentType = "artist_songs_header") {
                                ArtistSongsSectionHeader(
                                    songCount = displayedSongs.size,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    title = stringResource(R.string.artist_top_songs_section),
                                    canToggleExpand = canExpandSongs,
                                    isExpanded = isTopSongsExpanded,
                                    onToggleExpand = { isTopSongsExpanded = !isTopSongsExpanded },
                                )
                            }

                            itemsIndexed(
                                items = visibleSongs,
                                key = { idx, song -> "artist_song_${idx}_${song.id}" },
                                contentType = { _, _ -> "artist_song_row" },
                            ) { index, song ->
                                ArtistSongRowItem(
                                    song = song,
                                    rowKey = "artist_song_${artistKey ?: song.serverId.value}_${idxKey(index, song.id)}",
                                    showBottomDivider = index < visibleSongs.lastIndex,
                                    isCurrent = song.id == currentPlayingSongId,
                                    isPlaying = isPlaying,
                                    isNavTransitioning = isNavTransitioning,
                                    findAlbumById = findAlbumById,
                                    artistArtworkPalette = artistArtworkPalette,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    artworkBorder = artworkBorder,
                                    favoriteActiveTint = favoriteActiveTint,
                                    contextMenu = contextMenu,
                                    appMenuBackdrop = appMenuBackdrop,
                                    songActions = songActions,
                                    playlistActions = playlistActions,
                                    onPlaySong = { onPlayArtistSongs?.invoke(displayedSongs, index) },
                                    onOpenAlbum = onOpenAlbum,
                                    onGoToArtists = onGoToArtists,
                                )
                            }

                            if (
                                (isTopSongsExpanded || !canExpandSongs) &&
                                (isLoadingMoreSongs || (hasMoreSongs && onLoadMoreSongs != null))
                            ) {
                                item(key = "artist_songs_pagination_footer", contentType = "artist_songs_pagination_footer") {
                                    ArtistSongsPaginationFooter(
                                        isLoadingMoreSongs = isLoadingMoreSongs,
                                        hasMoreSongs = hasMoreSongs,
                                        loadMoreSongsError = loadMoreSongsError,
                                        onLoadMoreSongs = onLoadMoreSongs,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        secondaryCircleFill = secondaryCircleFill,
                                    )
                                }
                            }
                        }

                        if (chunkedDiscographySections.isNotEmpty()) {
                            val lastSectionIndex = chunkedDiscographySections.lastIndex
                            chunkedDiscographySections.forEachIndexed { sectionIndex, (section, rows) ->
                                item(
                                    key = "artist_discography_header_${section.category.name}",
                                    contentType = "artist_discography_header",
                                ) {
                                    ArtistDiscographySectionHeader(
                                        category = section.category,
                                        albumCount = section.albums.size,
                                        hasMoreAlbums = hasMoreAlbums && sectionIndex == lastSectionIndex,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                    )
                                }

                                items(
                                    count = rows.size,
                                    key = { r ->
                                        "ar_al_row_${section.category.name}_${selectedSortOrder.name}_${rows[r].joinToString("_") { it.id }}"
                                    },
                                    contentType = { "artist_album_grid_row" },
                                ) { rowIndex ->
                                    ArtistAlbumGridRow(
                                        pair = rows[rowIndex],
                                        artistKey = artistKey,
                                        selectedSortOrder = selectedSortOrder,
                                        artistArtworkPalette = artistArtworkPalette,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        artworkBorder = artworkBorder,
                                        contextMenu = contextMenu,
                                        appMenuBackdrop = appMenuBackdrop,
                                        songActions = songActions,
                                        playlistActions = playlistActions,
                                        onOpenAlbum = onOpenAlbum,
                                        onOpenAlbumWithAnchor = onOpenAlbumWithAnchor,
                                        onPlayAlbumQuick = onPlayAlbumQuick,
                                        onGoToArtists = onGoToArtists,
                                    )
                                }
                            }

                            if (isLoadingMoreAlbums || (hasMoreAlbums && onLoadMoreAlbums != null) || sortedAlbums.size > 20) {
                                item(key = "artist_albums_pagination_footer", contentType = "artist_albums_pagination_footer") {
                                    ArtistAlbumsPaginationFooter(
                                        isLoadingMoreAlbums = isLoadingMoreAlbums,
                                        hasMoreAlbums = hasMoreAlbums,
                                        loadMoreAlbumsError = loadMoreAlbumsError,
                                        sortedAlbumsCount = sortedAlbums.size,
                                        onLoadMoreAlbums = onLoadMoreAlbums,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        secondaryCircleFill = secondaryCircleFill,
                                    )
                                }
                            }
                        } else if (displayedSongs.isEmpty() || isLoading || hasMoreAlbums) {
                            item(key = "artist_albums_header", contentType = "artist_albums_header") {
                                ArtistAlbumsSectionHeader(
                                    albumCount = 0,
                                    hasMoreAlbums = hasMoreAlbums,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                )
                            }

                            if (isLoading) {
                                item(key = "artist_loading", contentType = "artist_loading") {
                                    WeiloMochiAlbumGridSkeleton(
                                        loading = true,
                                        rowCount = 3,
                                        horizontalPadding = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                        columnGap = ARTIST_ALBUM_GRID_COLUMN_GAP,
                                        rowGap = ARTIST_ALBUM_GRID_ROW_GAP,
                                        artworkShape = AmArtworkRadii.GridCardShape,
                                        skeletonColor = skeletonColor,
                                    )
                                }
                            } else if (!errorMessage.isNullOrBlank()) {
                                item(key = "artist_albums_error", contentType = "artist_albums_error") {
                                    ArtistAlbumsErrorBlock(
                                        errorMessage = errorMessage,
                                        errorRemediation = errorRemediation,
                                        onOpenPluginAuth = onOpenPluginAuth,
                                        onRetry = onRetry,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        secondaryCircleFill = secondaryCircleFill,
                                    )
                                }
                            } else {
                                item(key = "artist_albums_empty", contentType = "artist_albums_empty") {
                                    ArtistAlbumsEmptyBlock(secondaryInk = secondaryInk)
                                }
                            }
                        }

                        if (similarArtists.isNotEmpty() && onOpenSimilarArtist != null) {
                            item(
                                key = "artist_similar_artists",
                                contentType = "artist_similar_artists",
                            ) {
                                ArtistSimilarArtistsSection(
                                    similarArtists = similarArtists,
                                    isNavTransitioning = isNavTransitioning,
                                    primaryInk = primaryInk,
                                    artworkBorder = artworkBorder,
                                    secondaryCircleFill = secondaryCircleFill,
                                    onOpenSimilarArtist = onOpenSimilarArtist,
                                )
                            }
                        }

                        if (!biography.isNullOrBlank()) {
                            item(
                                key = "artist_biography",
                                contentType = "artist_biography",
                            ) {
                                ArtistBiographySection(
                                    biography = biography,
                                    primaryInk = primaryInk,
                                    eyebrowInk = eyebrowInk,
                                    latestReleaseFill = latestReleaseFill,
                                    latestReleaseBorder = latestReleaseBorder,
                                    onOpenFullBiography = { showFullBioDialog = true },
                                )
                            }
                        }
                    }
                }
            }

            ArtistDetailTopChrome(
                artist = artist,
                sortedAlbums = heroPlayableAlbums,
                pluginSongs = displayedSongs,
                selectedSortOrder = selectedSortOrder,
                updateSortOrder = updateSortOrder,
                statusBarTopDp = statusBarTopDp,
                artistBackdropColor = artistBackdrop.backgroundColor,
                artistArtworkPalette = artistArtworkPalette,
                topFeatherAlphaState = topFeatherAlphaState,
                pinnedTitleAlphaState = pinnedTitleAlphaState,
                artistTopChromeKey = artistTopChromeKey,
                cornerGlassSpec = cornerGlassSpec,
                activeGlassBackdrop = activeGlassBackdrop,
                appMenuBackdrop = appMenuBackdrop,
                glassTier = glassTier,
                isNavTransitioning = isNavTransitioning,
                isOverHero = isOverHero,
                primaryInk = primaryInk,
                favoriteActiveTint = favoriteActiveTint,
                customArtworkController = customArtworkController,
                customArtistImagePath = customArtistImagePath,
                customArtistPhotoLabel = customArtistPhotoLabel,
                resetArtistPhotoLabel = resetArtistPhotoLabel,
                launchArtistPhotoPicker = launchArtistPhotoPicker,
                contextMenu = contextMenu,
                onBack = onBack,
                onPlayAlbumQuick = onPlayAlbumQuick,
                onShuffleArtist = onShuffleArtist,
                onToggleFavoriteArtist = onToggleFavoriteArtist,
                modifier = Modifier.align(Alignment.TopCenter),
            )

            ArtistBiographyDialog(
                visible = showFullBioDialog,
                artistName = artist?.name,
                biography = biography,
                onDismiss = { showFullBioDialog = false },
            )
        }
    }
}

private const val TOP_SONGS_COLLAPSED_COUNT: Int = 5

private fun idxKey(index: Int, songId: String): String = "${index}_$songId"
