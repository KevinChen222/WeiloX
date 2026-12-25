package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import coil3.compose.asPainter
import coil3.compose.rememberAsyncImagePainter
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.NetworkOnlyCrossfadeTransitionFactory
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.LocalAlbumZoomController
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork

@Composable
internal fun HomeHeroAlbumCard(
    album: Album,
    editorialOverlay: AlbumZoomEditorialOverlay,
    bottomBlurEffect: RenderEffect?,
    placeholderIcon: ImageVector,
    sourceKey: String,
    boundsRef: AlbumTileBoundsRef,
    onClick: () -> Unit,
    onLongPress: (Float, Rect, Rect, Float) -> Unit,
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val zoomController = LocalAlbumZoomController.current
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.portraitCardShape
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
    val handleLongPress: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        val resting = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
        val liftedScale = anticipationState.currentScale
        onLongPress(anchorY, resting, computeAnticipationLiftedBounds(resting, liftedScale), liftedScale)
    }
    Box(
        modifier = Modifier
            .width(metrics.portraitWidth)
            .height(metrics.portraitHeight)
            .automationTarget(
                id = "home.hero.card",
                type = AutomationTargetType.ALBUM_CARD,
                label = album.title,
                dataId = album.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = onClick,
                onLongClick = { handleLongPress(0.45f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) },
            )
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .amContextMenuAnchorTrigger(
                onTap = onClick,
                anchorId = sourceKey,
                anticipationState = anticipationState,
                onOpenMenu = handleLongPress,
            )
            .liquidMenuPressAnticipation(state = anticipationState, shape = cardShape, isDarkSurface = colors.isDark)
            .clip(cardShape)
            .background(colors.artworkPlaceholder, cardShape),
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
            onPlayClick = null,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            showPlayButton = false,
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
    onClick: () -> Unit,
    onLongPress: ((Float, Rect, Rect, Float) -> Unit)?,
    metrics: HomeResponsiveMetrics = HomeResponsiveMetrics.Reference420,
    dataId: String? = null,
    occurrence: Int? = null,
) {
    val colors = AmTheme.colors
    val context = LocalContext.current
    val zoomController = LocalAlbumZoomController.current
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.portraitCardShape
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
    val handleLongPress: ((Float, Rect) -> Unit)? = onLongPress?.let { handler ->
        { anchorY, anchorBounds ->
            val resting = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
            val liftedScale = anticipationState.currentScale
            handler(anchorY, resting, computeAnticipationLiftedBounds(resting, liftedScale), liftedScale)
        }
    }
    val tapModifier = if (handleLongPress != null) {
        Modifier.amContextMenuAnchorTrigger(
            onTap = onClick,
            anchorId = sourceKey,
            anticipationState = anticipationState,
            onOpenMenu = handleLongPress,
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
            .width(metrics.portraitWidth)
            .height(metrics.portraitHeight)
            .testTag(testTag)
            .automationTarget(
                id = "home.hero.card",
                type = AutomationTargetType.ALBUM_CARD,
                label = editorialOverlay.title,
                dataId = dataId,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = onClick,
                onLongClick = handleLongPress?.let { trigger ->
                    { trigger(0.45f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) }
                },
            )
            .albumZoomSourceArtwork(sourceKey = sourceKey, boundsRef = boundsRef)
            .then(tapModifier)
            .liquidMenuPressAnticipation(state = anticipationState, shape = cardShape, isDarkSurface = colors.isDark)
            .clip(cardShape)
            .background(colors.artworkPlaceholder, cardShape),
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
            onPlayClick = null,
            hasBlurBackdrop = bottomBlurEffect != null && resolvedVisiblePainter != null,
            showPlayButton = false,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
