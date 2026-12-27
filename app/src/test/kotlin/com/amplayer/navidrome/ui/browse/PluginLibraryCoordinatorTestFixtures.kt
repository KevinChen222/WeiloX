package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope

internal object PluginConcurrencyTestFixtures {
    val serverAId: ServerId = ServerId.forPlugin("alpha")
    val serverBId: ServerId = ServerId.forPlugin("beta")

    val serverA: ServerConfig = ServerConfig(
        id = serverAId,
        name = "Plugin Alpha",
        primaryUrl = "plugin://alpha",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    val serverB: ServerConfig = ServerConfig(
        id = serverBId,
        name = "Plugin Beta",
        primaryUrl = "plugin://beta",
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    val fullCapabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
        supportsUserAuth = true,
        supportsDailyRecommendSongs = true,
        supportsUserPlaylists = true,
        supportsUserSavedAlbums = true,
        supportsUserFollowedArtists = true,
        supportsUserLikedSongs = true,
        supportsUserRecentSongs = true,
        supportsPodcasts = true,
        supportsUserSubscribedPodcasts = true,
        supportsRecommendPodcasts = true,
        supportsCustomLibrarySections = true,
    )

    fun song(id: String, serverId: ServerId = serverAId): Song = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist $id",
        albumTitle = "Album $id",
        durationMs = 180_000L,
    )

    fun playlist(id: String, serverId: ServerId = serverAId, songCount: Int = 5): Playlist = Playlist(
        id = id,
        serverId = serverId,
        name = "Playlist $id",
        owner = "Owner",
        songCount = songCount,
    )

    fun album(id: String, serverId: ServerId = serverAId): Album = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist $id",
    )

    fun artist(id: String, serverId: ServerId = serverAId): Artist = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
    )

    fun podcast(id: String, serverId: ServerId = serverAId): Podcast = Podcast(
        id = id,
        serverId = serverId,
        title = "Podcast $id",
    )

    fun customSection(id: String, requiresAuth: Boolean = false): PluginLibrarySectionSpec =
        PluginLibrarySectionSpec(
            id = id,
            title = "Section $id",
            itemType = PluginItemType.SONG,
            requiresAuth = requiresAuth,
        )

    fun homeFeed(tag: String, serverId: ServerId = serverAId): PluginHomeShelfFeed = PluginHomeShelfFeed(
        heroItems = persistentListOf(PluginShelfItem.SongItem(song = song("hero-$tag", serverId))),
        sections = persistentListOf(
            PluginHomeShelfSection(
                id = "shelf-$tag",
                title = "Shelf $tag",
                items = persistentListOf(PluginShelfItem.SongItem(song = song("shelf-song-$tag", serverId))),
            ),
        ),
    )

    fun installedPlugin(
        serverId: ServerId,
        loggedIn: Boolean,
        accountId: String?,
        capabilities: SourceCapabilities = fullCapabilities,
        version: String = "1.0.0",
    ): InstalledPlugin {
        val pluginId = serverId.pluginIdOrNull ?: error("Not a plugin serverId: $serverId")
        return InstalledPlugin(
            pluginId = pluginId,
            serverId = serverId,
            name = "Plugin $pluginId",
            version = version,
            enabled = true,
            capabilities = capabilities,
            authSpec = PluginAuthSpec(),
            authState = PluginAuthState(
                loggedIn = loggedIn,
                account = accountId?.let { PluginAccountInfo(id = it, nickname = "User $it") },
            ),
        )
    }

    inline fun <reified T : Any> unusedProxy(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            error("Unexpected ${T::class.java.simpleName}.${method.name}")
        } as T
}

internal open class FakePluginMusicSource(
    override val serverId: ServerId,
    override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
) : MusicSource {
    override val displayName: String = "Fake ${serverId.value}"
    override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = Result.success(PluginHomeShelfFeed())
    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
    ): ResolvedStreamMedia? = null
}

internal class MultiPluginSourceRegistry(initialSources: List<MusicSource>) : SourceRegistry {
    private val map = initialSources.associateBy { it.serverId }
    override val sources: StateFlow<ImmutableList<MusicSource>> =
        MutableStateFlow(initialSources.toImmutableList())

    override fun getSource(serverId: ServerId): MusicSource? = map[serverId]
    override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
}

