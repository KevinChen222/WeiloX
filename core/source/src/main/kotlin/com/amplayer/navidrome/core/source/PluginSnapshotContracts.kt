package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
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
 * Local playback resume checkpoint for a podcast episode (persisted strictly in volatile plugin
 * snapshot cache, outside Room and backups).
 */
data class EpisodeResumeProgress(
    val episodeId: String,
    val podcastId: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long,
    val completed: Boolean = false,
) {
    init {
        require(episodeId.isNotBlank()) { "EpisodeResumeProgress episodeId must not be blank" }
        require(positionMs >= 0L) { "EpisodeResumeProgress positionMs must be >= 0" }
        require(durationMs >= 0L) { "EpisodeResumeProgress durationMs must be >= 0" }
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

    suspend fun loadUserSubscribedPodcastsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? = null

    suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {}

    /** Loads up to 24 deduplicated recently played albums, playlists & podcasts for [serverId]. */
    suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? = null

    /** Records an album, playlist, or podcast at the head of [serverId]'s deduplicated recent items list. */
    suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {}

    /** Convenience helper recording [podcast] at the head of [serverId]'s recently played items list. */
    suspend fun recordRecentlyPlayedPodcast(serverId: ServerId, podcast: Podcast) {
        recordRecentlyPlayedItem(serverId, PluginShelfItem.PodcastItem(podcast = podcast))
    }

    /** Replaces [serverId]'s deduplicated recently played albums, playlists & podcasts snapshot list. */
    suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {}

    /** Loads persisted per-episode resume checkpoints (keyed by episodeId) for [serverId]. */
    suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> = emptyMap()

    /** Upserts a single episode resume checkpoint for [serverId] (bounded to 200 most recent entries). */
    suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {}
}
