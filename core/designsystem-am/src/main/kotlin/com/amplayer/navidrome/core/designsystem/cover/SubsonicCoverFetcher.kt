package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.memory.MemoryCache
import coil3.request.Options
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.mediacontainer.EmbeddedImageSignatureValidator
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.CoverArtworkAlbum
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.PluginOkHttpClient
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okio.Buffer
import okio.FileSystem
import okio.buffer

/** Resolves catalogue metadata for callers that only have the server's artwork ID. */
fun interface CoverArtworkAlbumLookup {
    suspend fun find(serverId: ServerId, coverArtId: String): CoverArtworkAlbum?
}

/**
 * Custom Coil 3 [Fetcher] for [SubsonicCoverRequest].
 *
 * Remote covers use the app-wide encoded artwork cache, shared with Media3 notifications.
 * Local covers (`local-art:audio:<uri>` / `local-art:img:<uri>`) use Coil's disk cache.
 */
class SubsonicCoverFetcher(
    private val data: SubsonicCoverRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val okHttpClient: OkHttpClient,
    private val coverArtUrlProvider: CoverArtUrlProvider,
    private val albumLookup: CoverArtworkAlbumLookup,
    private val coverArtworkCache: CoverArtworkCache? = null,
    private val pluginOkHttpClient: OkHttpClient? = null,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val cacheKey = options.diskCacheKey ?: SubsonicCoverKeyer.cacheKey(data)
        val diskCache = imageLoader.diskCache

        if (!data.serverId.isLocalFolderId) {
            if (data.coverArtId.startsWith(LOCAL_ART_PREFIX)) return null
            val album = data.album ?: try {
                albumLookup.find(data.serverId, data.coverArtId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: android.database.SQLException) {
                null
            }
            @Suppress("DEPRECATION")
            val artworkCache = coverArtworkCache ?: CoverArtworkCache.forContext(options.context)
            val artwork = artworkCache.load(
                key = data.artworkKey,
                client = okHttpClient,
                urlProvider = coverArtUrlProvider,
                album = album,
                cachedSizes = if (data.tier == CoverArtTier.AMBIENT_64) {
                    listOf(CoverArtTier.THUMBNAIL_240.sizePx, CoverArtTier.GRID_400.sizePx, CoverArtTier.DETAIL_640.sizePx)
                } else {
                    emptyList()
                },
                readMemory = options.memoryCachePolicy.readEnabled,
                writeMemory = options.memoryCachePolicy.writeEnabled,
                readDisk = options.diskCachePolicy.readEnabled,
                writeDisk = options.diskCachePolicy.writeEnabled,
                allowNetwork = options.networkCachePolicy.readEnabled,
                readLegacy = diskCache?.let { cache -> { readLegacyCover(cache, cacheKey) } },
                onRevalidatedUpdated = {
                    imageLoader.memoryCache?.remove(MemoryCache.Key(cacheKey))
                },
                pluginClient = pluginOkHttpClient,
            ) ?: return null
            return SourceFetchResult(
                source = ImageSource(source = Buffer().write(artwork.bytes), fileSystem = FileSystem.SYSTEM),
                mimeType = artwork.mimeType,
                dataSource = when {
                    artwork.fromMemory -> DataSource.MEMORY
                    artwork.fromDisk -> DataSource.DISK
                    else -> DataSource.NETWORK
                },
            )
        }

        if (!data.coverArtId.startsWith(LOCAL_ART_PREFIX)) return null

        // Local cover lookups retain their Coil cache keys and bitmap handling while self-healing
        // stale snapshots whenever the underlying audio/image file's timestamp or size changes.
        val currentLocalStamp = withContext(Dispatchers.IO) {
            resolveLocalCoverStamp(options.context, data.coverArtId)
        }
        if (options.diskCachePolicy.readEnabled && diskCache != null) {
            val snapshot = withContext(Dispatchers.IO) { diskCache.openSnapshot(cacheKey) }
            if (snapshot != null) {
                val (cachedBytes, cachedStamp) = withContext(Dispatchers.IO) {
                    val bytes = runSuspendCatching { diskCache.fileSystem.metadataOrNull(snapshot.data)?.size ?: 0L }
                        .getOrDefault(0L)
                    val stamp = runSuspendCatching { readSnapshotStamp(diskCache, snapshot) }.getOrNull()
                    bytes to stamp
                }
                val isStale = isLocalStampStale(cachedStamp, currentLocalStamp)
                if (cachedBytes > 0L && !isStale) {
                    return SourceFetchResult(
                        source = ImageSource(
                            file = snapshot.data,
                            fileSystem = diskCache.fileSystem,
                            diskCacheKey = cacheKey,
                            closeable = snapshot,
                        ),
                        mimeType = null,
                        dataSource = DataSource.DISK,
                    )
                } else {
                    // Self-heal truncated, 0-byte, or modified local cover entries instead of serving stale/broken data.
                    runSuspendCatching { snapshot.close() }
                    withContext(Dispatchers.IO) { runSuspendCatching { diskCache.remove(cacheKey) } }
                    if (isStale) {
                        imageLoader.memoryCache?.remove(MemoryCache.Key(cacheKey))
                    }
                }
            }
        }

        return fetchLocalCoverArt(cacheKey = cacheKey, diskCache = diskCache, localStamp = currentLocalStamp)
    }

    private fun readLegacyCover(diskCache: DiskCache, cacheKey: String): ByteArray? = try {
        diskCache.openSnapshot(cacheKey)?.use { snapshot ->
            val size = diskCache.fileSystem.metadataOrNull(snapshot.data)?.size ?: 0L
            if (size !in 1L..CoverArtworkCache.MAX_RESPONSE_BYTES.toLong()) return@use null
            diskCache.fileSystem.source(snapshot.data).buffer().use { it.readByteArray(size) }
        }
    } catch (_: IOException) {
        null
    }

    private suspend fun fetchLocalCoverArt(
        cacheKey: String,
        diskCache: DiskCache?,
        localStamp: String? = null,
    ): FetchResult? = withContext(Dispatchers.IO) {
        val original = data.tier == CoverArtTier.ORIGINAL
        val byteLimit = if (original) MAX_LOCAL_ORIGINAL_BYTES else MAX_LOCAL_ARTWORK_BYTES
        val encodedBytes = try {
            val rawBytes = extractLocalRawBytes(data.coverArtId, byteLimit) ?: return@withContext null
            if (original) {
                validateLocalArtworkPayload(rawBytes, byteLimit) ?: return@withContext null
            } else {
                downscaleToJpeg(rawBytes, data.tier.sizePx) ?: return@withContext null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return@withContext null
        }

        // Originals retain their source format (including PNG alpha and EXIF orientation).
        val mimeType = if (original) null else MIME_JPEG
        if (options.diskCachePolicy.writeEnabled && diskCache != null) {
            val canWrite = AmImageLoaderFactory.enforceDynamicLocalPreviewQuota(
                context = options.context,
                diskCache = diskCache,
                incomingBytes = encodedBytes.size.toLong(),
            )
            val snapshot = if (canWrite) {
                runSuspendCatching {
                    writeBytesToDiskCache(diskCache, cacheKey, encodedBytes, localStamp)
                }.getOrNull()
            } else {
                null
            }
            if (snapshot != null) {
                return@withContext SourceFetchResult(
                    source = ImageSource(
                        file = snapshot.data,
                        fileSystem = diskCache.fileSystem,
                        diskCacheKey = cacheKey,
                        closeable = snapshot,
                    ),
                    mimeType = mimeType,
                    dataSource = DataSource.DISK,
                )
            }
        }

        val buffer = Buffer().apply { write(encodedBytes) }
        SourceFetchResult(
            source = ImageSource(
                source = buffer,
                fileSystem = FileSystem.SYSTEM,
            ),
            mimeType = mimeType,
            dataSource = DataSource.DISK,
        )
    }

    private fun extractLocalRawBytes(coverArtId: String, byteLimit: Int): ByteArray? = runCatching {
        when {
            coverArtId.startsWith(LOCAL_IMAGE_ART_PREFIX) -> {
                val uriStr = coverArtId.removePrefix(LOCAL_IMAGE_ART_PREFIX).trim()
                if (uriStr.isEmpty()) return@runCatching null
                when {
                    uriStr.startsWith("file:", ignoreCase = true) -> {
                        val file = runCatching { File(URI(uriStr)) }.getOrNull()
                            ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
                        readBoundedFileBytes(file, byteLimit)
                    }

                    uriStr.startsWith("/") -> {
                        readBoundedFileBytes(File(uriStr), byteLimit)
                    }

                    else -> {
                        options.context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { stream ->
                            readBoundedBytes(stream, byteLimit)
                        }
                    }
                }
            }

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
                            retriever.setDataSource(options.context, Uri.parse(uriStr))
                        }
                        retriever.embeddedPicture?.takeIf {
                            validateLocalArtworkPayload(it, byteLimit) != null
                        }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                retrieverArt ?: WavEmbeddedArtworkExtractor.extract(
                    context = options.context,
                    uriStr = uriStr,
                    maxBytes = byteLimit,
                )?.let { validateLocalArtworkPayload(it, byteLimit) }
            }

            else -> null
        }
    }.getOrNull()

    private fun downscaleToJpeg(rawBytes: ByteArray, maxDim: Int): ByteArray? = runCatching {
        val safeMaxDim = maxDim.coerceAtLeast(1)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return@runCatching null

        var sampleSize = 1
        while (max(width / sampleSize, height / sampleSize) > safeMaxDim * 2) {
            sampleSize *= 2
        }

        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
            ?: return@runCatching null

        val scaled = if (decoded.width > safeMaxDim || decoded.height > safeMaxDim) {
            val ratio = safeMaxDim.toFloat() / max(decoded.width, decoded.height).toFloat()
            val targetW = (decoded.width * ratio).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        try {
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, LOCAL_ART_JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            scaled.recycle()
        }
    }.getOrNull()

    private fun writeBytesToDiskCache(
        diskCache: DiskCache,
        cacheKey: String,
        bytes: ByteArray,
        localStamp: String? = null,
    ): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                sink.write(bytes)
            }
            if (!localStamp.isNullOrBlank()) {
                diskCache.fileSystem.sink(editor.metadata).buffer().use { sink ->
                    sink.writeUtf8(localStamp)
                }
            }
            editor.commitAndOpenSnapshot()
        } catch (t: Throwable) {
            runCatching { editor.abort() }
            throw t
        }
    }

    private fun readSnapshotStamp(diskCache: DiskCache, snapshot: DiskCache.Snapshot): String? {
        val metaSize = diskCache.fileSystem.metadataOrNull(snapshot.metadata)?.size ?: 0L
        if (metaSize !in 1L..128L) return null
        return diskCache.fileSystem.source(snapshot.metadata).buffer().use { it.readUtf8().trim() }
            .takeIf { it.isNotEmpty() }
    }

    @Singleton
    class Factory @Inject constructor(
        @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
        @param:PluginOkHttpClient private val pluginOkHttpClient: OkHttpClient,
        private val coverArtUrlProvider: CoverArtUrlProvider,
        private val albumLookup: CoverArtworkAlbumLookup,
        private val coverArtworkCache: CoverArtworkCache,
    ) : Fetcher.Factory<SubsonicCoverRequest> {

        override fun create(
            data: SubsonicCoverRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = SubsonicCoverFetcher(
            data = data,
            options = options,
            imageLoader = imageLoader,
            okHttpClient = okHttpClient,
            coverArtUrlProvider = coverArtUrlProvider,
            albumLookup = albumLookup,
            coverArtworkCache = coverArtworkCache,
            pluginOkHttpClient = pluginOkHttpClient,
        )
    }

    companion object {
        const val LOCAL_ART_PREFIX: String = "local-art:"
        const val LOCAL_AUDIO_ART_PREFIX: String = "local-art:audio:"
        const val LOCAL_IMAGE_ART_PREFIX: String = "local-art:img:"
        const val MAX_LOCAL_ARTWORK_BYTES: Int = 16 * 1024 * 1024
        private const val MAX_LOCAL_ORIGINAL_BYTES: Int = 40 * 1024 * 1024
        private const val LOCAL_ART_JPEG_QUALITY: Int = 88
        private const val MIME_JPEG: String = "image/jpeg"

        internal fun readBoundedBytes(
            input: InputStream,
            maxBytes: Int = MAX_LOCAL_ARTWORK_BYTES,
        ): ByteArray? {
            if (maxBytes <= 0) return null
            val buffer = ByteArray(8_192)
            val out = Buffer()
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
            return out.readByteArray().takeIf { it.isNotEmpty() }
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

        internal fun isLocalStampStale(cachedStamp: String?, currentStamp: String?): Boolean =
            !cachedStamp.isNullOrBlank() && !currentStamp.isNullOrBlank() && cachedStamp != currentStamp

        internal fun validateLocalArtworkPayload(
            rawBytes: ByteArray?,
            byteLimit: Int,
            boundsDecoder: (ByteArray) -> Pair<Int, Int>? = ::decodeImageBounds,
        ): ByteArray? {
            if (rawBytes == null || rawBytes.isEmpty() || rawBytes.size > byteLimit) return null
            val bounds = boundsDecoder(rawBytes) ?: return null
            return if (bounds.first > 0 && bounds.second > 0) rawBytes else null
        }

        internal fun decodeImageBounds(rawBytes: ByteArray): Pair<Int, Int>? = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                bounds.outWidth to bounds.outHeight
            } else {
                null
            }
        }.getOrNull()

        internal fun hasRecognizedEmbeddedArtworkHeader(rawBytes: ByteArray?): Boolean =
            rawBytes != null && EmbeddedImageSignatureValidator.isValidImagePayload(rawBytes)

        private fun resolveLocalCoverStamp(context: Context, coverArtId: String): String? = runCatching {
            val uriStr = when {
                coverArtId.startsWith(LOCAL_AUDIO_ART_PREFIX) -> coverArtId.removePrefix(LOCAL_AUDIO_ART_PREFIX).trim()
                coverArtId.startsWith(LOCAL_IMAGE_ART_PREFIX) -> coverArtId.removePrefix(LOCAL_IMAGE_ART_PREFIX).trim()
                else -> return@runCatching null
            }
            if (uriStr.isEmpty()) return@runCatching null
            when {
                uriStr.startsWith("file:", ignoreCase = true) -> {
                    val file = runCatching { File(URI(uriStr)) }.getOrNull()
                        ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
                    formatFileStamp(file)
                }
                uriStr.startsWith("/") -> formatFileStamp(File(uriStr))
                uriStr.startsWith("content:", ignoreCase = true) -> {
                    context.contentResolver.query(
                        Uri.parse(uriStr),
                        arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED, OpenableColumns.SIZE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                        val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                        if (mod > 0L || size > 0L) "$mod:$size" else null
                    }
                }
                else -> null
            }
        }.getOrNull()

        private fun formatFileStamp(file: File): String? {
            if (!file.exists() || !file.isFile) return null
            val mod = file.lastModified()
            val len = file.length()
            return if (mod > 0L || len > 0L) "$mod:$len" else null
        }
    }
}
