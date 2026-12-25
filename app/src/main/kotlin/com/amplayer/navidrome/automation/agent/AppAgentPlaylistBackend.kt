package com.amplayer.navidrome.automation.agent

import android.content.Context
import com.amplayer.navidrome.core.automation.agent.AgentBackendFailureKind
import com.amplayer.navidrome.core.automation.agent.AgentCreatePlaylistOutcome
import com.amplayer.navidrome.core.automation.agent.AgentModifyTracksOutcome
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistBackend
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistSummary
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistTracksPage
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistsPage
import com.amplayer.navidrome.core.automation.agent.AgentPostWriteNavOutcome
import com.amplayer.navidrome.core.automation.agent.AgentPostWriteNavigationStatus
import com.amplayer.navidrome.core.automation.agent.AgentRateLimitState
import com.amplayer.navidrome.core.automation.agent.AgentResolvedTrack
import com.amplayer.navidrome.core.automation.agent.AgentSearchPage
import com.amplayer.navidrome.core.automation.agent.AgentSourceSummary
import com.amplayer.navidrome.core.automation.agent.AgentTaskBudget
import com.amplayer.navidrome.core.automation.agent.AgentToolErrorCodes
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.NoOpPluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginTrafficBudgetTracker
import com.amplayer.navidrome.core.source.PluginTrafficContext
import com.amplayer.navidrome.core.source.PluginTrafficPriority
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.playlists.PluginPlaylistMutationService
import com.amplayer.navidrome.ui.server.displayName
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Singleton
class AppAgentPlaylistBackend internal constructor(
    private val sourceRegistry: SourceRegistry?,
    private val pluginManager: PluginManager?,
    private val rateLimitInspector: PluginRateLimitInspector,
    private val mutationService: PluginPlaylistMutationService,
    private val serverRepository: ServerRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val lifecycleGuard: AutomationLifecycleGuard,
    private val hostBridge: UiAutomationHostBridge?,
    private val uiAutomationEngine: UiAutomationEngine,
    private val libraryRepository: LibraryRepository? = null,
    private val displayNameResolver: (ServerConfig) -> String = { it.name },
) : AgentPlaylistBackend {

    @Inject
    constructor(
        optionalSourceRegistry: Optional<SourceRegistry>,
        optionalPluginManager: Optional<PluginManager>,
        optionalRateLimitInspector: Optional<PluginRateLimitInspector>,
        mutationService: PluginPlaylistMutationService,
        serverRepository: ServerRepository,
        sessionCoordinator: ServerSessionCoordinator,
        lifecycleGuard: AutomationLifecycleGuard,
        optionalHostBridge: Optional<UiAutomationHostBridge>,
        uiAutomationEngine: UiAutomationEngine,
        libraryRepository: LibraryRepository,
        @ApplicationContext context: Context,
    ) : this(
        sourceRegistry = optionalSourceRegistry.orElse(null),
        pluginManager = optionalPluginManager.orElse(null),
        rateLimitInspector = optionalRateLimitInspector.orElse(NoOpPluginRateLimitInspector),
        mutationService = mutationService,
        serverRepository = serverRepository,
        sessionCoordinator = sessionCoordinator,
        lifecycleGuard = lifecycleGuard,
        hostBridge = optionalHostBridge.orElse(null),
        uiAutomationEngine = uiAutomationEngine,
        libraryRepository = libraryRepository,
        displayNameResolver = { server -> server.displayName(context.resources) },
    )

    private data class ScopedEntityKey(val serverId: ServerId, val accountRef: String, val entityId: String)

    private val playlistCache = ConcurrentHashMap<ScopedEntityKey, Playlist>()
    private val songCache = ConcurrentHashMap<ScopedEntityKey, Song>()

    override suspend fun listSources(): List<AgentSourceSummary> {
        val activeId = resolveActiveServerId()
        val localSources = runSuspendCatching { serverRepository.servers.first() }.getOrDefault(emptyList())
            .filter { it.isLocalFolder }
            .map { server ->
                val canUseLocal = libraryRepository != null
                AgentSourceSummary(
                    serverId = server.id.value,
                    name = displayNameResolver(server),
                    sourceKind = LOCAL_SOURCE_KIND,
                    pluginId = null,
                    accountRef = LOCAL_ACCOUNT_REF,
                    isLoggedIn = true,
                    isActive = activeId == server.id,
                    canSearch = canUseLocal,
                    canListPlaylists = canUseLocal,
                    canGetPlaylistTracks = canUseLocal,
                    canCreatePlaylist = canUseLocal,
                    canModifyPlaylistTracks = canUseLocal,
                )
            }
        val pluginSources = pluginManager?.installedPlugins?.value.orEmpty()
            .filter { it.isPrimarySource && it.enabled }
            .map { plugin ->
                val caps = sourceRegistry?.getSource(plugin.serverId)?.capabilities ?: plugin.capabilities
                AgentSourceSummary(
                    serverId = plugin.serverId.value,
                    name = plugin.name,
                    sourceKind = SOURCE_KIND_PLUGIN,
                    pluginId = plugin.pluginId,
                    accountRef = resolvePluginAccountRef(plugin),
                    isLoggedIn = plugin.authState.loggedIn,
                    isActive = activeId == plugin.serverId,
                    canSearch = caps.supportsSearch,
                    canListPlaylists = caps.supportsUserPlaylists,
                    canGetPlaylistTracks = caps.supportsUserPlaylists,
                    canCreatePlaylist = caps.supportsPlaylistCreate,
                    canModifyPlaylistTracks = caps.supportsPlaylistEditTracks,
                )
            }
        return localSources + pluginSources
    }

    override suspend fun currentAccountRef(serverId: String): String? {
        val parsed = parseServerId(serverId) ?: return null
        if (parsed.isLocalFolderId) {
            val persisted = runSuspendCatching {
                serverRepository.servers.first().any { it.id == parsed && it.isLocalFolder }
            }.getOrDefault(false)
            return if (persisted) LOCAL_ACCOUNT_REF else null
        }
        val plugin = pluginManager?.installedPlugins?.value
            ?.firstOrNull { it.serverId == parsed && it.isPrimarySource && it.enabled }
            ?: return null
        return resolvePluginAccountRef(plugin)
    }

    override suspend fun isRateLimited(serverId: String): AgentRateLimitState {
        val scopeKey = parseServerId(serverId)?.pluginScopeKeyOrNull ?: return AgentRateLimitState()
        val snap = rateLimitInspector.rateLimitSnapshot(scopeKey)
        return AgentRateLimitState(snap.isCoolingDown, snap.remainingCooldownMs, snap.unknownRecovery, snap.reason)
    }

    override suspend fun searchCatalog(
        serverId: String,
        accountRef: String,
        query: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentSearchPage {
        val srvId = parseServerId(serverId)
            ?: return AgentSearchPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.FAILED, message = "Invalid serverId")
        if (srvId.isLocalFolderId) {
            return AppAgentLocalPlaylistSupport.searchCatalog(libraryRepository, srvId, accountRef, query, page, limit) { song ->
                songCache[ScopedEntityKey(srvId, accountRef, song.id)] = song
            }
        }
        val registry = sourceRegistry
            ?: return AgentSearchPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED, message = "Plugin runtime unavailable")
        if (budget.isExhausted()) {
            return AgentSearchPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.BUDGET_EXCEEDED, errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED, message = "HTTP request budget exhausted")
        }
        return runSuspendCatching {
            withAgentTraffic(srvId, accountRef, "search_catalog", budget) {
                registry.search(srvId, query, PluginSearchType.SONG, page).getOrThrow()
            }
        }.fold(
            onSuccess = { search ->
                val bounded = search.songs.take(limit)
                bounded.forEach { songCache[ScopedEntityKey(srvId, accountRef, it.id)] = it }
                AgentSearchPage(bounded.map { it.toAgentResolvedTrack(serverId, accountRef) }, search.page, limit, !search.isEnd)
            },
            onFailure = { err ->
                val f = mapAgentPluginFailure(err, srvId, budget, rateLimitInspector, isWrite = false)
                AgentSearchPage(page = page, limit = limit, failureKind = f.kind, retryAfterMs = f.retryAfterMs, unknownRecovery = f.unknownRecovery, errorCode = f.errorCode, message = f.message)
            },
        )
    }

    override suspend fun listUserPlaylists(
        serverId: String,
        accountRef: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentPlaylistsPage {
        val srvId = parseServerId(serverId)
            ?: return AgentPlaylistsPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.FAILED, message = "Invalid serverId")
        if (srvId.isLocalFolderId) {
            return AppAgentLocalPlaylistSupport.listUserPlaylists(libraryRepository, srvId, accountRef, page, limit) { pl ->
                playlistCache[ScopedEntityKey(srvId, accountRef, pl.id)] = pl
            }
        }
        val registry = sourceRegistry
            ?: return AgentPlaylistsPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED, message = "Plugin runtime unavailable")
        if (budget.isExhausted()) {
            return AgentPlaylistsPage(page = page, limit = limit, failureKind = AgentBackendFailureKind.BUDGET_EXCEEDED, errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED, message = "HTTP request budget exhausted")
        }
        return runSuspendCatching {
            withAgentTraffic(srvId, accountRef, "list_user_playlists", budget) {
                registry.getUserPlaylists(srvId, page).getOrThrow()
            }
        }.fold(
            onSuccess = { playlistsPage ->
                val canEdit = registry.capabilitiesFor(srvId)?.supportsPlaylistEditTracks == true
                val combined = buildList {
                    playlistsPage.created.forEach { add(it to (canEdit && !it.isReadOnly)) }
                    playlistsPage.likedPlaylist?.let { add(it to false) }
                    playlistsPage.subscribed.forEach { add(it to false) }
                }.distinctBy { it.first.id }.take(limit)
                combined.forEach { (pl, _) -> playlistCache[ScopedEntityKey(srvId, accountRef, pl.id)] = pl }
                AgentPlaylistsPage(
                    playlists = combined.map { (pl, editable) ->
                        AgentPlaylistSummary(pl.id, serverId, accountRef, pl.name, pl.songCount, editable, pl.comment)
                    },
                    page = playlistsPage.page,
                    limit = limit,
                    hasMore = !playlistsPage.isEnd,
                )
            },
            onFailure = { err ->
                val f = mapAgentPluginFailure(err, srvId, budget, rateLimitInspector, isWrite = false)
                AgentPlaylistsPage(page = page, limit = limit, failureKind = f.kind, retryAfterMs = f.retryAfterMs, unknownRecovery = f.unknownRecovery, errorCode = f.errorCode, message = f.message)
            },
        )
    }

    override suspend fun getPlaylistTracks(
        serverId: String,
        accountRef: String,
        playlistId: String,
        page: Int,
        limit: Int,
        budget: AgentTaskBudget,
    ): AgentPlaylistTracksPage {
        val srvId = parseServerId(serverId)
            ?: return AgentPlaylistTracksPage(playlistId, page = page, limit = limit, failureKind = AgentBackendFailureKind.FAILED, message = "Invalid serverId")
        if (srvId.isLocalFolderId) {
            return AppAgentLocalPlaylistSupport.getPlaylistTracks(
                libraryRepository, srvId, accountRef, playlistId, page, limit,
                onCachePlaylist = { playlistCache[ScopedEntityKey(srvId, accountRef, it.id)] = it },
                onCacheSong = { songCache[ScopedEntityKey(srvId, accountRef, it.id)] = it },
            )
        }
        val registry = sourceRegistry
            ?: return AgentPlaylistTracksPage(playlistId, page = page, limit = limit, failureKind = AgentBackendFailureKind.CAPABILITY_UNSUPPORTED, message = "Plugin runtime unavailable")
        if (budget.isExhausted()) {
            return AgentPlaylistTracksPage(playlistId, page = page, limit = limit, failureKind = AgentBackendFailureKind.BUDGET_EXCEEDED, errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED, message = "HTTP request budget exhausted")
        }
        val targetPlaylist = playlistCache[ScopedEntityKey(srvId, accountRef, playlistId)]
            ?: Playlist(id = playlistId, serverId = srvId, name = playlistId)
        return runSuspendCatching {
            withAgentTraffic(srvId, accountRef, "get_playlist_tracks", budget) {
                if (page <= 1) {
                    val detail = registry.getPlaylistDetail(srvId, targetPlaylist, page = 1).getOrThrow()
                    playlistCache[ScopedEntityKey(srvId, accountRef, detail.playlist.id)] = detail.playlist
                    Triple(detail.playlist.name, detail.songs, !detail.songsIsEnd)
                } else {
                    val songsPage = registry.getPlaylistSongs(srvId, targetPlaylist, page = page).getOrThrow()
                    Triple(targetPlaylist.name, songsPage.items, !songsPage.isEnd)
                }
            }
        }.fold(
            onSuccess = { (playlistName, songs, hasMore) ->
                val bounded = songs.take(limit)
                bounded.forEach { songCache[ScopedEntityKey(srvId, accountRef, it.id)] = it }
                AgentPlaylistTracksPage(playlistId, playlistName, bounded.map { it.toAgentResolvedTrack(serverId, accountRef) }, page, limit, hasMore)
            },
            onFailure = { err ->
                val f = mapAgentPluginFailure(err, srvId, budget, rateLimitInspector, isWrite = false)
                AgentPlaylistTracksPage(playlistId, page = page, limit = limit, failureKind = f.kind, retryAfterMs = f.retryAfterMs, unknownRecovery = f.unknownRecovery, errorCode = f.errorCode, message = f.message)
            },
        )
    }

    override suspend fun createPlaylist(
        serverId: String,
        accountRef: String,
        name: String,
        initialTracks: List<AgentResolvedTrack>,
        budget: AgentTaskBudget,
    ): AgentCreatePlaylistOutcome {
        val srvId = parseServerId(serverId)
            ?: return AgentCreatePlaylistOutcome(AgentPlaylistMutationStatus.FAILED, name = name, message = "Invalid serverId")
        if (srvId.isLocalFolderId) {
            return AppAgentLocalPlaylistSupport.createPlaylist(libraryRepository, srvId, name, initialTracks) { pl ->
                playlistCache[ScopedEntityKey(srvId, accountRef, pl.id)] = pl
            }
        }
        if (budget.isExhausted()) {
            return AgentCreatePlaylistOutcome(AgentPlaylistMutationStatus.FAILED, name = name, failedSongIds = initialTracks.map { it.songId }, errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED, message = "HTTP request budget exhausted")
        }
        val outcome = withAgentTraffic(srvId, accountRef, "create_playlist", budget) {
            mutationService.createPlaylistWithSongs(srvId, name, initialTracks.map { it.toDomainSong(srvId) })
        }
        outcome.createdPlaylist?.let { playlistCache[ScopedEntityKey(srvId, accountRef, it.id)] = it }
        val failure = outcome.failure
        if (failure == null && outcome.createdPlaylist != null) {
            return AgentCreatePlaylistOutcome(AgentPlaylistMutationStatus.CREATED, outcome.createdPlaylist.id, outcome.createdPlaylist.name, outcome.addedSongIds, outcome.skippedSongIds)
        }
        val f = mapAgentPluginFailure(failure ?: IllegalStateException("Create playlist failed"), srvId, budget, rateLimitInspector, isWrite = true)
        val status = if (outcome.createdPlaylist != null) AgentPlaylistMutationStatus.PARTIAL else f.kind.toAgentMutationStatus()
        return AgentCreatePlaylistOutcome(status, outcome.createdPlaylistId, outcome.createdPlaylist?.name ?: name, outcome.addedSongIds, outcome.skippedSongIds, outcome.failedSongIds, outcome.unverifiedSongIds, f.retryAfterMs, f.unknownRecovery, f.errorCode, f.message)
    }

    override suspend fun modifyPlaylistTracks(
        serverId: String,
        accountRef: String,
        playlistId: String,
        addTracks: List<AgentResolvedTrack>,
        removeSongIds: List<String>,
        budget: AgentTaskBudget,
    ): AgentModifyTracksOutcome {
        val srvId = parseServerId(serverId)
            ?: return AgentModifyTracksOutcome(AgentPlaylistMutationStatus.FAILED, playlistId, message = "Invalid serverId")
        if (srvId.isLocalFolderId) {
            return AppAgentLocalPlaylistSupport.modifyPlaylistTracks(libraryRepository, srvId, playlistId, addTracks, removeSongIds)
        }
        if (budget.isExhausted()) {
            return AgentModifyTracksOutcome(AgentPlaylistMutationStatus.FAILED, playlistId, failedSongIds = addTracks.map { it.songId } + removeSongIds, errorCode = AgentToolErrorCodes.BUDGET_EXCEEDED, message = "HTTP request budget exhausted")
        }
        val targetPlaylist = playlistCache[ScopedEntityKey(srvId, accountRef, playlistId)]
            ?: Playlist(id = playlistId, serverId = srvId, name = playlistId)
        val addSongs = addTracks.map { it.toDomainSong(srvId) }
        val removeSongs = removeSongIds.mapNotNull { rawId ->
            val trimmed = rawId.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            songCache[ScopedEntityKey(srvId, accountRef, trimmed)]
                ?: Song(id = trimmed, serverId = srvId, title = trimmed, displayArtist = "")
        }

        return withAgentTraffic(srvId, accountRef, "modify_playlist_tracks", budget) {
            var addedSongIds: List<String> = emptyList()
            var skippedSongIds: List<String> = emptyList()
            var removedSongIds: List<String> = emptyList()
            val failedSongIds = ArrayList<String>()
            val unverifiedSongIds = ArrayList<String>()
            var failure: Throwable? = null

            if (addSongs.isNotEmpty()) {
                val addOutcome = mutationService.addSongsToPlaylist(srvId, targetPlaylist, addSongs, failOnLookupError = true)
                addedSongIds = addOutcome.addedSongIds
                skippedSongIds = addOutcome.skippedSongIds
                failedSongIds.addAll(addOutcome.failedSongIds)
                unverifiedSongIds.addAll(addOutcome.unverifiedSongIds)
                failure = addOutcome.failure
            }
            if (failure == null && removeSongs.isNotEmpty()) {
                val removeOutcome = mutationService.removeSongsFromPlaylist(srvId, targetPlaylist, removeSongs)
                removedSongIds = removeOutcome.removedSongIds
                failedSongIds.addAll(removeOutcome.failedSongIds)
                unverifiedSongIds.addAll(removeOutcome.unverifiedSongIds)
                failure = removeOutcome.failure
            } else if (failure != null && removeSongs.isNotEmpty()) {
                failedSongIds.addAll(removeSongs.map { it.id })
            }

            if (failure == null) {
                AgentModifyTracksOutcome(AgentPlaylistMutationStatus.COMPLETED, playlistId, targetPlaylist.name, addedSongIds, skippedSongIds, removedSongIds)
            } else {
                val f = mapAgentPluginFailure(failure, srvId, budget, rateLimitInspector, isWrite = true)
                val status = if (addedSongIds.isNotEmpty() || removedSongIds.isNotEmpty()) AgentPlaylistMutationStatus.PARTIAL else f.kind.toAgentMutationStatus()
                AgentModifyTracksOutcome(status, playlistId, targetPlaylist.name, addedSongIds, skippedSongIds, removedSongIds, failedSongIds, unverifiedSongIds, f.retryAfterMs, f.unknownRecovery, f.errorCode, f.message)
            }
        }
    }

    override suspend fun navigateToPlaylistAfterWrite(
        serverId: String,
        playlistId: String,
        allowServerSwitch: Boolean,
    ): AgentPostWriteNavOutcome {
        val lifecycle = lifecycleGuard.state.value
        if (lifecycle.isKeyguardLocked || !lifecycle.isInteractive) {
            return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.SKIPPED_LOCKED, "Device is locked or screen is off")
        }
        if (!lifecycle.isForeground) {
            return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.SKIPPED_BACKGROUND, "App is not in foreground")
        }
        if (hostBridge?.currentSnapshot()?.blockingDialogTag != null) {
            return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.SKIPPED_BLOCKING_DIALOG, "A blocking dialog is currently open")
        }
        val targetServerId = parseServerId(serverId)
            ?: return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.FAILED, "Invalid serverId")
        val activeServerId = resolveActiveServerId()
        if (activeServerId != targetServerId) {
            if (!allowServerSwitch) {
                return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.SKIPPED_SERVER_SWITCH_DISALLOWED, "Target source '$serverId' is not active and allowServerSwitch is false")
            }
            if (!switchActiveServer(targetServerId)) {
                return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.FAILED, "Failed to switch active source to '$serverId'")
            }
        }
        val navResult = runSuspendCatching {
            uiAutomationEngine.goto(PLAYLIST_DETAIL_TARGET_ID, mapOf(PARAM_PLAYLIST_ID to playlistId))
        }.getOrElse { err ->
            return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.FAILED, err.message ?: "Post-write navigation failed")
        }
        return if (navResult.ok) {
            AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.NAVIGATED)
        } else {
            AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.FAILED, navResult.message ?: navResult.errorCode)
        }
    }

    private suspend fun <T> withAgentTraffic(
        serverId: ServerId,
        accountRef: String,
        endpointTag: String,
        budget: AgentTaskBudget,
        block: suspend () -> T,
    ): T {
        val remainingWait = (budget.maxTotalWaitMs - budget.totalWaitMsUsed).coerceAtLeast(0L)
        val tracker = PluginTrafficBudgetTracker(budget.remainingHttpRequests(), remainingWait)
        val trafficContext = PluginTrafficContext(
            priority = PluginTrafficPriority.LOW,
            accountScopeKey = "${serverId.value}:$accountRef",
            endpointTag = endpointTag,
            isAgentRequest = true,
            budget = tracker,
            maxTotalWaitMs = remainingWait,
        )
        try {
            return withContext(trafficContext) { block() }
        } finally {
            val usedHttp = tracker.httpRequestsUsed().coerceAtMost(budget.remainingHttpRequests())
            if (usedHttp > 0) budget.tryConsumeHttpRequest(usedHttp)
            val usedWait = tracker.totalWaitMsUsed().coerceAtMost((budget.maxTotalWaitMs - budget.totalWaitMsUsed).coerceAtLeast(0L))
            if (usedWait > 0L) budget.tryConsumeWaitMs(usedWait)
        }
    }

    private suspend fun resolveActiveServerId(): ServerId? =
        sessionCoordinator.currentServerId()
            ?: runSuspendCatching { serverRepository.activeServer.first()?.id }.getOrNull()

    private suspend fun switchActiveServer(targetServerId: ServerId): Boolean {
        val persisted = runSuspendCatching {
            serverRepository.servers.first().any { it.id == targetServerId }
        }.getOrDefault(false)
        if (!persisted) return false
        sessionCoordinator.prepareSwitch(targetServerId)
        if (runSuspendCatching { serverRepository.setActiveServer(targetServerId) }.isFailure) return false
        repeat(SERVER_SWITCH_POLL_ATTEMPTS) {
            val currentActive = hostBridge?.currentSnapshot()?.activeSourceId ?: sessionCoordinator.currentServerId()?.value
            if (currentActive == targetServerId.value) return true
            delay(SERVER_SWITCH_POLL_INTERVAL_MS)
        }
        return (hostBridge?.currentSnapshot()?.activeSourceId ?: sessionCoordinator.currentServerId()?.value) == targetServerId.value
    }

    private fun parseServerId(raw: String): ServerId? = raw.trim().takeIf { it.isNotEmpty() }?.let(::ServerId)

    private companion object {
        const val SOURCE_KIND_PLUGIN: String = "plugin"
        const val PLAYLIST_DETAIL_TARGET_ID: String = "library.playlist.detail"
        const val PARAM_PLAYLIST_ID: String = "playlistId"
        const val SERVER_SWITCH_POLL_ATTEMPTS: Int = 40
        const val SERVER_SWITCH_POLL_INTERVAL_MS: Long = 50L
    }
}
