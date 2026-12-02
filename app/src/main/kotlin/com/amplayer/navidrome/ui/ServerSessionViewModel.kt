package com.amplayer.navidrome.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.subsonic.InvalidServerUrlQueryOrFragmentException
import com.amplayer.navidrome.core.subsonic.SelfSignedCertException
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Dedicated domain ViewModel for server lifecycle, credentials/TOFU onboarding, active server
 * switching with synchronous session-epoch isolation via [ServerSessionCoordinator], music folder
 * selection, and local folder manifest management.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ServerSessionViewModel internal constructor(
    private val serverRepository: ServerRepository,
    private val libraryRepository: LibraryRepository,
    private val localFolderLibraryManager: LocalFolderSessionBridge,
    private val sessionCoordinator: ServerSessionCoordinator,
    scopeOverride: CoroutineScope?,
    private val subsonicApiClient: SubsonicApiClient? = null,
    private val getString: (Int, Array<out Any>) -> String = { id, _ -> id.toString() },
) : ViewModel() {

    @Inject
    constructor(
        serverRepository: ServerRepository,
        libraryRepository: LibraryRepository,
        localFolderLibraryManager: LocalFolderLibraryManager,
        sessionCoordinator: ServerSessionCoordinator,
        subsonicApiClient: SubsonicApiClient,
        @ApplicationContext context: Context,
    ) : this(
        serverRepository = serverRepository,
        libraryRepository = libraryRepository,
        localFolderLibraryManager = DefaultLocalFolderSessionBridge(localFolderLibraryManager),
        sessionCoordinator = sessionCoordinator,
        scopeOverride = null,
        subsonicApiClient = subsonicApiClient,
        getString = { id, args -> context.getString(id, *args) },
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
    private var loadMusicFoldersJob: Job? = null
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

    fun selectMusicFolder(folderId: String?) {
        val server = activeServer.value ?: return
        scope.launch {
            serverRepository.updateMusicFolder(server.id, folderId)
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
        scope.launch {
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
        scope.launch {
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
     * Enables or disables a single folder inside the active local library without removing it.
     */
    fun setLocalFolderEnabled(folderUri: String, enabled: Boolean) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val updatedManifest = LocalFolderManifestCodec.setFolderEnabled(
            rawPrimaryUrl = server.primaryUrl,
            folderUri = folderUri,
            enabled = enabled,
        )
        scope.launch {
            serverRepository.saveLocalFolderServer(
                name = server.name,
                folderUri = updatedManifest,
                existingId = server.id,
            )
        }
    }

    /**
     * Removes a single folder from the active local library while keeping all other configured folders.
     */
    fun removeLocalFolder(folderUri: String) {
        val server = activeServer.value?.takeIf { it.isLocalFolder } ?: return
        val trimmedUri = folderUri.trim()
        if (trimmedUri.isEmpty() || trimmedUri !in LocalFolderManifestCodec.allUris(server.primaryUrl)) return
        _pendingRemoval.value = ServerRemovalRequest(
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
        scope.launch {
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
        if (!sessionCoordinator.isActiveServer(serverId)) {
            sessionCoordinator.prepareSwitch(nextServerId = serverId)
        }
        scope.launch {
            serverRepository.setActiveServer(serverId)
        }
    }

    fun deleteServer(serverId: ServerId) {
        val deletedConfig = servers.value.firstOrNull { it.id == serverId }
        if (sessionCoordinator.isActiveServer(serverId)) {
            sessionCoordinator.prepareSwitch(nextServerId = null)
        }
        scope.launch {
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
        }
    }

    fun signOutActiveServer() {
        val active = activeServer.value ?: return
        _pendingRemoval.value = ServerRemovalRequest(active.id, active.name)
    }

    internal fun dismissPendingRemoval() {
        _pendingRemoval.value = null
    }

    internal fun confirmPendingRemoval(request: ServerRemovalRequest) {
        if (!_pendingRemoval.compareAndSet(request, null)) return
        val server = servers.value.firstOrNull { it.id == request.serverId } ?: return
        val uri = request.folderUri
        if (uri == null) {
            deleteServer(server.id)
        } else if (activeServer.value?.id == server.id && uri in LocalFolderManifestCodec.allUris(server.primaryUrl)) {
            removeLocalFolderConfirmed(server, uri)
        }
    }

    fun clearServerForm() {
        if (_formState.value.isSubmitting) return
        loadMusicFoldersJob?.cancel()
        _formState.value = ServerFormUiState()
    }

    fun loadServerMusicFolders(serverId: ServerId) {
        val client = subsonicApiClient ?: return
        loadMusicFoldersJob?.cancel()
        loadMusicFoldersJob = scope.launch {
            val folders = connectionResult { client.getMusicFolders(serverId) }.getOrNull()
            _formState.update { it.copy(musicFolders = folders) }
        }
    }

    fun testServerDraft(draft: ServerDraft) {
        runServerDraft(draft, testOnly = true, musicFolder = null, onSaved = {})
    }

    fun submitServerDraft(
        draft: ServerDraft,
        musicFolder: ServerMusicFolderSelection? = null,
        onSaved: () -> Unit,
    ) {
        runServerDraft(draft, testOnly = false, musicFolder = musicFolder, onSaved = onSaved)
    }

    private fun runServerDraft(
        draft: ServerDraft,
        testOnly: Boolean,
        musicFolder: ServerMusicFolderSelection?,
        onSaved: () -> Unit,
    ) {
        if (_formState.value.isSubmitting) return
        val existing = draft.id?.let { id -> servers.value.firstOrNull { it.id == id && !it.isLocalFolder } }
        val validationError = when {
            draft.id != null && existing == null -> R.string.server_settings_missing
            draft.primaryUrl.isBlank() || draft.username.isBlank() ||
                (draft.secret.isBlank() && (existing == null || existing.authMode != draft.authMode)) ->
                R.string.server_settings_validation
            else -> null
        }
        if (validationError != null) {
            _formState.update { it.copy(errorMessage = text(validationError)) }
            return
        }
        loadMusicFoldersJob?.cancel()
        _formState.update { it.copy(isSubmitting = true, errorMessage = null, pendingTofuCert = null, connectionTestPassed = false) }
        scope.launch {
            val result = connectionResult {
                if (testOnly) {
                    serverRepository.testServerConnection(draft).getOrThrow()
                    existing?.takeUnless { draft.changesConnectionFrom(it) }?.let { saved ->
                        subsonicApiClient?.let { client -> connectionResult { client.getMusicFolders(saved.id) }.getOrNull() }
                    }
                } else {
                    val saved = serverRepository.testAndSaveServer(draft).getOrThrow()
                    if (musicFolder != null && saved.musicFolderId != musicFolder.id) {
                        serverRepository.updateMusicFolder(saved.id, musicFolder.id)
                    }
                    if (existing != null && draft.changesConnectionFrom(existing)) {
                        sessionCoordinator.invalidateEditedServer(saved.id)
                    }
                    null
                }
            }
            result.fold(
                onSuccess = { folders ->
                    if (testOnly) {
                        _formState.update {
                            it.copy(
                                isSubmitting = false,
                                connectionTestPassed = true,
                                musicFolders = folders ?: it.musicFolders,
                                acceptedTestPin = draft.pinnedCertSha256,
                            )
                        }
                    } else {
                        _formState.value = ServerFormUiState()
                        onSaved()
                    }
                },
                onFailure = { error ->
                    val certError = findCause<SelfSignedCertException>(error)
                    _formState.update {
                        it.copy(
                            isSubmitting = false,
                            errorMessage = if (certError == null) formatConnectionError(error) else null,
                            pendingTofuCert = certError?.let { cert ->
                                PendingTofuCertificate(
                                    draft = draft,
                                    sha256Fingerprint = cert.sha256Fingerprint,
                                    subject = cert.subject,
                                    issuer = cert.issuer,
                                    testOnly = testOnly,
                                    musicFolder = musicFolder,
                                )
                            },
                        )
                    }
                },
            )
        }
    }

    fun confirmPendingTofuCert(onSaved: () -> Unit) {
        val pending = _formState.value.pendingTofuCert ?: return
        runServerDraft(
            draft = pending.draft.copy(pinnedCertSha256 = pending.sha256Fingerprint),
            testOnly = pending.testOnly,
            musicFolder = pending.musicFolder,
            onSaved = onSaved,
        )
    }

    fun dismissPendingTofuCert() {
        _formState.update { it.copy(pendingTofuCert = null) }
    }

    private fun text(id: Int, vararg args: Any): String = getString(id, args)

    private fun formatConnectionError(error: Throwable): String {
        val apiError = findCause<SubsonicApiException>(error)
        return when {
            apiError?.isAuthenticationError == true -> text(R.string.server_settings_auth_error, apiError.code)
            apiError != null -> text(R.string.server_settings_api_error, apiError.code, apiError.message.orEmpty())
            findCause<CertificatePinMismatchException>(error) != null -> text(R.string.server_settings_pin_error)
            findCause<InsecureHttpNotAllowedException>(error) != null -> text(R.string.server_settings_http_error)
            findCause<InvalidServerUrlQueryOrFragmentException>(error) != null ->
                text(R.string.server_settings_url_query_fragment_error)
            findCause<DuplicateServerUrlsException>(error) != null ->
                text(R.string.server_settings_duplicate_url_error)
            else -> text(R.string.server_settings_connection_error, error.javaClass.simpleName)
        }
    }

    private inline fun <T> connectionResult(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private inline fun <reified T : Throwable> findCause(throwable: Throwable): T? {
        var current: Throwable? = throwable
        while (current != null) {
            if (current is T) return current
            current = current.cause
        }
        return null
    }
}

internal data class ServerRemovalRequest(val serverId: ServerId, val name: String, val folderUri: String? = null)

internal fun ServerDraft.changesConnectionFrom(previous: ServerConfig): Boolean =
    primaryUrl != previous.primaryUrl || fallbackUrls != previous.fallbackUrls ||
        username != previous.username || authMode != previous.authMode ||
        allowInsecureHttp != previous.allowInsecureHttp || pinnedCertSha256 != previous.pinnedCertSha256 ||
        secret.isNotBlank()
