package com.amplayer.navidrome.ui.plugin

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackCacheController
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.util.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.util.Optional
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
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
    private val clearCoverCacheForServer: (ServerId) -> Long = { 0L },
    private val clearOtherCacheForServer: suspend (ServerId) -> Long = { 0L },
    private val clearImageMemoryCache: () -> Unit = {},
    private val resolveUriDisplayName: suspend (Uri) -> String? = { null },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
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
        readUriBytes = { uri -> readPluginBytesSafely(context, uri) },
        getString = { resId, args -> context.getString(resId, *args) },
        clearStreamCacheForServer = playbackCacheController::clearStreamCacheForServer,
        clearCoverCacheForServer = coverArtworkCache::clearForServer,
        clearOtherCacheForServer = { serverId -> otherCacheRepository.clearRemoteOtherCache(serverId) },
        clearImageMemoryCache = { clearCoilMemoryCache(context) },
        resolveUriDisplayName = { uri -> resolveDocumentDisplayName(context, uri) },
    )

    val isPluginRuntimeAvailable: Boolean
        get() = pluginManager != null

    val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
        (pluginManager?.installedPlugins ?: flowOf(persistentListOf()))
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = pluginManager?.installedPlugins?.value ?: persistentListOf(),
            )

    val primaryPlugins: StateFlow<ImmutableList<InstalledPlugin>> = installedPlugins
        .map { list -> list.filter { it.isPrimarySource }.toImmutableList() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = persistentListOf(),
        )

    val enhancerPlugins: StateFlow<ImmutableList<InstalledPlugin>> = installedPlugins
        .map { list -> list.filter { it.isLxEnhancer }.toImmutableList() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = persistentListOf(),
        )

    private val _importState = MutableStateFlow(PluginImportUiState())
    val importState: StateFlow<PluginImportUiState> = _importState.asStateFlow()

    private val _updatingPluginIds = MutableStateFlow<Set<String>>(emptySet())
    val updatingPluginIds: StateFlow<Set<String>> = _updatingPluginIds.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    init {
        if (pluginManager != null) {
            viewModelScope.launch {
                pluginManager.installedPlugins.collect { plugins ->
                    reconcileEnabledPrimaryPlugins(plugins)
                }
            }
        }
    }

    private suspend fun reconcileEnabledPrimaryPlugins(plugins: List<InstalledPlugin>) {
        val currentServers = runCatchingCancellable { serverRepository.servers.first() }
            .getOrDefault(persistentListOf())
        val existingById = currentServers.associateBy { it.id }
        for (plugin in plugins) {
            if (!plugin.isPrimarySource || !plugin.enabled) continue
            val existing = existingById[plugin.serverId]
            if (existing == null || existing.name != plugin.name) {
                runCatchingCancellable {
                    serverRepository.savePluginServer(
                        serverId = plugin.serverId,
                        name = plugin.name,
                        activateImmediately = false,
                    )
                }
            }
        }
    }

    fun previewLocalScriptUri(uri: Uri) {
        previewLocalPluginBytes(
            readBytes = { readUriBytes(uri) },
            resolveDisplayName = { resolveUriDisplayName(uri) },
        )
    }

    internal fun previewLocalPluginBytes(
        readBytes: suspend () -> Result<ByteArray>,
        resolveDisplayName: suspend () -> String? = { null },
    ) {
        val manager = pluginManager
        if (manager == null) {
            _importState.update { it.copy(errorMessage = "插件运行时不可用") }
            return
        }
        viewModelScope.launch {
            _importState.value = PluginImportUiState(
                isLoading = true,
                origin = PluginImportOrigin.STANDARD,
            )
            val (bytesResult, displayName) = withContext(ioDispatcher) {
                readBytes() to runCatchingCancellable { resolveDisplayName() }.getOrNull()
            }
            val rawBytes = bytesResult.getOrElse { err ->
                val message = when (err) {
                    is PluginImportTooLargeException -> getString(R.string.plugin_import_file_too_large, emptyArray())
                    else -> err.message?.takeIf { it.isNotBlank() }
                        ?: getString(R.string.plugin_import_file_read_error, emptyArray())
                }
                _importState.update { it.copy(isLoading = false, errorMessage = message) }
                return@launch
            }

            if (rawBytes.isEmpty()) {
                _importState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = getString(R.string.plugin_import_file_read_error, emptyArray()),
                    )
                }
                return@launch
            }

            val previewResult = runCatchingCancellable {
                manager.previewPluginFromBytes(
                    bytes = rawBytes,
                    fileName = displayName,
                    srcUrl = null,
                ).getOrThrow()
            }
            previewResult.onSuccess { preview ->
                _importState.update {
                    it.copy(
                        isLoading = false,
                        pendingPreview = preview,
                        pendingPermissionDiff = null,
                        isPendingUpdate = false,
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _importState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message?.takeIf { m -> m.isNotBlank() }
                            ?: getString(R.string.plugin_import_file_read_error, emptyArray()),
                    )
                }
            }
        }
    }

    fun previewScriptUrl(
        rawUrl: String,
        origin: PluginImportOrigin = PluginImportOrigin.STANDARD,
    ) {
        val manager = pluginManager
        if (manager == null) {
            _importState.value = PluginImportUiState(
                origin = origin,
                errorMessage = "插件运行时不可用",
            )
            return
        }
        val cleanedUrl = rawUrl.trim()
        if (cleanedUrl.isEmpty()) return
        viewModelScope.launch {
            _importState.value = PluginImportUiState(
                isLoading = true,
                origin = origin,
            )
            val previewResult = runCatchingCancellable {
                manager.previewPluginFromUrl(cleanedUrl).getOrThrow()
            }
            previewResult.onSuccess { preview ->
                _importState.update {
                    it.copy(
                        isLoading = false,
                        pendingPreview = preview,
                        pendingPermissionDiff = null,
                        isPendingUpdate = false,
                        errorMessage = null,
                    )
                }
            }.onFailure { err ->
                _importState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message?.takeIf { m -> m.isNotBlank() }
                            ?: err.javaClass.simpleName,
                    )
                }
            }
        }
    }

    fun confirmPendingImport(
        activateIfFirstSource: Boolean = true,
        onImported: (InstalledPlugin) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        val snapshot = _importState.value
        val preview = snapshot.pendingPreview ?: return
        if (snapshot.isConfirmingInstall) return

        viewModelScope.launch {
            _importState.update { it.copy(isConfirmingInstall = true, errorMessage = null) }
            val result = runCatchingCancellable {
                if (snapshot.isPendingUpdate) {
                    manager.confirmPluginUpdate(preview).getOrThrow()
                } else {
                    manager.confirmInstallPlugin(preview).getOrThrow()
                }
            }
            result.onSuccess { importResult ->
                val installed = importResult.plugin
                if (installed.kind == PluginKind.PRIMARY && installed.enabled) {
                    val hasActive = runCatchingCancellable {
                        serverRepository.activeServer.first() != null
                    }.getOrDefault(false)
                    val shouldActivate = !snapshot.isPendingUpdate && activateIfFirstSource && !hasActive
                    if (shouldActivate) {
                        sessionCoordinator.prepareSwitch(installed.serverId)
                    }
                    runCatchingCancellable {
                        serverRepository.savePluginServer(
                            serverId = installed.serverId,
                            name = installed.name,
                            activateImmediately = shouldActivate,
                        )
                    }
                }
                _importState.value = PluginImportUiState()
                onImported(installed)
            }.onFailure { err ->
                _importState.update {
                    it.copy(
                        isConfirmingInstall = false,
                        errorMessage = err.message?.takeIf { m -> m.isNotBlank() }
                            ?: err.javaClass.simpleName,
                    )
                }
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
            val result = runCatchingCancellable {
                manager.setPluginEnabled(pluginId, enabled).getOrThrow()
            }
            result.onSuccess {
                if (target != null && target.isPrimarySource) {
                    if (enabled) {
                        runCatchingCancellable {
                            serverRepository.savePluginServer(
                                serverId = target.serverId,
                                name = target.name,
                                activateImmediately = false,
                            )
                        }
                    } else {
                        detachPluginServerIfPresent(target.serverId)
                    }
                }
            }.onFailure { err ->
                err.message?.takeIf { it.isNotBlank() }?.let(onError)
            }
        }
    }

    fun checkPluginUpdateFromUrl(
        pluginId: String,
        onResult: (Result<PluginUpdateResult>) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        if (pluginId in _updatingPluginIds.value) return
        viewModelScope.launch {
            _updatingPluginIds.update { it + pluginId }
            try {
                val res = runCatchingCancellable {
                    manager.checkPluginUpdateFromUrl(pluginId).getOrThrow()
                }
                res.onSuccess { updateResult ->
                    when (updateResult) {
                        is PluginUpdateResult.Updated -> {
                            val updated = updateResult.plugin
                            if (updated.isPrimarySource && updated.enabled) {
                                runCatchingCancellable {
                                    serverRepository.savePluginServer(
                                        serverId = updated.serverId,
                                        name = updated.name,
                                        activateImmediately = false,
                                    )
                                }
                            }
                        }

                        is PluginUpdateResult.RequiresConfirmation -> {
                            _importState.value = PluginImportUiState(
                                isLoading = false,
                                pendingPreview = updateResult.preview,
                                pendingPermissionDiff = updateResult.diff,
                                isPendingUpdate = true,
                                origin = PluginImportOrigin.STANDARD,
                                errorMessage = null,
                                isConfirmingInstall = false,
                            )
                        }

                        PluginUpdateResult.UpToDate -> Unit
                    }
                }
                onResult(res)
            } finally {
                _updatingPluginIds.update { it - pluginId }
            }
        }
    }

    fun checkPluginUpdates(
        force: Boolean = false,
        onCompleted: ((List<PluginUpdateAvailability>) -> Unit)? = null,
    ) {
        val manager = pluginManager ?: return
        if (_isCheckingUpdates.value) return
        viewModelScope.launch {
            _isCheckingUpdates.value = true
            try {
                val results = runCatchingCancellable {
                    manager.checkPluginUpdates(force = force)
                }.getOrDefault(emptyList())
                onCompleted?.invoke(results)
            } finally {
                _isCheckingUpdates.value = false
            }
        }
    }

    fun updatePluginFromUrl(
        pluginId: String,
        onResult: (Result<PluginImportResult>) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        if (pluginId in _updatingPluginIds.value) return
        viewModelScope.launch {
            _updatingPluginIds.update { it + pluginId }
            try {
                val res = runCatchingCancellable {
                    manager.updatePluginFromUrl(pluginId).getOrThrow()
                }
                res.onSuccess { updated ->
                    if (updated.plugin.isPrimarySource && updated.plugin.enabled) {
                        runCatchingCancellable {
                            serverRepository.savePluginServer(
                                serverId = updated.plugin.serverId,
                                name = updated.plugin.name,
                                activateImmediately = false,
                            )
                        }
                    }
                }
                onResult(res)
            } finally {
                _updatingPluginIds.update { it - pluginId }
            }
        }
    }

    fun attachEnhancer(
        primaryPluginId: String,
        enhancerPluginId: String?,
        onDone: (Result<Unit>) -> Unit = {},
    ) {
        val manager = pluginManager ?: return
        viewModelScope.launch {
            val res = runCatchingCancellable {
                manager.attachEnhancer(primaryPluginId, enhancerPluginId).getOrThrow()
            }
            onDone(res)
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
            if (target?.isPrimarySource != false) {
                detachPluginServerIfPresent(serverId)
            }
            val res = runCatchingCancellable {
                manager.uninstallPlugin(pluginId).getOrThrow()
            }
            res.onSuccess {
                withContext(Dispatchers.IO) {
                    runCatchingCancellable { libraryRepository.clearServerData(serverId) }
                    runCatchingCancellable { clearStreamCacheForServer(serverId) }
                    runCatchingCancellable { clearCoverCacheForServer(serverId) }
                    runCatchingCancellable { clearOtherCacheForServer(serverId) }
                    runCatchingCancellable { manager.clearSnapshotCache(serverId) }
                    runCatchingCancellable { clearImageMemoryCache() }
                }
                onCompleted()
            }.onFailure { err ->
                err.message?.takeIf { it.isNotBlank() }?.let(onError)
            }
        }
    }

    private suspend fun detachPluginServerIfPresent(serverId: ServerId) {
        val allServers = runCatchingCancellable { serverRepository.servers.first() }
            .getOrDefault(persistentListOf())
        if (allServers.none { it.id == serverId }) return
        val activeId = runCatchingCancellable { serverRepository.activeServer.first()?.id }.getOrNull()
        if (activeId == serverId) {
            val fallback = allServers.firstOrNull { it.id != serverId }?.id
            sessionCoordinator.prepareSwitch(fallback)
        }
        runCatchingCancellable { serverRepository.deleteServer(serverId) }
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
    ): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.submitWebAuthCookies(pluginId, cookiesByDomain, rawCookieHeader)
    }

    suspend fun getUserVariables(pluginId: String): Map<String, String> =
        pluginManager?.getUserVariables(pluginId).orEmpty()

    suspend fun saveUserVariables(
        pluginId: String,
        values: Map<String, String>,
    ): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.saveUserVariables(pluginId, values)
    }

    suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.refreshAuthStatus(pluginId)
    }

    suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> {
        val manager = pluginManager ?: return Result.failure(IllegalStateException("Plugin runtime unavailable"))
        return manager.logoutPlugin(pluginId)
    }

    internal class PluginImportTooLargeException :
        IllegalArgumentException("Plugin file exceeds max size")

    companion object {
        internal const val MAX_PLUGIN_IMPORT_BYTES: Int = 9 * 512 * 1024 // 4.5 MiB

        private fun clearCoilMemoryCache(context: Context) {
            runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
        }

        private fun readPluginBytesSafely(context: Context, uri: Uri): Result<ByteArray> = runCatching {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Unable to open selected document")
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    if (out.size() + read > MAX_PLUGIN_IMPORT_BYTES) {
                        throw PluginImportTooLargeException()
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        }

        private fun resolveDocumentDisplayName(context: Context, uri: Uri): String? {
            val queried = runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx)?.trim()?.takeIf { it.isNotEmpty() } else null
                    } else {
                        null
                    }
                }
            }.getOrNull()
            return queried ?: uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }
}
