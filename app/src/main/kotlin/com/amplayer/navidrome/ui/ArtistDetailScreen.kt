package com.amplayer.navidrome.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.LocalAmContextMenuState
import com.amplayer.navidrome.core.contextmenu.amContextMenuTrigger
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.LocalAmBottomChromePadding
import com.amplayer.navidrome.core.designsystem.components.amTrackRowPressIndication
import com.amplayer.navidrome.core.designsystem.components.rememberLargeTitleCollapseState
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.motion.amElasticPullStretch
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropHighlight
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropShadow
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.isLiquidGlassLensSupportedShape
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.optics.liquidGlassSource
import com.amplayer.navidrome.core.liquidglass.optics.rememberLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.physics.liquidButtonGesture
import com.amplayer.navidrome.core.liquidglass.physics.rememberLiquidButtonState
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.liquidmenu.LocalLiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.liquidMenuTrigger
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuTriggerBloomState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomAnchor
import com.amplayer.navidrome.ui.navigation.BindDockScrollMinimization
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.playlists.LocalPlaylistActions
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

private val ARTIST_TOP_BAR_CONTROL_HEIGHT = 42.dp
private val ARTIST_TOP_BAR_HORIZONTAL_PADDING = 18.dp
private val ARTIST_TOP_BAR_PILL_BUTTON_WIDTH = 49.dp
private val ARTIST_CONTENT_HORIZONTAL_PADDING = 20.dp
private val ARTIST_HERO_PLAY_BUTTON_SIZE = 40.dp
private val ARTIST_ALBUM_GRID_COLUMN_GAP = 12.dp
private val ARTIST_ALBUM_GRID_ROW_GAP = 20.dp
private const val ARTIST_ALBUM_CARD_CORNER_DP = 10f
private val ARTIST_GLASS_BLUR_RADIUS = 6.dp
private val ARTIST_GLASS_REFRACTION_HEIGHT = 12.dp
private val ARTIST_GLASS_REFRACTION_AMOUNT = 24.dp

/**
 * Artist Detail screen calibrated to the reference layout:
 * - Full-bleed 1:1 square artist hero extending behind the status bar with bottom-left ExtraBold
 *   artist name and bottom-right 40dp red circular Play CTA.
 * - Clean Light/Dark system canvas below the hero displaying ONLY the Albums ("专辑") 2-column
 *   grid sorted newest-to-oldest by release year by default (`RELEASE_YEAR_DESC`).
 * - Floating adaptive Liquid Glass top controls (42dp `<` circle + merged `[ ☆ | ••• ]` pill)
 *   sampling the live scrollable canvas + hero layer.
 */
