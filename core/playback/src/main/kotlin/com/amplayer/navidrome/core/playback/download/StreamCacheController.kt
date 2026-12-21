package com.amplayer.navidrome.core.playback.download

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Manages the ephemeral stream-while-listening `SimpleCache` (`cacheDir/audio_stream_cache/`),
 * strictly isolated from permanent offline downloads (`filesDir/offline_downloads/`).
 */
@UnstableApi
class StreamCacheController @JvmOverloads constructor(
    private val cache: Cache,
    private val evictor: DynamicLruCacheEvictor,
    private val storageDirs: OfflineStorageDirs,
    private val uriParser: (String) -> Uri = Uri::parse,
    private val cacheOnlyDataSourceFactory: DataSource.Factory? = null,
) {
    /**
     * Returns current byte usage of `SimpleCache` (`audio_stream_cache`).
     * Never includes `offline_downloads`.
     */
    fun getStreamCacheUsedBytes(): Long {
        val tracked = runCatching { cache.cacheSpace }.getOrDefault(0L)
        if (tracked > 0L) return tracked
        return computeDirectorySize(storageDirs.streamCacheDir)
    }

    /**
     * Returns total disk space used by permanent offline downloads (`filesDir/offline_downloads/`).
     */
    fun getOfflineDownloadsUsedBytes(): Long =
        computeDirectorySize(storageDirs.offlineDownloadsDir)

    /**
     * Returns current `SimpleCache` byte usage grouped by owning [ServerId] (parsed from
     * `audio:<serverId>:...` keys and summed across cached spans). Never includes `offline_downloads`.
     */
    fun getStreamCacheUsageByServer(): Map<ServerId, Long> {
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        if (keys.isEmpty()) return emptyMap()
        val totals = LinkedHashMap<ServerId, Long>()
        for (key in keys) {
            val serverId = AudioCacheKeyFactory.extractServerId(key) ?: continue
            val bytes = cachedBytesForKey(key)
            if (bytes > 0L) {
                totals[serverId] = (totals[serverId] ?: 0L) + bytes
            }
        }
        return totals
    }

    /**
     * Clears only the ephemeral stream cache (`SimpleCache`).
     * Guaranteed never to touch `filesDir/offline_downloads/`.
     */
    suspend fun clearStreamCache() = withContext(Dispatchers.IO) {
        val keys = runSuspendCatching { cache.keys.toList() }.getOrDefault(emptyList())
        keys.forEach { key ->
            runSuspendCatching { cache.removeResource(key) }
        }
    }

    /**
     * Clears only `SimpleCache` entries belonging to [serverId] (`audio:<serverId>:*`) and returns
     * total freed bytes. Guaranteed never to touch other sources or `filesDir/offline_downloads/`.
     */
    suspend fun clearStreamCacheForServer(serverId: ServerId): Long = withContext(Dispatchers.IO) {
        val prefix = AudioCacheKeyFactory.keyPrefixForServer(serverId)
        val keys = runSuspendCatching { cache.keys.toList() }.getOrDefault(emptyList())
        var freedBytes = 0L
        for (key in keys) {
            if (!key.startsWith(prefix)) continue
            val beforeBytes = cachedBytesForKey(key)
            val removed = runSuspendCatching {
                cache.removeResource(key)
                true
            }.getOrDefault(false)
            if (removed) {
                freedBytes += beforeBytes
            }
        }
        freedBytes
    }

    private fun cachedBytesForKey(key: String): Long {
        val spanSum = runCatching {
            cache.getCachedSpans(key).sumOf { span ->
                if (span.isCached && span.length > 0L) span.length else 0L
            }
        }.getOrDefault(0L)
        if (spanSum > 0L) return spanSum
        val contentLength = runCatching {
            ContentMetadata.getContentLength(cache.getContentMetadata(key))
        }.getOrDefault(C.LENGTH_UNSET.toLong())
        if (contentLength > 0L && contentLength != C.LENGTH_UNSET.toLong()) {
            return runCatching { cache.getCachedBytes(key, 0L, contentLength) }.getOrDefault(0L)
        }
        return runCatching { cache.getCachedBytes(key, 0L, Long.MAX_VALUE) }.getOrDefault(0L)
    }

    /**
     * Updates the runtime LRU stream cache quota in megabytes (`0 / 512 / 2048 / 5120 / 10240 MB`).
     * Passing `0` disables stream caching and evicts existing stream cache entries.
     */
    suspend fun updateQuotaMb(limitMb: Int) = withContext(Dispatchers.IO) {
        val clampedMb = limitMb.coerceIn(MIN_QUOTA_MB, MAX_QUOTA_MB)
        val limitBytes = clampedMb.toLong() * BYTES_PER_MB
        evictor.updateMaxBytes(limitBytes, cache)
        if (clampedMb == 0) {
            clearStreamCache()
        }
    }

    val isStreamCacheEnabled: Boolean
        get() = evictor.currentLimitBytes > 0L

    /**
     * Checks whether [cacheKey] is completely cached in `SimpleCache` with known content length.
     */
    fun isTrackFullyCached(cacheKey: String): Boolean {
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
        if (contentLength <= 0L || contentLength == C.LENGTH_UNSET.toLong()) return false
        val cachedBytes = cache.getCachedBytes(cacheKey, 0L, contentLength)
        return cachedBytes >= contentLength
    }

    /**
     * Zero-traffic copy: if [cacheKey] is completely present in `SimpleCache`, copies the cached
     * bytes locally into [targetFile] via `.part` temporary file + atomic rename.
     *
     * @return copied byte count if succeeded locally, or `null` if the track is not fully cached.
     */
    suspend fun copyCompleteCachedTrackToFile(
        cacheKey: String,
        targetFile: File,
    ): Long? = withContext(Dispatchers.IO) {
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
        if (contentLength <= 0L || contentLength == C.LENGTH_UNSET.toLong()) {
            return@withContext null
        }
        val cachedBytes = cache.getCachedBytes(cacheKey, 0L, contentLength)
        if (cachedBytes < contentLength) {
            return@withContext null
        }

        storageDirs.ensureDirectoriesExist()
        targetFile.parentFile?.mkdirs()
        val partFile = storageDirs.tempPartFileFor(targetFile)
        if (partFile.exists()) partFile.delete()

        val cacheOnlySource = (cacheOnlyDataSourceFactory ?: CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(null)
            .setCacheWriteDataSinkFactory(null))
            .createDataSource()

        val spec = DataSpec.Builder()
            .setUri(uriParser("amplayer://cache-copy/$cacheKey"))
            .setKey(cacheKey)
            .setPosition(0L)
            .setLength(contentLength)
            .build()

        var copied = 0L
        val success = runSuspendCatching {
            cacheOnlySource.open(spec)
            try {
                FileOutputStream(partFile).use { out ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val read = cacheOnlySource.read(buffer, 0, buffer.size)
                        if (read == C.RESULT_END_OF_INPUT || read <= 0) break
                        out.write(buffer, 0, read)
                        copied += read
                    }
                    out.fd.sync()
                }
            } finally {
                runSuspendCatching { cacheOnlySource.close() }
            }
            copied == contentLength && atomicRename(partFile, targetFile)
        }.getOrDefault(false)

        if (!success) {
            partFile.delete()
            return@withContext null
        }
        copied
    }

    private fun atomicRename(partFile: File, targetFile: File): Boolean {
        if (targetFile.exists()) targetFile.delete()
        return partFile.renameTo(targetFile)
    }

    private fun computeDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }

    companion object {
        const val MIN_QUOTA_MB: Int = 0
        const val MAX_QUOTA_MB: Int = 10_240
        const val BYTES_PER_MB: Long = 1024L * 1024L
        private const val COPY_BUFFER_BYTES: Int = 64 * 1024

        val QUOTA_PRESETS_MB: List<Int> = listOf(0, 512, 2048, 5120, 10240)
    }
}
