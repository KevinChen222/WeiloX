package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.RouteDetailFreshness
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.plugin.PluginSearchUiState
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import java.util.Collections
import java.util.Locale
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Coordinates debounced catalog search (Room FTS + Subsonic `search3`) and in-memory plugin
 * multi-tab / custom-tab search + search suggestions with zero Room writes on `plugin:*` sources.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchBrowseCoordinator(
    private val scope: CoroutineScope,
    private val activeServer: StateFlow<ServerConfig?>,
    private val libraryRepository: LibraryRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val getString: (Int, Array<out Any>) -> String,
    private val authRevisionProvider: () -> Long = { 0L },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class SearchRequestTuple(
        val serverId: ServerId?,
        val query: String,
        val requestedType: PluginSearchType,
        val requestedCustomTabId: String?,
    )

    private data class GenreCoverScope(
        val serverId: ServerId,
        val musicFolderId: String?,
    )

    private var pluginSearchJob: Job? = null
    private var genreCoverParentJob: Job? = null
    private var genreCoverSeedJob: Job? = null
    private var activeGenreCoverScope: GenreCoverScope? = null
    private val attemptedGenreCoverKeys: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val genreCoverSemaphore = Semaphore(permits = GENRE_COVER_FETCH_CONCURRENCY)
    private val searchRefresh = MutableStateFlow(0L)
    private val pluginSearchCache = PluginSearchSnapshotCache(clockMs = clockMs)

    private val _genreCoverArtIds = MutableStateFlow<ImmutableMap<String, String>>(persistentMapOf())
    val genreCoverArtIds: StateFlow<ImmutableMap<String, String>> = _genreCoverArtIds.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pluginSearchType = MutableStateFlow(PluginSearchType.SONG)
    private val _pluginCustomSearchTabId = MutableStateFlow<String?>(null)
    private val _pluginSearchState = MutableStateFlow(PluginSearchUiState())
    val pluginSearchState: StateFlow<PluginSearchUiState> = _pluginSearchState.asStateFlow()

    val searchState: StateFlow<SearchUiResult> = combine(
        activeServer.map { server -> server?.takeUnless { it.isPlugin }?.let { it.id to it.musicFolderId } }.distinctUntilChanged(),
        searchRefresh,
    ) { serverPair, revision -> serverPair to revision }
        .flatMapLatest { (serverPair, _) ->
            if (serverPair == null) {
                flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
            } else {
                libraryRepository.search(
                    serverId = serverPair.first,
                    queryFlow = _searchQuery,
                    musicFolderId = serverPair.second,
                )
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS),
        )

    fun startObservers() {
        scope.launch {
            combine(
                activeServer.map { server -> server?.takeIf { it.isPlugin }?.id }.distinctUntilChanged(),
                _searchQuery,
                _pluginSearchType,
                _pluginCustomSearchTabId,
                searchRefresh,
            ) { pluginServerId, query, type, customTabId, _ ->
                SearchRequestTuple(
                    serverId = pluginServerId,
                    query = query,
                    requestedType = type,
                    requestedCustomTabId = customTabId,
                )
            }.collectLatest { req ->
                val pluginServerId = req.serverId
                if (pluginServerId == null) {
                    _pluginSearchState.value = PluginSearchUiState()
                    return@collectLatest
                }
                val source = sourceRegistry?.getSource(pluginServerId)
                val supported = source
                    ?.supportedSearchTypes
                    ?.takeIf { it.isNotEmpty() }
                    ?: PluginSearchUiState.DEFAULT_PLUGIN_SEARCH_TYPES
                val customTabs = source?.customSearchTabs ?: persistentListOf()
                val supportsSuggestions = source?.capabilities?.supportsSearchSuggestions == true
                val activeCustomTab = req.requestedCustomTabId?.let { id ->
                    customTabs.firstOrNull { it.id == id }
                }
                val effectiveType = if (req.requestedType in supported) {
                    req.requestedType
                } else {
                    supported.first()
                }
                val trimmed = req.query.trim()
                if (trimmed.isEmpty()) {
                    _pluginSearchState.value = PluginSearchUiState(
                        query = "",
                        activeType = effectiveType,
                        supportedTypes = supported,
                        customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions,
                    )
                    return@collectLatest
                }
                val current = _pluginSearchState.value
                val authRev = authRevisionProvider()
                val sameQuery = current.query == trimmed
                val alreadyLoaded = if (activeCustomTab != null) current.pageForCustomTab(activeCustomTab.id) > 0 else current.pageFor(effectiveType) > 0
                if (sameQuery && alreadyLoaded) {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType, supportedTypes = supported, customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id, supportsSuggestions = supportsSuggestions,
                        isLoadingInitial = false, errorMessage = null, errorRemediation = null,
                    )
                    return@collectLatest
                }
                val cachedLookup = if (!sameQuery) {
                    val freshTtl = minOf(CacheRuntimePolicy.ttlMs(CacheResourceKind.SEARCH_SNAPSHOT), RouteDetailStateCache.FRESH_TTL_MS)
                    pluginSearchCache.lookup(pluginServerId, authRev, trimmed, freshTtlMs = freshTtl)
                } else null
                val cachedTabLoaded = cachedLookup?.state?.let { snap ->
                    if (activeCustomTab != null) snap.pageForCustomTab(activeCustomTab.id) > 0 else snap.pageFor(effectiveType) > 0
                } == true
                if (cachedLookup != null && cachedTabLoaded) {
                    _pluginSearchState.value = cachedLookup.state.copy(
                        query = trimmed, activeType = effectiveType, supportedTypes = supported,
                        customTabs = customTabs, activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions, isLoadingInitial = false,
                        isLoadingMore = false, errorMessage = null, errorRemediation = null,
                    )
                    if (cachedLookup.freshness == RouteDetailFreshness.FRESH) return@collectLatest
                } else if (!sameQuery) {
                    val base = cachedLookup?.state ?: PluginSearchUiState(
                        suggestions = if (current.suggestionsQuery == trimmed) current.suggestions else persistentListOf(),
                        suggestionsQuery = if (current.suggestionsQuery == trimmed) current.suggestionsQuery else "",
                    )
                    _pluginSearchState.value = base.copy(
                        query = trimmed, activeType = effectiveType, supportedTypes = supported,
                        customTabs = customTabs, activeCustomTabId = activeCustomTab?.id,
                        supportsSuggestions = supportsSuggestions, isLoadingInitial = true,
                        isLoadingMore = false, errorMessage = null, errorRemediation = null,
                    )
                    delay(PLUGIN_SEARCH_DEBOUNCE_MS)
                } else {
                    _pluginSearchState.value = current.copy(
                        activeType = effectiveType, supportedTypes = supported, customTabs = customTabs,
                        activeCustomTabId = activeCustomTab?.id, supportsSuggestions = supportsSuggestions,
                        isLoadingInitial = true, isLoadingMore = false, errorMessage = null, errorRemediation = null,
                    )
                }
                val silentRevalidate = cachedLookup != null && cachedTabLoaded
                val epoch = sessionCoordinator.currentEpoch()
                val result = runSuspendCatching {
                    if (activeCustomTab != null) {
                        sourceRegistry?.searchCustomTab(pluginServerId, activeCustomTab, trimmed, page = 1)?.getOrThrow()
                    } else {
                        sourceRegistry?.search(pluginServerId, trimmed, effectiveType, page = 1)?.getOrThrow()
                    }
                }
                if (!sessionCoordinator.isSessionCurrent(epoch, pluginServerId) || _searchQuery.value.trim() != trimmed) {
                    return@collectLatest
                }
                result.onSuccess { pageResult ->
                    if (pageResult != null) {
                        var committed: PluginSearchUiState? = null
                        _pluginSearchState.update { state ->
                            if (state.query != trimmed) state
                            else (if (activeCustomTab != null) state.mergeCustomTabPage(activeCustomTab, pageResult) else state.mergePage(pageResult)).also { committed = it }
                        }
                        committed?.let { pluginSearchCache.put(pluginServerId, authRev, trimmed, it) }
                    } else {
                        _pluginSearchState.update { it.copy(isLoadingInitial = false) }
                    }
                }.onFailure { err ->
                    if (silentRevalidate) return@onFailure
                    _pluginSearchState.update { state ->
                        if (state.query == trimmed) {
                            state.copy(
                                isLoadingInitial = false, isLoadingMore = false,
                                errorMessage = ErrorMessages.formatDetailLoadError(err, getString),
                                errorRemediation = resolvePluginErrorRemediation(err),
                            )
                        } else state
                    }
                }
            }
        }

        scope.launch {
            combine(
                activeServer.map { server -> server?.takeIf { it.isPlugin }?.id }.distinctUntilChanged(),
                _searchQuery,
            ) { pluginServerId, query ->
                pluginServerId to query
            }.collectLatest { (pluginServerId, rawQuery) ->
                if (pluginServerId == null) return@collectLatest
                val source = sourceRegistry?.getSource(pluginServerId)
                val supportsSuggestions = source?.capabilities?.supportsSearchSuggestions == true
                val trimmed = rawQuery.trim()
                if (!supportsSuggestions || trimmed.isEmpty()) {
                    _pluginSearchState.update { state ->
                        state.copy(
                            supportsSuggestions = supportsSuggestions,
                            suggestions = persistentListOf(),
                            suggestionsQuery = "",
                            isLoadingSuggestions = false,
                        )
                    }
                    return@collectLatest
                }
                _pluginSearchState.update { state ->
                    state.copy(
                        supportsSuggestions = true,
                        isLoadingSuggestions = true,
                    )
                }
                delay(PLUGIN_SEARCH_SUGGESTIONS_DEBOUNCE_MS)
                val epoch = sessionCoordinator.currentEpoch()
                val suggestions = runSuspendCatching {
                    sourceRegistry?.getSearchSuggestions(pluginServerId, trimmed)?.getOrNull()
                }.getOrNull() ?: persistentListOf()
                if (!sessionCoordinator.isSessionCurrent(epoch, pluginServerId) ||
                    _searchQuery.value.trim() != trimmed
                ) {
                    return@collectLatest
                }
                _pluginSearchState.update { state ->
                    if (state.query == trimmed || _searchQuery.value.trim() == trimmed) {
                        state.copy(
                            supportsSuggestions = true,
                            suggestions = suggestions,
                            suggestionsQuery = trimmed,
                            isLoadingSuggestions = false,
                        )
                    } else {
                        state
                    }
                }
            }
        }

        scope.launch {
            activeServer
                .map { server ->
                    server?.takeUnless { it.isPlugin }?.let {
                        GenreCoverScope(serverId = it.id, musicFolderId = it.musicFolderId)
                    }
                }
                .distinctUntilChanged()
                .collect { targetScope ->
                    if (activeGenreCoverScope != targetScope) {
                        resetGenreCoverState(targetScope)
                        if (targetScope != null) {
                            launchGenreCoverRoomSeed(targetScope)
                        }
                    }
                }
        }
    }

    /**
     * Lazily resolves genre-matched `coverArtId`s for visible [genres] on the Search screen:
     * waits for the local Room batch query first, then fetches only still-missing genres from
     * Navidrome/OpenSubsonic with bounded concurrency (`<= 2`, inside `SubsonicRequestBudget`'s
     * 4-request ceiling) and caches both hits and empty results per server session.
     */
    fun ensureGenreCovers(genres: List<String>) {
        val server = activeServer.value?.takeUnless { it.isPlugin } ?: return
        val targetScope = GenreCoverScope(serverId = server.id, musicFolderId = server.musicFolderId)
        if (activeGenreCoverScope != targetScope) {
            resetGenreCoverState(targetScope)
            launchGenreCoverRoomSeed(targetScope)
        }
        val normalizedTargets = genres.mapNotNull { raw ->
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) null else trimmed.lowercase(Locale.ROOT) to trimmed
        }.distinctBy { it.first }
        if (normalizedTargets.isEmpty()) return

        if (!server.id.isSubsonicServerId) return

        val existing = _genreCoverArtIds.value
        val toFetch = normalizedTargets.filter { (key, _) ->
            key !in existing && attemptedGenreCoverKeys.add(key)
        }
        if (toFetch.isEmpty()) return

        val parent = genreCoverParentJob ?: SupervisorJob(scope.coroutineContext[Job]).also {
            genreCoverParentJob = it
        }
        val seedJob = genreCoverSeedJob
        val epoch = sessionCoordinator.currentEpoch()
        scope.launch(parent) {
            seedJob?.join()
            if (!sessionCoordinator.isSessionCurrent(epoch, targetScope.serverId) ||
                activeGenreCoverScope != targetScope
            ) {
                toFetch.forEach { (key, _) -> attemptedGenreCoverKeys.remove(key) }
                return@launch
            }
            val seeded = _genreCoverArtIds.value
            val stillMissing = toFetch.filter { (key, _) -> key !in seeded }
            if (stillMissing.isEmpty()) return@launch

            stillMissing.forEach { (key, genreName) ->
                launch {
                    try {
                        genreCoverSemaphore.withPermit {
                            if (!sessionCoordinator.isSessionCurrent(epoch, targetScope.serverId) ||
                                activeGenreCoverScope != targetScope
                            ) {
                                attemptedGenreCoverKeys.remove(key)
                                return@withPermit
                            }
                            val coverArtId = withContext(Dispatchers.IO) {
                                libraryRepository.fetchRemoteGenreCoverArtId(
                                    serverId = targetScope.serverId,
                                    genre = genreName,
                                    musicFolderId = targetScope.musicFolderId,
                                )
                            }
                            if (!sessionCoordinator.isSessionCurrent(epoch, targetScope.serverId) ||
                                activeGenreCoverScope != targetScope
                            ) {
                                attemptedGenreCoverKeys.remove(key)
                                return@withPermit
                            }
                            if (!coverArtId.isNullOrBlank()) {
                                _genreCoverArtIds.update { current ->
                                    if (current[key] == coverArtId) {
                                        current
                                    } else {
                                        (current + (key to coverArtId)).toImmutableMap()
                                    }
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        attemptedGenreCoverKeys.remove(key)
                        throw ce
                    }
                }
            }
        }
    }

    private fun resetGenreCoverState(nextScope: GenreCoverScope?) {
        genreCoverParentJob?.cancel()
        genreCoverParentJob = nextScope?.let { SupervisorJob(scope.coroutineContext[Job]) }
        genreCoverSeedJob = null
        activeGenreCoverScope = nextScope
        attemptedGenreCoverKeys.clear()
        _genreCoverArtIds.value = persistentMapOf()
    }

    private fun launchGenreCoverRoomSeed(targetScope: GenreCoverScope) {
        val parent = genreCoverParentJob ?: SupervisorJob(scope.coroutineContext[Job]).also {
            genreCoverParentJob = it
        }
        val epoch = sessionCoordinator.currentEpoch()
        genreCoverSeedJob = scope.launch(parent) {
            val cached = runSuspendCatching {
                withContext(Dispatchers.IO) {
                    libraryRepository.getCachedGenreCoverArtIds(
                        serverId = targetScope.serverId,
                        musicFolderId = targetScope.musicFolderId,
                    )
                }
            }.getOrDefault(emptyMap())
            if (!sessionCoordinator.isSessionCurrent(epoch, targetScope.serverId) ||
                activeGenreCoverScope != targetScope
            ) {
                return@launch
            }
            if (cached.isNotEmpty()) {
                _genreCoverArtIds.update { current ->
                    val merged = LinkedHashMap<String, String>(cached.size + current.size)
                    merged.putAll(cached)
                    merged.putAll(current)
                    merged.toImmutableMap()
                }
            }
        }
    }

    fun bumpSearchRefresh() {
        searchRefresh.update { it + 1 }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectPluginSearchType(type: PluginSearchType) {
        _pluginCustomSearchTabId.value = null
        _pluginSearchType.value = type
    }

    fun selectPluginCustomSearchTab(tabId: String) {
        _pluginCustomSearchTabId.value = tabId
    }

    fun loadMorePluginSearch() {
        val server = activeServer.value?.takeIf { it.isPlugin } ?: return
        val registry = sourceRegistry ?: return
        val snapshot = _pluginSearchState.value
        val activeCustomTab = snapshot.activeCustomTab
        val activeType = snapshot.activeType
        val query = snapshot.query.trim()
        if (query.isEmpty() || snapshot.isLoadingInitial || snapshot.isLoadingMore || snapshot.isCurrentTabEnd()) {
            return
        }
        val nextPage = snapshot.currentTabPage() + 1
        val epoch = sessionCoordinator.currentEpoch()
        pluginSearchJob?.cancel()
        _pluginSearchState.update { it.copy(isLoadingMore = true, errorMessage = null, errorRemediation = null) }
        pluginSearchJob = scope.launch {
            val result = runSuspendCatching {
                if (activeCustomTab != null) {
                    registry.searchCustomTab(
                        serverId = server.id,
                        tab = activeCustomTab,
                        query = query,
                        page = nextPage,
                    ).getOrThrow()
                } else {
                    registry.search(
                        serverId = server.id,
                        query = query,
                        type = activeType,
                        page = nextPage,
                    ).getOrThrow()
                }
            }
            if (!sessionCoordinator.isSessionCurrent(epoch, server.id) ||
                _pluginSearchState.value.query != query
            ) {
                return@launch
            }
            result.onSuccess { pageResult ->
                var committed: PluginSearchUiState? = null
                _pluginSearchState.update { state ->
                    if (state.query != query) state
                    else (if (activeCustomTab != null) state.mergeCustomTabPage(activeCustomTab, pageResult) else state.mergePage(pageResult)).also { committed = it }
                }
                committed?.let { pluginSearchCache.put(server.id, authRevisionProvider(), query, it) }
            }.onFailure { err ->
                _pluginSearchState.update { state ->
                    if (state.query == query) {
                        state.copy(
                            isLoadingMore = false,
                            errorMessage = ErrorMessages.formatDetailLoadError(err, getString),
                            errorRemediation = resolvePluginErrorRemediation(err),
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun refreshSearch() {
        val serverId = activeServer.value?.id ?: return
        if (serverId.isPluginId) {
            pluginSearchCache.invalidateQuery(serverId, _searchQuery.value)
            _pluginSearchState.update {
                it.copy(
                    songsPage = 0, albumsPage = 0, artistsPage = 0, playlistsPage = 0,
                    podcastsPage = 0, podcastEpisodesPage = 0, customTabResults = persistentMapOf(),
                )
            }
        } else {
            libraryRepository.invalidateSearch(serverId)
        }
        searchRefresh.update { it + 1 }
    }

    fun onPluginAuthStateChanged(serverId: ServerId) {
        pluginSearchCache.invalidateByServer(serverId)
    }

    fun cancelJobs() {
        pluginSearchJob?.cancel()
        pluginSearchJob = null
        genreCoverParentJob?.cancel()
        genreCoverParentJob = null
        genreCoverSeedJob = null
    }

    fun resetSessionState() {
        cancelJobs()
        pluginSearchCache.clear()
        activeGenreCoverScope = null
        attemptedGenreCoverKeys.clear()
        _genreCoverArtIds.value = persistentMapOf()
        _pluginSearchState.value = PluginSearchUiState()
        _pluginSearchType.value = PluginSearchType.SONG
        _pluginCustomSearchTabId.value = null
        _searchQuery.value = ""
    }

    companion object {
        private const val PLUGIN_SEARCH_DEBOUNCE_MS: Long = 300L
        private const val PLUGIN_SEARCH_SUGGESTIONS_DEBOUNCE_MS: Long = 180L
        internal const val GENRE_COVER_FETCH_CONCURRENCY: Int = 2
    }
}
