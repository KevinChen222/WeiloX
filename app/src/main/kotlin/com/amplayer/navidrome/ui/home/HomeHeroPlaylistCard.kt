package com.amplayer.navidrome.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.contextmenu.amContextMenuAnchorTrigger
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.NetworkOnlyCrossfadeTransitionFactory
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.liquidmenu.computeAnticipationLiftedBounds
import com.amplayer.navidrome.core.liquidmenu.liquidMenuPressAnticipation
import com.amplayer.navidrome.core.liquidmenu.rememberLiquidMenuPressAnticipationState
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.ui.common.LocalCustomArtworkState
import com.amplayer.navidrome.ui.common.resolveCachedPlaylistCoverPainter
import com.amplayer.navidrome.ui.common.resolvePlaylistCoverSignature
import com.amplayer.navidrome.ui.navigation.AlbumTileBoundsRef
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import com.amplayer.navidrome.ui.navigation.AnchorCardKey
import com.amplayer.navidrome.ui.navigation.AnchorHeroBridgeVisual
import com.amplayer.navidrome.ui.navigation.LocalAnchorCardRegistry
import com.amplayer.navidrome.ui.navigation.albumZoomSourceArtwork
import com.amplayer.navidrome.ui.navigation.anchorCardSource
import java.io.File

@Composable
internal fun HomeHeroPlaylistCard(
    playlist: Playlist,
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
    val anchorRegistry = LocalAnchorCardRegistry.current
    val anticipationState = rememberLiquidMenuPressAnticipationState()
    val cardShape = metrics.portraitCardShape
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
                showPlayButton = false,
            ),
            sourceId = sourceKey,
        )
    }

    val resolvedVisiblePainter = loadedCoverPainter ?: syncCachedPainter
    val handleLongPress: (Float, Rect) -> Unit = { anchorY, anchorBounds ->
        anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
        val resting = boundsRef.currentUnclippedBoundsInRoot() ?: anchorBounds
        val liftedScale = anticipationState.currentScale
        onLongPress(anchorY, resting, computeAnticipationLiftedBounds(resting, liftedScale), liftedScale)
    }
    Box(
        modifier = Modifier
            .width(metrics.portraitWidth)
            .height(metrics.portraitHeight)
            .testTag("hero_playlist_${playlist.id}")
            .automationTarget(
                id = "home.hero.card",
                type = AutomationTargetType.ALBUM_CARD,
                label = playlist.name,
                dataId = playlist.id,
                entryId = sourceKey,
                occurrence = occurrence,
                onClick = {
                    anchorRegistry?.selectSourceForNextTransition(anchorKey, sourceKey)
                    onClick()
                },
                onLongClick = { handleLongPress(0.45f, boundsRef.currentUnclippedBoundsInRoot() ?: Rect.Zero) },
            )
            .anchorCardSource(
                key = anchorKey,
                cornerRadiusDp = metrics.portraitCornerRadiusDp.dp,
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
            playContentDescription = stringResource(R.string.bm_home_play_playlist_a11y),
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
