package com.amplayer.navidrome.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.graphics.lerp as lerpColor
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.designsystem.components.AmHairlineDivider
import com.amplayer.navidrome.core.designsystem.components.AmImmersiveColorBackdrop
import com.amplayer.navidrome.core.designsystem.components.AmNowPlayingEqualizerBars
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.motion.amElasticPullStretch
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuTriggerBloomState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.ui.common.ShareMediaHelper
import com.amplayer.navidrome.ui.navigation.AlbumZoomController
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.LocalIsNavTransitioning
import com.amplayer.navidrome.ui.navigation.albumCoverSwipeDismiss
import com.amplayer.navidrome.ui.player.NowPlayingIcons
import com.amplayer.navidrome.ui.player.PlayerSourceProbeViewModel
import com.amplayer.navidrome.ui.player.buildDolbyAtmosBadgeLabel
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.kyant.capsule.ContinuousCapsule
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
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
    currentPlayingSongId: String?,
    isPlaying: Boolean,
    onBack: () -> Unit,
    onPlayAlbum: (Album, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    onPlayNext: (Song) -> Unit,
    onPlayLater: (Song) -> Unit,
    onToggleStar: (Song) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onShowMediaInfo: (Song) -> Unit,
    offlineMode: Boolean = false,
    downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    onDownloadAlbum: ((Album, List<Song>) -> Unit)? = null,
    onDownloadSong: ((Song) -> Unit)? = null,
    onToggleFavoriteAlbum: ((Album) -> Unit)? = null,
    onPlayAlbumNext: ((List<Song>) -> Unit)? = null,
    onPlayAlbumLater: ((List<Song>) -> Unit)? = null,
    onOpenLyricsShare: ((Song) -> Unit)? = null,
    handleSystemBack: Boolean = true,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    albumDescription: String? = null,
    isZoomTransitioning: Boolean = false,
    hideHeroArtworkProvider: (() -> Boolean)? = null,
    topChromeAlphaProvider: (() -> Float)? = null,
    onHeroArtworkLocalBoundsChanged: ((Rect) -> Unit)? = null,
    zoomController: AlbumZoomController? = null,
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
    val contextMenu = LocalAmContextMenuState.current
    val playlistActions = LocalPlaylistActions.current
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
    // stay continuously transparent with zero white/opaque fallback flash.
    val activeGlassBackdrop = rememberLiquidBackdrop()

    val album = albumDetail?.album ?: albumSummary
    val songs = albumDetail?.songs.orEmpty()
    val sourceProbe: PlayerSourceProbeViewModel = viewModel()
    val probeCandidate = remember(songs) {
        AlbumMetadataFormatter.selectSongForQualityProbe(songs)
    }
    val cachedProbedTracks = remember(
        probeCandidate?.serverId,
        probeCandidate?.id,
        probeCandidate?.path,
        probeCandidate?.sizeBytes,
        offlineMode,
    ) {
        probeCandidate?.let { sourceProbe.cachedTracks(it, offlineMode) }.orEmpty()
    }
    val probedTracks by key(
        probeCandidate?.serverId,
        probeCandidate?.id,
        probeCandidate?.path,
        probeCandidate?.sizeBytes,
        offlineMode,
    ) {
        produceState(
            initialValue = cachedProbedTracks,
            key1 = isZoomTransitioning,
        ) {
            if (probeCandidate != null && !isZoomTransitioning) {
                value = sourceProbe.tracksIfRequested(
                    song = probeCandidate,
                    offlineMode = offlineMode,
                    shouldProbe = true,
                )
            }
        }
    }
    val albumQualityBadge = remember(songs, probeCandidate?.id, probedTracks) {
        val selectedTrack = AlbumMetadataFormatter.selectPrimaryProbedTrack(probedTracks)
        val probedBySongId = if (probeCandidate != null && selectedTrack != null) {
            mapOf(probeCandidate.id to selectedTrack)
        } else {
            emptyMap()
        }
        AlbumMetadataFormatter.resolveAlbumQualityBadge(songs, probedBySongId)
    }
    val ambient = rememberAmbientArtwork(
        serverId = album?.serverId,
        coverArtId = album?.coverArtId,
        isOledMode = colors.isOled,
        isDarkTheme = isDarkTheme,
        prewarmFluidTexture = false,
    )
    val heroCoverRequest = remember(album?.serverId, album?.coverArtId) {
        if (album?.coverArtId != null) {
            SubsonicCoverRequest(
                serverId = album.serverId,
                coverArtId = album.coverArtId!!,
                tier = CoverArtTier.DETAIL_640,
            )
        } else {
            null
        }
    }
    // 0ms frame-0 hero placeholder: reuse whichever lower-tier cover (GRID_400 from cards or
    // THUMBNAIL_240 from rows/MiniPlayer) is already warm in Coil's memory cache so navigating
    // into Album Detail never flashes an empty square while DETAIL_640 decodes.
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
    val albumBackdrop = remember(ambient.palette) {
        ambient.palette.albumBackdrop ?: AlbumBackdropPalette.fromFallbackColor(
            coverArtId = ambient.palette.coverArtId,
            color = ambient.palette.fluidAnchors.firstOrNull()
                ?: AlbumBackdropPalette.Default.backgroundColor,
            accentColorLight = ambient.palette.detailAccentColorLight,
            accentColorDark = ambient.palette.detailAccentColorDark,
        )
    }
    val isLightBackdrop = albumBackdrop.isLightBackdrop
    val backdropColor = albumBackdrop.backgroundColor

    // Synchronize system status bar icon contrast with the album's true cover-driven backdrop
    // (dark icons on white/matcha-green covers, light icons on dark covers) regardless of app theme.
    val polarityRegistry = LocalAlbumBackdropPolarityRegistry.current
    val polarityToken = remember { Any() }
    SideEffect {
        polarityRegistry?.update(polarityToken, isLightBackdrop)
    }
    DisposableEffect(polarityRegistry, polarityToken) {
        onDispose {
            polarityRegistry?.clear(polarityToken)
        }
    }

    val glassPalette = remember(albumBackdrop) { albumBackdrop.toLiquidGlassPalette() }
    val topPillGlassTokens = remember(glassPalette, isLightBackdrop) {
        DynamicGlassTint.resolve(
            role = if (isLightBackdrop) GlassSurfaceRole.CLEAR_CONTROL else GlassSurfaceRole.ON_ARTWORK_BUTTON,
            palette = glassPalette,
            isDarkSurface = !isLightBackdrop,
        )
    }
    val lightTopGlassBaseColor = remember(backdropColor, albumBackdrop.tone) {
        val blendFraction = if (albumBackdrop.tone >= 92f) 0.06f else 0.34f
        lerpColor(Color.White, backdropColor, blendFraction)
    }
    val lightTopGlassFill = remember(lightTopGlassBaseColor) {
        lightTopGlassBaseColor.copy(alpha = 0.66f)
    }

    val discGroups = remember(songs) {
        songs.groupBy { it.discNumber }.toSortedMap().entries.toList()
    }
    val hasMultipleDiscs = discGroups.size > 1

    // Cover-luminance-driven foreground hierarchy: deep black ink over light covers (white / pastel
    // matcha green), crisp white ink over dark covers — invariant across Light / Dark / OLED themes.
    val primaryInk = if (isLightBackdrop) Color(0xFF0A0A0C) else Color.White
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
    val pinnedTitleAlpha by animateFloatAsState(
        targetValue = if (collapseState.isPinned) 1f else 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = 580f),
        label = "album_pinned_title_alpha",
    )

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
                .testTag("album_detail_screen")
                .nestedScroll(collapseState.overscrollConnection),
        ) {
            val heroCoverSize = (maxWidth * ALBUM_HERO_COVER_WIDTH_FRACTION).coerceIn(240.dp, 304.dp)
            val viewportWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
            val viewportHeightPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }

            // Layer A: Pure-solid theme-invariant album backdrop captured once by activeGlassBackdrop.
            // Gate offscreen recording during high-speed zoom/nav flight for 120Hz thermal efficiency.
            val backdropRecordingEnabled = !isZoomTransitioning && !isNavTransitioning
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .liquidGlassSource(activeGlassBackdrop, enabled = backdropRecordingEnabled),
            ) {
                AmImmersiveColorBackdrop(
                    palette = ambient.palette,
                    albumBackdrop = albumBackdrop,
                    isDarkTheme = isDarkTheme,
                    isOledMode = colors.isOled,
                    modifier = Modifier.fillMaxSize(),
                ) {}
            }

            // Layer B: Scrolling Hero + Action Bar + Track List
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (zoomController == null) {
                            Modifier.amElasticPullStretch(collapseState.pullOverscrollPx)
                        } else {
                            Modifier
                        },
                    )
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
                            // Centered 67.7%-width G2 Squircle Cover with 0ms warmed memory-cache placeholder.
                            // Supports 2D cover-area swipe/fling-to-dismiss when opened via Album Zoom.
                            val heroBorderColor = if (isLightBackdrop) {
                                Color.Black.copy(alpha = 0.05f)
                            } else {
                                Color.White.copy(alpha = 0.10f)
                            }
                            val heroShadowAlpha = if (isLightBackdrop) 0.16f else 0.28f
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .albumCoverSwipeDismiss(
                                        controller = zoomController,
                                        isAtListTop = {
                                            listState.firstVisibleItemIndex == 0 &&
                                                listState.firstVisibleItemScrollOffset <= 4
                                        },
                                        viewportWidthPx = { viewportWidthPx },
                                        viewportHeightPx = { viewportHeightPx },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(heroCoverSize)
                                        .testTag("album_detail_hero_artwork")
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
                                        .shadow(
                                            elevation = 16.dp,
                                            shape = AmShapes.ArtworkHero,
                                            ambientColor = Color.Black.copy(alpha = heroShadowAlpha),
                                            spotColor = Color.Black.copy(alpha = heroShadowAlpha),
                                        )
                                        .clip(AmShapes.ArtworkHero)
                                        .background(colors.artworkPlaceholder, AmShapes.ArtworkHero)
                                        .drawWithContent {
                                            drawContent()
                                            val outline = AmShapes.ArtworkHero.createOutline(size, layoutDirection, this)
                                            drawOutline(
                                                outline = outline,
                                                color = heroBorderColor,
                                                style = Stroke(width = 0.5.dp.toPx()),
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(text = "♫", fontSize = 52.sp, color = secondaryInk)
                                    if (heroImageRequest != null) {
                                        AsyncImage(
                                            model = heroImageRequest,
                                            contentDescription = album.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(22.dp))

                            Text(
                                text = album.title,
                                style = AmTheme.typography.title2.copy(
                                    fontSize = 23.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.3).sp,
                                ),
                                color = primaryInk,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            Spacer(modifier = Modifier.height(3.dp))

                            Text(
                                text = album.displayArtist,
                                style = AmTheme.typography.title3.copy(
                                    fontSize = 20.sp,
                                    lineHeight = 25.sp,
                                    fontWeight = FontWeight.Medium,
                                    letterSpacing = (-0.2).sp,
                                ),
                                color = artistInk,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .testTag("album_detail_artist")
                                    .clip(AmShapes.SearchField)
                                    .clickable(enabled = album.effectiveArtists.isNotEmpty()) {
                                        onGoToArtists(album.serverId, album.effectiveArtists)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                            )

                            val fallbackSongGenres = remember(songs) {
                                songs.flatMap { it.genres }
                            }
                            val metaPrefix = remember(album.genres, album.year, fallbackSongGenres) {
                                AlbumMetadataFormatter.formatMetadataPrefix(
                                    albumGenres = album.genres,
                                    year = album.year,
                                    fallbackSongGenres = fallbackSongGenres,
                                )
                            }
                            val isDolbyAtmosQuality = albumQualityBadge is AudioQualityBadge.DolbyAtmos
                            val isLosslessQuality = albumQualityBadge?.isLossless == true
                            val qualityLabel = AlbumMetadataFormatter.resolveQualityLabel(albumQualityBadge)
                            val dolbyAtmosLabel = remember { buildDolbyAtmosBadgeLabel() }
                            if (metaPrefix.isNotEmpty() || qualityLabel != null) {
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
                                    if (metaPrefix.isNotEmpty()) {
                                        Text(
                                            text = if (qualityLabel != null) {
                                                "$metaPrefix${AlbumMetadataFormatter.METADATA_DOT_SEPARATOR}"
                                            } else {
                                                metaPrefix
                                            },
                                            style = metaStyle,
                                            color = metaInk,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                    }
                                    if (qualityLabel != null) {
                                        when {
                                            isDolbyAtmosQuality -> {
                                                // Borderless Apple Music-style Dolby Atmos mark.
                                                Image(
                                                    painter = rememberVectorPainter(NowPlayingIcons.DolbyDoubleD),
                                                    contentDescription = null,
                                                    colorFilter = ColorFilter.tint(metaInk),
                                                    modifier = Modifier.size(width = 14.dp, height = 10.dp),
                                                )
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text(
                                                    text = dolbyAtmosLabel,
                                                    style = metaStyle,
                                                    color = metaInk,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                            isLosslessQuality -> {
                                                Image(
                                                    painter = rememberVectorPainter(NowPlayingIcons.Lossless),
                                                    contentDescription = null,
                                                    colorFilter = ColorFilter.tint(metaInk),
                                                    modifier = Modifier.size(width = 17.dp, height = 10.dp),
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

                            // Action Bar: centered [48dp ⇄] [160×48dp ▶ 播放] [48dp +/✓]
                            val playEnabled = songs.isNotEmpty()
                            val actionHighlightColor = if (isLightBackdrop) Color.Black else Color.White
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(ALBUM_ACTION_BUTTON_HEIGHT)
                                        .testTag("album_shuffle_button")
                                        .liquidInteractiveGlass(
                                            onClick = { onPlayAlbum(album, songs, 0, true) },
                                            shape = CircleShape,
                                            enabled = playEnabled,
                                            allowVerticalScrollYield = true,
                                            highlightColor = actionHighlightColor,
                                            isLightSurface = isLightBackdrop,
                                            contentDescription = "随机播放",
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
                                        painter = rememberVectorPainter(AlbumDetailIcons.Shuffle),
                                        contentDescription = null,
                                        colorFilter = ColorFilter.tint(
                                            if (playEnabled) primaryInk else primaryInk.copy(alpha = 0.45f),
                                        ),
                                        modifier = Modifier.size(24.dp),
                                    )
                                }

                                // Primary Play Pill: solid black pill with white ink on light covers
                                // (matching white & matcha-green references); solid white knockout pill
                                // on dark covers so the deep solid album color shines cleanly through.
                                Box(
                                    modifier = Modifier
                                        .width(ALBUM_PLAY_BUTTON_WIDTH)
                                        .height(ALBUM_ACTION_BUTTON_HEIGHT)
                                        .testTag("album_play_button")
                                        .liquidInteractiveGlass(
                                            onClick = { onPlayAlbum(album, songs, 0, false) },
                                            shape = ContinuousCapsule,
                                            enabled = playEnabled,
                                            allowVerticalScrollYield = true,
                                            highlightColor = Color.White,
                                            isLightSurface = !isLightBackdrop,
                                            contentDescription = "播放",
                                        ),
                                ) {
                                    if (isLightBackdrop) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(ContinuousCapsule)
                                                .background(
                                                    color = if (playEnabled) {
                                                        Color(0xFF0A0A0C)
                                                    } else {
                                                        Color(0xFF0A0A0C).copy(alpha = 0.55f)
                                                    },
                                                    shape = ContinuousCapsule,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center,
                                            ) {
                                                Image(
                                                    painter = rememberVectorPainter(AlbumDetailIcons.Play),
                                                    contentDescription = null,
                                                    colorFilter = ColorFilter.tint(Color.White),
                                                    modifier = Modifier.size(19.dp),
                                                )
                                                Spacer(modifier = Modifier.width(7.dp))
                                                Text(
                                                    text = "播放",
                                                    style = AmTheme.typography.headline.copy(
                                                        fontSize = 16.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    ),
                                                    color = Color.White,
                                                )
                                            }
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .graphicsLayer {
                                                    compositingStrategy = CompositingStrategy.Offscreen
                                                }
                                                .clip(ContinuousCapsule)
                                                .background(
                                                    color = if (playEnabled) {
                                                        Color.White
                                                    } else {
                                                        Color.White.copy(alpha = 0.65f)
                                                    },
                                                    shape = ContinuousCapsule,
                                                ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Row(
                                                modifier = Modifier.graphicsLayer {
                                                    compositingStrategy = CompositingStrategy.Offscreen
                                                    blendMode = BlendMode.DstOut
                                                },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center,
                                            ) {
                                                Image(
                                                    painter = rememberVectorPainter(AlbumDetailIcons.Play),
                                                    contentDescription = null,
                                                    colorFilter = ColorFilter.tint(Color.Black),
                                                    modifier = Modifier.size(19.dp),
                                                )
                                                Spacer(modifier = Modifier.width(7.dp))
                                                Text(
                                                    text = "播放",
                                                    style = AmTheme.typography.headline.copy(
                                                        fontSize = 16.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    ),
                                                    color = Color.Black,
                                                )
                                            }
                                        }
                                    }
                                }

                                val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
                                if (allDownloaded) {
                                    Box(
                                        modifier = Modifier
                                            .size(ALBUM_ACTION_BUTTON_HEIGHT)
                                            .testTag("album_download_button")
                                            .liquidInteractiveGlass(
                                                onClick = {
                                                    Toast.makeText(context, "当前专辑已全部缓存", Toast.LENGTH_SHORT).show()
                                                },
                                                shape = CircleShape,
                                                enabled = playEnabled,
                                                allowVerticalScrollYield = true,
                                                highlightColor = actionHighlightColor,
                                                isLightSurface = isLightBackdrop,
                                                contentDescription = "已离线下载",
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
                                        AlbumDownloadedCheckmarkIcon(
                                            tint = primaryInk,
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
                                            promptTitle = "是否缓存当前专辑？",
                                            actions = persistentListOf(),
                                            quickActions = persistentListOf(
                                                AmContextMenuAction(
                                                    id = ALBUM_CACHE_ACTION_YES,
                                                    label = "是",
                                                    isActive = true,
                                                    activeTint = colors.brandPrimary,
                                                    testTag = "album_cache_confirm_yes",
                                                ),
                                                AmContextMenuAction(
                                                    id = ALBUM_CACHE_ACTION_NO,
                                                    label = "否",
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
                                                    Toast.makeText(context, outcome.toastMessage, Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(ALBUM_ACTION_BUTTON_HEIGHT)
                                            .testTag("album_download_button")
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = "离线缓存专辑"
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
                                            painter = rememberVectorPainter(AlbumDetailIcons.Plus),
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

                if (isLoading && songs.isEmpty()) {
                    item(key = "album_loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ALBUM_CONTENT_HORIZONTAL_PADDING, vertical = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = primaryInk,
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "正在加载专辑曲目…",
                                style = AmTheme.typography.subhead,
                                color = secondaryInk,
                            )
                        }
                    }
                } else if (songs.isNotEmpty() && album != null) {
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
                                        text = if (!discTitle.isNullOrBlank()) "Disc $discNum · $discTitle" else "Disc $discNum",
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
                            item(key = song.id) {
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
                                        isDownloaded = isSongDownloaded,
                                        accentColor = colors.brandPrimary,
                                        albumSubtitleFallback = album.title,
                                        onPlayNext = onPlayNext,
                                        onPlayLater = onPlayLater,
                                        showQueueActions = true,
                                        onToggleStar = onToggleStar,
                                        onDownload = { target ->
                                            val outcome = resolveSongDownloadActionOutcome(
                                                isLocalFolder = target.serverId.isLocalFolderId,
                                                isDownloaded = target.id in downloadedSongIds,
                                                canDownload = onDownloadSong != null,
                                            )
                                            if (outcome == SongDownloadActionOutcome.START_DOWNLOAD) {
                                                onDownloadSong?.invoke(target)
                                            }
                                            Toast.makeText(context, outcome.toastMessage, Toast.LENGTH_SHORT).show()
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
                                                Toast.makeText(context, "请在播放页面分享歌词", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    )
                                }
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

                    item(key = "album_footer") {
                        val footerSummary = remember(songs) {
                            AlbumMetadataFormatter.formatAlbumFooterSummary(
                                songCount = songs.size,
                                totalDurationMs = songs.sumOf { it.durationMs },
                            )
                        }
                        if (footerSummary.isNotEmpty()) {
                            Column(
                                modifier = Modifier.padding(
                                    start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                                    top = 2.dp,
                                ),
                            ) {
                                AmHairlineDivider(color = hairlineDivider)
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = footerSummary,
                                    style = AmTheme.typography.caption1.copy(
                                        fontSize = 13.sp,
                                        lineHeight = 17.sp,
                                    ).tabularNumbers,
                                    color = secondaryInk,
                                )
                            }
                        }
                    }
                }
            }

            // Layer C: Floating Liquid Glass top controls (44dp `<` circle + 104×44dp `[Share | •••]` pill)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(
                        top = ALBUM_TOP_BAR_TOP_OFFSET,
                        start = ALBUM_CONTENT_HORIZONTAL_PADDING,
                        end = ALBUM_CONTENT_HORIZONTAL_PADDING,
                    )
                    .height(ALBUM_TOP_BAR_CONTROL_HEIGHT)
                    .graphicsLayer {
                        alpha = topChromeAlphaProvider?.invoke() ?: 1f
                    },
            ) {
                LiquidGlassCircleButton(
                    onClick = onBack,
                    contentDescription = "返回",
                    size = ALBUM_TOP_BAR_CONTROL_HEIGHT,
                    style = if (isLightBackdrop) LiquidGlassStyle.PROMINENT_LIGHT else LiquidGlassStyle.ON_ARTWORK,
                    tintColor = if (isLightBackdrop) lightTopGlassBaseColor else Color.Unspecified,
                    backdrop = activeGlassBackdrop,
                    glassTier = glassTier,
                    blurRadius = ALBUM_GLASS_BLUR_RADIUS,
                    refractionHeight = ALBUM_GLASS_REFRACTION_HEIGHT,
                    refractionAmount = ALBUM_GLASS_REFRACTION_AMOUNT,
                    allowVerticalScrollYield = false,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .testTag("album_detail_back"),
                ) {
                    Image(
                        painter = rememberVectorPainter(AlbumDetailIcons.ChevronLeft),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(primaryInk),
                        modifier = Modifier
                            .offset(x = (-1).dp)
                            .size(23.dp),
                    )
                }

                Text(
                    text = album?.title ?: "",
                    style = AmTheme.typography.navInlineTitle,
                    color = primaryInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.44f)
                        .graphicsLayer { alpha = pinnedTitleAlpha },
                    textAlign = TextAlign.Center,
                )

                if (album != null) {
                    val allDownloaded = songs.isNotEmpty() && songs.all { it.id in downloadedSongIds }
                    val moreBloomState = rememberLiquidMenuTriggerBloomState()
                    val dragSession = LocalLiquidMenuDragSession.current
                    val pressHighlightTuning = LocalLiquidGlassTuning.current.pressHighlight
                    val capsuleLensSupported = remember { isLiquidGlassLensSupportedShape(ContinuousCapsule) }
                    var capsuleBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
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
                            isDownloaded = allDownloaded,
                            accentColor = colors.brandPrimary,
                            onPlayNow = { if (songs.isNotEmpty()) onPlayAlbum(album, songs, 0, false) },
                            onShuffle = { if (songs.isNotEmpty()) onPlayAlbum(album, songs, 0, true) },
                            onPlayNext = {
                                if (songs.isNotEmpty()) {
                                    if (onPlayAlbumNext != null) {
                                        onPlayAlbumNext(songs)
                                    } else {
                                        songs.firstOrNull()?.let(onPlayNext)
                                    }
                                }
                            },
                            onPlayLater = {
                                if (songs.isNotEmpty()) {
                                    if (onPlayAlbumLater != null) {
                                        onPlayAlbumLater(songs)
                                    } else {
                                        songs.firstOrNull()?.let(onPlayLater)
                                    }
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
                                Toast.makeText(context, outcome.toastMessage, Toast.LENGTH_SHORT).show()
                            },
                            onToggleFavorite = { targetAlbum ->
                                onToggleFavoriteAlbum?.invoke(targetAlbum)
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

                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .height(ALBUM_TOP_BAR_CONTROL_HEIGHT)
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) {
                                    capsuleBoundsInRoot = coords.boundsInRoot()
                                }
                            }
                            .graphicsLayer {
                                val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                if (isHidden) {
                                    scaleX = 1f
                                    scaleY = 1f
                                    alpha = 0f
                                } else {
                                    val lift = lerp(1f, 1.07f, moreBloomState.pressProgress)
                                    scaleX = lift
                                    scaleY = lift
                                    alpha = 1f
                                }
                            }
                            .liquidBackdropSurface(
                                backdrop = activeGlassBackdrop,
                                shape = { ContinuousCapsule },
                                glassTier = glassTier,
                                effects = { _ ->
                                    LiquidBackdropEffects(
                                        blurRadiusPx = ALBUM_GLASS_BLUR_RADIUS.toPx(),
                                        refractionHeightPx = ALBUM_GLASS_REFRACTION_HEIGHT.toPx(),
                                        refractionAmountPx = ALBUM_GLASS_REFRACTION_AMOUNT.toPx(),
                                        depthEffect = true,
                                        chromaticAberration = true,
                                    )
                                },
                                highlight = {
                                    if (!capsuleLensSupported) {
                                        null
                                    } else {
                                        val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                        val boost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f)
                                        val baseHighlight = if (isLightBackdrop) {
                                            pressHighlightTuning.backdropHighlightBaseAlphaLight
                                        } else {
                                            pressHighlightTuning.backdropHighlightBaseAlphaDark
                                        }
                                        val peakHighlight = if (isLightBackdrop) {
                                            pressHighlightTuning.backdropHighlightPeakAlphaLight
                                        } else {
                                            pressHighlightTuning.backdropHighlightPeakAlphaDark
                                        }
                                        val colorAlpha = if (isLightBackdrop) {
                                            pressHighlightTuning.backdropHighlightColorAlphaLight
                                        } else {
                                            pressHighlightTuning.backdropHighlightColorAlphaDark
                                        }
                                        LiquidBackdropHighlight(
                                            width = lerp(0.65f, 1.45f, boost).dp,
                                            blurRadius = lerp(0.6f, 1.4f, boost).dp,
                                            alpha = pressHighlightTuning.scaledAlpha(
                                                lerp(baseHighlight, peakHighlight, boost),
                                            ),
                                            color = Color.White.copy(alpha = colorAlpha),
                                            angle = 45f,
                                            falloff = 1.15f,
                                        )
                                    }
                                },
                                shadow = {
                                    val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                    val boost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f)
                                    val shadowAlpha = if (isLightBackdrop) {
                                        lerp(0.10f, 0.18f, boost)
                                    } else {
                                        lerp(0.14f, 0.24f, boost)
                                    }
                                    LiquidBackdropShadow(
                                        radius = lerp(8f, 14f, boost).dp,
                                        color = Color.Black.copy(alpha = shadowAlpha),
                                        alpha = 1f,
                                    )
                                },
                                onDrawSurface = {
                                    if (isLightBackdrop) {
                                        drawRect(lightTopGlassFill)
                                    } else {
                                        if (topPillGlassTokens.secondaryFill.alpha > 0.001f) {
                                            drawRect(topPillGlassTokens.secondaryFill)
                                        }
                                        drawRect(topPillGlassTokens.primaryFill)
                                    }
                                },
                                onDrawFront = {
                                    val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                    drawDualContrastGlassContour(
                                        shape = ContinuousCapsule,
                                        isLightSurface = isLightBackdrop,
                                        edgeBoost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f),
                                        tuning = pressHighlightTuning,
                                    )
                                },
                                fallback = {
                                    this
                                        .clip(ContinuousCapsule)
                                        .drawWithContent {
                                            if (isLightBackdrop) {
                                                drawRect(color = lightTopGlassFill)
                                            } else {
                                                if (topPillGlassTokens.secondaryFill.alpha > 0.001f) {
                                                    drawRect(color = topPillGlassTokens.secondaryFill)
                                                }
                                                drawRect(color = topPillGlassTokens.primaryFill)
                                            }
                                            drawContent()
                                            val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                            drawDualContrastGlassContour(
                                                shape = ContinuousCapsule,
                                                isLightSurface = isLightBackdrop,
                                                edgeBoost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f),
                                                tuning = pressHighlightTuning,
                                            )
                                        }
                                },
                            )
                            .drawWithContent {
                                drawContent()
                                val isHidden = dragSession?.isAnchorHidden(ALBUM_DETAIL_MORE_ANCHOR_ID) == true
                                val glow = if (isHidden) 0f else moreBloomState.glowProgress
                                if (glow > 0.004f) {
                                    val clampedGlow = glow.coerceIn(0f, 1f)
                                    val outline = ContinuousCapsule.createOutline(size, layoutDirection, this)
                                    val touchLocal = moreBloomState.touchLocalOffset
                                    val halfW = size.width * 0.5f
                                    val bloomCenter = if (touchLocal != Offset.Unspecified &&
                                        touchLocal.x.isFinite() &&
                                        touchLocal.y.isFinite()
                                    ) {
                                        Offset(
                                            x = (halfW + touchLocal.x.coerceIn(0f, halfW)).coerceIn(0f, size.width),
                                            y = touchLocal.y.coerceIn(0f, size.height),
                                        )
                                    } else {
                                        Offset(size.width * 0.75f, size.height * 0.5f)
                                    }
                                    val dissipation = moreBloomState.dissipationProgress.coerceIn(0f, 1f)
                                    val haloRadius = minOf(size.minDimension * 0.65f, 34.dp.toPx())
                                        .coerceAtLeast(18.dp.toPx()) * (1f + 0.55f * dissipation)
                                    val coreRadius = minOf(size.minDimension * 0.85f, 52.dp.toPx())
                                        .coerceAtLeast(24.dp.toPx()) * (1f + 1.50f * dissipation)

                                    val haloAlpha = pressHighlightTuning.scaledAlpha(0.05f * clampedGlow)
                                    if (haloAlpha > 0.002f) {
                                        drawCircle(
                                            brush = Brush.radialGradient(
                                                0.0f to Color.White.copy(alpha = haloAlpha),
                                                0.60f to Color.White.copy(alpha = haloAlpha * 0.35f),
                                                1.0f to Color.Transparent,
                                                center = bloomCenter,
                                                radius = haloRadius,
                                            ),
                                            radius = haloRadius,
                                            center = bloomCenter,
                                            blendMode = BlendMode.SrcOver,
                                        )
                                    }

                                    val liftAlpha = pressHighlightTuning.scaledAlpha(0.06f * clampedGlow)
                                    if (liftAlpha > 0.002f) {
                                        drawOutline(
                                            outline = outline,
                                            color = Color.White.copy(alpha = liftAlpha),
                                            blendMode = BlendMode.SrcOver,
                                        )
                                    }
                                    val coreAlpha = pressHighlightTuning.scaledAlpha(0.20f * clampedGlow)
                                    if (coreAlpha > 0.002f) {
                                        drawOutline(
                                            outline = outline,
                                            brush = Brush.radialGradient(
                                                0.0f to Color.White.copy(alpha = coreAlpha),
                                                0.48f to Color(0xFFEAF3FF).copy(alpha = coreAlpha * 0.42f),
                                                1.0f to Color.Transparent,
                                                center = bloomCenter,
                                                radius = coreRadius,
                                            ),
                                            blendMode = BlendMode.Screen,
                                        )
                                    }
                                    val rimAlpha = pressHighlightTuning.scaledAlpha(0.24f * clampedGlow)
                                    if (rimAlpha > 0.002f) {
                                        drawOutline(
                                            outline = outline,
                                            color = Color.White.copy(alpha = rimAlpha),
                                            style = Stroke(width = 0.9.dp.toPx()),
                                            blendMode = BlendMode.Screen,
                                        )
                                    }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val shareInteraction = remember { MutableInteractionSource() }
                        val pillIndication = amTrackRowPressIndication(
                            tint = primaryInk,
                            alpha = if (isLightBackdrop) 0.10f else 0.14f,
                        )

                        Box(
                            modifier = Modifier
                                .size(width = ALBUM_TOP_BAR_PILL_SLOT_WIDTH, height = ALBUM_TOP_BAR_CONTROL_HEIGHT)
                                .testTag("album_detail_share")
                                .semantics { contentDescription = "分享专辑" }
                                .clip(ContinuousCapsule)
                                .clickable(
                                    interactionSource = shareInteraction,
                                    indication = pillIndication,
                                    role = Role.Button,
                                    onClick = {
                                        ShareMediaHelper.shareAlbum(context, album)
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = rememberVectorPainter(AlbumDetailIcons.Share),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(primaryInk),
                                modifier = Modifier
                                    .offset(x = (-1).dp)
                                    .size(25.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(width = ALBUM_TOP_BAR_PILL_SLOT_WIDTH, height = ALBUM_TOP_BAR_CONTROL_HEIGHT)
                                .testTag("album_detail_more")
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "更多"
                                }
                                .liquidMenuTrigger(
                                    isInScrollableContainer = false,
                                    bloomShape = ContinuousCapsule,
                                    bloomLiftScale = 1.0f,
                                    onOpen = openAlbumMoreMenu,
                                    bloomState = moreBloomState,
                                    drawBuiltInBloom = false,
                                    anchorId = ALBUM_DETAIL_MORE_ANCHOR_ID,
                                    customAnchorBoundsProvider = { capsuleBoundsInRoot },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = rememberVectorPainter(AlbumDetailIcons.MoreHorizontal),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(primaryInk),
                                modifier = Modifier
                                    .offset(x = 1.dp)
                                    .size(24.dp),
                            )
                        }
                    }
                }
            }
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
            Text(
                text = description,
                style = bodyStyle,
                color = textColor,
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
                    .drawWithContent {
                        drawContent()
                        if (showMoreButton && size.width > 0f && size.height > 0f) {
                            val lineHeightPx = 21.dp.toPx().coerceAtMost(size.height)
                            val fadeTop = (size.height - lineHeightPx).coerceAtLeast(0f)
                            val maskWidth = 78.dp.toPx().coerceAtMost(size.width)
                            val maskStartX = (size.width - maskWidth).coerceAtLeast(0f)
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0.00f to Color.Transparent,
                                    0.42f to Color.Black.copy(alpha = 0.85f),
                                    0.64f to Color.Black,
                                    1.00f to Color.Black,
                                    startX = maskStartX,
                                    endX = size.width,
                                ),
                                topLeft = Offset(maskStartX, fadeTop),
                                size = Size(maskWidth, size.height - fadeTop),
                                blendMode = BlendMode.DstOut,
                            )
                        }
                    },
            )

            if (showMoreButton) {
                Text(
                    text = "更多",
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
                text = "收起",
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

@Composable
private fun AlbumDownloadedCheckmarkIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val strokePx = 2.4.dp.toPx()
        val path = Path().apply {
            moveTo(size.width * 0.18f, size.height * 0.54f)
            lineTo(size.width * 0.42f, size.height * 0.77f)
            lineTo(size.width * 0.84f, size.height * 0.25f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
            ),
        )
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
                .clip(AmShapes.SearchField)
                .combinedClickable(
                    interactionSource = rowInteraction,
                    indication = rowIndication,
                    onClick = onPlay,
                    onLongClick = { onOpenContextMenu(boundsHolder.centerYFraction, boundsHolder.boundsInRoot, null) },
                )
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left outer gutter (0..20dp) reserved for the 6dp starred indicator dot (centered at x=10dp)
            Box(
                modifier = Modifier.width(ALBUM_CONTENT_HORIZONTAL_PADDING),
                contentAlignment = Alignment.Center,
            ) {
                if (song.isStarred) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(secondaryColor, CircleShape),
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

        Box(
            modifier = Modifier
                .padding(end = ALBUM_TRACK_MORE_END_PADDING)
                .size(36.dp)
                .testTag(trackMenuAnchorId)
                .semantics {
                    role = Role.Button
                    contentDescription = "曲目菜单"
                }
                .liquidMenuTrigger(
                    isInScrollableContainer = true,
                    bloomShape = CircleShape,
                    bloomLiftScale = 1.15f,
                    anchorId = trackMenuAnchorId,
                    onOpen = { bounds ->
                        val rootHeight = view.height.coerceAtLeast(1).toFloat()
                        val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                        onOpenContextMenu(anchorY, bounds, trackMenuAnchorId)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(AlbumDetailIcons.MoreHorizontal),
                contentDescription = null,
                colorFilter = ColorFilter.tint(moreIconColor),
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

/**
 * Pixel-calibrated Album Detail vector icons matching the reference geometry, stroke weights,
 * solid shuffle arrowheads, and optical proportions.
 */
@Immutable
private object AlbumDetailIcons {
    private const val VIEWPORT = 24f

    val ChevronLeft: ImageVector by lazy {
        iconBuilder("AlbumChevronLeft").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.85f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.2f, 3.6f)
                lineTo(7.4f, 12.0f)
                lineTo(15.2f, 20.4f)
            }
        }.build()
    }

    val Share: ImageVector by lazy {
        iconBuilder("AlbumShare").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.35f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 14.2f)
                verticalLineTo(2.8f)
                moveTo(8.3f, 6.4f)
                lineTo(12.0f, 2.7f)
                lineTo(15.7f, 6.4f)
                moveTo(8.6f, 8.6f)
                horizontalLineTo(7.6f)
                arcTo(3.0f, 3.0f, 0f, false, false, 4.6f, 11.6f)
                verticalLineTo(18.4f)
                arcTo(3.0f, 3.0f, 0f, false, false, 7.6f, 21.4f)
                horizontalLineTo(16.4f)
                arcTo(3.0f, 3.0f, 0f, false, false, 19.4f, 18.4f)
                verticalLineTo(11.6f)
                arcTo(3.0f, 3.0f, 0f, false, false, 16.4f, 8.6f)
                horizontalLineTo(15.4f)
            }
        }.build()
    }

    val MoreHorizontal: ImageVector by lazy {
        iconBuilder("AlbumMoreHorizontal").apply {
            path(fill = SolidColor(Color.Black)) {
                addCircle(cx = 4.6f, cy = 12.0f, radius = 2.2f)
                addCircle(cx = 12.0f, cy = 12.0f, radius = 2.2f)
                addCircle(cx = 19.4f, cy = 12.0f, radius = 2.2f)
            }
        }.build()
    }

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

    val Plus: ImageVector by lazy {
        iconBuilder("AlbumPlus").apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 4.4f)
                verticalLineTo(19.6f)
                moveTo(4.4f, 12.0f)
                horizontalLineTo(19.6f)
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

    private fun PathBuilder.addCircle(cx: Float, cy: Float, radius: Float) {
        moveTo(cx - radius, cy)
        arcTo(radius, radius, 0f, true, true, cx + radius, cy)
        arcTo(radius, radius, 0f, true, true, cx - radius, cy)
        close()
    }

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

private const val ALBUM_DETAIL_MORE_ANCHOR_ID: String = "album_detail_more"
private const val ALBUM_DETAIL_CACHE_ANCHOR_ID: String = "album_detail_cache_confirm"
private const val ALBUM_CACHE_ACTION_YES: String = "album_cache_yes"
private const val ALBUM_CACHE_ACTION_NO: String = "album_cache_no"

internal enum class SongDownloadActionOutcome(val toastMessage: String) {
    START_DOWNLOAD("已开始离线下载"),
    LOCAL_SONG_ALREADY_ON_DEVICE("当前为本地音乐，无需重复缓存"),
    ALREADY_DOWNLOADED("歌曲已离线保存"),
    DOWNLOAD_UNAVAILABLE("当前暂不支持离线缓存"),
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

internal enum class AlbumCacheConfirmOutcome(val toastMessage: String) {
    START_DOWNLOAD("已开始缓存当前专辑"),
    LOCAL_ALBUM_ALREADY_ON_DEVICE("当前为本地音乐，无需重复缓存"),
    ALREADY_DOWNLOADED("当前专辑已全部缓存"),
    EMPTY_ALBUM("当前专辑暂无可缓存曲目"),
    DOWNLOAD_UNAVAILABLE("当前暂不支持离线缓存"),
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

private const val ALBUM_HERO_COVER_WIDTH_FRACTION: Float = 0.677f
private val ALBUM_CONTENT_HORIZONTAL_PADDING = 20.dp
private val ALBUM_TRACK_NUMBER_SLOT_WIDTH = 22.dp
private val ALBUM_TRACK_NUMBER_TITLE_GAP = 10.dp
private val ALBUM_TRACK_DIVIDER_START_INDENT =
    ALBUM_CONTENT_HORIZONTAL_PADDING + ALBUM_TRACK_NUMBER_SLOT_WIDTH + ALBUM_TRACK_NUMBER_TITLE_GAP
private val ALBUM_TRACK_ROW_HEIGHT = 52.dp
private val ALBUM_TRACK_MORE_END_PADDING = 16.dp
private val ALBUM_TOP_BAR_TOP_OFFSET = 6.dp
private val ALBUM_TOP_BAR_CONTROL_HEIGHT = 44.dp
private val ALBUM_TOP_BAR_PILL_SLOT_WIDTH = 52.dp
private val ALBUM_HERO_TOP_OFFSET = ALBUM_TOP_BAR_TOP_OFFSET + ALBUM_TOP_BAR_CONTROL_HEIGHT + 24.dp
private val ALBUM_ACTION_BUTTON_HEIGHT = 48.dp
private val ALBUM_PLAY_BUTTON_WIDTH = 160.dp
private val ALBUM_GLASS_BLUR_RADIUS = 5.dp
private val ALBUM_GLASS_REFRACTION_HEIGHT = 11.dp
private val ALBUM_GLASS_REFRACTION_AMOUNT = 22.dp
