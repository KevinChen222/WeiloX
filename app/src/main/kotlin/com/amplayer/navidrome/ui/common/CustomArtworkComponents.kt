package com.amplayer.navidrome.ui.common

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.cachedHeroPreview
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHitForCandidates
import com.amplayer.navidrome.core.designsystem.mochi.LocalWeiloToastController
import com.amplayer.navidrome.core.designsystem.theme.AmArtworkRadii
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.cachedMochiRoundedRectangle
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.CustomArtworkState
import com.amplayer.navidrome.ui.CustomArtworkFeedbackMessage
import java.io.File
import kotlinx.coroutines.flow.Flow

@Stable
interface CustomArtworkController {
    fun importPlaylistCover(serverId: ServerId, playlistId: String, uri: Uri)
    fun resetPlaylistCover(serverId: ServerId, playlistId: String)
    fun importArtistImage(serverId: ServerId, artistId: String, uri: Uri)
    fun resetArtistImage(serverId: ServerId, artistId: String)
}

internal val LocalCustomArtworkState = compositionLocalOf { CustomArtworkState() }

internal val LocalCustomArtworkController = staticCompositionLocalOf<CustomArtworkController?> { null }

internal val LocalWritablePlaylistIdsObserver =
    staticCompositionLocalOf<((ServerId) -> Flow<Set<String>>?)?> { null }

/**
 * Determines whether a playlist is user-created / editable and eligible for a custom cover.
 *
 * Allows:
 * - All app-created device playlists (`device-playlist:*`), whether under a local folder library
 *   or an online server.
 * - Online Subsonic/Navidrome playlists owned by the signed-in user that are neither smart nor
 *   read-only (matching [com.amplayer.navidrome.core.database.LibraryRepository.observeWritablePlaylists]).
 *
 * Excludes:
 * - Scanned local `.m3u` read-only playlists.
 * - Smart playlists, read-only playlists, and online playlists owned by other users.
 */
internal object PlaylistCustomCoverPolicy {
    fun canCustomizeCover(
        playlist: Playlist,
        writablePlaylistIds: Set<String>?,
        activeServer: ServerConfig? = null,
    ): Boolean {
        if (playlist.isDevicePlaylist) return true
        if (playlist.serverId.isLocalFolderId) return false
        if (playlist.isSmart || playlist.isReadOnly) return false
        if (writablePlaylistIds != null) {
            return playlist.id in writablePlaylistIds
        }
        val server = activeServer?.takeIf { it.id == playlist.serverId && !it.isLocalFolder }
            ?: return false
        return server.authMode == AuthMode.SUBSONIC_TOKEN_SALT &&
            !playlist.owner.isNullOrBlank() &&
            playlist.owner == server.username
    }
}

@Composable
internal fun rememberWritablePlaylistIds(serverId: ServerId?): Set<String>? {
    val observer = LocalWritablePlaylistIdsObserver.current
    val flow = remember(observer, serverId) {
        if (observer != null && serverId != null) observer(serverId) else null
    }
    return if (flow != null) {
        flow.collectAsStateWithLifecycle(initialValue = null).value
    } else {
        null
    }
}

/**
 * Launches the system photo picker (`PickVisualMedia(ImageOnly)`) with re-entrancy guarding and
 * localized error notice fallback when no picker activity or permission is available.
 */
@Composable
internal fun rememberCustomImagePicker(
    onImagePicked: (Uri) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val toastController = LocalWeiloToastController.current
    val latestOnImagePicked by rememberUpdatedState(onImagePicked)
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        pickerOpen = false
        if (uri != null) {
            latestOnImagePicked(uri)
        }
    }
    return remember(context, toastController, launcher) {
        {
            if (!pickerOpen) {
                pickerOpen = true
                try {
                    launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    pickerOpen = false
                    toastController.showError(
                        context.getString(R.string.custom_artwork_picker_unavailable),
                    )
                } catch (_: SecurityException) {
                    pickerOpen = false
                    toastController.showError(
                        context.getString(R.string.custom_artwork_picker_no_permission),
                    )
                }
            }
        }
    }
}

/**
 * `:app`-level wrapper around [AmCoverArtwork] that displays a local custom image override when
 * present and falls back seamlessly to [AmCoverArtwork] if no override is configured or if the
 * local file is missing/unreadable.
 */
