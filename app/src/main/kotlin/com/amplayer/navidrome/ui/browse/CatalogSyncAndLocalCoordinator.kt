package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.local.LocalScanMode
import com.amplayer.navidrome.ui.LibraryCountsState
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.local.LocalFolderBrowserLogic
import com.amplayer.navidrome.ui.local.LocalFolderNavLocation
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal fun resolveNewlyEnabledHomeSections(
    previousEnabled: Set<HomeSectionKey>?,
    nextEnabled: Set<HomeSectionKey>,
): Set<HomeSectionKey> {
    val baseline = previousEnabled ?: HomeSectionKey.DefaultEnabled
    return nextEnabled - baseline
}

/**
 * Coordinates Subsonic Listen Now / background full-catalog synchronization, catalog index rebuilds,
 * and Local Folder scanning, file-watcher lifecycle, directory navigation, and audio-spec filtering.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CatalogSyncAndLocalCoordinator(
    private val scope: CoroutineScope,
    private val serverRepository: ServerRepository,
    private val activeServer: StateFlow<ServerConfig?>,
    private val playbackState: StateFlow<PlaybackUiState>,
    private val libraryRepository: LibraryRepository,
    private val localFolderLibraryManager: LocalFolderSessionBridge,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val uiPreferencesRepository: AppUiPreferencesRepository?,
    private val listenNowLoader: ListenNowLoader,
    private val refreshSlot: BrowseRefreshSlot,
    private val listenNowSections: MutableStateFlow<ListenNowSectionsState>,
    private val isRefreshing: MutableStateFlow<Boolean>,
    private val libraryCounts: StateFlow<LibraryCountsState>,
    private val allSongs: StateFlow<ImmutableList<Song>>,
    private val detailCoordinator: DetailRouteCoordinator,
    private val quickPlayCoordinator: QuickPlayQueueCoordinator,
    private val fullCatalogSyncStartupDelayMs: Long,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val supportsRemoteFullCatalogSync: (ServerConfig) -> Boolean = { it.supportsRemoteFullCatalogSync() },
    private val onPluginRebuildHomeRefresh: (ServerConfig, Long) -> Unit = { _, _ -> },
    localScanClockMs: () -> Long = System::currentTimeMillis,
) {
    private val localScanDedupeGate = LocalScanDedupeGate(localScanClockMs)
    private data class FullCatalogSyncToggleKey(
        val id: ServerId,
        val musicFolderId: String?,
        val supportsRemoteSync: Boolean,
        val enabled: Boolean,
    )
    private var directoryMetadataSyncJob: Job? = null
    private var lastPluginSyncScopeKey: Triple<Long, ServerId, Long>? = null

    @Volatile private var fullSongSyncJob: Job? = null
    @Volatile private var fullAlbumSyncJob: Job? = null
    private var homeSectionDemandJob: Job? = null

    private val enabledHomeSectionsState = MutableStateFlow<Set<HomeSectionKey>>(HomeSectionKey.DefaultEnabled)

    private val _isRefreshingSongs = MutableStateFlow(false)
    val isRefreshingSongs: StateFlow<Boolean> = _isRefreshingSongs.asStateFlow()

    private val _localScanStatus = MutableStateFlow<String?>(null)
    val localScanStatus: StateFlow<String?> = _localScanStatus.asStateFlow()

    private val _localFolderLocation = MutableStateFlow(LocalFolderNavLocation())
    val localFolderLocation: StateFlow<LocalFolderNavLocation> = _localFolderLocation.asStateFlow()

    private val _localDirectorySortMode = MutableStateFlow(LocalDirectorySortOrder.Default)
    val localDirectorySortMode: StateFlow<LocalDirectorySortOrder> = _localDirectorySortMode.asStateFlow()

    private data class LocalDirectoryCacheKey(
        val serverId: ServerId,
        val rootId: String?,
        val relativePath: String,
    )

    private val localDirectoryListingCacheLock = Any()
    private val localDirectoryListingCache =
        LinkedHashMap<LocalDirectoryCacheKey, StateFlow<LocalDirectoryListing>>(16, 0.75f, true)

    /**
     * Returns an isolated, LRU-cached [StateFlow] of directory contents for `(serverId, location)`
     * so simultaneous parent and child folder routes remain independent during nested transitions
     * and back navigation renders cached rows on frame 0 without flashing empty.
     */
    fun observeLocalDirectoryListingFor(
        serverId: ServerId,
        location: LocalFolderNavLocation,
    ): StateFlow<LocalDirectoryListing> {
        val key = LocalDirectoryCacheKey(serverId, location.rootId, location.relativePath)
        synchronized(localDirectoryListingCacheLock) {
            localDirectoryListingCache[key]?.let { return it }
            if (localDirectoryListingCache.size >= MAX_LOCAL_DIRECTORY_CACHE_ENTRIES) {
                localDirectoryListingCache.keys.firstOrNull()?.let { localDirectoryListingCache.remove(it) }
            }
            val flow = combine(
                libraryRepository.observeLocalDirectoryListing(serverId, location.rootId, location.relativePath),
                _localDirectorySortMode,
            ) { listing, sortMode ->
                listing.copy(songs = LocalFolderBrowserLogic.sortSongs(listing.songs, sortMode))
            }.flowOn(Dispatchers.Default).stateIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = LocalDirectoryListing(location.rootId, location.relativePath, persistentListOf(), persistentListOf()),
            )
            localDirectoryListingCache[key] = flow
            return flow
        }
    }

    val localDirectoryListing: StateFlow<LocalDirectoryListing> = combine(
        activeServer.map { server -> server?.takeIf { it.isLocalFolder }?.id }.distinctUntilChanged(),
        _localFolderLocation,
    ) { serverId, location -> serverId to location }.flatMapLatest { (serverId, location) ->
        if (serverId == null) {
            flowOf(LocalDirectoryListing(null, "", persistentListOf(), persistentListOf()))
        } else {
            combine(
                libraryRepository.observeLocalDirectoryListing(serverId, location.rootId, location.relativePath),
                _localDirectorySortMode,
            ) { listing, sortMode ->
                listing.copy(songs = LocalFolderBrowserLogic.sortSongs(listing.songs, sortMode))
            }.flowOn(Dispatchers.Default)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LocalDirectoryListing(null, "", persistentListOf(), persistentListOf()),
    )

    private val _localTechFilter = MutableStateFlow(LibraryTechFilter())
    val localTechFilter: StateFlow<LibraryTechFilter> = _localTechFilter.asStateFlow()

    val availableLocalTechFacets: StateFlow<LocalTechFacets> = activeServer
        .map { server -> server?.takeIf { it.isLocalFolder }?.id }
        .distinctUntilChanged()
        .flatMapLatest { serverId ->
            if (serverId == null) flowOf(LocalTechFacets())
            else libraryRepository.observeAvailableLocalTechFacets(serverId)
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LocalTechFacets(),
        )

    val filteredLocalSongs: StateFlow<ImmutableList<Song>> = combine(
        activeServer.map { server -> server?.takeIf { it.isLocalFolder }?.id }.distinctUntilChanged(),
        _localTechFilter,
    ) { serverId, filter ->
        serverId to filter
    }.flatMapLatest { (serverId, filter) ->
        if (serverId == null || !LocalFolderBrowserLogic.isFilterActive(filter)) {
            flowOf(persistentListOf())
        } else {
            libraryRepository.observeLocalSongsFiltered(serverId, filter)
        }
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = 1_000L,
            replayExpirationMillis = 0L,
        ),
        initialValue = persistentListOf(),
    )

    fun startObservers() {
        uiPreferencesRepository?.let { prefsRepo ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                var previousEnabled: Set<HomeSectionKey>? = null
                prefsRepo.preferences
                    .map { it.enabledHomeSections }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        val prev = previousEnabled
                        previousEnabled = enabled
                        enabledHomeSectionsState.value = enabled
                        if (resolveNewlyEnabledHomeSections(prev, enabled).isNotEmpty()) {
                            val server = activeServer.value ?: return@collect
                            if (!server.isPlugin) {
                                launchMissingHomeSectionsLoad(server, sessionCoordinator.currentEpoch(), enabled)
                            }
                        }
                    }
            }
        }
        scope.launch {
            var previous: FullCatalogSyncToggleKey? = null
            serverRepository.activeServer
                .map { server ->
                    server?.let {
                        FullCatalogSyncToggleKey(
                            id = it.id,
                            musicFolderId = it.musicFolderId,
                            supportsRemoteSync = supportsRemoteFullCatalogSync(it),
                            enabled = it.backgroundCatalogSyncEnabled,
                        ) to it
                    }
                }
                .distinctUntilChangedBy { it?.first }
                .collect { pair ->
                    val prev = previous
                    val next = pair?.first
                    previous = next
                    if (prev != null && next != null &&
                        prev.id == next.id &&
                        prev.musicFolderId == next.musicFolderId &&
                        next.supportsRemoteSync && prev.enabled != next.enabled
                    ) {
                        if (next.enabled) {
                            launchFullCatalogSync(pair.second, sessionCoordinator.currentEpoch())
                        } else {
                            cancelFullCatalogSyncJobs()
                        }
                    }
                }
        }
    }

    fun applyPersistedSortMode(mode: LocalDirectorySortOrder) {
        _localDirectorySortMode.value = mode
    }

    fun clearScanStatus() {
        _localScanStatus.value = null
    }

    fun ensureStarredFresh(force: Boolean = false) {
        val server = activeServer.value ?: return
        if (!supportsRemoteFullCatalogSync(server)) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.reconcileStarred(server.id, server.musicFolderId, afterQueueDrain = force)
        }
    }

    fun refreshAllSongs(force: Boolean = false) {
        val server = activeServer.value ?: return
        if (!supportsRemoteFullCatalogSync(server) || _isRefreshingSongs.value) return
        if (!force && fullSongSyncJob?.isActive == true) return
        val epoch = sessionCoordinator.currentEpoch()
        if (force) fullSongSyncJob?.cancel()
        scope.launch {
            if (!force) {
                val existingCount = libraryRepository.observeSongCount(server.id).firstOrNull() ?: 0
                val syncComplete = libraryRepository.isFullSongSyncComplete(server.id, server.musicFolderId)
                if ((existingCount > 0 && syncComplete) || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            }
            _isRefreshingSongs.value = true
            try {
                libraryRepository.refreshAllSongs(server.id, server.musicFolderId, maxSongs = Int.MAX_VALUE, resetProgress = force)
            } finally {
                if (sessionCoordinator.isSessionCurrent(epoch, server.id)) _isRefreshingSongs.value = false
            }
        }
    }

    fun launchOnlineHomeRefresh(server: ServerConfig, epoch: Long, force: Boolean = false) {
        if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        val previous = refreshSlot.activeJob
        if (previous?.isActive == true && !force) return
        val token = refreshSlot.nextToken()
        previous?.cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            refreshMetadataAndListenNow(
                server.id, server.musicFolderId, epoch, force = force,
                isRequestCurrent = { refreshSlot.isCurrentToken(token) },
            )
        }
        next.invokeOnCompletion { if (refreshSlot.isCurrentToken(token) && sessionCoordinator.isSessionCurrent(epoch, server.id)) isRefreshing.value = false }
        refreshSlot.activeJob = next
        next.start()
    }

    fun launchPluginCatalogSync(
        server: ServerConfig,
        epoch: Long,
        authRevision: Long = 0L,
        includeFullCatalog: Boolean = server.backgroundCatalogSyncEnabled,
        forceMetadata: Boolean = false,
    ) {
        if (!supportsRemoteFullCatalogSync(server) || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        val scopeKey = Triple(epoch, server.id, authRevision)
        if (!forceMetadata && lastPluginSyncScopeKey == scopeKey) return
        lastPluginSyncScopeKey = scopeKey
        directoryMetadataSyncJob?.cancel()
        directoryMetadataSyncJob = scope.launch {
            syncRemoteCatalogDirectoryMetadata(libraryRepository, server.id, server.musicFolderId, forceMetadata) {
                sessionCoordinator.isSessionCurrent(epoch, server.id)
            }
        }
        if (includeFullCatalog) launchFullCatalogSync(server, epoch)
    }

    fun launchFullCatalogSync(server: ServerConfig, epoch: Long) {
        if (!supportsRemoteFullCatalogSync(server) || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        cancelFullCatalogSyncJobs()
        val albumJob = scope.launch(start = CoroutineStart.LAZY) {
            if (fullCatalogSyncStartupDelayMs > 0L) delay(fullCatalogSyncStartupDelayMs)
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.refreshAllAlbums(server.id, server.musicFolderId, maxAlbums = Int.MAX_VALUE)
        }
        val songJob = scope.launch(start = CoroutineStart.LAZY) {
            albumJob.join()
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            libraryRepository.refreshAllSongs(server.id, server.musicFolderId, maxSongs = Int.MAX_VALUE)
        }
        fullAlbumSyncJob = albumJob; fullSongSyncJob = songJob; albumJob.start(); songJob.start()
    }

    fun cancelFullCatalogSyncJobs() {
        fullSongSyncJob?.cancel(); fullSongSyncJob = null
        fullAlbumSyncJob?.cancel(); fullAlbumSyncJob = null
    }

    fun rebuildActiveServerCatalogIndex() {
        val server = activeServer.value ?: return
        if (!supportsRemoteFullCatalogSync(server)) return
        val epoch = sessionCoordinator.currentEpoch()
        refreshSlot.cancelActive()
        cancelFullCatalogSyncJobs()
        directoryMetadataSyncJob?.cancel(); directoryMetadataSyncJob = null
        lastPluginSyncScopeKey = null
        detailCoordinator.clearCatalogCachesOnly()
        listenNowSections.value = ListenNowSectionsState()
        libraryRepository.invalidateSearch(server.id)
        val token = refreshSlot.nextToken()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            if (!refreshSlot.isCurrentToken(token) || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            isRefreshing.value = true
            try {
                libraryRepository.rebuildServerCatalogIndex(server.id)
                if (!refreshSlot.isCurrentToken(token) || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
                if (server.isPlugin) {
                    if (refreshSlot.activeJob === coroutineContext[Job]) refreshSlot.activeJob = null
                    onPluginRebuildHomeRefresh(server, epoch)
                    syncRemoteCatalogDirectoryMetadata(libraryRepository, server.id, server.musicFolderId, force = true) {
                        sessionCoordinator.isSessionCurrent(epoch, server.id)
                    }
                } else {
                    refreshMetadataAndListenNow(
                        server.id, server.musicFolderId, epoch, force = true,
                        isRequestCurrent = { refreshSlot.isCurrentToken(token) },
                    )
                }
                val current = activeServer.value
                if (current != null && current.id == server.id && supportsRemoteFullCatalogSync(current) &&
                    current.backgroundCatalogSyncEnabled && sessionCoordinator.isSessionCurrent(epoch, server.id)
                ) {
                    launchFullCatalogSync(current, epoch)
                }
            } finally {
                if (refreshSlot.isCurrentToken(token) && sessionCoordinator.isSessionCurrent(epoch, server.id)) isRefreshing.value = false
            }
        }
        refreshSlot.activeJob = next
        next.start()
    }

    fun activateLocalFolderSession(server: ServerConfig, epoch: Long) {
        val token = refreshSlot.nextToken()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            loadLocalListenNowSections(server.id, epoch)
            scanAndLoadLocalFolder(server, epoch, mode = LocalScanMode.INCREMENTAL, deduplicate = true) { refreshSlot.isCurrentToken(token) }
            if (sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                localFolderLibraryManager.startWatching(server) { summary ->
                    LocalScanTelemetryStore.record(summary)
                    if (sessionCoordinator.isSessionCurrent(epoch, server.id)) loadLocalListenNowSections(server.id, epoch)
                }
            }
        }
        refreshSlot.activeJob = next; next.start()
    }

    fun launchLocalScan(server: ServerConfig, epoch: Long, mode: LocalScanMode = LocalScanMode.INCREMENTAL) {
        refreshSlot.cancelActive()
        val token = refreshSlot.nextToken()
        val next = scope.launch(start = CoroutineStart.LAZY) {
            scanAndLoadLocalFolder(server, epoch, mode = mode, deduplicate = false) { refreshSlot.isCurrentToken(token) }
        }
        refreshSlot.activeJob = next; next.start()
    }

    suspend fun scanAndLoadLocalFolder(
        server: ServerConfig,
        epoch: Long,
        mode: LocalScanMode = LocalScanMode.INCREMENTAL,
        deduplicate: Boolean = false,
        isRequestCurrent: () -> Boolean = { true },
    ) {
        if (!isRequestCurrent() || !sessionCoordinator.isSessionCurrent(epoch, server.id)) return
        if (deduplicate) {
            if (!localScanDedupeGate.tryBeginIncremental(server.id)) return
        } else {
            localScanDedupeGate.beginManual(server.id)
        }
        val forceFull = mode == LocalScanMode.FULL
        isRefreshing.value = true
        _localScanStatus.value = getString(R.string.bm_local_scanning_status, emptyArray())
        try {
            val summary = localFolderLibraryManager.scanFolder(server, mode = mode, force = forceFull).getOrNull()
            summary?.let(LocalScanTelemetryStore::record)
            if (isRequestCurrent() && sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                loadLocalListenNowSections(server.id, epoch, force = forceFull || summary?.changed == true)
            }
        } finally {
            localScanDedupeGate.finish(server.id)
            if (isRequestCurrent() && sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                isRefreshing.value = false; _localScanStatus.value = null
            }
        }
    }

    fun onAppForegrounded() {
        val server = activeServer.value ?: return
        if (!server.isLocalFolder) return
        if (!localScanDedupeGate.tryBeginIncremental(server.id)) return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            try {
                val summary = localFolderLibraryManager.scanFolder(server, mode = LocalScanMode.INCREMENTAL, force = false).getOrNull()
                summary?.let(LocalScanTelemetryStore::record)
                if (summary != null && summary.changed && sessionCoordinator.isSessionCurrent(epoch, server.id)) {
                    loadLocalListenNowSections(server.id, epoch)
                }
            } finally {
                localScanDedupeGate.finish(server.id)
            }
        }
    }

    fun rescanActiveLocalFolder(mode: LocalScanMode = LocalScanMode.INCREMENTAL) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        rescanLocalFolder(server, mode)
    }

    fun rescanLocalFolder(server: ServerConfig, mode: LocalScanMode = LocalScanMode.INCREMENTAL) {
        if (!server.isLocalFolder) return
        if (activeServer.value?.id == server.id) {
            launchLocalScan(server, sessionCoordinator.currentEpoch(), mode)
        } else {
            scope.launch {
                localScanDedupeGate.beginManual(server.id)
                try {
                    localFolderLibraryManager.scanFolder(server, mode = mode, force = (mode == LocalScanMode.FULL))
                        .getOrNull()?.let(LocalScanTelemetryStore::record)
                } finally {
                    localScanDedupeGate.finish(server.id)
                }
            }
        }
    }

    fun selectLocalFolderLocation(location: LocalFolderNavLocation) {
        _localFolderLocation.value = location
    }

    fun navigateLocalFolderUp(): Boolean {
        val parent = LocalFolderBrowserLogic.navigateUp(_localFolderLocation.value) ?: return false
        _localFolderLocation.value = parent
        return true
    }

    fun setLocalDirectorySortMode(mode: LocalDirectorySortOrder) {
        _localDirectorySortMode.value = mode
        uiPreferencesRepository?.let { repo ->
            scope.launch { repo.setLocalDirectorySortOrder(mode) }
        }
    }

    fun updateLocalTechFilter(filter: LibraryTechFilter) {
        _localTechFilter.value = filter
    }

    fun locateCurrentPlayingInLocalFolders(
        onLocated: ((LocalFolderNavLocation) -> Unit)? = null,
    ) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val currentSong = playbackState.value.currentSong?.takeIf { it.serverId == server.id } ?: return
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch {
            val found = libraryRepository.findSongDirectoryLocation(server.id, currentSong.id) ?: return@launch
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id)) return@launch
            val location = LocalFolderNavLocation(
                rootId = found.first,
                relativePath = found.second,
            )
            _localFolderLocation.value = location
            onLocated?.invoke(location)
        }
    }

    fun playLocalDirectory(
        includeSubdirectories: Boolean,
        shuffle: Boolean = false,
        location: LocalFolderNavLocation? = null,
    ) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val loc = location ?: _localFolderLocation.value
        val sortMode = _localDirectorySortMode.value
        if (!includeSubdirectories) {
            val cachedSongs = synchronized(localDirectoryListingCacheLock) {
                localDirectoryListingCache[
                    LocalDirectoryCacheKey(
                        serverId = server.id,
                        rootId = loc.rootId,
                        relativePath = loc.relativePath,
                    ),
                ]?.value?.songs
            }
            val songs = if (location != null) {
                cachedSongs.orEmpty().ifEmpty {
                    if (_localFolderLocation.value == loc) localDirectoryListing.value.songs else emptyList()
                }
            } else {
                localDirectoryListing.value.songs.ifEmpty { cachedSongs.orEmpty() }
            }
            if (songs.isNotEmpty()) {
                quickPlayCoordinator.playSongs(
                    songs = songs,
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = loc.relativePath.substringAfterLast('/').ifBlank { server.name },
                        type = QueueSourceType.PLAYLIST,
                        sourceId = "local-dir:${loc.rootId.orEmpty()}:${loc.relativePath}",
                    ),
                    shuffle = shuffle,
                )
            }
            return
        }
        val epoch = sessionCoordinator.currentEpoch()
        quickPlayCoordinator.playIntentCoordinator.launchReplaceFetch(
            isSessionCurrent = { sessionCoordinator.isSessionCurrent(epoch, server.id) },
            fetch = {
                val recursive = libraryRepository.getLocalDirectorySongsRecursive(
                    serverId = server.id,
                    rootId = loc.rootId,
                    relativePath = loc.relativePath,
                )
                LocalFolderBrowserLogic.sortSongs(recursive, sortMode)
            },
            onCommit = { songs ->
                if (songs.isNotEmpty()) {
                    quickPlayCoordinator.commitPlaySongs(
                        songs = songs,
                        startIndex = 0,
                        sourceContext = QueueSourceContext(
                            title = loc.relativePath.substringAfterLast('/').ifBlank { server.name },
                            type = QueueSourceType.PLAYLIST,
                            sourceId = "local-dir-rec:${loc.rootId.orEmpty()}:${loc.relativePath}",
                        ),
                        shuffle = shuffle,
                    )
                }
            },
        )
    }

    private fun launchMissingHomeSectionsLoad(
        server: ServerConfig,
        epoch: Long,
        enabledSections: Set<HomeSectionKey>,
    ) {
        homeSectionDemandJob?.cancel()
        homeSectionDemandJob = scope.launch {
            listenNowLoader.loadMissingEnabledSections(
                serverId = server.id,
                musicFolderId = server.musicFolderId,
                isLocalFolder = server.isLocalFolder,
                isOfflineMode = playbackState.value.offlineMode,
                epoch = epoch,
                enabledSections = enabledSections,
                currentSections = listenNowSections::value,
                updateSections = listenNowSections::update,
            )
        }
    }

    private suspend fun loadLocalListenNowSections(serverId: ServerId, epoch: Long, force: Boolean = false) {
        listenNowLoader.loadLocalSections(
            serverId = serverId, epoch = epoch,
            enabledSections = enabledHomeSectionsState.value, force = force,
            currentSections = listenNowSections::value, updateSections = listenNowSections::update,
        )
    }

    private suspend fun refreshMetadataAndListenNow(
        serverId: ServerId,
        musicFolderId: String?,
        epoch: Long,
        force: Boolean = false,
        isRequestCurrent: () -> Boolean = { true },
    ) {
        listenNowLoader.refreshMetadataAndListenNow(
            serverId = serverId, musicFolderId = musicFolderId, epoch = epoch, force = force,
            enabledSections = enabledHomeSectionsState.value, isOfflineMode = playbackState.value.offlineMode,
            currentSections = listenNowSections::value,
            updateSections = { if (isRequestCurrent()) listenNowSections.update(it) },
            onRefreshingChanged = { if (isRequestCurrent()) isRefreshing.value = it },
            isRequestCurrent = isRequestCurrent,
        )
    }

    fun resetSessionState() {
        homeSectionDemandJob?.cancel(); homeSectionDemandJob = null
        directoryMetadataSyncJob?.cancel(); directoryMetadataSyncJob = null
        lastPluginSyncScopeKey = null
        cancelFullCatalogSyncJobs()
        _localScanStatus.value = null
        _localFolderLocation.value = LocalFolderNavLocation()
        _localTechFilter.value = LibraryTechFilter()
        synchronized(localDirectoryListingCacheLock) {
            localDirectoryListingCache.clear()
        }
    }

    private companion object {
        const val MAX_LOCAL_DIRECTORY_CACHE_ENTRIES = 8
    }
}
