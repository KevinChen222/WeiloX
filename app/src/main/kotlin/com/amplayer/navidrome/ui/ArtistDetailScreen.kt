package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAlbumPreview
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.AmTopChromeMetrics
import com.amplayer.navidrome.core.designsystem.components.AmTopProgressiveScrim
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiActivityIndicator
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiAlbumGridSkeleton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiIcons
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.mochi.weiloMochiButtonColors
import com.amplayer.navidrome.core.designsystem.mochi.weiloTrackRowPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBounce
import ui.feice.mochi.effect.mask.MochiSmoothGradient
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.ui.common.AmTrackMoreButton
import com.amplayer.navidrome.ui.common.labelRes
import com.amplayer.navidrome.ui.common.LocalCustomArtworkController
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.LocalSongActions
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.common.rememberCustomImagePicker
import com.amplayer.navidrome.ui.navigation.ALBUM_BACKDROP_CROSSFADE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.ALBUM_PALETTE_GATE_TIMEOUT_MS
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.withFloatingPreviewOpening
import com.amplayer.navidrome.ui.navigation.AlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomTopChromeKey
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.albumZoomSourceTopChrome
import com.amplayer.navidrome.ui.navigation.shouldHoldColdAlbumBackdropGate
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.amplayer.navidrome.ui.plugin.PluginAuthTab
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toInitialAuthTab
import com.amplayer.navidrome.ui.settings.MenuAlignmentIcons
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay

private val ARTIST_CONTENT_HORIZONTAL_PADDING = 20.dp
private val ARTIST_HERO_PLAY_BUTTON_SIZE = 40.dp
private val ARTIST_ALBUM_GRID_COLUMN_GAP = 12.dp
private val ARTIST_ALBUM_GRID_ROW_GAP = 20.dp
private const val ARTIST_HERO_ASPECT_RATIO = 0.92f
private const val ARTIST_BACKDROP_CROSSFADE_MS = 340

private class ArtistHeroBottomBlendCache {
    private var cachedColor: Color = Color.Unspecified
    private var cachedFadeEndY: Float = Float.NaN
    private var cachedBrush: Brush? = null

