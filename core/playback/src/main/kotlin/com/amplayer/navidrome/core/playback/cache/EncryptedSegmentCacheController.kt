package com.amplayer.navidrome.core.playback.cache

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Strictly redacted operational telemetry snapshot for the independent encrypted HLS segment cache
 * and next-track DRM pre-warmer. Never contains URLs, song titles, song IDs, tokens, or PII.
 */
data class EncryptedSegmentCacheStats(
    val hitCount: Long = 0L,
    val missCount: Long = 0L,
    val bypassCount: Long = 0L,
    val prewarmHitCount: Long = 0L,
    val prewarmDiskSkipCount: Long = 0L,
    val prewarmAttemptCount: Long = 0L,
    val drmPrewarmSuccessCount: Long = 0L,
    val drmPrewarmReleaseCount: Long = 0L,
    val bytesUsed: Long = 0L,
    val quotaBytes: Long = 0L,
    val entryCount: Int = 0,
) {
    val isCacheEnabled: Boolean
        get() = quotaBytes > 0L

    val hitRatio: Double
        get() {
            val total = hitCount + missCount
            return if (total > 0L) hitCount.toDouble() / total.toDouble() else 0.0
        }
}

/**
 * Media3-free read-only inspection surface for the isolated encrypted HLS segment cache, safe for
 * `:app` diagnostics and automation state providers without leaking Media3 `@UnstableApi` types.
 */
interface EncryptedSegmentCacheInspector {
    val quotaBytes: Long
    fun getUsedBytes(): Long
    fun stats(): EncryptedSegmentCacheStats
}

/**
 * Manages the physically isolated Media3 `SimpleCache` under `cacheDir/encrypted_segment_cache/`
 * dedicated exclusively to raw CDN-encrypted HLS transport ciphertext segments (`#EXT-X-MAP` and
 * encrypted media segments).
 *
 * Hard compliance boundaries:
 * - Physically isolated from `offline_downloads` and `audio_stream_cache`.
 * - Independent LRU quota (default `512 MiB`, `0` disables caching and clears existing entries).
 * - Never stores `.m3u8` playlists or decrypted plaintext audio.
 * - Supports per-`(serverId, accountScopeHash)`, per-`serverId`, and full cleanup on logout,
 *   account switch, region/scope change, plugin uninstall, or user clear.
 */
