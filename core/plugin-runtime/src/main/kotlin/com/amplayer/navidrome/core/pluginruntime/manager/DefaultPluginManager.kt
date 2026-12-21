package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Facade implementing [PluginManager], [SourceRegistry], [StreamUrlResolver], [ArtworkUrlResolver],
 * [PluginLyricsResolver], [PluginOutboundUrlGuard], and [PluginDrmLicenseResolver], delegating
 * storage, registry migration, remote updates, stream single-flight coordination, and source
 * execution to focused collaborators.
 */
class DefaultPluginManager(
    private val fileStore: PluginEncryptedFileStore,
    private val jsEngine: PluginJsEngine,
    private val httpProxy: PluginHttpProxy,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val lxEnhancerAdapter: LxEnhancerAdapter,
    private val authCoordinator: PluginAuthCoordinator,
    private val snapshotCacheStore: PluginSnapshotCacheStore? = null,
    private val encryptedStorage: PluginEncryptedStorage? = null,
    initialUninstallCleanupListeners: Set<PluginUninstallCleanupListener> = emptySet(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) : PluginManager,
    SourceRegistry,
    StreamUrlResolver,
    ArtworkUrlResolver,
    PluginLyricsResolver,
    PluginOutboundUrlGuard,
    PluginDrmLicenseResolver {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sourcesByServerId = ConcurrentHashMap<ServerId, MusicSource>()
    private val uninstallCleanupListeners = CopyOnWriteArraySet<PluginUninstallCleanupListener>()

    private val _authRevision = MutableStateFlow(0L)
    override val authRevision: StateFlow<Long> = _authRevision.asStateFlow()

    private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf())
    override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

    private val packageStorage = PluginPackageStorage(fileStore = fileStore, json = json)

    private val registryStore = PluginRegistryStore(
        fileStore = fileStore,
        packageStorage = packageStorage,
        authCoordinator = authCoordinator,
        musicFreeAdapter = musicFreeAdapter,
        httpProxy = httpProxy,
        migrationScope = flightScope,
        json = json,
        clockMs = clockMs,
        onSourcesPublishedLocked = ::rebuildPublishedSourcesLocked,
    )

    private val streamCoordinator = PluginStreamAndLyricsCoordinator(
        sourceLookup = sourcesByServerId::get,
        pluginRecordLookup = { pluginId -> registryStore.recordsSnapshot[pluginId] },
        musicFreeAdapter = musicFreeAdapter,
        flightScope = flightScope,
        clockMs = clockMs,
        deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider,
        diagnosticLogger = diagnosticLogger,
        authGenerationProvider = { _authRevision.value },
        accountScopeProvider = { serverId -> resolveScope(serverId)?.second ?: "anon" },
        userVariablesProvider = authCoordinator::getUserVariables,
        storageLookup = { pluginId, key -> encryptedStorage?.getString(pluginId, key) },
    )

    private val remoteUpdater = PluginRemoteUpdater(
        registryStore = registryStore,
        packageStorage = packageStorage,
        httpProxy = httpProxy,
        musicFreeAdapter = musicFreeAdapter,
        clockMs = clockMs,
        previewFromBytes = ::previewPluginFromBytes,
        confirmInstall = ::confirmInstallPlugin,
    )

    override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>>
        get() = registryStore.installedPlugins

    init {
        if (initialUninstallCleanupListeners.isNotEmpty()) uninstallCleanupListeners.addAll(initialUninstallCleanupListeners)
        registryStore.loadFromDisk()
    }

    internal suspend fun awaitRegistryMigration() = registryStore.awaitRegistryMigration()

    internal val cachedCodeBundleCountForTest: Int
        get() = packageStorage.cachedBundleCount

    internal fun isCodeBundleCachedForTest(pluginId: String): Boolean =
        packageStorage.isBundleCached(pluginId)

    override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
        streamCoordinator.networkPolicyFor(serverId)

    override fun resolveDeclarativeHeaders(
        serverId: ServerId?,
        targetUrl: String,
        kind: PluginRequestHeaderKind,
    ): Map<String, String> = streamCoordinator.resolveDeclarativeHeaders(serverId, targetUrl, kind)

    override suspend fun refreshLocalizedMetadata() {
        registryStore.refreshLocalizedMetadata()
        snapshotCacheStore?.clearHomeFeedSnapshots()
        _authRevision.value = _authRevision.value + 1L
    }

    override fun trimMemory(keepActivePluginId: String?) {
        val keepIds = if (keepActivePluginId != null) {
            val attachedEnhancerId = registryStore.recordsSnapshot[keepActivePluginId]?.attachedEnhancerId
            setOfNotNull(keepActivePluginId, attachedEnhancerId)
        } else {
            emptySet()
        }
        packageStorage.trimMemory(keepIds)
        snapshotCacheStore?.trimMemory(keepActivePluginId)
    }

    override fun deviceAudioCapabilities(): DeviceAudioCapabilities =
        deviceAudioCapabilitiesProvider()

    // ==================== PluginManager ====================

    override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
        runSuspendCatching {
            val existingIds = registryStore.withLock { registryStore.recordsById.keys.toSet() }
            musicFreeAdapter.inspectScript(sourceCode, srcUrl, existingIds)
        }.onFailure { err ->
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.LIFECYCLE,
                pluginId = null,
                event = "preview_source_failed",
                message = "Plugin script preview failed: ${err.message ?: err.javaClass.simpleName}",
                detail = srcUrl?.let { "srcUrl=${PluginDiagnosticRedactor.redactUrl(it)}" },
            )
        }

    override suspend fun previewPluginFromBytes(
        bytes: ByteArray,
        fileName: String?,
        srcUrl: String?,
    ): Result<PluginPreviewInfo> = runSuspendCatching {
        require(bytes.isNotEmpty()) { "Plugin file is empty" }
        val lowerName = fileName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val treatAsZip = PluginZipExtractor.isZipBytes(bytes) ||
            lowerName.endsWith(".zip") ||
            lowerName.endsWith(".wlxplugin")
        if (treatAsZip) {
            val extracted = PluginZipExtractor.extractFromZipBytes(bytes)
            val existingIds = registryStore.withLock { registryStore.recordsById.keys.toSet() }
            musicFreeAdapter.inspectPackage(pkg = extracted, srcUrl = srcUrl, existingPluginIds = existingIds)
        } else {
            require(bytes.none { it == 0.toByte() }) {
                "Unsupported binary file; import a .zip/.wlxplugin package or a UTF-8 .js script"
            }
            previewPluginFromSource(bytes.toString(Charsets.UTF_8), srcUrl).getOrThrow()
        }
    }.onFailure { err ->
        diagnosticLogger.log(
            level = PluginLogLevel.ERROR,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = null,
            event = "preview_bytes_failed",
            message = "Plugin package preview failed (${fileName ?: "unknown"}): ${err.message ?: err.javaClass.simpleName}",
        )
    }

    override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
        remoteUpdater.previewPluginFromUrl(url).onFailure { err ->
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.LIFECYCLE,
                pluginId = null,
                event = "preview_url_failed",
                message = "Remote plugin preview failed: ${err.message ?: err.javaClass.simpleName}",
                detail = "url=${PluginDiagnosticRedactor.redactUrl(url)}",
            )
        }

    override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = runSuspendCatching {
        registryStore.installConfirmed(preview) { serverId ->
            streamCoordinator.invalidateStreamsForServer(serverId)
            streamCoordinator.cancelFlightsForServer(serverId)
        }
    }.onSuccess { result ->
        val p = result.plugin
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = p.pluginId,
            event = if (result.replacedExisting) "plugin_upgraded" else "plugin_installed",
            message = "${if (result.replacedExisting) "Upgraded" else "Installed"} '${p.name}' v${p.version ?: "unknown"} (${p.packageFormat.name}, files=${p.packageFileCount})",
            detail = "kind=${p.kind.name} minHost=${p.minHostVersion ?: "none"} domains=${p.declaredDomains.size}",
        )
    }.onFailure { err ->
        diagnosticLogger.log(
            level = PluginLogLevel.ERROR,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = preview.pluginId,
            event = "plugin_install_failed",
            message = "Failed to install '${preview.name}': ${err.message ?: err.javaClass.simpleName}",
        )
    }

    override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
        remoteUpdater.updatePluginFromUrl(pluginId).onFailure { err ->
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.LIFECYCLE,
                pluginId = pluginId,
                event = "plugin_update_failed",
                message = "Remote plugin update failed: ${err.message ?: err.javaClass.simpleName}",
            )
        }

    override suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> =
        remoteUpdater.checkPluginUpdateFromUrl(pluginId).onSuccess { outcome ->
            diagnosticLogger.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.LIFECYCLE,
                pluginId = pluginId,
                event = "plugin_update_check",
                message = "Remote update check outcome=${outcome::class.java.simpleName}",
            )
        }.onFailure { err ->
            diagnosticLogger.log(
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.LIFECYCLE,
                pluginId = pluginId,
                event = "plugin_update_check_failed",
                message = "Remote update check failed: ${err.message ?: err.javaClass.simpleName}",
            )
        }

    override suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> =
        remoteUpdater.confirmPluginUpdate(preview)

    override suspend fun checkPluginUpdates(force: Boolean): List<PluginUpdateAvailability> =
        remoteUpdater.checkPluginUpdates(force)

    override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = runSuspendCatching {
        registryStore.setEnabled(pluginId, enabled) { serverId ->
            jsEngine.cancelPluginTasks(pluginId)
            streamCoordinator.invalidateStreamsForServer(serverId)
            streamCoordinator.cancelFlightsForServer(serverId)
        }
    }.onSuccess {
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = pluginId,
            event = "plugin_enabled_changed",
            message = "Plugin enabled=$enabled",
        )
    }

    override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = runSuspendCatching {
        val removedServerId = registryStore.removePlugin(pluginId) { removed ->
            jsEngine.cancelPluginTasks(pluginId)
            httpProxy.removePluginPolicy(pluginId)
            httpProxy.removePluginNetworkPolicy(pluginId)
            streamCoordinator.invalidateStreamsForServer(removed.serverId)
            streamCoordinator.cancelFlightsForServer(removed.serverId)
            authCoordinator.clearAllAuthData(pluginId)
            encryptedStorage?.clear(pluginId)
            fileStore.deletePluginDirectory(pluginId)
            snapshotCacheStore?.clearPlugin(pluginId)
        }
        if (removedServerId != null) {
            for (listener in uninstallCleanupListeners) {
                runSuspendCatching { listener.onPluginUninstalled(pluginId, removedServerId) }
            }
        }
    }.onSuccess {
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = pluginId,
            event = "plugin_uninstalled",
            message = "Plugin uninstalled and local state cleared",
        )
    }

    override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = runSuspendCatching {
        registryStore.attachEnhancer(primaryPluginId, enhancerPluginId, streamCoordinator::invalidateStreamsForServer)
    }.onSuccess {
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.LIFECYCLE,
            pluginId = primaryPluginId,
            event = "enhancer_attached",
            message = "Attached enhancer=${enhancerPluginId ?: "none"}",
        )
    }

    override suspend fun getUserVariables(pluginId: String): Map<String, String> =
        authCoordinator.getUserVariables(pluginId)

    override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
        runSuspendCatching {
            val (plugin, bundle) = requirePluginAndBundle(pluginId)
            val previousVars = authCoordinator.getUserVariables(pluginId)
            val previousScope = PluginSnapshotCacheStore.accountScopeKey(plugin.authState)
            val state = authCoordinator.saveUserVariables(pluginId, bundle.entryCode, plugin.authSpec, values, bundle)
            val nextScope = PluginSnapshotCacheStore.accountScopeKey(state)
            if (previousVars != authCoordinator.getUserVariables(pluginId) || previousScope != nextScope) {
                snapshotCacheStore?.clearScope(pluginId, previousScope)
                if (nextScope != previousScope) snapshotCacheStore?.clearScope(pluginId, nextScope)
            }
            streamCoordinator.invalidateStreamsForServer(plugin.serverId)
            streamCoordinator.cancelFlightsForServer(plugin.serverId)
            updateAuthState(pluginId, state, forceBumpRevision = true)
            state
        }

    override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        require(plugin.authSpec.hasQrAuth) { "Plugin '${plugin.name}' does not support QR login" }
        authCoordinator.startQrLogin(pluginId, bundle.entryCode, codeBundle = bundle)
    }

    override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val (pollResult, updatedState) = authCoordinator.pollQrLogin(pluginId, bundle.entryCode, plugin.authSpec, key, bundle)
        if (updatedState != null) {
            streamCoordinator.invalidateStreamsForServer(plugin.serverId)
            streamCoordinator.cancelFlightsForServer(plugin.serverId)
            updateAuthState(pluginId, updatedState, forceBumpRevision = pollResult.status == PluginQrStatus.AUTHORIZED)
        }
        pollResult
    }

    override suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
    ): Result<PluginAuthState> = submitWebAuthCookies(
        pluginId = pluginId,
        cookiesByDomain = cookiesByDomain,
        rawCookieHeader = rawCookieHeader,
        sessionMetadata = null,
    )

    override suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata?,
    ): Result<PluginAuthState> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val previousScope = PluginSnapshotCacheStore.accountScopeKey(plugin.authState)
        val effectiveUa = sessionMetadata?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
            ?: plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveLang = sessionMetadata?.acceptLanguage?.trim()?.takeIf { it.isNotEmpty() }
        httpProxy.updatePluginSessionIdentity(
            pluginId = pluginId,
            userAgent = effectiveUa,
            acceptLanguage = effectiveLang,
        )
        val state = authCoordinator.submitWebAuthCookies(
            pluginId = pluginId,
            scriptCode = bundle.entryCode,
            authSpec = plugin.authSpec,
            cookiesByDomain = cookiesByDomain,
            rawCookieHeader = rawCookieHeader,
            codeBundle = bundle,
            sessionMetadata = sessionMetadata,
        )
        val nextScope = PluginSnapshotCacheStore.accountScopeKey(state)
        snapshotCacheStore?.clearScope(pluginId, previousScope)
        if (nextScope != previousScope) snapshotCacheStore?.clearScope(pluginId, nextScope)
        streamCoordinator.invalidateStreamsForServer(plugin.serverId)
        streamCoordinator.cancelFlightsForServer(plugin.serverId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val previousAuthState = plugin.authState
        val state = authCoordinator.refreshAuthStatus(pluginId, bundle.entryCode, plugin.authSpec, bundle)
        if (previousAuthState.loggedIn != state.loggedIn || previousAuthState.account != state.account) {
            streamCoordinator.invalidateStreamsForServer(plugin.serverId)
            streamCoordinator.cancelFlightsForServer(plugin.serverId)
        }
        updateAuthState(pluginId, state, forceBumpRevision = false)
        state
    }

    override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val state = authCoordinator.logoutPlugin(pluginId, bundle.entryCode, plugin.authSpec, bundle)
        httpProxy.updatePluginSessionIdentity(
            pluginId = pluginId,
            userAgent = plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() },
            acceptLanguage = null,
        )
        streamCoordinator.invalidateStreamsForServer(plugin.serverId)
        streamCoordinator.cancelFlightsForServer(plugin.serverId)
        snapshotCacheStore?.clearPlugin(pluginId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
        registryStore.exportBackupEntries(includeLocalScripts)

    override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = runSuspendCatching {
        var restored = 0
        for (entry in entries.sortedBy { if (it.kind == PluginKind.LX_ENHANCER) 0 else 1 }) {
            val existing = registryStore.withLock { registryStore.recordsById[entry.pluginId] }
            var effectivePluginId = existing?.pluginId ?: entry.pluginId
            if (existing == null) {
                val imported = entry.srcUrl?.takeIf { it.isNotBlank() }?.let { url ->
                    previewPluginFromUrl(url).mapCatching { confirmInstallPlugin(it).getOrThrow() }.getOrNull()
                } ?: entry.localPackageBase64?.takeIf { it.isNotBlank() }?.let { rawB64 ->
                    runSuspendCatching {
                        val decodedZip = Base64.getDecoder().decode(rawB64.trim())
                        require(decodedZip.size <= PluginZipExtractor.MAX_BACKUP_ZIP_BYTES) {
                            "Backup localPackageBase64 exceeds 2 MiB limit"
                        }
                        val preview = previewPluginFromBytes(decodedZip, "${entry.pluginId}.zip", entry.srcUrl?.takeIf { it.isNotBlank() }).getOrThrow()
                        confirmInstallPlugin(preview).getOrThrow()
                    }.getOrNull()
                } ?: entry.localScriptSource?.takeIf { it.isNotBlank() }?.let { script ->
                    previewPluginFromSource(script, entry.srcUrl?.takeIf { it.isNotBlank() })
                        .mapCatching { confirmInstallPlugin(it).getOrThrow() }
                        .getOrNull()
                }
                if (imported != null) {
                    effectivePluginId = imported.plugin.pluginId
                    restored++
                    if (!entry.enabled) setPluginEnabled(effectivePluginId, enabled = false)
                }
            }
            if (!entry.attachedEnhancerId.isNullOrBlank() && entry.kind == PluginKind.PRIMARY) {
                runSuspendCatching { attachEnhancer(effectivePluginId, entry.attachedEnhancerId) }
            }
        }
        restored
    }

    // ==================== PluginSnapshotStorageController ====================

    override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> =
        snapshotCacheStore?.getSnapshotCacheUsageByServer().orEmpty()

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
        snapshotCacheStore?.clearSnapshotCache(serverId) ?: 0L

    override fun registerPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.add(listener)
    }

    override fun unregisterPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.remove(listener)
    }

    override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadHomeFeed(id, s)?.toSnapshotEntry() }

    override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveHomeFeed(id, s, feed) }
    }

    override suspend fun loadDailyRecommendSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginDailyRecommendSongs>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadDailyRecommendSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveDailyRecommendSongsSnapshot(serverId: ServerId, daily: PluginDailyRecommendSongs) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveDailyRecommendSongs(id, s, daily) }
    }

    override suspend fun loadUserPlaylistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginUserPlaylistsPage>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadUserPlaylists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveUserPlaylists(id, s, page) }
    }

    override suspend fun loadUserSavedAlbumsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Album>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSavedAlbums(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSavedAlbums(id, s, page) }
    }

    override suspend fun loadUserFollowedArtistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Artist>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadFollowedArtists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveFollowedArtists(id, s, page) }
    }

    override suspend fun loadUserLikedSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Song>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadLikedSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveLikedSongs(id, s, page) }
    }

    override suspend fun loadUserSubscribedPodcastsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSubscribedPodcasts(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSubscribedPodcasts(id, s, page) }
    }

    override suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadRecentCollectionsSnapshot(id, s)?.toSnapshotEntry() }

    override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.recordRecentCollection(id, s, item) }
    }

    override suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveRecentCollections(id, s, items) }
    }

    override suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadEpisodeResumeMap(id, s) }.orEmpty()

    override suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveEpisodeResumeProgress(id, s, progress) }
    }

    // ==================== Session / Source / Stream / Artwork / Lyrics ====================

    override fun onActiveSourceSwitched(nextServerId: ServerId?) {
        val keepPluginId = nextServerId?.pluginIdOrNull
        for (pluginId in registryStore.recordsSnapshot.keys) {
            if (pluginId != keepPluginId) {
                jsEngine.cancelPluginTasks(pluginId)
                streamCoordinator.cancelFlightsForServer(ServerId.forPlugin(pluginId))
            }
        }
        trimMemory(keepActivePluginId = keepPluginId)
    }

    override fun getSource(serverId: ServerId): MusicSource? = sourcesByServerId[serverId]

    override fun supports(serverId: ServerId): Boolean = streamCoordinator.supports(serverId)

    override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? =
        streamCoordinator.resolveStream(song, qualityTier, forceRefresh)

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        hints: StreamResolutionHints,
    ): ResolvedStreamMedia? = streamCoordinator.resolveStream(song, qualityTier, hints)

    override fun invalidateCachedStream(serverId: ServerId, songId: String) =
        streamCoordinator.invalidateCachedStream(serverId, songId)

    override suspend fun resolveArtwork(serverId: ServerId, coverArtId: String, sizePx: Int?): ResolvedArtworkMedia? =
        streamCoordinator.resolveArtwork(serverId, coverArtId, sizePx)

    override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? = streamCoordinator.fetchRawLyrics(song)

    override suspend fun acquireDrmLicense(
        serverId: ServerId,
        request: PluginDrmLicenseRequest,
    ): Result<ByteArray> = streamCoordinator.acquireDrmLicense(serverId, request)

    // ==================== Internal Wiring ====================

    private fun resolveScope(serverId: ServerId): Pair<String, String>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        val authState = registryStore.recordsSnapshot[pluginId]?.authState
            ?: authCoordinator.loadPersistedAuthState(pluginId)
        return pluginId to PluginSnapshotCacheStore.accountScopeKey(authState)
    }

    private suspend fun requirePluginAndBundle(pluginId: String): Pair<InstalledPlugin, PluginCodeBundle> =
        registryStore.withLock {
            val plugin = registryStore.recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
            plugin to packageStorage.requireBundle(pluginId)
        }

    private suspend fun updateAuthState(pluginId: String, state: PluginAuthState, forceBumpRevision: Boolean) {
        registryStore.updateAuthState(pluginId, state, forceBumpRevision) {
            _authRevision.value = _authRevision.value + 1L
        }
    }

    private fun resolveAttachedEnhancer(primaryPluginId: String): ResolvedEnhancerContext? {
        val snapshot = registryStore.recordsSnapshot
        val primary = snapshot[primaryPluginId] ?: return null
        val enhancerId = primary.attachedEnhancerId ?: return null
        val enhancer = snapshot[enhancerId] ?: return null
        if (!enhancer.enabled || !enhancer.isLxEnhancer) return null
        val info = enhancer.lxEnhancerInfo ?: return null
        val bundle = packageStorage.loadBundle(enhancerId) ?: return null
        return ResolvedEnhancerContext(
            info = info,
            codeBundle = bundle,
            byteCachePolicy = enhancer.defaultAudioByteCachePolicy,
            requestHeaders = enhancer.requestHeaders,
        )
    }

    private fun rebuildPublishedSourcesLocked(plugins: List<InstalledPlugin>) {
        val nextSources = LinkedHashMap<ServerId, MusicSource>()
        for (plugin in plugins) {
            if (!plugin.isPrimarySource || !plugin.enabled) continue
            nextSources[plugin.serverId] = ManagedPluginMusicSource(
                pluginSnapshot = plugin,
                bundleProvider = { packageStorage.requireBundle(plugin.pluginId) },
                jsEngine = jsEngine,
                musicFreeAdapter = musicFreeAdapter,
                lxEnhancerAdapter = lxEnhancerAdapter,
                authCoordinator = authCoordinator,
                snapshotCacheStore = snapshotCacheStore,
                encryptedStorage = encryptedStorage,
                json = json,
                resolveActiveScope = ::resolveScope,
                resolveAttachedEnhancer = ::resolveAttachedEnhancer,
                deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider,
            )
        }
        sourcesByServerId.clear()
        sourcesByServerId.putAll(nextSources)
        _sources.value = nextSources.values.toImmutableList()
    }
}
