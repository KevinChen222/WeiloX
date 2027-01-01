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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.Image as CoilImage
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.SuccessResult
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.RegisterAutomationScrollContainer
import com.amplayer.navidrome.automation.ui.computeOneBasedOccurrences
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmBrowseBackdropAllowed
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.ui.album.ALBUM_CONTENT_HORIZONTAL_PADDING
import com.amplayer.navidrome.ui.album.ALBUM_HERO_COVER_WIDTH_FRACTION
import com.amplayer.navidrome.ui.album.AlbumDetailFooterBlock
import com.amplayer.navidrome.ui.album.AlbumDetailNonContentStatusBlock
import com.amplayer.navidrome.ui.album.AlbumDetailRefreshErrorBanner
import com.amplayer.navidrome.ui.album.AlbumDetailTopBar
import com.amplayer.navidrome.ui.album.AlbumDiscHeader
import com.amplayer.navidrome.ui.album.AlbumHeroSection
import com.amplayer.navidrome.ui.album.AlbumSongsPaginationFooter
import com.amplayer.navidrome.ui.album.AlbumTrackRowIdentity
import com.amplayer.navidrome.ui.album.AlbumTrackSwipeRowItem
import com.amplayer.navidrome.ui.album.resolveAlbumTrackNumberSlotWidthForDiscGroups
import com.amplayer.navidrome.ui.artwork.AlbumDetailAnimatedArtworkBackdropLayer
import com.amplayer.navidrome.ui.artwork.LocalAlbumHeroAnimatedHandoffProgress
import com.amplayer.navidrome.ui.artwork.SyncAlbumDetailIdleDynamicAtTop
import com.amplayer.navidrome.ui.artwork.computeAlbumDetailBackdropPatchEpoch
import com.amplayer.navidrome.ui.artwork.drawSuppressedDynamicBackdropTopBand
import com.amplayer.navidrome.ui.artwork.isAlbumDetailIdleDynamicSignalActive
import com.amplayer.navidrome.ui.artwork.rememberAlbumDetailAnimatedArtworkState
import com.amplayer.navidrome.ui.artwork.shouldAllowAlbumDetailIdleDynamicFreeze
import com.amplayer.navidrome.ui.artwork.rememberAlbumDetailCornerGlassSpecProvider
import com.amplayer.navidrome.ui.artwork.rememberAlbumDetailScrollOffsetProvider
import com.amplayer.navidrome.ui.artwork.resolveAlbumBackdropWithAnimatedHandoff
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailInkPalette
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.NativeArtworkViewerOverlay
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import com.amplayer.navidrome.ui.common.NoOpSongActions
import com.amplayer.navidrome.ui.navigation.ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.ALBUM_PALETTE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomHeroPreview
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomSuppressDynamicStageBacking
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumPagePullToDismiss
import com.amplayer.navidrome.ui.navigation.computeAlbumHeroShadowStrength
import com.amplayer.navidrome.ui.navigation.isAlbumListSettledAtTop
import com.amplayer.navidrome.ui.navigation.resolveAlbumDetailBackdropFreezeState
import com.amplayer.navidrome.ui.navigation.shouldHoldColdAlbumBackdropGate
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect

/**
 * Full-page pure-solid immersive Album Detail screen calibrated to reference proportions:
 * - Theme-invariant solid cover-ground color extracted from the artwork surround (no gradient),
 *   with automatic WCAG-verified foreground polarity (`isLightBackdrop`) and dynamic status bar
 *   icon adaptation.
 * - Floating translucent Liquid Glass top bar (`44dp` `<` circle + matched `104×44dp` `[Share | •••]` pill).
 * - Centered 67.7%-width G2 squircle cover, title, artist, max-2-genre + Lossless waveform metadata row,
 *   `[48dp shuffle] [160×48dp Play] [48dp +/check]` action bar (solid black pill on light covers, solid white
 *   knockout pill on dark covers), optional 2-line collapsible description with trailing "More", and
 *   `52dp` track rows with left gutter starred dots, centered tabular track indices, aligned hairlines,
 *   and trailing `•••` menus.
 */