@Composable
fun ArtistDetailScreen(
    artistSummary: Artist?,
    artistDetail: ArtistWithAlbums?,
    isLoading: Boolean,
    onBack: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenAlbumWithAnchor: ((Album, AlbumZoomAnchor) -> Unit)? = null,
    onPlayAlbumQuick: (Album, Boolean, Boolean) -> Unit,
    onGoToArtists: (ServerId, ImmutableList<ArtistRef>) -> Unit,
    onToggleFavoriteArtist: ((Artist) -> Unit)? = null,
    onScrollMinimizedChanged: (Boolean) -> Unit = {},
    handleSystemBack: Boolean = true,
    initialSortOrder: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    listState: LazyListState = rememberLazyListState(),
    selectedSortOrderOverride: ArtistAlbumSortOrder? = null,
    onSelectedSortOrderChange: ((ArtistAlbumSortOrder) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (handleSystemBack) {
        BackHandler(onBack = onBack)
    }

    val colors = AmTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val glassTier = LocalLiquidGlassTier.current
    val bottomClearance = LocalAmBottomChromePadding.current
    val contextMenu = LocalAmContextMenuState.current
    val appMenuBackdrop = LocalLiquidBackdrop.current
    val playlistActions = LocalPlaylistActions.current

    BindDockScrollMinimization(
        listState = listState,
        onScrollMinimizedChanged = onScrollMinimizedChanged,
        allowUpwardExpand = false,
    )
    val collapseState = rememberLargeTitleCollapseState(
        listState = listState,
        collapseStartDp = 240.dp,
        collapseEndDp = 340.dp,
        pinThresholdDp = 300.dp,
    )

    // Single live LiquidBackdrop wrapping the scrollable canvas + hero + albums so the floating
    // top bar `<` circle and `[ ☆ | ••• ]` pill refract both the hero photo and scrolling covers.
    val activeGlassBackdrop = rememberLiquidBackdrop()

    val artist = artistDetail?.artist ?: artistSummary
    val artistKey = artist?.id ?: artistSummary?.id
    var localSortOrder by rememberSaveable(artistKey, initialSortOrder) {
        mutableStateOf(initialSortOrder)
    }
    val selectedSortOrder = selectedSortOrderOverride ?: localSortOrder
    val updateSortOrder: (ArtistAlbumSortOrder) -> Unit = { next ->
        localSortOrder = next
        onSelectedSortOrderChange?.invoke(next)
    }

    val defaultSortedAlbums = remember(artistDetail?.albums) {
        AlbumSortComparators.sortArtistAlbums(
            albums = artistDetail?.albums.orEmpty(),
            order = ArtistAlbumSortOrder.Default,
        )
    }
    val sortedAlbums = remember(artistDetail?.albums, selectedSortOrder) {
        AlbumSortComparators.sortArtistAlbums(
            albums = artistDetail?.albums.orEmpty(),
            order = selectedSortOrder,
        )
    }
    val heroCoverId = artist?.coverArtId ?: defaultSortedAlbums.firstOrNull()?.coverArtId
    val heroServerId = artist?.serverId ?: defaultSortedAlbums.firstOrNull()?.serverId
    val heroCoverRequest = remember(heroServerId, heroCoverId) {
        if (heroCoverId != null && heroServerId != null) {
            SubsonicCoverRequest(heroServerId, heroCoverId, CoverArtTier.DETAIL_640)
        } else {
            null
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

    val topScrimBrush = remember {
        Brush.verticalGradient(
            0.00f to Color.Black.copy(alpha = 0.28f),
            0.55f to Color.Black.copy(alpha = 0.08f),
            1.00f to Color.Transparent,
        )
    }
    val bottomScrimBrush = remember {
        Brush.verticalGradient(
            0.00f to Color.Transparent,
            0.40f to Color.Black.copy(alpha = 0.14f),
            0.78f to Color.Black.copy(alpha = 0.38f),
            1.00f to Color.Black.copy(alpha = 0.54f),
        )
    }
    val heroTitleShadow = remember {
        Shadow(
            color = Color.Black.copy(alpha = 0.28f),
            offset = Offset(0f, 2f),
            blurRadius = 10f,
        )
    }

    val albumCardShape = remember { ContinuousRoundedRectangle(ARTIST_ALBUM_CARD_CORNER_DP.dp) }
    val statusBarTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.bgCanvas)
            .testTag("artist_detail_screen")
            .nestedScroll(collapseState.overscrollConnection),
    ) {
        val heroHeightPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val topBarMidYPx = with(density) { (statusBarTopDp + 32.dp).toPx() }
        val isOverHero by remember(listState, heroHeightPx, topBarMidYPx) {
            derivedStateOf {
                listState.firstVisibleItemIndex == 0 &&
                    listState.firstVisibleItemScrollOffset < (heroHeightPx - topBarMidYPx).coerceAtLeast(0f)
            }
        }

        val topBarIconColor by animateColorAsState(
            targetValue = if (isOverHero) Color.White else colors.labelPrimary,
            animationSpec = tween(durationMillis = 180),
            label = "artist_topbar_icon_color",
        )
        val topFeatherAlpha by animateFloatAsState(
            targetValue = if (isOverHero) 0f else 1f,
            animationSpec = tween(durationMillis = 180),
            label = "artist_topbar_feather_alpha",
        )
        val isLightTopBarGlass = !isOverHero && !colors.isDark
        val topBarGlassStyle = if (isOverHero) LiquidGlassStyle.ON_ARTWORK else LiquidGlassStyle.CLEAR
        val topPillGlassTokens = remember(isOverHero, colors.isDark) {
            DynamicGlassTint.resolve(
                role = if (isOverHero) GlassSurfaceRole.ON_ARTWORK_BUTTON else GlassSurfaceRole.CLEAR_CONTROL,
                palette = null,
                isDarkSurface = isOverHero || colors.isDark,
            )
        }

        // Layer A+B: Live LiquidBackdrop source wrapping the clean canvas + full-bleed hero + albums grid
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bgCanvas)
                .liquidGlassSource(activeGlassBackdrop),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .amElasticPullStretch(collapseState.pullOverscrollPx),
                contentPadding = PaddingValues(bottom = bottomClearance + 28.dp),
            ) {
                item(key = "artist_hero") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f),
                    ) {
                        // Full-bleed 1:1 artist photo (crisp straight bottom edge into bgCanvas)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(colors.artworkPlaceholder),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = artist?.name?.take(1)?.uppercase() ?: "♪",
                                fontSize = 84.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.labelTertiary,
                            )
                            if (heroImageRequest != null) {
                                AsyncImage(
                                    model = heroImageRequest,
                                    contentDescription = artist?.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        // Subtle top scrim for status bar & white top-bar controls legibility
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(112.dp)
                                .background(topScrimBrush),
                        )

                        // Subtle bottom scrim for white artist name legibility over light photos
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(136.dp)
                                .background(bottomScrimBrush),
                        )

                        // Hero bottom row: ExtraBold artist name (left) + 40dp red circular Play CTA (right)
                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(
                                    start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                    end = 19.dp,
                                    bottom = 20.dp,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = artist?.name ?: "艺人",
                                style = AmTheme.typography.largeTitle.copy(
                                    fontSize = 34.sp,
                                    lineHeight = 38.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-0.5).sp,
                                    shadow = heroTitleShadow,
                                ),
                                color = Color.White,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )

                            ArtistHeroPlayButton(
                                enabled = sortedAlbums.isNotEmpty(),
                                accentColor = colors.brandPrimary,
                                onClick = {
                                    sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, false, false) }
                                },
                            )
                        }
                    }
                }

                // Directly display the Albums section (no Top Songs / Singles / other sections)
                item(key = "artist_albums_header") {
                    Text(
                        text = "专辑",
                        style = AmTheme.typography.title2.copy(
                            fontSize = 21.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = colors.labelPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                end = ARTIST_CONTENT_HORIZONTAL_PADDING,
                                top = 18.dp,
                                bottom = 14.dp,
                            ),
                    )
                }

                if (isLoading && sortedAlbums.isEmpty()) {
                    item(key = "artist_loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.labelSecondary,
                            )
                            Spacer(modifier = Modifier.size(10.dp))
                            Text(
                                text = "正在加载艺人专辑…",
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
                            )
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
                                text = "暂无专辑",
                                style = AmTheme.typography.subhead,
                                color = colors.labelSecondary,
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
                                            cornerRadiusDp = ARTIST_ALBUM_CARD_CORNER_DP,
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
                                            .amContextMenuTrigger(
                                                onTap = { openAlbumTile(album) },
                                                onOpenMenu = { anchorY ->
                                                    contextMenu?.showAlbumMenu(
                                                        album = album,
                                                        anchorYFraction = anchorY,
                                                        isDarkSurface = colors.isDark,
                                                        ambientPalette = null,
                                                        backdrop = appMenuBackdrop,
                                                        onPlayNow = { onPlayAlbumQuick(it, false, false) },
                                                        onShuffle = { onPlayAlbumQuick(it, true, false) },
                                                        onPlayNext = { onPlayAlbumQuick(it, false, true) },
                                                        onOpenDetail = openAlbumTile,
                                                        onAddToPlaylist = playlistActions::addAlbum,
                                                        onGoToArtists = onGoToArtists,
                                                    )
                                                },
                                            ),
                                    ) {
                                        AmCoverArtwork(
                                            request = album.coverArtId?.let {
                                                SubsonicCoverRequest(album.serverId, it, CoverArtTier.GRID_400)
                                            },
                                            contentDescription = album.title,
                                            shape = albumCardShape,
                                            borderColor = colors.artworkBorder,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .albumZoomSourceArtwork(
                                                    sourceKey = sourceKey,
                                                    boundsRef = boundsRef,
                                                ),
                                        )
                                        Spacer(modifier = Modifier.height(7.dp))
                                        Text(
                                            text = album.title,
                                            style = AmTheme.typography.subhead.copy(
                                                fontSize = 14.5.sp,
                                                lineHeight = 18.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = colors.labelPrimary,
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
                                                color = colors.labelSecondary,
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
                }
            }
        }

        // Soft status-bar feather when scrolled past hero so scrolled covers dissolve cleanly behind clock
        val topFeatherBrush = remember(colors.bgCanvas) {
            Brush.verticalGradient(
                0.00f to colors.bgCanvas.copy(alpha = 0.80f),
                0.55f to colors.bgCanvas.copy(alpha = 0.34f),
                1.00f to Color.Transparent,
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(statusBarTopDp + 22.dp)
                .graphicsLayer { alpha = topFeatherAlpha }
                .background(topFeatherBrush),
        )

        // Layer C: Floating adaptive Liquid Glass top controls (42dp `<` circle + matched `[ ☆ | ••• ]` pill)
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .height(54.dp)
                .padding(horizontal = ARTIST_TOP_BAR_HORIZONTAL_PADDING),
        ) {
            LiquidGlassCircleButton(
                onClick = onBack,
                contentDescription = "返回",
                size = ARTIST_TOP_BAR_CONTROL_HEIGHT,
                style = topBarGlassStyle,
                backdrop = activeGlassBackdrop,
                glassTier = glassTier,
                blurRadius = ARTIST_GLASS_BLUR_RADIUS,
                refractionHeight = ARTIST_GLASS_REFRACTION_HEIGHT,
                refractionAmount = ARTIST_GLASS_REFRACTION_AMOUNT,
                allowVerticalScrollYield = false,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .testTag("artist_detail_back"),
            ) {
                Image(
                    painter = rememberVectorPainter(ArtistPageIcons.ChevronLeft),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(topBarIconColor),
                    modifier = Modifier
                        .size(19.dp)
                        .offset(x = (-1).dp),
                )
            }

            // Right merged Liquid Glass pill: `[ ☆ | ••• ]`
            val moreBloomState = rememberLiquidMenuTriggerBloomState()
            val dragSession = LocalLiquidMenuDragSession.current
            val pressHighlightTuning = LocalLiquidGlassTuning.current.pressHighlight
            val capsuleLensSupported = remember { isLiquidGlassLensSupportedShape(ContinuousCapsule) }
            var capsuleBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
            val isStarred = artist?.isStarred == true

            val openArtistMoreMenu: (Rect) -> Unit = { bounds ->
                val rootHeight = view.height.coerceAtLeast(1).toFloat()
                val anchorY = (bounds.center.y / rootHeight).coerceIn(0.05f, 0.95f)
                val menuActions = buildArtistMoreMenuActions(
                    hasAlbums = sortedAlbums.isNotEmpty(),
                    canToggleFavorite = artist != null && onToggleFavoriteArtist != null,
                    isStarred = isStarred,
                    selectedSortOrder = selectedSortOrder,
                    activeTint = colors.brandPrimary,
                )
                contextMenu?.show(
                    header = null,
                    actions = menuActions,
                    anchorYFraction = anchorY,
                    anchorBoundsInRoot = bounds,
                    anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                    isDarkSurface = colors.isDark,
                    ambientPalette = null,
                    backdrop = appMenuBackdrop,
                    onAction = { action ->
                        when (action.id) {
                            ARTIST_MENU_ACTION_PLAY ->
                                sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, false, false) }
                            ARTIST_MENU_ACTION_SHUFFLE ->
                                sortedAlbums.firstOrNull()?.let { onPlayAlbumQuick(it, true, false) }
                            ARTIST_MENU_ACTION_FAVORITE ->
                                artist?.let { onToggleFavoriteArtist?.invoke(it) }
                            else -> resolveArtistAlbumSortOrderFromMenuAction(action.id)
                                ?.let(updateSortOrder)
                        }
                    },
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .height(ARTIST_TOP_BAR_CONTROL_HEIGHT)
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            capsuleBoundsInRoot = coords.boundsInRoot()
                        }
                    }
                    .graphicsLayer {
                        val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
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
                                blurRadiusPx = ARTIST_GLASS_BLUR_RADIUS.toPx(),
                                refractionHeightPx = ARTIST_GLASS_REFRACTION_HEIGHT.toPx(),
                                refractionAmountPx = ARTIST_GLASS_REFRACTION_AMOUNT.toPx(),
                                depthEffect = true,
                                chromaticAberration = true,
                            )
                        },
                        highlight = {
                            if (!capsuleLensSupported) {
                                null
                            } else {
                                val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
                                val boost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f)
                                LiquidBackdropHighlight(
                                    width = lerp(0.65f, 1.45f, boost).dp,
                                    blurRadius = lerp(0.6f, 1.4f, boost).dp,
                                    alpha = pressHighlightTuning.scaledAlpha(
                                        lerp(
                                            if (isLightTopBarGlass) {
                                                pressHighlightTuning.backdropHighlightBaseAlphaLight
                                            } else {
                                                pressHighlightTuning.backdropHighlightBaseAlphaDark
                                            },
                                            if (isLightTopBarGlass) {
                                                pressHighlightTuning.backdropHighlightPeakAlphaLight
                                            } else {
                                                pressHighlightTuning.backdropHighlightPeakAlphaDark
                                            },
                                            boost,
                                        ),
                                    ),
                                    color = Color.White.copy(
                                        alpha = if (isLightTopBarGlass) {
                                            pressHighlightTuning.backdropHighlightColorAlphaLight
                                        } else {
                                            pressHighlightTuning.backdropHighlightColorAlphaDark
                                        },
                                    ),
                                    angle = 45f,
                                    falloff = 1.15f,
                                )
                            }
                        },
                        shadow = {
                            val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
                            val boost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f)
                            LiquidBackdropShadow(
                                radius = lerp(8f, 14f, boost).dp,
                                color = Color.Black.copy(
                                    alpha = lerp(
                                        if (isLightTopBarGlass) 0.10f else 0.14f,
                                        if (isLightTopBarGlass) 0.18f else 0.24f,
                                        boost,
                                    ),
                                ),
                                alpha = 1f,
                            )
                        },
                        onDrawSurface = {
                            if (topPillGlassTokens.secondaryFill.alpha > 0.001f) {
                                drawRect(topPillGlassTokens.secondaryFill)
                            }
                            drawRect(topPillGlassTokens.primaryFill)
                        },
                        onDrawFront = {
                            val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
                            drawDualContrastGlassContour(
                                shape = ContinuousCapsule,
                                isLightSurface = isLightTopBarGlass,
                                edgeBoost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f),
                                tuning = pressHighlightTuning,
                            )
                        },
                        fallback = {
                            this
                                .clip(ContinuousCapsule)
                                .drawWithContent {
                                    if (topPillGlassTokens.secondaryFill.alpha > 0.001f) {
                                        drawRect(color = topPillGlassTokens.secondaryFill)
                                    }
                                    drawRect(color = topPillGlassTokens.primaryFill)
                                    drawContent()
                                    val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
                                    drawDualContrastGlassContour(
                                        shape = ContinuousCapsule,
                                        isLightSurface = isLightTopBarGlass,
                                        edgeBoost = if (isHidden) 0f else moreBloomState.pressProgress.coerceIn(0f, 1f),
                                        tuning = pressHighlightTuning,
                                    )
                                }
                        },
                    )
                    .drawWithContent {
                        drawContent()
                        val isHidden = dragSession?.isAnchorHidden(ARTIST_DETAIL_MORE_ANCHOR_ID) == true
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
                            val coreRadius = minOf(size.minDimension * 0.85f, 52.dp.toPx())
                                .coerceAtLeast(24.dp.toPx()) * (1f + 1.50f * dissipation)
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
                val starInteraction = remember { MutableInteractionSource() }
                val pillIndication = amTrackRowPressIndication(
                    tint = if (isLightTopBarGlass) Color.Black else Color.White,
                    alpha = if (isLightTopBarGlass) 0.08f else 0.14f,
                )

                // Star / Favorite button
                Box(
                    modifier = Modifier
                        .size(width = ARTIST_TOP_BAR_PILL_BUTTON_WIDTH, height = ARTIST_TOP_BAR_CONTROL_HEIGHT)
                        .testTag("artist_detail_favorite")
                        .semantics {
                            contentDescription = if (isStarred) "取消收藏艺人" else "收藏艺人"
                        }
                        .clip(ContinuousCapsule)
                        .clickable(
                            enabled = artist != null && onToggleFavoriteArtist != null,
                            interactionSource = starInteraction,
                            indication = pillIndication,
                            role = Role.Button,
                            onClick = {
                                artist?.let { onToggleFavoriteArtist?.invoke(it) }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(
                            if (isStarred) ArtistPageIcons.StarFilled else ArtistPageIcons.StarOutline,
                        ),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(
                            if (isStarred) colors.brandPrimary else topBarIconColor,
                        ),
                        modifier = Modifier.size(20.dp),
                    )
                }

                // More (`•••`) menu button
                Box(
                    modifier = Modifier
                        .size(width = ARTIST_TOP_BAR_PILL_BUTTON_WIDTH, height = ARTIST_TOP_BAR_CONTROL_HEIGHT)
                        .testTag("artist_detail_more")
                        .semantics {
                            role = Role.Button
                            contentDescription = "更多"
                        }
                        .liquidMenuTrigger(
                            isInScrollableContainer = false,
                            bloomShape = ContinuousCapsule,
                            bloomLiftScale = 1.0f,
                            onOpen = openArtistMoreMenu,
                            bloomState = moreBloomState,
                            drawBuiltInBloom = false,
                            anchorId = ARTIST_DETAIL_MORE_ANCHOR_ID,
                            customAnchorBoundsProvider = { capsuleBoundsInRoot },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(ArtistPageIcons.Ellipsis),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(topBarIconColor),
                        modifier = Modifier.size(20.dp),
                    )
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
                contentDescription = "播放",
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = rememberVectorPainter(ArtistPageIcons.PlayTriangle),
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
private const val ARTIST_ALBUM_SORT_ACTION_PREFIX = "artist_album_sort_"

private fun buildArtistMoreMenuActions(
    hasAlbums: Boolean,
    canToggleFavorite: Boolean,
    isStarred: Boolean,
    selectedSortOrder: ArtistAlbumSortOrder,
    activeTint: Color,
): ImmutableList<AmContextMenuAction> = buildList {
    if (hasAlbums) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_PLAY,
                label = "播放",
                icon = AmIcons.Play,
                groupId = 0,
            ),
        )
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_SHUFFLE,
                label = "随机播放",
                icon = AmIcons.Shuffle,
                groupId = 0,
            ),
        )
    }
    if (canToggleFavorite) {
        add(
            AmContextMenuAction(
                id = ARTIST_MENU_ACTION_FAVORITE,
                label = if (isStarred) "取消收藏" else "收藏艺人",
                icon = if (isStarred) ArtistPageIcons.StarFilled else ArtistPageIcons.StarOutline,
                groupId = 0,
                isActive = isStarred,
                activeTint = activeTint,
            ),
        )
    }
    val sortActions = buildArtistAlbumSortMenuActions(
        selected = selectedSortOrder,
        activeTint = activeTint,
    )
    sortActions.forEach { sortAction ->
        add(sortAction.copy(groupId = sortAction.groupId + 1))
    }
}.toImmutableList()

