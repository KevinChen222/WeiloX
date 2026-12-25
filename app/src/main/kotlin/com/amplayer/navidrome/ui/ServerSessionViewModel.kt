package com.amplayer.navidrome.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.ServerUrlNormalizer
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.data.recommendations.DailySourceTransitions
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.common.ErrorMessages
import com.amplayer.navidrome.ui.server.ServerRemovalImpact
import com.amplayer.navidrome.util.findCause
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Dedicated domain ViewModel for server lifecycle, multi-endpoint routing & probing, credentials /
 * TOFU onboarding, active server switching with synchronous session-epoch isolation via
 * [ServerSessionCoordinator], music folder selection, and local folder manifest management.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ServerSessionViewModel internal constructor(
    private val serverRepository: ServerRepository,
    private val libraryRepository: LibraryRepository,
    private val localFolderLibraryManager: LocalFolderSessionBridge,
    private val sessionCoordinator: ServerSessionCoordinator,
    scopeOverride: CoroutineScope?,
    private val sourceRegistry: SourceRegistry? = null,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
    private val offlineDownloadStore: OfflineDownloadStore? = null,
    private val syncMutationRepository: SyncMutationRepository? = null,
    private val dailyRecommendationStore: DailyRecommendationStore? = null,
    private val dailyTransitions: DailySourceTransitions = DailySourceTransitions(),
) : ViewModel() {

    @Inject
    internal constructor(
        serverRepository: ServerRepository,
        libraryRepository: LibraryRepository,
        localFolderLibraryManager: LocalFolderLibraryManager,
        sessionCoordinator: ServerSessionCoordinator,
        optionalSourceRegistry: Optional<SourceRegistry>,
        offlineDownloadStore: OfflineDownloadStore,
        syncMutationRepository: SyncMutationRepository,
        dailyRecommendationStore: DailyRecommendationStore,
        dailyTransitions: DailySourceTransitions,
        @ApplicationContext context: Context,
    ) : this(
        serverRepository = serverRepository,
        libraryRepository = libraryRepository,
        localFolderLibraryManager = DefaultLocalFolderSessionBridge(localFolderLibraryManager),
        sessionCoordinator = sessionCoordinator,
        scopeOverride = null,
        sourceRegistry = optionalSourceRegistry.orElse(null),
        getString = { id, args -> context.getString(id, *args) },
        offlineDownloadStore = offlineDownloadStore,
        syncMutationRepository = syncMutationRepository,
        dailyRecommendationStore = dailyRecommendationStore,
        dailyTransitions = dailyTransitions,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope

    val servers: StateFlow<ImmutableList<ServerConfig>> = serverRepository.servers
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = persistentListOf(),
        )

    val activeServer: StateFlow<ServerConfig?> = serverRepository.activeServer
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null,
        )

    val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>> =
        serverRepository.routeRuntimeStates
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = emptyMap(),
            )

    /**
     * Becomes `true` once [ServerRepository.activeServer] emits its first persisted snapshot
     * (including `null` for a fresh install), allowing process-death restoration to distinguish
     * "DataStore still loading" from an explicit user sign-out.
     */
    val isSessionReady: StateFlow<Boolean> = serverRepository.activeServer
        .map { true }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = false,
        )

    val activeServerId: StateFlow<ServerId?> = activeServer
        .map { it?.id }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null,
        )

    private val _formState = MutableStateFlow(ServerFormUiState())
    val formState: StateFlow<ServerFormUiState> = _formState.asStateFlow()

    private val _probingServerIds = MutableStateFlow<Set<ServerId>>(emptySet())
    val probingServerIds: StateFlow<Set<ServerId>> = _probingServerIds.asStateFlow()

    init {
        dailyRecommendationStore?.let { store ->
            scope.launch {
                serverRepository.activeServer.collectLatest { server ->
                    if (server != null && server.isLocalFolder == server.id.isLocalFolderId) {
                        runSuspendCatching { store.activate(server.id) }
                    }
                }
            }
        }
    }

    private var loadMusicFoldersJob: Job? = null
    private var draftProbeJob: Job? = null
    private val nextRemovalRequestId = AtomicLong(1L)
    private val _pendingRemoval = MutableStateFlow<ServerRemovalRequest?>(null)
    internal val pendingRemoval = _pendingRemoval.asStateFlow()

    val activeLocalFolders: StateFlow<ImmutableList<LocalFolderStats>> = activeServer
        .flatMapLatest { server ->
            if (server == null || !server.isLocalFolder) {
                flowOf(persistentListOf())
            } else {
                localFolderLibraryManager.observeFolderStats(server.id).map { stats ->
                    LocalFolderManifestCodec.mergeWithStats(server.primaryUrl, stats).toImmutableList()
                }
            }
        }
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    fun observeLocalFolders(serverId: ServerId): Flow<ImmutableList<LocalFolderStats>> =
        servers
            .map { list -> list.firstOrNull { it.id == serverId && it.isLocalFolder } }
            .distinctUntilChanged()
            .flatMapLatest { server ->
                if (server == null) {
                    flowOf(persistentListOf())
                } else {
                    localFolderLibraryManager.observeFolderStats(server.id).map { stats ->
                        LocalFolderManifestCodec.mergeWithStats(server.primaryUrl, stats).toImmutableList()
                    }
                }
            }

    private val sourceEditLock = Mutex()

    fun selectMusicFolder(folderId: String?) {
        val server = activeServer.value ?: return
        val folder = folderId?.trim()?.takeIf { it.isNotEmpty() }
        editDailySource(server.id) { serverRepository.updateMusicFolder(server.id, folder) }
    }

    private fun editDailySource(serverId: ServerId?, edit: suspend () -> Unit) {
        val pending = dailyTransitions.pending
        val effectiveId = if (pending != null) pending.target else activeServer.value?.id
        val transition = serverId?.takeIf { it == effectiveId }?.let { dailyTransitions.begin(it, mirror = false) }
        scope.launch {
            sourceEditLock.withLock {
                try {
                    runSuspendCatching { edit() }.onFailure { failure ->
                        _formState.update { it.copy(errorMessage = ErrorMessages.formatConnectionError(failure, getString)) }
                    }
                } finally {
                    if (transition != null) finishDailyTransition(transition)
                }
            }
        }
    }

    private suspend fun finishDailyTransition(transition: DailySourceTransitions.Pending) {
        if (dailyTransitions.pending !== transition) return
        withContext(NonCancellable) {
            val actual = runSuspendCatching { serverRepository.activeServer.first() }.getOrElse { activeServer.value }
            if (dailyTransitions.pending !== transition) return@withContext
            if (sessionCoordinator.currentServerId() != actual?.id) sessionCoordinator.prepareSwitch(actual?.id)
            dailyTransitions.finish(transition, actual)
        }
    }

    /**
     * Switches route selection mode or preferred endpoint for an existing server without calling
     * [ServerSessionCoordinator.prepareSwitch], without clearing the playback queue, and without
     * interrupting the currently playing track.
     */
    fun updateServerRouteSelection(
        serverId: ServerId,
        routeMode: EndpointRouteMode,
        preferredEndpointId: String?,
    ) {
        scope.launch {
            serverRepository.updateServerRouteSelection(
                serverId = serverId,
                routeMode = routeMode,
                preferredEndpointId = preferredEndpointId,
            )
        }
    }

    /**
     * Probes one or all endpoints of a saved server without interrupting playback or advancing
     * the active session epoch.
     */
    fun probeServerEndpoints(
        serverId: ServerId,
        targetEndpointId: String? = null,
    ) {
        scope.launch {
            _probingServerIds.update { it + serverId }
            try {
                serverRepository.probeServerEndpoints(
                    serverId = serverId,
                    targetEndpointId = targetEndpointId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Individual endpoint snapshots record unreachable/error state.
            } finally {
                _probingServerIds.update { it - serverId }
            }
        }
    }

    /**
     * Probes one or all endpoints of an unsaved/edited [ServerDraft] without modifying persisted
     * state or interrupting playback.
     */
    fun probeDraftEndpoints(
        draft: ServerDraft,
        targetEndpointId: String? = null,
    ) {
        val existing = draft.id?.let { id -> servers.value.firstOrNull { it.id == id && it.isSubsonic } }
        val validationError = validateDraftInput(draft, existing)
        if (validationError != null) {
            _formState.update { it.copy(errorMessage = text(validationError)) }
            return
        }
        draftProbeJob?.cancel()
        val endpointsToMark = draft.endpoints
            .filter { ep ->
                ep.url.isNotBlank() && (targetEndpointId == null || ep.id == targetEndpointId)
            }
        _formState.update { current ->
            val pendingHealth = current.draftEndpointHealth.toMutableMap()
            endpointsToMark.forEach { ep ->
                pendingHealth[ep.id] = (pendingHealth[ep.id] ?: EndpointHealthSnapshot(endpointId = ep.id))
                    .copy(status = EndpointProbeStatus.TESTING)
            }
            current.copy(
                isProbingEndpoints = true,
                errorMessage = null,
                draftEndpointHealth = pendingHealth,
            )
        }
        draftProbeJob = scope.launch {
            try {
                val results = serverRepository.probeDraftEndpoints(
                    draft = draft,
                    targetEndpointId = targetEndpointId,
                )
                _formState.update { current ->
                    current.copy(
                        isProbingEndpoints = false,
                        draftEndpointHealth = current.draftEndpointHealth + results,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _formState.update { current ->
                    current.copy(
                        isProbingEndpoints = false,
                        errorMessage = ErrorMessages.formatConnectionError(error, getString),
                    )
                }
            }
        }
    }

    /**
     * Prompts single-endpoint TOFU certificate confirmation when probing a specific route returns
     * [EndpointProbeStatus.CERT_UNTRUSTED].
     */
    fun promptEndpointTofuConfirmation(
        draft: ServerDraft,
        endpointId: String,
        endpointLabel: String,
        snapshot: EndpointHealthSnapshot,
        savedServerId: ServerId? = null,
    ) {
        val fingerprint = snapshot.untrustedCertFingerprint?.takeIf { it.isNotBlank() } ?: return
        _formState.update { current ->
            current.copy(
                pendingTofuCert = PendingTofuCertificate(
                    draft = draft,
                    sha256Fingerprint = fingerprint,
                    subject = snapshot.untrustedCertSubject.orEmpty().ifBlank { endpointLabel },
                    issuer = snapshot.untrustedCertIssuer.orEmpty().ifBlank { endpointLabel },
                    testOnly = true,
                    endpointId = endpointId,
                    endpointLabel = endpointLabel,
                    savedServerId = savedServerId,
                ),
            )
        }
    }

    fun addOrUpdateLocalFolder(
        folderUri: String,
        displayName: String? = null,
        existingId: ServerId? = null,
        onSaved: () -> Unit = {},
    ) {
        val trimmedUri = folderUri.trim()
        if (trimmedUri.isEmpty()) return
        val manifest = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = null,
            folderUri = trimmedUri,
            displayName = displayName,
        )
        val folderName = displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: LocalFolderManifestCodec.deriveServerName(manifest)
        val previousPrimaryUrl = existingId?.let { id ->
            servers.value.firstOrNull { it.id == id }?.primaryUrl
        }
        editDailySource(existingId) {
            _formState.value = ServerFormUiState(isSubmitting = true)
            // Clear stale scan cache BEFORE persisting the new manifest so the subsequent
            // LibraryBrowseViewModel scan writes fresh stats without racing clearServerCache().
            if (existingId != null) {
                localFolderLibraryManager.clearServerCache(existingId)
            }
            val result = serverRepository.saveLocalFolderServer(
                name = folderName,
                folderUri = manifest,
                existingId = existingId,
            )
            result.fold(
                onSuccess = { saved ->
                    _formState.value = ServerFormUiState()
                    onSaved()
                    // Release unused SAF read permissions when resetting an existing local server in place
                    if (existingId != null) {
                        previousPrimaryUrl?.let { oldRaw ->
                            val newUris = LocalFolderManifestCodec.allUris(manifest).toSet()
                            val stillReferencedElsewhere = servers.value
                                .filter { it.id != saved.id && it.isLocalFolder }
                                .flatMap { LocalFolderManifestCodec.allUris(it.primaryUrl) }
                                .toSet()
                            LocalFolderManifestCodec.allUris(oldRaw)
                                .filter { it !in newUris && it !in stillReferencedElsewhere }
                                .forEach(localFolderLibraryManager::releaseSingleFolderPermission)
                        }
                    }
                },
                onFailure = { err ->
                    _formState.value = ServerFormUiState(
                        isSubmitting = false,
                        errorMessage = text(R.string.server_settings_local_error, err.message ?: err.javaClass.simpleName),
                    )
                },
            )
        }
    }

    /**
     * Appends an additional folder to an existing local library without wiping previously configured folders.
     */
    fun appendLocalFolder(
        folderUri: String,
        targetServerId: ServerId? = null,
        onSaved: () -> Unit = {},
    ) {
        val trimmedUri = folderUri.trim()
        if (trimmedUri.isEmpty()) return
        val target = targetServerId?.let { id -> servers.value.firstOrNull { it.id == id } }
            ?: activeServer.value
        if (target == null || !target.isLocalFolder) {
            addOrUpdateLocalFolder(folderUri = trimmedUri, onSaved = onSaved)
            return
        }
        val updatedManifest = LocalFolderManifestCodec.addFolder(
            rawPrimaryUrl = target.primaryUrl,
            folderUri = trimmedUri,
        )
        val updatedName = LocalFolderManifestCodec.deriveServerName(updatedManifest)
        editDailySource(target.id) {
            serverRepository.saveLocalFolderServer(
                name = updatedName,
                folderUri = updatedManifest,
                existingId = target.id,
            ).onSuccess {
                onSaved()
            }
        }
    }

    /**
     * Enables or disables a single folder inside the target (or active) local library without removing it.
     */
    fun setLocalFolderEnabled(
        folderUri: String,
        enabled: Boolean,
        targetServerId: ServerId? = null,
    ) {
        val server = targetServerId?.let { id -> servers.value.firstOrNull { it.id == id && it.isLocalFolder } }
            ?: activeServer.value?.takeIf { it.isLocalFolder }
            ?: return
        val updatedManifest = LocalFolderManifestCodec.setFolderEnabled(
            rawPrimaryUrl = server.primaryUrl,
            folderUri = folderUri,
            enabled = enabled,
        )
        editDailySource(server.id) {
            serverRepository.saveLocalFolderServer(
                name = server.name,
                folderUri = updatedManifest,
                existingId = server.id,
            )
        }
    }

    /**
     * Removes a single folder from the target (or active) local library while keeping all other folders.
     */
    fun removeLocalFolder(
        folderUri: String,
        targetServerId: ServerId? = null,
    ) {
        val server = targetServerId?.let { id -> servers.value.firstOrNull { it.id == id && it.isLocalFolder } }
            ?: activeServer.value?.takeIf { it.isLocalFolder }
            ?: return
        val trimmedUri = folderUri.trim()
        if (trimmedUri.isEmpty() || trimmedUri !in LocalFolderManifestCodec.allUris(server.primaryUrl)) return
        _pendingRemoval.value = ServerRemovalRequest(
            requestId = nextRemovalRequestId.getAndIncrement(),
            serverId = server.id,
            name = LocalFolderLibraryManager.extractFriendlyFolderName(trimmedUri),
            folderUri = trimmedUri,
        )
    }

    private fun removeLocalFolderConfirmed(server: ServerConfig, trimmedUri: String) {
        val updatedManifest = LocalFolderManifestCodec.removeFolder(
            rawPrimaryUrl = server.primaryUrl,
            folderUri = trimmedUri,
        )
        val updatedName = LocalFolderManifestCodec.deriveServerName(updatedManifest)
        val usedByOtherServer = servers.value
            .filter { it.id != server.id && it.isLocalFolder }
            .any { trimmedUri in LocalFolderManifestCodec.allUris(it.primaryUrl) }
        editDailySource(server.id) {
            serverRepository.saveLocalFolderServer(
                name = updatedName,
                folderUri = updatedManifest,
                existingId = server.id,
            ).onSuccess {
                if (!usedByOtherServer) {
                    localFolderLibraryManager.releaseSingleFolderPermission(trimmedUri)
                }
            }
        }
    }

    fun selectServer(serverId: ServerId) {
        if (dailyTransitions.pending == null && activeServer.value?.id == serverId && sessionCoordinator.isActiveServer(serverId)) return
        val transition = dailyTransitions.begin(serverId, mirror = true)
        if (!sessionCoordinator.isActiveServer(serverId)) sessionCoordinator.prepareSwitch(serverId)
        scope.launch {
            sourceEditLock.withLock {
                try {
                    runSuspendCatching { serverRepository.setActiveServer(serverId) }.onFailure { failure ->
                        _formState.update { it.copy(errorMessage = ErrorMessages.formatConnectionError(failure, getString)) }
                    }
                } finally {
                    finishDailyTransition(transition)
                }
            }
        }
    }

    /**
     * Toggles gentle background full-catalog sync for a remote server without altering active
     * playback, credentials, or session epoch.
     */
    fun setBackgroundCatalogSyncEnabled(serverId: ServerId, enabled: Boolean) {
        val target = servers.value.firstOrNull { it.id == serverId } ?: return
        if (!target.isSubsonic || target.backgroundCatalogSyncEnabled == enabled) return
        scope.launch {
            serverRepository.updateBackgroundCatalogSyncEnabled(serverId, enabled)
        }
    }

    /**
     * Gathers exact local data counts (offline downloads, device-only playlists, pending sync items)
     * that would be affected by removing [serverId].
     */
    suspend fun computeServerRemovalImpact(serverId: ServerId): ServerRemovalImpact {
        val offlineCount = runSuspendCatching {
            offlineDownloadStore?.observeAll(serverId)?.first()
                ?.count { it.status != DownloadStatus.DELETING } ?: 0
        }.getOrDefault(0)
        val devicePlaylistCount = runSuspendCatching {
            libraryRepository.observePlaylists(serverId).first().count { it.isDevicePlaylist }
        }.getOrDefault(0)
        val pendingSyncCount = runSuspendCatching {
            syncMutationRepository?.countPendingSyncMutations(serverId) ?: 0
        }.getOrDefault(0)
        return ServerRemovalImpact(
            offlineDownloadCount = offlineCount,
            devicePlaylistCount = devicePlaylistCount,
            pendingSyncCount = pendingSyncCount,
        )
    }

    /**
     * Initiates unified single-step removal confirmation for [serverId], immediately populating the
     * confirmation request and asynchronously enriching its [ServerRemovalImpact] summary.
     */
    fun requestServerRemoval(serverId: ServerId) {
        val target = servers.value.firstOrNull { it.id == serverId } ?: return
        val reqId = nextRemovalRequestId.getAndIncrement()
        val initial = ServerRemovalRequest(
            requestId = reqId,
            serverId = target.id,
            name = target.name,
            folderUri = null,
            impact = ServerRemovalImpact(),
        )
        _pendingRemoval.value = initial
        scope.launch {
            val impact = computeServerRemovalImpact(target.id)
            _pendingRemoval.update { current ->
                if (current != null && current.requestId == reqId) {
                    current.copy(impact = impact)
                } else {
                    current
                }
            }
        }
    }

    fun deleteServer(serverId: ServerId) {
        val deletedConfig = servers.value.firstOrNull { it.id == serverId }
        val effectiveId = dailyTransitions.pending?.let { it.target } ?: activeServer.value?.id
        val transition = if (effectiveId == serverId) dailyTransitions.begin(null, mirror = false) else null
        if (sessionCoordinator.isActiveServer(serverId)) sessionCoordinator.prepareSwitch(nextServerId = null)
        scope.launch {
            sourceEditLock.withLock {
                try {
                    runSuspendCatching {
                        dailyRecommendationStore?.revoke(serverId)
                        serverRepository.deleteServer(serverId)
                        if (deletedConfig?.isLocalFolder == true) {
                            localFolderLibraryManager.clearServerCache(serverId)
                            val referencedUris = servers.value
                                .filter { it.id != serverId && it.isLocalFolder }
                                .flatMap { LocalFolderManifestCodec.allUris(it.primaryUrl) }.toSet()
                            LocalFolderManifestCodec.allUris(deletedConfig.primaryUrl)
                                .filterNot { it in referencedUris }
                                .forEach(localFolderLibraryManager::releaseSingleFolderPermission)
                        }
                        libraryRepository.clearServerData(serverId)
                    }.onFailure { failure -> _formState.update { it.copy(errorMessage = ErrorMessages.formatConnectionError(failure, getString)) } }
                } finally {
                    if (transition != null) finishDailyTransition(transition)
                }
            }
        }
    }

    fun signOutActiveServer() {
        val active = activeServer.value ?: return
        requestServerRemoval(active.id)
    }

    internal fun dismissPendingRemoval() {
        _pendingRemoval.value = null
    }

    internal fun confirmPendingRemoval(request: ServerRemovalRequest) {
        val current = _pendingRemoval.value ?: return
        if (current.requestId != request.requestId) return
        if (!_pendingRemoval.compareAndSet(current, null)) return
        val server = servers.value.firstOrNull { it.id == current.serverId } ?: return
        val uri = current.folderUri
        if (uri == null) {
            deleteServer(server.id)
        } else if (uri in LocalFolderManifestCodec.allUris(server.primaryUrl)) {
            removeLocalFolderConfirmed(server, uri)
        }
    }

    fun clearServerForm() {
        if (_formState.value.isSubmitting) return
        loadMusicFoldersJob?.cancel()
        draftProbeJob?.cancel()
        _formState.value = ServerFormUiState()
    }

    /**
     * Clears stale connection test / error banners when editing form inputs without wiping
     * already-loaded music folders or unaffected per-route probe measurements.
     */
    fun onServerFormInputChanged() {
        if (_formState.value.isSubmitting) return
        _formState.update { current ->
            current.copy(
                errorMessage = null,
                connectionTestPassed = false,
                acceptedTestPin = null,
                acceptedTestPinEndpointId = null,
            )
        }
    }

    fun loadServerMusicFolders(serverId: ServerId) {
        val reg = sourceRegistry?.takeIf { it.getSource(serverId) != null && it.capabilitiesFor(serverId)?.supportsMusicFolders == true } ?: return
        loadMusicFoldersJob?.cancel()
        loadMusicFoldersJob = scope.launch { _formState.update { it.copy(musicFolders = runSuspendCatching { reg.getMusicFolders(serverId).getOrNull() }.getOrNull()) } }
    }

    fun testServerDraft(draft: ServerDraft) {
        runServerDraft(
            draft = draft,
            testOnly = true,
            musicFolder = null,
            activateImmediately = false,
            onSaved = {},
        )
    }

    fun submitServerDraft(
        draft: ServerDraft,
        musicFolder: ServerMusicFolderSelection? = null,
        activateImmediately: Boolean = true,
        onSaved: (ServerSaveOutcome) -> Unit = {},
    ) {
        runServerDraft(
            draft = draft,
            testOnly = false,
            musicFolder = musicFolder,
            activateImmediately = activateImmediately,
            onSaved = onSaved,
        )
    }

    private fun validateDraftInput(draft: ServerDraft, existing: ServerConfig?): Int? {
        val hasUsableUrl = if (draft.endpoints.isNotEmpty()) {
            draft.endpoints.any { it.enabled && it.url.isNotBlank() } &&
                draft.endpoints.all { it.url.isNotBlank() }
        } else {
            draft.primaryUrl.isNotBlank()
        }
        return when {
            draft.id != null && existing == null -> R.string.server_settings_missing
            !hasUsableUrl || draft.username.isBlank() ||
                (draft.secret.isBlank() && (existing == null || existing.authMode != draft.authMode)) ->
                R.string.server_settings_validation
            else -> null
        }
    }

    private fun runServerDraft(
        draft: ServerDraft,
        testOnly: Boolean,
        musicFolder: ServerMusicFolderSelection?,
        activateImmediately: Boolean,
        onSaved: (ServerSaveOutcome) -> Unit,
    ) {
        if (_formState.value.isSubmitting) return
        val existing = draft.id?.let { id -> servers.value.firstOrNull { it.id == id && it.isSubsonic } }
        val validationError = validateDraftInput(draft, existing)
        if (validationError != null) {
            _formState.update { it.copy(errorMessage = text(validationError)) }
            return
        }
        loadMusicFoldersJob?.cancel()
        _formState.update {
            it.copy(
                isSubmitting = true,
                errorMessage = null,
                pendingTofuCert = null,
                connectionTestPassed = false,
            )
        }
        scope.launch {
            var saveOutcome: ServerSaveOutcome? = null
            val result = runSuspendCatching {
                if (testOnly) {
                    serverRepository.testServerConnection(draft).getOrThrow()
                    existing?.takeUnless { draft.changesCredentialsOrIdentityFrom(it) }?.let { saved ->
                        sourceRegistry?.takeIf { it.getSource(saved.id) != null && it.capabilitiesFor(saved.id)?.supportsMusicFolders == true }
                            ?.let { reg -> runSuspendCatching { reg.getMusicFolders(saved.id).getOrNull() }.getOrNull() }
                    }
                } else {
                    val credentialsOrIdentityChanged =
                        existing != null && draft.changesCredentialsOrIdentityFrom(existing)
                    val saved = if (existing != null &&
                        !credentialsOrIdentityChanged &&
                        !draft.changesRouteConnectivityFrom(existing)
                    ) {
                        // Rename or route metadata/order/mode edit on an existing server: save cleanly
                        // without network round-trip, without bumping session epoch, and without interrupting playback.
                        serverRepository.saveServer(draft, activateImmediately = false).getOrThrow()
                    } else {
                        val shouldActivate = if (existing != null) false else activateImmediately
                        serverRepository.testAndSaveServer(draft, activateImmediately = shouldActivate).getOrThrow()
                    }
                    if (musicFolder != null && saved.musicFolderId != musicFolder.id) {
                        serverRepository.updateMusicFolder(saved.id, musicFolder.id)
                    }
                    // Advance session epoch ONLY when server identity or credentials changed on the active server.
                    if (credentialsOrIdentityChanged) {
                        sessionCoordinator.invalidateEditedServer(saved.id)
                    }
                    saveOutcome = ServerSaveOutcome(
                        needsLibraryRefresh = existing != null &&
                            saved.id == activeServer.value?.id &&
                            (credentialsOrIdentityChanged || musicFolder != null),
                        shouldCloseModal = existing == null && activateImmediately,
                    )
                    null
                }
            }
            result.fold(
                onSuccess = { folders ->
                    if (testOnly) {
                        val pinnedEndpointId = draft.endpoints
                            .firstOrNull { it.hasPinnedCertificate && it.pinnedCertSha256 == draft.pinnedCertSha256 }
                            ?.id
                        _formState.update {
                            it.copy(
                                isSubmitting = false,
                                connectionTestPassed = true,
                                musicFolders = folders ?: it.musicFolders,
                                acceptedTestPin = draft.pinnedCertSha256,
                                acceptedTestPinEndpointId = pinnedEndpointId,
                            )
                        }
                    } else {
                        _formState.value = ServerFormUiState()
                        onSaved(
                            saveOutcome ?: ServerSaveOutcome(
                                needsLibraryRefresh = false,
                                shouldCloseModal = existing == null && activateImmediately,
                            ),
                        )
                    }
                },
                onFailure = { error ->
                    val certError = error.findCause<SelfSignedCertException>()
                    _formState.update {
                        it.copy(
                            isSubmitting = false,
                            errorMessage = if (certError == null) {
                                ErrorMessages.formatConnectionError(error, getString)
                            } else {
                                null
                            },
                            pendingTofuCert = certError?.let { cert ->
                                PendingTofuCertificate(
                                    draft = draft,
                                    sha256Fingerprint = cert.sha256Fingerprint,
                                    subject = cert.subject,
                                    issuer = cert.issuer,
                                    testOnly = testOnly,
                                    musicFolder = musicFolder,
                                    activateImmediately = activateImmediately,
                                )
                            },
                        )
                    }
                },
            )
        }
    }

    fun confirmPendingTofuCert(onSaved: (ServerSaveOutcome) -> Unit = {}) {
        val pending = _formState.value.pendingTofuCert ?: return
        val savedServerId = pending.savedServerId
        val targetEndpointId = pending.endpointId

        // Single-endpoint TOFU pin on a saved server (e.g. tapped "证书待确认" after probing)
        if (savedServerId != null && targetEndpointId != null) {
            _formState.update { it.copy(pendingTofuCert = null) }
            scope.launch {
                val pinResult = serverRepository.updateEndpointPin(
                    serverId = savedServerId,
                    endpointId = targetEndpointId,
                    pinnedCertSha256 = pending.sha256Fingerprint,
                )
                if (pinResult.isSuccess) {
                    probeServerEndpoints(savedServerId, targetEndpointId)
                } else {
                    pinResult.exceptionOrNull()?.let { err ->
                        _formState.update {
                            it.copy(errorMessage = ErrorMessages.formatConnectionError(err, getString))
                        }
                    }
                }
            }
            return
        }

        // Single-endpoint TOFU pin on an unsaved draft probe
        if (targetEndpointId != null && pending.testOnly) {
            val updatedDraft = applyPinToDraft(
                draft = pending.draft,
                fingerprint = pending.sha256Fingerprint,
                targetEndpointId = targetEndpointId,
            )
            _formState.update {
                it.copy(
                    pendingTofuCert = null,
                    acceptedTestPin = pending.sha256Fingerprint,
                    acceptedTestPinEndpointId = targetEndpointId,
                )
            }
            probeDraftEndpoints(updatedDraft, targetEndpointId)
            return
        }

        // Standard whole-draft test/save TOFU retry
        val updatedDraft = applyPinToDraft(
            draft = pending.draft,
            fingerprint = pending.sha256Fingerprint,
            targetEndpointId = targetEndpointId,
        )
        runServerDraft(
            draft = updatedDraft,
            testOnly = pending.testOnly,
            musicFolder = pending.musicFolder,
            activateImmediately = pending.activateImmediately,
            onSaved = onSaved,
        )
    }

    fun dismissPendingTofuCert() {
        _formState.update { it.copy(pendingTofuCert = null) }
    }

    private fun applyPinToDraft(
        draft: ServerDraft,
        fingerprint: String,
        targetEndpointId: String?,
    ): ServerDraft {
        if (draft.endpoints.isEmpty()) {
            return draft.copy(pinnedCertSha256 = fingerprint)
        }
        val effectiveTargetId = targetEndpointId
            ?: draft.endpoints.firstOrNull { ep ->
                ep.enabled && ep.url.trim().startsWith("https://", ignoreCase = true) && !ep.hasPinnedCertificate
            }?.id
            ?: draft.endpoints.firstOrNull { ep ->
                ep.enabled && ep.url.trim().startsWith("https://", ignoreCase = true)
            }?.id
        val updatedEndpoints = draft.endpoints.map { ep ->
            if (effectiveTargetId != null && ep.id == effectiveTargetId) {
                ep.copy(
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = fingerprint,
                )
            } else {
                ep
            }
        }
        return draft.copy(
            pinnedCertSha256 = fingerprint,
            endpoints = updatedEndpoints,
        )
    }

    private fun text(id: Int, vararg args: Any): String = getString(id, args)
}

/**
 * Outcome returned after saving a server draft (directly or via TOFU confirmation).
 */
data class ServerSaveOutcome(
    val needsLibraryRefresh: Boolean,
    val shouldCloseModal: Boolean,
)

internal data class ServerRemovalRequest(
    val serverId: ServerId,
    val name: String,
    val folderUri: String? = null,
    val impact: ServerRemovalImpact = ServerRemovalImpact(),
    val requestId: Long = 0L,
)

/**
 * Returns `true` when editing [previous] changes credentials (username, authMode, or new secret)
 * or completely replaces the server's endpoint identity (zero overlapping URLs).
 *
 * Renaming a server, changing route mode/preferred endpoint, reordering endpoints, adding/removing
 * alternate endpoints, or tweaking labels/network scopes all return `false`, ensuring same-server
 * edits never bump the session epoch or interrupt playback.
 */
internal fun ServerDraft.changesCredentialsOrIdentityFrom(previous: ServerConfig): Boolean {
    if (username != previous.username || authMode != previous.authMode || secret.isNotBlank()) {
        return true
    }
    val previousKeys = previous.resolvedEndpoints()
        .mapNotNull { ep -> canonicalKeyOrRaw(ep.url, ep.allowInsecureHttp) }
        .toSet()
    val nextEndpoints = resolvedDraftEndpoints()
    val nextKeys = nextEndpoints
        .mapNotNull { ep -> canonicalKeyOrRaw(ep.url, ep.allowInsecureHttp) }
        .toSet()
    if (previousKeys.isEmpty() || nextKeys.isEmpty()) return false
    // Same server identity as long as at least one endpoint URL overlaps with the existing server.
    return previousKeys.intersect(nextKeys).isEmpty()
}

/**
 * Returns `true` when any endpoint URL or per-endpoint transport security setting (HTTP/TLS pin)
 * differs from [previous], warranting a connectivity check before saving.
 */
internal fun ServerDraft.changesRouteConnectivityFrom(previous: ServerConfig): Boolean {
    val prevNormalized = previous.resolvedEndpoints().associateBy { it.id }
    val nextList = resolvedDraftEndpoints()
    if (nextList.size != prevNormalized.size) return true
    return nextList.any { ep ->
        val old = prevNormalized[ep.id] ?: return@any true
        canonicalKeyOrRaw(ep.url, ep.allowInsecureHttp) != canonicalKeyOrRaw(old.url, old.allowInsecureHttp) ||
            ep.allowInsecureHttp != old.allowInsecureHttp ||
            ep.tlsMode != old.tlsMode ||
            ep.pinnedCertSha256 != old.pinnedCertSha256
    }
}

internal fun ServerDraft.changesConnectionFrom(previous: ServerConfig): Boolean =
    changesCredentialsOrIdentityFrom(previous) || changesRouteConnectivityFrom(previous)

private fun ServerDraft.resolvedDraftEndpoints(): List<ServerEndpoint> {
    if (endpoints.isNotEmpty()) return endpoints
    val urls = (listOf(primaryUrl) + fallbackUrls).filter { it.isNotBlank() }
    return urls.mapIndexed { idx, url ->
        val isHttps = url.trim().startsWith("https://", ignoreCase = true)
        ServerEndpoint(
            id = if (idx == 0) "ep-primary" else "ep-fallback-$idx",
            url = url.trim(),
            enabled = true,
            allowInsecureHttp = allowInsecureHttp,
            tlsMode = if (isHttps && !pinnedCertSha256.isNullOrBlank()) EndpointTlsMode.PINNED_SHA256 else EndpointTlsMode.SYSTEM_DEFAULT,
            pinnedCertSha256 = pinnedCertSha256?.takeIf { isHttps },
        )
    }
}

private fun canonicalKeyOrRaw(url: String, allowHttp: Boolean): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return null
    return runCatching {
        ServerUrlNormalizer.canonicalEndpointKey(trimmed, allowInsecureHttp = true)
    }.getOrElse { trimmed.lowercase().trimEnd('/') }
}