@Composable
fun AlbumDetailScreen(
    albumSummary: Album?,
    albumDetail: AlbumWithSongs?,
    isLoading: Boolean,
    errorMessage: String? = null,
    errorRemediation: PluginErrorRemediation? = null,
    onRetry: (() -> Unit)? = null,
    onOpenPluginAuth: ((PluginAuthTab?) -> Unit)? = null,
    hasMoreSongs: Boolean = false,
    isLoadingMoreSongs: Boolean = false,
    loadMoreSongsError: String? = null,
    onLoadMoreSongs: (() -> Unit)? = null,
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAlbum: (Album, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlaySingleSongOnly: ((Song) -> Unit)? = LocalSongActions.current.takeUnless { it === NoOpSongActions }?.let { it::playSingleSongOnly },
    onPlayNext: (Song) -> Unit = LocalSongActions.current::playNext,
    onPlayLater: (Song) -> Unit = LocalSongActions.current::playLater,
    onToggleStar: (Song) -> Unit = LocalSongActions.current::toggleStar,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit = LocalSongActions.current::goToArtists,
    onShowMediaInfo: (Song) -> Unit = LocalSongActions.current::showMediaInfo,
    offlineMode: Boolean = false,
    downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    onDownloadAlbum: ((Album, List<Song>) -> Unit)? = null,
    onDownloadSong: ((Song) -> Unit)? = LocalSongActions.current.takeUnless { it === NoOpSongActions }?.let { it::downloadSong },
    onToggleFavoriteAlbum: ((Album) -> Unit)? = null,
    onPlayAlbumNext: ((List<Song>) -> Unit)? = null,
    onPlayAlbumLater: ((List<Song>) -> Unit)? = null,
    onOpenLyricsShare: ((Song) -> Unit)? = null,
    handleSystemBack: Boolean = true,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    albumDescription: String? = null,
    albumQualityBadge: AudioQualityBadge? = null,
    isZoomTransitioning: Boolean = false,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    hideHeroShadowProvider: (() -> Boolean)? = null,
    topChromeAlphaProvider: (() -> Float)? = null,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
    zoomController: AlbumZoomController? = null,
    heroShadowStrengthProvider: () -> Float = {
        zoomController?.let { computeAlbumHeroShadowStrength(it.progress) } ?: 1f
    },
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val isDarkTheme = colors.isDark
    val context = LocalContext.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val glassTier = LocalLiquidGlassTier.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val browseBackdropAllowed = LocalAmBrowseBackdropAllowed.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val contextMenu = LocalAmContextMenuState.current
    val liquidMenuSession = LocalLiquidMenuDragSession.current
    val playlistActions = LocalPlaylistActions.current
    val toastController = LocalWeiloToastController.current
    val listState = rememberLazyListState()
    var albumRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BindDockScrollMinimization(listState = listState, onScrollMinimizedChanged = onScrollMinimizedChanged, allowUpwardExpand = false)
    val collapseState = rememberLargeTitleCollapseState(listState, collapseStartDp = 240.dp, collapseEndDp = 315.dp, pinThresholdDp = 285.dp)
    RegisterAutomationScrollContainer("library.album.detail", aliasId = "album.detail", listState = listState, collapseState = collapseState, collapseStartDp = 240f, pinThresholdDp = 285f, collapseEndDp = 315f)
    // Single shared LiquidBackdrop on Layer A, kept live across nav transitions so glass controls
    // stay continuously transparent with zero white/opaque fallback flash, while recording ONLY the
    // top corner-chrome band instead of the full 1440x3120 scrolling track list.
    val activeGlassBackdrop = rememberLiquidBackdrop()
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        { statusBarInsets.getTop(density) + with(density) { AmTopChromeMetrics.backdropMaxRecordContentHeight().roundToPx() } }
    }

    val album = albumDetail?.album ?: albumSummary
    val songs = albumDetail?.songs.orEmpty()

    val latestOnLoadMoreSongs by rememberUpdatedState(onLoadMoreSongs)
    val latestHasMoreSongs by rememberUpdatedState(hasMoreSongs)
    val latestIsLoadingMoreSongs by rememberUpdatedState(isLoadingMoreSongs)
    val latestLoadMoreSongsError by rememberUpdatedState(loadMoreSongsError)
    LaunchedEffect(listState, hasMoreSongs, isLoadingMoreSongs, loadMoreSongsError, songs.size) {
        if (!hasMoreSongs || isLoadingMoreSongs || loadMoreSongsError != null || onLoadMoreSongs == null) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (total > 0 && lastVisible >= total - ALBUM_LOAD_MORE_PREFETCH_THRESHOLD &&
                latestHasMoreSongs && !latestIsLoadingMoreSongs && latestLoadMoreSongsError == null
            ) latestOnLoadMoreSongs?.invoke()
        }
    }
    var showArtworkViewer by remember(album?.serverId, album?.id) { mutableStateOf(false) }
    val ambient = rememberAmbientArtwork(
        serverId = album?.serverId,
        coverArtId = album?.coverArtId,
        isOledMode = colors.isOled,
        isDarkTheme = isDarkTheme,
        prewarmFluidTexture = false,
    )
    val heroCoverRequest = remember(album?.serverId, album?.coverArtId) {
        album?.let { SubsonicCoverRequest.from(it, CoverArtTier.ORIGINAL) }
    }
    val heroCoverKey = heroCoverRequest?.stableCacheKey
    val heroArtworkIdentity = heroCoverRequest?.artworkIdentityKey
    val albumEntityKey = album?.let { "${it.serverId.value}:${it.id}" }
    val syncHeroHit = remember(context, heroCoverKey) {
        heroCoverRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val cachedOriginal = if (syncHeroHit?.isExactTier == true) syncHeroHit.image else null
    // Resolve a real painter during composition so Frame 0 does not depend on Coil callbacks.
    val cachedPreview = if (syncHeroHit?.isExactTier == false) syncHeroHit.image else null
    val zoomPreview = LocalAlbumZoomHeroPreview.current?.takeIf {
        it.coverKey == heroCoverKey || (heroArtworkIdentity != null && it.artworkIdentityKey == heroArtworkIdentity)
    }
    var loadedArtwork by remember(context, heroCoverKey) { mutableStateOf(cachedOriginal) }
    val deferOriginalLoad by rememberUpdatedState(isZoomTransitioning || isNavTransitioning)
    val hasPreviewOrZoomRequest by rememberUpdatedState(cachedPreview != null || zoomPreview != null)
    LaunchedEffect(context, heroCoverKey) {
        if (heroCoverRequest != null && loadedArtwork == null) {
            snapshotFlow { deferOriginalLoad }.first { !it }
            val imageLoader = SingletonImageLoader.get(context)
            loadedArtwork = loadAlbumHeroArtwork(hasPreviewOrZoomRequest = { hasPreviewOrZoomRequest }) { tier ->
                val request = heroCoverRequest.copy(tier = tier)
                    .toCoilImageRequest(context = context, crossfadeMillis = 0)
                (imageLoader.execute(request) as? SuccessResult)?.image
            }
        }
    }
    val loadedPainter = remember(context, loadedArtwork) { loadedArtwork?.asPainter(context) }
    val cachedPreviewPainter = remember(context, cachedPreview) { cachedPreview?.asPainter(context) }
    val retainedHeroPainterRef = remember(albumEntityKey) { arrayOfNulls<androidx.compose.ui.graphics.painter.Painter>(1) }
    val resolvedHeroPainter = loadedPainter ?: zoomPreview?.painter ?: cachedPreviewPainter
    if (resolvedHeroPainter != null) {
        retainedHeroPainterRef[0] = resolvedHeroPainter
    }
    val heroPainter = resolvedHeroPainter ?: retainedHeroPainterRef[0]
    val heroShadowPainter = remember { AmGaussianShadowPainter() }
    val extractedAlbumBackdrop = ambient.palette.albumBackdrop?.takeIf { it != AlbumBackdropPalette.Default }
    val hasCoverArt = !album?.coverArtId.isNullOrBlank()
    val hasExtractedBackdrop = extractedAlbumBackdrop != null || (album != null && !hasCoverArt)
    val (animatedArtworkRuntime, animatedArtworkState) = rememberAlbumDetailAnimatedArtworkState(
        album = album, songs = songs, staticBitmap = ambient.bitmap?.bitmap,
        isZoomTransitioning = isZoomTransitioning, isNavTransitioning = isNavTransitioning,
        zoomPhase = zoomController?.phase,
    )
    val staticAlbumBackdrop = remember(ambient.palette, isDarkTheme, colors.bgCanvas) {
        resolveAlbumBackdropFallback(ambient.palette, isDarkTheme, colors.bgCanvas)
    }
    val albumBackdrop = remember(staticAlbumBackdrop, animatedArtworkState.albumMeltSpec, animatedArtworkState.handoffProgress) {
        resolveAlbumBackdropWithAnimatedHandoff(staticAlbumBackdrop, animatedArtworkState)
    }
    val isLightBackdrop = albumBackdrop.isLightBackdrop

    // Synchronize system status bar contrast and zero-readback dock enter preview with the album's
    // real cover-driven backdrop (never reporting temporary fallback canvases as extracted).
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val polarityToken = remember { Any() }
    val extractedBackdropColor = if (hasExtractedBackdrop) albumBackdrop.backgroundColor else null
    SideEffect {
        polarityRegistry?.update(
            token = polarityToken,
            isLight = isLightBackdrop,
            backgroundColor = extractedBackdropColor,
            hasExtractedBackdrop = hasExtractedBackdrop,
        )
    }
    DisposableEffect(polarityRegistry, polarityToken) { onDispose { polarityRegistry?.clear(polarityToken) } }

    // Hold settled dock sampling while waiting for a cold cover palette or its 340ms solid-color
    // crossfade so the sampler never captures a temporary fallback canvas and double-flips.
    val paletteGateKey = remember { Any() }
    val albumGateScopeKey = album?.let { "${it.serverId.value}:${it.id}" }
    val isZoomClosing = zoomController?.phase == JellyZoomPhase.CLOSING
    var paletteGateTimedOut by remember(albumGateScopeKey) { mutableStateOf(false) }
    var lastBackdropColor by remember { mutableStateOf(albumBackdrop.backgroundColor) }
    var isBackdropCrossfading by remember { mutableStateOf(false) }

    if (albumBackdrop.backgroundColor != lastBackdropColor) {
        lastBackdropColor = albumBackdrop.backgroundColor
        isBackdropCrossfading = true
    }

    val awaitingColdPalette = (album == null && isLoading) || (album != null && hasCoverArt && !hasExtractedBackdrop)
    LaunchedEffect(albumGateScopeKey, awaitingColdPalette) {
        if (awaitingColdPalette && !paletteGateTimedOut) {
            delay(ALBUM_PALETTE_GATE_TIMEOUT_MS)
            paletteGateTimedOut = true
        }
    }
    LaunchedEffect(isBackdropCrossfading, albumBackdrop.backgroundColor) {
        if (isBackdropCrossfading) {
            delay(ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS)
            isBackdropCrossfading = false
        }
    }

    val holdPaletteGate = shouldHoldColdAlbumBackdropGate(
        isZoomClosing = isZoomClosing,
        hasAlbum = album != null,
        isLoadingAlbum = isLoading,
        hasCoverArt = hasCoverArt,
        hasExtractedBackdrop = hasExtractedBackdrop,
        isBackdropCrossfading = isBackdropCrossfading,
        paletteGateTimedOut = paletteGateTimedOut,
    )
    DisposableEffect(dockBackdropSignal, paletteGateKey, holdPaletteGate) {
        dockBackdropSignal?.setSourceScrolling(paletteGateKey, holdPaletteGate)
        onDispose { dockBackdropSignal?.clearSource(paletteGateKey) }
    }

    val glassPalette = remember(albumBackdrop) { albumBackdrop.toLiquidGlassPalette() }
    val cornerGlassSpecProvider = rememberAlbumDetailCornerGlassSpecProvider(
        staticBackdrop = staticAlbumBackdrop,
        animatedMeltSpec = animatedArtworkState.albumMeltSpec,
        blendProvider = { animatedArtworkState.snapshot.inkPolarityBlendProgress },
    )

    val discGroups = remember(songs) {
        songs.groupBy { it.discNumber }.toSortedMap().entries.toList()
    }
    val hasMultipleDiscs = discGroups.size > 1
    val trackNumberSlotWidth = remember(discGroups) {
        resolveAlbumTrackNumberSlotWidthForDiscGroups(discGroups)
    }

    // Cover-luminance-driven foreground hierarchy continuously interpolated across static <-> animated
    // handoff blend so titles, icons, dividers, and action pills never invert-flash on a single frame.
    val inkPalette = remember(staticAlbumBackdrop, animatedArtworkState.albumMeltSpec, animatedArtworkState.handoffProgress) {
        resolveAlbumDetailInkPalette(staticAlbumBackdrop, animatedArtworkState)
    }
    val primaryInk = inkPalette.primaryInk
    val staticAnimatedTopBarIconInk by animateColorAsState(
        targetValue = primaryInk,
        animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
        label = "album_detail_topbar_icon_ink",
    )
    val animatedTopBarIconInk = if (animatedArtworkState.handoffProgress > 0.002f) primaryInk else staticAnimatedTopBarIconInk
    val secondaryInk = inkPalette.secondaryInk
    val trackMoreInk = inkPalette.trackMoreInk
    val hairlineDivider = inkPalette.hairlineDivider
    val actionCircleFill = inkPalette.actionCircleFill
    val actionCircleBorder = inkPalette.actionCircleBorder

    val normalizedDescription = remember(albumDescription) {
        AlbumMetadataFormatter.normalizeAlbumDescription(albumDescription)
    }
    val pinnedTitleAlphaState = animateFloatAsState(
        targetValue = if (collapseState.isPinned) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 580f),
        label = "album_pinned_title_alpha",
    )
    val animatedTopScrimBaseColor by animateColorAsState(
        targetValue = albumBackdrop.backgroundColor,
        animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing),
        label = "album_top_scrim_backdrop_color",
    )
    val topScrimStartOffsetPx = with(density) { 72.dp.toPx() }
    val topScrimRampPx = with(density) { 64.dp.toPx() }
    val topScrimAlphaProvider: () -> Float = remember(listState, topScrimStartOffsetPx, topScrimRampPx, topChromeAlphaProvider) {
        {
            val scrollAlpha = computeAlbumTopScrimAlpha(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                rampPx = topScrimRampPx,
                startOffsetPx = topScrimStartOffsetPx,
            )
            val chromeAlpha = topChromeAlphaProvider?.invoke()?.coerceIn(0f, 1f) ?: 1f
            (scrollAlpha * chromeAlpha).coerceIn(0f, 1f)
        }
    }

    val albumOverscroll = rememberMochiOverscrollEffect()
    val isZoomPullActive = zoomController != null &&
        (zoomController.phase == JellyZoomPhase.DRAGGING || zoomController.isTransitioning)
    val isListSettledAtTop: () -> Boolean = {
        isAlbumListSettledAtTop(
            firstVisibleItemIndex = listState.firstVisibleItemIndex,
            firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
            overscrollOffsetYPx = albumOverscroll.offset.y,
        )
    }
    val isPagePullDismissBlocked: () -> Boolean = {
        showArtworkViewer ||
            contextMenu?.isVisible == true ||
            liquidMenuSession?.isDragging == true ||
            liquidMenuSession?.isOverlayVisible == true
    }

    CompositionLocalProvider(
        LocalLiquidGlassPalette provides glassPalette,
        LocalAlbumHeroAnimatedHandoffProgress provides { animatedArtworkState.handoffProgress },
    ) {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        albumRootCoords = coords
                    }
                }
                .testTag("album_detail_screen"),
        ) {
            val heroCoverSize = (maxWidth * ALBUM_HERO_COVER_WIDTH_FRACTION).coerceIn(240.dp, 304.dp)
            val viewportWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
            val viewportHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }

            // Layer A+B: Top-band LiquidBackdrop source frozen during zoom/nav flight, suppressed backing,
            // or idle dynamic playback at scroll top; patches opaque top band while Layer A is suppressed.
            val suppressDynamicStageBackingProvider = LocalAlbumZoomSuppressDynamicStageBacking.current
            val shouldFreezeBackdrop = (isZoomTransitioning || isNavTransitioning) && !isBackdropCrossfading
            val dynamicBackdropWasSuppressed = remember(albumGateScopeKey) { booleanArrayOf(false) }
            val artworkScrollOffsetProvider = rememberAlbumDetailScrollOffsetProvider(listState, albumEntityKey, viewportHeightPx * 0.65f)
            val isDynamicBackingSuppressed by remember(suppressDynamicStageBackingProvider) {
                derivedStateOf { suppressDynamicStageBackingProvider?.invoke() == true }
            }
            val patchDynamicFrame = if (isDynamicBackingSuppressed) {
                zoomController?.activeDynamicFrameBitmap ?: animatedArtworkState.firstFramePoster
            } else null
            val suppressedPatchEpoch = computeAlbumDetailBackdropPatchEpoch(
                isDynamicBackingSuppressed = isDynamicBackingSuppressed,
                activeDynamicFrameIdentity = if (patchDynamicFrame != null) System.identityHashCode(patchDynamicFrame) else 0,
                backdropColorArgb = albumBackdrop.backgroundColor.toArgb(),
            )
            val topPatchScrimHeightPx = statusBarInsets.getTop(density) + with(density) { 52.dp.toPx() }
            SyncAlbumDetailIdleDynamicAtTop(
                zoomController = zoomController,
                isCandidateIdleDynamicAtTopProvider = {
                    shouldAllowAlbumDetailIdleDynamicFreeze(
                        hasZoomController = zoomController != null, zoomPhase = zoomController?.phase,
                        settledHandoffLatched = zoomController?.settledHandoffLatched == true,
                        isHandingOffToNavPush = zoomController?.isHandingOffToNavPush == true,
                        isScrollInProgress = listState.isScrollInProgress, isListSettledAtTop = isListSettledAtTop(),
                        isBackdropCrossfading = isBackdropCrossfading, isNavTransitioning = isNavTransitioning,
                        showArtworkViewer = showArtworkViewer, isLoading = isLoading, isLoadingMoreSongs = isLoadingMoreSongs,
                        isDecoderActivelyDecoding = isAlbumDetailIdleDynamicSignalActive(animatedArtworkState, zoomController?.hasPredictiveBackPreCapturedFrame == true, animatedArtworkRuntime?.nowPlayingExpanded?.value == true),
                        handoffProgress = animatedArtworkState.handoffProgressProvider(),
                    )
                }, isDarkTheme = isDarkTheme, isOledMode = colors.isOled, backdropColor = albumBackdrop.backgroundColor,
                contentKey = if (errorMessage.isNullOrBlank()) songs.size else -songs.size - 1,
            )
            val backingVisibilityModifier = if (suppressDynamicStageBackingProvider != null) {
                Modifier.fillMaxSize().drawWithContent { if (!suppressDynamicStageBackingProvider()) drawContent() }
            } else Modifier.fillMaxSize()
            Box(
                modifier = Modifier.fillMaxSize()
                    .albumPagePullToDismiss(zoomController, isListSettledAtTop, isPagePullDismissBlocked, { viewportWidthPx }, { viewportHeightPx })
                    .liquidGlassSource(
                        backdrop = activeGlassBackdrop, enabled = true,
                        freezeRecording = {
                            val suppressed = suppressDynamicStageBackingProvider?.invoke() == true
                            val isIdleDynamicAtTop = !listState.isScrollInProgress && isListSettledAtTop() && !isBackdropCrossfading &&
                                isAlbumDetailIdleDynamicSignalActive(animatedArtworkState, zoomController?.hasPredictiveBackPreCapturedFrame == true, animatedArtworkRuntime?.nowPlayingExpanded?.value == true) && animatedArtworkState.handoffProgressProvider() >= 0.99f
                            resolveAlbumDetailBackdropFreezeState(
                                shouldFreezeBackdrop, suppressed, suppressed && zoomController?.phase == JellyZoomPhase.OPENING,
                                dynamicBackdropWasSuppressed, isIdleDynamicAtTop,
                            )
                        },
                        onDrawOverlay = { _ ->
                            if (suppressDynamicStageBackingProvider?.invoke() == true) {
                                val frame = zoomController?.activeDynamicFrameBitmap ?: animatedArtworkState.firstFramePoster
                                val artAlpha = maxOf(animatedArtworkState.snapshot.dynamicArtworkAlpha, zoomController?.activeDynamicArtworkProgress ?: 0f)
                                drawSuppressedDynamicBackdropTopBand(
                                    backdropColor = animatedTopScrimBaseColor, dynamicFrameBitmap = frame,
                                    edgeMargins = animatedArtworkState.edgeMargins, viewportWidthPx = viewportWidthPx,
                                    viewportHeightPx = viewportHeightPx, videoAspectRatio = animatedArtworkState.videoAspectRatio,
                                    scrollOffsetPx = artworkScrollOffsetProvider(), dynamicArtworkAlpha = artAlpha,
                                    edgeSample = animatedArtworkState.edgeSample, topScrimHeightPx = topPatchScrimHeightPx,
                                    topScrimBlendAlpha = animatedArtworkState.snapshot.backgroundBlendProgress,
                                )
                            }
                        },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                        invalidationEpoch = suppressedPatchEpoch,
                    ),
            ) {
                AmImmersiveColorBackdrop(
                    palette = ambient.palette, albumBackdrop = albumBackdrop,
                    onColorSettled = {
                        isBackdropCrossfading = false
                        if (zoomController?.phase != JellyZoomPhase.CLOSING) dockBackdropSignal?.requestSettledSample()
                    },
                    isDarkTheme = isDarkTheme, isOledMode = colors.isOled, modifier = backingVisibilityModifier,
                ) {}
                val staticCoverFallback = remember(ambient.bitmap?.bitmap) { ambient.bitmap?.bitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }?.let { runCatching { it.asImageBitmap() }.getOrNull() } }
                AlbumDetailAnimatedArtworkBackdropLayer(
                    runtime = animatedArtworkRuntime, pageState = animatedArtworkState, viewportWidth = this@BoxWithConstraints.maxWidth,
                    viewportHeight = this@BoxWithConstraints.maxHeight, scrollOffsetPxProvider = artworkScrollOffsetProvider,
                    zoomController = zoomController, modifier = backingVisibilityModifier, staticCoverFallback = staticCoverFallback,
                )

                // Layer B: Scrolling Hero + Action Bar + Track List
                // Gate Mochi overscroll while AlbumZoomTransition pull-to-dismiss or flight is active.
                LazyColumn(
                    state = listState,
                    overscrollEffect = if (isZoomPullActive) null else albumOverscroll,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("album_detail_list"),
                    contentPadding = PaddingValues(
                        bottom = bottomClearance + 28.dp,
                    ),
                ) {
                    if (album != null) {
                        item(key = "album_hero", contentType = "album_hero") {
                            AlbumHeroSection(
                                album = album, songs = songs, heroCoverSize = heroCoverSize, heroPainter = heroPainter,
                                heroShadowPainter = heroShadowPainter, ambientPalette = ambient.palette, inkPalette = inkPalette,
                                albumQualityBadge = albumQualityBadge, normalizedDescription = normalizedDescription,
                                downloadedSongIds = downloadedSongIds, isZoomTransitioning = isZoomTransitioning,
                                zoomController = zoomController, isListSettledAtTop = isListSettledAtTop,
                                viewportWidthPx = { viewportWidthPx }, viewportHeightPx = { viewportHeightPx },
                                albumRootCoordsProvider = { albumRootCoords }, hideHeroArtworkProvider = hideHeroArtworkProvider,
                                hideHeroShadowProvider = hideHeroShadowProvider, heroShadowStrengthProvider = heroShadowStrengthProvider,
                                onHeroArtworkLocalBoundsChanged = onHeroArtworkLocalBoundsChanged, onOpenArtworkViewer = { showArtworkViewer = true },
                                onGoToArtists = onGoToArtists, onPlayAlbum = onPlayAlbum, onDownloadAlbum = onDownloadAlbum,
                                contextMenu = contextMenu, appMenuBackdrop = appMenuBackdrop, toastController = toastController,
                            )
                        }
                    }

                    val trackListState = resolveAlbumDetailTrackListState(
                        hasSongs = songs.isNotEmpty(),
                        isLoading = isLoading,
                        errorMessage = errorMessage,
                        offlineMode = offlineMode,
                    )
                    when (trackListState) {
                        AlbumDetailTrackListState.LOADING,
                        AlbumDetailTrackListState.EMPTY_ERROR,
                        AlbumDetailTrackListState.EMPTY_OFFLINE,
                        AlbumDetailTrackListState.EMPTY_NO_TRACKS,
                        -> {
                            val statusItemKey = when (trackListState) {
                                AlbumDetailTrackListState.LOADING -> "album_loading"
                                AlbumDetailTrackListState.EMPTY_ERROR -> "album_error"
                                AlbumDetailTrackListState.EMPTY_OFFLINE -> "album_offline_empty"
                                AlbumDetailTrackListState.EMPTY_NO_TRACKS -> "album_empty"
                                AlbumDetailTrackListState.CONTENT -> "album_content"
                            }
                            item(key = statusItemKey, contentType = "album_status_block") {
                                AlbumDetailNonContentStatusBlock(
                                    trackListState = trackListState,
                                    isLightBackdrop = isLightBackdrop,
                                    hairlineDivider = hairlineDivider,
                                    errorMessage = errorMessage,
                                    errorRemediation = errorRemediation,
                                    onRetry = onRetry,
                                    onOpenPluginAuth = onOpenPluginAuth,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    actionCircleFill = actionCircleFill,
                                    actionCircleBorder = actionCircleBorder,
                                )
                            }
                        }

                        AlbumDetailTrackListState.CONTENT -> if (album != null) {
                            if (!errorMessage.isNullOrBlank() && !isLoading && onRetry != null) {
                                item(key = "album_refresh_error_banner", contentType = "album_error_banner") {
                                    AlbumDetailRefreshErrorBanner(
                                        errorMessage = errorMessage,
                                        onRetry = onRetry,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        bannerFill = actionCircleFill,
                                        bannerBorder = actionCircleBorder,
                                    )
                                }
                            }
                            if (!hasMultipleDiscs) {
                                item(key = "track_list_top_divider", contentType = "album_divider") {
                                    AmHairlineDivider(
                                        startIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        endIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        color = hairlineDivider,
                                    )
                                }
                            }
                            var flatIndex = 0
                            val seenTrackIds = HashSet<String>(songs.size)
                            val songOccurrences = computeOneBasedOccurrences(songs.map { it.id })
                            discGroups.forEach { (discNum, discSongs) ->
                                if (hasMultipleDiscs) {
                                    val discTitle = album.discTitles[discNum]
                                    item(key = "disc_header_$discNum", contentType = "album_disc_header") {
                                        AlbumDiscHeader(
                                            discNum = discNum,
                                            discTitle = discTitle,
                                            primaryInk = primaryInk,
                                            hairlineDivider = hairlineDivider,
                                        )
                                    }
                                }

                                discSongs.forEachIndexed { localIdx, song ->
                                    val targetIndex = flatIndex++
                                    val rowKey = if (seenTrackIds.add(song.id)) song.id else "${song.id}_$targetIndex"
                                    item(key = rowKey, contentType = "album_track_row") {
                                        AlbumTrackSwipeRowItem(
                                            identity = AlbumTrackRowIdentity(rowKey, "${targetIndex}_${song.id}", songOccurrences.getOrElse(targetIndex) { 1 }),
                                            localIdx = localIdx, showBottomDivider = localIdx < discSongs.lastIndex,
                                            album = album, song = song, isCurrent = song.id == currentPlayingSongId, isPlaying = isPlaying,
                                            isLightBackdrop = isLightBackdrop,
                                            primaryInk = primaryInk,
                                            secondaryInk = secondaryInk,
                                            trackMoreInk = trackMoreInk,
                                            hairlineDivider = hairlineDivider,
                                            ambientPalette = ambient.palette,
                                            isSongDownloaded = song.id in downloadedSongIds,
                                            contextMenu = contextMenu,
                                            appMenuBackdrop = appMenuBackdrop,
                                            toastController = toastController,
                                            playlistActions = playlistActions,
                                            onPlay = { onPlayAlbum(album, songs, targetIndex, false) },
                                            onPlaySingleSongOnly = onPlaySingleSongOnly,
                                            onPlayNext = onPlayNext,
                                            onPlayLater = onPlayLater,
                                            onToggleStar = onToggleStar,
                                            onDownloadSong = onDownloadSong,
                                            onScrollToTop = { coroutineScope.launch { listState.animateScrollToItem(0) } },
                                            onGoToArtists = onGoToArtists,
                                            onShowMediaInfo = onShowMediaInfo,
                                            onOpenLyricsShare = onOpenLyricsShare,
                                            trackNumberSlotWidth = trackNumberSlotWidth,
                                        )
                                    }
                                }
                            }

                            if (isLoadingMoreSongs || (hasMoreSongs && onLoadMoreSongs != null)) {
                                item(key = "album_songs_pagination_footer", contentType = "album_pagination_footer") {
                                    AlbumSongsPaginationFooter(
                                        isLoadingMoreSongs = isLoadingMoreSongs,
                                        hasMoreSongs = hasMoreSongs,
                                        loadMoreSongsError = loadMoreSongsError,
                                        onLoadMoreSongs = onLoadMoreSongs,
                                        primaryInk = primaryInk,
                                        secondaryInk = secondaryInk,
                                        actionCircleFill = actionCircleFill,
                                        actionCircleBorder = actionCircleBorder,
                                    )
                                }
                            }

                            item(key = "album_footer", contentType = "album_footer") {
                                AlbumDetailFooterBlock(
                                    album = album,
                                    songs = songs,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    hairlineDivider = hairlineDivider,
                                    actionCircleFill = actionCircleFill,
                                )
                            }
                        }
                    }
                }
            }

            // Layer C: Progressive gradient blur + floating Liquid Glass top controls (44dp `<` circle + 104x44dp `[Share | ...]` pill)
            AlbumDetailTopBar(
                album = album, songs = songs, downloadedSongIds = downloadedSongIds, isLightBackdrop = isLightBackdrop,
                ambientPalette = ambient.palette, cornerGlassSpecProvider = cornerGlassSpecProvider,
                animatedTopBarIconInk = animatedTopBarIconInk, topScrimBaseColor = animatedTopScrimBaseColor,
                topScrimAlphaProvider = topScrimAlphaProvider, enableTopProgressiveBlur = browseBackdropAllowed(),
                canSampleTopProgressiveBlur = { !isZoomTransitioning && !isNavTransitioning },
                pinnedTitleAlphaState = pinnedTitleAlphaState, topChromeAlphaProvider = topChromeAlphaProvider,
                activeGlassBackdrop = activeGlassBackdrop, appMenuBackdrop = appMenuBackdrop, glassTier = glassTier,
                contextMenu = contextMenu, toastController = toastController, playlistActions = playlistActions,
                onBack = onBack, onPlayNext = onPlayNext, onPlayLater = onPlayLater, onPlayAlbumNext = onPlayAlbumNext,
                onPlayAlbumLater = onPlayAlbumLater, onDownloadAlbum = onDownloadAlbum,
                onToggleFavoriteAlbum = onToggleFavoriteAlbum, onGoToArtists = onGoToArtists,
            )
        }
    }

    if (showArtworkViewer && album?.coverArtId != null) {
        NativeArtworkViewerOverlay(
            target = NativeArtworkViewerTarget(
                serverId = album.serverId,
                coverArtId = album.coverArtId!!,
                title = album.title,
                subtitle = album.displayArtist,
            ),
            onDismiss = { showArtworkViewer = false },
        )
    }
}

