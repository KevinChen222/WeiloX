package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import kotlinx.collections.immutable.ImmutableList

/**
 * Aggregated per-source cache footprint (in bytes) across audio stream cache, cover artwork cache,
 * Room non-audio caches (lyrics/probe/freshness ledger), and plugin SWR disk snapshots.
 */
data class PluginPerSourceCacheStats(
    val serverId: ServerId,
    val streamCacheBytes: Long = 0L,
    val coverCacheBytes: Long = 0L,
    val databaseOtherCacheBytes: Long = 0L,
    val snapshotCacheBytes: Long = 0L,
) {
    val otherCacheBytes: Long
        get() = coverCacheBytes + databaseOtherCacheBytes + snapshotCacheBytes

    val totalBytes: Long
        get() = streamCacheBytes + otherCacheBytes
}

/**
 * Timestamped lightweight SWR disk snapshot scoped by `(pluginId, accountScopeKey)`.
 *
 * Snapshot payloads are strictly secret-free (never store cookies, tokens, `userVariables`, or
 * ephemeral stream URLs) and live exclusively under ephemeral cache storage outside Room/Backup.
 */
data class PluginSnapshotEntry<T>(
    val data: T,
    val savedAtEpochMs: Long,
    val accountScopeKey: String = ANONYMOUS_ACCOUNT_SCOPE,
) {
    fun isFreshAt(nowEpochMs: Long, ttlMs: Long): Boolean =
        isCacheTimestampFresh(
            validatedAtEpochMs = savedAtEpochMs,
            nowEpochMs = nowEpochMs,
            ttlMs = ttlMs,
        )

    companion object {
        const val ANONYMOUS_ACCOUNT_SCOPE: String = "anon"
    }
}

/**
 * Cleanup callback invoked when a plugin source is uninstalled so external storage subsystems
 * (stream cache, cover cache, Room other cache) can purge orphaned per-source entries.
 */
fun interface PluginUninstallCleanupListener {
    suspend fun onPluginUninstalled(pluginId: String, serverId: ServerId)
}

/**
 * Per-`(pluginId, accountScopeKey)` lightweight SWR disk snapshot & storage accounting controller
 * implemented by `:core:plugin-runtime` and exposed through [PluginManager].
 *
 * All methods have safe no-op defaults so test doubles and standalone builds compile cleanly.
 */
interface PluginSnapshotStorageController {
    /** Returns snapshot disk usage in bytes grouped by plugin [ServerId]. */
    suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = emptyMap()

    /**
     * Clears snapshot cache files for [serverId], or all plugin sources when [serverId] is `null`.
     * Returns total freed bytes.
     */
    suspend fun clearSnapshotCache(serverId: ServerId? = null): Long = 0L

    /** Registers a callback notified when a plugin is uninstalled so caches can be purged. */
    fun registerPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {}

    /** Unregisters a previously registered uninstall cleanup listener. */
    fun unregisterPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {}

    // --- Lightweight SWR Disk Snapshots (active account scope resolved by runtime) ---

    suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? = null

    suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {}

    suspend fun loadDailyRecommendSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginDailyRecommendSongs>? = null

    suspend fun saveDailyRecommendSongsSnapshot(serverId: ServerId, daily: PluginDailyRecommendSongs) {}

    suspend fun loadUserPlaylistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginUserPlaylistsPage>? = null

    suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {}

    suspend fun loadUserSavedAlbumsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Album>>? = null

    suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {}

    suspend fun loadUserFollowedArtistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Artist>>? = null

    suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {}

    suspend fun loadUserLikedSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Song>>? = null

    suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {}

    /** Loads up to 24 deduplicated recently played/opened albums & playlists for [serverId]. */
    suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? = null

    /** Records an album or playlist at the head of [serverId]'s deduplicated recent items list. */
    suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {}

    /** Replaces [serverId]'s deduplicated recently played albums & playlists snapshot list. */
    suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {}
}