    fun obtain(color: Color, fadeEndY: Float): Brush {
        val existing = cachedBrush
        if (existing != null && cachedColor == color && cachedFadeEndY == fadeEndY) {
            return existing
        }
        val created = MochiSmoothGradient.vertical(
            from = color.copy(alpha = 0f),
            to = color,
            startY = 0f,
            endY = fadeEndY,
        )
        cachedColor = color
        cachedFadeEndY = fadeEndY
        cachedBrush = created
        return created
    }
}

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
    val view = LocalView.current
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

    val uniqueAlbums = remember(artistDetail?.albums) {
        artistDetail?.albums.orEmpty().distinctBy { it.id }
    }
    val defaultSortedAlbums = remember(uniqueAlbums) {
        AlbumSortComparators.sortArtistAlbums(
            albums = uniqueAlbums,
            order = ArtistAlbumSortOrder.Default,
        )
    }
    val sortedAlbums = remember(uniqueAlbums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(
            albums = uniqueAlbums,
            order = selectedSortOrder,
        )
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
        }.collect { (lastVisible, total) ->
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
    val heroFallbackAlbum = defaultSortedAlbums.firstOrNull()
    val heroCoverRequest = remember(artist?.serverId, artist?.coverArtId, heroFallbackAlbum) {
        val artistCoverId = artist?.coverArtId?.takeUnless(String::isBlank)
        if (artistCoverId != null) {
            SubsonicCoverRequest(artist.serverId, artistCoverId, CoverArtTier.DETAIL_640)
        } else {
            heroFallbackAlbum?.let { SubsonicCoverRequest.from(it, CoverArtTier.DETAIL_640) }
        }
    }
    val heroImageRequest = remember(context, heroCoverRequest) {
        heroCoverRequest?.let { req ->
            val memCache = SingletonImageLoader.get(context).memoryCache
            val gridKey = SubsonicCoverRequest(
                serverId = req.serverId,
                coverArtId = req.coverArtId,
                tier = CoverArtTier.GRID_400,
            ).stableCacheKey
            val thumbKey = SubsonicCoverRequest(
                serverId = req.serverId,
                coverArtId = req.coverArtId,
                tier = CoverArtTier.THUMBNAIL_240,
            ).stableCacheKey
            val placeholderKey = if (memCache?.get(MemoryCache.Key(gridKey)) != null) {
                gridKey
            } else {
                thumbKey
            }
            req.toCoilImageRequest(context = context, crossfadeMillis = 0)
                .newBuilder()
                .placeholderMemoryCacheKey(placeholderKey)
                .build()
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
    val latestRelease = remember(defaultSortedAlbums, sortedAlbums) {
        defaultSortedAlbums.maxByOrNull { it.year ?: 0 } ?: sortedAlbums.firstOrNull()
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

        val topBarIconColor = primaryInk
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
                ),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = bottomClearance + 28.dp),
            ) {
                item(key = "artist_hero") {
                    val isStarred = artist?.isStarred == true

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(ARTIST_HERO_ASPECT_RATIO),
                    ) {
                        // Full-bleed immersive artist photo blending seamlessly into extracted page color
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    drawRect(
                                        color = lerp(
                                            animatedBackdropColorState.value,
                                            Color.Black,
                                            0.22f,
                                        ),
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = artist?.name?.take(1)?.uppercase() ?: "♪",
                                style = AmTheme.typography.body.copy(
                                    fontSize = 84.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = Color.White.copy(alpha = 0.22f),
                            )
                            if (customArtistImageRequest != null && !customArtistHeroFailed) {
                                AsyncImage(
                                    model = customArtistImageRequest,
                                    contentDescription = artist?.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                    onError = { customArtistHeroFailed = true },
                                )
                            } else if (heroImageRequest != null) {
                                AsyncImage(
                                    model = heroImageRequest,
                                    contentDescription = artist?.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        // Subtle top scrim for status bar & white top-bar controls legibility over bright photos
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(116.dp)
                                .background(topScrimBrush),
                        )

                        // Seamless multi-stop bottom gradient blending artwork into full-bleed backdrop
                        // with a solid bottom lock strip so fractional DPI never creates a 1px seam.
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(256.dp)
                                .drawBehind {
                                    val targetColor = animatedBackdropColorState.value
                                    val fadeEndY = (size.height * 0.94f).coerceAtLeast(1f)
                                    val brush = bottomBlendCache.obtain(
                                        color = targetColor,
                                        fadeEndY = fadeEndY,
                                    )
                                    drawRect(
                                        brush = brush,
                                        topLeft = Offset.Zero,
                                        size = Size(size.width, fadeEndY),
                                    )
                                    drawRect(
                                        color = targetColor,
                                        topLeft = Offset(0f, fadeEndY - 1f),
                                        size = Size(
                                            size.width,
                                            (size.height - fadeEndY + 1f).coerceAtLeast(0f),
                                        ),
                                    )
                                },
                        )

                        // Centered ExtraBold artist title + circular [ Shuffle | Play | Favorite ] triad
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(
                                    start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    bottom = 14.dp,
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            val hasPlayableContent = sortedAlbums.isNotEmpty() ||
                                (pluginSongs.isNotEmpty() && onPlayArtistSongs != null)

                            Text(
                                text = artist?.name ?: stringResource(R.string.bm_artist),
                                style = AmTheme.typography.largeTitle.copy(
                                    fontSize = 34.sp,
                                    lineHeight = 38.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-0.5).sp,
                                    textAlign = TextAlign.Center,
                                    shadow = heroTitleShadow,
                                ),
                                color = primaryInk,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                minFontScale = 0.85f,
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                // Shuffle translucent glass circle button
                                LiquidGlassCircleButton(
                                    onClick = {
                                        val firstAlbum = sortedAlbums.firstOrNull()
                                        if (firstAlbum != null) {
                                            onPlayAlbumQuick(firstAlbum, AlbumQuickPlayMode.SHUFFLE)
                                        } else if (pluginSongs.isNotEmpty()) {
                                            onPlayArtistSongs?.invoke(pluginSongs.shuffled(), 0)
                                        }
                                    },
                                    contentDescription = stringResource(R.string.bm_shuffle),
                                    size = 44.dp,
                                    enabled = hasPlayableContent,
                                    style = LiquidGlassStyle.ON_ARTWORK,
                                    tintColor = secondaryCircleFill,
                                    backdrop = null,
                                ) {
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Shuffle),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(
                                            if (hasPlayableContent) primaryInk else disabledInk,
                                        ),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }

                                // Primary 56dp solid white Play CTA with tinted knockout triangle
                                LiquidGlassCircleButton(
                                    onClick = {
                                        val firstAlbum = sortedAlbums.firstOrNull()
                                        if (firstAlbum != null) {
                                            onPlayAlbumQuick(firstAlbum, AlbumQuickPlayMode.PLAY_NOW)
                                        } else if (pluginSongs.isNotEmpty()) {
                                            onPlayArtistSongs?.invoke(pluginSongs, 0)
                                        }
                                    },
                                    contentDescription = stringResource(R.string.bm_play),
                                    modifier = Modifier.testTag("artist_hero_play"),
                                    size = 56.dp,
                                    enabled = hasPlayableContent,
                                    style = LiquidGlassStyle.CLEAR,
                                    tintColor = Color.White,
                                    faceDarkFractionProvider = { 0f },
                                    backdrop = null,
                                ) {
                                    Image(
                                        painter = rememberVectorPainter(AmIcons.Play),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(playButtonIconTint),
                                        modifier = Modifier
                                            .size(22.dp)
                                            .offset(x = 1.5.dp),
                                    )
                                }

                                // Favorite star translucent glass circle button
                                LiquidGlassCircleButton(
                                    onClick = {
                                        artist?.let { onToggleFavoriteArtist?.invoke(it) }
                                    },
                                    contentDescription = stringResource(
                                        if (isStarred) R.string.bm_unfavorite else R.string.bm_artist_favorite,
                                    ),
                                    size = 44.dp,
                                    enabled = artist != null && onToggleFavoriteArtist != null,
                                    style = LiquidGlassStyle.ON_ARTWORK,
                                    tintColor = secondaryCircleFill,
                                    backdrop = null,
                                ) {
                                    Image(
                                        painter = rememberVectorPainter(
                                            WeiloMochiIcons.star(selected = isStarred),
                                        ),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(
                                            if (isStarred) favoriteActiveTint else primaryInk,
                                        ),
                                        modifier = Modifier
                                            .size(19.dp)
                                            .mochiBounce(trigger = isStarred),
                                    )
                                }
                            }
                        }
                    }
                }

                if (latestRelease != null) {
                    item(key = "artist_latest_release") {
                        val releaseShape = remember { AmShapes.PreviewCard.toHardwareClipShape() }
                        val releaseSourceKey = "artist_latest_${latestRelease.id}"
                        val releaseBoundsRef = remember(releaseSourceKey) { AlbumTileBoundsRef() }
                        val openLatestReleaseTile: (Album) -> Unit = { target ->
                            val anchor = releaseBoundsRef.toAnchor(
                                sourceKey = releaseSourceKey,
                                cornerRadiusDp = AmArtworkRadii.DetailHeroDp,
                            )
                            if (onOpenAlbumWithAnchor != null && anchor != null) {
                                onOpenAlbumWithAnchor(target, anchor)
                            } else {
                                onOpenAlbum(target)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    top = 8.dp,
                                    bottom = 4.dp,
                                )
                                .testTag("artist_latest_release_card")
                                .weiloCardPressFeedback(shape = releaseShape)
                                .clip(releaseShape)
                                .background(latestReleaseFill, releaseShape)
                                .border(width = 0.6.dp, color = latestReleaseBorder, shape = releaseShape)
                                .amContextMenuAnchorTrigger(
                                    onTap = { openLatestReleaseTile(latestRelease) },
                                    onOpenMenu = { anchorY, anchorBounds ->
                                        val releaseSubtitle = latestRelease.year?.takeIf { it > 0 }?.let {
                                            "${latestRelease.displayArtist} · $it"
                                        } ?: latestRelease.displayArtist
                                        contextMenu?.showAlbumMenu(
                                            album = latestRelease,
                                            anchorYFraction = anchorY,
                                            anchorBoundsInRoot = anchorBounds,
                                            isDarkSurface = true,
                                            ambientPalette = artistArtworkPalette,
                                            backdrop = appMenuBackdrop,
                                            previewCard = AmContextMenuAlbumPreview(
                                                title = latestRelease.title,
                                                subtitle = releaseSubtitle,
                                                coverRequest = SubsonicCoverRequest.from(latestRelease, CoverArtTier.GRID_400),
                                                sourceArtworkBoundsInRoot = releaseBoundsRef.currentUnclippedBoundsInRoot()
                                                    ?: anchorBounds,
                                                sourceCornerRadiusDp = AmArtworkRadii.DetailHeroDp,
                                                onPreviewClick = { liveArtworkBounds ->
                                                    val anchor = releaseBoundsRef.toAnchor(
                                                        sourceKey = releaseSourceKey,
                                                        cornerRadiusDp = AmArtworkRadii.DetailHeroDp,
                                                    )?.withFloatingPreviewOpening(
                                                        liveArtworkBoundsInRoot = liveArtworkBounds,
                                                        cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                                    )
                                                    if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                        onOpenAlbumWithAnchor(latestRelease, anchor)
                                                        true
                                                    } else {
                                                        onOpenAlbum(latestRelease)
                                                        false
                                                    }
                                                },
                                            ),
                                            onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                            onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                            onOpenDetail = openLatestReleaseTile,
                                            onToggleFavorite = songActions::toggleStarAlbum,
                                            onAddToPlaylist = playlistActions::addAlbum,
                                            onGoToArtists = onGoToArtists,
                                        )
                                    },
                                )
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AmCoverArtwork(
                                request = SubsonicCoverRequest.from(latestRelease, CoverArtTier.GRID_400),
                                contentDescription = latestRelease.title,
                                shape = AmArtworkRadii.DetailHeroShape,
                                borderColor = artworkBorder,
                                modifier = Modifier
                                    .size(72.dp)
                                    .albumZoomSourceArtwork(
                                        sourceKey = releaseSourceKey,
                                        boundsRef = releaseBoundsRef,
                                    ),
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Text(
                                    text = latestRelease.year?.takeIf { it > 0 }?.let {
                                        stringResource(R.string.bm_artist_latest_release_year, it)
                                    } ?: stringResource(R.string.bm_artist_latest_release),
                                    style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.SemiBold),
                                    color = eyebrowInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = latestRelease.title,
                                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
                                    color = primaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (latestRelease.songCount > 0) {
                                        stringResource(R.string.bm_tracks_count, latestRelease.songCount)
                                    } else {
                                        latestRelease.displayArtist
                                    },
                                    style = AmTheme.typography.caption1,
                                    color = secondaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            LiquidGlassCircleButton(
                                onClick = { onPlayAlbumQuick(latestRelease, AlbumQuickPlayMode.PLAY_NOW) },
                                contentDescription = stringResource(R.string.bm_artist_play_latest_a11y),
                                size = 36.dp,
                                style = LiquidGlassStyle.ON_ARTWORK,
                                tintColor = secondaryCircleFill,
                                backdrop = null,
                            ) {
                                Image(
                                    painter = rememberVectorPainter(AmIcons.Play),
                                    contentDescription = null,
                                    colorFilter = ColorFilter.tint(primaryInk),
                                    modifier = Modifier
                                        .size(14.dp)
                                        .offset(x = 1.dp),
                                )
                            }
                        }
                    }
                }

                if (pluginSongs.isNotEmpty()) {
                    item(key = "artist_songs_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    top = 18.dp,
                                    bottom = 10.dp,
                                ),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = stringResource(R.string.bm_artist_songs_section),
                                style = AmTheme.typography.title2.copy(
                                    fontSize = 21.sp,
                                    lineHeight = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                color = primaryInk,
                            )
                            Text(
                                text = stringResource(R.string.bm_tracks_count_compact, pluginSongs.size),
                                style = AmTheme.typography.caption1.tabularNumbers.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = secondaryInk,
                                modifier = Modifier.testTag("artist_songs_count_label"),
                            )
                        }
                    }

                    itemsIndexed(
                        items = pluginSongs,
                        key = { idx, song -> "artist_song_${idx}_${song.id}" },
                        contentType = { _, _ -> "artist_song_row" },
                    ) { index, song ->
                        val isCurrent = song.id == currentPlayingSongId
                        val coverRequest = remember(song) {
                            SubsonicCoverRequest.from(song, CoverArtTier.THUMBNAIL_240)
                        }
                        val openSongMenu: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
                            contextMenu?.showSongMenu(
                                song = song,
                                anchorYFraction = anchorY,
                                anchorBoundsInRoot = anchorBounds,
                                isDarkSurface = true,
                                ambientPalette = artistArtworkPalette,
                                backdrop = appMenuBackdrop,
                                accentColor = favoriteActiveTint,
                                showQueueActions = true,
                                onPlayNext = songActions::playNext,
                                onPlayLater = songActions::playLater,
                                onToggleStar = songActions::toggleStar,
                                onShare = { ShareMediaHelper.shareSong(context, it) },
                                onAddToPlaylist = { playlistActions.add(listOf(it)) },
                                onGoToAlbum = { srv, albumId ->
                                    if (albumId.isNotBlank()) {
                                        val matched = sortedAlbums.firstOrNull { it.id == albumId }
                                            ?: Album(
                                                id = albumId,
                                                serverId = srv,
                                                title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title,
                                                displayArtist = song.displayArtist,
                                                coverArtId = song.coverArtId,
                                            )
                                        onOpenAlbum(matched)
                                    }
                                },
                                onGoToArtists = onGoToArtists,
                                onShowMediaInfo = songActions::showMediaInfo,
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 54.dp)
                                    .testTag("artist_song_row_${song.id}")
                                    .weiloTrackRowPressFeedback(
                                        shape = AmShapes.ArtworkCard,
                                        tint = primaryInk,
                                        alpha = 0.14f,
                                    )
                                    .amContextMenuAnchorTrigger(
                                        onTap = { onPlayArtistSongs?.invoke(pluginSongs, index) },
                                        onOpenMenu = openSongMenu,
                                    )
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                AmCoverArtwork(
                                    request = coverRequest,
                                    contentDescription = song.title,
                                    shape = AmShapes.ArtworkThumb,
                                    borderColor = artworkBorder,
                                    deferColdLoad = isNavTransitioning,
                                    modifier = Modifier.size(44.dp),
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = song.title,
                                        style = AmTheme.typography.body.copy(
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = primaryInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val songSubtitle = remember(song.albumTitle, song.displayArtist) {
                                        song.albumTitle?.trim()?.takeIf { it.isNotEmpty() } ?: song.displayArtist
                                    }
                                    if (songSubtitle.isNotEmpty()) {
                                        Text(
                                            text = songSubtitle,
                                            style = AmTheme.typography.caption1,
                                            color = secondaryInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (isCurrent) {
                                    AmNowPlayingEqualizerBars(
                                        isPlaying = isPlaying,
                                        barColor = primaryInk,
                                    )
                                }
                                AmTrackMoreButton(
                                    tint = secondaryInk,
                                    onOpenMenu = openSongMenu,
                                    testTag = "artist_song_more_${song.id}",
                                )
                            }
                            if (index < pluginSongs.lastIndex) {
                                AmHairlineDivider(
                                    startIndent = 54.dp,
                                    color = artworkBorder,
                                )
                            }
                        }
                    }

                    if (isLoadingMoreSongs || (hasMoreSongs && onLoadMoreSongs != null)) {
                        item(key = "artist_songs_pagination_footer") {
                            val songFooterButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
                                container = secondaryCircleFill,
                                content = primaryInk,
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                        vertical = 10.dp,
                                    )
                                    .testTag("artist_songs_pagination_footer"),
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
                                            text = stringResource(R.string.playlist_songs_loading_more),
                                            style = AmTheme.typography.caption1,
                                            color = secondaryInk,
                                        )
                                    }
                                } else if (hasMoreSongs && onLoadMoreSongs != null) {
                                    if (!loadMoreSongsError.isNullOrBlank()) {
                                        Text(
                                            text = loadMoreSongsError,
                                            style = AmTheme.typography.caption1.copy(
                                                textAlign = TextAlign.Center,
                                            ),
                                            color = secondaryInk,
                                        )
                                    }
                                    WeiloMochiButton(
                                        onClick = onLoadMoreSongs,
                                        style = MochiButtonStyle.Tonal,
                                        colors = songFooterButtonColors,
                                        yieldToScroll = true,
                                        minHeight = 40.dp,
                                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("artist_load_more_songs_btn"),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                if (!loadMoreSongsError.isNullOrBlank()) {
                                                    R.string.playlist_songs_retry_load_more
                                                } else {
                                                    R.string.playlist_songs_load_more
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
                }

                if (sortedAlbums.isNotEmpty() || pluginSongs.isEmpty() || isLoading || hasMoreAlbums) {
                item(key = "artist_albums_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                top = 18.dp,
                                bottom = 14.dp,
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = stringResource(R.string.bm_artist_albums_section),
                            style = AmTheme.typography.title2.copy(
                                fontSize = 21.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = primaryInk,
                        )
                        if (sortedAlbums.isNotEmpty()) {
                            val countText = if (hasMoreAlbums) {
                                stringResource(R.string.artist_albums_loaded_count, sortedAlbums.size)
                            } else {
                                stringResource(R.string.artist_albums_total_count, sortedAlbums.size)
                            }
                            Text(
                                text = countText,
                                style = AmTheme.typography.caption1.copy(fontWeight = FontWeight.Medium),
                                color = secondaryInk,
                                modifier = Modifier.testTag("artist_albums_count_label"),
                            )
                        }
                    }
                }

                if (isLoading && sortedAlbums.isEmpty()) {
                    item(key = "artist_loading") {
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
                } else if (!errorMessage.isNullOrBlank() && sortedAlbums.isEmpty()) {
                    item(key = "artist_albums_error") {
                        val actionColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
                            container = secondaryCircleFill,
                            content = primaryInk,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING, vertical = 28.dp)
                                .testTag("artist_detail_error_state"),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.artist_detail_load_failed),
                                style = AmTheme.typography.headline.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                ),
                                color = primaryInk,
                            )
                            Text(
                                text = errorMessage,
                                style = AmTheme.typography.subhead.copy(textAlign = TextAlign.Center),
                                color = secondaryInk,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (errorRemediation != null && onOpenPluginAuth != null) {
                                    val remediationLabel = when (errorRemediation) {
                                        PluginErrorRemediation.SIGN_IN ->
                                            stringResource(R.string.plugin_error_action_sign_in)
                                        PluginErrorRemediation.CONFIGURE_VARS ->
                                            stringResource(R.string.plugin_error_action_configure)
                                    }
                                    WeiloMochiButton(
                                        onClick = { onOpenPluginAuth(errorRemediation.toInitialAuthTab()) },
                                        style = MochiButtonStyle.Filled,
                                        minHeight = 38.dp,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("artist_detail_remediate_btn"),
                                    ) {
                                        Text(
                                            text = remediationLabel,
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = Color.White,
                                        )
                                    }
                                }
                                if (onRetry != null) {
                                    WeiloMochiButton(
                                        onClick = onRetry,
                                        style = MochiButtonStyle.Tonal,
                                        colors = actionColors,
                                        minHeight = 38.dp,
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                        modifier = Modifier.testTag("artist_detail_retry_btn"),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.bm_retry),
                                            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                            color = primaryInk,
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (sortedAlbums.isEmpty()) {
                    item(key = "artist_albums_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.bm_artist_no_albums),
                                style = AmTheme.typography.subhead,
                                color = secondaryInk,
                            )
                        }
                    }
                } else {
                    val rows = sortedAlbums.chunked(2)
                    items(
                        count = rows.size,
                        key = { r ->
                            "ar_al_row_${selectedSortOrder.name}_${rows[r].joinToString("_") { it.id }}"
                        },
                    ) { rowIndex ->
                        val pair = rows[rowIndex]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING)
                                .padding(bottom = ARTIST_ALBUM_GRID_ROW_GAP),
                            horizontalArrangement = Arrangement.spacedBy(ARTIST_ALBUM_GRID_COLUMN_GAP),
                        ) {
                            pair.forEach { album ->
                                key(album.id) {
                                    val sourceKey = "artist_${artistKey ?: album.serverId.value}_album_${album.id}"
                                    val boundsRef = remember(sourceKey) { AlbumTileBoundsRef() }
                                    val openAlbumTile: (Album) -> Unit = { target ->
                                        val anchor = boundsRef.toAnchor(
                                            sourceKey = sourceKey,
                                            cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                        )
                                        if (onOpenAlbumWithAnchor != null && anchor != null) {
                                            onOpenAlbumWithAnchor(target, anchor)
                                        } else {
                                            onOpenAlbum(target)
                                        }
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .amContextMenuAnchorTrigger(
                                                onTap = { openAlbumTile(album) },
                                                onOpenMenu = { anchorY, anchorBounds ->
                                                    val cardSubtitle = formatArtistAlbumCardDisplaySubtitle(
                                                        album = album,
                                                        sortOrder = selectedSortOrder,
                                                    )?.let { "${album.displayArtist} · $it" } ?: album.displayArtist
                                                    contextMenu?.showAlbumMenu(
                                                        album = album,
                                                        anchorYFraction = anchorY,
                                                        anchorBoundsInRoot = anchorBounds,
                                                        isDarkSurface = true,
                                                        ambientPalette = artistArtworkPalette,
                                                        backdrop = appMenuBackdrop,
                                                        previewCard = AmContextMenuAlbumPreview(
                                                            title = album.title,
                                                            subtitle = cardSubtitle,
                                                            coverRequest = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                                            sourceArtworkBoundsInRoot = boundsRef.currentUnclippedBoundsInRoot()
                                                                ?: Rect(
                                                                    anchorBounds.left,
                                                                    anchorBounds.top,
                                                                    anchorBounds.right,
                                                                    anchorBounds.top + anchorBounds.width,
                                                                ),
                                                            sourceCornerRadiusDp = AmArtworkRadii.GridCardDp,
                                                            onPreviewClick = { liveArtworkBounds ->
                                                                val anchor = boundsRef.toAnchor(
                                                                    sourceKey = sourceKey,
                                                                    cornerRadiusDp = AmArtworkRadii.GridCardDp,
                                                                )?.withFloatingPreviewOpening(
                                                                    liveArtworkBoundsInRoot = liveArtworkBounds,
                                                                    cornerRadiusDp = AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP,
                                                                )
                                                                if (onOpenAlbumWithAnchor != null && anchor != null) {
                                                                    onOpenAlbumWithAnchor(album, anchor)
                                                                    true
                                                                } else {
                                                                    onOpenAlbum(album)
                                                                    false
                                                                }
                                                            },
                                                        ),
                                                        onPlayNext = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NEXT) },
                                                        onPlayLater = { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_LATER) },
                                                        onOpenDetail = openAlbumTile,
                                                        onToggleFavorite = songActions::toggleStarAlbum,
                                                        onAddToPlaylist = playlistActions::addAlbum,
                                                        onGoToArtists = onGoToArtists,
                                                    )
                                                },
                                            ),
                                    ) {
                                        AmCoverArtwork(
                                            request = SubsonicCoverRequest.from(album, CoverArtTier.GRID_400),
                                            contentDescription = album.title,
                                            shape = AmArtworkRadii.GridCardShape,
                                            borderColor = artworkBorder,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .albumZoomSourceArtwork(
                                                    sourceKey = sourceKey,
                                                    boundsRef = boundsRef,
                                                )
                                                .weiloCardPressFeedback(shape = AmArtworkRadii.GridCardShape),
                                        )
                                        Spacer(modifier = Modifier.height(7.dp))
                                        Text(
                                            text = album.title,
                                            style = AmTheme.typography.subhead.copy(
                                                fontSize = 14.5.sp,
                                                lineHeight = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = primaryInk,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val subtitle = formatArtistAlbumCardDisplaySubtitle(album, selectedSortOrder)
                                        if (subtitle != null) {
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = subtitle,
                                                style = AmTheme.typography.caption1.copy(
                                                    fontSize = 13.sp,
                                                    lineHeight = 16.sp,
                                                ),
                                                color = secondaryInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }

                    if (isLoadingMoreAlbums || (hasMoreAlbums && onLoadMoreAlbums != null) || sortedAlbums.size > 20) {
                        item(key = "artist_albums_pagination_footer") {
                            val footerButtonColors = weiloMochiButtonColors(style = MochiButtonStyle.Tonal).copy(
                                container = secondaryCircleFill,
                                content = primaryInk,
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                        vertical = 10.dp,
                                    )
                                    .testTag("artist_albums_pagination_footer"),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                when {
                                    isLoadingMoreAlbums -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            WeiloMochiActivityIndicator(size = 16.dp, color = primaryInk)
                                            Text(
                                                text = stringResource(R.string.artist_albums_loading_more),
                                                style = AmTheme.typography.caption1,
                                                color = secondaryInk,
                                            )
                                        }
                                    }

                                    hasMoreAlbums && onLoadMoreAlbums != null -> {
                                        if (!loadMoreAlbumsError.isNullOrBlank()) {
                                            Text(
                                                text = loadMoreAlbumsError,
                                                style = AmTheme.typography.caption1.copy(
                                                    textAlign = TextAlign.Center,
                                                ),
                                                color = secondaryInk,
                                            )
                                        }
                                        WeiloMochiButton(
                                            onClick = onLoadMoreAlbums,
                                            style = MochiButtonStyle.Tonal,
                                            colors = footerButtonColors,
                                            yieldToScroll = true,
                                            minHeight = 40.dp,
                                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                                            modifier = Modifier.testTag("artist_load_more_albums_btn"),
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (!loadMoreAlbumsError.isNullOrBlank()) {
                                                        R.string.artist_albums_retry_load_more
                                                    } else {
                                                        R.string.artist_albums_load_more
                                                    },
                                                ),
                                                style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                                                color = primaryInk,
                                            )
                                        }
                                    }

                                    !hasMoreAlbums && sortedAlbums.size > 20 -> {
                                        Text(
                                            text = stringResource(R.string.artist_albums_all_loaded, sortedAlbums.size),
                                            style = AmTheme.typography.caption1,
                                            color = secondaryInk,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
            }
        }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .albumZoomSourceTopChrome(artistTopChromeKey),
        ) {
            // Edge-free progressive scrim in the extracted artist color when scrolled past hero
            AmTopProgressiveScrim(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(statusBarTopDp + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + 18.dp),
                baseColor = artistBackdrop.backgroundColor,
                alphaProvider = { topFeatherAlphaState.value },
                backdrop = activeGlassBackdrop,
                enableProgressiveBlur = !isNavTransitioning || !isOverHero,
            )

            // Layer C: Floating adaptive Liquid Glass top controls (44dp `<` circle + 104×44dp `[ ☆ | ••• ]` pill)
            DetailCornerTopBar(
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
            DetailCornerBackButton(
                onClick = onBack,
                spec = cornerGlassSpec,
                iconTint = topBarIconColor,
                backdrop = activeGlassBackdrop,
                glassTier = glassTier,
                canSampleBackdrop = { true },
                testTag = "artist_detail_back",
                modifier = Modifier.align(Alignment.CenterStart),
            )

            Text(
                text = artist?.name ?: "",
                style = AmTheme.typography.navInlineTitle.copy(
                    textAlign = TextAlign.Center,
                ),
                color = primaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                minFontScale = 0.85f,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(0.44f)
                    .graphicsLayer { alpha = pinnedTitleAlphaState.value },
            )

            // Right merged Liquid Glass pill: `[ ☆ | ••• ]`
            val isStarred = artist?.isStarred == true
            val starIcon = WeiloMochiIcons.star(selected = isStarred)
            val customPhotoIcon = WeiloMochiIcons.image(selected = false)
            val resetPhotoIcon = WeiloMochiIcons.refresh()
            val checkmarkIcon = WeiloMochiIcons.checkmark()

            val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                val menuActions = buildArtistMoreMenuActions(
                    hasAlbums = sortedAlbums.isNotEmpty(),
                    canToggleFavorite = artist != null && onToggleFavoriteArtist != null,
                    isStarred = isStarred,
                    selectedSortOrder = selectedSortOrder,
                    activeTint = favoriteActiveTint,
                    canCustomizePhoto = artist != null && customArtworkController != null,
                    hasCustomPhoto = customArtistImagePath != null,
                    customPhotoLabel = customArtistPhotoLabel,
                    resetPhotoLabel = resetArtistPhotoLabel,
                    starIcon = starIcon,
                    customPhotoIcon = customPhotoIcon,
                    resetPhotoIcon = resetPhotoIcon,
                    selectedSortIcon = checkmarkIcon,
                )
                contextMenu?.show(
                    header = null,
                    actions = menuActions,
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = bounds,
                    anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                    isDarkSurface = true,
                    ambientPalette = artistArtworkPalette,
                    backdrop = appMenuBackdrop,
                    onAction = { action ->
                        when (action.id) {
                            ARTIST_MENU_ACTION_PLAY ->
                                sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, AlbumQuickPlayMode.PLAY_NOW) }
                            ARTIST_MENU_ACTION_SHUFFLE ->
                                sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, AlbumQuickPlayMode.SHUFFLE) }
                            ARTIST_MENU_ACTION_FAVORITE ->
                                artist?.let { onToggleFavoriteArtist?.invoke(it) }
                            ARTIST_MENU_ACTION_CUSTOM_PHOTO ->
                                launchArtistPhotoPicker()
                            ARTIST_MENU_ACTION_RESET_PHOTO ->
                                artist?.let { customArtworkController?.resetArtistImage(it.serverId, it.id) }
                            else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                                ?.let(updateSortOrder)
                        }
                    },
                )
            }

            DetailCornerActionCapsule(
                spec = cornerGlassSpec,
                backdrop = activeGlassBackdrop,
                glassTier = glassTier,
                canSampleBackdrop = { true },
                primaryActionContentDescription = stringResource(
                    if (isStarred) R.string.bm_artist_unfavorite else R.string.bm_artist_favorite,
                ),
                primaryActionTestTag = "artist_detail_favorite",
                primaryActionEnabled = artist != null && onToggleFavoriteArtist != null,
                onPrimaryActionClick = { artist?.let { onToggleFavoriteArtist?.invoke(it) } },
                moreAnchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                moreTestTag = "artist_detail_more",
                moreIconTint = topBarIconColor,
                onOpenMoreMenu = openArtistMoreMenu,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Image(
                    painter = rememberVectorPainter(starIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(
                        if (isStarred) favoriteActiveTint else topBarIconColor,
                    ),
                    modifier = Modifier
                        .offset(x = (-1).dp)
                        .size(22.dp)
                        .mochiBounce(trigger = isStarred),
                )
            }
        }
        }
    }
    }
}

