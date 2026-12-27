package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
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
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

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
 * Declarative per-`(pluginId, accountScopeKey)` SWR disk snapshot store rooted under
 * `context.cacheDir/plugin_snapshots/<pluginId>/`, backed by [PluginSnapshotEngine].
 */
class PluginSnapshotCacheStore(
    rootDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    private val engine = PluginSnapshotEngine(
        rootDir = rootDir,
        clockMs = clockMs,
        sanitizePayload = ::sanitizePayloadJson,
    )
    private val recentAdoptionLocks = ConcurrentHashMap<String, Any>()

    internal val inMemorySlotCount: Int
        get() = engine.inMemorySlotCount

    private val homeFeedDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.HOME_FEED,
        serializer = SnapshotHomeFeedDto.serializer(),
        ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
        toDto = { feed: PluginHomeShelfFeed, sanitize -> feed.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
    )

    private val dailyRecommendSongsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.DAILY_RECOMMEND_SONGS,
        serializer = SnapshotDailyRecommendSongsDto.serializer(),
        ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
        toDto = { daily: PluginDailyRecommendSongs, sanitize -> daily.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
        postCheckFreshness = { loaded ->
            val zone = zoneIdProvider()
            val savedDay = Instant.ofEpochMilli(loaded.savedAtEpochMs).atZone(zone).minusHours(4L).toLocalDate()
            val nowDay = Instant.ofEpochMilli(clockMs()).atZone(zone).minusHours(4L).toLocalDate()
            if (savedDay == nowDay) loaded else loaded.copy(isFresh = false)
        },
    )

    private val userPlaylistsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.USER_PLAYLISTS,
        serializer = SnapshotUserPlaylistsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginUserPlaylistsPage -> page.page == 1 },
        toDto = { page, sanitize -> page.toDto(sanitize) },
        toDomain = { pluginId, dto -> dto.toDomain(ServerId.forPlugin(pluginId)) },
    )

    private val savedAlbumsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.SAVED_ALBUMS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotAlbumDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Album> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    private val followedArtistsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.FOLLOWED_ARTISTS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotArtistDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Artist> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    private val likedSongsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.LIKED_SONGS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotSongDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Song> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    private val likedSongIdsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.LIKED_SONG_IDS,
        serializer = ListSerializer(String.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        toDto = { ids: ImmutableSet<String>, _ -> ids.toList() },
        toDomain = { _, list -> list.toImmutableSet() },
    )

    private val subscribedPodcastsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.SUBSCRIBED_PODCASTS,
        serializer = SnapshotCatalogPageDto.serializer(SnapshotPodcastDto.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        shouldSave = { page: PluginCatalogPage<Podcast> -> page.page == 1 },
        toDto = { page, sanitize ->
            SnapshotCatalogPageDto(items = page.items.map { it.toDto(sanitize) }, isEnd = page.isEnd)
        },
        toDomain = { pluginId, dto ->
            val sid = ServerId.forPlugin(pluginId)
            PluginCatalogPage(items = dto.items.mapNotNull { it.toDomain(sid) }.toImmutableList(), page = 1, isEnd = dto.isEnd)
        },
    )

    private val episodeResumeDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.EPISODE_RESUME,
        serializer = ListSerializer(SnapshotEpisodeResumeDto.serializer()),
        ttlKind = null,
        toDto = { map: Map<String, EpisodeResumeProgress>, _ ->
            map.values.sortedByDescending { it.updatedAtMs }.take(MAX_EPISODE_RESUME_ENTRIES).map { it.toDto() }
        },
        toDomain = { _, dtos ->
            LinkedHashMap<String, EpisodeResumeProgress>(dtos.size).apply {
                for (dto in dtos) {
                    val domain = dto.toDomain() ?: continue
                    put(domain.episodeId, domain)
                    if (size >= MAX_EPISODE_RESUME_ENTRIES) break
                }
            }
        },
    )

    private val recentCollectionsDescriptor = SnapshotSlotDescriptor(
        slot = SnapshotSlot.RECENT_COLLECTIONS,
        serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
        ttlKind = null,
        toDto = { list: ImmutableList<PluginShelfItem>, sanitize -> list.map { it.toDto(sanitize) } },
        toDomain = { pluginId, dtos ->
            val sid = ServerId.forPlugin(pluginId)
            dtos.mapNotNull { it.toDomain(sid) }.take(MAX_RECENT_COLLECTIONS).toImmutableList()
        },
    )

    // ==================== Slot Load & Save ====================

    fun loadHomeFeed(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, homeFeedDescriptor, preset)
    fun loadHomeFeed(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadHomeFeed(it, accountScopeKey(authState), preset) }
    fun saveHomeFeed(pluginId: String, accountScopeKey: String, feed: PluginHomeShelfFeed) =
        engine.save(pluginId, accountScopeKey, homeFeedDescriptor, feed)
    fun saveHomeFeed(serverId: ServerId, authState: PluginAuthState, feed: PluginHomeShelfFeed) {
        serverId.pluginIdOrNull?.let { saveHomeFeed(it, accountScopeKey(authState), feed) }
    }
    fun clearHomeFeedSnapshots() = engine.clearSlotAcrossAllPlugins(SnapshotSlot.HOME_FEED)

    fun loadDailyRecommendSongs(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, dailyRecommendSongsDescriptor, preset)
    fun loadDailyRecommendSongs(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadDailyRecommendSongs(it, accountScopeKey(authState), preset) }
    fun saveDailyRecommendSongs(pluginId: String, accountScopeKey: String, songs: PluginDailyRecommendSongs) =
        engine.save(pluginId, accountScopeKey, dailyRecommendSongsDescriptor, songs)
    fun saveDailyRecommendSongs(serverId: ServerId, authState: PluginAuthState, songs: PluginDailyRecommendSongs) {
        serverId.pluginIdOrNull?.let { saveDailyRecommendSongs(it, accountScopeKey(authState), songs) }
    }

    fun loadUserPlaylists(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, userPlaylistsDescriptor, preset)
    fun loadUserPlaylists(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadUserPlaylists(it, accountScopeKey(authState), preset) }
    fun saveUserPlaylists(pluginId: String, accountScopeKey: String, page: PluginUserPlaylistsPage) =
        engine.save(pluginId, accountScopeKey, userPlaylistsDescriptor, page)
    fun saveUserPlaylists(serverId: ServerId, authState: PluginAuthState, page: PluginUserPlaylistsPage) {
        serverId.pluginIdOrNull?.let { saveUserPlaylists(it, accountScopeKey(authState), page) }
    }
    fun invalidateUserPlaylists(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.USER_PLAYLISTS)

    fun loadSavedAlbums(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, savedAlbumsDescriptor, preset)
    fun loadSavedAlbums(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadSavedAlbums(it, accountScopeKey(authState), preset) }
    fun saveSavedAlbums(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Album>) =
        engine.save(pluginId, accountScopeKey, savedAlbumsDescriptor, page)
    fun saveSavedAlbums(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Album>) {
        serverId.pluginIdOrNull?.let { saveSavedAlbums(it, accountScopeKey(authState), page) }
    }
    fun invalidateSavedAlbums(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.SAVED_ALBUMS)

    fun loadFollowedArtists(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, followedArtistsDescriptor, preset)
    fun loadFollowedArtists(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadFollowedArtists(it, accountScopeKey(authState), preset) }
    fun saveFollowedArtists(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Artist>) =
        engine.save(pluginId, accountScopeKey, followedArtistsDescriptor, page)
    fun saveFollowedArtists(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Artist>) {
        serverId.pluginIdOrNull?.let { saveFollowedArtists(it, accountScopeKey(authState), page) }
    }
    fun invalidateFollowedArtists(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.FOLLOWED_ARTISTS)

    fun loadLikedSongs(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, likedSongsDescriptor, preset)
    fun loadLikedSongs(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadLikedSongs(it, accountScopeKey(authState), preset) }
    fun saveLikedSongs(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Song>) =
        engine.save(pluginId, accountScopeKey, likedSongsDescriptor, page)
    fun saveLikedSongs(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Song>) {
        serverId.pluginIdOrNull?.let { saveLikedSongs(it, accountScopeKey(authState), page) }
    }
    fun invalidateLikedSongs(pluginId: String, accountScopeKey: String) {
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.LIKED_SONGS)
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.LIKED_SONG_IDS)
    }

    fun loadLikedSongIds(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, likedSongIdsDescriptor, preset)
    fun loadLikedSongIds(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadLikedSongIds(it, accountScopeKey(authState), preset) }
    fun saveLikedSongIds(pluginId: String, accountScopeKey: String, ids: Set<String>) =
        engine.save(pluginId, accountScopeKey, likedSongIdsDescriptor, ids.toImmutableSet())
    fun saveLikedSongIds(serverId: ServerId, authState: PluginAuthState, ids: Set<String>) {
        serverId.pluginIdOrNull?.let { saveLikedSongIds(it, accountScopeKey(authState), ids) }
    }

    fun loadSubscribedPodcasts(pluginId: String, accountScopeKey: String, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        engine.load(pluginId, accountScopeKey, subscribedPodcastsDescriptor, preset)
    fun loadSubscribedPodcasts(serverId: ServerId, authState: PluginAuthState, preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset) =
        serverId.pluginIdOrNull?.let { loadSubscribedPodcasts(it, accountScopeKey(authState), preset) }
    fun saveSubscribedPodcasts(pluginId: String, accountScopeKey: String, page: PluginCatalogPage<Podcast>) =
        engine.save(pluginId, accountScopeKey, subscribedPodcastsDescriptor, page)
    fun saveSubscribedPodcasts(serverId: ServerId, authState: PluginAuthState, page: PluginCatalogPage<Podcast>) {
        serverId.pluginIdOrNull?.let { saveSubscribedPodcasts(it, accountScopeKey(authState), page) }
    }
    fun invalidateSubscribedPodcasts(pluginId: String, accountScopeKey: String) =
        engine.deleteSlot(pluginId, accountScopeKey, SnapshotSlot.SUBSCRIBED_PODCASTS)

    // ==================== Podcast Episode Resume Progress ====================

    fun loadEpisodeResumeMap(pluginId: String, accountScopeKey: String): Map<String, EpisodeResumeProgress> =
        engine.load(pluginId, accountScopeKey, episodeResumeDescriptor, CacheRuntimePolicy.refreshPreset)?.value ?: emptyMap()

    fun loadEpisodeResumeMap(serverId: ServerId, authState: PluginAuthState): Map<String, EpisodeResumeProgress> =
        serverId.pluginIdOrNull?.let { loadEpisodeResumeMap(it, accountScopeKey(authState)) } ?: emptyMap()

    fun saveEpisodeResumeProgress(
        pluginId: String,
        accountScopeKey: String,
        progress: EpisodeResumeProgress,
    ): Map<String, EpisodeResumeProgress> = engine.mutate(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        descriptor = episodeResumeDescriptor,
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

    // ==================== Recently Played Collections ====================

    fun loadRecentCollectionsSnapshot(pluginId: String, accountScopeKey: String): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? =
        engine.load(pluginId, accountScopeKey, recentCollectionsDescriptor, CacheRuntimePolicy.refreshPreset)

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
    ): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? {
        val provisionalSources = provisionalRecentSourcesFor(targetScopeKey)
        if (provisionalSources.isEmpty()) {
            return loadRecentCollectionsSnapshot(pluginId, targetScopeKey)
        }
        val lock = recentAdoptionLocks.computeIfAbsent(pluginId) { Any() }
        return synchronized(lock) {
            val nonEmptyProvisional = ArrayList<Pair<String, CachedPluginSnapshot<ImmutableList<PluginShelfItem>>>>(
                provisionalSources.size,
            )
            for (fromScope in provisionalSources) {
                val snap = loadRecentCollectionsSnapshot(pluginId, fromScope)
                if (snap != null && snap.value.isNotEmpty()) {
                    nonEmptyProvisional.add(fromScope to snap)
                }
            }
            if (nonEmptyProvisional.isEmpty()) {
                return@synchronized loadRecentCollectionsSnapshot(pluginId, targetScopeKey)
            }

            val existingTarget = loadRecentCollectionsSnapshot(pluginId, targetScopeKey)
            data class MergeSource(
                val items: List<PluginShelfItem>,
                val savedAtEpochMs: Long,
                val isProvisional: Boolean,
                val sourceOrder: Int,
            )

            val sources = ArrayList<MergeSource>(nonEmptyProvisional.size + 1)
            nonEmptyProvisional.forEachIndexed { idx, (_, snap) ->
                sources.add(
                    MergeSource(
                        items = snap.value,
                        savedAtEpochMs = snap.savedAtEpochMs,
                        isProvisional = true,
                        sourceOrder = idx,
                    ),
                )
            }
            if (existingTarget != null && existingTarget.value.isNotEmpty()) {
                sources.add(
                    MergeSource(
                        items = existingTarget.value,
                        savedAtEpochMs = existingTarget.savedAtEpochMs,
                        isProvisional = false,
                        sourceOrder = Int.MAX_VALUE,
                    ),
                )
            }

            sources.sortWith(
                compareByDescending<MergeSource> { it.savedAtEpochMs }
                    .thenByDescending { it.isProvisional }
                    .thenBy { it.sourceOrder },
            )

            val merged = buildList(MAX_RECENT_COLLECTIONS) {
                val seen = HashSet<String>(MAX_RECENT_COLLECTIONS)
                for (src in sources) {
                    for (item in src.items) {
                        if (size >= MAX_RECENT_COLLECTIONS) break
                        if (seen.add(recentCollectionKey(item))) add(item)
                    }
                    if (size >= MAX_RECENT_COLLECTIONS) break
                }
            }.toImmutableList()

            saveRecentCollections(pluginId, targetScopeKey, merged)
            for ((fromScope, _) in nonEmptyProvisional) {
                engine.deleteSlot(pluginId, fromScope, SnapshotSlot.RECENT_COLLECTIONS)
            }
            loadRecentCollectionsSnapshot(pluginId, targetScopeKey)
        }
    }

    fun loadRecentCollections(pluginId: String, accountScopeKey: String): ImmutableList<PluginShelfItem> =
        loadRecentCollectionsSnapshot(pluginId, accountScopeKey)?.value ?: persistentListOf()

    fun loadRecentCollections(serverId: ServerId, authState: PluginAuthState): ImmutableList<PluginShelfItem> =
        serverId.pluginIdOrNull?.let { loadRecentCollections(it, accountScopeKey(authState)) } ?: persistentListOf()

    fun saveRecentCollections(
        pluginId: String,
        accountScopeKey: String,
        items: List<PluginShelfItem>,
    ): ImmutableList<PluginShelfItem> {
        val deduped = buildList(MAX_RECENT_COLLECTIONS) {
            val seen = HashSet<String>()
            for (item in items) {
                if (size >= MAX_RECENT_COLLECTIONS) break
                if (seen.add(recentCollectionKey(item))) add(item)
            }
        }.toImmutableList()
        engine.save(pluginId, accountScopeKey, recentCollectionsDescriptor, deduped)
        return deduped
    }

    fun recordRecentCollection(pluginId: String, accountScopeKey: String, item: PluginShelfItem): ImmutableList<PluginShelfItem> =
        engine.mutate(pluginId, accountScopeKey, recentCollectionsDescriptor, persistentListOf(), strictSegments = true) { existing ->
            val targetKey = recentCollectionKey(item)
            val updated = buildList(MAX_RECENT_COLLECTIONS) {
                add(item)
                for (entry in existing) {
                    if (size >= MAX_RECENT_COLLECTIONS) break
                    if (recentCollectionKey(entry) != targetKey) add(entry)
                }
            }.toImmutableList()
            updated to true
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
        return engine.mutate(pluginId, accountScopeKey, recentCollectionsDescriptor, persistentListOf(), strictSegments = true) { existing ->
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
        if (serverId == null) engine.clearAll() else (serverId.pluginIdOrNull?.let(::clearPlugin) ?: 0L)

    fun clearPlugin(pluginId: String): Long = engine.clearPlugin(pluginId)

    fun clearScope(pluginId: String, accountScopeKey: String): Long = engine.clearScope(pluginId, accountScopeKey)

    internal fun sanitizePayloadJson(raw: String?): String? =
        PluginPayloadSanitizer.sanitize(
            raw = raw,
            maxChars = MAX_SNAPSHOT_PAYLOAD_CHARS,
            maxArrayElements = MAX_PAYLOAD_ARRAY_ELEMENTS,
        )

    companion object {
        const val SNAPSHOT_DIR_NAME: String = "plugin_snapshots"
        const val MAX_RECENT_COLLECTIONS: Int = 24
        const val MAX_EPISODE_RESUME_ENTRIES: Int = 200
        private const val MAX_SNAPSHOT_PAYLOAD_CHARS: Int = 16_384
        private const val MAX_PAYLOAD_ARRAY_ELEMENTS: Int = 16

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

        internal fun provisionalRecentSourcesFor(targetScopeKey: String): List<String> = when {
            isAnonymousOrGuestScope(targetScopeKey) -> emptyList()
            targetScopeKey == AUTHENTICATED_FALLBACK_SCOPE_KEY -> listOf(
                GUEST_ACCOUNT_SCOPE_KEY,
                PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
            )
            else -> listOf(
                AUTHENTICATED_FALLBACK_SCOPE_KEY,
                GUEST_ACCOUNT_SCOPE_KEY,
                PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
            )
        }

        private fun recentCollectionKey(item: PluginShelfItem): String = when (item) {
            is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
            is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
            is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
            is PluginShelfItem.SongItem -> "song:${item.song.id}"
            is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
        }
    }
}