internal enum class AlbumDetailTrackListState {
    LOADING,
    EMPTY_ERROR,
    EMPTY_OFFLINE,
    EMPTY_NO_TRACKS,
    CONTENT,
}

internal fun resolveAlbumDetailTrackListState(
    hasSongs: Boolean,
    isLoading: Boolean,
    errorMessage: String?,
    offlineMode: Boolean,
): AlbumDetailTrackListState = when {
    hasSongs -> AlbumDetailTrackListState.CONTENT
    isLoading -> AlbumDetailTrackListState.LOADING
    !errorMessage.isNullOrBlank() -> AlbumDetailTrackListState.EMPTY_ERROR
    offlineMode -> AlbumDetailTrackListState.EMPTY_OFFLINE
    else -> AlbumDetailTrackListState.EMPTY_NO_TRACKS
}

internal enum class SongDownloadActionOutcome(
    val toastMessage: String,
    @androidx.annotation.StringRes val toastMessageRes: Int,
) {
    START_DOWNLOAD("Offline download started", R.string.bm_download_song_started),
    LOCAL_SONG_ALREADY_ON_DEVICE("Local music is already on this device", R.string.bm_download_local_song_already),
    ALREADY_DOWNLOADED("Song is already downloaded offline", R.string.bm_download_song_already),
    DOWNLOAD_UNAVAILABLE("Offline download is not supported for this source", R.string.bm_download_unavailable),
}

