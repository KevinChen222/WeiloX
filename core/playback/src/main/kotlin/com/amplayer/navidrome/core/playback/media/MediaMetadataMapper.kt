package com.amplayer.navidrome.core.playback.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.lyrics.ColorOsLyricInfoFormatter
import com.amplayer.navidrome.core.playback.media.ape.LOCAL_APE_MIME
import com.amplayer.navidrome.core.playback.media.ape.isLocalApe
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URI
import kotlin.math.max

/**
 * Converts domain [Song] / [PlaybackQueueItem] entries to Media3 [MediaItem]s with rich
 * lockscreen / notification [MediaMetadata] and bounded `<= 512x512` artwork byte payloads (M2.12).
 */
@UnstableApi
internal class MediaMetadataMapper(
    private val okHttpClient: OkHttpClient,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    private val coverArtworkCache: CoverArtworkCache,
    private val context: Context? = null,
    private val pluginOkHttpClient: OkHttpClient? = null,
    private val onPluginSongPrepared: ((Song) -> Unit)? = null,
) {

    fun buildMediaItem(
        queueItem: PlaybackQueueItem,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int? = null,
        estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
        artworkBytes: ByteArray? = null,
        artworkUri: String? = null,
        qualityTier: AudioQualityTier? = null,
    ): MediaItem {
        val song = queueItem.song
        val metadata = buildSongMetadata(
            song = song,
            artworkBytes = artworkBytes,
            artworkUri = artworkUri,
        )

        if (song.serverId.isLocalFolderId && !song.path.isNullOrBlank()) {
            val cuePath = LocalCuePlaybackPath.decode(song.path)
            val sourceUri = Uri.parse(cuePath?.sourceUri ?: song.path)
            return MediaItem.Builder()
                .setMediaId(queueItem.queueItemId)
                .setUri(sourceUri)
                .setMediaMetadata(metadata)
                .apply {
                    if (isLocalApe(sourceUri.scheme, sourceUri.path, song.contentType, song.suffix)) {
                        setMimeType(LOCAL_APE_MIME)
                    }
                    cuePath?.let { setClippingConfiguration(it.toClippingConfiguration()) }
                }
                .build()
        }

        val request = buildStreamRequest(
            song = song,
            transcodeProfile = transcodeProfile,
            timeOffsetSec = timeOffsetSec,
            estimateContentLength = estimateContentLength,
            qualityTier = qualityTier,
        )
        val streamUri = PlaybackStreamUri.encode(request)

        val builder = MediaItem.Builder()
            .setMediaId(queueItem.queueItemId)
            .setUri(Uri.parse(streamUri))
            .setTag(PlaybackAudioSourceObservation())
            .setMediaMetadata(metadata)

        if (!request.isOffsetStream) {
            builder.setCustomCacheKey(request.cacheKey)
        }
        return builder.build()
    }

    internal fun buildStreamRequest(
        song: Song,
        transcodeProfile: TranscodeProfile,
        timeOffsetSec: Int? = null,
        estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
        qualityTier: AudioQualityTier? = null,
    ): PlaybackStreamRequest {
        val effectiveQualityTier = if (song.serverId.isPluginId) {
            onPluginSongPrepared?.invoke(song)
            qualityTier ?: AudioQualityTier.HI_RES
        } else {
            qualityTier
        }
        // Plugin streams are keyed by qualityTier and never use Subsonic transcoding profiles;
        // normalize profile to WiFiDefault (`raw:0`) so switching Wi-Fi <-> Cellular hits SimpleCache.
        val effectiveProfile = if (song.serverId.isPluginId) TranscodeProfile.WiFiDefault else transcodeProfile
        return PlaybackStreamRequest(
            serverId = song.serverId,
            songId = song.id,
            transcodeProfile = effectiveProfile,
            timeOffsetSec = timeOffsetSec,
            estimateContentLength = estimateContentLength,
            durationMs = song.durationMs,
            qualityTier = effectiveQualityTier,
        )
    }

    fun buildSongMetadata(
        song: Song,
        artworkBytes: ByteArray? = null,
        artworkUri: String? = null,
        lyricInfoJson: String? = null,
        lyricInfoRevision: Int? = null,
        artistOverride: String? = null,
    ): MediaMetadata {
        val normalizedTitle = song.title.trim().ifEmpty { "Unknown Track" }
        val normalizedArtist = song.displayArtist.trim().ifEmpty { "Unknown Artist" }
        val effectiveArtist = resolveEffectiveArtist(song, artistOverride)
        val normalizedAlbum = song.albumTitle?.trim()?.ifEmpty { null } ?: normalizedArtist
        val effectiveAlbumArtist = resolveEffectiveAlbumArtist(song, artistOverride)

        val extras = Bundle().apply {
            putString(EXTRA_SONG_ID, song.id)
            putString(EXTRA_SERVER_ID, song.serverId.value)
            putBoolean(EXTRA_IS_STARRED, song.isStarred)
            putBoolean(EXTRA_COLOROS_CAPSULE_READY, true)
            song.albumId?.let { putString(EXTRA_ALBUM_ID, it) }
            song.coverArtId?.let { putString(EXTRA_COVER_ART_ID, it) }
            lyricInfoJson?.takeIf { it.isNotBlank() }?.let {
                putString(EXTRA_COLOROS_LYRIC_INFO, it)
            }
        }

        return MediaMetadata.Builder()
            .setTitle(normalizedTitle)
            .setDisplayTitle(normalizedTitle)
            .setSubtitle(effectiveArtist)
            .setArtist(effectiveArtist)
            .setAlbumTitle(normalizedAlbum)
            .setAlbumArtist(effectiveAlbumArtist)
            .setTrackNumber(song.trackNumber)
            .setDiscNumber(song.discNumber)
            .setReleaseYear(song.year)
            .setGenre(song.primaryGenre)
            .setMediaType(resolveMediaType(song))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .apply {
                if (artworkBytes != null && artworkBytes.isNotEmpty()) {
                    setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
                if (!artworkUri.isNullOrBlank()) {
                    setArtworkUri(Uri.parse(artworkUri))
                }
                // Media3 1.11.1's MediaMetadata.equals() ignores Bundle contents in `extras`.
                // `totalDiscCount` participates in equals()/populate() while LegacyConversions
                // omits it from platform MediaMetadata, triggering a single-IPC session refresh
                // whenever `lyricInfo` updates or clears without altering any visible field.
                lyricInfoRevision?.let { setTotalDiscCount(it) }
            }
            .setExtras(extras)
            .build()
    }

    /**
     * Reuses the shared detail cover and encodes it at <= 512x512 for the MediaSession.
     */
    suspend fun fetchBoundedArtworkBytes(song: Song): Pair<ByteArray?, String?> {
        val coverArtId = song.coverArtId?.takeIf { it.isNotBlank() } ?: return null to null

        if (song.serverId.isLocalFolderId) {
            val bytes = try {
                withContext(Dispatchers.IO) {
                    extractLocalArtworkBytes(coverArtId)
                        ?.takeIf { it.size in 1..MAX_LOCAL_ARTWORK_BYTES }
                        ?.let { raw -> downscaleToMaxDimension(raw, MAX_ARTWORK_DIMENSION_PX) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            return bytes to null
        }

        val bytes = try {
            val encoded = coverArtworkCache.load(
                key = CoverArtworkKey(song.serverId, coverArtId, CoverArtworkCache.DETAIL_SIZE_PX),
                client = okHttpClient,
                urlProvider = coverArtUrlProvider,
                album = CoverArtworkAlbum.from(song),
                pluginClient = pluginOkHttpClient,
            ) ?: return null to null
            withContext(Dispatchers.IO) {
                downscaleToMaxDimension(encoded.bytes, MAX_ARTWORK_DIMENSION_PX)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // Media3 consumers receive bytes only, so they cannot replay an authenticated URL.
        return bytes to null
    }

    private fun extractLocalArtworkBytes(coverArtId: String): ByteArray? = runCatching {
        when {
            coverArtId.startsWith(LOCAL_AUDIO_ART_PREFIX) -> {
                val uriStr = coverArtId.removePrefix(LOCAL_AUDIO_ART_PREFIX).trim()
                if (uriStr.isEmpty()) return@runCatching null
                val retrieverArt = runCatching {
                    val retriever = MediaMetadataRetriever()
                    try {
                        if (uriStr.startsWith("file:", ignoreCase = true)) {
                            val filePath = runCatching { File(URI(uriStr)).absolutePath }.getOrNull()
                                ?: uriStr.removePrefix("file://").removePrefix("file:")
                            retriever.setDataSource(filePath)
                        } else {
                            val ctx = context ?: return@runCatching null
                            retriever.setDataSource(ctx, Uri.parse(uriStr))
                        }
                        retriever.embeddedPicture?.takeIf { it.size in 1..MAX_LOCAL_ARTWORK_BYTES }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                retrieverArt ?: WavEmbeddedArtworkExtractor.extract(context, uriStr)
            }

            coverArtId.startsWith(LOCAL_IMAGE_ART_PREFIX) -> {
                val uriStr = coverArtId.removePrefix(LOCAL_IMAGE_ART_PREFIX).trim()
                if (uriStr.isEmpty()) return@runCatching null
                when {
                    uriStr.startsWith("file:", ignoreCase = true) -> {
                        val file = runCatching { File(URI(uriStr)) }.getOrNull()
                            ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
                        readBoundedFileBytes(file, MAX_LOCAL_ARTWORK_BYTES)
                    }

                    uriStr.startsWith("/") -> {
                        readBoundedFileBytes(File(uriStr), MAX_LOCAL_ARTWORK_BYTES)
                    }

                    else -> {
                        context?.contentResolver?.openInputStream(Uri.parse(uriStr))?.use { stream ->
                            readBoundedBytes(stream, MAX_LOCAL_ARTWORK_BYTES)
                        }
                    }
                }
            }

            else -> null
        }
    }.getOrNull()

    private fun downscaleToMaxDimension(rawBytes: ByteArray, maxDim: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null

        var sampleSize = 1
        while (max(width / sampleSize, height / sampleSize) > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
            ?: return null

        val scaled = if (decoded.width > maxDim || decoded.height > maxDim) {
            val ratio = maxDim.toFloat() / max(decoded.width, decoded.height).toFloat()
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        return try {
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, ARTWORK_JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            scaled.recycle()
        }
    }

    companion object {
        const val MAX_ARTWORK_DIMENSION_PX: Int = 512
        const val MAX_LOCAL_ARTWORK_BYTES: Int = 16 * 1024 * 1024
        private const val ARTWORK_JPEG_QUALITY: Int = 88

        internal fun readBoundedBytes(
            input: InputStream,
            maxBytes: Int = MAX_LOCAL_ARTWORK_BYTES,
        ): ByteArray? {
            if (maxBytes <= 0) return null
            val buffer = ByteArray(8_192)
            val out = ByteArrayOutputStream(minOf(maxBytes, 16_384))
            var total = 0
            while (true) {
                val remaining = maxBytes - total
                val toRead = minOf(buffer.size, remaining + 1)
                val read = input.read(buffer, 0, toRead)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray().takeIf { it.isNotEmpty() }
        }

        internal fun readBoundedFileBytes(
            file: File,
            maxBytes: Int = MAX_LOCAL_ARTWORK_BYTES,
        ): ByteArray? {
            if (maxBytes <= 0 || !file.exists() || !file.isFile) return null
            val declaredLength = file.length()
            if (declaredLength <= 0L || declaredLength > maxBytes.toLong()) return null
            return FileInputStream(file).use { input -> readBoundedBytes(input, maxBytes) }
        }

        const val LOCAL_ART_PREFIX: String = "local-art:"
        const val LOCAL_AUDIO_ART_PREFIX: String = "local-art:audio:"
        const val LOCAL_IMAGE_ART_PREFIX: String = "local-art:img:"

        const val EXTRA_SONG_ID: String = "amplayer.song_id"
        const val EXTRA_SERVER_ID: String = "amplayer.server_id"
        const val EXTRA_ALBUM_ID: String = "amplayer.album_id"
        const val EXTRA_COVER_ART_ID: String = "amplayer.cover_art_id"
        const val EXTRA_IS_STARRED: String = "amplayer.is_starred"
        const val EXTRA_COLOROS_CAPSULE_READY: String = "oplus.media.capsule.ready"
        const val EXTRA_COLOROS_LYRIC_INFO: String = ColorOsLyricInfoFormatter.EXTRA_LYRIC_INFO_KEY

        internal fun resolveEffectiveArtist(song: Song, artistOverride: String?): String =
            artistOverride?.trim()?.ifEmpty { null }
                ?: song.displayArtist.trim().ifEmpty { "Unknown Artist" }

        internal fun resolveEffectiveAlbumArtist(song: Song, artistOverride: String?): String =
            artistOverride?.trim()?.ifEmpty { null }
                ?: song.displayAlbumArtist?.trim()?.ifEmpty { null }
                ?: song.displayArtist.trim().ifEmpty { "Unknown Artist" }

        internal fun resolveMediaType(song: Song): Int =
            if (song.isPodcastEpisode) {
                MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
            } else {
                MediaMetadata.MEDIA_TYPE_MUSIC
            }
    }
}

@UnstableApi
internal fun LocalCuePlaybackPath.toClippingConfiguration(): MediaItem.ClippingConfiguration =
    MediaItem.ClippingConfiguration.Builder()
        .setStartPositionMs(startMs)
        .apply { endMs?.let { setEndPositionMs(it) } }
        .build()