internal fun artistAlbumSortMenuActionId(order: ArtistAlbumSortOrder): String =
    "$ARTIST_ALBUM_SORT_ACTION_PREFIX${order.name.lowercase()}"

internal fun resolveArtistAlbumSortOrderFromMenuAction(actionId: String): ArtistAlbumSortOrder? =
    ArtistAlbumSortOrder.entries.firstOrNull { artistAlbumSortMenuActionId(it) == actionId }

internal fun buildArtistAlbumSortMenuActions(
    selected: ArtistAlbumSortOrder,
    activeTint: Color,
): ImmutableList<AmContextMenuAction> = ArtistAlbumSortOrder.entries.map { order ->
    val isSelected = order == selected
    AmContextMenuAction(
        id = artistAlbumSortMenuActionId(order),
        label = order.label,
        icon = if (isSelected) ArtistPageIcons.Checkmark else ArtistPageIcons.EmptySlot,
        groupId = order.menuGroupId,
        isActive = isSelected,
        activeTint = activeTint,
    )
}.toImmutableList()

internal fun formatArtistAlbumCardSubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 -> "$validYear · ${album.songCount} 首"
            album.songCount > 0 -> "${album.songCount} 首曲目"
            else -> validYear?.toString()
        }
        else -> validYear?.toString()
    }
}