internal fun SongDownloadActionOutcome.showNotice(
    toastController: WeiloToastController,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
) {
    val msg = context?.getString(toastMessageRes) ?: toastMessage
    when (this) {
        SongDownloadActionOutcome.START_DOWNLOAD -> toastController.showSuccess(msg)
        SongDownloadActionOutcome.DOWNLOAD_UNAVAILABLE -> toastController.showError(msg)
        SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE, SongDownloadActionOutcome.ALREADY_DOWNLOADED -> toastController.showInfo(msg)
    }
}

internal fun resolveSongDownloadActionOutcome(
    isLocalFolder: Boolean, isDownloaded: Boolean, canDownload: Boolean,
): SongDownloadActionOutcome = when {
    isLocalFolder -> SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE
    isDownloaded -> SongDownloadActionOutcome.ALREADY_DOWNLOADED
    canDownload -> SongDownloadActionOutcome.START_DOWNLOAD
    else -> SongDownloadActionOutcome.DOWNLOAD_UNAVAILABLE
}

internal enum class AlbumCacheConfirmOutcome(
    val toastMessage: String, @androidx.annotation.StringRes val toastMessageRes: Int,
) {
    START_DOWNLOAD("Started downloading album", R.string.bm_download_album_started),
    LOCAL_ALBUM_ALREADY_ON_DEVICE("Local music is already on this device", R.string.bm_download_local_album_already),
    ALREADY_DOWNLOADED("Album is already downloaded", R.string.bm_album_already_cached),
    EMPTY_ALBUM("No downloadable tracks in this album", R.string.bm_download_album_empty),
    DOWNLOAD_UNAVAILABLE("Offline download is not supported for this source", R.string.bm_download_unavailable),
}

