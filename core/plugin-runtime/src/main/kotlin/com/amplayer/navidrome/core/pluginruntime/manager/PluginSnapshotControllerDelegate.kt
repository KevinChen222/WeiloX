package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.collections.immutable.ImmutableList

/**
 * Delegates [PluginSnapshotStorageController] operations to [PluginSnapshotCacheStore] scoped by
 * `(pluginScopeKey, accountScopeKey)` and manages [PluginUninstallCleanupListener] registrations.
 */
internal class PluginSnapshotControllerDelegate(
    private val snapshotCacheStore: PluginSnapshotCacheStore?,
) : PluginSnapshotStorageController {

    internal val uninstallCleanupListeners = CopyOnWriteArraySet<PluginUninstallCleanupListener>()

    @Volatile
    internal var scopeResolver: (ServerId) -> Pair<String, String>? = { null }

    private fun resolveScope(serverId: ServerId): Pair<String, String>? = scopeResolver(serverId)

    override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> =
        snapshotCacheStore?.getSnapshotCacheUsageByServer().orEmpty()

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
        snapshotCacheStore?.clearSnapshotCache(serverId) ?: 0L

    override fun registerPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.add(listener)
    }

    override fun unregisterPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.remove(listener)
    }

    override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadHomeFeed(id, s)?.toSnapshotEntry() }

    override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveHomeFeed(id, s, feed) }
    }

    override suspend fun loadDailyRecommendSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginDailyRecommendSongs>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadDailyRecommendSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveDailyRecommendSongsSnapshot(serverId: ServerId, daily: PluginDailyRecommendSongs) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveDailyRecommendSongs(id, s, daily) }
    }

    override suspend fun loadUserPlaylistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginUserPlaylistsPage>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadUserPlaylists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveUserPlaylists(id, s, page) }
    }

    override suspend fun loadUserSavedAlbumsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Album>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSavedAlbums(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSavedAlbums(id, s, page) }
    }

    override suspend fun loadUserFollowedArtistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Artist>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadFollowedArtists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveFollowedArtists(id, s, page) }
    }

    override suspend fun loadUserLikedSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Song>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadLikedSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveLikedSongs(id, s, page) }
    }

    override suspend fun loadUserSubscribedPodcastsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSubscribedPodcasts(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSubscribedPodcasts(id, s, page) }
    }

    override suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadRecentCollectionsSnapshot(id, s)?.toSnapshotEntry() }

    override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.recordRecentCollection(id, s, item) }
    }

    override suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveRecentCollections(id, s, items) }
    }

    override suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadEpisodeResumeMap(id, s) }.orEmpty()

    override suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveEpisodeResumeProgress(id, s, progress) }
    }
}