@Composable
private fun ArtistHeroPlayButton(
    enabled: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val buttonState = rememberLiquidButtonState()
    val pressScale by animateFloatAsState(
        targetValue = if (buttonState.isPressed) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "artist_hero_play_scale",
    )

    Box(
        modifier = modifier
            .size(ARTIST_HERO_PLAY_BUTTON_SIZE)
            .testTag("artist_hero_play_button")
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
                alpha = if (enabled) 1f else 0.45f
            }
            .clip(CircleShape)
            .background(accentColor, CircleShape)
            .liquidButtonGesture(
                state = buttonState,
                enabled = enabled,
                allowVerticalScrollYield = true,
                role = Role.Button,
                contentDescription = stringResource(R.string.bm_play),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(AmIcons.Play),
            contentDescription = null,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier
                .size(16.dp)
                .offset(x = 1.5.dp),
        )
    }
}

private const val ARTIST_DETAIL_MORE_ANCHOR_ID = "artist_detail_more_menu"
private const val ARTIST_MENU_ACTION_PLAY = "artist_action_play"
private const val ARTIST_MENU_ACTION_SHUFFLE = "artist_action_shuffle"
private const val ARTIST_MENU_ACTION_FAVORITE = "artist_action_favorite"
internal const val ARTIST_MENU_ACTION_CUSTOM_PHOTO = "artist_action_custom_photo"
internal const val ARTIST_MENU_ACTION_RESET_PHOTO = "artist_action_reset_photo"
private const val ARTIST_ALBUM_SORT_ACTION_PREFIX = "artist_album_sort_"

