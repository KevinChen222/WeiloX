package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.compose.rememberAsyncImagePainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.NetworkOnlyCrossfadeTransitionFactory
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmHardwareShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassCircleButton
import com.amplayer.navidrome.core.liquidglass.components.LiquidGlassStyle
import com.amplayer.navidrome.core.liquidglass.components.resolveDynamicButtonTints
import com.amplayer.navidrome.core.liquidglass.physics.drawDualContrastGlassContour
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.resolveCachedPlaylistCoverPainter
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.AnchorHeroBridgeVisual
import com.amplayer.navidrome.ui.navigation.HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
import com.amplayer.navidrome.ui.navigation.HERO_EDITORIAL_BLUR_DOWNSCALE
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.anchorCardSource
import com.amplayer.navidrome.ui.navigation.computeHeroBottomBlurStripLayout
import java.io.File
import kotlin.math.roundToInt
import ui.feice.mochi.effect.mask.MochiSmoothGradient

internal const val HOME_HERO_CARD_WIDTH_DP: Float = 272f
internal const val HOME_HERO_CARD_HEIGHT_DP: Float = 320f
internal const val HOME_HERO_CARD_ASPECT_RATIO: Float = HOME_HERO_CARD_WIDTH_DP / HOME_HERO_CARD_HEIGHT_DP

internal val HomeHeroCardShape get() = AmHardwareShapes.HeroCard
internal val HomeArtworkCardShape get() = AmHardwareShapes.GridCard

internal val HomeHeroEditorialBottomBlurMaskBrush: Brush = run {
    val rampStart = HERO_BOTTOM_BLUR_MASK_ONSET_LOCAL_FRACTION
    val rampEnd = 0.70f
    val rampSteps = 12
    val stops = ArrayList<Pair<Float, Color>>(rampSteps + 3).apply {
        add(0.00f to Color.Transparent)
        for (i in 0..rampSteps) {
            val t = i / rampSteps.toFloat()
            val pos = rampStart + (rampEnd - rampStart) * t
            add(pos to Color.Black.copy(alpha = MochiSmoothGradient.smoothstep(t)))
        }
        add(1.00f to Color.Black)
    }
    Brush.verticalGradient(colorStops = stops.toTypedArray())
}

private val HeroEditorialScrimBrushWithBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.68f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)

private val HeroEditorialScrimBrushNoBlur: Brush = MochiSmoothGradient.vertical(
    from = Color.Transparent,
    to = Color.Black.copy(alpha = 0.86f),
    startY = 0f,
    endY = Float.POSITIVE_INFINITY,
)

private class HeroBlurStripCacheState {
    var widthPx: Int = 0
    var heightPx: Int = 0
    var painter: Painter? = null
    var blurEffect: RenderEffect? = null
    var intrinsicSize: Size = Size.Unspecified
    var halfWidthPx: Int = 0
    var halfStripHeightPx: Int = 0
    var stripHeightPx: Int = 0
    var isValid: Boolean = false
}