internal fun AlbumCacheConfirmOutcome.showNotice(
    toastController: WeiloToastController,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
) {
    val msg = context?.getString(toastMessageRes) ?: toastMessage
    when (this) {
        AlbumCacheConfirmOutcome.START_DOWNLOAD -> toastController.showSuccess(msg)
        AlbumCacheConfirmOutcome.EMPTY_ALBUM, AlbumCacheConfirmOutcome.DOWNLOAD_UNAVAILABLE -> toastController.showError(msg)
        AlbumCacheConfirmOutcome.LOCAL_ALBUM_ALREADY_ON_DEVICE, AlbumCacheConfirmOutcome.ALREADY_DOWNLOADED -> toastController.showInfo(msg)
    }
}

internal fun resolveAlbumCacheConfirmOutcome(
    isLocalFolder: Boolean, allDownloaded: Boolean, hasSongs: Boolean, canDownload: Boolean,
): AlbumCacheConfirmOutcome = when {
    isLocalFolder -> AlbumCacheConfirmOutcome.LOCAL_ALBUM_ALREADY_ON_DEVICE
    !hasSongs -> AlbumCacheConfirmOutcome.EMPTY_ALBUM
    allDownloaded -> AlbumCacheConfirmOutcome.ALREADY_DOWNLOADED
    canDownload -> AlbumCacheConfirmOutcome.START_DOWNLOAD
    else -> AlbumCacheConfirmOutcome.DOWNLOAD_UNAVAILABLE
}