internal fun buildArtistMoreMenuActions(
    hasAlbums: Boolean,
    canToggleFavorite: Boolean,
    isStarred: Boolean,
    selectedSortOrder: ArtistAlbumSortOrder,
    activeTint: Color,
    canCustomizePhoto: Boolean = false,
    hasCustomPhoto: Boolean = false,
    customPhotoLabel: String = "",
    resetPhotoLabel: String = "",
    starIcon: ImageVector = if (isStarred) AmIcons.StarFilled else AmIcons.StarOutline,
    customPhotoIcon: ImageVector? = null,
    resetPhotoIcon: ImageVector? = null,
    selectedSortIcon: ImageVector = MenuAlignmentIcons.FallbackCheckmark,
    unselectedSortIcon: ImageVector = MenuAlignmentIcons.EmptySlot,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> = buildList {
    if (hasAlbums) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_PLAY,
                label = context?.getString(R.string.bm_play) ?: "Play",
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_SHUFFLE,
                label = context?.getString(R.string.bm_shuffle) ?: "Shuffle",
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
    }
    if (canToggleFavorite) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_FAVORITE,
                label = if (isStarred) {
                    context?.getString(R.string.bm_unfavorite) ?: "Remove from Favorites"
                } else {
                    context?.getString(R.string.bm_artist_favorite) ?: "Favorite Artist"
                },
                icon = starIcon,
                groupId = 0,
                isActive = isStarred,
                activeTint = activeTint,
            ),
        )
    }
    val hasPhotoGroup = (canCustomizePhoto && customPhotoLabel.isNotBlank()) ||
        (hasCustomPhoto && resetPhotoLabel.isNotBlank())
    if (canCustomizePhoto && customPhotoLabel.isNotBlank()) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_CUSTOM_PHOTO,
                label = customPhotoLabel,
                icon = customPhotoIcon,
                groupId = 1,
                testTag = "artist_menu_custom_photo",
            ),
        )
    }
    if (hasCustomPhoto && resetPhotoLabel.isNotBlank()) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_RESET_PHOTO,
                label = resetPhotoLabel,
                icon = resetPhotoIcon,
                isDestructive = true,
                groupId = 1,
                testTag = "artist_menu_reset_photo",
            ),
        )
    }
    val sortGroupOffset = if (hasPhotoGroup) 2 else 1
    val sortActions = buildArtistAlbumSortMenuActions(
        selected = selectedSortOrder,
        activeTint = activeTint,
        selectedIcon = selectedSortIcon,
        unselectedIcon = unselectedSortIcon,
        context = context,
    )
    sortActions.forEach { sortAction ->
        add(sortAction.copy(groupId = sortAction.groupId + sortGroupOffset))
    }
}.toImmutableList()

