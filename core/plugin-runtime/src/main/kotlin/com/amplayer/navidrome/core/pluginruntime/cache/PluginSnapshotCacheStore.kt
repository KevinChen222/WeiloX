package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PluginPayloadSanitizer
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet

/**
 * Result returned when loading a cached plugin UI snapshot, pairing the cached domain value with
 * its timestamp and SWR freshness flag computed against [CacheRuntimePolicy] / [CacheRefreshPreset].
 */
data class CachedPluginSnapshot<T>(
    val value: T,
    val savedAtEpochMs: Long,
    val isFresh: Boolean,
    val accountScopeKey: String = PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
) {
    fun toSnapshotEntry(): PluginSnapshotEntry<T> = PluginSnapshotEntry(
        data = value,
        savedAtEpochMs = savedAtEpochMs,
        accountScopeKey = accountScopeKey,
    )
}

/**
 * Declarative per-`(pluginId, accountScopeKey)` SWR disk snapshot store backed by
 * [PluginSnapshotEngine]. Volatile page snapshots live under `context.cacheDir/plugin_snapshots/`,
 * while persistent user state (`RECENT_COLLECTIONS`, `EPISODE_RESUME`) lives under
 * `context.filesDir/plugin_user_state/` so OS/Settings cache clears never erase user history.
 */
