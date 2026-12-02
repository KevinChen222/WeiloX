package com.amplayer.navidrome.core.designsystem.cover

import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CoverArtworkStorage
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
 * - Disk cache capped by user-configurable quota (`64..2048 MB`, default `256 MB`) under `cacheDir/am_cover_cache`
 * - Single shared [OkHttpClient] connection pool for both Subsonic covers and generic URLs
 */
@Singleton
class AmImageLoaderFactory @Inject constructor(
    @param:SharedOkHttpClient private val okHttpClient: OkHttpClient,
    private val subsonicCoverFetcherFactory: SubsonicCoverFetcher.Factory,
) {
    fun create(context: Context): ImageLoader {
        val quotaBytes = CoverArtworkStorage.coilQuotaBytes(readPersistedQuotaMb(context))
        val networkCallFactory = Call.Factory { request -> okHttpClient.newSubsonicCall(request) }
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

        fun clampQuotaMb(limitMb: Int): Int = CoverArtworkStorage.clampQuotaMb(limitMb)

        fun readPersistedQuotaMb(context: Context): Int = CoverArtworkStorage.readQuotaMb(context)

        fun persistQuotaMb(context: Context, limitMb: Int): Int {
            val clamped = clampQuotaMb(limitMb)
            context.getSharedPreferences(IMAGE_CACHE_PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_IMAGE_CACHE_QUOTA_MB, clamped)
                .apply()
            return clamped
        }

        fun getDiskCacheUsedBytes(context: Context): Long =
            computeDirectoryBytes(context.cacheDir.resolve(DISK_CACHE_DIR_NAME)) +
                CoverArtworkCache.diskUsedBytes(context)

        /**
         * Ensures the on-disk cover cache stays within [limitMb]. If current usage exceeds the new
         * limit, clears via Coil's [DiskCache] (preserving journal integrity) and falls back to
         * trimming oldest non-journal files when the singleton cache is unavailable.
         */
        fun trimDiskCacheToQuota(context: Context, limitMb: Int) {
            CoverArtworkCache.trimDisk(context, limitMb)
            val maxBytes = CoverArtworkStorage.coilQuotaBytes(limitMb)
            val cacheDir = context.cacheDir.resolve(DISK_CACHE_DIR_NAME)
            if (computeDirectoryBytes(cacheDir) <= maxBytes) return

            val clearedViaCoil = runCatching {
                val diskCache = SingletonImageLoader.get(context).diskCache
                if (diskCache != null) {
                    diskCache.clear()
                    true
                } else {
                    false
                }
            }.getOrDefault(false)

            if (!clearedViaCoil || computeDirectoryBytes(cacheDir) > maxBytes) {
                trimDirectoryToMaxBytes(cacheDir, maxBytes)
            }
        }

        /**
         * Clears both Coil memory cache and on-disk cover cache.
         */
        fun clearDiskCache(context: Context) {
            CoverArtworkCache.clearDisk(context)
            runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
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