internal fun artistAlbumSortMenuActionId(order: ArtistAlbumSortOrder): String =
    "$ARTIST_ALBUM_SORT_ACTION_PREFIX${order.name.lowercase()}"

internal fun resolveArtistAlbumSortOrderFromMenuAction(actionId: String): ArtistAlbumSortOrder? =
    ArtistAlbumSortOrder.entries.firstOrNull { artistAlbumSortMenuActionId(it) == actionId }

internal fun buildArtistAlbumSortMenuActions(
    selected: ArtistAlbumSortOrder,
    activeTint: Color,
    selectedIcon: ImageVector = MenuAlignmentIcons.FallbackCheckmark,
    unselectedIcon: ImageVector = MenuAlignmentIcons.EmptySlot,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): ImmutableList<AmContextMenuAction> = ArtistAlbumSortOrder.entries.map { order ->
    val isSelected = order == selected
    AmContextMenuAction(
        id = artistAlbumSortMenuActionId(order),
        label = context?.getString(order.labelRes()) ?: order.label,
        icon = if (isSelected) selectedIcon else unselectedIcon,
        groupId = order.menuGroupId,
        isActive = isSelected,
        activeTint = activeTint,
    )
}.toImmutableList()

internal fun formatArtistAlbumCardSubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 ->
                context?.getString(R.string.bm_artist_album_year_tracks, validYear, album.songCount)
                    ?: "$validYear · ${album.songCount} tracks"
            album.songCount > 0 ->
                context?.getString(R.string.bm_tracks_count, album.songCount)
                    ?: "${album.songCount} Tracks"
            else -> validYear?.toString()
        }
        else -> validYear?.toString()
    }
}

internal fun formatArtistAlbumCardDisplaySubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
    context: android.content.Context? = AppContextMenuLocaleBridge.currentContext,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 ->
                context?.getString(R.string.bm_artist_album_display_year_tracks, validYear, album.songCount)
                    ?: "$validYear · ${album.songCount} tracks"
            album.songCount > 0 ->
                context?.getString(R.string.bm_tracks_count, album.songCount)
                    ?: "${album.songCount} Tracks"
            else -> validYear?.let { context?.getString(R.string.bm_year_label, it) ?: it.toString() }
        }
        else -> validYear?.let { context?.getString(R.string.bm_year_label, it) ?: it.toString() }
    }
}