internal class FakePluginManagerHolder(
    initialPlugins: List<InstalledPlugin>,
    initialAuthRevision: Long = 1L,
) {
    val installedPluginsFlow = MutableStateFlow(initialPlugins.toImmutableList())
    val authRevisionFlow = MutableStateFlow(initialAuthRevision)

    fun accountScopeFor(serverId: ServerId): String {
        val plugin = installedPluginsFlow.value.firstOrNull { it.serverId == serverId }
        val authState = plugin?.authState
        return if (authState?.loggedIn == true) {
            authState.account?.id?.takeIf { it.isNotBlank() } ?: "_authenticated"
        } else {
            "_guest"
        }
    }

    fun updateAccount(
        serverId: ServerId,
        loggedIn: Boolean,
        accountId: String?,
        bumpRevision: Boolean = true,
    ) {
        installedPluginsFlow.value = installedPluginsFlow.value.map { plugin ->
            if (plugin.serverId == serverId) {
                plugin.copy(
                    authState = PluginAuthState(
                        loggedIn = loggedIn,
                        account = accountId?.let { PluginAccountInfo(id = it, nickname = "User $it") },
                    ),
                )
            } else {
                plugin
            }
        }.toImmutableList()
        if (bumpRevision) {
            authRevisionFlow.value = authRevisionFlow.value + 1L
        }
    }

    val proxy: PluginManager = Proxy.newProxyInstance(
        PluginManager::class.java.classLoader,
        arrayOf(PluginManager::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getInstalledPlugins" -> installedPluginsFlow
            "getAuthRevision" -> authRevisionFlow
            else -> error("Unexpected PluginManager.${method.name}")
        }
    } as PluginManager
}

/**
 * In-memory snapshot storage whose scope key dynamically resolves the active account for [ServerId],
 * mirroring `DefaultPluginManager.resolveScope(serverId)`.
 */
