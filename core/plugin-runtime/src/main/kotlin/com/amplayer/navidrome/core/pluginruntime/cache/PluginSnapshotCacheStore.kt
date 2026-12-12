package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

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
 * Lightweight per-`(pluginId, accountScopeKey)` SWR disk snapshot store rooted under
 * `context.cacheDir/plugin_snapshots/<pluginId>/`.
 *
 * Isolation & security invariants:
 * - Lives exclusively under Android's volatile cache directory (`cacheDir`), strictly excluded from
 *   Room, `noBackupFilesDir`, and Backup exports.
 * - Never persists cookies, tokens, `userVariables`, auth secrets, or raw stream URLs.
 * - Scopes every snapshot by a hashed `(loggedIn, accountId)` directory key so switching accounts
 *   or logging out immediately isolates snapshots without leaking another user's feed or library.
 */
class PluginSnapshotCacheStore(
    private val rootDir: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val globalLock = ReentrantReadWriteLock()
    private val pluginLocks = ConcurrentHashMap<String, Any>()
    private val memoryCache = ConcurrentHashMap<MemorySlotKey, CachedEnvelope<Any>>()

    // ==================== Home Feed ====================

    fun loadHomeFeed(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginHomeShelfFeed>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.HOME_FEED,
        serializer = SnapshotHomeFeedDto.serializer(),
        ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadHomeFeed(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginHomeShelfFeed>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadHomeFeed(pluginId, accountScopeKey(authState), preset)
    }

    fun saveHomeFeed(
        pluginId: String,
        accountScopeKey: String,
        feed: PluginHomeShelfFeed,
    ) {
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.HOME_FEED,
            serializer = SnapshotHomeFeedDto.serializer(),
            dto = feed.toDto(::sanitizePayloadJson),
            domainValue = feed,
        )
    }

    fun saveHomeFeed(
        serverId: ServerId,
        authState: PluginAuthState,
        feed: PluginHomeShelfFeed,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveHomeFeed(pluginId, accountScopeKey(authState), feed)
    }

    // ==================== Daily Recommend Songs ====================

    fun loadDailyRecommendSongs(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginDailyRecommendSongs>? {
        val loaded = loadSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.DAILY_RECOMMEND_SONGS,
            serializer = SnapshotDailyRecommendSongsDto.serializer(),
            ttlKind = CacheResourceKind.HOME_DYNAMIC_FEED,
            preset = preset,
        ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) } ?: return null

        val zone = zoneIdProvider()
        val sameRecoDay = DailyRecommendationRollover.epochDay(loaded.savedAtEpochMs, zone) ==
            DailyRecommendationRollover.epochDay(clockMs(), zone)
        return if (sameRecoDay) loaded else loaded.copy(isFresh = false)
    }

    fun loadDailyRecommendSongs(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginDailyRecommendSongs>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadDailyRecommendSongs(pluginId, accountScopeKey(authState), preset)
    }

    fun saveDailyRecommendSongs(
        pluginId: String,
        accountScopeKey: String,
        songs: PluginDailyRecommendSongs,
    ) {
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.DAILY_RECOMMEND_SONGS,
            serializer = SnapshotDailyRecommendSongsDto.serializer(),
            dto = songs.toDto(::sanitizePayloadJson),
            domainValue = songs,
        )
    }

    fun saveDailyRecommendSongs(
        serverId: ServerId,
        authState: PluginAuthState,
        songs: PluginDailyRecommendSongs,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveDailyRecommendSongs(pluginId, accountScopeKey(authState), songs)
    }

    // ==================== User Playlists (Page 1) ====================

    fun loadUserPlaylists(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginUserPlaylistsPage>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.USER_PLAYLISTS,
        serializer = SnapshotUserPlaylistsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadUserPlaylists(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginUserPlaylistsPage>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadUserPlaylists(pluginId, accountScopeKey(authState), preset)
    }

    fun saveUserPlaylists(
        pluginId: String,
        accountScopeKey: String,
        page: PluginUserPlaylistsPage,
    ) {
        if (page.page != 1) return
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.USER_PLAYLISTS,
            serializer = SnapshotUserPlaylistsDto.serializer(),
            dto = page.toDto(::sanitizePayloadJson),
            domainValue = page,
        )
    }

    fun saveUserPlaylists(
        serverId: ServerId,
        authState: PluginAuthState,
        page: PluginUserPlaylistsPage,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveUserPlaylists(pluginId, accountScopeKey(authState), page)
    }

    // ==================== Saved Albums (Page 1) ====================

    fun loadSavedAlbums(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Album>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.SAVED_ALBUMS,
        serializer = SnapshotSavedAlbumsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadSavedAlbums(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Album>>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadSavedAlbums(pluginId, accountScopeKey(authState), preset)
    }

    fun saveSavedAlbums(
        pluginId: String,
        accountScopeKey: String,
        page: PluginCatalogPage<Album>,
    ) {
        if (page.page != 1) return
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.SAVED_ALBUMS,
            serializer = SnapshotSavedAlbumsDto.serializer(),
            dto = SnapshotSavedAlbumsDto(
                items = page.items.map { it.toDto(::sanitizePayloadJson) },
                isEnd = page.isEnd,
            ),
            domainValue = page,
        )
    }

    fun saveSavedAlbums(
        serverId: ServerId,
        authState: PluginAuthState,
        page: PluginCatalogPage<Album>,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveSavedAlbums(pluginId, accountScopeKey(authState), page)
    }

    // ==================== Followed Artists (Page 1) ====================

    fun loadFollowedArtists(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Artist>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.FOLLOWED_ARTISTS,
        serializer = SnapshotFollowedArtistsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadFollowedArtists(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Artist>>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadFollowedArtists(pluginId, accountScopeKey(authState), preset)
    }

    fun saveFollowedArtists(
        pluginId: String,
        accountScopeKey: String,
        page: PluginCatalogPage<Artist>,
    ) {
        if (page.page != 1) return
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.FOLLOWED_ARTISTS,
            serializer = SnapshotFollowedArtistsDto.serializer(),
            dto = SnapshotFollowedArtistsDto(
                items = page.items.map { it.toDto(::sanitizePayloadJson) },
                isEnd = page.isEnd,
            ),
            domainValue = page,
        )
    }

    fun saveFollowedArtists(
        serverId: ServerId,
        authState: PluginAuthState,
        page: PluginCatalogPage<Artist>,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveFollowedArtists(pluginId, accountScopeKey(authState), page)
    }

    // ==================== Liked Songs (Page 1) & Liked Song IDs ====================

    fun loadLikedSongs(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Song>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.LIKED_SONGS,
        serializer = SnapshotLikedSongsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadLikedSongs(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Song>>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadLikedSongs(pluginId, accountScopeKey(authState), preset)
    }

    fun saveLikedSongs(
        pluginId: String,
        accountScopeKey: String,
        page: PluginCatalogPage<Song>,
    ) {
        if (page.page != 1) return
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.LIKED_SONGS,
            serializer = SnapshotLikedSongsDto.serializer(),
            dto = SnapshotLikedSongsDto(
                items = page.items.map { it.toDto(::sanitizePayloadJson) },
                isEnd = page.isEnd,
            ),
            domainValue = page,
        )
    }

    fun saveLikedSongs(
        serverId: ServerId,
        authState: PluginAuthState,
        page: PluginCatalogPage<Song>,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveLikedSongs(pluginId, accountScopeKey(authState), page)
    }

    fun loadLikedSongIds(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<ImmutableSet<String>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.LIKED_SONG_IDS,
        serializer = ListSerializer(String.serializer()),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { list -> list.toImmutableSet() }

    fun loadLikedSongIds(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<ImmutableSet<String>>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadLikedSongIds(pluginId, accountScopeKey(authState), preset)
    }

    fun saveLikedSongIds(
        pluginId: String,
        accountScopeKey: String,
        ids: Set<String>,
    ) {
        val immutable = ids.toImmutableSet()
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.LIKED_SONG_IDS,
            serializer = ListSerializer(String.serializer()),
            dto = immutable.toList(),
            domainValue = immutable,
        )
    }

    fun saveLikedSongIds(
        serverId: ServerId,
        authState: PluginAuthState,
        ids: Set<String>,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveLikedSongIds(pluginId, accountScopeKey(authState), ids)
    }

    // ==================== Subscribed Podcasts (Page 1) ====================

    fun loadSubscribedPodcasts(
        pluginId: String,
        accountScopeKey: String,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Podcast>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.SUBSCRIBED_PODCASTS,
        serializer = SnapshotSubscribedPodcastsDto.serializer(),
        ttlKind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
        preset = preset,
    ) { dto -> dto.toDomain(ServerId.forPlugin(pluginId)) }

    fun loadSubscribedPodcasts(
        serverId: ServerId,
        authState: PluginAuthState,
        preset: CacheRefreshPreset = CacheRuntimePolicy.refreshPreset,
    ): CachedPluginSnapshot<PluginCatalogPage<Podcast>>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        return loadSubscribedPodcasts(pluginId, accountScopeKey(authState), preset)
    }

    fun saveSubscribedPodcasts(
        pluginId: String,
        accountScopeKey: String,
        page: PluginCatalogPage<Podcast>,
    ) {
        if (page.page != 1) return
        saveSlot(
            pluginId = pluginId,
            accountScopeKey = accountScopeKey,
            slot = SnapshotSlot.SUBSCRIBED_PODCASTS,
            serializer = SnapshotSubscribedPodcastsDto.serializer(),
            dto = SnapshotSubscribedPodcastsDto(
                items = page.items.map { it.toDto(::sanitizePayloadJson) },
                isEnd = page.isEnd,
            ),
            domainValue = page,
        )
    }

    fun saveSubscribedPodcasts(
        serverId: ServerId,
        authState: PluginAuthState,
        page: PluginCatalogPage<Podcast>,
    ) {
        val pluginId = serverId.pluginIdOrNull ?: return
        saveSubscribedPodcasts(pluginId, accountScopeKey(authState), page)
    }

    // ==================== Podcast Episode Resume Progress ====================

    fun loadEpisodeResumeMap(
        pluginId: String,
        accountScopeKey: String,
    ): Map<String, EpisodeResumeProgress> = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.EPISODE_RESUME,
        serializer = ListSerializer(SnapshotEpisodeResumeDto.serializer()),
        ttlKind = null,
        preset = CacheRuntimePolicy.refreshPreset,
    ) { dtos ->
        val out = LinkedHashMap<String, EpisodeResumeProgress>(dtos.size)
        for (dto in dtos) {
            val domain = dto.toDomain() ?: continue
            out[domain.episodeId] = domain
            if (out.size >= MAX_EPISODE_RESUME_ENTRIES) break
        }
        out
    }?.value ?: emptyMap()

    fun loadEpisodeResumeMap(
        serverId: ServerId,
        authState: PluginAuthState,
    ): Map<String, EpisodeResumeProgress> {
        val pluginId = serverId.pluginIdOrNull ?: return emptyMap()
        return loadEpisodeResumeMap(pluginId, accountScopeKey(authState))
    }

    fun saveEpisodeResumeProgress(
        pluginId: String,
        accountScopeKey: String,
        progress: EpisodeResumeProgress,
    ): Map<String, EpisodeResumeProgress> {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return emptyMap()
        val safeScope = runCatching { sanitizeSegment(accountScopeKey) }.getOrNull() ?: return emptyMap()
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                val existing = loadEpisodeResumeMapLocked(safePluginId, safeScope)
                val merged = LinkedHashMap<String, EpisodeResumeProgress>(existing.size + 1)
                merged.putAll(existing)
                merged[progress.episodeId] = progress
                val boundedList = merged.values
                    .sortedByDescending { it.updatedAtMs }
                    .take(MAX_EPISODE_RESUME_ENTRIES)
                val boundedMap = LinkedHashMap<String, EpisodeResumeProgress>(boundedList.size).apply {
                    for (entry in boundedList) {
                        put(entry.episodeId, entry)
                    }
                }
                saveSlotLocked(
                    safePluginId = safePluginId,
                    safeScope = safeScope,
                    slot = SnapshotSlot.EPISODE_RESUME,
                    serializer = ListSerializer(SnapshotEpisodeResumeDto.serializer()),
                    dto = boundedList.map { it.toDto() },
                    domainValue = boundedMap,
                )
                boundedMap
            }
        }
    }

    fun saveEpisodeResumeProgress(
        serverId: ServerId,
        authState: PluginAuthState,
        progress: EpisodeResumeProgress,
    ): Map<String, EpisodeResumeProgress> {
        val pluginId = serverId.pluginIdOrNull ?: return emptyMap()
        return saveEpisodeResumeProgress(pluginId, accountScopeKey(authState), progress)
    }

    // ==================== Recently Played Albums & Playlists ====================

    fun loadRecentCollectionsSnapshot(
        pluginId: String,
        accountScopeKey: String,
    ): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? = loadSlot(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        slot = SnapshotSlot.RECENT_COLLECTIONS,
        serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
        ttlKind = null,
        preset = CacheRuntimePolicy.refreshPreset,
    ) { dtos ->
        val serverId = ServerId.forPlugin(pluginId)
        dtos.mapNotNull { it.toDomain(serverId) }.take(MAX_RECENT_COLLECTIONS).toImmutableList()
    }

    /**
     * Loads up to [MAX_RECENT_COLLECTIONS] deduplicated recently played Albums & Playlists
     * for `(pluginId, accountScopeKey)` in most-recent-first order.
     */
    fun loadRecentCollections(
        pluginId: String,
        accountScopeKey: String,
    ): ImmutableList<PluginShelfItem> =
        loadRecentCollectionsSnapshot(pluginId, accountScopeKey)?.value ?: persistentListOf()

    fun saveRecentCollections(
        pluginId: String,
        accountScopeKey: String,
        items: List<PluginShelfItem>,
    ): ImmutableList<PluginShelfItem> {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return persistentListOf()
        val safeScope = runCatching { sanitizeSegment(accountScopeKey) }.getOrNull() ?: return persistentListOf()
        val deduped = buildList(MAX_RECENT_COLLECTIONS) {
            val seen = HashSet<String>()
            for (item in items) {
                if (size >= MAX_RECENT_COLLECTIONS) break
                if (seen.add(recentCollectionKey(item))) {
                    add(item)
                }
            }
        }.toImmutableList()
        globalLock.read {
            synchronized(lockFor(safePluginId)) {
                saveSlotLocked(
                    safePluginId = safePluginId,
                    safeScope = safeScope,
                    slot = SnapshotSlot.RECENT_COLLECTIONS,
                    serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
                    dto = deduped.map { it.toDto(::sanitizePayloadJson) },
                    domainValue = deduped,
                )
            }
        }
        return deduped
    }

    fun loadRecentCollections(
        serverId: ServerId,
        authState: PluginAuthState,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return loadRecentCollections(pluginId, accountScopeKey(authState))
    }

    fun recordRecentCollection(
        pluginId: String,
        accountScopeKey: String,
        item: PluginShelfItem,
    ): ImmutableList<PluginShelfItem> {
        val safePluginId = sanitizeSegment(pluginId)
        val safeScope = sanitizeSegment(accountScopeKey)
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                val existing = loadRecentCollectionsLocked(pluginId, safePluginId, safeScope)
                val targetKey = recentCollectionKey(item)
                val updated = buildList(MAX_RECENT_COLLECTIONS) {
                    add(item)
                    for (entry in existing) {
                        if (size >= MAX_RECENT_COLLECTIONS) break
                        if (recentCollectionKey(entry) != targetKey) {
                            add(entry)
                        }
                    }
                }.toImmutableList()
                saveSlotLocked(
                    safePluginId = safePluginId,
                    safeScope = safeScope,
                    slot = SnapshotSlot.RECENT_COLLECTIONS,
                    serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
                    dto = updated.map { it.toDto(::sanitizePayloadJson) },
                    domainValue = updated,
                )
                updated
            }
        }
    }

    fun recordRecentCollection(
        serverId: ServerId,
        authState: PluginAuthState,
        item: PluginShelfItem,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return recordRecentCollection(pluginId, accountScopeKey(authState), item)
    }

    fun recordRecentAlbum(
        pluginId: String,
        accountScopeKey: String,
        album: Album,
    ): ImmutableList<PluginShelfItem> =
        recordRecentCollection(pluginId, accountScopeKey, PluginShelfItem.AlbumItem(album = album))

    fun recordRecentAlbum(
        serverId: ServerId,
        authState: PluginAuthState,
        album: Album,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return recordRecentAlbum(pluginId, accountScopeKey(authState), album)
    }

    fun recordRecentPlaylist(
        pluginId: String,
        accountScopeKey: String,
        playlist: Playlist,
        subtitleOverride: String? = null,
    ): ImmutableList<PluginShelfItem> =
        recordRecentCollection(
            pluginId,
            accountScopeKey,
            PluginShelfItem.PlaylistItem(
                playlist = playlist,
                eyebrow = null,
                subtitleOverride = subtitleOverride,
            ),
        )

    fun recordRecentPlaylist(
        serverId: ServerId,
        authState: PluginAuthState,
        playlist: Playlist,
        subtitleOverride: String? = null,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return recordRecentPlaylist(pluginId, accountScopeKey(authState), playlist, subtitleOverride)
    }

    fun recordRecentPodcast(
        pluginId: String,
        accountScopeKey: String,
        podcast: Podcast,
        subtitleOverride: String? = null,
    ): ImmutableList<PluginShelfItem> =
        recordRecentCollection(
            pluginId,
            accountScopeKey,
            PluginShelfItem.PodcastItem(
                podcast = podcast,
                eyebrow = null,
                subtitleOverride = subtitleOverride,
            ),
        )

    fun recordRecentPodcast(
        serverId: ServerId,
        authState: PluginAuthState,
        podcast: Podcast,
        subtitleOverride: String? = null,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return recordRecentPodcast(pluginId, accountScopeKey(authState), podcast, subtitleOverride)
    }

    fun removeRecentCollection(
        pluginId: String,
        accountScopeKey: String,
        isPlaylist: Boolean,
        id: String,
    ): ImmutableList<PluginShelfItem> = removeRecentCollection(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        kind = if (isPlaylist) "playlist" else "album",
        id = id,
    )

    /**
     * Removes a single recently played item matching `"$kind:$id"` (`"album"`, `"playlist"`,
     * `"podcast"`, `"song"`, or `"artist"`), or a pre-qualified `"<kind>:<id>"` key when [id]
     * already begins with a recognized prefix.
     */
    fun removeRecentCollection(
        pluginId: String,
        accountScopeKey: String,
        kind: String,
        id: String,
    ): ImmutableList<PluginShelfItem> {
        val safePluginId = sanitizeSegment(pluginId)
        val safeScope = sanitizeSegment(accountScopeKey)
        val normalizedKind = kind.trim().lowercase(Locale.ROOT).removeSuffix(":")
        val targetKey = if (normalizedKind.isEmpty() || id.startsWith("$normalizedKind:")) {
            id
        } else {
            "$normalizedKind:$id"
        }
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                val existing = loadRecentCollectionsLocked(pluginId, safePluginId, safeScope)
                val updated = existing.filterNot { recentCollectionKey(it) == targetKey }.toImmutableList()
                if (updated.size != existing.size) {
                    saveSlotLocked(
                        safePluginId = safePluginId,
                        safeScope = safeScope,
                        slot = SnapshotSlot.RECENT_COLLECTIONS,
                        serializer = ListSerializer(SnapshotShelfItemDto.serializer()),
                        dto = updated.map { it.toDto(::sanitizePayloadJson) },
                        domainValue = updated,
                    )
                }
                updated
            }
        }
    }

    fun removeRecentPodcast(
        pluginId: String,
        accountScopeKey: String,
        podcastId: String,
    ): ImmutableList<PluginShelfItem> = removeRecentCollection(
        pluginId = pluginId,
        accountScopeKey = accountScopeKey,
        kind = "podcast",
        id = podcastId,
    )

    fun removeRecentPodcast(
        serverId: ServerId,
        authState: PluginAuthState,
        podcastId: String,
    ): ImmutableList<PluginShelfItem> {
        val pluginId = serverId.pluginIdOrNull ?: return persistentListOf()
        return removeRecentPodcast(pluginId, accountScopeKey(authState), podcastId)
    }

    // ==================== Storage Accounting & Cleanup ====================

    fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = globalLock.read {
        if (!rootDir.isDirectory) return@read emptyMap()
        val result = LinkedHashMap<ServerId, Long>()
        val children = rootDir.listFiles().orEmpty().sortedBy { it.name }
        for (pluginDir in children) {
            if (!pluginDir.isDirectory) continue
            val pluginId = pluginDir.name.trim().takeIf { it.isNotEmpty() } ?: continue
            val bytes = synchronized(lockFor(pluginId)) {
                directoryBytes(pluginDir)
            }
            if (bytes > 0L) {
                result[ServerId.forPlugin(pluginId)] = bytes
            }
        }
        result
    }

    /**
     * Clears persisted and in-memory snapshots for a single plugin (`serverId != null`) or for
     * every plugin (`serverId == null`), returning the total disk bytes freed.
     */
    fun clearSnapshotCache(serverId: ServerId? = null): Long {
        if (serverId == null) {
            return globalLock.write {
                val freed = if (rootDir.isDirectory) directoryBytes(rootDir) else 0L
                memoryCache.clear()
                rootDir.listFiles().orEmpty().forEach { child ->
                    child.deleteRecursively()
                }
                freed
            }
        }
        val pluginId = serverId.pluginIdOrNull ?: return 0L
        return clearPlugin(pluginId)
    }

    fun clearPlugin(pluginId: String): Long {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return 0L
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                evictMemoryForPlugin(safePluginId)
                val dir = File(rootDir, safePluginId)
                if (!dir.exists()) return@synchronized 0L
                val freed = directoryBytes(dir)
                dir.deleteRecursively()
                freed
            }
        }
    }

    /**
     * Purges persisted and in-memory snapshots for a single `(pluginId, accountScopeKey)` scope,
     * ensuring overwritten credentials never leak stale `"_authenticated"` or prior-account data.
     */
    fun clearScope(pluginId: String, accountScopeKey: String): Long {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return 0L
        val safeScope = runCatching { sanitizeSegment(accountScopeKey) }.getOrNull() ?: return 0L
        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                memoryCache.keys.removeIf { it.pluginId == safePluginId && it.scopeKey == safeScope }
                val scopeDir = File(File(rootDir, safePluginId), safeScope)
                if (!scopeDir.exists()) return@synchronized 0L
                val freed = directoryBytes(scopeDir)
                scopeDir.deleteRecursively()
                freed
            }
        }
    }

    // ==================== Core Generic Slot I/O ====================

    private fun <Dto, Domain : Any> loadSlot(
        pluginId: String,
        accountScopeKey: String,
        slot: SnapshotSlot,
        serializer: KSerializer<Dto>,
        ttlKind: CacheResourceKind?,
        preset: CacheRefreshPreset,
        mapper: (Dto) -> Domain,
    ): CachedPluginSnapshot<Domain>? {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return null
        val safeScope = runCatching { sanitizeSegment(accountScopeKey) }.getOrNull() ?: return null
        val key = MemorySlotKey(safePluginId, safeScope, slot)

        @Suppress("UNCHECKED_CAST")
        val memHit = memoryCache[key] as? CachedEnvelope<Domain>
        if (memHit != null) {
            return CachedPluginSnapshot(
                value = memHit.value,
                savedAtEpochMs = memHit.savedAtEpochMs,
                isFresh = isFresh(memHit.savedAtEpochMs, ttlKind, preset),
                accountScopeKey = safeScope,
            )
        }

        return globalLock.read {
            synchronized(lockFor(safePluginId)) {
                @Suppress("UNCHECKED_CAST")
                val rechecked = memoryCache[key] as? CachedEnvelope<Domain>
                if (rechecked != null) {
                    return@synchronized CachedPluginSnapshot(
                        value = rechecked.value,
                        savedAtEpochMs = rechecked.savedAtEpochMs,
                        isFresh = isFresh(rechecked.savedAtEpochMs, ttlKind, preset),
                        accountScopeKey = safeScope,
                    )
                }

                val file = slotFile(safePluginId, safeScope, slot)
                if (!file.isFile) return@synchronized null
                val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: return@synchronized null
                val envelopeSerializer = SnapshotEnvelopeDto.serializer(serializer)
                val decoded = runCatching { json.decodeFromString(envelopeSerializer, raw) }.getOrNull()
                    ?: return@synchronized null
                if (decoded.schemaVersion != CURRENT_SCHEMA_VERSION) {
                    file.delete()
                    return@synchronized null
                }
                val domain = runCatching { mapper(decoded.payload) }.getOrNull() ?: return@synchronized null
                memoryCache[key] = CachedEnvelope(value = domain, savedAtEpochMs = decoded.savedAtEpochMs)
                CachedPluginSnapshot(
                    value = domain,
                    savedAtEpochMs = decoded.savedAtEpochMs,
                    isFresh = isFresh(decoded.savedAtEpochMs, ttlKind, preset),
                    accountScopeKey = safeScope,
                )
            }
        }
    }

    private fun <Dto, Domain : Any> saveSlot(
        pluginId: String,
        accountScopeKey: String,
        slot: SnapshotSlot,
        serializer: KSerializer<Dto>,
        dto: Dto,
        domainValue: Domain,
    ) {
        val safePluginId = runCatching { sanitizeSegment(pluginId) }.getOrNull() ?: return
        val safeScope = runCatching { sanitizeSegment(accountScopeKey) }.getOrNull() ?: return
        globalLock.read {
            synchronized(lockFor(safePluginId)) {
                saveSlotLocked(
                    safePluginId = safePluginId,
                    safeScope = safeScope,
                    slot = slot,
                    serializer = serializer,
                    dto = dto,
                    domainValue = domainValue,
                )
            }
        }
    }

    private fun <Dto, Domain : Any> saveSlotLocked(
        safePluginId: String,
        safeScope: String,
        slot: SnapshotSlot,
        serializer: KSerializer<Dto>,
        dto: Dto,
        domainValue: Domain,
    ) {
        val now = clockMs()
        val key = MemorySlotKey(safePluginId, safeScope, slot)
        memoryCache[key] = CachedEnvelope(value = domainValue, savedAtEpochMs = now)

        val envelope = SnapshotEnvelopeDto(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            savedAtEpochMs = now,
            payload = dto,
        )
        val encoded = json.encodeToString(SnapshotEnvelopeDto.serializer(serializer), envelope)
        val target = slotFile(safePluginId, safeScope, slot)
        runCatching {
            atomicWriteText(target, encoded)
            pruneExcessScopesLocked(safePluginId, keepScope = safeScope)
        }
    }

    private fun loadRecentCollectionsLocked(
        pluginId: String,
        safePluginId: String,
        safeScope: String,
    ): ImmutableList<PluginShelfItem> {
        val key = MemorySlotKey(safePluginId, safeScope, SnapshotSlot.RECENT_COLLECTIONS)
        @Suppress("UNCHECKED_CAST")
        val mem = memoryCache[key] as? CachedEnvelope<ImmutableList<PluginShelfItem>>
        if (mem != null) return mem.value

        val file = slotFile(safePluginId, safeScope, SnapshotSlot.RECENT_COLLECTIONS)
        if (!file.isFile) return persistentListOf()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return persistentListOf()
        val serializer = SnapshotEnvelopeDto.serializer(ListSerializer(SnapshotShelfItemDto.serializer()))
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull()
            ?: return persistentListOf()
        if (decoded.schemaVersion != CURRENT_SCHEMA_VERSION) {
            file.delete()
            return persistentListOf()
        }
        val serverId = ServerId.forPlugin(pluginId)
        val domain = decoded.payload.mapNotNull { it.toDomain(serverId) }
            .take(MAX_RECENT_COLLECTIONS)
            .toImmutableList()
        memoryCache[key] = CachedEnvelope(value = domain, savedAtEpochMs = decoded.savedAtEpochMs)
        return domain
    }

    private fun loadEpisodeResumeMapLocked(
        safePluginId: String,
        safeScope: String,
    ): Map<String, EpisodeResumeProgress> {
        val key = MemorySlotKey(safePluginId, safeScope, SnapshotSlot.EPISODE_RESUME)
        @Suppress("UNCHECKED_CAST")
        val mem = memoryCache[key] as? CachedEnvelope<Map<String, EpisodeResumeProgress>>
        if (mem != null) return mem.value

        val file = slotFile(safePluginId, safeScope, SnapshotSlot.EPISODE_RESUME)
        if (!file.isFile) return emptyMap()
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return emptyMap()
        val serializer = SnapshotEnvelopeDto.serializer(ListSerializer(SnapshotEpisodeResumeDto.serializer()))
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull()
            ?: return emptyMap()
        if (decoded.schemaVersion != CURRENT_SCHEMA_VERSION) {
            file.delete()
            return emptyMap()
        }
        val out = LinkedHashMap<String, EpisodeResumeProgress>(decoded.payload.size)
        for (dto in decoded.payload) {
            val domain = dto.toDomain() ?: continue
            out[domain.episodeId] = domain
            if (out.size >= MAX_EPISODE_RESUME_ENTRIES) break
        }
        memoryCache[key] = CachedEnvelope(value = out, savedAtEpochMs = decoded.savedAtEpochMs)
        return out
    }

    private fun isFresh(
        savedAtEpochMs: Long,
        ttlKind: CacheResourceKind?,
        preset: CacheRefreshPreset,
    ): Boolean {
        if (ttlKind == null) return true
        return isCacheTimestampFresh(
            validatedAtEpochMs = savedAtEpochMs,
            nowEpochMs = clockMs(),
            ttlMs = ttlKind.ttlMs(preset),
        )
    }

    private fun pruneExcessScopesLocked(safePluginId: String, keepScope: String) {
        val pluginDir = File(rootDir, safePluginId)
        val scopeDirs = pluginDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        if (scopeDirs.size <= MAX_SCOPES_PER_PLUGIN) return
        val victims = scopeDirs
            .filter { it.name != keepScope }
            .sortedBy { latestModifiedMs(it) }
            .take((scopeDirs.size - MAX_SCOPES_PER_PLUGIN).coerceAtLeast(0))
        for (victim in victims) {
            victim.deleteRecursively()
            memoryCache.keys.removeIf { it.pluginId == safePluginId && it.scopeKey == victim.name }
        }
    }

    private fun evictMemoryForPlugin(safePluginId: String) {
        memoryCache.keys.removeIf { it.pluginId == safePluginId }
    }

    private fun lockFor(safePluginId: String): Any =
        pluginLocks.computeIfAbsent(safePluginId) { Any() }

    private fun slotFile(safePluginId: String, safeScope: String, slot: SnapshotSlot): File =
        File(File(File(rootDir, safePluginId), safeScope), slot.fileName)

    private fun atomicWriteText(target: File, content: String) {
        val parent = target.parentFile ?: rootDir
        if (!parent.exists()) parent.mkdirs()
        val temp = File(parent, "${target.name}.tmp.${System.nanoTime()}")
        try {
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    stack.add(child)
                } else if (child.isFile && !child.name.contains(".tmp.")) {
                    total += child.length().coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    private fun latestModifiedMs(dir: File): Long {
        var latest = dir.lastModified()
        dir.listFiles()?.forEach { child ->
            val mod = child.lastModified()
            if (mod > latest) latest = mod
        }
        return latest
    }

    internal fun sanitizePayloadJson(raw: String?): String? =
        com.amplayer.navidrome.core.model.PluginPayloadSanitizer.sanitize(
            raw = raw,
            maxChars = MAX_SNAPSHOT_PAYLOAD_CHARS,
            maxArrayElements = MAX_PAYLOAD_ARRAY_ELEMENTS,
        )

    private data class MemorySlotKey(
        val pluginId: String,
        val scopeKey: String,
        val slot: SnapshotSlot,
    )

    private data class CachedEnvelope<T>(
        val value: T,
        val savedAtEpochMs: Long,
    )

    private enum class SnapshotSlot(val fileName: String) {
        HOME_FEED("home_feed.json"),
        DAILY_RECOMMEND_SONGS("daily_recommend_songs.json"),
        USER_PLAYLISTS("user_playlists.json"),
        SAVED_ALBUMS("saved_albums.json"),
        FOLLOWED_ARTISTS("followed_artists.json"),
        LIKED_SONGS("liked_songs.json"),
        LIKED_SONG_IDS("liked_song_ids.json"),
        SUBSCRIBED_PODCASTS("subscribed_podcasts.json"),
        EPISODE_RESUME("episode_resume.json"),
        RECENT_COLLECTIONS("recent_collections.json"),
    }

    companion object {
        const val SNAPSHOT_DIR_NAME: String = "plugin_snapshots"
        const val MAX_RECENT_COLLECTIONS: Int = 24
        const val MAX_EPISODE_RESUME_ENTRIES: Int = 200
        private const val CURRENT_SCHEMA_VERSION: Int = 1
        private const val MAX_SCOPES_PER_PLUGIN: Int = 4
        private const val MAX_SNAPSHOT_PAYLOAD_CHARS: Int = 16_384
        private const val MAX_PAYLOAD_ARRAY_ELEMENTS: Int = 16

        private val FORBIDDEN_EXACT_KEYS: Set<String> = setOf(
            "url",
            "rawurl",
            "streamurl",
            "mediaurl",
            "playurl",
            "headers",
            "authorization",
            "cookie",
            "cookies",
            "token",
            "accesstoken",
            "refreshtoken",
            "password",
            "secret",
            "uservariables",
        )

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

        private fun recentCollectionKey(item: PluginShelfItem): String = when (item) {
            is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
            is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
            is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
            is PluginShelfItem.SongItem -> "song:${item.song.id}"
            is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
        }

        private fun isForbiddenSnapshotKey(lowerKey: String): Boolean {
            if (lowerKey in FORBIDDEN_EXACT_KEYS) return true
            if (lowerKey.contains("cookie") ||
                lowerKey.contains("token") ||
                lowerKey.contains("secret") ||
                lowerKey.contains("password") ||
                lowerKey.contains("authorization")
            ) {
                return true
            }
            if (lowerKey.endsWith("streamurl") ||
                lowerKey.endsWith("playurl") ||
                lowerKey.endsWith("mediaurl")
            ) {
                return true
            }
            return false
        }

        private fun sanitizeSegment(raw: String): String {
            val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            require(cleaned.isNotEmpty() && cleaned != "." && cleaned != "..") {
                "Invalid snapshot cache segment"
            }
            return cleaned
        }
    }
}

// ==================== Serializable Snapshot DTOs ====================

@Serializable
private data class SnapshotEnvelopeDto<T>(
    val schemaVersion: Int = 1,
    val savedAtEpochMs: Long = 0L,
    val payload: T,
)

@Serializable
private data class SnapshotArtistRefDto(
    val id: String,
    val name: String,
)

@Serializable
private data class SnapshotArtistDto(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val artistImageUrl: String? = null,
    val isStarred: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Artist? {
        if (id.isBlank() || name.isBlank()) return null
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            albumCount = albumCount.coerceAtLeast(0),
            coverArtId = coverArtId,
            artistImageUrl = artistImageUrl,
            isStarred = isStarred,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
private data class SnapshotAlbumDto(
    val id: String,
    val title: String,
    val displayArtist: String = "",
    val artistId: String? = null,
    val artists: List<SnapshotArtistRefDto> = emptyList(),
    val coverArtId: String? = null,
    val year: Int? = null,
    val songCount: Int = 0,
    val isStarred: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Album? {
        if (id.isBlank() || title.isBlank()) return null
        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = displayArtist,
            artistId = artistId,
            artists = artists.mapNotNull { ref ->
                if (ref.id.isBlank() || ref.name.isBlank()) null else ArtistRef(ref.id, ref.name)
            }.toImmutableList(),
            coverArtId = coverArtId,
            year = year,
            songCount = songCount.coerceAtLeast(0),
            isStarred = isStarred,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
private data class SnapshotPlaylistDto(
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val isPublic: Boolean = true,
    val songCount: Int = 0,
    val coverArtId: String? = null,
    val isSmart: Boolean = false,
    val isReadOnly: Boolean = true,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Playlist? {
        if (id.isBlank() || name.isBlank()) return null
        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = isPublic,
            songCount = songCount.coerceAtLeast(0),
            coverArtId = coverArtId,
            isSmart = isSmart,
            isReadOnly = isReadOnly,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
private data class SnapshotSongDto(
    val id: String,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val displayArtist: String = "",
    val artistId: String? = null,
    val artists: List<SnapshotArtistRefDto> = emptyList(),
    val coverArtId: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int = 1,
    val year: Int? = null,
    val durationMs: Long = 0L,
    val isStarred: Boolean = false,
    val isExplicit: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Song? {
        if (id.isBlank() || title.isBlank()) return null
        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = displayArtist,
            artistId = artistId,
            artists = artists.mapNotNull { ref ->
                if (ref.id.isBlank() || ref.name.isBlank()) null else ArtistRef(ref.id, ref.name)
            }.toImmutableList(),
            coverArtId = coverArtId,
            trackNumber = trackNumber,
            discNumber = discNumber.coerceAtLeast(1),
            year = year,
            durationMs = durationMs.coerceAtLeast(0L),
            isStarred = isStarred,
            isExplicit = isExplicit,
            sourcePayloadJson = sourcePayloadJson,
        )
    }
}

@Serializable
private data class SnapshotPodcastDto(
    val id: String,
    val title: String,
    val host: String = "",
    val hostId: String? = null,
    val description: String = "",
    val category: String = "",
    val coverArt: String? = null,
    val episodeCount: Int = 0,
    val subscriberCount: Long = 0L,
    val playCount: Long = 0L,
    val latestEpisodeTimeMs: Long? = null,
    val subscribed: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    fun toDomain(serverId: ServerId): Podcast? {
        if (id.isBlank() || title.isBlank()) return null
        return Podcast(
            id = id,
            title = title,
            host = host,
            hostId = hostId,
            description = description,
            category = category,
            coverArt = coverArt,
            episodeCount = episodeCount.coerceAtLeast(0),
            subscriberCount = subscriberCount.coerceAtLeast(0L),
            playCount = playCount.coerceAtLeast(0L),
            latestEpisodeTimeMs = latestEpisodeTimeMs?.takeIf { it > 0L },
            subscribed = subscribed,
            sourcePayloadJson = sourcePayloadJson,
            serverId = serverId,
        )
    }
}

@Serializable
private data class SnapshotEpisodeResumeDto(
    val episodeId: String,
    val podcastId: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val completed: Boolean = false,
) {
    fun toDomain(): EpisodeResumeProgress? {
        if (episodeId.isBlank()) return null
        return EpisodeResumeProgress(
            episodeId = episodeId,
            podcastId = podcastId,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            updatedAtMs = updatedAtMs.coerceAtLeast(0L),
            completed = completed,
        )
    }
}

@Serializable
private data class SnapshotShelfItemDto(
    val kind: String,
    val eyebrow: String? = null,
    val subtitleOverride: String? = null,
    val album: SnapshotAlbumDto? = null,
    val playlist: SnapshotPlaylistDto? = null,
    val podcast: SnapshotPodcastDto? = null,
    val song: SnapshotSongDto? = null,
    val artist: SnapshotArtistDto? = null,
) {
    fun toDomain(serverId: ServerId): PluginShelfItem? = when (kind) {
        KIND_ALBUM -> album?.toDomain(serverId)?.let {
            PluginShelfItem.AlbumItem(album = it, eyebrow = eyebrow)
        }
        KIND_PLAYLIST -> playlist?.toDomain(serverId)?.let {
            PluginShelfItem.PlaylistItem(
                playlist = it,
                eyebrow = eyebrow,
                subtitleOverride = subtitleOverride,
            )
        }
        KIND_PODCAST -> podcast?.toDomain(serverId)?.let {
            PluginShelfItem.PodcastItem(
                podcast = it,
                eyebrow = eyebrow,
                subtitleOverride = subtitleOverride,
            )
        }
        KIND_SONG -> song?.toDomain(serverId)?.let {
            PluginShelfItem.SongItem(
                song = it,
                eyebrow = eyebrow,
                subtitleOverride = subtitleOverride,
            )
        }
        KIND_ARTIST -> artist?.toDomain(serverId)?.let {
            PluginShelfItem.ArtistItem(
                artist = it,
                eyebrow = eyebrow,
                subtitleOverride = subtitleOverride,
            )
        }
        else -> null
    }

    companion object {
        const val KIND_ALBUM = "album"
        const val KIND_PLAYLIST = "playlist"
        const val KIND_PODCAST = "podcast"
        const val KIND_SONG = "song"
        const val KIND_ARTIST = "artist"
    }
}

@Serializable
private data class SnapshotHomeSectionDto(
    val id: String,
    val title: String,
    val items: List<SnapshotShelfItemDto> = emptyList(),
    val subtitle: String? = null,
)

@Serializable
private data class SnapshotHomeFeedDto(
    val heroItems: List<SnapshotShelfItemDto> = emptyList(),
    val sections: List<SnapshotHomeSectionDto> = emptyList(),
    val dailyRecommendPlaylists: List<SnapshotPlaylistDto> = emptyList(),
) {
    fun toDomain(serverId: ServerId): PluginHomeShelfFeed = PluginHomeShelfFeed(
        heroItems = heroItems.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        sections = sections.mapNotNull { sec ->
            if (sec.id.isBlank() || sec.title.isBlank()) return@mapNotNull null
            PluginHomeShelfSection(
                id = sec.id,
                title = sec.title,
                items = sec.items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
                subtitle = sec.subtitle,
            )
        }.toImmutableList(),
        dailyRecommendPlaylists = dailyRecommendPlaylists.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
    )
}

@Serializable
private data class SnapshotDailyRecommendSongsDto(
    val songs: List<SnapshotSongDto> = emptyList(),
    val title: String? = null,
    val subtitle: String? = null,
    val dateLabel: String? = null,
    val reasonBySongId: Map<String, String> = emptyMap(),
) {
    fun toDomain(serverId: ServerId): PluginDailyRecommendSongs = PluginDailyRecommendSongs(
        songs = songs.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        title = title,
        subtitle = subtitle,
        dateLabel = dateLabel,
        reasonBySongId = reasonBySongId.toImmutableMap(),
    )
}

@Serializable
private data class SnapshotUserPlaylistsDto(
    val likedPlaylist: SnapshotPlaylistDto? = null,
    val created: List<SnapshotPlaylistDto> = emptyList(),
    val subscribed: List<SnapshotPlaylistDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginUserPlaylistsPage = PluginUserPlaylistsPage(
        likedPlaylist = likedPlaylist?.toDomain(serverId),
        created = created.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        subscribed = subscribed.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

@Serializable
private data class SnapshotSavedAlbumsDto(
    val items: List<SnapshotAlbumDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginCatalogPage<Album> = PluginCatalogPage(
        items = items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

@Serializable
private data class SnapshotFollowedArtistsDto(
    val items: List<SnapshotArtistDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginCatalogPage<Artist> = PluginCatalogPage(
        items = items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

@Serializable
private data class SnapshotLikedSongsDto(
    val items: List<SnapshotSongDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginCatalogPage<Song> = PluginCatalogPage(
        items = items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

@Serializable
private data class SnapshotSubscribedPodcastsDto(
    val items: List<SnapshotPodcastDto> = emptyList(),
    val isEnd: Boolean = true,
) {
    fun toDomain(serverId: ServerId): PluginCatalogPage<Podcast> = PluginCatalogPage(
        items = items.mapNotNull { it.toDomain(serverId) }.toImmutableList(),
        page = 1,
        isEnd = isEnd,
    )
}

private fun Artist.toDto(sanitize: (String?) -> String?): SnapshotArtistDto = SnapshotArtistDto(
    id = id,
    name = name,
    albumCount = albumCount,
    coverArtId = coverArtId,
    artistImageUrl = artistImageUrl,
    isStarred = isStarred,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

private fun Album.toDto(sanitize: (String?) -> String?): SnapshotAlbumDto = SnapshotAlbumDto(
    id = id,
    title = title,
    displayArtist = displayArtist,
    artistId = artistId,
    artists = artists.map { SnapshotArtistRefDto(it.id, it.name) },
    coverArtId = coverArtId,
    year = year,
    songCount = songCount,
    isStarred = isStarred,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

private fun Playlist.toDto(sanitize: (String?) -> String?): SnapshotPlaylistDto = SnapshotPlaylistDto(
    id = id,
    name = name,
    comment = comment,
    owner = owner,
    isPublic = isPublic,
    songCount = songCount,
    coverArtId = coverArtId,
    isSmart = isSmart,
    isReadOnly = isReadOnly,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

private fun Song.toDto(sanitize: (String?) -> String?): SnapshotSongDto = SnapshotSongDto(
    id = id,
    title = title,
    albumId = albumId,
    albumTitle = albumTitle,
    displayArtist = displayArtist,
    artistId = artistId,
    artists = artists.map { SnapshotArtistRefDto(it.id, it.name) },
    coverArtId = coverArtId,
    trackNumber = trackNumber,
    discNumber = discNumber,
    year = year,
    durationMs = durationMs,
    isStarred = isStarred,
    isExplicit = isExplicit,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

private fun Podcast.toDto(sanitize: (String?) -> String?): SnapshotPodcastDto = SnapshotPodcastDto(
    id = id,
    title = title,
    host = host,
    hostId = hostId,
    description = description,
    category = category,
    coverArt = coverArt,
    episodeCount = episodeCount,
    subscriberCount = subscriberCount,
    playCount = playCount,
    latestEpisodeTimeMs = latestEpisodeTimeMs,
    subscribed = subscribed,
    sourcePayloadJson = sanitize(sourcePayloadJson),
)

private fun EpisodeResumeProgress.toDto(): SnapshotEpisodeResumeDto = SnapshotEpisodeResumeDto(
    episodeId = episodeId,
    podcastId = podcastId,
    positionMs = positionMs,
    durationMs = durationMs,
    updatedAtMs = updatedAtMs,
    completed = completed,
)

private fun PluginShelfItem.toDto(sanitize: (String?) -> String?): SnapshotShelfItemDto = when (this) {
    is PluginShelfItem.AlbumItem -> SnapshotShelfItemDto(
        kind = SnapshotShelfItemDto.KIND_ALBUM,
        eyebrow = eyebrow,
        album = album.toDto(sanitize),
    )
    is PluginShelfItem.PlaylistItem -> SnapshotShelfItemDto(
        kind = SnapshotShelfItemDto.KIND_PLAYLIST,
        eyebrow = eyebrow,
        subtitleOverride = subtitleOverride,
        playlist = playlist.toDto(sanitize),
    )
    is PluginShelfItem.PodcastItem -> SnapshotShelfItemDto(
        kind = SnapshotShelfItemDto.KIND_PODCAST,
        eyebrow = eyebrow,
        subtitleOverride = subtitleOverride,
        podcast = podcast.toDto(sanitize),
    )
    is PluginShelfItem.SongItem -> SnapshotShelfItemDto(
        kind = SnapshotShelfItemDto.KIND_SONG,
        eyebrow = eyebrow,
        subtitleOverride = subtitleOverride,
        song = song.toDto(sanitize),
    )
    is PluginShelfItem.ArtistItem -> SnapshotShelfItemDto(
        kind = SnapshotShelfItemDto.KIND_ARTIST,
        eyebrow = eyebrow,
        subtitleOverride = subtitleOverride,
        artist = artist.toDto(sanitize),
    )
}

private fun PluginHomeShelfFeed.toDto(sanitize: (String?) -> String?): SnapshotHomeFeedDto = SnapshotHomeFeedDto(
    heroItems = heroItems.map { it.toDto(sanitize) },
    sections = sections.map { sec ->
        SnapshotHomeSectionDto(
            id = sec.id,
            title = sec.title,
            items = sec.items.map { it.toDto(sanitize) },
            subtitle = sec.subtitle,
        )
    },
    dailyRecommendPlaylists = dailyRecommendPlaylists.map { it.toDto(sanitize) },
)

private fun PluginDailyRecommendSongs.toDto(sanitize: (String?) -> String?): SnapshotDailyRecommendSongsDto =
    SnapshotDailyRecommendSongsDto(
        songs = songs.map { it.toDto(sanitize) },
        title = title,
        subtitle = subtitle,
        dateLabel = dateLabel,
        reasonBySongId = reasonBySongId,
    )

private fun PluginUserPlaylistsPage.toDto(sanitize: (String?) -> String?): SnapshotUserPlaylistsDto =
    SnapshotUserPlaylistsDto(
        likedPlaylist = likedPlaylist?.toDto(sanitize),
        created = created.map { it.toDto(sanitize) },
        subscribed = subscribed.map { it.toDto(sanitize) },
        isEnd = isEnd,
    )
