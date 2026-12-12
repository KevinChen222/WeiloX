package com.amplayer.navidrome.core.model

import kotlin.math.max

/**
 * User-selectable freshness tier governing the maximum age of non-audio remote server caches
 * before a lazy revisit triggers a refresh.
 */
enum class CacheRefreshPreset(
    val displayName: String,
    val description: String,
) {
    FAST("Fast", "Shorter refresh window so server changes sync sooner"),
    STANDARD("Standard", "Balances responsiveness, data usage, and content freshness"),
    DATA_SAVER("Data Saver", "Longer refresh window to minimize repeated requests"),
    ;

    companion object {
        fun fromNameOrDefault(raw: String?): CacheRefreshPreset =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: STANDARD
    }
}

/**
 * High-level storage buckets inside "Other Cache" (all server-fetched non-audio data).
 */
enum class OtherCacheCategory(val displayName: String) {
    ARTWORK("Artwork & Artist Images"),
    METADATA("Catalog, Artists & Album Lists"),
    LYRICS("Remote Lyrics"),
    PROBE("Track Spec Probes"),
}

/**
 * Completeness marker stored in the persistent cache freshness ledger so partial summaries
 * (for example an album stub from search results) are never treated as a full cached detail.
 */
enum class CacheCompleteness {
    UNKNOWN,
    PARTIAL,
    FULL,
    EMPTY_CONFIRMED,
    ;

    val isAuthoritative: Boolean
        get() = this == FULL || this == EMPTY_CONFIRMED