internal class AccountScopedFakeSnapshotStorage(
    private val resolveAccountScope: (ServerId) -> String,
    private val nowMs: () -> Long = { 10_000L },
) : PluginSnapshotStorageController {
    private data class ScopeKey(val serverId: ServerId, val accountScope: String)

    private val homeFeeds = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginHomeShelfFeed>>()
    private val dailySongs = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginDailyRecommendSongs>>()
    private val playlists = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginUserPlaylistsPage>>()
    private val savedAlbums = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginCatalogPage<Album>>>()
    private val followedArtists = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginCatalogPage<Artist>>>()
    private val likedSongs = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginCatalogPage<Song>>>()
    private val subscribedPodcasts = ConcurrentHashMap<ScopeKey, PluginSnapshotEntry<PluginCatalogPage<Podcast>>>()
    private val recentlyPlayed = ConcurrentHashMap<ScopeKey, MutableList<PluginShelfItem>>()
    private val recentlyPlayedSavedAtMs = ConcurrentHashMap<ScopeKey, Long>()
    private val resumeMaps = ConcurrentHashMap<ScopeKey, Map<String, EpisodeResumeProgress>>()

    val homeFeedSaveCalls = AtomicInteger(0)
    val dailySongsSaveCalls = AtomicInteger(0)
    val playlistSaveCalls = AtomicInteger(0)
    val savedAlbumsSaveCalls = AtomicInteger(0)
    val followedArtistsSaveCalls = AtomicInteger(0)
    val likedSongsSaveCalls = AtomicInteger(0)
    val subscribedPodcastsSaveCalls = AtomicInteger(0)
    val recentlyPlayedRecordCalls = AtomicInteger(0)
    val recentlyPlayedSaveCalls = AtomicInteger(0)

    var onLoadEpisodeResumeMap: (suspend (ServerId) -> Map<String, EpisodeResumeProgress>)? = null
    var onLoadRecentlyPlayedItems: (suspend (ServerId) -> PluginSnapshotEntry<ImmutableList<PluginShelfItem>>?)? = null
    var onBeforeRecordRecentlyPlayedItem: (suspend (ServerId, PluginShelfItem) -> Unit)? = null
    var onBeforeSaveRecentlyPlayedItems: (suspend (ServerId, List<PluginShelfItem>) -> Unit)? = null
    var onLoadDailySongsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginDailyRecommendSongs>?)? = null
    var onLoadLikedSongsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginCatalogPage<Song>>?)? = null
    var onLoadSavedAlbumsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginCatalogPage<Album>>?)? = null
    var onLoadFollowedArtistsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginCatalogPage<Artist>>?)? = null
    var onLoadPlaylistsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginUserPlaylistsPage>?)? = null
    var onLoadSubscribedPodcastsSnapshot: (suspend (ServerId) -> PluginSnapshotEntry<PluginCatalogPage<Podcast>>?)? = null
    var onBeforeSavePlaylists: (suspend (ServerId, PluginUserPlaylistsPage) -> Unit)? = null
    var onBeforeSaveSavedAlbums: (suspend (ServerId, PluginCatalogPage<Album>) -> Unit)? = null
    var onBeforeSaveFollowedArtists: (suspend (ServerId, PluginCatalogPage<Artist>) -> Unit)? = null
    var onBeforeSaveLikedSongs: (suspend (ServerId, PluginCatalogPage<Song>) -> Unit)? = null
    var onBeforeSaveSubscribedPodcasts: (suspend (ServerId, PluginCatalogPage<Podcast>) -> Unit)? = null
    var onBeforeSaveHomeFeed: (suspend (ServerId, PluginHomeShelfFeed) -> Unit)? = null

    private fun key(serverId: ServerId, accountScope: String = resolveAccountScope(serverId)): ScopeKey =
        ScopeKey(serverId, accountScope)

    fun seedHomeFeed(serverId: ServerId, accountScope: String, feed: PluginHomeShelfFeed, savedAtMs: Long) {
        homeFeeds[key(serverId, accountScope)] = PluginSnapshotEntry(feed, savedAtMs, accountScope)
    }

    fun seedDailySongs(serverId: ServerId, accountScope: String, daily: PluginDailyRecommendSongs, savedAtMs: Long = nowMs()) {
        dailySongs[key(serverId, accountScope)] = PluginSnapshotEntry(daily, savedAtMs, accountScope)
    }

    fun seedLikedSongs(serverId: ServerId, accountScope: String, page: PluginCatalogPage<Song>, savedAtMs: Long = nowMs()) {
        likedSongs[key(serverId, accountScope)] = PluginSnapshotEntry(page, savedAtMs, accountScope)
    }

    fun seedSavedAlbums(serverId: ServerId, accountScope: String, page: PluginCatalogPage<Album>, savedAtMs: Long = nowMs()) {
        savedAlbums[key(serverId, accountScope)] = PluginSnapshotEntry(page, savedAtMs, accountScope)
    }

    fun seedFollowedArtists(serverId: ServerId, accountScope: String, page: PluginCatalogPage<Artist>, savedAtMs: Long = nowMs()) {
        followedArtists[key(serverId, accountScope)] = PluginSnapshotEntry(page, savedAtMs, accountScope)
    }

    fun seedPlaylists(serverId: ServerId, accountScope: String, page: PluginUserPlaylistsPage, savedAtMs: Long = nowMs()) {
        playlists[key(serverId, accountScope)] = PluginSnapshotEntry(page, savedAtMs, accountScope)
    }

    fun seedSubscribedPodcasts(serverId: ServerId, accountScope: String, page: PluginCatalogPage<Podcast>, savedAtMs: Long = nowMs()) {
        subscribedPodcasts[key(serverId, accountScope)] = PluginSnapshotEntry(page, savedAtMs, accountScope)
    }

    fun seedRecentlyPlayed(
        serverId: ServerId,
        accountScope: String,
        items: List<PluginShelfItem>,
        savedAtMs: Long = nowMs(),
    ) {
        val k = key(serverId, accountScope)
        recentlyPlayed[k] = items.toMutableList()
        recentlyPlayedSavedAtMs[k] = savedAtMs
    }

    fun homeFeedFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginHomeShelfFeed>? =
        homeFeeds[key(serverId, accountScope)]

    fun dailySongsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginDailyRecommendSongs>? =
        dailySongs[key(serverId, accountScope)]

    fun playlistsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginUserPlaylistsPage>? =
        playlists[key(serverId, accountScope)]

    fun savedAlbumsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginCatalogPage<Album>>? =
        savedAlbums[key(serverId, accountScope)]

    fun followedArtistsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginCatalogPage<Artist>>? =
        followedArtists[key(serverId, accountScope)]

    fun likedSongsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginCatalogPage<Song>>? =
        likedSongs[key(serverId, accountScope)]

    fun subscribedPodcastsFor(serverId: ServerId, accountScope: String): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? =
        subscribedPodcasts[key(serverId, accountScope)]

    fun recentlyPlayedFor(serverId: ServerId, accountScope: String): List<PluginShelfItem> =
        recentlyPlayed[key(serverId, accountScope)]?.toList().orEmpty()

    override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? =
        homeFeeds[key(serverId)]

    override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
        val scope = resolveAccountScope(serverId)
        onBeforeSaveHomeFeed?.invoke(serverId, feed)
        homeFeedSaveCalls.incrementAndGet()
        homeFeeds[key(serverId, scope)] = PluginSnapshotEntry(feed, nowMs(), scope)
    }

    override suspend fun loadDailyRecommendSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginDailyRecommendSongs>? =
        onLoadDailySongsSnapshot?.invoke(serverId) ?: dailySongs[key(serverId)]

    override suspend fun saveDailyRecommendSongsSnapshot(serverId: ServerId, daily: PluginDailyRecommendSongs) {
        val scope = resolveAccountScope(serverId)
        dailySongsSaveCalls.incrementAndGet()
        dailySongs[key(serverId, scope)] = PluginSnapshotEntry(daily, nowMs(), scope)
    }

    override suspend fun loadUserPlaylistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginUserPlaylistsPage>? =
        onLoadPlaylistsSnapshot?.invoke(serverId) ?: playlists[key(serverId)]

    override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
        onBeforeSavePlaylists?.invoke(serverId, page)
        playlistSaveCalls.incrementAndGet()
        val scope = resolveAccountScope(serverId)
        playlists[key(serverId, scope)] = PluginSnapshotEntry(page, nowMs(), scope)
    }

    override suspend fun loadUserSavedAlbumsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Album>>? =
        onLoadSavedAlbumsSnapshot?.invoke(serverId) ?: savedAlbums[key(serverId)]

    override suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {
        onBeforeSaveSavedAlbums?.invoke(serverId, page)
        savedAlbumsSaveCalls.incrementAndGet()
        val scope = resolveAccountScope(serverId)
        savedAlbums[key(serverId, scope)] = PluginSnapshotEntry(page, nowMs(), scope)
    }

    override suspend fun loadUserFollowedArtistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Artist>>? =
        onLoadFollowedArtistsSnapshot?.invoke(serverId) ?: followedArtists[key(serverId)]

    override suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {
        onBeforeSaveFollowedArtists?.invoke(serverId, page)
        followedArtistsSaveCalls.incrementAndGet()
        val scope = resolveAccountScope(serverId)
        followedArtists[key(serverId, scope)] = PluginSnapshotEntry(page, nowMs(), scope)
    }

    override suspend fun loadUserLikedSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Song>>? =
        onLoadLikedSongsSnapshot?.invoke(serverId) ?: likedSongs[key(serverId)]

    override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
        onBeforeSaveLikedSongs?.invoke(serverId, page)
        likedSongsSaveCalls.incrementAndGet()
        val scope = resolveAccountScope(serverId)
        likedSongs[key(serverId, scope)] = PluginSnapshotEntry(page, nowMs(), scope)
    }

    override suspend fun loadUserSubscribedPodcastsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? =
        onLoadSubscribedPodcastsSnapshot?.invoke(serverId) ?: subscribedPodcasts[key(serverId)]

    override suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {
        onBeforeSaveSubscribedPodcasts?.invoke(serverId, page)
        subscribedPodcastsSaveCalls.incrementAndGet()
        val scope = resolveAccountScope(serverId)
        subscribedPodcasts[key(serverId, scope)] = PluginSnapshotEntry(page, nowMs(), scope)
    }

    override suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? {
        onLoadRecentlyPlayedItems?.let { return it(serverId) }
        val scope = resolveAccountScope(serverId)
        val k = key(serverId, scope)
        val list = recentlyPlayed[k]?.toImmutableList() ?: return null
        return PluginSnapshotEntry(
            data = list,
            savedAtEpochMs = recentlyPlayedSavedAtMs[k] ?: nowMs(),
            accountScopeKey = scope,
        )
    }

    override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
        onBeforeRecordRecentlyPlayedItem?.invoke(serverId, item)
        val scope = resolveAccountScope(serverId)
        recentlyPlayedRecordCalls.incrementAndGet()
        val k = key(serverId, scope)
        recentlyPlayed.compute(k) { _, existing ->
            val list = existing ?: mutableListOf()
            list.add(item)
            list
        }
        recentlyPlayedSavedAtMs[k] = nowMs()
    }

    override suspend fun recordRecentlyPlayedPodcast(serverId: ServerId, podcast: Podcast) {
        recordRecentlyPlayedItem(serverId, PluginShelfItem.PodcastItem(podcast = podcast))
    }

    override suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {
        onBeforeSaveRecentlyPlayedItems?.invoke(serverId, items)
        val scope = resolveAccountScope(serverId)
        recentlyPlayedSaveCalls.incrementAndGet()
        val k = key(serverId, scope)
        recentlyPlayed[k] = items.toMutableList()
        recentlyPlayedSavedAtMs[k] = nowMs()
    }

    override suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> =
        onLoadEpisodeResumeMap?.invoke(serverId) ?: resumeMaps[key(serverId)].orEmpty()
}