internal fun formatArtistAlbumCardDisplaySubtitle(
    album: Album,
    sortOrder: ArtistAlbumSortOrder,
): String? {
    val validYear = album.year?.takeIf { it > 0 }
    return when (sortOrder) {
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> when {
            validYear != null && album.songCount > 0 -> "${validYear}年 · ${album.songCount} 首"
            album.songCount > 0 -> "${album.songCount} 首曲目"
            else -> validYear?.let { "${it}年" }
        }
        else -> validYear?.let { "${it}年" }
    }
}

private object ArtistPageIcons {
    private val WhiteFill = SolidColor(Color.White)

    /** Crisp rounded chevron matching the 42dp floating back circle in the reference video. */
    val ChevronLeft: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistChevronLeft",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = WhiteFill,
                strokeLineWidth = 2.6f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.2f, 4.8f)
                lineTo(8.0f, 12.0f)
                lineTo(15.2f, 19.2f)
            }
        }.build()
    }

    /** Crisp 5-point star outline matching the merged top-right glass pill in the reference video. */
    val StarOutline: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistStarOutline",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = WhiteFill,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 2.8f)
                lineTo(14.78f, 8.44f)
                lineTo(21.0f, 9.35f)
                lineTo(16.5f, 13.74f)
                lineTo(17.56f, 19.93f)
                lineTo(12.0f, 17.01f)
                lineTo(6.44f, 19.93f)
                lineTo(7.5f, 13.74f)
                lineTo(3.0f, 9.35f)
                lineTo(9.22f, 8.44f)
                close()
            }
        }.build()
    }

    /** Filled 5-point star for favorited artist state. */
    val StarFilled: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistStarFilled",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = WhiteFill) {
                moveTo(12.0f, 2.5f)
                lineTo(14.95f, 8.48f)
                lineTo(21.55f, 9.44f)
                lineTo(16.78f, 14.09f)
                lineTo(17.91f, 20.66f)
                lineTo(12.0f, 17.56f)
                lineTo(6.09f, 20.66f)
                lineTo(7.22f, 14.09f)
                lineTo(2.45f, 9.44f)
                lineTo(9.05f, 8.48f)
                close()
            }
        }.build()
    }

    /** Horizontal three-dot ellipsis matching the top-right merged glass pill. */
    val Ellipsis: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistEllipsis",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            listOf(5.8f, 12.0f, 18.2f).forEach { cx ->
                path(fill = WhiteFill) {
                    moveTo(cx + 1.85f, 12.0f)
                    arcTo(1.85f, 1.85f, 0f, true, true, cx - 1.85f, 12.0f)
                    arcTo(1.85f, 1.85f, 0f, true, true, cx + 1.85f, 12.0f)
                    close()
                }
            }
        }.build()
    }

    /** Soft-cornered equilateral Play triangle centered inside the 40dp red circular hero button. */
    val PlayTriangle: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistHeroPlayTriangle",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = WhiteFill) {
                moveTo(6.4f, 4.45f)
                curveTo(6.4f, 3.05f, 7.92f, 2.18f, 9.13f, 2.88f)
                lineTo(20.18f, 9.28f)
                curveTo(21.39f, 9.98f, 21.39f, 11.72f, 20.18f, 12.42f)
                lineTo(9.13f, 18.82f)
                curveTo(7.92f, 19.52f, 6.4f, 18.65f, 6.4f, 17.25f)
                close()
            }
        }.build()
    }

    val Checkmark: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistSortCheckmark",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = WhiteFill,
                strokeLineWidth = 2.4f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(5.2f, 12.6f)
                lineTo(9.8f, 17.2f)
                lineTo(18.8f, 7.6f)
            }
        }.build()
    }

    val EmptySlot: ImageVector by lazy {
        ImageVector.Builder(
            name = "ArtistSortEmptySlot",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
    }
}
