package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.SearchResults
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import com.amplayer.navidrome.ui.server.ServerEndpointDraftLogic
import com.amplayer.navidrome.ui.server.ServerHealthTone
import com.amplayer.navidrome.ui.server.ServerRemovalImpact
import com.amplayer.navidrome.ui.server.formatQuickSwitcherRemoteSubtitle
import com.amplayer.navidrome.ui.server.formatRemoteOverviewSubtitle
import com.amplayer.navidrome.ui.server.resolveServerHealthTone
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests covering Stage 2 multi-server & multi-route session invariants:
 * - Adding a secondary server with "Save only" (`activateImmediately = false`) does not switch
 *   active server, does not clear playback queue, and does not advance session epoch.
 * - Same-server route selection, probing, renaming, and endpoint reordering preserve the active
 *   playback queue, session epoch, and Listen Now sections.
 * - Credential/identity changes advance the session epoch without destroying same-server queue.
 * - Single-endpoint TOFU pin confirmation updates only the targeted route and re-probes it.
 * - Server removal impact summary accurately counts offline downloads, device playlists, and
 *   pending sync mutations before confirmation.
 */
class ServerMultiRouteSessionTest {

    private val epLan = ServerEndpoint(
        id = "ep-lan",
        label = "家庭局域网",
        url = "http://192.168.1.10:4533",
        enabled = true,
        allowInsecureHttp = true,
        networkScope = EndpointNetworkScope.WIFI_OR_LAN,
    )
    private val epPublic = ServerEndpoint(
        id = "ep-public",
        label = "公网反代",
        url = "https://music.example.com",
        enabled = true,
        allowInsecureHttp = false,
        networkScope = EndpointNetworkScope.ANY,
    )
    private val srvPrimary = ServerConfig(
        id = ServerId("srv-1"),
        name = "Home NAS",
        primaryUrl = epLan.url,
        fallbackUrl = epPublic.url,
        fallbackUrls = listOf(epPublic.url),
        username = "alice",
        isActive = true,
        allowInsecureHttp = true,
        endpoints = listOf(epLan, epPublic),
        routeMode = EndpointRouteMode.AUTO,
    )