internal class PluginCoordinatorTestHarness(
    val coordinator: PluginLibraryCoordinator,
    val coordinatorScope: CoroutineScope,
    val activeServer: MutableStateFlow<ServerConfig?>,
    val sessionCoordinator: ServerSessionCoordinator,
    val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    val isRefreshing: MutableStateFlow<Boolean>,
    val refreshSlot: BrowseRefreshSlot,
    val pluginManagerHolder: FakePluginManagerHolder?,
    val snapshotStorage: AccountScopedFakeSnapshotStorage,
    val initialEpoch: Long,
)

internal fun TestScope.createPluginCoordinatorHarness(
    sources: List<MusicSource>,
    initialServer: ServerConfig? = PluginConcurrencyTestFixtures.serverA,
    pluginManagerHolder: FakePluginManagerHolder? = null,
    snapshotStorage: AccountScopedFakeSnapshotStorage = AccountScopedFakeSnapshotStorage(
        resolveAccountScope = { sid -> pluginManagerHolder?.accountScopeFor(sid) ?: "acc-1" },
    ),
    clockMs: () -> Long = { 10_000L },
    startObservers: Boolean = false,
    initialState: PluginLibraryState? = if (!startObservers && initialServer != null) {
        PluginLibraryState(
            serverId = initialServer.id,
            authRevision = 1L,
            isLoggedIn = true,
            supportsUserAuth = true,
            capabilities = sources.firstOrNull { it.serverId == initialServer.id }?.capabilities
                ?: PluginConcurrencyTestFixtures.fullCapabilities,
        )
    } else {
        null
    },
): PluginCoordinatorTestHarness {
    val activeServer = MutableStateFlow(initialServer)
    val playbackState = MutableStateFlow(PlaybackUiState())
    val listenNowSections = MutableStateFlow(ListenNowSectionsState())
    val isRefreshing = MutableStateFlow(false)
    val refreshSlot = BrowseRefreshSlot()
    val sessionCoordinator = ServerSessionCoordinator(
        disconnectAllConnections = {},
        stopLocalWatching = {},
        currentPlaybackServerId = { null },
        stopAndClearPlaybackQueue = {},
    )
    val epoch = if (initialServer != null) {
        sessionCoordinator.activateServerSession(initialServer.id, isLocalFolder = false) {}
    } else {
        sessionCoordinator.currentEpoch()
    }
    val registry = MultiPluginSourceRegistry(sources)
    val listenNowLoader = ListenNowLoader(
        libraryRepository = PluginConcurrencyTestFixtures.unusedProxy<LibraryRepository>(),
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = registry,
        snapshotStorage = snapshotStorage,
        clockMs = clockMs,
    )
    val coordinatorScope = CoroutineScope(coroutineContext + SupervisorJob())
    val coordinator = PluginLibraryCoordinator(
        scope = coordinatorScope,
        activeServer = activeServer,
        playbackState = playbackState,
        sessionCoordinator = sessionCoordinator,
        listenNowLoader = listenNowLoader,
        refreshSlot = refreshSlot,
        listenNowSections = listenNowSections,
        isRefreshing = isRefreshing,
        selectedFavoritesCategory = MutableStateFlow(FavoritesCategory.SONGS),
        sourceRegistry = registry,
        pluginManager = pluginManagerHolder?.proxy,
        snapshotStorage = snapshotStorage,
        getString = { _, _ -> "formatted-error" },
        clockMs = clockMs,
        onSearchMetadataChanged = {},
    )
    if (initialState != null) {
        coordinator.updateState { initialState }
    }
    if (startObservers) {
        coordinator.startObservers()
    }
    return PluginCoordinatorTestHarness(
        coordinator = coordinator,
        coordinatorScope = coordinatorScope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        listenNowSections = listenNowSections,
        isRefreshing = isRefreshing,
        refreshSlot = refreshSlot,
        pluginManagerHolder = pluginManagerHolder,
        snapshotStorage = snapshotStorage,
        initialEpoch = epoch,
    )
}
