package com.amplayer.navidrome.core.network

import android.content.Context
import android.content.SharedPreferences
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import java.io.File

/** Storage and quota shared by the remote artwork loader and the cache settings screen. */
object CoverArtworkStorage {
    const val DIRECTORY_NAME = "am_cover_cache"
    const val PREFS_NAME = "am_image_cache_prefs"
    const val OTHER_CACHE_QUOTA_KEY = "other_cache_quota_mb"
    const val QUOTA_KEY = "image_cache_quota_mb"
    const val DEFAULT_QUOTA_MB = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB
    const val MIN_QUOTA_MB = OtherCacheQuotaAllocation.MIN_LIMIT_MB
    const val MAX_QUOTA_MB = OtherCacheQuotaAllocation.MAX_LIMIT_MB
    const val BYTES_PER_MB = OtherCacheQuotaAllocation.BYTES_PER_MB

    fun clampQuotaMb(quotaMb: Int): Int = OtherCacheQuotaAllocation.clampLimitMb(quotaMb)

    fun readQuotaMb(context: Context): Int = readQuotaMb(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
    )

    internal fun readQuotaMb(prefs: SharedPreferences): Int {
        val raw = when {
            prefs.contains(OTHER_CACHE_QUOTA_KEY) -> prefs.getInt(OTHER_CACHE_QUOTA_KEY, DEFAULT_QUOTA_MB)
            prefs.contains(QUOTA_KEY) -> prefs.getInt(QUOTA_KEY, DEFAULT_QUOTA_MB)
            else -> DEFAULT_QUOTA_MB
        }
        return clampQuotaMb(raw)
    }

    fun persistQuotaMb(context: Context, limitMb: Int): Int = persistQuotaMb(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        limitMb,
    )

    internal fun persistQuotaMb(prefs: SharedPreferences, limitMb: Int): Int {
        val clamped = clampQuotaMb(limitMb)
        prefs.edit()
            .putInt(OTHER_CACHE_QUOTA_KEY, clamped)
            .putInt(QUOTA_KEY, clamped)
            .apply()
        CacheRuntimePolicy.otherCacheLimitMb = clamped
        return clamped
    }

    // Local preview thumbnails stay bounded separately from remote server cover artwork.
    fun coilQuotaBytes(quotaMb: Int): Long =
        OtherCacheQuotaAllocation.forLimitMb(quotaMb).localPreviewBytes

    // Remote cover artwork receives 70% of the configured "Other Cache" quota.
    fun remoteQuotaBytes(quotaMb: Int): Long =
        OtherCacheQuotaAllocation.forLimitMb(quotaMb).remoteArtworkBytes

    internal fun remoteDirectory(context: Context): File =
        context.cacheDir.resolve("${DIRECTORY_NAME}_remote_v1")
}

internal data class ArtworkValidationMeta(
    val validatedAtEpochMs: Long,
    val etag: String? = null,
    val lastModified: String? = null,
)

internal data class DiskMetaRecord(
    val validation: ArtworkValidationMeta,
    val serverId: String? = null,
)
