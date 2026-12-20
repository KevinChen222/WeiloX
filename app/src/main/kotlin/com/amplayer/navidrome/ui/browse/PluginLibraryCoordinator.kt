package com.amplayer.navidrome.ui.browse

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
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.FavoritesCategory
import com.amplayer.navidrome.ui.LibraryBrowseViewModel.Companion.shouldForceRefreshPluginHomeOnCapabilityOrVersionChange
import com.amplayer.navidrome.ui.LibraryBrowseViewModel.PluginSessionAuthKey
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.PluginUiError
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.toHomeShelfItem
import com.amplayer.navidrome.util.runCatchingCancellable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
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
    private var pluginPlaylistsJob: Job? = null
    private var pluginAlbumsJob: Job? = null
    private var pluginArtistsJob: Job? = null
    private var pluginLikedSongsJob: Job? = null
    private var pluginSubscribedPodcastsJob: Job? = null
    private var pluginRecommendPodcastsJob: Job? = null
    private var pluginLibrarySectionsJob: Job? = null
    private val pluginCustomSectionJobs = mutableMapOf<String, Job>()
    private var pluginDailySongsJob: Job? = null

    private val dailySongsRequestToken = AtomicLong(0L)
    private val recentSongsRequestToken = AtomicLong(0L)
    private val playlistsRequestToken = AtomicLong(0L)
    private val albumsRequestToken = AtomicLong(0L)
    private val artistsRequestToken = AtomicLong(0L)
    private val likedSongsRequestToken = AtomicLong(0L)
    private val subscribedPodcastsRequestToken = AtomicLong(0L)
    private val recommendPodcastsRequestToken = AtomicLong(0L)
    private val customSectionRequestTokens = ConcurrentHashMap<String, AtomicLong>()

    private fun nextCustomSectionToken(sectionId: String): Long =
        customSectionRequestTokens.computeIfAbsent(sectionId) { AtomicLong(0L) }.incrementAndGet()

    private fun isCurrentCustomSectionToken(sectionId: String, token: Long): Boolean =
        customSectionRequestTokens[sectionId]?.get() == token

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

    private fun clearRecentLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (recentSongsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingRecent) {
                state.copy(isLoadingRecent = false)
            } else {
                state
            }
        }
    }

    private fun clearPlaylistsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (playlistsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingPlaylists) {
                state.copy(isLoadingPlaylists = false)
            } else {
                state
            }
        }
    }

    private fun clearAlbumsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (albumsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingAlbums) {
                state.copy(isLoadingAlbums = false)
            } else {
                state
            }
        }
    }

    private fun clearArtistsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (artistsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingArtists) {
                state.copy(isLoadingArtists = false)
            } else {
                state
            }
        }
    }

    private fun clearLikedSongsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (likedSongsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingLikedSongs) {
                state.copy(isLoadingLikedSongs = false)
            } else {
                state
            }
        }
    }

    private fun clearSubscribedPodcastsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (subscribedPodcastsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingSubscribedPodcasts) {
                state.copy(isLoadingSubscribedPodcasts = false)
            } else {
                state
            }
        }
    }

    private fun clearRecommendPodcastsLoadingIfCurrent(serverId: ServerId, token: Long) {
        if (recommendPodcastsRequestToken.get() != token) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.isLoadingRecommendPodcasts) {
                state.copy(isLoadingRecommendPodcasts = false)
            } else {
                state
            }
        }
    }

    private fun clearCustomSectionLoadingIfCurrent(serverId: ServerId, sectionId: String, token: Long) {
        if (!isCurrentCustomSectionToken(sectionId, token)) return
        _pluginLibraryState.update { state ->
            if (state.serverId == serverId && state.customSections[sectionId]?.isLoading == true) {
                state.withCustomSectionLoading(sectionId, false)
            } else {
                state
            }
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
        likedSongsRequestToken.incrementAndGet()
        pluginLikedSongsJob?.cancel()
        pluginLikedSongsJob = null
        _pluginLibraryState.update { state ->
            if (state.isLoadingLikedSongs) state.copy(isLoadingLikedSongs = false) else state
        }
    }

    fun startObservers() {
        if (sourceRegistry != null || pluginManager != null) {
            scope.launch {
                var previousKey: PluginSessionAuthKey? = null
                combine(
                    activeServer,
                    pluginManager?.installedPlugins ?: flowOf(persistentListOf()),
                    pluginManager?.authRevision ?: flowOf(0L),
                    sourceRegistry?.sources ?: flowOf(persistentListOf()),
                ) { server, installed, authRev, sources ->
                    if (server == null || !server.isPlugin) {
                        null to null
                    } else {
                        val source = sources.firstOrNull { it.serverId == server.id }
                        val installedPlugin = installed.firstOrNull { it.serverId == server.id }
                        val capabilities = source?.capabilities
                            ?: installedPlugin?.capabilities
                            ?: SourceCapabilities()
                        val supportsUserAuth = capabilities.supportsUserAuth ||
                            installedPlugin?.authSpec?.hasAnyAuthMethod == true
                        val isLoggedIn = installedPlugin?.authState?.loggedIn == true
                        val sections = source?.librarySections?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.librarySections
                            ?: persistentListOf()
                        val hiddenCats = source?.hiddenLibraryCategories?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.hiddenLibraryCategories
                            ?: persistentListOf()
                        val customTabs = source?.customSearchTabs?.takeIf { it.isNotEmpty() }
                            ?: installedPlugin?.customSearchTabs
                            ?: persistentListOf()
                        server to PluginSessionAuthKey(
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
                        )
                    }
                }.distinctUntilChangedBy { it.second }.collect { (server, nextKey) ->
                    val prev = previousKey
                    previousKey = nextKey
                    if (server == null || nextKey == null) {
                        cancelPluginLibraryJobs()
                        if (_pluginLibraryState.value.serverId != null) {
                            _pluginLibraryState.value = PluginLibraryState()
                        }
                        if (selectedFavoritesCategory.value == FavoritesCategory.PODCASTS) {
                            selectedFavoritesCategory.value = FavoritesCategory.SONGS
                        }
                        return@collect
                    }

                    val identityOrAuthChanged = prev == null ||
                        prev.serverId != nextKey.serverId ||
                        prev.authRevision != nextKey.authRevision ||
                        prev.isLoggedIn != nextKey.isLoggedIn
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
                        cancelPluginLibraryJobs()
                        _pluginLibraryState.value = PluginLibraryState(
                            serverId = nextKey.serverId,
                            authRevision = nextKey.authRevision,
                            isLoggedIn = nextKey.isLoggedIn,
                            supportsUserAuth = nextKey.supportsUserAuth,
                            capabilities = nextKey.capabilities,
                            librarySections = nextKey.librarySections,
                            hiddenLibraryCategories = nextKey.hiddenLibraryCategories,
                        )
                        val isAuthTransitionOnSameServer = prev != null && prev.serverId == nextKey.serverId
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
                            isLoggedIn = nextKey.isLoggedIn,
                            sourceReady = nextKey.sourceReady,
                            force = isAuthTransitionOnSameServer,
                        )
                    } else {
                        val pluginUpgradedOrCapabilitiesChanged =
                            shouldForceRefreshPluginHomeOnCapabilityOrVersionChange(prev, nextKey)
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
        val storage = snapshotStorage ?: return
        if (!serverId.isPluginId) return
        scope.launch {
            val resumeMap = runCatchingCancellable {
                storage.loadEpisodeResumeMap(serverId)
            }.getOrNull().orEmpty()
            if (resumeMap.isNotEmpty()) {
                _pluginLibraryState.update { state ->
                    if (state.serverId == serverId) state.withEpisodeResumeMapMerged(resumeMap) else state
                }
            }
        }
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
                )
            }
        }
        refreshSlot.activeJob = next
        next.start()
    }

    private fun launchPluginSnapshotHydrationAndAccountSync(
        serverId: ServerId,
        epoch: Long,
        isLoggedIn: Boolean,
        sourceReady: Boolean,
        force: Boolean,
    ) {
        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = scope.launch {
            val storage = snapshotStorage
            if (storage != null && !force) {
                val recentSnap = runCatchingCancellable {
                    storage.loadRecentlyPlayedItems(serverId)
                }.getOrNull()
                val resumeMap = runCatchingCancellable {
                    storage.loadEpisodeResumeMap(serverId)
                }.getOrNull().orEmpty()
                val accountSnaps = if (isLoggedIn) {
                    coroutineScope {
                        val dailyDeferred = async {
                            runCatchingCancellable { storage.loadDailyRecommendSongsSnapshot(serverId) }.getOrNull()
                        }
                        val playlistsDeferred = async {
                            runCatchingCancellable { storage.loadUserPlaylistsSnapshot(serverId) }.getOrNull()
                        }
                        val albumsDeferred = async {
                            runCatchingCancellable { storage.loadUserSavedAlbumsSnapshot(serverId) }.getOrNull()
                        }
                        val artistsDeferred = async {
                            runCatchingCancellable { storage.loadUserFollowedArtistsSnapshot(serverId) }.getOrNull()
                        }
                        val likedSongsDeferred = async {
                            runCatchingCancellable { storage.loadUserLikedSongsSnapshot(serverId) }.getOrNull()
                        }
                        val subscribedPodcastsDeferred = async {
                            runCatchingCancellable { storage.loadUserSubscribedPodcastsSnapshot(serverId) }.getOrNull()
                        }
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
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                val mappedRecent = recentSnap?.data
                    ?.map { it.toHomeShelfItem(fallbackServerId = serverId) }
                    .orEmpty()
                _pluginLibraryState.update { state ->
                    if (state.serverId != serverId) return@update state
                    var next = state
                        .withRecentlyPlayedItems(mappedRecent)
                        .withEpisodeResumeMapMerged(resumeMap)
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
                                next = next.mergePlaylistsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.savedAlbums?.let { snap ->
                            if (next.albumsPage == 0) {
                                next = next.mergeSavedAlbumsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.followedArtists?.let { snap ->
                            if (next.artistsPage == 0) {
                                next = next.mergeFollowedArtistsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.likedSongs?.let { snap ->
                            if (next.likedSongsPage == 0) {
                                next = next.mergeLikedSongsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                        accountSnaps.subscribedPodcasts?.let { snap ->
                            if (next.subscribedPodcastsPage == 0) {
                                next = next.mergeSubscribedPodcastsPage(
                                    pageResult = snap.data,
                                    savedAtEpochMs = snap.savedAtEpochMs,
                                )
                            }
                        }
                    }
                    next
                }
            } else if (storage != null && force) {
                val resumeMap = runCatchingCancellable {
                    storage.loadEpisodeResumeMap(serverId)
                }.getOrNull().orEmpty()
                if (resumeMap.isNotEmpty() && sessionCoordinator.isSessionCurrent(epoch, serverId)) {
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) state.withEpisodeResumeMapMerged(resumeMap) else state
                    }
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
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
        val nowMs = clockMs()
        val homeTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED)
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        val needDaily = caps.supportsDailyRecommendSongs &&
            (force || (!snapshot.isDailySongsFresh(nowMs, homeTtlMs) && !snapshot.isLoadingDailySongs))
        val needPlaylists = caps.supportsUserPlaylists &&
            (force || (!snapshot.isPlaylistsFresh(nowMs, favTtlMs) && !snapshot.isLoadingPlaylists))
        val needRecent = caps.supportsUserRecentSongs &&
            (force || (!snapshot.hasLoadedRecent && !snapshot.isLoadingRecent))
        val needLikedIds = caps.supportsUserLikedSongs && (force || !snapshot.hasLoadedLikedSongIds)
        if (!needDaily && !needPlaylists && !needRecent && !needLikedIds) return

        if (!force && pluginHomeAccountJob?.isActive == true) {
            return
        }
        val dailyToken = if (needDaily) dailySongsRequestToken.incrementAndGet() else null
        if (force) {
            pluginHomeAccountJob?.cancel()
            if (needDaily) {
                pluginDailySongsJob?.cancel()
                pluginDailySongsJob = null
            }
        }
        val job = scope.launch {
            if (dailyToken != null) {
                fetchPluginDailyRecommendSongs(serverId, epoch, token = dailyToken)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needPlaylists) {
                ensurePluginPlaylistsLoaded(force = force)
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needLikedIds) {
                runCatchingCancellable {
                    registry.getUserLikedSongIds(serverId).getOrThrow()
                }.onSuccess { ids ->
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@onSuccess
                    _pluginLibraryState.update { state ->
                        if (state.serverId == serverId) {
                            state.copy(
                                likedSongIds = (state.likedSongIds + ids).toImmutableSet(),
                                hasLoadedLikedSongIds = true,
                            )
                        } else {
                            state
                        }
                    }
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
            if (needRecent) {
                val recentToken = recentSongsRequestToken.incrementAndGet()
                try {
                    _pluginLibraryState.update {
                        if (it.serverId == serverId) it.copy(isLoadingRecent = true) else it
                    }
                    val res = runCatchingCancellable {
                        registry.getUserRecentSongs(serverId, limit = 30).getOrThrow()
                    }
                    if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                    if (recentSongsRequestToken.get() != recentToken) return@launch
                    res.onSuccess { songs ->
                        _pluginLibraryState.update { state ->
                            if (state.serverId == serverId && recentSongsRequestToken.get() == recentToken) {
                                state.copy(
                                    recentSongs = songs,
                                    hasLoadedRecent = true,
                                    isLoadingRecent = false,
                                )
                            } else {
                                state
                            }
                        }
                    }.onFailure {
                        _pluginLibraryState.update { state ->
                            if (state.serverId == serverId && recentSongsRequestToken.get() == recentToken) {
                                state.copy(isLoadingRecent = false)
                            } else {
                                state
                            }
                        }
                    }
                } finally {
                    clearRecentLoadingIfCurrent(serverId, recentToken)
                }
            }
        }
        if (dailyToken != null) {
            job.invokeOnCompletion {
                clearDailySongsLoadingIfCurrent(serverId, dailyToken)
            }
        }
        pluginHomeAccountJob = job
    }

    fun refreshPluginDailyRecommendations() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val epoch = sessionCoordinator.currentEpoch()
        val token = dailySongsRequestToken.incrementAndGet()
        pluginDailySongsJob?.cancel()
        val job = scope.launch {
            fetchPluginDailyRecommendSongs(server.id, epoch, token = token)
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
    ) {
        try {
            val registry = sourceRegistry ?: return
            val caps = registry.getSource(serverId)?.capabilities ?: return
            if (!caps.supportsDailyRecommendSongs) return
            if (dailySongsRequestToken.get() != token) return
            val hasHydrated = _pluginLibraryState.value.let { it.serverId == serverId && it.dailySongs != null }
            _pluginLibraryState.update { state ->
                if (state.serverId == serverId && dailySongsRequestToken.get() == token) {
                    state.copy(
                        isLoadingDailySongs = !hasHydrated || state.isLoadingDailySongs,
                        dailySongsError = null,
                        dailySongsRemediation = null,
                    )
                } else {
                    state
                }
            }
            val res = runCatchingCancellable {
                registry.getDailyRecommendSongs(serverId).getOrThrow()
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            if (dailySongsRequestToken.get() != token) return
            res.onSuccess { daily ->
                val savedAt = clockMs()
                _pluginLibraryState.update { state ->
                    if (state.serverId == serverId && dailySongsRequestToken.get() == token) {
                        state.copy(
                            dailySongs = daily,
                            hasLoadedDailySongs = true,
                            isLoadingDailySongs = false,
                            dailySongsSavedAtMs = savedAt,
                            dailySongsError = null,
                            dailySongsRemediation = null,
                        )
                    } else {
                        state
                    }
                }
                snapshotStorage?.let { storage ->
                    runCatchingCancellable { storage.saveDailyRecommendSongsSnapshot(serverId, daily) }
                }
            }.onFailure { err ->
                _pluginLibraryState.update { state ->
                    if (state.serverId == serverId && dailySongsRequestToken.get() == token) {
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
            val epoch = sessionCoordinator.currentEpoch()
            scope.launch {
                val res = runCatchingCancellable {
                    sourceRegistry?.getUserLikedSongIds(server.id)?.getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
                res.onSuccess { ids ->
                    if (ids != null) {
                        _pluginLibraryState.update { cur ->
                            if (cur.serverId == server.id) {
                                cur.copy(
                                    likedSongIds = (cur.likedSongIds + ids).toImmutableSet(),
                                    hasLoadedLikedSongIds = true,
                                )
                            } else {
                                cur
                            }
                        }
                    }
                }
            }
        }
    }

    fun ensurePluginPlaylistsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserPlaylists) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isPlaylistsFresh(clockMs(), favTtlMs) || state.isLoadingPlaylists)) return
        loadPluginPlaylistsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginPlaylists() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserPlaylists) return
        if (state.isLoadingPlaylists || state.playlistsEnd || state.playlistsPage <= 0) return
        loadPluginPlaylistsPage(server.id, page = state.playlistsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginPlaylistsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginPlaylistsJob?.isActive == true) return
        val token = playlistsRequestToken.incrementAndGet()
        if (force) pluginPlaylistsJob?.cancel()
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.hasAnyAccountPlaylists }
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && playlistsRequestToken.get() == token) {
                cur.copy(
                    isLoadingPlaylists = !hasHydrated || cur.isLoadingPlaylists,
                    playlistsError = null,
                    playlistsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getUserPlaylists(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (playlistsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && playlistsRequestToken.get() == token) {
                            cur.mergePlaylistsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            cur
                        }
                    }
                    if (page == 1) {
                        snapshotStorage?.let { storage ->
                            runCatchingCancellable { storage.saveUserPlaylistsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && playlistsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingPlaylists = false,
                                playlistsError = ErrorMessages.formatDetailLoadError(err, getString),
                                playlistsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearPlaylistsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearPlaylistsLoadingIfCurrent(serverId, token)
        }
        pluginPlaylistsJob = job
    }

    fun ensurePluginSavedAlbumsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserSavedAlbums) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isSavedAlbumsFresh(clockMs(), favTtlMs) || state.isLoadingAlbums || state.albumsPage > 1)) return
        loadPluginSavedAlbumsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginSavedAlbums() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserSavedAlbums) return
        if (state.isLoadingAlbums || state.albumsEnd || state.albumsPage <= 0) return
        loadPluginSavedAlbumsPage(server.id, page = state.albumsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginSavedAlbumsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginAlbumsJob?.isActive == true) return
        val token = albumsRequestToken.incrementAndGet()
        if (force) pluginAlbumsJob?.cancel()
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.savedAlbums.isNotEmpty() }
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && albumsRequestToken.get() == token) {
                cur.copy(
                    isLoadingAlbums = !hasHydrated || cur.isLoadingAlbums,
                    savedAlbumsError = null,
                    savedAlbumsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getUserSavedAlbums(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (albumsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && albumsRequestToken.get() == token) {
                            cur.mergeSavedAlbumsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            cur
                        }
                    }
                    if (page == 1) {
                        snapshotStorage?.let { storage ->
                            runCatchingCancellable { storage.saveUserSavedAlbumsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && albumsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingAlbums = false,
                                savedAlbumsError = ErrorMessages.formatDetailLoadError(err, getString),
                                savedAlbumsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearAlbumsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearAlbumsLoadingIfCurrent(serverId, token)
        }
        pluginAlbumsJob = job
    }

    fun ensurePluginFollowedArtistsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isFollowedArtistsFresh(clockMs(), favTtlMs) || state.isLoadingArtists)) return
        loadPluginFollowedArtistsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginFollowedArtists() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserFollowedArtists) return
        if (state.isLoadingArtists || state.artistsEnd || state.artistsPage <= 0) return
        loadPluginFollowedArtistsPage(server.id, page = state.artistsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginFollowedArtistsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginArtistsJob?.isActive == true) return
        val token = artistsRequestToken.incrementAndGet()
        if (force) pluginArtistsJob?.cancel()
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.followedArtists.isNotEmpty() }
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && artistsRequestToken.get() == token) {
                cur.copy(
                    isLoadingArtists = !hasHydrated || cur.isLoadingArtists,
                    followedArtistsError = null,
                    followedArtistsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getUserFollowedArtists(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (artistsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && artistsRequestToken.get() == token) {
                            cur.mergeFollowedArtistsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            cur
                        }
                    }
                    if (page == 1) {
                        snapshotStorage?.let { storage ->
                            runCatchingCancellable { storage.saveUserFollowedArtistsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && artistsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingArtists = false,
                                followedArtistsError = ErrorMessages.formatDetailLoadError(err, getString),
                                followedArtistsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearArtistsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearArtistsLoadingIfCurrent(serverId, token)
        }
        pluginArtistsJob = job
    }

    fun ensurePluginLikedSongsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isLikedSongsFresh(clockMs(), favTtlMs) || state.isLoadingLikedSongs)) return
        loadPluginLikedSongsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginLikedSongs() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.isLoggedIn || !state.capabilities.supportsUserLikedSongs) return
        if (state.isLoadingLikedSongs || state.likedSongsEnd || state.likedSongsPage <= 0) return
        loadPluginLikedSongsPage(server.id, page = state.likedSongsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginLikedSongsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginLikedSongsJob?.isActive == true) return
        val token = likedSongsRequestToken.incrementAndGet()
        if (force) pluginLikedSongsJob?.cancel()
        val hasHydrated = page == 1 && _pluginLibraryState.value.let { it.serverId == serverId && it.likedSongs.isNotEmpty() }
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && likedSongsRequestToken.get() == token) {
                cur.copy(
                    isLoadingLikedSongs = !hasHydrated || cur.isLoadingLikedSongs,
                    likedSongsError = null,
                    likedSongsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getUserLikedSongs(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (likedSongsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && likedSongsRequestToken.get() == token) {
                            cur.mergeLikedSongsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            cur
                        }
                    }
                    if (page == 1) {
                        snapshotStorage?.let { storage ->
                            runCatchingCancellable { storage.saveUserLikedSongsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && likedSongsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingLikedSongs = false,
                                likedSongsError = ErrorMessages.formatDetailLoadError(err, getString),
                                likedSongsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearLikedSongsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearLikedSongsLoadingIfCurrent(serverId, token)
        }
        pluginLikedSongsJob = job
    }

    fun ensurePluginSubscribedPodcastsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
        if (!force && (state.isSubscribedPodcastsFresh(clockMs(), favTtlMs) || state.isLoadingSubscribedPodcasts)) return
        loadPluginSubscribedPodcastsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginSubscribedPodcasts() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsUserSubscribedPodcasts) return
        if (state.supportsUserAuth && !state.isLoggedIn) return
        if (state.isLoadingSubscribedPodcasts || state.subscribedPodcastsEnd || state.subscribedPodcastsPage <= 0) return
        loadPluginSubscribedPodcastsPage(server.id, page = state.subscribedPodcastsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginSubscribedPodcastsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginSubscribedPodcastsJob?.isActive == true) return
        val token = subscribedPodcastsRequestToken.incrementAndGet()
        if (force) pluginSubscribedPodcastsJob?.cancel()
        val hasHydrated = page == 1 && _pluginLibraryState.value.let {
            it.serverId == serverId && it.subscribedPodcasts.isNotEmpty()
        }
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && subscribedPodcastsRequestToken.get() == token) {
                cur.copy(
                    isLoadingSubscribedPodcasts = !hasHydrated || cur.isLoadingSubscribedPodcasts,
                    subscribedPodcastsError = null,
                    subscribedPodcastsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getUserSubscribedPodcasts(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (subscribedPodcastsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    val savedAt = if (page == 1) clockMs() else null
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && subscribedPodcastsRequestToken.get() == token) {
                            cur.mergeSubscribedPodcastsPage(pageResult, savedAtEpochMs = savedAt)
                        } else {
                            cur
                        }
                    }
                    if (page == 1) {
                        snapshotStorage?.let { storage ->
                            runCatchingCancellable { storage.saveUserSubscribedPodcastsSnapshot(serverId, pageResult) }
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && subscribedPodcastsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingSubscribedPodcasts = false,
                                subscribedPodcastsError = ErrorMessages.formatDetailLoadError(err, getString),
                                subscribedPodcastsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearSubscribedPodcastsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearSubscribedPodcastsLoadingIfCurrent(serverId, token)
        }
        pluginSubscribedPodcastsJob = job
    }

    fun ensurePluginRecommendPodcastsLoaded(force: Boolean = false) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (!force && (state.recommendPodcastsPage > 0 || state.isLoadingRecommendPodcasts)) return
        loadPluginRecommendPodcastsPage(server.id, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginRecommendPodcasts() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id || !state.capabilities.supportsRecommendPodcasts) return
        if (state.isLoadingRecommendPodcasts || state.recommendPodcastsEnd || state.recommendPodcastsPage <= 0) return
        loadPluginRecommendPodcastsPage(server.id, page = state.recommendPodcastsPage + 1, registry = registry, force = false)
    }

    private fun loadPluginRecommendPodcastsPage(
        serverId: ServerId,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        if (!force && pluginRecommendPodcastsJob?.isActive == true) return
        val token = recommendPodcastsRequestToken.incrementAndGet()
        if (force) pluginRecommendPodcastsJob?.cancel()
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && recommendPodcastsRequestToken.get() == token) {
                cur.copy(
                    isLoadingRecommendPodcasts = true,
                    recommendPodcastsError = null,
                    recommendPodcastsRemediation = null,
                )
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getRecommendPodcasts(serverId, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (recommendPodcastsRequestToken.get() != token) return@launch
                res.onSuccess { pageResult ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && recommendPodcastsRequestToken.get() == token) {
                            cur.mergeRecommendPodcastsPage(pageResult)
                        } else {
                            cur
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && recommendPodcastsRequestToken.get() == token) {
                            cur.copy(
                                isLoadingRecommendPodcasts = false,
                                recommendPodcastsError = ErrorMessages.formatDetailLoadError(err, getString),
                                recommendPodcastsRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearRecommendPodcastsLoadingIfCurrent(serverId, token)
            }
        }
        job.invokeOnCompletion {
            clearRecommendPodcastsLoadingIfCurrent(serverId, token)
        }
        pluginRecommendPodcastsJob = job
    }

    private fun launchPluginLibrarySectionsRefresh(serverId: ServerId, epoch: Long) {
        val registry = sourceRegistry ?: return
        val source = registry.getSource(serverId) ?: return
        if (!source.capabilities.supportsCustomLibrarySections) return
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = scope.launch {
            val res = runCatchingCancellable {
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
    ) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (!force && (existing.page > 0 || existing.isLoading)) return
        loadPluginCustomSectionPage(server.id, section, page = 1, registry = registry, force = force)
    }

    fun loadMorePluginCustomSection(section: PluginLibrarySectionSpec) {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val state = _pluginLibraryState.value
        if (state.serverId != server.id) return
        if (section.requiresAuth && state.supportsUserAuth && !state.isLoggedIn) return
        val existing = state.customSectionState(section.id)
        if (existing.isLoading || existing.isEnd || existing.page <= 0) return
        loadPluginCustomSectionPage(server.id, section, page = existing.page + 1, registry = registry, force = false)
    }

    private fun loadPluginCustomSectionPage(
        serverId: ServerId,
        section: PluginLibrarySectionSpec,
        page: Int,
        registry: SourceRegistry,
        force: Boolean,
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val existingJob = pluginCustomSectionJobs[section.id]
        if (!force && existingJob?.isActive == true) return
        val token = nextCustomSectionToken(section.id)
        if (force) existingJob?.cancel()
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && isCurrentCustomSectionToken(section.id, token)) {
                cur.withCustomSectionLoading(section.id, true)
            } else {
                cur
            }
        }
        val job = scope.launch {
            try {
                val res = runCatchingCancellable {
                    registry.getLibrarySectionItems(serverId, section, page = page).getOrThrow()
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return@launch
                if (!isCurrentCustomSectionToken(section.id, token)) return@launch
                res.onSuccess { pageResult ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && isCurrentCustomSectionToken(section.id, token)) {
                            cur.mergeCustomSectionPage(section, pageResult)
                        } else {
                            cur
                        }
                    }
                }.onFailure { err ->
                    _pluginLibraryState.update { cur ->
                        if (cur.serverId == serverId && isCurrentCustomSectionToken(section.id, token)) {
                            cur.withCustomSectionError(
                                sectionId = section.id,
                                message = ErrorMessages.formatDetailLoadError(err, getString),
                                remediation = resolvePluginErrorRemediation(err),
                            )
                        } else {
                            cur
                        }
                    }
                }
            } finally {
                clearCustomSectionLoadingIfCurrent(serverId, section.id, token)
            }
        }
        job.invokeOnCompletion {
            clearCustomSectionLoadingIfCurrent(serverId, section.id, token)
        }
        pluginCustomSectionJobs[section.id] = job
    }

    // --- Write-through SWR snapshot persistence on confirmed mutations ---

    fun persistLikedSongsMutation(serverId: ServerId, song: Song, liked: Boolean) {
        val storage = snapshotStorage ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Song>? = null
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && cur.likedSongsPage > 0) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.likedSongs,
                    page = cur.likedSongsPage,
                    isEnd = cur.likedSongsEnd,
                )
                cur.copy(likedSongsSavedAtMs = nowMs)
            } else {
                cur
            }
        }
        scope.launch {
            runCatchingCancellable {
                val pageToSave = inMemorySnapshot ?: run {
                    val existing = storage.loadUserLikedSongsSnapshot(serverId)?.data
                    val starredSong = song.copy(isStarred = true)
                    if (existing != null) {
                        val nextItems = if (liked) {
                            (listOf(starredSong) + existing.items.filterNot { it.id == song.id }).toImmutableList()
                        } else {
                            existing.items.filterNot { it.id == song.id }.toImmutableList()
                        }
                        existing.copy(items = nextItems)
                    } else if (liked) {
                        PluginCatalogPage(items = persistentListOf(starredSong), page = 1, isEnd = false)
                    } else {
                        null
                    }
                }
                if (pageToSave != null) {
                    storage.saveUserLikedSongsSnapshot(serverId, pageToSave)
                }
            }
        }
    }

    fun persistSavedAlbumsMutation(serverId: ServerId, album: Album, saved: Boolean) {
        val storage = snapshotStorage ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Album>? = null
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && cur.albumsPage > 0) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.savedAlbums,
                    page = cur.albumsPage,
                    isEnd = cur.albumsEnd,
                )
                cur.copy(savedAlbumsSavedAtMs = nowMs)
            } else {
                cur
            }
        }
        scope.launch {
            runCatchingCancellable {
                val pageToSave = inMemorySnapshot ?: run {
                    val existing = storage.loadUserSavedAlbumsSnapshot(serverId)?.data
                    val starredAlbum = album.copy(isStarred = true)
                    if (existing != null) {
                        val nextItems = if (saved) {
                            (listOf(starredAlbum) + existing.items.filterNot { it.id == album.id }).toImmutableList()
                        } else {
                            existing.items.filterNot { it.id == album.id }.toImmutableList()
                        }
                        existing.copy(items = nextItems)
                    } else if (saved) {
                        PluginCatalogPage(items = persistentListOf(starredAlbum), page = 1, isEnd = false)
                    } else {
                        null
                    }
                }
                if (pageToSave != null) {
                    storage.saveUserSavedAlbumsSnapshot(serverId, pageToSave)
                }
            }
        }
    }

    fun persistFollowedArtistsMutation(serverId: ServerId, artist: Artist, followed: Boolean) {
        val storage = snapshotStorage ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginCatalogPage<Artist>? = null
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && cur.artistsPage > 0) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.followedArtists,
                    page = cur.artistsPage,
                    isEnd = cur.artistsEnd,
                )
                cur.copy(followedArtistsSavedAtMs = nowMs)
            } else {
                cur
            }
        }
        scope.launch {
            runCatchingCancellable {
                val pageToSave = inMemorySnapshot ?: run {
                    val existing = storage.loadUserFollowedArtistsSnapshot(serverId)?.data
                    val starredArtist = artist.copy(isStarred = true)
                    if (existing != null) {
                        val nextItems = if (followed) {
                            (listOf(starredArtist) + existing.items.filterNot { it.id == artist.id }).toImmutableList()
                        } else {
                            existing.items.filterNot { it.id == artist.id }.toImmutableList()
                        }
                        existing.copy(items = nextItems)
                    } else if (followed) {
                        PluginCatalogPage(items = persistentListOf(starredArtist), page = 1, isEnd = false)
                    } else {
                        null
                    }
                }
                if (pageToSave != null) {
                    storage.saveUserFollowedArtistsSnapshot(serverId, pageToSave)
                }
            }
        }
    }

    fun persistPlaylistsMutation(
        serverId: ServerId,
        fallbackTransform: (PluginUserPlaylistsPage) -> PluginUserPlaylistsPage,
    ) {
        val storage = snapshotStorage ?: return
        val nowMs = clockMs()
        var inMemorySnapshot: PluginUserPlaylistsPage? = null
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && cur.playlistsPage > 0) {
                inMemorySnapshot = PluginUserPlaylistsPage(
                    likedPlaylist = cur.likedPlaylist,
                    created = cur.createdPlaylists,
                    subscribed = cur.subscribedPlaylists,
                    page = cur.playlistsPage,
                    isEnd = cur.playlistsEnd,
                )
                cur.copy(playlistsSavedAtMs = nowMs)
            } else {
                cur
            }
        }
        scope.launch {
            runCatchingCancellable {
                val pageToSave = inMemorySnapshot ?: run {
                    val existing = storage.loadUserPlaylistsSnapshot(serverId)?.data
                        ?: PluginUserPlaylistsPage(page = 1, isEnd = false)
                    fallbackTransform(existing)
                }
                storage.saveUserPlaylistsSnapshot(serverId, pageToSave)
            }
        }
    }

    fun persistSubscribedPodcastsMutation(serverId: ServerId, podcast: Podcast, subscribed: Boolean) {
        val storage = snapshotStorage ?: return
        val nowMs = clockMs()
        val normalized = podcast.copy(serverId = podcast.serverId ?: serverId, subscribed = subscribed)
        var inMemorySnapshot: PluginCatalogPage<Podcast>? = null
        _pluginLibraryState.update { cur ->
            if (cur.serverId == serverId && cur.subscribedPodcastsPage > 0) {
                inMemorySnapshot = PluginCatalogPage(
                    items = cur.subscribedPodcasts,
                    page = cur.subscribedPodcastsPage,
                    isEnd = cur.subscribedPodcastsEnd,
                )
                cur.copy(subscribedPodcastsSavedAtMs = nowMs)
            } else {
                cur
            }
        }
        scope.launch {
            runCatchingCancellable {
                val pageToSave = inMemorySnapshot ?: run {
                    val existing = storage.loadUserSubscribedPodcastsSnapshot(serverId)?.data
                    if (existing != null) {
                        val nextItems = if (subscribed) {
                            (listOf(normalized) + existing.items.filterNot { it.id == normalized.id }).toImmutableList()
                        } else {
                            existing.items.filterNot { it.id == normalized.id }.toImmutableList()
                        }
                        existing.copy(items = nextItems)
                    } else if (subscribed) {
                        PluginCatalogPage(items = persistentListOf(normalized), page = 1, isEnd = false)
                    } else {
                        null
                    }
                }
                if (pageToSave != null) {
                    storage.saveUserSubscribedPodcastsSnapshot(serverId, pageToSave)
                }
            }
        }
    }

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
        playlistsRequestToken.incrementAndGet()
        albumsRequestToken.incrementAndGet()
        artistsRequestToken.incrementAndGet()
        likedSongsRequestToken.incrementAndGet()
        subscribedPodcastsRequestToken.incrementAndGet()
        recommendPodcastsRequestToken.incrementAndGet()
        customSectionRequestTokens.values.forEach { it.incrementAndGet() }

        pluginSnapshotHydrationJob?.cancel()
        pluginSnapshotHydrationJob = null
        pluginHomeAccountJob?.cancel()
        pluginHomeAccountJob = null
        pluginPlaylistsJob?.cancel()
        pluginPlaylistsJob = null
        pluginAlbumsJob?.cancel()
        pluginAlbumsJob = null
        pluginArtistsJob?.cancel()
        pluginArtistsJob = null
        pluginLikedSongsJob?.cancel()
        pluginLikedSongsJob = null
        pluginSubscribedPodcastsJob?.cancel()
        pluginSubscribedPodcastsJob = null
        pluginRecommendPodcastsJob?.cancel()
        pluginRecommendPodcastsJob = null
        pluginLibrarySectionsJob?.cancel()
        pluginLibrarySectionsJob = null
        pluginCustomSectionJobs.values.forEach { it.cancel() }
        pluginCustomSectionJobs.clear()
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
        _pluginHomeError.value = null
        _pluginLibraryState.value = PluginLibraryState()
    }
}
