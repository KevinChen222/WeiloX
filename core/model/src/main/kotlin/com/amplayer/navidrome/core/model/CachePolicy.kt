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
    FAST("较快", "缩短刷新周期，服务端改动更快同步"),
    STANDARD("标准", "平衡响应速度、流量消耗与内容新鲜度"),
    DATA_SAVER("省流", "延长刷新周期，最大程度减少重复请求"),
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
    ARTWORK("封面与艺人图"),
    METADATA("目录、歌手与专辑列表"),
    LYRICS("远程歌词"),
    PROBE("音轨规格探测"),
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
        displayName = "首页动态榜单",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 15 * MINUTE_MS,
        standardTtlMs = 30 * MINUTE_MS,
        dataSaverTtlMs = 2 * HOUR_MS,
        triggerDescription = "重新进入主页对应分区",
    ),
    FAVORITES_AND_PLAYLISTS(
        displayName = "收藏与在线歌单",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 30 * MINUTE_MS,
        standardTtlMs = 1 * HOUR_MS,
        dataSaverTtlMs = 4 * HOUR_MS,
        triggerDescription = "重新点开收藏或歌单页",
    ),
    CATALOG_PAGED_LIST(
        displayName = "专辑分页目录",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 12 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 72 * HOUR_MS,
        triggerDescription = "重新进入该排序或筛选列表",
    ),
    ARTIST_ALBUMS(
        displayName = "歌手页与专辑列表",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 12 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 72 * HOUR_MS,
        triggerDescription = "重新点开歌手页",
    ),
    ALBUM_TRACKS(
        displayName = "专辑内曲目列表",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 24 * HOUR_MS,
        standardTtlMs = 72 * HOUR_MS,
        dataSaverTtlMs = 7 * DAY_MS,
        triggerDescription = "重新点开专辑页或整专播放",
    ),
    STATIC_DETAILS(
        displayName = "详情、曲风与音乐目录",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 3 * DAY_MS,
        standardTtlMs = 7 * DAY_MS,
        dataSaverTtlMs = 14 * DAY_MS,
        triggerDescription = "重新点开详情或目录列表",
    ),
    REMOTE_ARTWORK(
        displayName = "专辑封面与艺人图",
        category = OtherCacheCategory.ARTWORK,
        fastTtlMs = 14 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 60 * DAY_MS,
        triggerDescription = "封面再次展示时条件校验",
    ),
    REMOTE_LYRICS(
        displayName = "远程与外源歌词",
        category = OtherCacheCategory.LYRICS,
        fastTtlMs = 14 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 60 * DAY_MS,
        triggerDescription = "重新打开歌词面板",
    ),
    REMOTE_LYRICS_MISSING(
        displayName = "无歌词记录",
        category = OtherCacheCategory.LYRICS,
        fastTtlMs = 6 * HOUR_MS,
        standardTtlMs = 12 * HOUR_MS,
        dataSaverTtlMs = 24 * HOUR_MS,
        triggerDescription = "重新打开歌词面板",
    ),
    REMOTE_TRACK_PROBE(
        displayName = "音轨规格探测",
        category = OtherCacheCategory.PROBE,
        fastTtlMs = 30 * DAY_MS,
        standardTtlMs = 30 * DAY_MS,
        dataSaverTtlMs = 30 * DAY_MS,
        triggerDescription = "打开音质详情或专辑代表曲探测",
    ),
    REMOTE_TRACK_PROBE_UNSUPPORTED(
        displayName = "不支持探测记录",
        category = OtherCacheCategory.PROBE,
        fastTtlMs = 24 * HOUR_MS,
        standardTtlMs = 24 * HOUR_MS,
        dataSaverTtlMs = 24 * HOUR_MS,
        triggerDescription = "重新打开音质详情",
        showInSettingsTable = false,
    ),
    SEARCH_SNAPSHOT(
        displayName = "搜索结果快照",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 10 * MINUTE_MS,
        standardTtlMs = 15 * MINUTE_MS,
        dataSaverTtlMs = 30 * MINUTE_MS,
        triggerDescription = "再次搜索同一关键词",
    ),
    SERVER_CAPABILITIES(
        displayName = "服务器扩展能力",
        category = OtherCacheCategory.METADATA,
        fastTtlMs = 3 * DAY_MS,
        standardTtlMs = 7 * DAY_MS,
        dataSaverTtlMs = 14 * DAY_MS,
        triggerDescription = "打开连接详情或调用扩展接口",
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
    if (durationMs <= 0L) return "立即"
    return when {
        durationMs >= 2 * DAY_MS && durationMs % DAY_MS == 0L -> "${durationMs / DAY_MS} 天"
        durationMs % HOUR_MS == 0L -> "${durationMs / HOUR_MS} 小时"
        durationMs >= MINUTE_MS -> "${durationMs / MINUTE_MS} 分钟"
        else -> "${max(1L, durationMs / 1_000L)} 秒"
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