/** A zoom session already owns the 640px request for its cover, even before it has drawn a preview. */
internal suspend fun loadAlbumHeroArtwork(
    hasPreviewOrZoomRequest: () -> Boolean,
    load: suspend (CoverArtTier) -> CoilImage?,
): CoilImage? = load(CoverArtTier.ORIGINAL)
    ?: if (hasPreviewOrZoomRequest()) null else load(CoverArtTier.DETAIL_640)

/**
 * Smoothly ramps [AlbumDetailTopBar]'s progressive blur scrim from `0f` at rest (`index == 0, offset == 0`,
 * zero idle/zoom shader work) to `1f` across the first [rampPx] of vertical scroll before artwork reaches
 * the top bar band.
 */
internal fun computeAlbumTopScrimAlpha(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    rampPx: Float,
    startOffsetPx: Float = 0f,
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    val safeStart = if (startOffsetPx.isFinite() && startOffsetPx > 0f) startOffsetPx else 0f
    val effectiveOffset = firstVisibleItemScrollOffset.toFloat() - safeStart
    if (effectiveOffset <= 0f) return 0f
    val safeRamp = if (rampPx.isFinite() && rampPx > 1f) rampPx else 1f
    return (effectiveOffset / safeRamp).coerceIn(0f, 1f)
}

private const val ALBUM_LOAD_MORE_PREFETCH_THRESHOLD: Int = 15