    companion object {
        fun fromNameOrDefault(raw: String?): CacheCompleteness =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/**
 * Per-resource maximum refresh TTL definitions across the three user presets.
 *
 * Expiry is strictly lazy: reaching TTL never triggers background polling; a refresh occurs only
 * when the resource is past its TTL and the user opens or consumes it again.
 */
enum class CacheResourceKind(
    val displayName: String,
    val category: OtherCacheCategory,
    val fastTtlMs: Long,
    val standardTtlMs: Long,
    val dataSaverTtlMs: Long,
    val triggerDescription: String,
    val showInSettingsTable: Boolean = true,
) {
    HOME_DYNAMIC_FEED(
        displayName = "Home Dynamic Shelves",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 15 * MINUTE_MS,
        standardTtlMs = 30 * MINUTE_MS,
        dataSaverTtlMs = 2 * HOUR_MS,
        triggerDescription = "Re-entering the corresponding home section",
    ),
    FAVORITES_AND_PLAYLISTS(
        displayName = "Favorites & Online Playlists",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 30 * MINUTE_MS,
        standardTtlMs = 1 * HOUR_MS,
        dataSaverTtlMs = 4 * HOUR_MS,
        triggerDescription = "Reopening Favorites or a playlist page",
    ),
    CATALOG_PAGED_LIST(
        displayName = "Paged Album Catalog",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 12 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 72 * HOUR_MS,
        triggerDescription = "Re-entering that sort or filtered list",
    ),
    ARTIST_ALBUMS(
        displayName = "Artist Pages & Discography",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 12 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 72 * HOUR_MS,
        triggerDescription = "Reopening an artist page",
    ),
    ALBUM_TRACKS(
        displayName = "Album Track Lists",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 24 * HOUR_MS,
        standardTtlMs = 72 * HOUR_MS,
        dataSaverTtlMs = 7 * DAY_MS,
        triggerDescription = "Reopening an album page or playing the full album",
    ),
    STATIC_DETAILS(
        displayName = "Details, Genres & Music Folders",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 3 * DAY_MS,
        standardTtlMs = 7 * DAY_MS,
        dataSaverTtlMs = 14 * DAY_MS,
        triggerDescription = "Reopening details or the folder list",
    ),
    REMOTE_ARTWORK(
        displayName = "Album Covers & Artist Images",
        category = OtherCacheCategory.ARTWORK,
        fastTtlMs = 14 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 60 * DAY_MS,
        triggerDescription = "Conditional revalidation when artwork is displayed again",
    ),
    REMOTE_LYRICS(
        displayName = "Remote & External Lyrics",
        category = OtherCacheCategory.LYRICS,
        fastTtlMs = 14 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 60 * DAY_MS,
        triggerDescription = "Reopening the lyrics view",
    ),
    REMOTE_LYRICS_MISSING(
        displayName = "Missing Lyrics Markers",
        category = OtherCacheCategory.LYRICS,
        fastTtlMs = 6 * HOUR_MS,
        standardTtlMs = 12 * HOUR_MS,
        dataSaverTtlMs = 24 * HOUR_MS,
        triggerDescription = "Reopening the lyrics view",
    ),
    REMOTE_TRACK_PROBE(
        displayName = "Track Spec Probes",
        category = OtherCacheCategory.PROBE,
        fastTtlMs = 30 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 30 * DAY_MS,
        triggerDescription = "Opening audio quality details or representative album probe",
    ),
    REMOTE_TRACK_PROBE_UNSUPPORTED(
        displayName = "Unsupported Probe Markers",
        category = OtherCacheCategory.PROBE,
        fastTtlMs = 24 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 24 * HOUR_MS,
        triggerDescription = "Reopening audio quality details",
        showInSettingsTable = false,
    ),
    SEARCH_SNAPSHOT(
        displayName = "Search Result Snapshots",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 10 * MINUTE_MS,
        standardTtlMs = 15 * MINUTE_MS,
        dataSaverTtlMs = 30 * MINUTE_MS,
        triggerDescription = "Searching the same keyword again",
    ),
    SERVER_CAPABILITIES(
        displayName = "Server Extensions & Capabilities",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 3 * DAY_MS,
        standardTtlMs = 7 * DAY_MS,
        dataSaverTtlMs = 14 * DAY_MS,
        triggerDescription = "Opening connection details or invoking an extension API",
        showInSettingsTable = false,
    ),
    ;

    fun ttlMs(preset: CacheRefreshPreset): Long = when (preset) {
        CacheRefreshPreset.FAST -> fastTtlMs
        CacheRefreshPreset.STANDARD -> standardTtlMs
        CacheRefreshPreset.DATA_SAVER -> dataSaverTtlMs
    }

    fun formattedTtl(preset: CacheRefreshPreset): String = formatCacheTtlDuration(ttlMs(preset))

    companion object {
        val settingsVisibleKinds: List<CacheResourceKind> = entries.filter { it.showInSettingsTable }
    }
}

private const val MINUTE_MS: Long = 60_000L
private const val HOUR_MS: Long = 60 * MINUTE_MS
private const val DAY_MS: Long = 24 * HOUR_MS

fun formatCacheTtlDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "Immediate"
    return when {
        durationMs >= 2 * DAY_MS && durationMs % DAY_MS == 0L -> "${durationMs / DAY_MS} d"
        durationMs % HOUR_MS == 0L -> "${durationMs / HOUR_MS} h"
        durationMs >= MINUTE_MS -> "${durationMs / MINUTE_MS} min"
        else -> "${max(1L, durationMs / 1_000L)} s"
    }
}

/**
 * Pure freshness check shared across Room ledger, artwork, lyrics, and probe caches.
 * Guards against clock rollback (`nowMs < validatedAtMs`) and non-positive timestamps.
 */
fun isCacheTimestampFresh(
    validatedAtEpochMs: Long,
    nowEpochMs: Long,
    ttlMs: Long,
): Boolean {
    if (validatedAtEpochMs <= 0L || ttlMs <= 0L) return false
    val ageMs = nowEpochMs - validatedAtEpochMs
    return ageMs in 0L until ttlMs
}

/**
 * Detailed storage accounting for "Other Cache" (all server-fetched non-audio cacheable data)
 * separated cleanly from protected local previews, offline downloads, and stream cache.
 */
data class OtherCacheUsageBreakdown(
    val remoteArtworkBytes: Long = 0L,
    val metadataBytes: Long = 0L,
    val lyricsBytes: Long = 0L,
    val probeBytes: Long = 0L,
    val localPreviewBytes: Long = 0L,
) {
    val totalOtherCacheBytes: Long
        get() = remoteArtworkBytes + metadataBytes + lyricsBytes + probeBytes
}

/**
 * Soft sub-quotas derived from the single user-configured "Other Cache" limit.
 * Remote artwork gets 85%, remote lyrics 10%, freshness ledger 2%, and track probes 3%
 * (5% combined for ledger + probe). Persistent synced catalog tables are never evicted.
 */
data class OtherCacheQuotaAllocation(
    val totalLimitBytes: Long,
    val remoteArtworkBytes: Long,
    val metadataBytes: Long,
    val lyricsBytes: Long,
    val probeBytes: Long,
    val localPreviewBytes: Long,
) {
    companion object {
        const val DEFAULT_LIMIT_MB: Int = 256
        const val MIN_LIMIT_MB: Int = 64
        const val MAX_LIMIT_MB: Int = 2048
        const val BYTES_PER_MB: Long = 1024L * 1024L

        fun clampLimitMb(limitMb: Int): Int = limitMb.coerceIn(MIN_LIMIT_MB, MAX_LIMIT_MB)

        fun forLimitMb(limitMb: Int): OtherCacheQuotaAllocation {
            val totalBytes = clampLimitMb(limitMb).toLong() * BYTES_PER_MB
            val artwork = (totalBytes * 85L) / 100L
            val lyrics = (totalBytes * 10L) / 100L
            val metadata = (totalBytes * 2L) / 100L
            val probe = (totalBytes - artwork - metadata - lyrics).coerceAtLeast(BYTES_PER_MB)
            // Keep Coil's local/generic preview cache bounded separately without shrinking remote artwork below 85%.
            val localPreview = (totalBytes / 8L).coerceIn(16L * BYTES_PER_MB, 128L * BYTES_PER_MB)
            return OtherCacheQuotaAllocation(
                totalLimitBytes = totalBytes,
                remoteArtworkBytes = artwork,
                metadataBytes = metadata,
                lyricsBytes = lyrics,
                probeBytes = probe,
                localPreviewBytes = localPreview,
            )
        }
    }
}

/**
 * Lightweight process-wide runtime policy mirror updated by `:app` DataStore preferences and
 * read by `:core:database`, `:core:subsonic`, `:core:lyrics`, `:core:playback`, and
 * `:core:designsystem-am` without introducing reverse module dependencies.
 */
object CacheRuntimePolicy {
    @Volatile
    var refreshPreset: CacheRefreshPreset = CacheRefreshPreset.STANDARD

    @Volatile
    var otherCacheLimitMb: Int = OtherCacheQuotaAllocation.DEFAULT_LIMIT_MB

    fun ttlMs(kind: CacheResourceKind): Long = kind.ttlMs(refreshPreset)

    fun quotaAllocation(): OtherCacheQuotaAllocation =
        OtherCacheQuotaAllocation.forLimitMb(otherCacheLimitMb)
}