class PluginSnapshotCacheStore(
    rootDir: File,
    persistentRootDir: File = defaultPersistentRootDir(rootDir),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    private val engine = PluginSnapshotEngine(
        cacheRootDir = rootDir,
        persistentRootDir = persistentRootDir,
        clockMs = clockMs,
        sanitizePayload = ::sanitizePayloadJson,
    )
    private val descriptors = PluginSnapshotDescriptors(clockMs = clockMs, zoneIdProvider = zoneIdProvider)
    private val recentAdoptionLocks = ConcurrentHashMap<String, Any>()

    internal val inMemorySlotCount: Int
        get() = engine.inMemorySlotCount

    // ==================== Slot Load & Save ====================

    fun loadHomeFeed(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.homeFeed, preset)
    fun loadHomeFeed(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadHomeFeed(it, accountScopeKey(authState), preset) }
    fun saveHomeFeed(pluginId: String, accountScopeKey: String, feed: PluginHomeShelfFeed) =
        engine.save(pluginId, accountScopeKey, descriptors.homeFeed, feed)
    fun saveHomeFeed(serverId: ServerId, authState: PluginAuthState, feed: PluginHomeShelfFeed) {
        serverId.pluginIdOrNull?.let { saveHomeFeed(it, accountScopeKey(authState), feed) }
    }
    fun clearHomeFeedSnapshots() = engine.clearSlotAcrossAllPlugins(SnapshotSlot.HOME_FEED)

    fun loadDailyRecommendSongs(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.dailyRecommendSongs, preset)
    fun loadDailyRecommendSongs(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadDailyRecommendSongs(it, accountScopeKey(authState), preset) }
    fun saveDailyRecommendSongs(pluginId: String, accountScopeKey: String, songs: PluginDailyRecommendSongs) =
        engine.save(pluginId, accountScopeKey, descriptors.dailyRecommendSongs, songs)
    fun saveDailyRecommendSongs(serverId: ServerId, authState: PluginAuthState, songs: PluginDailyRecommendSongs) {
        serverId.pluginIdOrNull?.let { saveDailyRecommendSongs(it, accountScopeKey(authState), songs) }
    }

    fun loadUserPlaylists(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.userPlaylists, preset)
    fun loadUserPlaylists(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadUserPlaylists(it, accountScopeKey(authState), preset) }
    fun saveUserPlaylists(pluginId: String, accountScopeKey: String, page: PluginUserPlaylistsPage) =
        engine.save(pluginId, accountScopeKey, descriptors.userPlaylists, page)
    fun saveUserPlaylists(serverId: ServerId, authState: PluginAuthState, page: PluginUserPlaylistsPage) {
        serverId.pluginIdOrNull?.let { saveUserPlaylists(it, accountScopeKey(authState), page) }
    }
    fun invalidateUserPlaylists(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.USER_PLAYLISTS)

    fun loadSavedAlbums(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.savedAlbums, preset)
    fun loadSavedAlbums(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadSavedAlbums(it, accountScopeKey(authState), preset) }
    fun saveSavedAlbums(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Album>) =
        engine.save(pluginId, accountScopeKey, descriptors.savedAlbums, page)
    fun saveSavedAlbums(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Album>) {
        serverId.pluginIdOrNull?.let { saveSavedAlbums(it, accountScopeKey(authState), page) }
    }
    fun invalidateSavedAlbums(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.SAVED_ALBUMS)

    fun loadFollowedArtists(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.followedArtists, preset)
    fun loadFollowedArtists(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadFollowedArtists(it, accountScopeKey(authState), preset) }
    fun saveFollowedArtists(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Artist>) =
        engine.save(pluginId, accountScopeKey, descriptors.followedArtists, page)
    fun saveFollowedArtists(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Artist>) {
        serverId.pluginIdOrNull?.let { saveFollowedArtists(it, accountScopeKey(authState), page) }
    }
    fun invalidateFollowedArtists(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.FOLLOWED_ARTISTS)

    fun loadLikedSongs(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.likedSongs, preset)
    fun loadLikedSongs(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadLikedSongs(it, accountScopeKey(authState), preset) }
    fun saveLikedSongs(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Song>) =
        engine.save(pluginId, accountScopeKey, descriptors.likedSongs, page)
    fun saveLikedSongs(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Song>) {
        serverId.pluginIdOrNull?.let { saveLikedSongs(it, accountScopeKey(authState), page) }
    }
    fun invalidateLikedSongs(pluginId: String, accountScopeKey: String) {
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.LIKED_SONGS)
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.LIKED_SONG_IDS)
    }

    fun loadLikedSongIds(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.likedSongIds, preset)
    fun loadLikedSongIds(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadLikedSongIds(it, accountScopeKey(authState), preset) }
    fun saveLikedSongIds(pluginId: String, accountScopeKey: String, ids: Set<String>) =
        engine.save(pluginId, accountScopeKey, descriptors.likedSongIds, ids.toImmutableSet())
    fun saveLikedSongIds(serverId: ServerId, authState: PluginAuthState, ids: Set<String>) {
        serverId.pluginIdOrNull?.let { saveLikedSongIds(it, accountScopeKey(authState), ids) }
    }

    fun loadSubscribedPodcasts(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, descriptors.subscribedPodcasts, preset)
    fun loadSubscribedPodcasts(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadSubscribedPodcasts(it, accountScopeKey(authState), preset) }
    fun saveSubscribedPodcasts(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Podcast>) =
        engine.save(pluginId, accountScopeKey, descriptors.subscribedPodcasts, page)
    fun saveSubscribedPodcasts(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Podcast>) {
        serverId.pluginIdOrNull?.let { saveSubscribedPodcasts(it, accountScopeKey(authState), page) }
    }
    fun invalidateSubscribedPodcasts(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.SUBSCRIBED_PODCASTS)

    // ==================== Podcast Episode Resume Progress ====================

    fun loadEpisodeResumeMap(pluginId: String, accountScopeKey: String): Map<String, EpisodeResumeProgress> =
        engine.load(pluginId, accountScopeKey, descriptors.episodeResume, CacheRuntimePolicy.refreshPreset)?.value ?: emptyMap()

    fun loadEpisodeResumeMap(serverId: ServerId, authState: PluginAuthState): Map<String, EpisodeResumeProgress> =
        serverId.pluginIdOrNull?.let { loadEpisodeResumeMap(it, accountScopeKey(authState)) } ?: emptyMap()

    fun saveEpisodeResumeProgress(
        pluginId: String,
        accountScopeKey: String,
        progress: EpisodeResumeProgress,
    ): Map<String, EpisodeResumeProgress> = engine.mutate(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        descriptor = descriptors.episodeResume,
        defaultValue = LinkedHashMap(),
    ) { existing ->
        val merged = LinkedHashMap<String, EpisodeResumeProgress>(existing.size + 1)
        merged.putAll(existing)
        merged[progress.episodeId] = progress
        val boundedList = merged.values.sortedByDescending { it.updatedAtMs }.take(MAX_EPISODE_RESUME_ENTRIES)
        val boundedMap = LinkedHashMap<String, EpisodeResumeProgress>(boundedList.size).apply {
            for (entry in boundedList) put(entry.episodeId, entry)
        }
        boundedMap to true
    }

    fun saveEpisodeResumeProgress(
        serverId: ServerId,
        authState: PluginAuthState,
        progress: EpisodeResumeProgress,
    ): Map<String, EpisodeResumeProgress> =
        serverId.pluginIdOrNull?.let { saveEpisodeResumeProgress(it, accountScopeKey(authState), progress) } ?: emptyMap()

    internal fun saveEpisodeResumeMap(
        pluginId: String,
        accountScopeKey: String,
        progressByEpisodeId: Map<String, EpisodeResumeProgress>,
    ) {
        engine.save(pluginId, accountScopeKey, descriptors.episodeResume, LinkedHashMap(progressByEpisodeId))
    }

    /**
     * Migrates persistent user state (`RECENT_COLLECTIONS` and `EPISODE_RESUME`) from
     * [fromScopeKey] to [targetScopeKey] (e.g. same-account `nickname` -> `account.id` upgrade).
     */
    fun migrateScopePersistentState(
        pluginId: String,
        fromScopeKey: String,
        targetScopeKey: String,
    ): Boolean = migrateScopePersistentStateInternal(
        pluginId = pluginId,
        fromScopeKey = fromScopeKey,
        targetScopeKey = targetScopeKey,
        adoptionLocks = recentAdoptionLocks,
        loadRecentSnapshot = ::loadRecentCollectionsSnapshot,
        saveRecentMerged = ::saveRecentCollections,
        deleteRecentSlot = { id, scope -> engine.deleteSlot(id, scope, SnapshotSlot.RECENT_COLLECTIONS) },
        loadEpisodeResume = ::loadEpisodeResumeMap,
        saveEpisodeResumeMerged = ::saveEpisodeResumeMap,
        deleteEpisodeResumeSlot = { id, scope -> engine.deleteSlot(id, scope, SnapshotSlot.EPISODE_RESUME) },
    )

    // ==================== Recently Played Collections ====================

    fun loadRecentCollectionsSnapshot(pluginId: String, accountScopeKey: String): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? =
        engine.load(pluginId, accountScopeKey, descriptors.recentCollections, CacheRuntimePolicy.refreshPreset)

    /**
     * Adopts any [SnapshotSlot.RECENT_COLLECTIONS] records written into provisional cold-start
     * scopes (`_guest`, `"anon"`, or `_authenticated`) into [targetScopeKey], merging by
     * `savedAtEpochMs` descending (preferring provisional entries on timestamp ties), deduplicating
     * by container key, and deleting consumed provisional slots so they cannot bleed into another
     * account later.
     *
     * Never copies from a concrete authenticated account scope to another account or to guest.
     */
    fun adoptProvisionalRecentCollections(
        pluginId: String,
        targetScopeKey: String,
    ): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? = adoptProvisionalRecentCollectionsInternal(
        pluginId = pluginId,
        targetScopeKey = targetScopeKey,
        adoptionLocks = recentAdoptionLocks,
        loadSnapshot = ::loadRecentCollectionsSnapshot,
        saveMerged = ::saveRecentCollections,
        deleteSlot = { id, scope -> engine.deleteSlot(id, scope, SnapshotSlot.RECENT_COLLECTIONS) },
    )

    fun loadRecentCollections(pluginId: String, accountScopeKey: String): ImmutableList<PluginShelfItem> =
        loadRecentCollectionsSnapshot(pluginId, accountScopeKey)?.value ?: persistentListOf()

    fun loadRecentCollections(serverId: ServerId, authState: PluginAuthState): ImmutableList<PluginShelfItem> =
        serverId.pluginIdOrNull?.let { loadRecentCollections(it, accountScopeKey(authState)) } ?: persistentListOf()

    fun saveRecentCollections(
        pluginId: String,
        accountScopeKey: String,
        items: List<PluginShelfItem>,
    ): ImmutableList<PluginShelfItem> {
        val deduped = dedupeRecentCollections(items)
        engine.save(pluginId, accountScopeKey, descriptors.recentCollections, deduped)
        return deduped
    }

    fun recordRecentCollection(pluginId: String, accountScopeKey: String, item: PluginShelfItem): ImmutableList<PluginShelfItem> =
        engine.mutate(pluginId, accountScopeKey, descriptors.recentCollections, persistentListOf(), strictSegments = true) { existing ->
            prependRecentCollection(existing, item) to true
        }

    fun recordRecentCollection(serverId: ServerId, authState: PluginAuthState, item: PluginShelfItem): ImmutableList<PluginShelfItem> =
        serverId.pluginIdOrNull?.let { recordRecentCollection(it, accountScopeKey(authState), item) } ?: persistentListOf()

    fun recordRecentAlbum(pluginId: String, accountScopeKey: String, album: Album): ImmutableList<PluginShelfItem> =
        recordRecentCollection(pluginId, accountScopeKey, PluginShelfItem.AlbumItem(album = album))

    fun recordRecentAlbum(serverId: ServerId, authState: PluginAuthState, album: Album): ImmutableList<PluginShelfItem> =
        serverId.pluginIdOrNull?.let { recordRecentAlbum(it, accountScopeKey(authState), album) } ?: persistentListOf()

    fun recordRecentPlaylist(pluginId: String, accountScopeKey: String, playlist: Playlist, subtitleOverride: String? = null) =
        recordRecentCollection(pluginId, accountScopeKey, PluginShelfItem.PlaylistItem(playlist, eyebrow = null, subtitleOverride = subtitleOverride))

    fun recordRecentPlaylist(serverId: ServerId, authState: PluginAuthState, playlist: Playlist, subtitleOverride: String? = null) =
        serverId.pluginIdOrNull?.let { recordRecentPlaylist(it, accountScopeKey(authState), playlist, subtitleOverride) } ?: persistentListOf()

    fun recordRecentPodcast(pluginId: String, accountScopeKey: String, podcast: Podcast, subtitleOverride: String? = null) =
        recordRecentCollection(pluginId, accountScopeKey, PluginShelfItem.PodcastItem(podcast, eyebrow = null, subtitleOverride = subtitleOverride))

    fun recordRecentPodcast(serverId: ServerId, authState: PluginAuthState, podcast: Podcast, subtitleOverride: String? = null) =
        serverId.pluginIdOrNull?.let { recordRecentPodcast(it, accountScopeKey(authState), podcast, subtitleOverride) } ?: persistentListOf()

    fun removeRecentCollection(pluginId: String, accountScopeKey: String, isPlaylist: Boolean, id: String) =
        removeRecentCollection(pluginId, accountScopeKey, kind = if (isPlaylist) "playlist" else "album", id = id)

    fun removeRecentCollection(pluginId: String, accountScopeKey: String, kind: String, id: String): ImmutableList<PluginShelfItem> {
        val normalizedKind = kind.trim().lowercase(Locale.ROOT).removeSuffix(":")
        val targetKey = if (normalizedKind.isEmpty() || id.startsWith("$normalizedKind:")) id else "$normalizedKind:$id"
        return engine.mutate(pluginId, accountScopeKey, descriptors.recentCollections, persistentListOf(), strictSegments = true) { existing ->
            val updated = existing.filterNot { recentCollectionKey(it) == targetKey }.toImmutableList()
            updated to (updated.size != existing.size)
        }
    }

    fun removeRecentPodcast(pluginId: String, accountScopeKey: String, podcastId: String) =
        removeRecentCollection(pluginId, accountScopeKey, kind = "podcast", id = podcastId)

    fun removeRecentPodcast(serverId: ServerId, authState: PluginAuthState, podcastId: String) =
        serverId.pluginIdOrNull?.let { removeRecentPodcast(it, accountScopeKey(authState), podcastId) } ?: persistentListOf()

    // ==================== Storage Accounting, Memory Trimming & Cleanup ====================

    fun trimMemory(keepPluginId: String? = null): Int = engine.trimMemory(keepPluginId)

    fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = engine.getUsageByServer()

    fun countEntriesForPlugin(pluginId: String): Int = engine.countEntriesForPlugin(pluginId)

    fun clearSnapshotCache(serverId: ServerId? = null): Long =
        if (serverId == null) {
            engine.clearAll(includePersistent = false)
        } else {
            serverId.pluginIdOrNull?.let(::clearPluginVolatileCaches) ?: 0L
        }

    fun clearVolatileCaches(): Long = engine.clearAll(includePersistent = false)

    fun clearPluginVolatileCaches(pluginId: String): Long =
        engine.clearPlugin(pluginId, includePersistent = false)

    fun clearScopeVolatileCaches(pluginId: String, accountScopeKey: String): Long =
        engine.clearScope(pluginId, accountScopeKey, includePersistent = false)

    fun deletePluginData(pluginId: String): Long =
        engine.clearPlugin(pluginId, includePersistent = true)

    fun clearPlugin(pluginId: String, includePersistent: Boolean = false): Long =
        engine.clearPlugin(pluginId, includePersistent = includePersistent)

    fun clearScope(
        pluginId: String,
        accountScopeKey: String,
        includePersistent: Boolean = false,
    ): Long = engine.clearScope(pluginId, accountScopeKey, includePersistent = includePersistent)

    internal fun sanitizePayloadJson(raw: String?): String? =
        PluginPayloadSanitizer.sanitize(
            raw = raw,
            maxChars = MAX_SNAPSHOT_PAYLOAD_CHARS,
            maxArrayElements = MAX_PAYLOAD_ARRAY_ELEMENTS,
        )

    companion object {
        const val SNAPSHOT_DIR_NAME: String = "plugin_snapshots"
        const val PERSISTENT_STATE_DIR_NAME: String = "plugin_user_state"
        private const val FALLBACK_PERSISTENT_SUBDIR_NAME: String = "@user_state"
        const val MAX_RECENT_COLLECTIONS: Int = 24
        const val MAX_EPISODE_RESUME_ENTRIES: Int = 200
        private const val MAX_SNAPSHOT_PAYLOAD_CHARS: Int = 16_384
        private const val MAX_PAYLOAD_ARRAY_ELEMENTS: Int = 16

        internal fun defaultPersistentRootDir(cacheRootDir: File): File =
            File(cacheRootDir, FALLBACK_PERSISTENT_SUBDIR_NAME)

        fun accountScopeKey(loggedIn: Boolean, accountId: String?): String {
            val normalizedAccount = if (loggedIn) {
                accountId?.trim()?.takeIf { it.isNotEmpty() } ?: "_authenticated"
            } else {
                "_guest"
            }
            val canonical = "v1|loggedIn=$loggedIn|account=$normalizedAccount"
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }

        fun accountScopeKey(authState: PluginAuthState): String {
            val identifier = authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
                ?: authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            return accountScopeKey(loggedIn = authState.loggedIn, accountId = identifier)
        }

        val GUEST_ACCOUNT_SCOPE_KEY: String = accountScopeKey(loggedIn = false, accountId = null)
        val AUTHENTICATED_FALLBACK_SCOPE_KEY: String = accountScopeKey(loggedIn = true, accountId = null)

        fun isAnonymousOrGuestScope(accountScopeKey: String): Boolean =
            accountScopeKey == GUEST_ACCOUNT_SCOPE_KEY ||
                accountScopeKey == PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE

        fun isProvisionalRecentScope(accountScopeKey: String): Boolean =
            isAnonymousOrGuestScope(accountScopeKey) ||
                accountScopeKey == AUTHENTICATED_FALLBACK_SCOPE_KEY

        internal fun provisionalRecentSourcesFor(targetScopeKey: String): List<String> =
            provisionalRecentSourcesForScope(targetScopeKey)
    }
}
