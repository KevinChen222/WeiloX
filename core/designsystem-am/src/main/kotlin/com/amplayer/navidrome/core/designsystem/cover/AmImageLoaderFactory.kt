package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkStorage
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClient
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Call
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

/**
 * Application-wide Coil 3 [ImageLoader] factory enforcing memory & disk guardrails:
 * - Memory cache capped at 12% of available app memory
 * - Local preview disk cache under `cacheDir/am_cover_cache` bounded dynamically by the active
 *   quota allocation while remote server covers live in `CoverArtworkCache` (70% allocation)
 * - Single shared [OkHttpClient] connection pool for both Subsonic covers and generic URLs
 */
@Singleton
class AmImageLoaderFactory @Inject constructor(
    @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
    @param:PluginOkHttpClient private val pluginOkHttpClient: OkHttpClient,
    private val subsonicCoverFetcherFactory: SubsonicCoverFetcher.Factory,
) {
    fun create(context: Context): ImageLoader {
        val quotaBytes = CoverArtworkStorage.coilQuotaBytes(readPersistedQuotaMb(context))
        val networkCallFactory = Call.Factory { request ->
            val segments = request.url.pathSegments
            val isSubsonicRest = segments.size >= 2 && segments[segments.lastIndex - 1] == "rest"
            if (isSubsonicRest) {
                okHttpClient.newSubsonicCall(request)
            } else {
                pluginOkHttpClient.newCall(request)
            }
        }
        return ImageLoader.Builder(context)
            .components {
                add(SubsonicCoverKeyer())
                add(subsonicCoverFetcherFactory)
                add(OkHttpNetworkFetcherFactory(callFactory = { networkCallFactory }))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_MAX_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve(DISK_CACHE_DIR_NAME).toOkioPath())
                    .maxSizeBytes(quotaBytes)
                    .build()
            }
            .build()
    }

    companion object {
        const val MEMORY_CACHE_MAX_PERCENT: Double = 0.12
        const val DEFAULT_DISK_CACHE_QUOTA_MB: Int = CoverArtworkStorage.DEFAULT_QUOTA_MB
        const val MIN_DISK_CACHE_QUOTA_MB: Int = CoverArtworkStorage.MIN_QUOTA_MB
        const val MAX_DISK_CACHE_QUOTA_MB: Int = CoverArtworkStorage.MAX_QUOTA_MB
        const val BYTES_PER_MB: Long = CoverArtworkStorage.BYTES_PER_MB
        const val DISK_CACHE_MAX_BYTES: Long = DEFAULT_DISK_CACHE_QUOTA_MB * BYTES_PER_MB
        const val DISK_CACHE_DIR_NAME: String = CoverArtworkStorage.DIRECTORY_NAME
        const val IMAGE_CACHE_PREFS_NAME: String = CoverArtworkStorage.PREFS_NAME
        const val KEY_IMAGE_CACHE_QUOTA_MB: String = CoverArtworkStorage.QUOTA_KEY
        const val KEY_OTHER_CACHE_QUOTA_MB: String = CoverArtworkStorage.OTHER_CACHE_QUOTA_KEY

        private val localPreviewTrimLock = Any()

        fun clampQuotaMb(limitMb: Int): Int = CoverArtworkStorage.clampQuotaMb(limitMb)

        fun readPersistedQuotaMb(context: Context): Int = CoverArtworkStorage.readQuotaMb(context)

        fun persistQuotaMb(context: Context, limitMb: Int): Int =
            CoverArtworkStorage.persistQuotaMb(context, limitMb)

        /**
         * Returns bytes used strictly by remote server cover artwork (`CoverArtworkCache`),
         * excluding local preview thumbnails stored in `cacheDir/am_cover_cache`.
         */
        fun getRemoteCoverCacheUsedBytes(context: Context): Long =
            CoverArtworkCache.diskUsedBytes(context)

        /**
         * Returns bytes used by local preview thumbnails and generic URLs in `cacheDir/am_cover_cache`.
         */
        fun getLocalPreviewCacheUsedBytes(context: Context): Long =
            computeDirectoryBytes(context.cacheDir.resolve(DISK_CACHE_DIR_NAME))

        fun getDiskCacheUsedBytes(context: Context): Long =
            getLocalPreviewCacheUsedBytes(context) + getRemoteCoverCacheUsedBytes(context)

        /**
         * Clears remote server artwork caches (disk + hot memory) and Coil's in-memory decoded
         * cache while preserving `cacheDir/am_cover_cache` local preview thumbnails.
         */
        fun clearRemoteCoverCache(context: Context) {
            CoverArtworkCache.clearDisk(context)
            runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
        }

        /**
         * Ensures both the remote cover cache and local preview cache stay within [limitMb].
         * Trims `CoverArtworkCache` to its 70% remote allocation and enforces the active local
         * preview quota on `cacheDir/am_cover_cache`.
         */
        fun trimDiskCacheToQuota(context: Context, limitMb: Int) {
            val clamped = clampQuotaMb(limitMb)
            CoverArtworkCache.trimDisk(context, clamped)
            val maxBytes = CoverArtworkStorage.coilQuotaBytes(clamped)
            val diskCache = runCatching { SingletonImageLoader.get(context).diskCache }.getOrNull()
            trimLocalPreviewCacheToQuota(
                cacheDir = context.cacheDir.resolve(DISK_CACHE_DIR_NAME),
                maxBytes = maxBytes,
                diskCache = diskCache,
            )
        }

        /**
         * Enforces the currently persisted local-preview quota on `cacheDir/am_cover_cache` before
         * writing [incomingBytes] into Coil's [diskCache]. Returns `false` if [incomingBytes]
         * alone cannot fit inside the active quota.
         */
        internal fun enforceDynamicLocalPreviewQuota(
            context: Context,
            diskCache: DiskCache,
            incomingBytes: Long,
        ): Boolean {
            val dynamicMaxBytes = CoverArtworkStorage.coilQuotaBytes(readPersistedQuotaMb(context))
            if (incomingBytes <= 0L || incomingBytes > dynamicMaxBytes) return false
            val reportedBytes = runCatching { diskCache.size }.getOrDefault(0L)
            if (dynamicMaxBytes >= diskCache.maxSize && reportedBytes + incomingBytes <= dynamicMaxBytes) {
                return true
            }
            trimLocalPreviewCacheToQuota(
                cacheDir = context.cacheDir.resolve(DISK_CACHE_DIR_NAME),
                maxBytes = dynamicMaxBytes,
                diskCache = diskCache,
                incomingBytes = incomingBytes,
            )
            return true
        }

        internal fun trimLocalPreviewCacheToQuota(
            cacheDir: File,
            maxBytes: Long,
            diskCache: DiskCache? = null,
            incomingBytes: Long = 0L,
        ) {
            val safeMaxBytes = maxBytes.coerceAtLeast(0L)
            val targetMaxBytes = (safeMaxBytes - incomingBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
            synchronized(localPreviewTrimLock) {
                val currentBytes = computeDirectoryBytes(cacheDir)
                val reportedBytes = runCatching { diskCache?.size ?: 0L }.getOrDefault(0L)
                if (currentBytes <= targetMaxBytes && reportedBytes <= targetMaxBytes) return

                val clearedViaCoil = if (diskCache != null) {
                    runCatching {
                        diskCache.clear()
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }

                if (!clearedViaCoil || computeDirectoryBytes(cacheDir) > targetMaxBytes) {
                    trimDirectoryToMaxBytes(cacheDir, targetMaxBytes)
                }
            }
        }

        /**
         * Clears Coil memory cache and all on-disk cover caches (remote + local previews).
         */
        fun clearDiskCache(context: Context) {
            clearRemoteCoverCache(context)
            val clearedViaCoil = runCatching {
                val diskCache = SingletonImageLoader.get(context).diskCache
                if (diskCache != null) {
                    diskCache.clear()
                    true
                } else {
                    false
                }
            }.getOrDefault(false)

            if (!clearedViaCoil) {
                val cacheDir = context.cacheDir.resolve(DISK_CACHE_DIR_NAME)
                trimDirectoryToMaxBytes(cacheDir, maxBytes = 0L)
            }
        }

        internal fun computeDirectoryBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            return dir.walkTopDown()
                .filter { it.isFile && !isDiskLruJournalFile(it.name) }
                .sumOf { it.length() }
        }

        internal fun trimDirectoryToMaxBytes(dir: File, maxBytes: Long) {
            if (!dir.exists()) return
            val files = dir.walkTopDown()
                .filter { it.isFile && !isDiskLruJournalFile(it.name) }
                .sortedBy { it.lastModified() }
                .toList()
            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= maxBytes) return
            for (file in files) {
                if (totalBytes <= maxBytes) break
                val size = file.length()
                if (file.delete()) {
                    totalBytes -= size
                }
            }
        }

        private fun isDiskLruJournalFile(fileName: String): Boolean =
            fileName == "journal" || fileName == "journal.tmp" || fileName == "journal.bkp"
    }
}