@UnstableApi
class EncryptedSegmentCacheController @JvmOverloads constructor(
    internal val cache: Cache,
    private val evictor: DynamicLruCacheEvictor,
    val cacheDir: File,
    private val accountScopeProvider: (ServerId) -> String = {
        EncryptedHlsSegmentCacheKeyFactory.DEFAULT_ACCOUNT_SCOPE_HASH
    },
    forbiddenDirs: List<File> = emptyList(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : EncryptedSegmentCacheInspector {
    private val hitCount = AtomicLong(0L)
    private val missCount = AtomicLong(0L)
    private val bypassCount = AtomicLong(0L)
    private val prewarmHitCount = AtomicLong(0L)
    private val prewarmDiskSkipCount = AtomicLong(0L)
    private val prewarmAttemptCount = AtomicLong(0L)
    private val drmPrewarmSuccessCount = AtomicLong(0L)
    private val drmPrewarmReleaseCount = AtomicLong(0L)

    init {
        val canonical = cacheDir.canonicalFile
        for (forbidden in forbiddenDirs) {
            val forbiddenCanonical = forbidden.canonicalFile
            require(
                canonical != forbiddenCanonical &&
                    !canonical.path.startsWith(forbiddenCanonical.path + File.separator) &&
                    !forbiddenCanonical.path.startsWith(canonical.path + File.separator),
            ) {
                "encrypted_segment_cache directory must be physically isolated from ${forbiddenCanonical.name}"
            }
        }
    }

    val isCacheEnabled: Boolean
        get() = evictor.currentLimitBytes > 0L

    override val quotaBytes: Long
        get() = evictor.currentLimitBytes

    fun accountScopeHashFor(serverId: ServerId): String =
        runCatching { accountScopeProvider(serverId) }
            .getOrDefault(EncryptedHlsSegmentCacheKeyFactory.DEFAULT_ACCOUNT_SCOPE_HASH)

    /**
     * Checks whether [cacheKey] already covers `[position, position + length)` (or the full known
     * content length when [length] is [C.LENGTH_UNSET]) on disk.
     */
    fun isSegmentCached(
        cacheKey: String,
        position: Long = 0L,
        length: Long = C.LENGTH_UNSET.toLong(),
    ): Boolean {
        if (!isCacheEnabled || cacheKey.isBlank() || position < 0L) return false
        return runCatching {
            if (length > 0L) {
                cache.getCachedBytes(cacheKey, position, length) >= length
            } else {
                val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                if (contentLength <= position || contentLength == C.LENGTH_UNSET.toLong()) {
                    false
                } else {
                    val remaining = contentLength - position
                    cache.getCachedBytes(cacheKey, position, remaining) >= remaining
                }
            }
        }.getOrDefault(false)
    }

    override fun getUsedBytes(): Long {
        val tracked = runCatching { cache.cacheSpace }.getOrDefault(0L)
        if (tracked > 0L) return tracked
        val hasKeys = runCatching { cache.keys.isNotEmpty() }.getOrDefault(false)
        if (!hasKeys) return 0L
        return computeDirectorySize(cacheDir)
    }

    fun getUsageByServer(): Map<ServerId, Long> {
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        if (keys.isEmpty()) return emptyMap()
        val totals = LinkedHashMap<ServerId, Long>()
        for (key in keys) {
            val serverId = EncryptedHlsSegmentCacheKeyFactory.extractServerId(key) ?: continue
            val bytes = cachedBytesForKey(key)
            if (bytes > 0L) {
                totals[serverId] = (totals[serverId] ?: 0L) + bytes
            }
        }
        return totals
    }

    /** Clears every encrypted segment cached across all servers and returns freed byte count. */
    suspend fun clearAll(): Long = withContext(ioDispatcher) {
        val keys = runSuspendCatching { cache.keys.toList() }.getOrDefault(emptyList())
        removeKeys(keys)
    }

    /** Clears all encrypted segments belonging to [serverId] across all account scopes. */
    suspend fun clearServer(serverId: ServerId): Long = withContext(ioDispatcher) {
        val prefix = EncryptedHlsSegmentCacheKeyFactory.keyPrefixForServer(serverId)
        val keys = runSuspendCatching { cache.keys.filter { it.startsWith(prefix) } }.getOrDefault(emptyList())
        removeKeys(keys)
    }

    /** Clears all encrypted segments belonging strictly to `(serverId, accountScopeHash)`. */
    suspend fun clearScope(serverId: ServerId, accountScopeHash: String): Long = withContext(ioDispatcher) {
        val prefix = EncryptedHlsSegmentCacheKeyFactory.keyPrefixForScope(serverId, accountScopeHash)
        val keys = runSuspendCatching { cache.keys.filter { it.startsWith(prefix) } }.getOrDefault(emptyList())
        removeKeys(keys)
    }

    /**
     * Updates the runtime LRU encrypted segment cache quota in megabytes (`0` disables caching and
     * immediately evicts all existing encrypted segments).
     */
    suspend fun updateQuotaMb(limitMb: Int) = withContext(ioDispatcher) {
        val clampedMb = limitMb.coerceIn(MIN_QUOTA_MB, MAX_QUOTA_MB)
        val limitBytes = clampedMb.toLong() * BYTES_PER_MB
        evictor.updateMaxBytes(limitBytes, cache)
        if (clampedMb == 0) {
            clearAll()
        }
    }

    internal fun removeKeyBestEffort(cacheKey: String) {
        runCatching { cache.removeResource(cacheKey) }
    }

    fun recordHit() {
        hitCount.incrementAndGet()
    }

    fun recordMiss() {
        missCount.incrementAndGet()
    }

    fun recordBypass() {
        bypassCount.incrementAndGet()
    }

    fun recordPrewarmHit() {
        prewarmHitCount.incrementAndGet()
    }

    fun recordPrewarmDiskSkip() {
        prewarmDiskSkipCount.incrementAndGet()
    }

    fun recordPrewarmAttempt() {
        prewarmAttemptCount.incrementAndGet()
    }

    fun recordDrmPrewarmSuccess() {
        drmPrewarmSuccessCount.incrementAndGet()
    }

    fun recordDrmPrewarmRelease() {
        drmPrewarmReleaseCount.incrementAndGet()
    }

    override fun stats(): EncryptedSegmentCacheStats = EncryptedSegmentCacheStats(
        hitCount = hitCount.get(),
        missCount = missCount.get(),
        bypassCount = bypassCount.get(),
        prewarmHitCount = prewarmHitCount.get(),
        prewarmDiskSkipCount = prewarmDiskSkipCount.get(),
        prewarmAttemptCount = prewarmAttemptCount.get(),
        drmPrewarmSuccessCount = drmPrewarmSuccessCount.get(),
        drmPrewarmReleaseCount = drmPrewarmReleaseCount.get(),
        bytesUsed = getUsedBytes(),
        quotaBytes = quotaBytes,
        entryCount = runCatching { cache.keys.size }.getOrDefault(0),
    )

    private suspend fun removeKeys(keys: List<String>): Long {
        if (keys.isEmpty()) return 0L
        var freed = 0L
        for (key in keys) {
            val before = cachedBytesForKey(key)
            val removed = runSuspendCatching {
                cache.removeResource(key)
                true
            }.getOrDefault(false)
            if (removed) {
                freed += before
            }
        }
        return freed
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

    private fun computeDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        const val ENCRYPTED_SEGMENT_CACHE_DIR_NAME: String = "encrypted_segment_cache"
        const val MIN_QUOTA_MB: Int = PlaybackSettings.MIN_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB
        const val MAX_QUOTA_MB: Int = PlaybackSettings.MAX_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB
        const val DEFAULT_QUOTA_MB: Int = PlaybackSettings.DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB
        const val BYTES_PER_MB: Long = 1024L * 1024L
        val QUOTA_PRESETS_MB: List<Int> = listOf(0, 256, 512, 1024, 2048)
    }
}