@Composable
fun CustomOverrideArtwork(
    customFilePath: String?,
    fallbackRequest: SubsonicCoverRequest?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AmArtworkRadii.GridCardDp.dp,
    shape: Shape = cachedMochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    retainPreviousOnRequestChange: Boolean = false,
    initialPainter: Painter? = null,
    cacheKeyTag: String = "default",
    placeholderCacheKeyTag: String? = null,
    onPainterLoaded: ((Painter?) -> Unit)? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val cleanPath = customFilePath?.takeIf { it.isNotBlank() }
    var customFailed by remember(cleanPath) { mutableStateOf(false) }

    if (cleanPath == null || customFailed) {
        AmCoverArtwork(
            request = fallbackRequest,
            contentDescription = contentDescription,
            modifier = modifier,
            cornerRadius = cornerRadius,
            shape = shape,
            placeholderColor = placeholderColor,
            borderColor = borderColor,
            enforceSquare = enforceSquare,
            deferColdLoad = deferColdLoad,
            retainPreviousOnRequestChange = retainPreviousOnRequestChange,
            initialPainter = initialPainter,
            onPainterLoaded = onPainterLoaded,
            placeholderContent = placeholderContent,
        )
        return
    }

    val context = LocalContext.current
    val cacheKey = remember(cacheKeyTag, cleanPath) { "custom_artwork:$cacheKeyTag:$cleanPath" }
    val candidateKeys = remember(cacheKeyTag, placeholderCacheKeyTag, cleanPath) {
        buildList {
            add("custom_artwork:$cacheKeyTag:$cleanPath")
            placeholderCacheKeyTag?.takeIf { it.isNotBlank() }?.let { tag ->
                val key = "custom_artwork:$tag:$cleanPath"
                if (key !in this) add(key)
            }
            for (tier in listOf(CoverArtTier.DETAIL_640, CoverArtTier.GRID_400, CoverArtTier.THUMBNAIL_240)) {
                val key = "custom_artwork:${tier.name}:$cleanPath"
                if (key !in this) add(key)
            }
        }
    }
    val syncCacheHit = remember(context, candidateKeys) {
        runCatching {
            resolveMemoryCacheHitForCandidates(
                memoryCache = SingletonImageLoader.get(context).memoryCache,
                candidateKeys = candidateKeys,
                exactKey = cacheKey,
            )
        }.getOrNull()
    }
    val syncCachedPainter = remember(context, syncCacheHit) {
        syncCacheHit?.image?.let { img -> runCatching { img.asPainter(context) }.getOrNull() }
    }
    val isExactMemoryHit = syncCacheHit?.isExactTier == true && syncCachedPainter != null
    val backingPainter = syncCachedPainter ?: initialPainter
    var loadedCustomPainter by remember(context, cacheKey) { mutableStateOf<Painter?>(null) }

    // Latch once loading has been permitted for this image so a subsequent outgoing transition
    // (`deferColdLoad: false -> true`) never unmounts an already-loaded AsyncImage on Close Frame 0.
    var hasInitiatedLoad by remember(context, cacheKey) {
        mutableStateOf(!isExactMemoryHit && !deferColdLoad)
    }
    if (!hasInitiatedLoad && !isExactMemoryHit && !deferColdLoad) {
        hasInitiatedLoad = true
    }
    val shouldLoadImage = !isExactMemoryHit && hasInitiatedLoad
    val placeholderKey = syncCacheHit
        ?.takeUnless { it.isExactTier }
        ?.key
        ?.key
        ?: placeholderCacheKeyTag?.let { "custom_artwork:$it:$cleanPath" }
    val imageRequest = remember(context, cleanPath, cacheKey, placeholderKey, shouldLoadImage, backingPainter != null) {
        if (!shouldLoadImage) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(File(cleanPath))
                .memoryCacheKey(cacheKey)
                .apply {
                    if (backingPainter == null && placeholderKey != null && placeholderKey != cacheKey) {
                        placeholderMemoryCacheKey(placeholderKey)
                    }
                }
                .crossfade(0)
                .build()
        }
    }

    val currentVisiblePainter = loadedCustomPainter ?: backingPainter
    val lastReportedRef = remember { arrayOfNulls<Painter>(1) }
    val hasReportedRef = remember { BooleanArray(1) }
    if (onPainterLoaded != null) {
        SideEffect {
            if (!hasReportedRef[0] || lastReportedRef[0] !== currentVisiblePainter) {
                hasReportedRef[0] = true
                lastReportedRef[0] = currentVisiblePainter
                onPainterLoaded(currentVisiblePainter)
            }
        }
    }

    val resolvedShape = remember(shape) { shape.toHardwareClipShape() }

    Box(
        modifier = (if (enforceSquare) modifier.aspectRatio(1f) else modifier)
            .clip(resolvedShape)
            .background(placeholderColor)
            .drawWithCache {
                val stroke = Stroke(width = 1.dp.toPx())
                val outline = resolvedShape.createOutline(size, layoutDirection, this)
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = stroke,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val showPlaceholder = !isExactMemoryHit && backingPainter == null && loadedCustomPainter == null
        if (showPlaceholder && placeholderContent != null) {
            placeholderContent()
        }
        if (isExactMemoryHit && syncCachedPainter != null) {
            Image(
                painter = syncCachedPainter,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            if (backingPainter != null && loadedCustomPainter == null) {
                Image(
                    painter = backingPainter,
                    contentDescription = if (imageRequest == null) contentDescription else null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onSuccess = { state ->
                        loadedCustomPainter = state.painter
                        if (onPainterLoaded != null && lastReportedRef[0] !== state.painter) {
                            hasReportedRef[0] = true
                            lastReportedRef[0] = state.painter
                            onPainterLoaded(state.painter)
                        }
                    },
                    onError = {
                        loadedCustomPainter = null
                        customFailed = true
                        if (onPainterLoaded != null && lastReportedRef[0] != null) {
                            hasReportedRef[0] = true
                            lastReportedRef[0] = null
                            onPainterLoaded(null)
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun PlaylistCoverArtwork(
    playlist: Playlist,
    tier: CoverArtTier,
    modifier: Modifier = Modifier,
    contentDescription: String? = playlist.name,
    cornerRadius: Dp = AmArtworkRadii.GridCardDp.dp,
    shape: Shape = cachedMochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    retainPreviousOnRequestChange: Boolean = false,
    initialPainter: Painter? = null,
    onPainterLoaded: ((Painter?) -> Unit)? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val customPath = LocalCustomArtworkState.current.playlistCoverPath(playlist.serverId, playlist.id)
    val fallbackRequest = remember(playlist.serverId, playlist.coverArtId, tier) {
        SubsonicCoverRequest.from(playlist, tier)
    }
    val customPlaceholderTag = if (tier == CoverArtTier.DETAIL_640 && !customPath.isNullOrBlank()) {
        val context = LocalContext.current
        remember(context, customPath) {
            val cache = runCatching { SingletonImageLoader.get(context).memoryCache }.getOrNull()
            val gridKey = "custom_artwork:${CoverArtTier.GRID_400.name}:$customPath"
            val hit = resolveMemoryCacheHitForCandidates(
                memoryCache = cache,
                candidateKeys = listOf(gridKey, "custom_artwork:${CoverArtTier.THUMBNAIL_240.name}:$customPath"),
                exactKey = gridKey,
            )
            when {
                hit?.key?.key == gridKey -> CoverArtTier.GRID_400.name
                else -> CoverArtTier.THUMBNAIL_240.name
            }
        }
    } else if (tier == CoverArtTier.DETAIL_640) {
        CoverArtTier.THUMBNAIL_240.name
    } else {
        null
    }
    CustomOverrideArtwork(
        customFilePath = customPath,
        fallbackRequest = fallbackRequest,
        contentDescription = contentDescription,
        modifier = modifier,
        cornerRadius = cornerRadius,
        shape = shape,
        placeholderColor = placeholderColor,
        borderColor = borderColor,
        enforceSquare = enforceSquare,
        deferColdLoad = deferColdLoad,
        retainPreviousOnRequestChange = retainPreviousOnRequestChange,
        initialPainter = initialPainter,
        cacheKeyTag = tier.name,
        placeholderCacheKeyTag = customPlaceholderTag,
        onPainterLoaded = onPainterLoaded,
        placeholderContent = placeholderContent,
    )
}

@Composable
fun ArtistAvatarArtwork(
    artist: Artist,
    tier: CoverArtTier,
    modifier: Modifier = Modifier,
    contentDescription: String? = artist.name,
    cornerRadius: Dp = AmArtworkRadii.GridCardDp.dp,
    shape: Shape = cachedMochiRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    retainPreviousOnRequestChange: Boolean = false,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val customPath = LocalCustomArtworkState.current.artistImagePath(artist.serverId, artist.id)
    val fallbackRequest = remember(artist.serverId, artist.coverArtId, tier) {
        artist.coverArtId?.let { SubsonicCoverRequest(artist.serverId, it, tier) }
    }
    CustomOverrideArtwork(
        customFilePath = customPath,
        fallbackRequest = fallbackRequest,
        contentDescription = contentDescription,
        modifier = modifier,
        cornerRadius = cornerRadius,
        shape = shape,
        placeholderColor = placeholderColor,
        borderColor = borderColor,
        enforceSquare = enforceSquare,
        deferColdLoad = deferColdLoad,
        retainPreviousOnRequestChange = retainPreviousOnRequestChange,
        cacheKeyTag = tier.name,
        placeholderCacheKeyTag = if (tier == CoverArtTier.DETAIL_640) CoverArtTier.THUMBNAIL_240.name else null,
        placeholderContent = placeholderContent,
    )
}

/**
 * Normalized cover identity shared between source cards and [PlaylistDetailScreen] so the
 * anchor transition host can detect whether the home card cover matches the expanded detail cover.
 */
internal fun resolvePlaylistCoverSignature(
    playlist: Playlist,
    customCoverPath: String?,
): String {
    val cleanCustom = customCoverPath?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanCustom != null) return "custom:$cleanCustom"
    val req = SubsonicCoverRequest.from(playlist, CoverArtTier.DETAIL_640) ?: return ""
    return "art:${req.artworkIdentityKey}"
}

/**
 * Synchronously resolves a standalone decoded [Painter] from Coil's memory cache for a playlist
 * card so anchor transitions never rely on an [coil3.compose.AsyncImagePainter] that gets forgotten
 * when the source screen unmounts.
 */
internal fun resolveCachedPlaylistCoverPainter(
    context: Context,
    playlist: Playlist,
    customCoverPath: String?,
    preferredTier: CoverArtTier,
): Painter? {
    val cache = runCatching { SingletonImageLoader.get(context).memoryCache }.getOrNull() ?: return null
    val cleanCustom = customCoverPath?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanCustom != null) {
        val candidates = listOf(
            preferredTier,
            CoverArtTier.DETAIL_640,
            CoverArtTier.GRID_400,
            CoverArtTier.THUMBNAIL_240,
        ).distinct().map { "custom_artwork:${it.name}:$cleanCustom" }
        val hit = resolveMemoryCacheHitForCandidates(
            memoryCache = cache,
            candidateKeys = candidates,
            exactKey = candidates.firstOrNull(),
        )
        return hit?.image?.let { runCatching { it.asPainter(context) }.getOrNull() }
    }
    val req = SubsonicCoverRequest.from(playlist, preferredTier) ?: return null
    return runCatching { req.cachedHeroPreview(cache)?.asPainter(context) }.getOrNull()
}

@StringRes
internal fun CustomArtworkFeedbackMessage.toStringRes(): Int = when (this) {
    CustomArtworkFeedbackMessage.PLAYLIST_COVER_APPLIED -> R.string.custom_playlist_cover_applied
    CustomArtworkFeedbackMessage.PLAYLIST_COVER_RESET -> R.string.custom_playlist_cover_reset
    CustomArtworkFeedbackMessage.ARTIST_PHOTO_APPLIED -> R.string.custom_artist_photo_applied
    CustomArtworkFeedbackMessage.ARTIST_PHOTO_RESET -> R.string.custom_artist_photo_reset
    CustomArtworkFeedbackMessage.ERROR_UNSUPPORTED_URI -> R.string.custom_artwork_error_unsupported_uri
    CustomArtworkFeedbackMessage.ERROR_UNREADABLE -> R.string.custom_artwork_error_unreadable
    CustomArtworkFeedbackMessage.ERROR_EMPTY -> R.string.custom_artwork_error_empty
    CustomArtworkFeedbackMessage.ERROR_TOO_LARGE -> R.string.custom_artwork_error_too_large
    CustomArtworkFeedbackMessage.ERROR_INVALID_DIMENSIONS -> R.string.custom_artwork_error_invalid_dimensions
    CustomArtworkFeedbackMessage.ERROR_DECODE_FAILED -> R.string.custom_artwork_error_decode_failed
    CustomArtworkFeedbackMessage.ERROR_NO_PERMISSION -> R.string.custom_artwork_error_no_permission
    CustomArtworkFeedbackMessage.ERROR_PLAYLIST_IMPORT_FAILED -> R.string.custom_artwork_error_playlist_import_failed
    CustomArtworkFeedbackMessage.ERROR_PLAYLIST_RESET_FAILED -> R.string.custom_artwork_error_playlist_reset_failed
    CustomArtworkFeedbackMessage.ERROR_ARTIST_IMPORT_FAILED -> R.string.custom_artwork_error_artist_import_failed
    CustomArtworkFeedbackMessage.ERROR_ARTIST_RESET_FAILED -> R.string.custom_artwork_error_artist_reset_failed
}
