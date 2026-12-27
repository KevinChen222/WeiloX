package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.sync.PodcastResumeCheckpoint
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.LibraryBrowseViewModel.PluginSessionAuthKey
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toHomeShelfItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates in-memory `plugin:*` account library slices, SWR disk hydration, write-through
 * [PluginSnapshotStorageController] persistence on mutations, structured slice error/remediation
 * state, and zero-tick podcast resume map refreshes on episode pause/switch.
 */
internal class PluginLibraryCoordinator(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val playbackState: StateFlow<PlaybackUiState>,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val listenNowLoader: ListenNowLoader,
    private val refreshSlot: BrowseRefreshSlot,
    private val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    private val isRefreshing: MutableStateFlow<Boolean>,
    private val selectedFavoritesCategory: MutableStateFlow<FavoritesCategory>,
    private val sourceRegistry: SourceRegistry?,
    private val pluginManager: PluginManager?,
    private val snapshotStorage: PluginSnapshotStorageController?,
    private val getString: (Int, Array<out Any>) -> String,
    private val clockMs: () -> Long,
    private val onSearchMetadataChanged: () -> Unit,
    private val podcastResumeCheckpoints: Flow<PodcastResumeCheckpoint> = emptyFlow(),
) {
    internal data class PluginRecentAccountIdentity(
        val isLoggedIn: Boolean,
        val accountKey: String?,
    )

    private data class ObservedPluginAuthSnapshot(
        val server: ServerConfig,
        val key: PluginSessionAuthKey,
        val accountIdentity: PluginRecentAccountIdentity,
    )

    private data class RecentItemTimestamp(
        val playedAtEpochMs: Long,
        val sequence: Long,
        val isLiveRecord: Boolean,
    )

    private data class RecentMergeCandidate(
        val item: HomeShelfItem,
        val playedAtEpochMs: Long,
        val isLiveRecord: Boolean,
        val tieOrder: Long,
    )

    private data class PodcastPlaybackBoundary(
        val songId: String?,
        val serverId: ServerId?,
        val isPodcastEpisode: Boolean,
        val isPlaying: Boolean,
    )

    private data class PluginHydratedAccountSnapshots(
        val daily: PluginSnapshotEntry<PluginDailyRecommendSongs>?,
        val playlists: PluginSnapshotEntry<PluginUserPlaylistsPage>?,
        val savedAlbums: PluginSnapshotEntry<PluginCatalogPage<Album>>?,
        val followedArtists: PluginSnapshotEntry<PluginCatalogPage<Artist>>?,
        val likedSongs: PluginSnapshotEntry<PluginCatalogPage<Song>>?,
        val subscribedPodcasts: PluginSnapshotEntry<PluginCatalogPage<Podcast>>?,
    )

    private val _pluginLibraryState = MutableStateFlow(PluginLibraryState())
    val pluginLibraryState: StateFlow<PluginLibraryState> = _pluginLibraryState.asStateFlow()

    private val _pluginHomeError = MutableStateFlow<PluginUiError?>(null)
    val pluginHomeError: StateFlow<PluginUiError?> = _pluginHomeError.asStateFlow()

    private var pluginSnapshotHydrationJob: Job? = null
    private var pluginHomeAccountJob: Job? = null
    private var pluginLibrarySectionsJob: Job? = null
    private var pluginDailySongsJob: Job? = null

    private val dailySongsRequestToken = AtomicLong(0L)
    private val recentSongsRequestToken = AtomicLong(0L)
    private val recentPlayedMutexByServer = ConcurrentHashMap<ServerId, Mutex>()
    private val recentPlayedTimestampsByServer = ConcurrentHashMap<ServerId, ConcurrentHashMap<String, RecentItemTimestamp>>()
    private val recentPlayedSequence = AtomicLong(0L)
    private val lastAuthenticatedAccountKeyByServer = ConcurrentHashMap<ServerId, String>()

    internal fun recentPlayedMutexFor(serverId: ServerId): Mutex =
        recentPlayedMutexByServer.computeIfAbsent(serverId) { Mutex() }

    internal fun clearRecentPlayedTracking(serverId: ServerId) {
        recentPlayedTimestampsByServer.remove(serverId)
    }

    internal fun currentRecentAccountIdentity(serverId: ServerId): PluginRecentAccountIdentity {
        val installed = pluginManager?.installedPlugins?.value?.firstOrNull { it.serverId == serverId }
        if (installed != null) {
            return PluginRecentAccountIdentity(
                isLoggedIn = installed.authState.loggedIn,
                accountKey = normalizeAccountKey(installed.authState),
            )
        }
        val state = _pluginLibraryState.value
        return if (state.serverId == serverId) {
            PluginRecentAccountIdentity(isLoggedIn = state.isLoggedIn, accountKey = null)
        } else {
            PluginRecentAccountIdentity(isLoggedIn = false, accountKey = null)
        }
    }

    internal fun isPluginRecentPersistAllowed(
        serverId: ServerId,
        expectedIdentity: PluginRecentAccountIdentity,
        expectedAuthRevision: Long?,
    ): Boolean {
        if (pluginManager != null) {
            return shouldPreserveRecentlyPlayedAcrossAuthTransition(
                previous = expectedIdentity,
                next = currentRecentAccountIdentity(serverId),
                lastAuthenticatedAccountKey = lastAuthenticatedAccountKeyByServer[serverId],
            )
        }
        val state = _pluginLibraryState.value
        if (state.serverId != serverId) return true
        if (expectedIdentity.isLoggedIn && !state.isLoggedIn) return false
        return expectedAuthRevision == null || state.authRevision == expectedAuthRevision
    }

    internal fun recordPluginRecentlyPlayedInMemory(
        serverId: ServerId,
        item: HomeShelfItem,
    ) {
        val playedAtMs = clockMs()
        val seq = recentPlayedSequence.incrementAndGet()
        recentPlayedTimestampsByServer
            .computeIfAbsent(serverId) { ConcurrentHashMap() }[item.stableKey] =
            RecentItemTimestamp(playedAtEpochMs = playedAtMs, sequence = seq, isLiveRecord = true)
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId) state.withRecentlyPlayedItem(item) else state
        }
    }

    private fun mergeRecentlyPlayedByTimestamp(
        serverId: ServerId,
        inMemoryItems: List<HomeShelfItem>,
        persistedItems: List<HomeShelfItem>,
        persistedSavedAtMs: Long,
        maxItems: Int = PluginLibraryState.MAX_RECENTLY_PLAYED_ITEMS,
    ): ImmutableList<HomeShelfItem> {
        if (inMemoryItems.isEmpty() && persistedItems.isEmpty()) return persistentListOf()
        val timestamps = recentPlayedTimestampsByServer.computeIfAbsent(serverId) { ConcurrentHashMap() }
        val candidates = LinkedHashMap<String, RecentMergeCandidate>(inMemoryItems.size + persistedItems.size)
        val fallbackLiveMs = maxOf(clockMs(), persistedSavedAtMs)

        inMemoryItems.forEachIndexed { idx, item ->
            val recorded = timestamps[item.stableKey]
            val candidate = if (recorded != null) {
                RecentMergeCandidate(
                    item = item,
                    playedAtEpochMs = recorded.playedAtEpochMs,
                    isLiveRecord = recorded.isLiveRecord,
                    tieOrder = recorded.sequence,
                )
            } else {
                RecentMergeCandidate(
                    item = item,
                    playedAtEpochMs = fallbackLiveMs,
                    isLiveRecord = true,
                    tieOrder = (inMemoryItems.size - idx).toLong(),
                )
            }
            candidates.putIfAbsent(item.stableKey, candidate)
        }

        persistedItems.forEachIndexed { idx, item ->
            val diskOrder = (persistedItems.size - idx).toLong()
            val diskCandidate = RecentMergeCandidate(
                item = item,
                playedAtEpochMs = persistedSavedAtMs,
                isLiveRecord = false,
                tieOrder = diskOrder,
            )
            val existing = candidates[item.stableKey]
            if (existing == null) {
                candidates[item.stableKey] = diskCandidate
                timestamps.putIfAbsent(
                    item.stableKey,
                    RecentItemTimestamp(
                        playedAtEpochMs = persistedSavedAtMs,
                        sequence = -idx.toLong() - 1L,
                        isLiveRecord = false,
                    ),
                )
            } else if (persistedSavedAtMs > existing.playedAtEpochMs) {
                candidates[item.stableKey] = diskCandidate
                timestamps[item.stableKey] = RecentItemTimestamp(
                    playedAtEpochMs = persistedSavedAtMs,
                    sequence = -idx.toLong() - 1L,
                    isLiveRecord = false,
                )
            }
        }

        return candidates.values
            .sortedWith(
                compareByDescending<RecentMergeCandidate> { it.playedAtEpochMs }
                    .thenByDescending { it.isLiveRecord }
                    .thenByDescending { it.tieOrder },
            )
            .take(maxItems)
            .map { it.item }
            .toImmutableList()
    }

    private val playlistsLoader = PluginPlaylistsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val savedAlbumsLoader = PluginSavedAlbumsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val followedArtistsLoader = PluginFollowedArtistsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val likedSongsLoader = PluginLikedSongsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val subscribedPodcastsLoader = PluginSubscribedPodcastsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val recommendPodcastsLoader = PluginRecommendPodcastsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val customSectionsLoader = PluginCustomSectionsLoader(
        scope = scope,
        activeServer = activeServer,
        sessionCoordinator = sessionCoordinator,
        sourceRegistry = sourceRegistry,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        getString = getString,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private val mutationSnapshotWriter = PluginMutationSnapshotWriter(
        scope = scope,
        sessionCoordinator = sessionCoordinator,
        snapshotStorage = snapshotStorage,
        readState = { _pluginLibraryState.value },
        updateState = _pluginLibraryState::update,
        clockMs = clockMs,
        currentAuthRevision = { pluginManager?.authRevision?.value },
    )

    private fun clearDailySongsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (dailySongsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingDailySongs) {
                state.copy(isLoadingDailySongs = false)
            } else {
                state
            }
        }
    }

    private fun clearRecentLoadingIfCurrent(serverId: ServerId, token: Long, expectedAuthRevision: Long? = null) {
        if (recentSongsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId &&
                (expectedAuthRevision == null || state.authRevision == expectedAuthRevision) &&
                state.isLoadingRecent
            ) state.copy(isLoadingRecent = false) else state
        }
    }

    fun updateState(transform: (PluginLibraryState) -> PluginLibraryState) {
        _pluginLibraryState.update(transform)
    }

    /**
     * Synchronizes a resolved plugin playlist [songCount] back into in-memory [PluginLibraryState]
     * slices (strictly scoped to [serverId] and optional [expectedAuthRevision]) and writes through
     * to the SWR playlists snapshot when the in-memory count actually changed.
     */
    fun syncPlaylistSongCount(
        serverId: ServerId,
        playlistId: String,
        songCount: Int,
        isComplete: Boolean,
        expectedAuthRevision: Long? = null,
    ) {
        if (!serverId.isPluginId || playlistId.isBlank() || songCount < 0) return
        var changed = false
        var shouldPersist = false
        _pluginLibraryState.update { state ->
            val updated = state.withPlaylistSongCountSynced(
                targetServerId = serverId,
                playlistId = playlistId,
                resolvedSongCount = songCount,
                isComplete = isComplete,
                expectedAuthRevision = expectedAuthRevision,
            )
            if (updated !== state) {
                changed = true
                shouldPersist = updated.playlistsPage > 0
            }
            updated
        }
        if (changed && shouldPersist && snapshotStorage != null) {
            persistPlaylistsMutation(serverId) { existing ->
                fun sync(pl: Playlist): Playlist {
                    if (pl.id != playlistId || pl.serverId != serverId) return pl
                    val nextCount = if (isComplete) songCount else maxOf(pl.songCount, songCount)
                    return if (nextCount == pl.songCount) pl else pl.copy(songCount = nextCount)
                }
                existing.copy(
                    likedPlaylist = existing.likedPlaylist?.let(::sync),
                    created = existing.created.map(::sync).toImmutableList(),
                    subscribed = existing.subscribed.map(::sync).toImmutableList(),
                )
            }
        }
    }

    fun cancelLikedSongsJob() {
        likedSongsLoader.cancelPageJob()
    }

    fun startObservers() {
        if (sourceRegistry != null || pluginManager != null) {
            scope.launch {
                var previousSnapshot: ObservedPluginAuthSnapshot? = null
                combine(
                    activeServer,
                    pluginManager?.installedPlugins ?: flowOf(persistentListOf()),
                    pluginManager?.authRevision ?: flowOf(0L),
                    sourceRegistry?.sources ?: flowOf(persistentListOf()),
                ) { server, installed, authRev, sources ->
                    if (server == null || !server.isPlugin) {
                        null
                    } else {
                        val source = sources.firstOrNull { it.serverId == server.id }
                        val installedPlugin = installed.firstOrNull { it.serverId == server.id }
                        val capabilities = source?.capabilities
                            ?: installedPlugin?.capabilities
                            ?: SourceCapabilities()
                        val supportsUserAuth = capabilities.supportsUserAuth ||
                            installedPlugin?.authSpec?.hasAnyAuthMethod == true
                        val isLoggedIn = installedPlugin?.authState?.loggedIn == true
                        val accountIdentity = PluginRecentAccountIdentity(
                            isLoggedIn = isLoggedIn,
                            accountKey = normalizeAccountKey(installedPlugin?.authState),
                        )
                        val sections = source?.librarySections?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.librarySections
                            ?: persistentListOf()
                        val hiddenCats = source?.hiddenLibraryCategories?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.hiddenLibraryCategories
                            ?: persistentListOf()
                        val customTabs = source?.customSearchTabs?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.customSearchTabs
                            ?: persistentListOf()
                        ObservedPluginAuthSnapshot(
                            server = server,
                            key = PluginSessionAuthKey(
                                serverId = server.id,
                                authRevision = authRev,
                                isLoggedIn = isLoggedIn,
                                supportsUserAuth = supportsUserAuth,
                                capabilities = capabilities,
                                sourceReady = source != null,
                                pluginVersion = installedPlugin?.version,
                                librarySections = sections,
                                hiddenLibraryCategories = hiddenCats,
                                customSearchTabs = customTabs,
                                contentSha256 = PluginContentRefreshPolicy.normalizeContentSha256(installedPlugin?.contentSha256),
                            ),
                            accountIdentity = accountIdentity,
                        )
                    }
                }.distinctUntilChangedBy { obs -> obs?.let { it.key to it.accountIdentity } }.collect { nextSnapshot ->
                    val prevSnapshot = previousSnapshot
                    previousSnapshot = nextSnapshot
                    if (nextSnapshot == null) {
                        prevSnapshot?.key?.serverId?.let { recentPlayedTimestampsByServer.remove(it) }
                        cancelPluginLibraryJobs()
                        if (_pluginLibraryState.value.serverId != null) {
                            _pluginLibraryState.value = PluginLibraryState()
                        }
                        if (selectedFavoritesCategory.value == FavoritesCategory.PODCASTS) {
                            selectedFavoritesCategory.value = FavoritesCategory.SONGS
                        }
                        return@collect
                    }

                    val server = nextSnapshot.server
                    val nextKey = nextSnapshot.key
                    val prev = prevSnapshot?.key
                    val isSameServer = prev != null && prev.serverId == nextKey.serverId
                    val identityOrAuthChanged = prev == null ||
                        prev.serverId != nextKey.serverId ||
                        prev.authRevision != nextKey.authRevision ||
                        prev.isLoggedIn != nextKey.isLoggedIn ||
                        prevSnapshot.accountIdentity != nextSnapshot.accountIdentity
                    val becameReady = prev?.sourceReady != true && nextKey.sourceReady
                    val epoch = sessionCoordinator.currentEpoch()

                    val supportsPodcastsNow = nextKey.capabilities.supportsPodcasts ||
                        nextKey.capabilities.supportsUserSubscribedPodcasts ||
                        nextKey.capabilities.supportsRecommendPodcasts
                    if (!supportsPodcastsNow &&
                        selectedFavoritesCategory.value == FavoritesCategory.PODCASTS &&
                        _pluginLibraryState.value.subscribedPodcasts.isEmpty()
                    ) {
                        selectedFavoritesCategory.value = FavoritesCategory.SONGS
                    }

                    if (identityOrAuthChanged) {
                        if (prev != null && prev.serverId != nextKey.serverId) {
                            recentPlayedTimestampsByServer.remove(prev.serverId)
                        }
                        val lastAuthenticatedAccount = lastAuthenticatedAccountKeyByServer[server.id]
                        val preserveRecent = if (isSameServer) {
                            shouldPreserveRecentlyPlayedAcrossAuthTransition(
                                previous = prevSnapshot?.accountIdentity,
                                next = nextSnapshot.accountIdentity,
                                lastAuthenticatedAccountKey = lastAuthenticatedAccount,
                            )
                        } else {
                            // Preserve items recorded on the same server before observer's initial emission.
                            _pluginLibraryState.value.serverId == nextKey.serverId
                        }
                        val isAnonToAuthCarryOver = isSameServer &&
                            prevSnapshot?.accountIdentity?.isLoggedIn == false &&
                            nextSnapshot.accountIdentity.isLoggedIn &&
                            preserveRecent

                        if (nextSnapshot.accountIdentity.isLoggedIn && nextSnapshot.accountIdentity.accountKey != null) {
                            lastAuthenticatedAccountKeyByServer[server.id] = nextSnapshot.accountIdentity.accountKey
                        }

                        val preservedRecentItems = if (preserveRecent) {
                            _pluginLibraryState.value
                                .takeIf { it.serverId == nextKey.serverId }
                                ?.recentlyPlayedItems
                                ?: persistentListOf()
                        } else {
                            recentPlayedTimestampsByServer.remove(server.id)
                            persistentListOf()
                        }
                        val preservedEpisodeResumeMap = if (preserveRecent) {
                            _pluginLibraryState.value
                                .takeIf { it.serverId == nextKey.serverId }
                                ?.episodeResumeMap
                                ?: persistentMapOf()
                        } else {
                            persistentMapOf()
                        }

                        cancelPluginLibraryJobs()
                        _pluginLibraryState.value = PluginLibraryState(
                            serverId = nextKey.serverId,
                            authRevision = nextKey.authRevision,
                            isLoggedIn = nextKey.isLoggedIn,
                            supportsUserAuth = nextKey.supportsUserAuth,
                            capabilities = nextKey.capabilities,
                            librarySections = nextKey.librarySections,
                            hiddenLibraryCategories = nextKey.hiddenLibraryCategories,
                            recentlyPlayedItems = preservedRecentItems,
                            episodeResumeMap = preservedEpisodeResumeMap,
                        )
                        val isAuthTransitionOnSameServer = isSameServer
                        if (nextKey.sourceReady) {
                            if (isAuthTransitionOnSameServer ||
                                (listenNowSections.value.heroItems.isEmpty() && listenNowSections.value.customSections.isEmpty())
                            ) {
                                launchPluginHomeRefresh(server, epoch, force = isAuthTransitionOnSameServer)
                            }
                            launchPluginLibrarySectionsRefresh(server.id, epoch)
                        }
                        launchPluginSnapshotHydrationAndAccountSync(
                            serverId = server.id,
                            epoch = epoch,
                            expectedAuthRevision = nextKey.authRevision,
                            isLoggedIn = nextKey.isLoggedIn,
                            sourceReady = nextKey.sourceReady,
                            force = isAuthTransitionOnSameServer,
                            persistPreservedRecentToStorage = isAnonToAuthCarryOver && preservedRecentItems.isNotEmpty(),
                        )
                    } else {
                        val pluginUpgradedOrCapabilitiesChanged =
                            PluginContentRefreshPolicy.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(prev, nextKey)
                        val librarySectionsMetadataChanged = prev.librarySections != nextKey.librarySections
                        val searchMetadataChanged = prev.capabilities != nextKey.capabilities ||
                            prev.customSearchTabs != nextKey.customSearchTabs
                        _pluginLibraryState.update { current ->
                            if (current.serverId == nextKey.serverId) {
                                current.copy(
                                    supportsUserAuth = nextKey.supportsUserAuth,
                                    capabilities = nextKey.capabilities,
                                    librarySections = if (
                                        current.librarySections.isNotEmpty() &&
                                        nextKey.librarySections.isEmpty() &&
                                        nextKey.capabilities.supportsCustomLibrarySections &&
                                        !pluginUpgradedOrCapabilitiesChanged
                                    ) {
                                        current.librarySections
                                    } else {
                                        nextKey.librarySections
                                    },
                                    hiddenLibraryCategories = nextKey.hiddenLibraryCategories,
                                    customSections = if (pluginUpgradedOrCapabilitiesChanged) {
                                        persistentMapOf()
                                    } else {
                                        current.customSections
                                    },
                                )
                            } else {
                                current
                            }
                        }
                        if (searchMetadataChanged) {
                            onSearchMetadataChanged()
                        }
                        if (nextKey.sourceReady) {
                            if (becameReady || pluginUpgradedOrCapabilitiesChanged || librarySectionsMetadataChanged) {
                                launchPluginLibrarySectionsRefresh(server.id, epoch)
                            }
                            if (pluginUpgradedOrCapabilitiesChanged) {
                                launchPluginHomeRefresh(server, epoch, force = true)
                            } else if (becameReady &&
                                listenNowSections.value.heroItems.isEmpty() &&
                                listenNowSections.value.customSections.isEmpty()
                            ) {
                                launchPluginHomeRefresh(server, epoch, force = false)
                            }
                            if (nextKey.isLoggedIn) {
                                launchPluginHomeAccountData(
                                    serverId = server.id,
                                    epoch = epoch,
                                    force = pluginUpgradedOrCapabilitiesChanged,
                                )
                                if (pluginUpgradedOrCapabilitiesChanged &&
                                    nextKey.capabilities.supportsUserSubscribedPodcasts
                                ) {
                                    ensurePluginSubscribedPodcastsLoaded(force = true)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Live position-tick-free podcast episode resume checkpoints from `:core:playback`
        // (emitted on 30s active-podcast checkpoints, seeks, pauses, and track transitions).
        scope.launch {
            podcastResumeCheckpoints.collect { checkpoint ->
                if (!checkpoint.serverId.isPluginId) return@collect
                val progress = checkpoint.toEpisodeResumeProgress()
                _pluginLibraryState.update { state ->
                    if (state.serverId == checkpoint.serverId) {
                        state.withEpisodeResumeUpdated(progress)
                    } else {
                        state
                    }
                }
            }
        }

        // Zero-tick podcast episode resume sync: `:core:playback` PodcastResumeTracker persists
        // checkpoints directly; we also re-read `loadEpisodeResumeMap` on podcast pause or track switch.
        if (snapshotStorage != null) {
            scope.launch {
                var previousBoundary: PodcastPlaybackBoundary? = null
                playbackState
                    .map { state ->
                        val song = state.currentSong
                        PodcastPlaybackBoundary(
                            songId = song?.id,
                            serverId = song?.serverId,
                            isPodcastEpisode = song?.isPodcastEpisode == true,
                            isPlaying = state.isPlaying,
                        )
                    }
                    .distinctUntilChanged()
                    .collect { next ->
                        val prev = previousBoundary
                        previousBoundary = next
                        val serversToRefresh = LinkedHashSet<ServerId>(2)
                        if (prev != null &&
                            prev.isPodcastEpisode &&
                            prev.serverId?.isPluginId == true &&
                            (prev.songId != next.songId || prev.serverId != next.serverId)
                        ) {
                            serversToRefresh.add(prev.serverId)
                        }
                        if (prev != null &&
                            next.isPodcastEpisode &&
                            next.serverId?.isPluginId == true &&
                            prev.songId == next.songId &&
                            prev.serverId == next.serverId &&
                            prev.isPlaying &&
                            !next.isPlaying
                        ) {
                            serversToRefresh.add(next.serverId)
                        }
                        for (targetServerId in serversToRefresh) {
                            refreshEpisodeResumeMapFromStorage(targetServerId)
                        }
                    }
            }
        }
    }

    fun refreshEpisodeResumeMapFromStorage(serverId: ServerId) {
        subscribedPodcastsLoader.refreshEpisodeResumeMapFromStorage(serverId)
    }

    fun launchPluginHomeRefresh(
        server: ServerConfig,
        epoch: Long,
        force: Boolean = false,
    ) {
        if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        val previous = refreshSlot.activeJob
        if (previous?.isActive == true) {
            if (!force) return
            previous.cancel()
        }
        val expectedAuthRevision = pluginManager?.authRevision?.value
            ?: _pluginLibraryState.value.takeIf { it.serverId == server.id }?.authRevision
        val isAuthCurrent: () -> Boolean = {
            val pmRev = pluginManager?.authRevision?.value
            val state = _pluginLibraryState.value
            (expectedAuthRevision == null || pmRev == null || pmRev == expectedAuthRevision) &&
                (state.serverId != server.id || expectedAuthRevision == null || state.authRevision == expectedAuthRevision)
        }
        val next = scope.launch(start = CoroutineStart.LAZY) {
            refreshSlot.homeRefreshLock.withLock {
                listenNowLoader.loadPluginSections(
                    serverId = server.id,
                    epoch = epoch,
                    force = force,
                    hasVisibleSections = {
                        val cur = listenNowSections.value
                        cur.heroItems.isNotEmpty() || cur.customSections.isNotEmpty()
                    },
                    updateSections = listenNowSections::update,
                    onRefreshingChanged = { isRefreshing.value = it },
                    onError = { err ->
                        _pluginHomeError.value = err?.let {
                            PluginUiError(
                                message = ErrorMessages.formatDetailLoadError(it, getString),
                                remediation = resolvePluginErrorRemediation(it),
                            )
                        }
                    },
                    isAuthCurrent = isAuthCurrent,
                )
            }
        }
        refreshSlot.activeJob = next
        next.start()
    }

    private fun launchPluginSnapshotHydrationAndAccountSync(
        serverId: ServerId,
        epoch: Long,
        expectedAuthRevision: Long,
        isLoggedIn: Boolean,
        sourceReady: Boolean,
        force: Boolean,
        persistPreservedRecentToStorage: Boolean = false,
    ) {
        fun isHydrationAuthCurrent(state: PluginLibraryState = _pluginLibraryState.value): Boolean =
            state.serverId == serverId &&
                state.authRevision == expectedAuthRevision &&
                (pluginManager?.authRevision?.value?.let { it == expectedAuthRevision } ?: true)

        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = scope.launch {
            val storage = snapshotStorage
            if (storage != null) {
                recentPlayedMutexFor(serverId).withLock {
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || !isHydrationAuthCurrent()) {
                        return@withLock
                    }
                    val recentSnap = runSuspendCatching { storage.loadRecentlyPlayedItems(serverId) }.getOrNull()
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || !isHydrationAuthCurrent()) {
                        return@withLock
                    }
                    val mappedRecent = recentSnap?.data
                        ?.map { it.toHomeShelfItem(fallbackServerId = serverId) }
                        .orEmpty()
                    val savedAtMs = recentSnap?.savedAtEpochMs ?: 0L
                    var mergedForCarryOverPersist: List<HomeShelfItem>? = null
                    _pluginLibraryState.update { state ->
                        if (!isHydrationAuthCurrent(state)) return@update state
                        val merged = mergeRecentlyPlayedByTimestamp(
                            serverId = serverId,
                            inMemoryItems = state.recentlyPlayedItems,
                            persistedItems = mappedRecent,
                            persistedSavedAtMs = savedAtMs,
                        )
                        if (persistPreservedRecentToStorage &&
                            merged.isNotEmpty() &&
                            merged.map { it.stableKey } != mappedRecent.map { it.stableKey }
                        ) {
                            mergedForCarryOverPersist = merged
                        }
                        if (merged == state.recentlyPlayedItems) state else state.copy(recentlyPlayedItems = merged)
                    }
                    val toPersist = mergedForCarryOverPersist
                    if (toPersist != null &&
                        sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                        isHydrationAuthCurrent()
                    ) {
                        val pluginItems = toPersist.mapNotNull(::toPluginShelfItemOrNull)
                        if (pluginItems.isNotEmpty()) {
                            runSuspendCatching { storage.saveRecentlyPlayedItems(serverId, pluginItems) }
                        }
                    }
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || !isHydrationAuthCurrent()) return@launch
            }
            if (storage != null && !force) {
                val resumeMap = runSuspendCatching { storage.loadEpisodeResumeMap(serverId) }.getOrNull().orEmpty()
                val accountSnaps = if (isLoggedIn) {
                    coroutineScope {
                        val dailyDeferred = async { runSuspendCatching { storage.loadDailyRecommendSongsSnapshot(serverId) }.getOrNull() }
                        val playlistsDeferred = async { runSuspendCatching { storage.loadUserPlaylistsSnapshot(serverId) }.getOrNull() }
                        val albumsDeferred = async { runSuspendCatching { storage.loadUserSavedAlbumsSnapshot(serverId) }.getOrNull() }
                        val artistsDeferred = async { runSuspendCatching { storage.loadUserFollowedArtistsSnapshot(serverId) }.getOrNull() }
                        val likedSongsDeferred = async { runSuspendCatching { storage.loadUserLikedSongsSnapshot(serverId) }.getOrNull() }
                        val subscribedPodcastsDeferred = async { runSuspendCatching { storage.loadUserSubscribedPodcastsSnapshot(serverId) }.getOrNull() }
                        PluginHydratedAccountSnapshots(
                            daily = dailyDeferred.await(),
                            playlists = playlistsDeferred.await(),
                            savedAlbums = albumsDeferred.await(),
                            followedArtists = artistsDeferred.await(),
                            likedSongs = likedSongsDeferred.await(),
                            subscribedPodcasts = subscribedPodcastsDeferred.await(),
                        )
                    }
                } else {
                    null
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || !isHydrationAuthCurrent()) return@launch
                _pluginLibraryState.update { state ->
                    if (!isHydrationAuthCurrent(state)) return@update state
                    var next = state.withEpisodeResumeMapMerged(resumeMap)
                    if (accountSnaps != null) {
                        accountSnaps.daily?.let { snap ->
                            if (next.dailySongs == null) {
                                next = next.copy(
                                    dailySongs = snap.data,
                                    hasLoadedDailySongs = true,
                                    dailySongsSavedAtMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.playlists?.let { snap ->
                            if (next.playlistsPage == 0) {
                                next = next.mergePlaylistsPage(pageResult = snap.data, savedAtEpochMs = snap.savedAtEpochMs)
                            }
                        }
                        accountSnaps.savedAlbums?.let { snap ->
                            if (next.albumsPage == 0) {
                                next = next.mergeSavedAlbumsPage(pageResult = snap.data, savedAtEpochMs = snap.savedAtEpochMs)
                            }
                        }
                        accountSnaps.followedArtists?.let { snap ->
                            if (next.artistsPage == 0) {
                                next = next.mergeFollowedArtistsPage(pageResult = snap.data, savedAtEpochMs = snap.savedAtEpochMs)
                            }
                        }
                        accountSnaps.likedSongs?.let { snap ->
                            if (next.likedSongsPage == 0) {
                                next = next.mergeLikedSongsPage(pageResult = snap.data, savedAtEpochMs = snap.savedAtEpochMs)
                            }
                        }
                        accountSnaps.subscribedPodcasts?.let { snap ->
                            if (next.subscribedPodcastsPage == 0) {
                                next = next.mergeSubscribedPodcastsPage(pageResult = snap.data, savedAtEpochMs = snap.savedAtEpochMs)
                            }
                        }
                    }
                    next
                }
            } else if (storage != null && force) {
                val resumeMap = runSuspendCatching { storage.loadEpisodeResumeMap(serverId) }.getOrNull().orEmpty()
                if (resumeMap.isNotEmpty() && sessionCoordinator.isSessionCurrent(epoch, serverId) && isHydrationAuthCurrent()) {
                    _pluginLibraryState.update { s -> if (isHydrationAuthCurrent(s)) s.withEpisodeResumeMapMerged(resumeMap) else s }
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || !isHydrationAuthCurrent()) return@launch
            if (sourceReady && isLoggedIn) {
                launchPluginHomeAccountData(serverId, epoch, force = force)
            }
        }
    }

    fun launchPluginHomeAccountData(
        serverId: ServerId,
        epoch: Long,
        force: Boolean,
    ) {
        val registry = sourceRegistry ?: return
        val source = registry.getSource(serverId) ?: return
        val caps = source.capabilities
        val snapshot = _pluginLibraryState.value
        if (snapshot.serverId != serverId || !snapshot.isLoggedIn) return
        val expectedAuthRevision = snapshot.authRevision
        val nowMs = clockMs()
        val homeTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        val needDaily = caps.supportsDailyRecommendSongs &&
            (force || (!snapshot.isDailySongsFresh(nowMs, homeTtlMs) && !snapshot.isLoadingDailySongs))
        val needPlaylists = caps.supportsUserPlaylists &&
            (force || (!snapshot.isPlaylistsFresh(nowMs, favTtlMs) && !snapshot.isLoadingPlaylists))
        val needRecent = caps.supportsUserRecentSongs &&
            (force || (!snapshot.hasLoadedRecent && !snapshot.isLoadingRecent))
        val needLikedIds = caps.supportsUserLikedSongs && (
            force || (
                !snapshot.hasLoadedLikedSongIds &&
                    !likedSongsLoader.isLikedSongIdsInFlightOrCoolingDown(serverId, expectedAuthRevision)
                )
            )
        if (!needDaily && !needPlaylists && !needRecent && !needLikedIds) return

        if (!force && pluginHomeAccountJob?.isActive == true) {
            return
        }
        val dailyToken = if (needDaily) dailySongsRequestToken.incrementAndGet() else null
        val recentToken = if (needRecent) recentSongsRequestToken.incrementAndGet() else null
        if (force) {
            pluginHomeAccountJob?.cancel()
            if (needDaily) {
                pluginDailySongsJob?.cancel()
                pluginDailySongsJob = null
            }
        }
        val job = scope.launch {
            if (dailyToken != null) {
                fetchPluginDailyRecommendSongs(
                    serverId = serverId,
                    epoch = epoch,
                    token = dailyToken,
                    expectedAuthRevision = expectedAuthRevision,
                )
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needPlaylists) {
                ensurePluginPlaylistsLoaded(force = force)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needLikedIds) {
                likedSongsLoader.ensureLikedSongIdsLoaded(
                    serverId = serverId,
                    epoch = epoch,
                    expectedAuthRevision = expectedAuthRevision,
                    force = force,
                )
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (recentToken != null) {
                fun isRecentAuthCurrent(state: PluginLibraryState = _pluginLibraryState.value): Boolean =
                    state.serverId == serverId && state.authRevision == expectedAuthRevision && state.isLoggedIn &&
                        (pluginManager?.authRevision?.value?.let { it == expectedAuthRevision } ?: true)
                try {
                    if (recentSongsRequestToken.get() != recentToken || !isRecentAuthCurrent()) return@launch
                    var started = false
                    _pluginLibraryState.update { state ->
                        started = isRecentAuthCurrent(state) && recentSongsRequestToken.get() == recentToken
                        if (started) state.copy(isLoadingRecent = true) else state
                    }
                    if (!started) return@launch
                    val res = runSuspendCatching { registry.getUserRecentSongs(serverId, limit = 30).getOrThrow() }
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId) ||
                        recentSongsRequestToken.get() != recentToken || !isRecentAuthCurrent()
                    ) return@launch
                    res.onSuccess { songs ->
                        _pluginLibraryState.update { state ->
                            if (isRecentAuthCurrent(state) && recentSongsRequestToken.get() == recentToken) {
                                state.copy(recentSongs = songs, hasLoadedRecent = true, isLoadingRecent = false)
                            } else state
                        }
                    }
                } finally {
                    clearRecentLoadingIfCurrent(serverId, recentToken, expectedAuthRevision)
                }
            }
        }
        if (dailyToken != null || recentToken != null) {
            job.invokeOnCompletion {
                if (dailyToken != null) clearDailySongsLoadingIfCurrent(serverId, dailyToken)
                if (recentToken != null) clearRecentLoadingIfCurrent(serverId, recentToken, expectedAuthRevision)
            }
        }
        pluginHomeAccountJob = job
    }

    fun refreshPluginDailyRecommendations() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val epoch = sessionCoordinator.currentEpoch()
        val expectedAuthRevision = _pluginLibraryState.value.takeIf { it.serverId == server.id }?.authRevision
        val token = dailySongsRequestToken.incrementAndGet()
        pluginDailySongsJob?.cancel()
        val job = scope.launch {
            fetchPluginDailyRecommendSongs(
                serverId = server.id,
                epoch = epoch,
                token = token,
                expectedAuthRevision = expectedAuthRevision,
            )
        }
        job.invokeOnCompletion {
            clearDailySongsLoadingIfCurrent(server.id, token)
        }
        pluginDailySongsJob = job
    }

    private suspend fun fetchPluginDailyRecommendSongs(
        serverId: ServerId,
        epoch: Long,
        token: Long = dailySongsRequestToken.incrementAndGet(),
        expectedAuthRevision: Long? = _pluginLibraryState.value.takeIf { it.serverId == serverId }?.authRevision,
    ) {
        fun isDailyAuthCurrent(state: PluginLibraryState = _pluginLibraryState.value): Boolean =
            state.serverId == serverId &&
                (expectedAuthRevision == null || state.authRevision == expectedAuthRevision) &&
                (pluginManager?.authRevision?.value?.let { expectedAuthRevision == null || it == expectedAuthRevision } ?: true)

        try {
            val registry = sourceRegistry ?: return
            val caps = registry.getSource(serverId)?.capabilities ?: return
            if (!caps.supportsDailyRecommendSongs) return
            if (dailySongsRequestToken.get() != token || !isDailyAuthCurrent()) return
            val hasHydrated = _pluginLibraryState.value.let { it.serverId == serverId && it.dailySongs != null }
            _pluginLibraryState.update { state ->
                if (isDailyAuthCurrent(state) && dailySongsRequestToken.get() == token) {
                    state.copy(
                        isLoadingDailySongs = !hasHydrated || state.isLoadingDailySongs,
                        dailySongsError = null,
                        dailySongsRemediation = null,
                    )
                } else {
                    state
                }
            }
            val res = runSuspendCatching { registry.getDailyRecommendSongs(serverId).getOrThrow() }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId) ||
                dailySongsRequestToken.get() != token ||
                !isDailyAuthCurrent()
            ) {
                return
            }
            res.onSuccess { daily ->
                val savedAt = clockMs()
                var didCommit = false
                _pluginLibraryState.update { state ->
                    if (isDailyAuthCurrent(state) && dailySongsRequestToken.get() == token) {
                        didCommit = true
                        state.copy(
                            dailySongs = daily,
                            hasLoadedDailySongs = true,
                            isLoadingDailySongs = false,
                            dailySongsSavedAtMs = savedAt,
                            dailySongsError = null,
                            dailySongsRemediation = null,
                        )
                    } else {
                        didCommit = false
                        state
                    }
                }
                if (didCommit &&
                    sessionCoordinator.isSessionCurrent(epoch, serverId) &&
                    dailySongsRequestToken.get() == token &&
                    isDailyAuthCurrent()
                ) {
                    snapshotStorage?.let { storage ->
                        runSuspendCatching { storage.saveDailyRecommendSongsSnapshot(serverId, daily) }
                    }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { state ->
                    if (isDailyAuthCurrent(state) && dailySongsRequestToken.get() == token) {
                        state.copy(
                            isLoadingDailySongs = false,
                            dailySongsError = ErrorMessages.formatDetailLoadError(err, getString),
                            dailySongsRemediation = resolvePluginErrorRemediation(err),
                        )
                    } else {
                        state
                    }
                }
            }
        } finally {
            clearDailySongsLoadingIfCurrent(serverId, token)
        }
    }

    fun ensurePluginLibraryRootLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (state.capabilities.supportsCustomLibrarySections && (force || state.librarySections.isEmpty())) {
            launchPluginLibrarySectionsRefresh(server.id, sessionCoordinator.currentEpoch())
        }
        if (!state.isLoggedIn) return
        ensurePluginPlaylistsLoaded(force = force)
        ensurePluginSavedAlbumsLoaded(force = force)
        ensurePluginFollowedArtistsLoaded(force = force)
        ensurePluginSubscribedPodcastsLoaded(force = force)
        if (state.capabilities.supportsUserLikedSongs && (force || !state.hasLoadedLikedSongIds)) {
            likedSongsLoader.ensureLikedSongIdsLoaded(
                serverId = server.id,
                epoch = sessionCoordinator.currentEpoch(),
                expectedAuthRevision = state.authRevision,
                force = force,
            )
        }
    }

    fun ensurePluginPlaylistsLoaded(force: Boolean = false) = playlistsLoader.ensureLoaded(force = force)
    fun loadMorePluginPlaylists() = playlistsLoader.loadMore()
    fun ensurePluginSavedAlbumsLoaded(force: Boolean = false) = savedAlbumsLoader.ensureLoaded(force = force)
    fun loadMorePluginSavedAlbums() = savedAlbumsLoader.loadMore()
    fun ensurePluginFollowedArtistsLoaded(force: Boolean = false) = followedArtistsLoader.ensureLoaded(force = force)
    fun loadMorePluginFollowedArtists() = followedArtistsLoader.loadMore()
    fun ensurePluginLikedSongsLoaded(force: Boolean = false) = likedSongsLoader.ensureLoaded(force = force)
    fun loadMorePluginLikedSongs() = likedSongsLoader.loadMore()
    fun ensurePluginSubscribedPodcastsLoaded(force: Boolean = false) = subscribedPodcastsLoader.ensureLoaded(force = force)
    fun loadMorePluginSubscribedPodcasts() = subscribedPodcastsLoader.loadMore()
    fun ensurePluginRecommendPodcastsLoaded(force: Boolean = false) = recommendPodcastsLoader.ensureLoaded(force = force)
    fun loadMorePluginRecommendPodcasts() = recommendPodcastsLoader.loadMore()

    private fun launchPluginLibrarySectionsRefresh(serverId: ServerId, epoch: Long) {
        val registry = sourceRegistry ?: return
        val source = registry.getSource(serverId) ?: return
        if (!source.capabilities.supportsCustomLibrarySections) return
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = scope.launch {
            val res = runSuspendCatching {
                registry.getLibrarySections(serverId).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            res.onSuccess { sections ->
                if (sections.isNotEmpty()) {
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId) cur.copy(librarySections = sections) else cur
                    }
                }
            }
        }
    }

    fun ensurePluginCustomSectionLoaded(
        section: PluginLibrarySectionSpec,
        force: Boolean = false,
    ) = customSectionsLoader.ensureLoaded(section = section, force = force)

    fun loadMorePluginCustomSection(section: PluginLibrarySectionSpec) =
        customSectionsLoader.loadMore(section = section)

    // --- Write-through SWR snapshot persistence on confirmed mutations ---

    fun persistLikedSongsMutation(serverId: ServerId, song: Song, liked: Boolean) =
        mutationSnapshotWriter.persistLikedSongsMutation(serverId, song, liked)

    fun persistSavedAlbumsMutation(serverId: ServerId, album: Album, saved: Boolean) =
        mutationSnapshotWriter.persistSavedAlbumsMutation(serverId, album, saved)

    fun persistFollowedArtistsMutation(serverId: ServerId, artist: Artist, followed: Boolean) =
        mutationSnapshotWriter.persistFollowedArtistsMutation(serverId, artist, followed)

    fun persistPlaylistsMutation(
        serverId: ServerId,
        fallbackTransform: (PluginUserPlaylistsPage) -> PluginUserPlaylistsPage,
    ) = mutationSnapshotWriter.persistPlaylistsMutation(serverId, fallbackTransform)

    fun persistSubscribedPodcastsMutation(serverId: ServerId, podcast: Podcast, subscribed: Boolean) =
        mutationSnapshotWriter.persistSubscribedPodcastsMutation(serverId, podcast, subscribed)

    fun invalidateSWRTimestampsForActiveServer(serverId: ServerId) {
        _pluginLibraryState.update { current ->
            if (current.serverId == serverId) {
                current.copy(
                    dailySongsSavedAtMs = 0L,
                    playlistsSavedAtMs = 0L,
                    savedAlbumsSavedAtMs = 0L,
                    followedArtistsSavedAtMs = 0L,
                    likedSongsSavedAtMs = 0L,
                    subscribedPodcastsSavedAtMs = 0L,
                )
            } else {
                current
            }
        }
    }

    fun cancelPluginLibraryJobs() {
        dailySongsRequestToken.incrementAndGet()
        recentSongsRequestToken.incrementAndGet()
        playlistsLoader.cancel()
        savedAlbumsLoader.cancel()
        followedArtistsLoader.cancel()
        likedSongsLoader.cancelAll()
        subscribedPodcastsLoader.cancelAll()
        recommendPodcastsLoader.cancel()
        customSectionsLoader.cancelAll()
        mutationSnapshotWriter.cancelAll()

        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = null
        pluginHomeAccountJob?.cancel()
        pluginHomeAccountJob = null
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = null
        pluginDailySongsJob?.cancel()
        pluginDailySongsJob = null

        _pluginLibraryState.update { state ->
            val hasLoadingCustomSection = state.customSections.values.any { it.isLoading }
            val hasAnyLoading = state.isLoadingDailySongs ||
                state.isLoadingRecent ||
                state.isLoadingPlaylists ||
                state.isLoadingAlbums ||
                state.isLoadingArtists ||
                state.isLoadingLikedSongs ||
                state.isLoadingSubscribedPodcasts ||
                state.isLoadingRecommendPodcasts ||
                hasLoadingCustomSection
            if (!hasAnyLoading) {
                state
            } else {
                val clearedCustomSections = if (hasLoadingCustomSection) {
                    state.customSections.mapValues { (_, sectionState) ->
                        if (sectionState.isLoading) sectionState.copy(isLoading = false) else sectionState
                    }.toImmutableMap()
                } else {
                    state.customSections
                }
                state.copy(
                    isLoadingDailySongs = false,
                    isLoadingRecent = false,
                    isLoadingPlaylists = false,
                    isLoadingAlbums = false,
                    isLoadingArtists = false,
                    isLoadingLikedSongs = false,
                    isLoadingSubscribedPodcasts = false,
                    isLoadingRecommendPodcasts = false,
                    customSections = clearedCustomSections,
                )
            }
        }
    }

    fun resetSessionState() {
        cancelPluginLibraryJobs()
        recentPlayedTimestampsByServer.clear()
        lastAuthenticatedAccountKeyByServer.clear()
        _pluginHomeError.value = null
        _pluginLibraryState.value = PluginLibraryState()
    }

    private companion object {
        fun normalizeAccountKey(authState: PluginAuthState?): String? =
            if (authState?.loggedIn == true) {
                authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
                    ?: authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

        fun shouldPreserveRecentlyPlayedAcrossAuthTransition(
            previous: PluginRecentAccountIdentity?,
            next: PluginRecentAccountIdentity,
            lastAuthenticatedAccountKey: String?,
        ): Boolean {
            if (previous == null) return true
            if (previous.isLoggedIn && !next.isLoggedIn) return false
            if (!previous.isLoggedIn && !next.isLoggedIn) return true
            if (!previous.isLoggedIn && next.isLoggedIn) {
                return lastAuthenticatedAccountKey == null ||
                    next.accountKey == null ||
                    lastAuthenticatedAccountKey == next.accountKey
            }
            val prevAccount = previous.accountKey
            val nextAccount = next.accountKey
            if (prevAccount != null && nextAccount != null && prevAccount != nextAccount) {
                return false
            }
            return true
        }

        fun toPluginShelfItemOrNull(item: HomeShelfItem): PluginShelfItem? = when (item) {
            is HomeShelfItem.Album -> PluginShelfItem.AlbumItem(
                album = item.album,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.Playlist -> PluginShelfItem.PlaylistItem(
                playlist = item.playlist,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.Podcast -> PluginShelfItem.PodcastItem(
                podcast = item.podcast,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.SongItem -> PluginShelfItem.SongItem(
                song = item.song,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.ArtistItem -> PluginShelfItem.ArtistItem(
                artist = item.artist,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
            )
            is HomeShelfItem.GenreItem,
            is HomeShelfItem.ArtistRadioItem,
            -> null
        }
    }
}
