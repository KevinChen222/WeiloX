package com.amplayer.navidrome.ui.plugin

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackCacheController
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PluginImportOrigin {
    STANDARD,
    DEEP_LINK,
}

@Immutable
data class PluginImportUiState(
    val isLoading: Boolean = false,
    val pendingPreview: PluginPreviewInfo? = null,
    val pendingPermissionDiff: PluginPermissionDiff? = null,
    val isPendingUpdate: Boolean = false,
    val origin: PluginImportOrigin = PluginImportOrigin.STANDARD,
    val errorMessage: String? = null,
    val isConfirmingInstall: Boolean = false,
)

/**
 * Dedicated domain ViewModel managing audio-source plugin import, lifecycle, enhancer attachment,
 * 3-state authentication delegation, and synchronization with [ServerRepository].
 */
@HiltViewModel
class PluginSourceViewModel internal constructor(
    private val pluginManager: PluginManager?,
    private val serverRepository: ServerRepository,
    private val libraryRepository: LibraryRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val readUriBytes: suspend (Uri) -> Result<ByteArray>,
    private val getString: (Int, Array<out Any>) -> String,
    private val clearStreamCacheForServer: suspend (ServerId) -> Long = { 0L },
    private val clearEncryptedSegmentCacheForServer: suspend (ServerId) -> Long = { 0L },
    private val clearCoverCacheForServer: (ServerId) -> Long = { 0L },
    private val clearOtherCacheForServer: suspend (ServerId) -> Long = { 0L },
    private val clearImageMemoryCache: () -> Unit = {},
    private val resolveUriDisplayName: suspend (Uri) -> String? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diagnosticLogger: PluginDiagnosticLogger? = null,
) : ViewModel() {

    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
        serverRepository: ServerRepository,
        libraryRepository: LibraryRepository,
        sessionCoordinator: ServerSessionCoordinator,
        playbackCacheController: PlaybackCacheController,
        coverArtworkCache: CoverArtworkCache,
        otherCacheRepository: OtherCacheRepository,
        @ApplicationContext context: Context,
    ) : this(
        pluginManager = optionalPluginManager.orElse(null),
        serverRepository = serverRepository,
        libraryRepository = libraryRepository,
        sessionCoordinator = sessionCoordinator,
        readUriBytes = { uri -> PluginImportIoHelpers.readPluginBytesSafely(context, uri) },
        getString = { resId, args -> context.getString(resId, *args) },
        clearStreamCacheForServer = playbackCacheController::clearStreamCacheForServer,
        clearEncryptedSegmentCacheForServer = playbackCacheController::clearEncryptedSegmentCacheForServer,
        clearCoverCacheForServer = coverArtworkCache::clearForServer,
        clearOtherCacheForServer = { serverId -> otherCacheRepository.clearRemoteOtherCache(serverId) },
        clearImageMemoryCache = { PluginImportIoHelpers.clearCoilMemoryCache(context) },
        resolveUriDisplayName = { uri -> PluginImportIoHelpers.resolveDocumentDisplayName(context, uri) },
        diagnosticLogger = optionalDiagnosticLogger.orElse(null),
    )

    val isPluginRuntimeAvailable: Boolean
        get() = pluginManager != null

    val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
        (pluginManager?.installedPlugins ?: flowOf(persistentListOf()))
            .stateIn(viewModelScope, SharingStarted.Eagerly, pluginManager?.installedPlugins?.value ?: persistentListOf())

    val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> =
        (pluginManager?.installedPackages ?: flowOf(persistentListOf()))
            .stateIn(viewModelScope, SharingStarted.Eagerly, pluginManager?.installedPackages?.value ?: persistentListOf())

    val multiInstancePackages: StateFlow<ImmutableList<InstalledPluginPackage>> = installedPackages
        .map { list -> list.filter { it.supportsMultiInstance && it.kind == PluginKind.PRIMARY }.toImmutableList() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, persistentListOf())

    val primaryPlugins: StateFlow<ImmutableList<InstalledPlugin>> = installedPlugins
        .map { list -> list.filter { it.isPrimarySource }.toImmutableList() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, persistentListOf())

    val enhancerPlugins: StateFlow<ImmutableList<InstalledPlugin>> = installedPlugins
        .map { list -> list.filter { it.isLxEnhancer }.toImmutableList() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, persistentListOf())

    private val _importState = MutableStateFlow(PluginImportUiState())
    val importState: StateFlow<PluginImportUiState> = _importState.asStateFlow()

    private val _updatingPluginIds = MutableStateFlow<Set<String>>(emptySet())
    val updatingPluginIds: StateFlow<Set<String>> = _updatingPluginIds.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    fun previewLocalScriptUri(uri: Uri) {
        previewLocalPluginBytes(
            readBytes = { readUriBytes(uri) },
            resolveDisplayName = { resolveUriDisplayName(uri) },
        )
    }

    fun previewLocalPluginBytes(
        readBytes: suspend () -> Result<ByteArray>,
        resolveDisplayName: suspend () -> String? = { null },
    ) {
        val manager = pluginManager ?: run {
            _importState.update { it.copy(errorMessage = getString(R.string.plugin_runtime_unavailable, emptyArray())) }
            return
        }
        viewModelScope.launch {
            _importState.value = PluginImportUiState(isLoading = true, origin = PluginImportOrigin.STANDARD)
            val (bytesResult, displayName) = withContext(ioDispatcher) {
                readBytes() to runSuspendCatching { resolveDisplayName() }.getOrNull()
            }
            val rawBytes = bytesResult.getOrElse { err ->
                val message = when (err) {
                    is PluginImportTooLargeException -> getString(R.string.plugin_import_file_too_large, emptyArray())
                    else -> err.message?.takeIf { it.isNotBlank() } ?: getString(R.string.plugin_import_file_read_error, emptyArray())
                }
                _importState.update { it.copy(isLoading = false, errorMessage = message) }
                return@launch
            }
            if (rawBytes.isEmpty()) {
                _importState.update { it.copy(isLoading = false, errorMessage = getString(R.string.plugin_import_file_read_error, emptyArray())) }
                return@launch
            }
            runSuspendCatching { manager.previewPluginFromBytes(rawBytes, displayName, null).getOrThrow() }
                .onSuccess { preview ->
                    _importState.update { it.copy(isLoading = false, pendingPreview = preview, pendingPermissionDiff = null, isPendingUpdate = false, errorMessage = null) }
                }.onFailure { err ->
                    _importState.update { it.copy(isLoading = false, errorMessage = err.message?.takeIf { m -> m.isNotBlank() } ?: getString(R.string.plugin_import_file_read_error, emptyArray())) }
                }
        }
    }

    fun previewScriptUrl(rawUrl: String, origin: PluginImportOrigin = PluginImportOrigin.STANDARD) {
        val manager = pluginManager ?: run {
            _importState.value = PluginImportUiState(origin = origin, errorMessage = getString(R.string.plugin_runtime_unavailable, emptyArray()))
            return
        }
        val cleanedUrl = rawUrl.trim()
        if (cleanedUrl.isEmpty()) return
        viewModelScope.launch {
            _importState.value = PluginImportUiState(isLoading = true, origin = origin)
            runSuspendCatching { manager.previewPluginFromUrl(cleanedUrl).getOrThrow() }
                .onSuccess { preview ->
                    _importState.update { it.copy(isLoading = false, pendingPreview = preview, pendingPermissionDiff = null, isPendingUpdate = false, errorMessage = null) }
                }.onFailure { err ->
                    _importState.update { it.copy(isLoading = false, errorMessage = err.message?.takeIf { m -> m.isNotBlank() } ?: err.javaClass.simpleName) }
                }
        }
    }

    fun confirmPendingImport(
        activateIfFirstSource: Boolean = true,
        onImportOutcome: ((PluginImportOutcome) -> Unit)? = null,
        onImported: (InstalledPlugin) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        val snapshot = _importState.value
        val preview = snapshot.pendingPreview ?: return
        if (snapshot.isConfirmingInstall) return

        viewModelScope.launch {
            _importState.update { it.copy(isConfirmingInstall = true, errorMessage = null) }
            val result = runSuspendCatching {
                if (snapshot.isPendingUpdate) {
                    manager.confirmPluginUpdate(preview).getOrThrow()
                } else {
                    manager.confirmInstallPlugin(preview, PluginInstallOptions(autoCreateInstance = !preview.supportsMultiInstance)).getOrThrow()
                }
            }
            result.onSuccess { importResult ->
                val outcome = handlePrimaryImportCommit(
                    manager = manager,
                    preview = preview,
                    importResult = importResult,
                    isPendingUpdate = snapshot.isPendingUpdate,
                    activateIfFirstSource = activateIfFirstSource,
                )
                _importState.value = PluginImportUiState()
                onImportOutcome?.invoke(outcome)
                onImported(importResult.plugin)
            }.onFailure { err ->
                _importState.update {
                    it.copy(isConfirmingInstall = false, errorMessage = err.message?.takeIf { m -> m.isNotBlank() } ?: err.javaClass.simpleName)
                }
            }
        }
    }

    private suspend fun handlePrimaryImportCommit(
        manager: PluginManager,
        preview: PluginPreviewInfo,
        importResult: PluginImportResult,
        isPendingUpdate: Boolean,
        activateIfFirstSource: Boolean,
    ): PluginImportOutcome {
        val installed = importResult.plugin
        if (installed.kind != PluginKind.PRIMARY) return PluginImportOutcome(plugin = installed)
        if (!isPendingUpdate && preview.supportsMultiInstance) {
            if (importResult.createdInstance && installed.instanceId?.startsWith("inst_") == true && !installed.authState.loggedIn && !importResult.replacedExisting) {
                runSuspendCatching { manager.deleteInstance(installed.pluginId) }
                detachPluginServerIfPresent(installed.serverId)
            }
            val pkg = importResult.installedPackage
                ?: installedPackages.value.firstOrNull { it.packageId == installed.packageId }
                ?: buildFallbackMultiInstancePackage(installed, preview)
            return PluginImportOutcome(plugin = installed, multiInstancePackage = pkg, requiresSetup = true, preferredSetupTab = installed.preferredSetupTab())
        }
        if (!installed.enabled) return PluginImportOutcome(plugin = installed)
        val needsSetup = !isPendingUpdate && installed.requiresMandatorySetupBeforeActivation()
        val hasActive = runSuspendCatching { serverRepository.activeServer.first() != null }.getOrDefault(false)
        val shouldActivate = !isPendingUpdate && !needsSetup && activateIfFirstSource && !hasActive
        if (shouldActivate) sessionCoordinator.prepareSwitch(installed.serverId)
        runSuspendCatching { serverRepository.savePluginServer(installed.serverId, installed.name, activateImmediately = shouldActivate) }
        return PluginImportOutcome(plugin = installed, requiresSetup = needsSetup, preferredSetupTab = if (needsSetup) installed.preferredSetupTab() else null)
    }

    fun activatePluginServer(plugin: InstalledPlugin) {
        if (!plugin.isPrimarySource || !plugin.enabled) return
        viewModelScope.launch {
            sessionCoordinator.prepareSwitch(plugin.serverId)
            runSuspendCatching {
                serverRepository.savePluginServer(plugin.serverId, plugin.name, activateImmediately = true)
            }
        }
    }

    fun dismissImportPreview() {
        _importState.value = PluginImportUiState()
    }

    fun clearImportError() {
        _importState.update { it.copy(errorMessage = null) }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean, onError: (String) -> Unit = {}) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val target = installedPlugins.value.firstOrNull { it.pluginId == pluginId }
            runSuspendCatching { manager.setPluginEnabled(pluginId, enabled).getOrThrow() }
                .onSuccess {
                    if (target != null && target.isPrimarySource) {
                        if (enabled) {
                            runSuspendCatching { serverRepository.savePluginServer(target.serverId, target.name, activateImmediately = false) }
                        } else {
                            detachPluginServerIfPresent(target.serverId)
                        }
                    }
                }.onFailure { err -> err.message?.takeIf { it.isNotBlank() }?.let(onError) }
        }
    }

    fun checkPluginUpdateFromUrl(pluginId: String, onResult: (Result<PluginUpdateResult>) -> Unit = {}) {
        val manager = pluginManager ?: return
        if (pluginId in _updatingPluginIds.value) return
        viewModelScope.launch {
            _updatingPluginIds.update { it + pluginId }
            try {
                val res = runSuspendCatching { manager.checkPluginUpdateFromUrl(pluginId).getOrThrow() }
                res.onSuccess { updateResult ->
                    when (updateResult) {
                        is PluginUpdateResult.Updated -> {
                            val updated = updateResult.plugin
                            if (updated.isPrimarySource && updated.enabled) {
                                runSuspendCatching { serverRepository.savePluginServer(updated.serverId, updated.name, activateImmediately = false) }
                            }
                        }
                        is PluginUpdateResult.RequiresConfirmation -> {
                            _importState.value = PluginImportUiState(
                                pendingPreview = updateResult.preview,
                                pendingPermissionDiff = updateResult.diff,
                                isPendingUpdate = true,
                                origin = PluginImportOrigin.STANDARD,
                            )
                        }
                        PluginUpdateResult.UpToDate -> Unit
                    }
                }
                onResult(res)
            } finally { _updatingPluginIds.update { it - pluginId } }
        }
    }

    fun checkPluginUpdates(force: Boolean = false, onCompleted: ((List<PluginUpdateAvailability>) -> Unit)? = null) {
        val manager = pluginManager ?: return
        if (_isCheckingUpdates.value) return
        viewModelScope.launch {
            _isCheckingUpdates.value = true
            try {
                onCompleted?.invoke(runSuspendCatching { manager.checkPluginUpdates(force = force) }.getOrDefault(emptyList()))
            } finally { _isCheckingUpdates.value = false }
        }
    }

    fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?, onDone: (Result<Unit>) -> Unit = {}) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            onDone(runSuspendCatching { manager.attachEnhancer(primaryPluginId, enhancerPluginId).getOrThrow() })
        }
    }

    fun createPluginInstance(
        packageId: String,
        instanceName: String,
        activateIfFirstSource: Boolean = true,
        onCreated: (InstalledPlugin) -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val res = runSuspendCatching {
                manager.createInstance(packageId = packageId, instanceName = instanceName.trim()).getOrThrow()
            }
            res.onSuccess { created ->
                if (created.isPrimarySource && created.enabled) {
                    val hasActive = runSuspendCatching { serverRepository.activeServer.first() != null }.getOrDefault(false)
                    val shouldActivate = activateIfFirstSource && !hasActive
                    if (shouldActivate) sessionCoordinator.prepareSwitch(created.serverId)
                    runSuspendCatching {
                        serverRepository.savePluginServer(created.serverId, created.name, activateImmediately = shouldActivate)
                    }
                }
                onCreated(created)
            }.onFailure { err ->
                onError(err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName)
            }
        }
    }

    fun renamePluginInstance(
        instanceScopeKey: String,
        newName: String,
        onRenamed: (InstalledPlugin) -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val res = runSuspendCatching { manager.renameInstance(instanceScopeKey, newName.trim()).getOrThrow() }
            res.onSuccess { renamed ->
                if (renamed.isPrimarySource && renamed.enabled) {
                    runSuspendCatching { serverRepository.savePluginServer(renamed.serverId, renamed.name, activateImmediately = false) }
                }
                onRenamed(renamed)
            }.onFailure { err ->
                onError(err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName)
            }
        }
    }

    fun deletePluginInstance(
        instanceScopeKey: String,
        onCompleted: () -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val target = installedPlugins.value.firstOrNull { it.pluginId == instanceScopeKey }
            val serverId = target?.serverId ?: ServerId.forPlugin(instanceScopeKey)
            if (target?.isPrimarySource != false) detachPluginServerIfPresent(serverId)
            val res = runSuspendCatching { manager.deleteInstance(instanceScopeKey).getOrThrow() }
            res.onSuccess {
                clearAllCachesForServer(manager, serverId)
                onCompleted()
            }.onFailure { err ->
                err.message?.takeIf { it.isNotBlank() }?.let(onError)
            }
        }
    }

    fun uninstallPluginPackage(
        packageId: String,
        onCompleted: () -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val targets = installedPlugins.value.filter { it.packageId == packageId }
            val serverIds = targets.map { it.serverId }.ifEmpty { listOf(ServerId.forPlugin(packageId)) }
            serverIds.forEach { detachPluginServerIfPresent(it) }
            val res = runSuspendCatching { manager.uninstallPackage(packageId).getOrThrow() }
            res.onSuccess {
                serverIds.forEach { clearAllCachesForServer(manager, it) }
                onCompleted()
            }.onFailure { err ->
                err.message?.takeIf { it.isNotBlank() }?.let(onError)
            }
        }
    }

    fun uninstallPlugin(
        pluginId: String,
        onCompleted: () -> Unit = {},
        onError: (String) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val target = installedPlugins.value.firstOrNull { it.pluginId == pluginId }
            val serverId = target?.serverId ?: ServerId.forPlugin(pluginId)
            if (target?.isPrimarySource != false) detachPluginServerIfPresent(serverId)
            val res = runSuspendCatching { manager.uninstallPlugin(pluginId).getOrThrow() }
            res.onSuccess {
                clearAllCachesForServer(manager, serverId)
                onCompleted()
            }.onFailure { err ->
                err.message?.takeIf { it.isNotBlank() }?.let(onError)
            }
        }
    }

    private suspend fun clearAllCachesForServer(manager: PluginManager, serverId: ServerId) = withContext(ioDispatcher) {
        runSuspendCatching { libraryRepository.clearServerData(serverId) }
        runSuspendCatching { clearStreamCacheForServer(serverId) }
        runSuspendCatching { clearEncryptedSegmentCacheForServer(serverId) }
        runSuspendCatching { clearCoverCacheForServer(serverId) }
        runSuspendCatching { clearOtherCacheForServer(serverId) }
        runSuspendCatching { manager.clearSnapshotCache(serverId) }
        runSuspendCatching { clearImageMemoryCache() }
    }

    private suspend fun detachPluginServerIfPresent(serverId: ServerId) {
        val allServers = runSuspendCatching { serverRepository.servers.first() }
            .getOrDefault(persistentListOf())
        if (allServers.none { it.id == serverId }) return
        val activeId = runSuspendCatching { serverRepository.activeServer.first()?.id }.getOrNull()
        if (activeId == serverId) {
            val fallback = allServers.firstOrNull { it.id != serverId }?.id
            sessionCoordinator.prepareSwitch(fallback)
        }
        runSuspendCatching { serverRepository.deleteServer(serverId) }
    }

    suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.startQrLogin(pluginId)
    }

    suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.pollQrLogin(pluginId, key)
    }

    suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata? = null,
    ): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.submitWebAuthCookies(pluginId, cookiesByDomain, rawCookieHeader, sessionMetadata)
    }

    suspend fun getUserVariables(pluginId: String): Map<String, String> =
        pluginManager?.getUserVariables(pluginId).orEmpty()

    suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.saveUserVariables(pluginId, values).also { res ->
            if (res.isSuccess) runSuspendCatching { clearEncryptedSegmentCacheForServer(ServerId.forPlugin(pluginId)) }
        }
    }

    suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.refreshAuthStatus(pluginId)
    }

    suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.logoutPlugin(pluginId).also {
            runSuspendCatching { clearEncryptedSegmentCacheForServer(ServerId.forPlugin(pluginId)) }
        }
    }

    suspend fun getDiagnosticLogCount(pluginId: String? = null): Int = withContext(ioDispatcher) { diagnosticLogger?.entryCount(pluginId) ?: 0 }

    suspend fun buildDiagnosticReport(pluginId: String? = null): String = withContext(ioDispatcher) {
        PluginDiagnosticLogExporter.buildReportText(pluginManager = pluginManager, diagnosticLogger = diagnosticLogger, targetPluginId = pluginId)
    }

    suspend fun clearDiagnosticLogs(pluginId: String? = null) = withContext(ioDispatcher) { diagnosticLogger?.clear(pluginId) }

    fun suggestedDiagnosticFileName(pluginId: String? = null): String = PluginDiagnosticLogExporter.suggestedFileName(pluginId)

    internal class PluginImportTooLargeException :
        IllegalArgumentException("Plugin file exceeds max size")

    companion object {
        internal const val MAX_PLUGIN_IMPORT_BYTES: Int = 9 * 512 * 1024 // 4.5 MiB
    }
}
