package com.amplayer.navidrome.core.designsystem.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.FileSystem
import okio.buffer

/**
 * Custom Coil 3 [Fetcher] for [SubsonicCoverRequest].
 *
 * Reads and writes Coil's [DiskCache] using the salt-free stable key
 * `cover:<serverId>:<coverArtId>:<sizePx>` so random Subsonic authentication salts never
 * invalidate disk cache hits. Supports both remote Navidrome / OpenSubsonic covers (via the
 * single [@SharedOkHttpClient] connection pool with dynamic TOFU TLS routing) and on-device
 * local folder covers (`local-art:audio:<uri>` / `local-art:img:<uri>`).
 */
class SubsonicCoverFetcher(
    private val data: SubsonicCoverRequest,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val okHttpClient: OkHttpClient,
    private val coverArtUrlProvider: CoverArtUrlProvider,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val cacheKey = options.diskCacheKey ?: SubsonicCoverKeyer.cacheKey(data)
        val diskCache = imageLoader.diskCache

        // 1. Check salt-free disk cache snapshot before resolving local or remote artwork
        if (options.diskCachePolicy.readEnabled && diskCache != null) {
            val snapshot = withContext(Dispatchers.IO) { diskCache.openSnapshot(cacheKey) }
            if (snapshot != null) {
                val cachedBytes = withContext(Dispatchers.IO) {
                    runCatching { diskCache.fileSystem.metadataOrNull(snapshot.data)?.size ?: 0L }
                        .getOrDefault(0L)
                }
                if (cachedBytes > 0L) {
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
                    // Self-heal any truncated or 0-byte disk cache entry instead of serving a blank decode error
                    runCatching { snapshot.close() }
                    withContext(Dispatchers.IO) { runCatching { diskCache.remove(cacheKey) } }
                }
            }
        }

        // 1b. Local on-device artwork (`local-art:img:<uri>` or `local-art:audio:<uri>`)
        if (data.coverArtId.startsWith(LOCAL_ART_PREFIX)) {
            return fetchLocalCoverArt(cacheKey = cacheKey, diskCache = diskCache)
        }

        // 2. Cache miss: build freshly authenticated getCoverArt URL with tier size
        val resolvedUrl = coverArtUrlProvider.buildCoverArtUrl(
            serverId = data.serverId,
            coverArtId = data.coverArtId,
            sizePx = data.tier.sizePx,
        ) ?: return null

        val request = Request.Builder()
            .url(resolvedUrl)
            .get()
            .build()

        val response = okHttpClient.newCall(request).await()
        return withContext(Dispatchers.IO) {
            response.use { res ->
                if (!res.isSuccessful) {
                    throw IOException("CoverArt HTTP ${res.code} for ${data.coverArtId}")
                }
                val body = res.body
                val mediaType = body.contentType()
                val mimeType = mediaType?.let { "${it.type}/${it.subtype}" }
                if (mimeType != null &&
                    (mimeType.contains("json", ignoreCase = true) || mimeType.contains("xml", ignoreCase = true))
                ) {
                    throw IOException("CoverArt returned error payload ($mimeType) for ${data.coverArtId}")
                }

                val bytes = body.bytes()
                if (bytes.isEmpty()) {
                    throw IOException("CoverArt returned empty payload for ${data.coverArtId}")
                }

                if (options.diskCachePolicy.writeEnabled && diskCache != null) {
                    val snapshot = runCatching {
                        writeBytesToDiskCache(diskCache, cacheKey, bytes)
                    }.getOrNull()
                    if (snapshot != null) {
                        return@use SourceFetchResult(
                            source = ImageSource(
                                file = snapshot.data,
                                fileSystem = diskCache.fileSystem,
                                diskCacheKey = cacheKey,
                                closeable = snapshot,
                            ),
                            mimeType = mimeType,
                            dataSource = DataSource.NETWORK,
                        )
                    }
                }

                val buffer = Buffer().apply { write(bytes) }
                SourceFetchResult(
                    source = ImageSource(
                        source = buffer,
                        fileSystem = FileSystem.SYSTEM,
                    ),
                    mimeType = mimeType,
                    dataSource = DataSource.NETWORK,
                )
            }
        }
    }

    private suspend fun fetchLocalCoverArt(
        cacheKey: String,
        diskCache: DiskCache?,
    ): FetchResult? = withContext(Dispatchers.IO) {
        val rawBytes = extractLocalRawBytes(data.coverArtId) ?: return@withContext null
        val encodedBytes = downscaleToJpeg(rawBytes, data.tier.sizePx) ?: return@withContext null

        if (options.diskCachePolicy.writeEnabled && diskCache != null) {
            val snapshot = runCatching {
                writeBytesToDiskCache(diskCache, cacheKey, encodedBytes)
            }.getOrNull()
            if (snapshot != null) {
                return@withContext SourceFetchResult(
                    source = ImageSource(
                        file = snapshot.data,
                        fileSystem = diskCache.fileSystem,
                        diskCacheKey = cacheKey,
                        closeable = snapshot,
                    ),
                    mimeType = MIME_JPEG,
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
            mimeType = MIME_JPEG,
            dataSource = DataSource.DISK,
        )
    }

    private fun extractLocalRawBytes(coverArtId: String): ByteArray? = runCatching {
        when {
            coverArtId.startsWith(LOCAL_IMAGE_ART_PREFIX) -> {
                val uriStr = coverArtId.removePrefix(LOCAL_IMAGE_ART_PREFIX).trim()
                if (uriStr.isEmpty()) return@runCatching null
                val raw = if (uriStr.startsWith("file:", ignoreCase = true)) {
                    val file = runCatching { File(URI(uriStr)) }.getOrNull()
                        ?: File(uriStr.removePrefix("file://").removePrefix("file:"))
                    file.takeIf { it.exists() && it.isFile }?.readBytes()
                } else {
                    options.context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes() }
                }
                raw?.takeIf { it.isNotEmpty() }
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
                        retriever.embeddedPicture?.takeIf { it.isNotEmpty() }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                retrieverArt ?: WavEmbeddedArtworkExtractor.extract(options.context, uriStr)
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
    ): DiskCache.Snapshot? {
        val editor = diskCache.openEditor(cacheKey) ?: return null
        return try {
            diskCache.fileSystem.sink(editor.data).buffer().use { sink ->
                sink.write(bytes)
            }
            editor.commitAndOpenSnapshot()
        } catch (t: Throwable) {
            runCatching { editor.abort() }
            throw t
        }
    }

    @Singleton
    class Factory @Inject constructor(
        @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
        private val coverArtUrlProvider: CoverArtUrlProvider,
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
        )
    }

    companion object {
        const val LOCAL_ART_PREFIX: String = "local-art:"
        const val LOCAL_AUDIO_ART_PREFIX: String = "local-art:audio:"
        const val LOCAL_IMAGE_ART_PREFIX: String = "local-art:img:"
        private const val LOCAL_ART_JPEG_QUALITY: Int = 88
        private const val MIME_JPEG: String = "image/jpeg"
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        runCatching { cancel() }
    }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) {
                    continuation.resume(response)
                } else {
                    response.close()
                }
            }
        },
    )
}
