package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButtonGroup
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIconButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiTrackListSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text as MochiText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.Image as CoilImage
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.SuccessResult
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import ui.feice.mochi.effect.mask.MochiSmoothGradient
import ui.feice.mochi.effect.overscroll.rememberMochiOverscrollEffect
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuTriggerBloomState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.NativeArtworkViewerOverlay
import com.amplayer.navidrome.ui.common.NativeArtworkViewerTarget
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.common.TrackSwipeActionRow
import com.amplayer.navidrome.ui.navigation.ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.ALBUM_PALETTE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomHeroPreview
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumCoverSwipeDismiss
import com.amplayer.navidrome.ui.navigation.albumPagePullToDismiss
import com.amplayer.navidrome.ui.navigation.computeAlbumHeroShadowStrength
import com.amplayer.navidrome.ui.navigation.isAlbumListSettledAtTop
import com.amplayer.navidrome.ui.navigation.shouldHoldColdAlbumBackdropGate
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.NoOpSongActions
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Full-page pure-solid immersive Album Detail screen calibrated to reference proportions:
 * - Theme-invariant solid cover-ground color extracted from the artwork surround (no gradient),
 *   with automatic WCAG-verified foreground polarity (`isLightBackdrop`) and dynamic status bar
 *   icon adaptation.
 * - Floating translucent Liquid Glass top bar (`44dp` `<` circle + matched `104×44dp` `[Share | •••]` pill).
 * - Centered 67.7%-width G2 squircle cover, title, artist, max-2-genre + Lossless waveform metadata row,
 *   `[48dp ⇄] [160×48dp ▶ 播放] [48dp +/✓]` action bar (solid black pill on light covers, solid white
 *   knockout pill on dark covers), optional 2-line collapsible description with trailing `"更多"`, and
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
    val view = LocalView.current
    val coroutineScope = rememberCoroutineScope()
    val glassTier = LocalLiquidGlassTier.current
    val isNavTransitioning = LocalIsNavTransitioning.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val dockBackdropSignal = LocalAmDockBackdropScrollSignal.current
    val contextMenu = LocalAmContextMenuState.current
    val liquidMenuSession = LocalLiquidMenuDragSession.current
    val playlistActions = LocalPlaylistActions.current
    val toastController = LocalWeiloToastController.current
    val listState = rememberLazyListState()
    var albumRootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )
    val collapseState = rememberLargeTitleCollapseState(
        listState = listState,
        collapseStartDp = 240.dp,
        collapseEndDp = 315.dp,
        pinThresholdDp = 285.dp,
    )
    // Single shared LiquidBackdrop on Layer A, kept live across nav transitions so glass controls
    // stay continuously transparent with zero white/opaque fallback flash, while recording ONLY the
    // top corner-chrome band instead of the full 1440x3120 scrolling track list.
    val activeGlassBackdrop = rememberLiquidBackdrop()
    val statusBarInsets = WindowInsets.statusBars
    val topBarMaxRecordHeightProvider = remember(statusBarInsets, density) {
        {
            statusBarInsets.getTop(density) + with(density) {
                (AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 64.dp).roundToPx()
            }
        }
    }

    val album = albumDetail?.album ?: albumSummary
    val songs = albumDetail?.songs.orEmpty()

    val latestOnLoadMoreSongs by rememberUpdatedState(onLoadMoreSongs)
    val latestHasMoreSongs by rememberUpdatedState(hasMoreSongs)
    val latestIsLoadingMoreSongs by rememberUpdatedState(isLoadingMoreSongs)
    val latestLoadMoreSongsError by rememberUpdatedState(loadMoreSongsError)
    LaunchedEffect(listState, hasMoreSongs, isLoadingMoreSongs, loadMoreSongsError, songs.size) {
        if (!hasMoreSongs || isLoadingMoreSongs || loadMoreSongsError != null || onLoadMoreSongs == null) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }.distinctUntilChanged().collect { (lastVisible, total) ->
            if (
                total > 0 &&
                lastVisible >= total - ALBUM_LOAD_MORE_PREFETCH_THRESHOLD &&
                latestHasMoreSongs &&
                !latestIsLoadingMoreSongs &&
                latestLoadMoreSongsError == null
            ) {
                latestOnLoadMoreSongs?.invoke()
            }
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
    val heroCoverRequest = remember(album) {
        album?.let { SubsonicCoverRequest.from(it, CoverArtTier.ORIGINAL) }
    }
    val heroCoverKey = heroCoverRequest?.stableCacheKey
    val cachedOriginal = remember(context, heroCoverKey) {
        heroCoverKey?.let { SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(it))?.image }
    }
    // Resolve a real painter during composition so Frame 0 does not depend on Coil callbacks.
    val cachedPreview = remember(context, heroCoverKey) {
        if (cachedOriginal == null) heroCoverRequest?.cachedHeroPreview(context) else null
    }
    val zoomPreview = LocalAlbumZoomHeroPreview.current?.takeIf { it.coverKey == heroCoverKey }
    var loadedArtwork by remember(context, heroCoverKey) { mutableStateOf(cachedOriginal) }
    val deferOriginalLoad by rememberUpdatedState(isZoomTransitioning || isNavTransitioning)
    val hasPreviewOrZoomRequest by rememberUpdatedState(cachedPreview != null || zoomPreview != null)
    LaunchedEffect(context, heroCoverRequest) {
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
    val heroPainter = loadedPainter ?: zoomPreview?.painter ?: cachedPreviewPainter
    val heroShadowPainter = remember { AmGaussianShadowPainter() }
    val extractedAlbumBackdrop = ambient.palette.albumBackdrop?.takeIf { it != AlbumBackdropPalette.Default }
    val hasCoverArt = !album?.coverArtId.isNullOrBlank()
    val hasExtractedBackdrop = extractedAlbumBackdrop != null || (album != null && !hasCoverArt)
    val albumBackdrop = remember(ambient.palette, isDarkTheme, colors.bgCanvas) {
        resolveAlbumBackdropFallback(
            palette = ambient.palette,
            isDarkTheme = isDarkTheme,
            lightFallbackColor = colors.bgCanvas,
        )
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
    DisposableEffect(polarityRegistry, polarityToken) {
        onDispose {
            polarityRegistry?.clear(polarityToken)
        }
    }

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
        onDispose {
            dockBackdropSignal?.clearSource(paletteGateKey)
        }
    }

    val glassPalette = remember(albumBackdrop) { albumBackdrop.toLiquidGlassPalette() }
    val cornerGlassSpec = remember(glassPalette, isLightBackdrop) {
        resolveDetailCornerGlassSpec(
            isLightSurface = isLightBackdrop,
            palette = glassPalette,
            isOverHeroArtwork = false,
        )
    }

    val discGroups = remember(songs) {
        songs.groupBy { it.discNumber }.toSortedMap().entries.toList()
    }
    val hasMultipleDiscs = discGroups.size > 1

    // Cover-luminance-driven foreground hierarchy: deep black ink over light covers (white / pastel
    // matcha green), crisp white ink over dark covers — invariant across Light / Dark / OLED themes.
    val primaryInk = if (isLightBackdrop) Color(0xFF0A0A0C) else Color.White
    val animatedTopBarIconInk by animateColorAsState(
        targetValue = primaryInk,
        animationSpec = tween(durationMillis = DetailCornerChromeMetrics.MODE_TRANSITION_DURATION_MS),
        label = "album_detail_topbar_icon_ink",
    )
    val artistInk = if (isLightBackdrop) Color(0xFF0A0A0C).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.96f)
    val metaInk = if (isLightBackdrop) {
        Color(0xFF0A0A0C).copy(alpha = if (albumBackdrop.tone >= 88f) 0.52f else 0.64f)
    } else {
        Color.White.copy(alpha = 0.76f)
    }
    val descriptionInk = if (isLightBackdrop) {
        Color(0xFF0A0A0C).copy(alpha = 0.84f)
    } else {
        Color.White.copy(alpha = 0.80f)
    }
    val secondaryInk = if (isLightBackdrop) {
        Color(0xFF0A0A0C).copy(alpha = if (albumBackdrop.tone >= 88f) 0.48f else 0.62f)
    } else {
        Color.White.copy(alpha = 0.66f)
    }
    val trackMoreInk = if (isLightBackdrop) {
        Color(0xFF0A0A0C).copy(alpha = if (albumBackdrop.tone >= 88f) 0.52f else 0.66f)
    } else {
        Color.White.copy(alpha = 0.72f)
    }
    val hairlineDivider = if (isLightBackdrop) {
        Color(0xFF0A0A0C).copy(alpha = if (albumBackdrop.tone >= 88f) 0.10f else 0.13f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val actionCircleFill = if (isLightBackdrop) {
        Color.Black.copy(alpha = if (albumBackdrop.tone >= 88f) 0.075f else 0.095f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val actionCircleBorder = if (isLightBackdrop) {
        Color.Black.copy(alpha = 0.06f)
    } else {
        Color.White.copy(alpha = 0.10f)
    }

    val normalizedDescription = remember(albumDescription) {
        AlbumMetadataFormatter.normalizeAlbumDescription(albumDescription)
    }
    val pinnedTitleAlphaState = animateFloatAsState(
        targetValue = if (collapseState.isPinned) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 580f),
        label = "album_pinned_title_alpha",
    )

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

            // Layer A+B: Live LiquidBackdrop source wrapping BOTH the pure-solid album canvas and
            // the scrolling Hero + Action Bar + Track List so the floating corner controls refract
            // scrolling artwork and tracks transparently. Record once and freeze during zoom/nav
            // flight (unless a cold palette crossfade is active) so controls never snap on settle
            // or drag-dismiss while maintaining zero per-frame recording cost during 120Hz flight.
            val shouldFreezeBackdrop = (isZoomTransitioning || isNavTransitioning) && !isBackdropCrossfading
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .albumPagePullToDismiss(
                        controller = zoomController,
                        isAtListTop = isListSettledAtTop,
                        isBlocked = isPagePullDismissBlocked,
                        viewportWidthPx = { viewportWidthPx },
                        viewportHeightPx = { viewportHeightPx },
                    )
                    .liquidGlassSource(
                        backdrop = activeGlassBackdrop,
                        enabled = true,
                        freezeRecording = { shouldFreezeBackdrop },
                        maxRecordHeightPxProvider = topBarMaxRecordHeightProvider,
                    ),
            ) {
            AmImmersiveColorBackdrop(
                palette = ambient.palette,
                albumBackdrop = albumBackdrop,
                onColorSettled = {
                    isBackdropCrossfading = false
                    if (zoomController?.phase != JellyZoomPhase.CLOSING) {
                        dockBackdropSignal?.requestSettledSample()
                    }
                },
                isDarkTheme = isDarkTheme,
                isOledMode = colors.isOled,
                modifier = Modifier.fillMaxSize(),
            ) {}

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
                    item(key = "album_hero") {
                        DisposableEffect(
                            zoomController,
                            zoomController?.openSessionId,
                            album.serverId,
                            album.id,
                        ) {
                            zoomController?.setHeroArtworkComposed(true)
                            onDispose {
                                zoomController?.setHeroArtworkComposed(false)
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(
                                    start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    top = ALBUM_HERO_TOP_OFFSET,
                                    bottom = if (normalizedDescription != null) 20.dp else 22.dp,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // Centered G2 cover, seeded from the decoded transition or memory-cache painter.
                            // Supports 2D cover-area swipe/fling-to-dismiss when opened via Album Zoom.
                            val heroBorderColor = if (isLightBackdrop) {
                                Color.Black.copy(alpha = 0.05f)
                            } else {
                                Color.White.copy(alpha = 0.10f)
                            }
                            val heroShadowBaseAlpha = if (isLightBackdrop) 0.34f else 0.42f
                            val latestIsZoomTransitioning by rememberUpdatedState(isZoomTransitioning)
                            val latestHeroCoverArtId by rememberUpdatedState(album.coverArtId)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .albumCoverSwipeDismiss(
                                        controller = zoomController,
                                        isAtListTop = isListSettledAtTop,
                                        viewportWidthPx = { viewportWidthPx },
                                        viewportHeightPx = { viewportHeightPx },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(heroCoverSize)
                                        .testTag("album_detail_hero_artwork")
                                        .pointerInput(album.serverId, album.id, album.coverArtId) {
                                            detectTapGestures(
                                                onDoubleTap = {
                                                    if (!latestIsZoomTransitioning && !latestHeroCoverArtId.isNullOrBlank()) {
                                                        showArtworkViewer = true
                                                    }
                                                },
                                            )
                                        }
                                        .onGloballyPositioned { heroCoords ->
                                            val root = albumRootCoords
                                            if (
                                                onHeroArtworkLocalBoundsChanged != null &&
                                                root != null &&
                                                root.isAttached &&
                                                heroCoords.isAttached
                                            ) {
                                                val localRect = root.localBoundingBoxOf(
                                                    sourceCoordinates = heroCoords,
                                                    clipBounds = false,
                                                )
                                                if (!localRect.isEmpty) {
                                                    onHeroArtworkLocalBoundsChanged(localRect)
                                                }
                                            }
                                        }
                                        .graphicsLayer {
                                            alpha = if (hideHeroArtworkProvider?.invoke() == true) 0f else 1f
                                        }
                                        .drawBehind {
                                            if (
                                                hideHeroArtworkProvider?.invoke() == true ||
                                                hideHeroShadowProvider?.invoke() == true
                                            ) {
                                                return@drawBehind
                                            }
                                            val strength = heroShadowStrengthProvider().let {
                                                if (it.isFinite()) it.coerceIn(0f, 1f) else 1f
                                            }
                                            if (strength <= 0.002f) return@drawBehind
                                            heroShadowPainter.draw(
                                                drawScope = this,
                                                rect = Rect(0f, 0f, size.width, size.height),
                                                cornerRadiusPx = AmArtworkRadii.DetailHeroDp.dp.toPx(),
                                                blurRadiusPx = 22.dp.toPx() * strength,
                                                offsetYPx = 10.dp.toPx() * strength,
                                                alpha = heroShadowBaseAlpha * strength,
                                            )
                                        }
                                        .clip(AmHardwareShapes.DetailHero)
                                        .then(
                                            if (heroPainter == null) {
                                                Modifier.background(colors.artworkPlaceholder, AmHardwareShapes.DetailHero)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .drawWithCache {
                                            val outline = AmHardwareShapes.DetailHero.createOutline(size, layoutDirection, this)
                                            val stroke = Stroke(width = 0.5.dp.toPx())
                                            onDrawWithContent {
                                                drawContent()
                                                val strength = heroShadowStrengthProvider().let {
                                                    if (it.isFinite()) it.coerceIn(0f, 1f) else 1f
                                                }
                                                val borderAlpha = heroBorderColor.alpha * strength
                                                if (borderAlpha > 0.001f) {
                                                    drawOutline(
                                                        outline = outline,
                                                        color = heroBorderColor.copy(alpha = borderAlpha),
                                                        style = stroke,
                                                    )
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (heroPainter == null) {
                                        Image(
                                            painter = rememberVectorPainter(WeiloMochiIcons.musicalNotes(selected = false)),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(secondaryInk),
                                            modifier = Modifier.size(52.dp),
                                        )
                                    } else {
                                        Image(
                                            painter = heroPainter,
                                            contentDescription = album.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(22.dp))

                            MochiText(
                                text = album.title,
                                style = AmTheme.typography.title2.copy(
                                    fontSize = 23.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.3).sp,
                                    textAlign = TextAlign.Center,
                                ),
                                color = primaryInk,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                minFontScale = 0.85f,
                            )

                            Spacer(modifier = Modifier.height(3.dp))

                            val artistInteractionSource = remember { MutableInteractionSource() }
                            Text(
                                text = album.displayArtist,
                                style = AmTheme.typography.title3.copy(
                                    fontSize = 20.sp,
                                    lineHeight = 25.sp,
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = (-0.2).sp,
                                    textAlign = TextAlign.Center,
                                ),
                                color = artistInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .testTag("album_detail_artist")
                                    .clip(AmHardwareShapes.SearchField)
                                    .weiloTrackRowPressFeedback(
                                        shape = AmHardwareShapes.SearchField,
                                        interactionSource = artistInteractionSource,
                                        tint = artistInk,
                                        enabled = album.effectiveArtists.isNotEmpty(),
                                    )
                                    .clickable(
                                        interactionSource = artistInteractionSource,
                                        indication = null,
                                        enabled = album.effectiveArtists.isNotEmpty(),
                                    ) {
                                        onGoToArtists(album.serverId, album.effectiveArtists)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                            )

                            val fallbackSongGenres = remember(songs) {
                                songs.flatMap { it.genres }
                            }
                            val genreLabel = remember(album.genres, fallbackSongGenres) {
                                AlbumMetadataFormatter.formatDisplayGenres(
                                    albumGenres = album.genres,
                                    fallbackSongGenres = fallbackSongGenres,
                                )
                            }
                            val yearLabel = album.year?.takeIf { it > 0 }?.let {
                                stringResource(R.string.bm_year_label, it)
                            }
                            val isDolbyAtmosQuality = albumQualityBadge is AudioQualityBadge.DolbyAtmos
                            val isLosslessQuality = albumQualityBadge?.isLossless == true
                            val qualityLabel = AlbumMetadataFormatter.resolveQualityLabel(context, albumQualityBadge)
                            if (genreLabel != null || yearLabel != null || qualityLabel != null) {
                                Spacer(modifier = Modifier.height(5.dp))
                                val metaStyle = AmTheme.typography.caption1.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("album_detail_metadata"),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (genreLabel != null) {
                                        Text(
                                            text = genreLabel,
                                            style = metaStyle,
                                            color = metaInk,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (yearLabel != null || qualityLabel != null) {
                                            Text(
                                                text = AlbumMetadataFormatter.METADATA_DOT_SEPARATOR,
                                                style = metaStyle,
                                                color = metaInk,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                    if (yearLabel != null) {
                                        Text(
                                            text = if (qualityLabel != null) {
                                                "$yearLabel${AlbumMetadataFormatter.METADATA_DOT_SEPARATOR}"
                                            } else {
                                                yearLabel
                                            },
                                            style = metaStyle,
                                            color = metaInk,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    if (qualityLabel != null) {
                                        when {
                                            isDolbyAtmosQuality -> {
                                                // Borderless Apple Music-style Dolby Atmos vector wordmark (`DD Dolby Atmos`).
                                                Image(
                                                    painter = rememberVectorPainter(NowPlayingIcons.DolbyAtmosWordmark),
                                                    contentDescription = qualityLabel,
                                                    colorFilter = ColorFilter.tint(metaInk),
                                                    modifier = Modifier
                                                        .size(width = 92.dp, height = 13.dp)
                                                        .offset(y = 1.dp),
                                                )
                                            }
                                            isLosslessQuality -> {
                                                Image(
                                                    painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                                    contentDescription = null,
                                                    colorFilter = ColorFilter.tint(metaInk),
                                                    modifier = Modifier.size(width = 19.dp, height = 10.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = qualityLabel,
                                                    style = metaStyle,
                                                    color = metaInk,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                            else -> {
                                                Text(
                                                    text = qualityLabel,
                                                    style = metaStyle,
                                                    color = metaInk,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            // Action Bar: centered [48dp ⇄] [160×48dp ▶ 播放] (MochiButtonGroup) + [48dp +/✓]
                            val playEnabled = songs.isNotEmpty()
                            val actionHighlightColor = if (isLightBackdrop) Color.Black else Color.White
                            val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
                            val shuffleColors = remember(
                                baseTonal,
                                actionCircleFill,
                                actionCircleBorder,
                                primaryInk,
                                actionHighlightColor,
                            ) {
                                baseTonal.copy(
                                    container = actionCircleFill,
                                    content = primaryInk,
                                    outline = actionCircleBorder,
                                    glow = actionHighlightColor.copy(alpha = 0.20f),
                                    disabledContainer = actionCircleFill.copy(
                                        alpha = (actionCircleFill.alpha * 0.7f).coerceAtLeast(0.04f),
                                    ),
                                    disabledContent = primaryInk.copy(alpha = 0.45f),
                                )
                            }
                            val playColors = remember(
                                baseTonal,
                                isLightBackdrop,
                                primaryInk,
                                albumBackdrop.backgroundColor,
                            ) {
                                if (isLightBackdrop) {
                                    baseTonal.copy(
                                        container = Color.Black.copy(alpha = 0.10f),
                                        content = primaryInk,
                                        outline = Color.Black.copy(alpha = 0.08f),
                                        glow = Color.Black.copy(alpha = 0.16f),
                                        disabledContainer = Color.Black.copy(alpha = 0.06f),
                                        disabledContent = primaryInk.copy(alpha = 0.45f),
                                    )
                                } else {
                                    baseTonal.copy(
                                        container = Color.White,
                                        content = albumBackdrop.backgroundColor,
                                        outline = Color.Transparent,
                                        glow = Color.White.copy(alpha = 0.28f),
                                        disabledContainer = Color.White.copy(alpha = 0.65f),
                                        disabledContent = albumBackdrop.backgroundColor.copy(alpha = 0.72f),
                                    )
                                }
                            }
                            val playInk = if (isLightBackdrop) {
                                primaryInk.copy(alpha = if (playEnabled) 1f else 0.45f)
                            } else {
                                albumBackdrop.backgroundColor.copy(alpha = if (playEnabled) 1f else 0.72f)
                            }
                            val playLabel = stringResource(R.string.bm_play)
                            val shuffleLabel = stringResource(R.string.bm_shuffle)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                WeiloMochiButtonGroup(spacing = 14.dp) {
                                    WeiloMochiIconButton(
                                        onClick = { onPlayAlbum(album, songs, 0, true) },
                                        contentDescription = shuffleLabel,
                                        enabled = playEnabled,
                                        size = ALBUM_ACTION_BUTTON_HEIGHT,
                                        style = MochiButtonStyle.Tonal,
                                        yieldToScroll = true,
                                        colors = shuffleColors,
                                        modifier = Modifier.testTag("album_shuffle_button"),
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(AlbumDetailIcons.Shuffle),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(
                                                if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f),
                                            ),
                                            modifier = Modifier.size(24.dp),
                                        )
                                    }

                                    WeiloMochiButton(
                                        onClick = { onPlayAlbum(album, songs, 0, false) },
                                        enabled = playEnabled,
                                        style = if (isLightBackdrop) MochiButtonStyle.Tonal else MochiButtonStyle.Filled,
                                        yieldToScroll = true,
                                        minHeight = ALBUM_ACTION_BUTTON_HEIGHT,
                                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                                        colors = playColors,
                                        modifier = Modifier
                                            .width(ALBUM_PLAY_BUTTON_WIDTH)
                                            .height(ALBUM_ACTION_BUTTON_HEIGHT)
                                            .testTag("album_play_button")
                                            .semantics { contentDescription = playLabel },
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(AlbumDetailIcons.Play),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(playInk),
                                            modifier = Modifier.size(19.dp),
                                        )
                                        Text(
                                            text = playLabel,
                                            style = AmTheme.typography.headline.copy(
                                                fontSize = 16.5.sp,
                                                fontWeight = FontWeight.Bold,
                                            ),
                                            color = playInk,
                                        )
                                    }
                                }

                                val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
                                if (allDownloaded) {
                                    val alreadyCachedToast = stringResource(R.string.bm_album_already_cached)
                                    Box(
                                        modifier = Modifier
                                            .size(ALBUM_ACTION_BUTTON_HEIGHT)
                                            .testTag("album_download_button")
                                            .liquidInteractiveGlass(
                                                onClick = {
                                                    toastController.showInfo(alreadyCachedToast)
                                                },
                                                shape = CircleShape,
                                                enabled = playEnabled,
                                                allowVerticalScrollYield = true,
                                                highlightColor = actionHighlightColor,
                                                isLightSurface = isLightBackdrop,
                                                contentDescription = stringResource(R.string.bm_album_downloaded_a11y),
                                            )
                                            .clip(CircleShape)
                                            .background(actionCircleFill, CircleShape)
                                            .drawWithContent {
                                                drawContent()
                                                drawCircle(
                                                    color = actionCircleBorder,
                                                    style = Stroke(width = 0.5.dp.toPx()),
                                                )
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(WeiloMochiIcons.checkmark()),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(primaryInk),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                } else {
                                    val cacheTriggerBloom = rememberLiquidMenuTriggerBloomState()
                                    val openCacheConfirmMenu: (Rect) -> Unit = { bounds ->
                                        val rootHeight = view.height.coerceAtLeast(1).toFloat()
                                        val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                                        contextMenu?.show(
                                            header = null,
                                            promptTitle = context.getString(R.string.bm_album_download_prompt_title),
                                            actions = persistentListOf(),
                                            quickActions = persistentListOf(
                                                AmContextMenuAction(
                                                    id = ALBUM_CACHE_ACTION_YES,
                                                    label = context.getString(R.string.bm_yes),
                                                    isActive = true,
                                                    activeTint = colors.brandPrimary,
                                                    testTag = "album_cache_confirm_yes",
                                                ),
                                                AmContextMenuAction(
                                                    id = ALBUM_CACHE_ACTION_NO,
                                                    label = context.getString(R.string.bm_no),
                                                    testTag = "album_cache_confirm_no",
                                                ),
                                            ),
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = bounds,
                                            anchorId = ALBUM_DETAIL_CACHE_ANCHOR_ID,
                                            isDarkSurface = !isLightBackdrop,
                                            ambientPalette = ambient.palette,
                                            backdrop = appMenuBackdrop,
                                            preferredWidthDp = 196f,
                                            cornerRadiusDp = 28f,
                                            anchorGapDp = 8f,
                                            hideTriggerSource = false,
                                            panelTestTag = "album_cache_confirm_menu",
                                            onAction = { selected ->
                                                if (selected.id == ALBUM_CACHE_ACTION_YES) {
                                                    val outcome = resolveAlbumCacheConfirmOutcome(
                                                        isLocalFolder = album.serverId.isLocalFolderId,
                                                        allDownloaded = allDownloaded,
                                                        hasSongs = songs.isNotEmpty(),
                                                        canDownload = onDownloadAlbum != null,
                                                    )
                                                    if (outcome == AlbumCacheConfirmOutcome.START_DOWNLOAD) {
                                                        onDownloadAlbum?.invoke(album, songs)
                                                    }
                                                    outcome.showNotice(toastController, context)
                                                }
                                            },
                                        )
                                    }
                                    val downloadAlbumDesc = stringResource(R.string.bm_album_download_a11y)
                                    Box(
                                        modifier = Modifier
                                            .size(ALBUM_ACTION_BUTTON_HEIGHT)
                                            .testTag("album_download_button")
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = downloadAlbumDesc
                                            }
                                            .liquidMenuTrigger(
                                                enabled = playEnabled,
                                                isInScrollableContainer = true,
                                                bloomShape = CircleShape,
                                                bloomLiftScale = 1.10f,
                                                anchorId = ALBUM_DETAIL_CACHE_ANCHOR_ID,
                                                bloomState = cacheTriggerBloom,
                                                onOpen = openCacheConfirmMenu,
                                            )
                                            .clip(CircleShape)
                                            .background(actionCircleFill, CircleShape)
                                            .drawWithContent {
                                                drawContent()
                                                drawCircle(
                                                    color = actionCircleBorder,
                                                    style = Stroke(width = 0.5.dp.toPx()),
                                                )
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Image(
                                            painter = rememberVectorPainter(WeiloMochiIcons.add()),
                                            contentDescription = null,
                                            colorFilter = ColorFilter.tint(
                                                if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f),
                                            ),
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                }
                            }

                            if (normalizedDescription != null) {
                                Spacer(modifier = Modifier.height(18.dp))
                                AlbumDescriptionBlock(
                                    description = normalizedDescription,
                                    textColor = descriptionInk,
                                    actionColor = primaryInk,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                val trackListState = resolveAlbumDetailTrackListState(
                    hasSongs = songs.isNotEmpty(),
                    isLoading = isLoading,
                    errorMessage = errorMessage,
                    offlineMode = offlineMode,
                )
                when (trackListState) {
                    AlbumDetailTrackListState.LOADING -> {
                        item(key = "album_loading") {
                            val skeletonColor = if (isLightBackdrop) {
                                Color.Black.copy(alpha = 0.085f)
                            } else {
                                Color.White.copy(alpha = 0.14f)
                            }
                            WeiloMochiTrackListSkeleton(
                                loading = true,
                                rowCount = 6,
                                showRankSlot = true,
                                rankSlotWidth = ALBUM_TRACK_NUMBER_SLOT_WIDTH,
                                leadingStartGutter = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                showArtwork = false,
                                showSubtitle = false,
                                showTrailingActionSlot = true,
                                rowMinHeight = ALBUM_TRACK_ROW_HEIGHT,
                                horizontalPadding = 0.dp,
                                verticalRowPadding = 0.dp,
                                itemSpacing = ALBUM_TRACK_NUMBER_TITLE_GAP,
                                showTopDivider = true,
                                dividerStartIndent = ALBUM_TRACK_DIVIDER_START_INDENT,
                                dividerEndIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                dividerColor = hairlineDivider,
                                skeletonColor = skeletonColor,
                                modifier = Modifier.testTag("album_detail_loading"),
                            )
                        }
                    }

                    AlbumDetailTrackListState.EMPTY_ERROR -> {
                        item(key = "album_error") {
                            val remediationLabel = when (errorRemediation) {
                                PluginErrorRemediation.SIGN_IN ->
                                    stringResource(R.string.plugin_error_action_sign_in)
                                PluginErrorRemediation.CONFIGURE_VARS ->
                                    stringResource(R.string.plugin_error_action_configure)
                                null -> null
                            }
                            AlbumDetailEmptyStatusBlock(
                                title = stringResource(R.string.bm_album_load_failed_title),
                                message = errorMessage.orEmpty(),
                                actionLabel = if (onRetry != null) stringResource(R.string.bm_retry) else null,
                                onAction = onRetry,
                                primaryActionLabel = if (remediationLabel != null && onOpenPluginAuth != null) remediationLabel else null,
                                onPrimaryAction = if (errorRemediation != null && onOpenPluginAuth != null) {
                                    { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) }
                                } else {
                                    null
                                },
                                primaryActionTestTag = "album_detail_remediate_button",
                                primaryInk = primaryInk,
                                secondaryInk = secondaryInk,
                                buttonFill = actionCircleFill,
                                buttonBorder = actionCircleBorder,
                                containerTestTag = "album_detail_error_state",
                                actionTestTag = "album_detail_retry_button",
                            )
                        }
                    }

                    AlbumDetailTrackListState.EMPTY_OFFLINE -> {
                        item(key = "album_offline_empty") {
                            AlbumDetailEmptyStatusBlock(
                                title = null,
                                message = stringResource(R.string.bm_album_offline_not_cached),
                                actionLabel = null,
                                onAction = null,
                                primaryInk = primaryInk,
                                secondaryInk = secondaryInk,
                                buttonFill = actionCircleFill,
                                buttonBorder = actionCircleBorder,
                                containerTestTag = "album_detail_offline_empty",
                                actionTestTag = "",
                            )
                        }
                    }

                    AlbumDetailTrackListState.EMPTY_NO_TRACKS -> {
                        item(key = "album_empty") {
                            AlbumDetailEmptyStatusBlock(
                                title = null,
                                message = stringResource(R.string.bm_album_empty_tracks),
                                actionLabel = if (onRetry != null) stringResource(R.string.bm_refresh_again) else null,
                                onAction = onRetry,
                                primaryInk = primaryInk,
                                secondaryInk = secondaryInk,
                                buttonFill = actionCircleFill,
                                buttonBorder = actionCircleBorder,
                                containerTestTag = "album_detail_empty_state",
                                actionTestTag = "album_detail_refetch_button",
                            )
                        }
                    }

                    AlbumDetailTrackListState.CONTENT -> if (album != null) {
                        if (!errorMessage.isNullOrBlank() && !isLoading && onRetry != null) {
                            item(key = "album_refresh_error_banner") {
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
                            item(key = "track_list_top_divider") {
                                AmHairlineDivider(
                                    startIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    endIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    color = hairlineDivider,
                                )
                            }
                        }
                    var flatIndex = 0
                    val seenTrackIds = HashSet<String>(songs.size)
                    discGroups.forEach { (discNum, discSongs) ->
                        if (hasMultipleDiscs) {
                            val discTitle = album.discTitles[discNum]
                            item(key = "disc_header_$discNum") {
                                Column(
                                    modifier = Modifier.padding(
                                        start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        top = 14.dp,
                                        bottom = 4.dp,
                                    ),
                                ) {
                                    Text(
                                        text = if (!discTitle.isNullOrBlank()) {
                                            stringResource(R.string.bm_disc_title_named, discNum, discTitle)
                                        } else {
                                            stringResource(R.string.bm_disc_title, discNum)
                                        },
                                        style = AmTheme.typography.headline,
                                        color = primaryInk,
                                        modifier = Modifier.testTag("disc_header_$discNum"),
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    AmHairlineDivider(color = hairlineDivider)
                                }
                            }
                        }

                        discSongs.forEachIndexed { localIdx, song ->
                            val targetIndex = flatIndex++
                            val rowKey = if (seenTrackIds.add(song.id)) song.id else "${song.id}_$targetIndex"
                            item(key = rowKey) {
                                val isCurrent = song.id == currentPlayingSongId
                                val isSongDownloaded = song.id in downloadedSongIds
                                val openSongContextMenu: (Float, Rect?, String?) -> Unit = { anchorY, anchorBounds, anchorId ->
                                    contextMenu?.showSongMenu(
                                        song = song,
                                        anchorYFraction = anchorY,
                                        anchorBoundsInRoot = anchorBounds,
                                        anchorId = anchorId,
                                        isDarkSurface = !isLightBackdrop,
                                        ambientPalette = ambient.palette,
                                        backdrop = appMenuBackdrop,
                                        context = context,
                                        toastController = toastController,
                                        isDownloaded = isSongDownloaded,
                                        accentColor = colors.brandPrimary,
                                        albumSubtitleFallback = album.title,
                                        onPlaySingleSongOnly = onPlaySingleSongOnly,
                                        onPlayNext = { target ->
                                            onPlayNext(target)
                                            toastController.showSuccess(
                                                context.getString(R.string.bm_toast_added_play_next),
                                                target.title,
                                            )
                                        },
                                        onPlayLater = { target ->
                                            onPlayLater(target)
                                            toastController.showSuccess(
                                                context.getString(R.string.bm_toast_added_play_later),
                                                target.title,
                                            )
                                        },
                                        showQueueActions = true,
                                        onToggleStar = { target ->
                                            onToggleStar(target)
                                            toastController.showSuccess(
                                                context.getString(
                                                    if (target.isStarred) R.string.bm_toast_unfavorited else R.string.bm_toast_favorited,
                                                ),
                                                target.title,
                                            )
                                        },
                                        onDownload = { target ->
                                            val outcome = resolveSongDownloadActionOutcome(
                                                isLocalFolder = target.serverId.isLocalFolderId,
                                                isDownloaded = target.id in downloadedSongIds,
                                                canDownload = onDownloadSong != null,
                                            )
                                            if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                                                onDownloadSong?.invoke(target)
                                            }
                                            outcome.showNotice(toastController, context)
                                        },
                                        onShare = { target ->
                                            ShareMediaHelper.shareSong(context, target)
                                        },
                                        onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                        onGoToAlbum = { _, _ ->
                                            coroutineScope.launch { listState.animateScrollToItem(0) }
                                        },
                                        onGoToArtists = onGoToArtists,
                                        onShowMediaInfo = onShowMediaInfo,
                                        onShareLyrics = {
                                            if (onOpenLyricsShare != null) {
                                                onOpenLyricsShare(song)
                                            } else {
                                                toastController.showInfo(
                                                    context.getString(R.string.bm_toast_share_lyrics_in_player),
                                                )
                                            }
                                        },
                                    )
                                }
                                TrackSwipeActionRow(
                                    itemKey = rowKey,
                                    onPlayNext = { onPlayNext(song) },
                                    onPlayLater = { onPlayLater(song) },
                                    idleIconTint = primaryInk.copy(alpha = 0.78f),
                                    armedIconTint = colors.brandPrimary,
                                ) {
                                    ImmersiveAlbumTrackRow(
                                        trackNumberLabel = AlbumMetadataFormatter.formatTrackNumber(
                                            trackNumber = song.trackNumber,
                                            fallbackZeroBasedIndex = localIdx,
                                        ),
                                        song = song,
                                        isCurrent = isCurrent,
                                        isPlaying = isPlaying,
                                        primaryColor = primaryInk,
                                        secondaryColor = secondaryInk,
                                        moreIconColor = trackMoreInk,
                                        isLightBackdrop = isLightBackdrop,
                                        onPlay = { onPlayAlbum(album, songs, targetIndex, false) },
                                        onOpenContextMenu = openSongContextMenu,
                                    )
                                }
                                if (localIdx < discSongs.lastIndex) {
                                    AmHairlineDivider(
                                        startIndent = ALBUM_TRACK_DIVIDER_START_INDENT,
                                        endIndent = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        color = hairlineDivider,
                                    )
                                }
                            }
                        }
                    }

                    if (isLoadingMoreSongs || (hasMoreSongs && onLoadMoreSongs != null)) {
                        item(key = "album_songs_pagination_footer") {
                            val footerButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
                                container = actionCircleFill,
                                content = primaryInk,
                                outline = actionCircleBorder,
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        vertical = 12.dp,
                                    )
                                    .testTag("album_songs_pagination_footer"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (isLoadingMoreSongs) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                                        Text(
                                            text = stringResource(R.string.album_songs_loading_more),
                                            style = AmTheme.typography.caption1,
                                            color = secondaryInk,
                                        )
                                    }
                                } else if (hasMoreSongs && onLoadMoreSongs != null) {
                                    if (!loadMoreSongsError.isNullOrBlank()) {
                                        Text(
                                            text = loadMoreSongsError,
                                            style = AmTheme.typography.caption1.copy(textAlign = TextAlign.Center),
                                            color = secondaryInk,
                                        )
                                    }
                                    WeiloMochiButton(
                                        onClick = onLoadMoreSongs,
                                        style = MochiButtonStyle.Tonal,
                                        colors = footerButtonColors,
                                        yieldToScroll = true,
                                        minHeight = 40.dp,
                                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("album_load_more_songs_btn"),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (!loadMoreSongsError.isNullOrBlank()) {
                                                    R.string.album_songs_retry_load_more
                                                } else {
                                                    R.string.album_songs_load_more
                                                },
                                            ),
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = primaryInk,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "album_footer") {
                        val footerSummary = remember(songs, context) {
                            AlbumMetadataFormatter.formatAlbumFooterSummary(
                                songCount = songs.size,
                                totalDurationMs = songs.sumOf { it.durationMs },
                                context = context,
                            )
                        }
                        val footerCopyright = remember(album.copyright) {
                            AlbumMetadataFormatter.normalizeAlbumCopyright(album.copyright)
                        }
                        val audiophileMeta = remember(album, songs) {
                            AlbumMetadataFormatter.resolveAudiophileMetadata(album, songs)
                        }
                        val copyrightInk = remember(secondaryInk) {
                            secondaryInk.copy(alpha = (secondaryInk.alpha * 0.85f).coerceIn(0.38f, 0.58f))
                        }
                        if (footerSummary.isNotEmpty() || footerCopyright != null || audiophileMeta.hasAny) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                        top = 2.dp,
                                    ),
                            ) {
                                AmHairlineDivider(color = hairlineDivider)
                                Spacer(modifier = Modifier.height(14.dp))
                                if (footerSummary.isNotEmpty()) {
                                    Text(
                                        text = footerSummary,
                                        style = AmTheme.typography.caption1.copy(
                                            fontSize = 13.sp,
                                            lineHeight = 17.sp,
                                        ).tabularNumbers,
                                        color = secondaryInk,
                                    )
                                }
                                if (audiophileMeta.hasAny) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    AlbumAudiophileMetadataBlock(
                                        meta = audiophileMeta,
                                        badgeFill = actionCircleFill,
                                        primaryInk = primaryInk,
                                        secondaryInk = copyrightInk,
                                    )
                                }
                                if (footerCopyright != null) {
                                    if (footerSummary.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                    }
                                    Text(
                                        text = footerCopyright,
                                        style = AmTheme.typography.caption1.copy(
                                            fontSize = 12.sp,
                                            lineHeight = 16.5.sp,
                                        ),
                                        color = copyrightInk,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("album_detail_copyright"),
                                    )
                                }
                            }
                        }
                    }
                    }
                }
            }
            }

            // Layer C: Floating Liquid Glass top controls (44dp `<` circle + 104×44dp `[Share | •••]` pill)
            DetailCornerTopBar(
                topChromeAlphaProvider = topChromeAlphaProvider,
            ) {
                DetailCornerBackButton(
                    onClick = onBack,
                    spec = cornerGlassSpec,
                    iconTint = animatedTopBarIconInk,
                    backdrop = activeGlassBackdrop,
                    glassTier = glassTier,
                    canSampleBackdrop = { true },
                    testTag = "album_detail_back",
                    modifier = Modifier.align(Alignment.CenterStart),
                )

                MochiText(
                    text = album?.title ?: "",
                    style = AmTheme.typography.navInlineTitle.copy(
                        textAlign = TextAlign.Center,
                    ),
                    color = animatedTopBarIconInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    minFontScale = 0.85f,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.44f)
                        .graphicsLayer { alpha = pinnedTitleAlphaState.value },
                )

                if (album != null) {
                    val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
                    val openAlbumMoreMenu: (Rect) -> Unit = { bounds ->
                        val rootHeight = view.height.coerceAtLeast(1).toFloat()
                        val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                        contextMenu?.showAlbumMenu(
                            album = album,
                            anchorYFraction = anchorY,
                            anchorBoundsInRoot = bounds,
                            anchorId = ALBUM_DETAIL_MORE_ANCHOR_ID,
                            isDarkSurface = !isLightBackdrop,
                            ambientPalette = ambient.palette,
                            backdrop = appMenuBackdrop,
                            context = context,
                            toastController = toastController,
                            isDownloaded = allDownloaded,
                            accentColor = colors.brandPrimary,
                            onPlayNext = {
                                if (songs.isNotEmpty()) {
                                    if (onPlayAlbumNext != null) {
                                        onPlayAlbumNext(songs)
                                    } else {
                                        songs.firstOrNull()?.let(onPlayNext)
                                    }
                                    toastController.showSuccess(
                                        context.getString(R.string.bm_toast_added_play_next),
                                        album.title,
                                    )
                                }
                            },
                            onPlayLater = {
                                if (songs.isNotEmpty()) {
                                    if (onPlayAlbumLater != null) {
                                        onPlayAlbumLater(songs)
                                    } else {
                                        songs.firstOrNull()?.let(onPlayLater)
                                    }
                                    toastController.showSuccess(
                                        context.getString(R.string.bm_toast_added_play_later),
                                        album.title,
                                    )
                                }
                            },
                            onOpenDetail = {},
                            onDownloadAlbum = { targetAlbum ->
                                val outcome = resolveAlbumCacheConfirmOutcome(
                                    isLocalFolder = targetAlbum.serverId.isLocalFolderId,
                                    allDownloaded = allDownloaded,
                                    hasSongs = songs.isNotEmpty(),
                                    canDownload = onDownloadAlbum != null,
                                )
                                if (outcome == AlbumCacheConfirmOutcome.START_DOWNLOAD) {
                                    onDownloadAlbum?.invoke(targetAlbum, songs)
                                }
                                outcome.showNotice(toastController, context)
                            },
                            onToggleFavorite = onToggleFavoriteAlbum?.let { handler ->
                                { targetAlbum ->
                                    handler(targetAlbum)
                                    toastController.showSuccess(
                                        context.getString(
                                            if (targetAlbum.isStarred) R.string.bm_album_unfavorited else R.string.bm_album_favorited,
                                        ),
                                        targetAlbum.title,
                                    )
                                }
                            },
                            onShare = { targetAlbum ->
                                ShareMediaHelper.shareAlbum(context, targetAlbum)
                            },
                            onAddToPlaylist = { targetAlbum ->
                                if (songs.isNotEmpty() && songs.size == targetAlbum.songCount) {
                                    playlistActions.add(songs)
                                } else {
                                    playlistActions.addAlbum(targetAlbum)
                                }
                            },
                            onGoToArtists = onGoToArtists,
                        )
                    }

                    DetailCornerActionCapsule(
                        spec = cornerGlassSpec,
                        backdrop = activeGlassBackdrop,
                        glassTier = glassTier,
                        canSampleBackdrop = { true },
                        primaryActionContentDescription = stringResource(R.string.bm_album_share_a11y),
                        primaryActionTestTag = "album_detail_share",
                        onPrimaryActionClick = { ShareMediaHelper.shareAlbum(context, album) },
                        moreAnchorId = ALBUM_DETAIL_MORE_ANCHOR_ID,
                        moreTestTag = "album_detail_more",
                        moreIconTint = animatedTopBarIconInk,
                        onOpenMoreMenu = openAlbumMoreMenu,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        Image(
                            painter = rememberVectorPainter(WeiloMochiIcons.share(selected = false)),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(animatedTopBarIconInk),
                            modifier = Modifier
                                .offset(x = (-1).dp)
                                .size(24.dp),
                        )
                    }
                }
            }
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

@Composable
private fun AlbumAudiophileMetadataBlock(
    meta: AlbumMetadataFormatter.AudiophileMetadata,
    badgeFill: Color,
    primaryInk: Color,
    secondaryInk: Color,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("album_detail_audiophile_meta"),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        meta.dynamicRangeDr?.let { dr ->
            Text(
                text = stringResource(R.string.album_meta_dr_badge, dr),
                style = AmTheme.typography.badgeMicro.tabularNumbers.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = primaryInk,
                modifier = Modifier
                    .padding(bottom = 3.dp)
                    .clip(AmHardwareShapes.Capsule)
                    .background(badgeFill, AmHardwareShapes.Capsule)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .testTag("album_detail_dr_badge"),
            )
        }
        val entries = listOfNotNull(
            meta.recordLabel?.let { stringResource(R.string.album_meta_label) to it },
            meta.catalogNumber?.let { stringResource(R.string.album_meta_catalog) to it },
            meta.releaseVersion?.let { stringResource(R.string.album_meta_edition) to it },
            meta.originalReleaseDate?.let { stringResource(R.string.album_meta_original_date) to it },
            meta.musicBrainzId?.let { stringResource(R.string.album_meta_mbid) to it },
        )
        entries.forEach { (label, value) ->
            Text(
                text = "$label · $value",
                style = AmTheme.typography.caption1.tabularNumbers.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                ),
                color = secondaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AlbumDescriptionBlock(
    description: String,
    textColor: Color,
    actionColor: Color,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(description) { mutableStateOf(false) }
    var isTruncated by remember(description) { mutableStateOf(false) }
    val showMoreButton = !expanded && isTruncated
    val bodyStyle = AmTheme.typography.subhead.copy(
        fontSize = 14.5.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    )

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("album_detail_description")
                .clickable(
                    enabled = isTruncated || expanded,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    expanded = !expanded
                },
        ) {
            BasicText(
                text = description,
                style = bodyStyle.copy(color = textColor),
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Clip,
                onTextLayout = { layoutResult ->
                    if (!expanded) {
                        isTruncated = layoutResult.hasVisualOverflow
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        if (showMoreButton) {
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                    }
                    .drawWithCache {
                        val lineHeightPx = 21.dp.toPx().coerceAtMost(size.height)
                        val fadeTop = (size.height - lineHeightPx).coerceAtLeast(0f)
                        val maskWidth = 78.dp.toPx().coerceAtMost(size.width)
                        val maskStartX = (size.width - maskWidth).coerceAtLeast(0f)
                        val fadeSolidX = maskStartX + maskWidth * 0.64f
                        val maskBrush = if (size.width > 0f && size.height > 0f) {
                            MochiSmoothGradient.horizontal(
                                from = Color.Transparent,
                                to = Color.Black,
                                startX = maskStartX,
                                endX = fadeSolidX,
                            )
                        } else {
                            null
                        }
                        onDrawWithContent {
                            drawContent()
                            if (showMoreButton && maskBrush != null) {
                                drawRect(
                                    brush = maskBrush,
                                    topLeft = Offset(maskStartX, fadeTop),
                                    size = Size(maskWidth, size.height - fadeTop),
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                        }
                    },
            )

            if (showMoreButton) {
                Text(
                    text = stringResource(R.string.bm_more),
                    style = bodyStyle.copy(fontWeight = FontWeight.Bold),
                    color = actionColor,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .testTag("album_detail_description_more")
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { expanded = true },
                        )
                        .padding(start = 6.dp),
                )
            }
        }

        if (expanded) {
            Text(
                text = stringResource(R.string.bm_collapse),
                style = bodyStyle.copy(fontWeight = FontWeight.Bold),
                color = actionColor,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 4.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { expanded = false },
                    ),
            )
        }
    }
}

private class TrackRowBoundsHolder {
    var centerYFraction: Float = 0.45f
    var boundsInRoot: Rect? = null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImmersiveAlbumTrackRow(
    trackNumberLabel: String,
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    moreIconColor: Color,
    isLightBackdrop: Boolean,
    onPlay: () -> Unit,
    onOpenContextMenu: (Float, Rect?, String?) -> Unit,
) {
    val view = LocalView.current
    val boundsHolder = remember { TrackRowBoundsHolder() }
    val rowInteraction = remember { MutableInteractionSource() }
    val rowIndication = amTrackRowPressIndication(
        tint = if (isLightBackdrop) Color.Black else Color.White,
        alpha = if (isLightBackdrop) 0.08f else 0.12f,
    )
    val trackMenuAnchorId = "track_menu_${song.id}"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ALBUM_TRACK_ROW_HEIGHT)
            .testTag("track_row_${song.id}")
            .onGloballyPositioned { coords ->
                val bounds = coords.boundsInRoot()
                boundsHolder.boundsInRoot = bounds
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val centerY = bounds.top + bounds.height * 0.5f
                boundsHolder.centerYFraction = (centerY / rootHeight).coerceIn(0.05f, 0.95f)
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Keep row tap/long-press separate from the trailing `•••` Liquid Menu trigger so
        // combinedClickable (Main pass) never intercepts liquidMenuTrigger's Final-pass quick tap.
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = ALBUM_TRACK_ROW_HEIGHT)
                .clip(AmHardwareShapes.SearchField)
                .weiloTrackRowPressFeedback(
                    shape = AmHardwareShapes.SearchField,
                    tint = if (isLightBackdrop) Color.Black else Color.White,
                    alpha = if (isLightBackdrop) 0.08f else 0.12f,
                )
                .combinedClickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onPlay,
                    onLongClick = { onOpenContextMenu(boundsHolder.centerYFraction, boundsHolder.boundsInRoot, null) },
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left outer gutter (0..20dp) reserved for the starred Mochi Star indicator (centered at x=10dp)
            Box(
                modifier = Modifier.width(ALBUM_CONTENT_HORIZONTAL_PADDING),
                contentAlignment = Alignment.Center,
            ) {
                if (song.isStarred) {
                    Image(
                        painter = rememberVectorPainter(WeiloMochiIcons.star(selected = true)),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(secondaryColor),
                        modifier = Modifier
                            .size(10.dp)
                            .testTag("track_row_star_${song.id}"),
                    )
                }
            }

            // Track number slot centered at x=31dp (20..42dp), followed by 10dp gap so title starts at x=52dp
            Box(
                modifier = Modifier.width(ALBUM_TRACK_NUMBER_SLOT_WIDTH),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    AmNowPlayingEqualizerBars(
                        isPlaying = isPlaying,
                        barColor = primaryColor,
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("now_playing_equalizer"),
                    )
                } else {
                    Text(
                        text = trackNumberLabel,
                        style = AmTheme.typography.body.copy(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Normal,
                        ).tabularNumbers,
                        color = secondaryColor,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Spacer(modifier = Modifier.width(ALBUM_TRACK_NUMBER_TITLE_GAP))

            Text(
                text = song.title,
                style = AmTheme.typography.body.copy(
                    fontSize = 16.sp,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = primaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        AmTrackMoreButton(
            tint = moreIconColor,
            anchorId = trackMenuAnchorId,
            testTag = trackMenuAnchorId,
            onOpenMenu = { anchorY, bounds ->
                onOpenContextMenu(anchorY, bounds, trackMenuAnchorId)
            },
            modifier = Modifier.padding(end = ALBUM_TRACK_MORE_END_PADDING),
        )
    }
}

/**
 * Pixel-calibrated Album Detail vector icons matching the reference geometry, stroke weights,
 * solid shuffle arrowheads, and optical proportions.
 */
@Immutable
private object AlbumDetailIcons {
    private const val VIEWPORT = 24f

    /** Bold crossing S-curves with solid rounded triangular arrowheads matching the reference shuffle glyph. */
    val Shuffle: ImageVector by lazy {
        iconBuilder("AlbumShuffle").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.45f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Continuous S-curve (bottom-left -> top-right)
                moveTo(2.8f, 16.7f)
                horizontalLineTo(5.6f)
                curveTo(10.0f, 16.7f, 11.2f, 7.3f, 15.6f, 7.3f)
                horizontalLineTo(17.4f)
                // Split crossing S-curve (top-left -> bottom-right)
                moveTo(2.8f, 7.3f)
                horizontalLineTo(5.6f)
                curveTo(7.1f, 7.3f, 8.2f, 8.2f, 9.2f, 9.6f)
                moveTo(12.6f, 14.4f)
                curveTo(13.6f, 15.8f, 14.7f, 16.7f, 16.2f, 16.7f)
                horizontalLineTo(17.4f)
            }
            path(fill = SolidColor(Color.Black)) {
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 7.3f, halfH = 3.25f)
                addSolidRightArrowhead(baseX = 16.4f, tipX = 21.6f, cy = 16.7f, halfH = 3.25f)
            }
        }.build()
    }

    /** Plump rounded solid Play triangle calibrated to the reference pill button. */
    val Play: ImageVector by lazy {
        iconBuilder("AlbumPlay").apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5.4f, 4.45f)
                arcTo(1.75f, 1.75f, 0f, false, true, 8.08f, 2.96f)
                lineTo(19.65f, 10.51f)
                arcTo(1.75f, 1.75f, 0f, false, true, 19.65f, 13.49f)
                lineTo(8.08f, 21.04f)
                arcTo(1.75f, 1.75f, 0f, false, true, 5.4f, 19.55f)
                close()
            }
        }.build()
    }

    private fun iconBuilder(name: String): ImageVector.Builder = ImageVector.Builder(
        name = name,
        defaultWidth = VIEWPORT.dp,
        defaultHeight = VIEWPORT.dp,
        viewportWidth = VIEWPORT,
        viewportHeight = VIEWPORT,
    )

    private fun PathBuilder.addSolidRightArrowhead(
        baseX: Float,
        tipX: Float,
        cy: Float,
        halfH: Float,
    ) {
        val r = 0.65f
        moveTo(baseX, cy - halfH + r)
        arcTo(r, r, 0f, false, true, baseX + r * 1.45f, cy - halfH + r * 0.25f)
        lineTo(tipX - r * 0.9f, cy - r * 0.65f)
        arcTo(r, r, 0f, false, true, tipX - r * 0.9f, cy + r * 0.65f)
        lineTo(baseX + r * 1.45f, cy + halfH - r * 0.25f)
        arcTo(r, r, 0f, false, true, baseX, cy + halfH - r)
        close()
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

@Composable
private fun AlbumDetailEmptyStatusBlock(
    title: String?,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    primaryInk: Color,
    secondaryInk: Color,
    buttonFill: Color,
    buttonBorder: Color,
    containerTestTag: String,
    actionTestTag: String,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    primaryActionTestTag: String = "",
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(containerTestTag)
            .padding(horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = AmTheme.typography.headline.copy(textAlign = TextAlign.Center),
                color = primaryInk,
            )
        }
        if (message.isNotBlank()) {
            Text(
                text = message,
                style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                color = secondaryInk,
            )
        }
        val hasPrimary = !primaryActionLabel.isNullOrBlank() && onPrimaryAction != null
        val hasSecondary = !actionLabel.isNullOrBlank() && onAction != null
        if (hasPrimary || hasSecondary) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasPrimary) {
                    WeiloMochiButton(
                        onClick = onPrimaryAction!!,
                        style = MochiButtonStyle.Filled,
                        yieldToScroll = true,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                        modifier = Modifier.then(
                            if (primaryActionTestTag.isNotEmpty()) Modifier.testTag(primaryActionTestTag) else Modifier,
                        ),
                    ) {
                        Text(
                            text = primaryActionLabel!!,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                }
                if (hasSecondary) {
                    val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
                    val actionColors = remember(baseTonal, buttonFill, primaryInk) {
                        baseTonal.copy(
                            container = buttonFill,
                            content = primaryInk,
                            glow = primaryInk.copy(alpha = 0.22f),
                        )
                    }
                    WeiloMochiButton(
                        onClick = onAction!!,
                        style = MochiButtonStyle.Tonal,
                        yieldToScroll = true,
                        minHeight = 40.dp,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                        colors = actionColors,
                        modifier = Modifier.then(if (actionTestTag.isNotEmpty()) Modifier.testTag(actionTestTag) else Modifier),
                    ) {
                        Text(
                            text = actionLabel!!,
                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                            color = primaryInk,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumDetailRefreshErrorBanner(
    errorMessage: String,
    onRetry: () -> Unit,
    primaryInk: Color,
    secondaryInk: Color,
    bannerFill: Color,
    bannerBorder: Color,
) {
    val bannerShape = remember { ContinuousRoundedRectangle(14.dp) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING, vertical = 8.dp)
            .clip(bannerShape)
            .background(bannerFill, bannerShape)
            .border(0.75.dp, bannerBorder, bannerShape)
            .testTag("album_detail_refresh_error_banner")
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.bm_album_refresh_failed_cached),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = errorMessage,
                style = AmTheme.typography.caption1,
                color = secondaryInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val baseTonal = weiloMochiButtonColors(style = MochiButtonStyle.Tonal)
        val retryColors = remember(baseTonal, bannerFill, primaryInk) {
            baseTonal.copy(
                container = bannerFill,
                content = primaryInk,
                glow = primaryInk.copy(alpha = 0.22f),
            )
        }
        WeiloMochiButton(
            onClick = onRetry,
            style = MochiButtonStyle.Tonal,
            yieldToScroll = true,
            minHeight = 32.dp,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            colors = retryColors,
            modifier = Modifier.testTag("album_detail_refresh_retry_button"),
        ) {
            Text(
                text = stringResource(R.string.bm_retry),
                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                color = primaryInk,
            )
        }
    }
}

private const val ALBUM_DETAIL_MORE_ANCHOR_ID: String = "album_detail_more"
private const val ALBUM_DETAIL_CACHE_ANCHOR_ID: String = "album_detail_cache_confirm"
private const val ALBUM_CACHE_ACTION_YES: String = "album_cache_yes"
private const val ALBUM_CACHE_ACTION_NO: String = "album_cache_no"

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
        SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE,
        SongDownloadActionOutcome.ALREADY_DOWNLOADED,
        -> toastController.showInfo(msg)
    }
}

internal fun resolveSongDownloadActionOutcome(
    isLocalFolder: Boolean,
    isDownloaded: Boolean,
    canDownload: Boolean,
): SongDownloadActionOutcome = when {
    isLocalFolder -> SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE
    isDownloaded -> SongDownloadActionOutcome.ALREADY_DOWNLOADED
    canDownload -> SongDownloadActionOutcome.START_DOWNLOAD
    else -> SongDownloadActionOutcome.DOWNLOAD_UNAVAILABLE
}

internal enum class AlbumCacheConfirmOutcome(
    val toastMessage: String,
    @androidx.annotation.StringRes val toastMessageRes: Int,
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
        AlbumCacheConfirmOutcome.EMPTY_ALBUM,
        AlbumCacheConfirmOutcome.DOWNLOAD_UNAVAILABLE,
        -> toastController.showError(msg)
        AlbumCacheConfirmOutcome.LOCAL_ALBUM_ALREADY_ON_DEVICE,
        AlbumCacheConfirmOutcome.ALREADY_DOWNLOADED,
        -> toastController.showInfo(msg)
    }
}

internal fun resolveAlbumCacheConfirmOutcome(
    isLocalFolder: Boolean,
    allDownloaded: Boolean,
    hasSongs: Boolean,
    canDownload: Boolean,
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

private const val ALBUM_LOAD_MORE_PREFETCH_THRESHOLD: Int = 15
private const val ALBUM_HERO_COVER_WIDTH_FRACTION: Float = 0.677f
private val ALBUM_CONTENT_HORIZONTAL_PADDING = 20.dp
private val ALBUM_TRACK_NUMBER_SLOT_WIDTH = 22.dp
private val ALBUM_TRACK_NUMBER_TITLE_GAP = 10.dp
private val ALBUM_TRACK_DIVIDER_START_INDENT =
    ALBUM_CONTENT_HORIZONTAL_PADDING + ALBUM_TRACK_NUMBER_SLOT_WIDTH + ALBUM_TRACK_NUMBER_TITLE_GAP
private val ALBUM_TRACK_ROW_HEIGHT = 52.dp
private val ALBUM_TRACK_MORE_END_PADDING = 10.dp
private val ALBUM_HERO_TOP_OFFSET =
    DetailCornerChromeMetrics.TopOffset + DetailCornerChromeMetrics.ControlHeight + 24.dp
private val ALBUM_ACTION_BUTTON_HEIGHT = 48.dp
private val ALBUM_PLAY_BUTTON_WIDTH = 160.dp