@Composable
internal fun HomeHeroAlbumCardBottomBlurBackdrop(
    painter: Painter,
    blurEffect: RenderEffect?,
    modifier: Modifier = Modifier,
) {
    if (blurEffect == null) return
    val blurSourceLayer = rememberGraphicsLayer()
    val maskedStripLayer = rememberGraphicsLayer()
    val cacheState = remember { HeroBlurStripCacheState() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val fullWidthPx = size.width.roundToInt()
                val fullHeightPx = size.height.roundToInt()
                if (fullWidthPx <= 0 || fullHeightPx <= 0) return@drawBehind
                val intrinsic = painter.intrinsicSize
                if (
                    !cacheState.isValid ||
                    cacheState.widthPx != fullWidthPx ||
                    cacheState.heightPx != fullHeightPx ||
                    cacheState.painter !== painter ||
                    cacheState.blurEffect !== blurEffect ||
                    cacheState.intrinsicSize != intrinsic
                ) {
                    val stripLayout = computeHeroBottomBlurStripLayout(fullHeightPx = fullHeightPx)
                    val halfW = (fullWidthPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfFullH = (fullHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfStripH = (stripLayout.stripHeightPx * HERO_EDITORIAL_BLUR_DOWNSCALE)
                        .roundToInt()
                        .coerceAtLeast(1)
                    val halfChildOffsetY = stripLayout.childOffsetYPx * HERO_EDITORIAL_BLUR_DOWNSCALE

                    val dstSize = Size(halfW.toFloat(), halfFullH.toFloat())
                    val scaleFactor = if (intrinsic.isSpecified && intrinsic.width > 0f && intrinsic.height > 0f) {
                        ContentScale.Crop.computeScaleFactor(intrinsic, dstSize)
                    } else {
                        ScaleFactor(1f, 1f)
                    }
                    val drawW = if (intrinsic.isSpecified && intrinsic.width > 0f) {
                        intrinsic.width * scaleFactor.scaleX
                    } else {
                        dstSize.width
                    }
                    val drawH = if (intrinsic.isSpecified && intrinsic.height > 0f) {
                        intrinsic.height * scaleFactor.scaleY
                    } else {
                        dstSize.height
                    }
                    val dx = (dstSize.width - drawW) * 0.5f
                    val dy = halfChildOffsetY + (dstSize.height - drawH) * 0.5f

                    blurSourceLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    blurSourceLayer.clip = true
                    blurSourceLayer.renderEffect = blurEffect
                    blurSourceLayer.record(size = IntSize(halfW, halfStripH)) {
                        with(painter) {
                            translate(left = dx, top = dy) {
                                draw(size = Size(drawW, drawH))
                            }
                        }
                    }

                    maskedStripLayer.compositingStrategy = LayerCompositingStrategy.Offscreen
                    maskedStripLayer.record(size = IntSize(halfW, halfStripH)) {
                        drawLayer(blurSourceLayer)
                        drawRect(
                            brush = HomeHeroEditorialBottomBlurMaskBrush,
                            blendMode = BlendMode.DstIn,
                        )
                    }

                    cacheState.widthPx = fullWidthPx
                    cacheState.heightPx = fullHeightPx
                    cacheState.painter = painter
                    cacheState.blurEffect = blurEffect
                    cacheState.intrinsicSize = intrinsic
                    cacheState.halfWidthPx = halfW
                    cacheState.halfStripHeightPx = halfStripH
                    cacheState.stripHeightPx = stripLayout.stripHeightPx
                    cacheState.isValid = true
                }

                if (cacheState.isValid && cacheState.halfWidthPx > 0 && cacheState.halfStripHeightPx > 0) {
                    val topY = (size.height - cacheState.stripHeightPx.toFloat()).coerceAtLeast(0f)
                    translate(left = 0f, top = topY) {
                        scale(
                            scaleX = size.width / cacheState.halfWidthPx.toFloat(),
                            scaleY = cacheState.stripHeightPx.toFloat() / cacheState.halfStripHeightPx.toFloat(),
                            pivot = Offset.Zero,
                        ) {
                            drawLayer(maskedStripLayer)
                        }
                    }
                }
            },
    )
}

@Composable
internal fun HomeHeroAlbumCard(
    album: Album,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onLongPress: (Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val zoomController = LocalAlbumZoomController.current
    val coverRequest = remember(album.serverId, album.coverArtId) {
        SubsonicCoverRequest.from(album, CoverArtTier.DETAIL_640)
    }
    val stableKey = coverRequest?.stableCacheKey
    val syncCacheHit = remember(context, stableKey) {
        coverRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val syncCachedPainter = remember(context, syncCacheHit) {
        syncCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val isExactHit = syncCacheHit?.isExactTier == true && syncCachedPainter != null
    val imageRequest = remember(context, stableKey, isExactHit, syncCachedPainter != null) {
        if (isExactHit) {
            null
        } else {
            coverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (syncCachedPainter != null) 0 else NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS,
            )
        }
    }
    var loadedCoverPainter by remember(stableKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = if (imageRequest != null) {
        rememberAsyncImagePainter(
            model = imageRequest,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                loadedCoverPainter = state.painter
                zoomController?.registerSourceCoverPainter(sourceKey, state.painter)
            },
            onError = {
                loadedCoverPainter = null
                if (syncCachedPainter == null) {
                    zoomController?.registerSourceCoverPainter(sourceKey, null)
                }
            },
        )
    } else {
        null
    }
    val resolvedVisiblePainter = loadedCoverPainter ?: syncCachedPainter
    LaunchedEffect(zoomController, sourceKey, resolvedVisiblePainter) {
        if (resolvedVisiblePainter != null) {
            zoomController?.registerSourceCoverPainter(sourceKey, resolvedVisiblePainter)
        }
    }
    Box(
        modifier = Modifier
            .width(HOME_HERO_CARD_WIDTH_DP.dp)
            .height(HOME_HERO_CARD_HEIGHT_DP.dp)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .amContextMenuAnchorTrigger(
                onTap = onClick,
                anchorId = sourceKey,
                onOpenMenu = onLongPress,
            )
            .weiloCardPressFeedback(shape = HomeHeroCardShape, follow = 0.dp)
            .clip(HomeHeroCardShape)
            .background(colors.artworkPlaceholder, HomeHeroCardShape),
    ) {
        if (resolvedVisiblePainter == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        if (syncCachedPainter != null && loadedCoverPainter == null) {
            Image(
                painter = syncCachedPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (coverPainter != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (resolvedVisiblePainter != null) {
            HomeHeroAlbumCardBottomBlurBackdrop(
                painter = resolvedVisiblePainter,
                blurEffect = bottomBlurEffect,
                modifier = Modifier.fillMaxSize(),
            )
        }

        HomeHeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HomeHeroPlaylistCard(
    playlist: Playlist,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onPlayClick: () -> Unit,
    onLongPress: (Float, Rect) -> Unit,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val anchorRegistry = LocalAnchorCardRegistry.current
    val anchorKey = remember(playlist.serverId, playlist.id) {
        AnchorCardKey.Playlist(playlist.serverId, playlist.id)
    }
    val customCoverPath = LocalCustomArtworkState.current
        .playlistCoverPath(playlist.serverId, playlist.id)
        ?.takeIf { it.isNotBlank() }
    var customCoverFailed by remember(customCoverPath) { mutableStateOf(false) }
    val activeCustomPath = customCoverPath.takeUnless { customCoverFailed }
    val coverRequest = remember(playlist.serverId, playlist.coverArtId) {
        SubsonicCoverRequest.from(playlist, CoverArtTier.DETAIL_640)
    }
    val cacheKey = remember(activeCustomPath, coverRequest?.stableCacheKey) {
        when {
            activeCustomPath != null -> "custom_artwork:${CoverArtTier.DETAIL_640.name}:$activeCustomPath"
            coverRequest != null -> coverRequest.stableCacheKey
            else -> null
        }
    }
    val syncCacheHit = remember(context, activeCustomPath, cacheKey) {
        when {
            activeCustomPath != null -> runCatching {
                val candidates = listOf(
                    CoverArtTier.DETAIL_640,
                    CoverArtTier.GRID_400,
                    CoverArtTier.THUMBNAIL_240,
                ).map { "custom_artwork:${it.name}:$activeCustomPath" }
                resolveMemoryCacheHitForCandidates(
                    memoryCache = SingletonImageLoader.get(context).memoryCache,
                    candidateKeys = candidates,
                    exactKey = candidates.first(),
                )
            }.getOrNull()
            coverRequest != null -> runCatching { coverRequest.resolveMemoryCacheHit(context) }.getOrNull()
            else -> null
        }
    }
    val syncCachedPainter = remember(context, syncCacheHit) {
        syncCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val isExactHit = syncCacheHit?.isExactTier == true && syncCachedPainter != null
    val imageRequest = remember(context, activeCustomPath, cacheKey, isExactHit, syncCachedPainter != null) {
        when {
            isExactHit -> null
            activeCustomPath != null -> ImageRequest.Builder(context)
                .data(File(activeCustomPath))
                .memoryCacheKey(cacheKey)
                .crossfade(0)
                .build()
            coverRequest != null -> coverRequest.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (syncCachedPainter != null) 0 else NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS,
            )
            else -> null
        }
    }
    var loadedCoverPainter by remember(cacheKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = if (imageRequest != null) {
        rememberAsyncImagePainter(
            model = imageRequest,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                loadedCoverPainter = state.painter
            },
            onError = {
                loadedCoverPainter = null
                if (activeCustomPath != null) {
                    customCoverFailed = true
                }
            },
        )
    } else {
        null
    }
    val coverSignature = remember(playlist.serverId, playlist.id, playlist.coverArtId, activeCustomPath) {
        resolvePlaylistCoverSignature(playlist, activeCustomPath)
    }
    val resolvedBridgePainter = loadedCoverPainter ?: syncCachedPainter
        ?: remember(context, playlist.serverId, playlist.id, playlist.coverArtId, activeCustomPath) {
            resolveCachedPlaylistCoverPainter(
                context = context,
                playlist = playlist,
                customCoverPath = activeCustomPath,
                preferredTier = CoverArtTier.DETAIL_640,
            )
        }
    LaunchedEffect(
        anchorRegistry,
        anchorKey,
        sourceKey,
        resolvedBridgePainter,
        coverSignature,
        editorialOverlay,
        bottomBlurEffect,
    ) {
        anchorRegistry?.updateSourceCoverSignature(anchorKey, coverSignature, sourceId = sourceKey)
        anchorRegistry?.updatePainter(anchorKey, resolvedBridgePainter, sourceId = sourceKey)
        anchorRegistry?.updateHeroBridge(
            anchorKey,
            AnchorHeroBridgeVisual(
                painter = resolvedBridgePainter,
                editorialOverlay = editorialOverlay,
                bottomBlurEffect = bottomBlurEffect,
                showPlayButton = true,
            ),
            sourceId = sourceKey,
        )
    }

    val resolvedVisiblePainter = loadedCoverPainter ?: syncCachedPainter
    Box(
        modifier = Modifier
            .width(HOME_HERO_CARD_WIDTH_DP.dp)
            .height(HOME_HERO_CARD_HEIGHT_DP.dp)
            .testTag("hero_playlist_${playlist.id}")
            .anchorCardSource(
                key = anchorKey,
                cornerRadiusDp = AmArtworkRadii.HeroCardDp.dp,
                isHeroCard = true,
                hasEditorialBridge = true,
                sourceId = sourceKey,
            )
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .amContextMenuAnchorTrigger(
                onTap = {
                    anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
                    onClick()
                },
                anchorId = sourceKey,
                onOpenMenu = { anchorY, anchorBounds ->
                    anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
                    onLongPress(anchorY, anchorBounds)
                },
            )
            .weiloCardPressFeedback(shape = HomeHeroCardShape, follow = 0.dp)
            .clip(HomeHeroCardShape)
            .background(colors.artworkPlaceholder, HomeHeroCardShape),
    ) {
        if (resolvedVisiblePainter == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        if (syncCachedPainter != null && loadedCoverPainter == null) {
            Image(
                painter = syncCachedPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (coverPainter != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (resolvedVisiblePainter != null) {
            HomeHeroAlbumCardBottomBlurBackdrop(
                painter = resolvedVisiblePainter,
                blurEffect = bottomBlurEffect,
                modifier = Modifier.fillMaxSize(),
            )
        }

        HomeHeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            playContentDescription = stringResource(R.string.bm_home_play_playlist_a11y),
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HomeHeroGenericArtworkCard(
    coverRequest: SubsonicCoverRequest?,
    testTag: String,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    playContentDescription: String,
    onClick: () -> Unit,
    onPlayClick: (() -> Unit)?,
    onLongPress: ((Float, Rect) -> Unit)?,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val zoomController = LocalAlbumZoomController.current
    val cacheKey = coverRequest?.stableCacheKey
    val syncCacheHit = remember(context, cacheKey) {
        coverRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val syncCachedPainter = remember(context, syncCacheHit) {
        syncCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val isExactHit = syncCacheHit?.isExactTier == true && syncCachedPainter != null
    val imageRequest = remember(context, cacheKey, isExactHit, syncCachedPainter != null) {
        if (isExactHit) {
            null
        } else {
            coverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (syncCachedPainter != null) 0 else NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS,
            )
        }
    }
    var loadedCoverPainter by remember(cacheKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = if (imageRequest != null) {
        rememberAsyncImagePainter(
            model = imageRequest,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                loadedCoverPainter = state.painter
                zoomController?.registerSourceCoverPainter(sourceKey, state.painter)
            },
            onError = {
                loadedCoverPainter = null
                if (syncCachedPainter == null) {
                    zoomController?.registerSourceCoverPainter(sourceKey, null)
                }
            },
        )
    } else {
        null
    }
    val resolvedVisiblePainter = loadedCoverPainter ?: syncCachedPainter
    LaunchedEffect(zoomController, sourceKey, resolvedVisiblePainter) {
        if (resolvedVisiblePainter != null) {
            zoomController?.registerSourceCoverPainter(sourceKey, resolvedVisiblePainter)
        }
    }
    val tapModifier = if (onLongPress != null) {
        Modifier.amContextMenuAnchorTrigger(
            onTap = onClick,
            anchorId = sourceKey,
            onOpenMenu = onLongPress,
        )
    } else {
        val interaction = remember { MutableInteractionSource() }
        Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
        )
    }
    Box(
        modifier = Modifier
            .width(HOME_HERO_CARD_WIDTH_DP.dp)
            .height(HOME_HERO_CARD_HEIGHT_DP.dp)
            .testTag(testTag)
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .then(tapModifier)
            .weiloCardPressFeedback(shape = HomeHeroCardShape, follow = 0.dp)
            .clip(HomeHeroCardShape)
            .background(colors.artworkPlaceholder, HomeHeroCardShape),
    ) {
        if (resolvedVisiblePainter == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        if (syncCachedPainter != null && loadedCoverPainter == null) {
            Image(
                painter = syncCachedPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (coverPainter != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (resolvedVisiblePainter != null) {
            HomeHeroAlbumCardBottomBlurBackdrop(
                painter = resolvedVisiblePainter,
                blurEffect = bottomBlurEffect,
                modifier = Modifier.fillMaxSize(),
            )
        }
        HomeHeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = onPlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            playContentDescription = playContentDescription,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HomeDailyRecommendationsHeroCard(
    leadSong: Song?,
    eyebrow: String,
    title: String,
    subtitle: String,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onPlayClick: (() -> Unit)? = null,
    openClickLabel: String = stringResource(R.string.daily_recommendations_open),
    playContentDescription: String = stringResource(R.string.daily_recommendations_play_label),
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val coverRequest = remember(leadSong?.serverId, leadSong?.coverArtId) {
        leadSong?.let { SubsonicCoverRequest.from(it, CoverArtTier.DETAIL_640) }
    }
    val stableKey = coverRequest?.stableCacheKey
    val syncCacheHit = remember(context, stableKey) {
        coverRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val syncCachedPainter = remember(context, syncCacheHit) {
        syncCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val isExactHit = syncCacheHit?.isExactTier == true && syncCachedPainter != null
    val imageRequest = remember(context, stableKey, isExactHit, syncCachedPainter != null) {
        if (isExactHit) {
            null
        } else {
            coverRequest?.toCoilImageRequest(
                context = context,
                crossfadeMillis = if (syncCachedPainter != null) 0 else NetworkOnlyCrossfadeTransitionFactory.DEFAULT_NETWORK_CROSSFADE_MILLIS,
            )
        }
    }
    var loadedCoverPainter by remember(stableKey) { mutableStateOf<Painter?>(null) }
    val coverPainter = if (imageRequest != null) {
        rememberAsyncImagePainter(
            model = imageRequest,
            contentScale = ContentScale.Crop,
            onSuccess = { state ->
                loadedCoverPainter = state.painter
            },
            onError = {
                loadedCoverPainter = null
            },
        )
    } else {
        null
    }
    val anchorRegistry = LocalAnchorCardRegistry.current
    val editorialOverlay = remember(eyebrow, title, subtitle) {
        AlbumZoomEditorialOverlay(
            genreLabel = eyebrow,
            title = title,
            subtitle = subtitle,
        )
    }
    val editorialPlaceholderBrush = remember(colors.brandPrimary) {
        Brush.verticalGradient(
            colors = listOf(
                colors.brandPrimary.copy(alpha = 0.42f).compositeOver(Color(0xFF1A1A20)),
                colors.brandPrimary.copy(alpha = 0.16f).compositeOver(Color(0xFF141418)),
                Color(0xFF0E0E12),
            ),
        )
    }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val showPlayButtonVisual = onPlayClick != null && leadSong != null
    val effectivePlayClick = onPlayClick.takeIf { enabled && leadSong != null }
    val resolvedVisiblePainter = if (leadSong != null) {
        loadedCoverPainter ?: syncCachedPainter
    } else {
        null
    }
    val resolvedBridgePainter = resolvedVisiblePainter
    LaunchedEffect(
        anchorRegistry,
        resolvedBridgePainter,
        editorialOverlay,
        bottomBlurEffect,
        showPlayButtonVisual,
    ) {
        anchorRegistry?.updatePainter(
            AnchorCardKey.DailyRecommendations,
            resolvedBridgePainter,
            sourceId = "home_daily_recommendations",
        )
        anchorRegistry?.updateHeroBridge(
            AnchorCardKey.DailyRecommendations,
            AnchorHeroBridgeVisual(
                painter = resolvedBridgePainter,
                editorialOverlay = editorialOverlay,
                bottomBlurEffect = bottomBlurEffect,
                showPlayButton = showPlayButtonVisual,
            ),
            sourceId = "home_daily_recommendations",
        )
    }

    Box(
        modifier = modifier
            .width(272.dp)
            .height(320.dp)
            .testTag("daily_recommendations_home_card")
            .anchorCardSource(
                key = AnchorCardKey.DailyRecommendations,
                cornerRadiusDp = AmArtworkRadii.HeroCardDp.dp,
                isHeroCard = true,
                sourceId = "home_daily_recommendations",
            )
            .weiloCardPressFeedback(shape = HomeHeroCardShape, enabled = enabled)
            .clip(HomeHeroCardShape)
            .background(editorialPlaceholderBrush, HomeHeroCardShape)
            .clickable(
                interactionSource = cardInteractionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = openClickLabel,
                onClick = {
                    anchorRegistry?.selectSourceForNextTransition(
                        AnchorCardKey.DailyRecommendations,
                        "home_daily_recommendations",
                    )
                    onOpen()
                },
            ),
    ) {
        if (resolvedVisiblePainter == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 52.dp)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(placeholderIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.42f)),
                    modifier = Modifier.size(54.dp),
                )
            }
        }
        if (syncCachedPainter != null && loadedCoverPainter == null) {
            Image(
                painter = syncCachedPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (coverPainter != null) {
            Image(
                painter = coverPainter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (resolvedVisiblePainter != null) {
            HomeHeroAlbumCardBottomBlurBackdrop(
                painter = resolvedVisiblePainter,
                blurEffect = bottomBlurEffect,
                modifier = Modifier.fillMaxSize(),
            )
        }

        HomeHeroAlbumCardEditorialOverlay(
            overlay = editorialOverlay,
            onPlayClick = effectivePlayClick,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            showPlayButton = showPlayButtonVisual,
            playContentDescription = playContentDescription,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
internal fun HomeHeroAlbumCardEditorialOverlay(
    overlay: AlbumZoomEditorialOverlay,
    modifier: Modifier = Modifier,
    onPlayClick: (() -> Unit)? = null,
    hasBlurBackdrop: Boolean = false,
    showPlayButton: Boolean = true,
    playContentDescription: String = stringResource(R.string.bm_home_play_album_a11y),
) {
    val typography = AmTheme.typography
    val genreStyle = remember(typography) {
        typography.badgeMicro.copy(color = Color.White.copy(alpha = 0.72f))
    }
    val titleStyle = remember(typography) {
        typography.title3.copy(color = Color.White)
    }
    val subtitleStyle = remember(typography) {
        typography.subhead.copy(color = Color.White.copy(alpha = 0.78f))
    }
    val scrimBrush = if (hasBlurBackdrop) {
        HeroEditorialScrimBrushWithBlur
    } else {
        HeroEditorialScrimBrushNoBlur
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(scrimBrush)
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
            ) {
                if (overlay.genreLabel.isNotBlank()) {
                    BasicText(
                        text = overlay.genreLabel,
                        style = genreStyle,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                }
                BasicText(
                    text = overlay.title,
                    style = titleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    text = overlay.subtitle,
                    style = subtitleStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showPlayButton) {
                Spacer(modifier = Modifier.width(10.dp))
                if (onPlayClick != null) {
                    LiquidGlassCircleButton(
                        onClick = onPlayClick,
                        contentDescription = playContentDescription,
                        size = 36.dp,
                        style = LiquidGlassStyle.ON_ARTWORK,
                        tintColor = Color.White.copy(alpha = 0.22f),
                        backdrop = null,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                } else {
                    val env = LocalLiquidGlassEnvironment.current
                    val glassPalette = LocalLiquidGlassPalette.current
                    val highlightTuning = LocalLiquidGlassTuning.current.pressHighlight
                    val buttonTints = remember(glassPalette, env.isDark, env.defaultBrandAccent) {
                        resolveDynamicButtonTints(
                            style = LiquidGlassStyle.ON_ARTWORK,
                            tintColor = Color.White.copy(alpha = 0.22f),
                            palette = glassPalette,
                            isDark = env.isDark,
                            defaultBrandAccent = env.defaultBrandAccent,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .drawWithContent {
                                if (buttonTints.secondaryScrim.alpha > 0.001f) {
                                    drawRect(color = buttonTints.secondaryScrim)
                                }
                                drawRect(color = buttonTints.primaryFill)
                                drawContent()
                                drawDualContrastGlassContour(
                                    shape = CircleShape,
                                    isLightSurface = false,
                                    edgeBoost = 0f,
                                    tuning = highlightTuning,
                                    lightSurfaceWeight = 0f,
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = rememberVectorPainter(AmIcons.Play),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(Color.White),
                            modifier = Modifier
                                .size(15.dp)
                                .offset(x = 1.dp),
                        )
                    }
                }
            }
        }
    }
}
