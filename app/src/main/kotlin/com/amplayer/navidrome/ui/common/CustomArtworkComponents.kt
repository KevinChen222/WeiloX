package com.amplayer.navidrome.ui.common

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.cover.AmCoverArtwork
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.CustomArtworkState
import com.amplayer.navidrome.ui.CustomArtworkFeedbackMessage
import com.kyant.capsule.ContinuousRoundedRectangle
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
 * localized error Toast fallback when no picker activity or permission is available.
 */
@Composable
internal fun rememberCustomImagePicker(
    onImagePicked: (Uri) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val latestOnImagePicked by rememberUpdatedState(onImagePicked)
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        pickerOpen = false
        if (uri != null) {
            latestOnImagePicked(uri)
        }
    }
    return remember(context, launcher) {
        {
            if (!pickerOpen) {
                pickerOpen = true
                try {
                    launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                } catch (_: ActivityNotFoundException) {
                    pickerOpen = false
                    Toast.makeText(
                        context,
                        context.getString(R.string.custom_artwork_picker_unavailable),
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (_: SecurityException) {
                    pickerOpen = false
                    Toast.makeText(
                        context,
                        context.getString(R.string.custom_artwork_picker_no_permission),
                        Toast.LENGTH_SHORT,
                    ).show()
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
    cornerRadius: Dp = 10.dp,
    shape: Shape = ContinuousRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    cacheKeyTag: String = "default",
    placeholderCacheKeyTag: String? = null,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val cleanPath = customFilePath?.takeIf { it.isNotBlank() }
    var customFailed by remember(cleanPath) { mutableStateOf(false) }
    var customLoaded by remember(cleanPath) { mutableStateOf(false) }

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
            placeholderContent = placeholderContent,
        )
        return
    }

    val context = LocalContext.current
    val cacheKey = remember(cacheKeyTag, cleanPath) { "custom_artwork:$cacheKeyTag:$cleanPath" }
    val placeholderKey = remember(placeholderCacheKeyTag, cleanPath) {
        placeholderCacheKeyTag?.let { "custom_artwork:$it:$cleanPath" }
    }
    val isMemoryCached = remember(context, cacheKey) {
        runCatching {
            SingletonImageLoader.get(context).memoryCache
                ?.get(MemoryCache.Key(cacheKey)) != null
        }.getOrDefault(false)
    }
    val shouldLoadImage = !deferColdLoad || isMemoryCached
    val imageRequest = remember(context, cleanPath, cacheKey, placeholderKey, shouldLoadImage) {
        if (!shouldLoadImage) {
            null
        } else {
            ImageRequest.Builder(context)
                .data(File(cleanPath))
                .memoryCacheKey(cacheKey)
                .apply {
                    if (placeholderKey != null && placeholderKey != cacheKey) {
                        placeholderMemoryCacheKey(placeholderKey)
                    }
                }
                .crossfade(0)
                .build()
        }
    }

    val effectiveShape = remember(shape) {
        if (shape is ContinuousRoundedRectangle) {
            RoundedCornerShape(
                topStart = shape.topStart,
                topEnd = shape.topEnd,
                bottomEnd = shape.bottomEnd,
                bottomStart = shape.bottomStart,
            )
        } else {
            shape
        }
    }

    Box(
        modifier = (if (enforceSquare) modifier.aspectRatio(1f) else modifier)
            .clip(effectiveShape)
            .background(placeholderColor)
            .drawWithCache {
                val stroke = Stroke(width = 1.dp.toPx())
                if (effectiveShape is RoundedCornerShape) {
                    val crPx = effectiveShape.topStart.toPx(size, this)
                        .coerceIn(0f, size.minDimension * 0.5f)
                    val corner = CornerRadius(crPx, crPx)
                    onDrawWithContent {
                        drawContent()
                        drawRoundRect(
                            color = borderColor,
                            cornerRadius = corner,
                            style = stroke,
                        )
                    }
                } else {
                    val outline = effectiveShape.createOutline(size, layoutDirection, this)
                    onDrawWithContent {
                        drawContent()
                        drawOutline(
                            outline = outline,
                            color = borderColor,
                            style = stroke,
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (!customLoaded && placeholderContent != null) {
            placeholderContent()
        }
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { customLoaded = true },
                onError = {
                    customLoaded = false
                    customFailed = true
                },
            )
        }
    }
}

@Composable
fun PlaylistCoverArtwork(
    playlist: Playlist,
    tier: CoverArtTier,
    modifier: Modifier = Modifier,
    contentDescription: String? = playlist.name,
    cornerRadius: Dp = 10.dp,
    shape: Shape = ContinuousRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val customPath = LocalCustomArtworkState.current.playlistCoverPath(playlist.serverId, playlist.id)
    val fallbackRequest = remember(playlist.serverId, playlist.coverArtId, tier) {
        playlist.coverArtId?.let { SubsonicCoverRequest(playlist.serverId, it, tier) }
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
        cacheKeyTag = tier.name,
        placeholderCacheKeyTag = if (tier == CoverArtTier.DETAIL_640) CoverArtTier.THUMBNAIL_240.name else null,
        placeholderContent = placeholderContent,
    )
}

@Composable
fun ArtistAvatarArtwork(
    artist: Artist,
    tier: CoverArtTier,
    modifier: Modifier = Modifier,
    contentDescription: String? = artist.name,
    cornerRadius: Dp = 10.dp,
    shape: Shape = ContinuousRoundedRectangle(cornerRadius),
    placeholderColor: Color = AmTheme.colors.artworkPlaceholder,
    borderColor: Color = AmTheme.colors.artworkBorder,
    enforceSquare: Boolean = true,
    deferColdLoad: Boolean = false,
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
        cacheKeyTag = tier.name,
        placeholderCacheKeyTag = if (tier == CoverArtTier.DETAIL_640) CoverArtTier.THUMBNAIL_240.name else null,
        placeholderContent = placeholderContent,
    )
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

@Immutable
internal object CustomArtworkIcons {
    private val Ink = SolidColor(Color.Black)

    /** SF Symbols `photo` style rounded picture frame with horizon peaks and sun dot. */
    val Photo: ImageVector by lazy {
        ImageVector.Builder(
            name = "CustomArtworkPhoto",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = Ink,
                strokeLineWidth = 2.05f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.6f, 4.4f)
                horizontalLineTo(17.4f)
                arcTo(2.8f, 2.8f, 0f, false, true, 20.2f, 7.2f)
                verticalLineTo(16.8f)
                arcTo(2.8f, 2.8f, 0f, false, true, 17.4f, 19.6f)
                horizontalLineTo(6.6f)
                arcTo(2.8f, 2.8f, 0f, false, true, 3.8f, 16.8f)
                verticalLineTo(7.2f)
                arcTo(2.8f, 2.8f, 0f, false, true, 6.6f, 4.4f)
                close()
                moveTo(4.6f, 16.4f)
                lineTo(9.4f, 11.6f)
                lineTo(13.2f, 15.2f)
                lineTo(15.6f, 12.9f)
                lineTo(19.4f, 16.6f)
            }
            path(fill = Ink) {
                moveTo(16.8f, 8.8f)
                arcTo(1.35f, 1.35f, 0f, true, true, 14.1f, 8.8f)
                arcTo(1.35f, 1.35f, 0f, true, true, 16.8f, 8.8f)
                close()
            }
        }.build()
    }

    /** SF Symbols `arrow.counterclockwise` style icon for resetting to default artwork. */
    val ResetPhoto: ImageVector by lazy {
        ImageVector.Builder(
            name = "CustomArtworkResetPhoto",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = Ink,
                strokeLineWidth = 2.15f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4.6f, 8.8f)
                verticalLineTo(4.6f)
                moveTo(4.6f, 8.8f)
                horizontalLineTo(8.8f)
                moveTo(5.2f, 8.4f)
                arcTo(7.6f, 7.6f, 0f, true, true, 5.4f, 15.6f)
            }
        }.build()
    }
}
