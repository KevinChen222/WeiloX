package com.amplayer.navidrome.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.subsonic.SelfSignedCertException
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.local.LocalFolderLibraryManager
import com.amplayer.navidrome.local.LocalFolderManifestCodec
import com.amplayer.navidrome.local.LocalFolderStats
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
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
) : ViewModel() {

    @Inject
    constructor(
        serverRepository: ServerRepository,
        libraryRepository: LibraryRepository,
        localFolderLibraryManager: LocalFolderLibraryManager,
        sessionCoordinator: ServerSessionCoordinator,
    ) : this(
        serverRepository = serverRepository,
        libraryRepository = libraryRepository,
        localFolderLibraryManager = DefaultLocalFolderSessionBridge(localFolderLibraryManager),
        sessionCoordinator = sessionCoordinator,
        scopeOverride = null,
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
                        errorMessage = "添加本地文件夹失败：${err.message ?: err::class.simpleName}",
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
        if (trimmedUri.isEmpty()) return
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
            if (deletedConfig?.isLocalFolder == true) {
                localFolderLibraryManager.clearServerCache(serverId)
                localFolderLibraryManager.releasePersistableReadPermission(deletedConfig.primaryUrl)
            }
            serverRepository.deleteServer(serverId)
            libraryRepository.clearServerData(serverId)
        }
    }

    fun signOutActiveServer() {
        val active = activeServer.value ?: return
        deleteServer(active.id)
    }

    fun submitServerDraft(
        draft: ServerDraft,
        onSaved: () -> Unit,
    ) {
        if (draft.primaryUrl.isBlank() || draft.username.isBlank() || draft.secret.isBlank()) {
            _formState.update {
                it.copy(errorMessage = "请完整填写服务器地址、用户名与凭据")
            }
            return
        }

        scope.launch {
            _formState.value = ServerFormUiState(isSubmitting = true)
            val result = serverRepository.testAndSaveServer(draft)
            result.fold(
                onSuccess = {
                    _formState.value = ServerFormUiState()
                    onSaved()
                },
                onFailure = { error ->
                    when (val certError = findCause<SelfSignedCertException>(error)) {
                        null -> {
                            _formState.value = ServerFormUiState(
                                isSubmitting = false,
                                errorMessage = formatConnectionError(error),
                            )
                        }
                        else -> {
                            _formState.value = ServerFormUiState(
                                isSubmitting = false,
                                pendingTofuCert = PendingTofuCertificate(
                                    draft = draft,
                                    sha256Fingerprint = certError.sha256Fingerprint,
                                    subject = certError.subject,
                                    issuer = certError.issuer,
                                ),
                            )
                        }
                    }
                },
            )
        }
    }

    fun confirmPendingTofuCert(onSaved: () -> Unit) {
        val pending = _formState.value.pendingTofuCert ?: return
        submitServerDraft(
            draft = pending.draft.copy(pinnedCertSha256 = pending.sha256Fingerprint),
            onSaved = onSaved,
        )
    }

    fun dismissPendingTofuCert() {
        _formState.update { it.copy(pendingTofuCert = null) }
    }

    private fun formatConnectionError(error: Throwable): String = when {
        findCause<SubsonicApiException>(error) != null -> {
            val apiError = findCause<SubsonicApiException>(error)!!
            if (apiError.isAuthenticationError) {
                "认证失败（code=${apiError.code}）：请检查用户名、密码或 API Key"
            } else {
                "服务端返回错误（code=${apiError.code}）：${apiError.message}"
            }
        }
        findCause<CertificatePinMismatchException>(error) != null ->
            "TLS 证书指纹与已钉扎指纹不一致，连接已拦截以防中间人攻击"
        findCause<InsecureHttpNotAllowedException>(error) != null ->
            "当前地址为明文 HTTP，请打开下方「允许局域网 HTTP 明文连接」开关后再试"
        else -> "连接失败：${error.message ?: error::class.simpleName}"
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
