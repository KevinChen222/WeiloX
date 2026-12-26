package com.amplayer.navidrome.core.playback.artwork

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure policy rules governing animated album artwork caching and Wi-Fi-only remote fetch gating.
 */
object AnimatedArtworkCachePolicy {
    const val CACHE_DIR_NAME: String = "animated_artwork_cache"
    const val DEFAULT_MAX_CACHE_BYTES: Long = 128L * 1024L * 1024L

    fun isRemoteUrl(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    fun isLocalUrl(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        return trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true)
    }

    /**
     * Local sidecars (`file://` / `content://`) are always permitted offline.
     * Remote URLs are permitted when Wi-Fi-only is disabled, Wi-Fi is active, or the asset is
     * already present in the bounded local disk cache.
     */
    fun isFetchAllowed(
        url: String?,
        wifiOnlyEnabled: Boolean,
        isWifiConnected: Boolean,
        isDiskCached: Boolean,
    ): Boolean {
        if (url.isNullOrBlank()) return false
        if (isLocalUrl(url)) return true
        if (!isRemoteUrl(url)) return false
        if (!wifiOnlyEnabled || isWifiConnected) return true
        return isDiskCached
    }

    /**
     * Disk caching is restricted to remote HTTP(S) progressive assets whose spec permits caching
     * (`cacheControl != "no-store"`). Local sidecars and HLS playlists bypass disk writes.
     */
    fun shouldWriteToDiskCache(spec: PluginAnimatedArtworkSpec, resolvedUrl: String?): Boolean {
        if (!spec.allowsDiskCache) return false
        if (!isRemoteUrl(resolvedUrl)) return false
        val clean = resolvedUrl.orEmpty().substringBefore('?').substringBefore('#').lowercase()
        if (clean.endsWith(".m3u8")) return false
        return true
    }
}

/**
 * Dedicated bounded LRU disk cache for animated album artwork under
 * `cacheDir/animated_artwork_cache`. Strictly isolated from `audio_stream_cache` and
 * `offline_downloads` so eviction or clearing never touches audio caches or permanent downloads.
 */
@OptIn(UnstableApi::class)
@Singleton
class AnimatedArtworkDiskCache @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Any()
    private val clearListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var simpleCache: SimpleCache? = null

    init {
        Thread(
            {
                if (mediaCacheDirectory().exists()) {
                    getOrCreateCache()
                }
            },
            "animated-artwork-cache-warm",
        ).apply {
            isDaemon = true
            start()
        }
    }

    fun cacheDirectory(): File = File(context.cacheDir, AnimatedArtworkCachePolicy.CACHE_DIR_NAME)

    /**
     * Dedicated subdirectory for Media3 [SimpleCache] spans so `SimpleCache.loadDirectory()`
     * (which deletes unrecognized files/directories in its root) never removes warm-cache index or
     * poster files under [cacheDirectory].
     */
    fun mediaCacheDirectory(): File = File(cacheDirectory(), MEDIA_SUBDIR_NAME)

    fun addClearListener(listener: () -> Unit) {
        clearListeners.addIfAbsent(listener)
    }

    fun removeClearListener(listener: () -> Unit) {
        clearListeners.remove(listener)
    }

    private fun getOrCreateCache(): SimpleCache? {
        simpleCache?.let { return it }
        return synchronized(lock) {
            simpleCache?.let { return@synchronized it }
            try {
                val dir = mediaCacheDirectory()
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val evictor = LeastRecentlyUsedCacheEvictor(AnimatedArtworkCachePolicy.DEFAULT_MAX_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(context)
                SimpleCache(dir, evictor, dbProvider).also { simpleCache = it }
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to initialize animated artwork disk cache: ${t.message}")
                null
            }
        }
    }

    /** Returns true when at least one cached byte span exists on disk for [mediaUrl]. */
    fun isCached(mediaUrl: String): Boolean {
        if (!AnimatedArtworkCachePolicy.isRemoteUrl(mediaUrl)) return false
        val cache = simpleCache ?: run {
            if (!mediaCacheDirectory().exists()) return false
            getOrCreateCache()
        } ?: return false
        return try {
            cache.getCachedSpans(mediaUrl).any { it.isCached && it.length > 0L }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Wraps [upstreamFactory] with the bounded animated artwork disk cache when [allowWrite] is
     * true; when [allowWrite] is false (`no-store`), returns [upstreamFactory] directly with zero
     * disk writes.
     */
    fun wrapDataSourceFactory(
        upstreamFactory: DataSource.Factory,
        allowWrite: Boolean,
        cacheOnly: Boolean = false,
    ): DataSource.Factory {
        if (!allowWrite && !cacheOnly) return upstreamFactory
        val cache = getOrCreateCache() ?: return upstreamFactory
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(if (cacheOnly) null else upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        if (allowWrite && !cacheOnly) {
            factory.setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache(cache)
                    .setFragmentSize(2L * 1024L * 1024L),
            )
        } else {
            factory.setCacheWriteDataSinkFactory(null)
        }
        return factory
    }

    fun currentSizeBytes(): Long = try {
        simpleCache?.cacheSpace ?: directorySizeBytes(cacheDirectory())
    } catch (_: Throwable) {
        0L
    }

    fun clear() {
        synchronized(lock) {
            try {
                simpleCache?.release()
            } catch (_: Throwable) {
            } finally {
                simpleCache = null
            }
            try {
                cacheDirectory().deleteRecursively()
            } catch (_: Throwable) {
            }
        }
        for (listener in clearListeners) {
            try {
                listener()
            } catch (_: Throwable) {
            }
        }
    }

    fun release() {
        synchronized(lock) {
            try {
                simpleCache?.release()
            } catch (_: Throwable) {
            } finally {
                simpleCache = null
            }
        }
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private companion object {
        const val TAG = "AnimatedArtworkCache"
        const val MEDIA_SUBDIR_NAME = "media"
    }
}