    @Test
    fun `adding second server with save only keeps active server playback queue and session epoch intact`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = MultiRouteFakeServerRepository(initial = listOf(srvPrimary))
            val playingSong = Song(id = "s1", serverId = srvPrimary.id, title = "Now Playing", displayArtist = "Artist")
            val stopQueueCalls = AtomicInteger(0)
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = repo::disconnectAllConnections,
                stopLocalWatching = {},
                currentPlaybackServerId = { playingSong.serverId },
                stopAndClearPlaybackQueue = { stopQueueCalls.incrementAndGet() },
            )
            val initialEpoch = coordinator.activateServerSession(srvPrimary.id, isLocalFolder = false) {}

            val vm = ServerSessionViewModel(
                serverRepository = repo,
                libraryRepository = MinimalLibraryRepository(),
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = coordinator,
                scopeOverride = scope,
            )
            withTimeout(2_000) { vm.activeServerId.first { it == srvPrimary.id } }

            val secondDraft = ServerDraft(
                name = "Office Navidrome",
                primaryUrl = "https://office.example.com",
                username = "bob",
                secret = "secret-2",
                endpoints = listOf(
                    ServerEndpoint(id = "ep-1", label = "Office", url = "https://office.example.com"),
                ),
            )
            var savedCallbackFired = false
            vm.submitServerDraft(
                draft = secondDraft,
                activateImmediately = false,
                onSaved = { savedCallbackFired = true },
            )
            withTimeout(2_000) {
                while (!savedCallbackFired) delay(10L)
            }

            assertEquals(2, vm.servers.value.size)
            assertEquals("Active server must remain unchanged on Save Only", srvPrimary.id, vm.activeServerId.value)
            assertEquals("Session epoch must NOT advance on Save Only", initialEpoch, coordinator.currentEpoch())
            assertEquals("Playback queue must NOT be cleared on Save Only", 0, stopQueueCalls.get())
            assertEquals("Connections must NOT be severed on Save Only", 0, repo.disconnectCalls.get())
            assertEquals(listOf(false), repo.activateFlagsRecorded)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `same server route switch probing rename and endpoint reorder keep queue and session epoch intact`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = MultiRouteFakeServerRepository(initial = listOf(srvPrimary))
            val playingSong = Song(id = "s1", serverId = srvPrimary.id, title = "Keep Playing", displayArtist = "Artist")
            val playback = StubPlaybackController(
                PlaybackUiState(
                    currentSong = playingSong,
                    isPlaying = true,
                    queueSnapshot = PlaybackQueueSnapshot(
                        items = persistentListOf(PlaybackQueueItem("q1", playingSong, QueueSection.CURRENT, 0)),
                        currentIndex = 0,
                    ),
                ),
            )
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = repo::disconnectAllConnections,
                stopLocalWatching = {},
                currentPlaybackServerId = { playback.playbackState.value.currentSong?.serverId },
                stopAndClearPlaybackQueue = playback::stopAndClearQueue,
            )
            val browseVm = LibraryBrowseViewModel(
                serverRepository = repo,
                libraryRepository = MinimalLibraryRepository(),
                playbackPersistenceRepository = NoOpPlaybackPersistenceRepository(),
                playbackController = playback,
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = coordinator,
                scopeOverride = scope,
            )
            val sessionVm = ServerSessionViewModel(
                serverRepository = repo,
                libraryRepository = MinimalLibraryRepository(),
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = coordinator,
                scopeOverride = scope,
            )

            withTimeout(3_000) {
                browseVm.listenNowSections.first { it.newestAlbums.isNotEmpty() }
            }
            val settledEpoch = coordinator.currentEpoch()

            // 1. Switch route mode & preferred endpoint on the SAME active server
            sessionVm.updateServerRouteSelection(
                serverId = srvPrimary.id,
                routeMode = EndpointRouteMode.LOCK_PINNED,
                preferredEndpointId = epPublic.id,
            )
            withTimeout(2_000) {
                sessionVm.activeServer.first {
                    it?.routeMode == EndpointRouteMode.LOCK_PINNED && it.preferredEndpointId == epPublic.id
                }
            }

            // 2. Probe all endpoints on the SAME active server
            sessionVm.probeServerEndpoints(srvPrimary.id, null)
            withTimeout(2_000) {
                sessionVm.routeRuntimeStates.first { states ->
                    states[srvPrimary.id]?.endpointHealth?.get(epPublic.id)?.status == EndpointProbeStatus.REACHABLE
                }
            }

            // 3. Rename & reorder endpoints (changes primaryUrl compat view on remote server!)
            val reorderedEndpoints = listOf(epPublic, epLan)
            val renameAndReorderDraft = ServerDraft(
                id = srvPrimary.id,
                name = "Studio NAS Renamed",
                primaryUrl = epPublic.url,
                fallbackUrl = epLan.url,
                fallbackUrls = listOf(epLan.url),
                username = srvPrimary.username,
                secret = "",
                authMode = srvPrimary.authMode,
                allowInsecureHttp = true,
                endpoints = reorderedEndpoints,
                routeMode = EndpointRouteMode.PREFER_PINNED,
                preferredEndpointId = epPublic.id,
            )
            var editOutcome: ServerSaveOutcome? = null
            sessionVm.submitServerDraft(renameAndReorderDraft) { editOutcome = it }
            withTimeout(2_000) {
                while (editOutcome == null) delay(10L)
            }
            delay(50L)

            assertEquals(ServerSaveOutcome(needsLibraryRefresh = false, shouldCloseModal = false), editOutcome)

            assertEquals("Studio NAS Renamed", sessionVm.activeServer.value?.name)
            assertEquals("Same-server route/rename/reorder MUST NOT advance session epoch", settledEpoch, coordinator.currentEpoch())
            assertEquals("Same-server route/rename/reorder MUST NOT clear playback queue", 0, playback.stopAndClearCalls.get())
            assertEquals("Same-server route/rename/reorder MUST NOT sever connections", 0, repo.disconnectCalls.get())
            assertTrue("Listen Now sections must remain populated without wiping", browseVm.listenNowSections.value.newestAlbums.isNotEmpty())
            assertEquals(1, repo.saveWithoutProbeCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `credential edit advances session epoch while preserving same server queue`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = MultiRouteFakeServerRepository(initial = listOf(srvPrimary))
            val stopCalls = AtomicInteger(0)
            val coordinator = ServerSessionCoordinator(
                disconnectAllConnections = repo::disconnectAllConnections,
                stopLocalWatching = {},
                currentPlaybackServerId = { srvPrimary.id },
                stopAndClearPlaybackQueue = { stopCalls.incrementAndGet() },
            )
            val initialEpoch = coordinator.activateServerSession(srvPrimary.id, isLocalFolder = false) {}

            val vm = ServerSessionViewModel(
                serverRepository = repo,
                libraryRepository = MinimalLibraryRepository(),
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = coordinator,
                scopeOverride = scope,
            )
            withTimeout(2_000) { vm.servers.first { it.isNotEmpty() } }

            val credChangeDraft = ServerDraft(
                id = srvPrimary.id,
                name = srvPrimary.name,
                primaryUrl = epLan.url,
                fallbackUrls = listOf(epPublic.url),
                username = srvPrimary.username,
                secret = "rotated-password",
                endpoints = listOf(epLan, epPublic),
            )
            var outcome: ServerSaveOutcome? = null
            vm.submitServerDraft(credChangeDraft) { outcome = it }
            withTimeout(2_000) { while (outcome == null) delay(10L) }

            assertEquals(ServerSaveOutcome(needsLibraryRefresh = true, shouldCloseModal = false), outcome)

            assertTrue("Credential change must advance session epoch", coordinator.currentEpoch() > initialEpoch)
            assertEquals(1, repo.disconnectCalls.get())
            assertEquals("Credential edit on same server preserves queue", 0, stopCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `single endpoint TOFU confirmation pins only target endpoint and re-probes it`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = MultiRouteFakeServerRepository(initial = listOf(srvPrimary))
            val vm = ServerSessionViewModel(
                serverRepository = repo,
                libraryRepository = MinimalLibraryRepository(),
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = ServerSessionCoordinator({}, {}, { srvPrimary.id }, {}),
                scopeOverride = scope,
            )
            withTimeout(2_000) { vm.servers.first { it.isNotEmpty() } }

            val fingerprint = List(32) { "AB" }.joinToString(":")
            val untrustedSnap = EndpointHealthSnapshot(
                endpointId = epPublic.id,
                status = EndpointProbeStatus.CERT_UNTRUSTED,
                untrustedCertFingerprint = fingerprint,
                untrustedCertSubject = "CN=music.example.com",
                untrustedCertIssuer = "CN=Home Self CA",
            )
            vm.promptEndpointTofuConfirmation(
                draft = ServerDraft(
                    id = srvPrimary.id,
                    name = srvPrimary.name,
                    primaryUrl = epLan.url,
                    username = srvPrimary.username,
                    secret = "",
                    endpoints = listOf(epLan, epPublic),
                ),
                endpointId = epPublic.id,
                endpointLabel = epPublic.effectiveLabel,
                snapshot = untrustedSnap,
                savedServerId = srvPrimary.id,
            )

            assertNotNull(vm.formState.value.pendingTofuCert)
            vm.confirmPendingTofuCert {}

            val health = withTimeout(2_000) {
                repo.routeRuntimeStates.first { it[srvPrimary.id]?.endpointHealth?.isNotEmpty() == true }
                    .getValue(srvPrimary.id).endpointHealth
            }
            assertEquals(listOf(Triple(srvPrimary.id, epPublic.id, fingerprint)), repo.pinnedUpdates)
            assertEquals(setOf(epPublic.id), health.keys)
            assertEquals(EndpointProbeStatus.REACHABLE, health.getValue(epPublic.id).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `server removal impact summarizes offline downloads device playlists and pending sync mutations`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = MultiRouteFakeServerRepository(initial = listOf(srvPrimary))
            val downloadStore = FakeOfflineDownloadStore(
                recordsByServer = mapOf(
                    srvPrimary.id to persistentListOf(
                        OfflineDownloadRecord(srvPrimary.id, "s1", "/a.flac", status = DownloadStatus.COMPLETED),
                        OfflineDownloadRecord(srvPrimary.id, "s2", "/b.flac", status = DownloadStatus.DOWNLOADING),
                        OfflineDownloadRecord(srvPrimary.id, "s3", "/c.flac", status = DownloadStatus.QUEUED),
                        OfflineDownloadRecord(srvPrimary.id, "s4", "/d.flac", status = DownloadStatus.DELETING),
                    ),
                ),
            )
            val libraryRepo = MinimalLibraryRepository(
                playlistsByServer = mapOf(
                    srvPrimary.id to persistentListOf(
                        Playlist(id = "device-playlist:1", serverId = srvPrimary.id, name = "Road Trip"),
                        Playlist(id = "device-playlist:2", serverId = srvPrimary.id, name = "Late Night"),
                        Playlist(id = "remote-pl-1", serverId = srvPrimary.id, name = "Server Playlist"),
                    ),
                ),
            )
            val syncRepo = FakeSyncMutationRepository(
                scrobbles = persistentListOf(
                    PendingScrobbleRecord(1L, srvPrimary.id, "s1", 1000L),
                    PendingScrobbleRecord(2L, srvPrimary.id, "s2", 2000L),
                ),
                stars = persistentListOf(
                    PendingStarMutation(1L, srvPrimary.id, StarTargetType.SONG, "s1", true, 1000L),
                    PendingStarMutation(2L, srvPrimary.id, StarTargetType.ALBUM, "a1", true, 2000L),
                    PendingStarMutation(3L, srvPrimary.id, StarTargetType.ARTIST, "ar1", false, 3000L),
                ),
            )

            val vm = ServerSessionViewModel(
                serverRepository = repo,
                libraryRepository = libraryRepo,
                localFolderLibraryManager = NoOpLocalBridge(),
                sessionCoordinator = ServerSessionCoordinator({}, {}, { null }, {}),
                scopeOverride = scope,
                offlineDownloadStore = downloadStore,
                syncMutationRepository = syncRepo,
            )
            withTimeout(2_000) { vm.servers.first { it.isNotEmpty() } }

            val impact = vm.computeServerRemovalImpact(srvPrimary.id)
            assertEquals(
                ServerRemovalImpact(
                    offlineDownloadCount = 3,
                    devicePlaylistCount = 2,
                    pendingSyncCount = 5,
                ),
                impact,
            )

            vm.requestServerRemoval(srvPrimary.id)
            val enriched = withTimeout(2_000) {
                vm.pendingRemoval.first { it != null && it.impact.hasAffectedLocalData }!!
            }
            assertEquals(impact, enriched.impact)

            // Confirming deletes the server cleanly
            vm.confirmPendingRemoval(enriched)
            withTimeout(2_000) { vm.servers.first { it.isEmpty() } }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `endpoint editor logic enforces minimum one enabled endpoint and formats readable summaries`() {
        val list = listOf(
            ServerEndpointDraft(id = "ep-1", label = "局域网", url = "http://192.168.1.2:4533", enabled = true, allowInsecureHttp = true),
            ServerEndpointDraft(id = "ep-2", label = "公网", url = "https://music.example.com", enabled = false),
        )
        assertFalse("Cannot disable the last remaining enabled route", ServerEndpointDraftLogic.canDisable(list, 0))
        assertFalse("Cannot delete the last remaining enabled route", ServerEndpointDraftLogic.canDelete(list, 0))
        assertTrue("Can delete a disabled route", ServerEndpointDraftLogic.canDelete(list, 1))

        val moved = ServerEndpointDraftLogic.move(list, 0, 1)
        assertEquals(listOf("ep-2", "ep-1"), moved.map { it.id })

        val runtime = ServerRouteRuntimeState(
            serverId = srvPrimary.id,
            mode = EndpointRouteMode.AUTO,
            activeEndpointId = epLan.id,
            endpointHealth = mapOf(
                epLan.id to EndpointHealthSnapshot(
                    endpointId = epLan.id,
                    status = EndpointProbeStatus.REACHABLE,
                    latencyMs = 11L,
                ),
            ),
        )
        assertEquals(ServerHealthTone.HEALTHY, resolveServerHealthTone(srvPrimary, runtime))
        assertEquals(
            "alice · 家庭局域网 (11ms) · 共 2 条线路 · 自动优选",
            formatRemoteOverviewSubtitle(srvPrimary, runtime, "自动优选", "共 2 条线路"),
        )
        assertEquals(
            "家庭局域网 · 11ms",
            formatQuickSwitcherRemoteSubtitle(srvPrimary, runtime, "自动优选", "共 2 条线路"),
        )
    }

    // ---- Lightweight Fakes ----

    private class MultiRouteFakeServerRepository(
        initial: List<ServerConfig>,
    ) : ServerRepository {
        private val serversFlow = MutableStateFlow(initial.toImmutableList())
        private val activeFlow = MutableStateFlow(initial.firstOrNull { it.isActive })
        private val runtimeFlow = MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap())

        val disconnectCalls = AtomicInteger(0)
        val saveWithoutProbeCalls = AtomicInteger(0)
        val activateFlagsRecorded = mutableListOf<Boolean>()
        val pinnedUpdates = mutableListOf<Triple<ServerId, String, String?>>()

        override val servers: Flow<ImmutableList<ServerConfig>> = serversFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow
        override val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>> = runtimeFlow.asStateFlow()

        override suspend fun testAndSaveServer(
            draft: ServerDraft,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            activateFlagsRecorded += activateImmediately
            return persistDraft(draft, activateImmediately)
        }

        override suspend fun saveServer(
            draft: ServerDraft,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            saveWithoutProbeCalls.incrementAndGet()
            return persistDraft(draft, activateImmediately)
        }

        private fun persistDraft(draft: ServerDraft, activateImmediately: Boolean): Result<ServerConfig> {
            val id = draft.id ?: ServerId("srv-new-${serversFlow.value.size + 1}")
            val existing = serversFlow.value.firstOrNull { it.id == id }
            val becomesActive = if (existing != null) existing.isActive else (activateImmediately || serversFlow.value.isEmpty())
            val saved = ServerConfig(
                id = id,
                name = draft.name,
                primaryUrl = draft.primaryUrl,
                fallbackUrl = draft.fallbackUrls.firstOrNull(),
                fallbackUrls = draft.fallbackUrls,
                username = draft.username,
                authMode = draft.authMode,
                isActive = becomesActive,
                allowInsecureHttp = draft.allowInsecureHttp,
                pinnedCertSha256 = draft.pinnedCertSha256,
                endpoints = draft.endpoints,
                routeMode = draft.routeMode,
                preferredEndpointId = draft.preferredEndpointId,
            )
            serversFlow.update { current ->
                val without = current.filterNot { it.id == id }.map {
                    if (becomesActive && existing == null) it.copy(isActive = false) else it
                }
                (without + saved).toImmutableList()
            }
            activeFlow.value = serversFlow.value.firstOrNull { it.isActive }
            return Result.success(saved)
        }

        override suspend fun updateServerRouteSelection(
            serverId: ServerId,
            routeMode: EndpointRouteMode,
            preferredEndpointId: String?,
        ): Result<ServerConfig> {
            val target = serversFlow.value.firstOrNull { it.id == serverId }
                ?: return Result.failure(IllegalArgumentException("missing"))
            val updated = target.copy(routeMode = routeMode, preferredEndpointId = preferredEndpointId)
            serversFlow.update { list -> list.map { if (it.id == serverId) updated else it }.toImmutableList() }
            if (activeFlow.value?.id == serverId) activeFlow.value = updated
            runtimeFlow.update { map ->
                val prev = map[serverId] ?: ServerRouteRuntimeState(serverId)
                map + (serverId to prev.copy(mode = routeMode, selectedEndpointId = preferredEndpointId))
            }
            return Result.success(updated)
        }

        override suspend fun probeServerEndpoints(
            serverId: ServerId,
            targetEndpointId: String?,
        ): Map<String, EndpointHealthSnapshot> {
            val server = serversFlow.value.firstOrNull { it.id == serverId } ?: return emptyMap()
            val targets = server.resolvedEndpoints().filter { targetEndpointId == null || it.id == targetEndpointId }
            val results = targets.associate { ep ->
                ep.id to EndpointHealthSnapshot(
                    endpointId = ep.id,
                    status = EndpointProbeStatus.REACHABLE,
                    latencyMs = 15L,
                    checkedAtEpochMs = System.currentTimeMillis(),
                )
            }
            runtimeFlow.update { map ->
                val prev = map[serverId] ?: ServerRouteRuntimeState(serverId)
                map + (serverId to prev.copy(endpointHealth = prev.endpointHealth + results))
            }
            return results
        }

        override suspend fun updateEndpointPin(
            serverId: ServerId,
            endpointId: String,
            pinnedCertSha256: String?,
        ): Result<ServerConfig> {
            pinnedUpdates += Triple(serverId, endpointId, pinnedCertSha256)
            val target = serversFlow.value.firstOrNull { it.id == serverId }
                ?: return Result.failure(IllegalArgumentException("missing"))
            val updatedEndpoints = target.resolvedEndpoints().map { ep ->
                if (ep.id == endpointId) {
                    ep.copy(
                        tlsMode = if (pinnedCertSha256 != null) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
                        pinnedCertSha256 = pinnedCertSha256,
                    )
                } else ep
            }
            val updated = target.copy(endpoints = updatedEndpoints)
            serversFlow.update { list -> list.map { if (it.id == serverId) updated else it }.toImmutableList() }
            if (activeFlow.value?.id == serverId) activeFlow.value = updated
            return Result.success(updated)
        }

        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())

        override suspend fun setActiveServer(serverId: ServerId) {
            serversFlow.update { list -> list.map { it.copy(isActive = it.id == serverId) }.toImmutableList() }
            activeFlow.value = serversFlow.value.firstOrNull { it.id == serverId }
        }

        override suspend fun deleteServer(serverId: ServerId) {
            val remaining = serversFlow.value.filterNot { it.id == serverId }
            serversFlow.value = remaining.toImmutableList()
            activeFlow.value = remaining.firstOrNull { it.isActive }
        }

        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = "pw"
        override fun disconnectAllConnections() { disconnectCalls.incrementAndGet() }
    }

    private class FakeOfflineDownloadStore(
        private val recordsByServer: Map<ServerId, ImmutableList<OfflineDownloadRecord>>,
    ) : OfflineDownloadStore {
        override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            flowOf(recordsByServer[serverId] ?: persistentListOf())
        override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord? = null
        override suspend fun upsert(record: OfflineDownloadRecord) = Unit
        override suspend fun updateProgress(serverId: ServerId, songId: String, bytesDownloaded: Long, totalBytes: Long, status: DownloadStatus) = Unit
        override suspend fun markCompleted(serverId: ServerId, songId: String, localFilePath: String, totalBytes: Long, completedAtEpochMs: Long) = Unit
        override suspend fun markStatus(serverId: ServerId, songId: String, status: DownloadStatus, errorMessage: String?) = Unit
        override suspend fun delete(serverId: ServerId, songId: String) = Unit
        override suspend fun deleteAll(serverId: ServerId) = Unit
    }

    private class FakeSyncMutationRepository(
        private val scrobbles: ImmutableList<PendingScrobbleRecord>,
        private val stars: ImmutableList<PendingStarMutation>,
    ) : SyncMutationRepository {
        override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long = 0L
        override suspend fun getPendingScrobbles(serverId: ServerId, limit: Int): ImmutableList<PendingScrobbleRecord> = scrobbles
        override suspend fun deleteScrobbles(ids: List<Long>) = Unit
        override suspend fun incrementScrobbleRetry(ids: List<Long>) = Unit
        override suspend fun quarantineScrobble(id: Long) = Unit
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long): Long = 0L
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long, inFlightId: Long?): Long = 0L
        override suspend fun compactStarMutations(serverId: ServerId) = Unit
        override suspend fun getPendingStarMutations(serverId: ServerId, limit: Int): ImmutableList<PendingStarMutation> = stars
        override suspend fun countPendingSyncMutations(serverId: ServerId): Int =
            scrobbles.count { it.serverId == serverId } + stars.count { it.serverId == serverId }
        override suspend fun deleteStarMutations(ids: List<Long>) = Unit
        override suspend fun quarantineStarMutation(id: Long) = Unit
        override suspend fun setAlbumStarredLocal(serverId: ServerId, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setArtistStarredLocal(serverId: ServerId, artistId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> = flowOf(emptyMap())
        override suspend fun restoreLyricsOffsets(serverId: ServerId, offsetsBySongId: Map<String, Long>) = Unit
    }

    private class MinimalLibraryRepository(
        private val playlistsByServer: Map<ServerId, ImmutableList<Playlist>> = emptyMap(),
    ) : LibraryRepository {
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(playlistsByServer[serverId] ?: persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadHomeAlbumsIfStale(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
            force: Boolean,
        ): Result<ImmutableList<Album>> = Result.success(
            persistentListOf(
                Album(id = "${serverId.value}-${type.name}-1", serverId = serverId, title = "Sample", displayArtist = "Artist"),
            ),
        )
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class MinimalSubsonicApiClient : SubsonicApiClient {
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> = persistentListOf(
            Album(id = "${serverId.value}-${type.name}-1", serverId = serverId, title = "Sample", displayArtist = "Artist"),
        )
        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult(true)
        override suspend fun ping(serverId: ServerId) = PingResult(true)
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?) = StarredItems()
        override suspend fun search3(
            serverId: ServerId,
            query: String,
            artistCount: Int,
            artistOffset: Int,
            albumCount: Int,
            albumOffset: Int,
            songCount: Int,
            songOffset: Int,
            musicFolderId: String?,
        ) = SearchResults()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
    }

    private class StubPlaybackController(initial: PlaybackUiState) : PlaybackController {
        private val state = MutableStateFlow(initial)
        val stopAndClearCalls = AtomicInteger(0)
        override val playbackState: StateFlow<PlaybackUiState> = state
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() {
            stopAndClearCalls.incrementAndGet()
            state.update { it.copy(currentSong = null, isPlaying = false) }
        }
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class NoOpPlaybackPersistenceRepository : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLocalBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            Result.success(LocalFolderScanSummary(0, 0, 0, false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }
}
