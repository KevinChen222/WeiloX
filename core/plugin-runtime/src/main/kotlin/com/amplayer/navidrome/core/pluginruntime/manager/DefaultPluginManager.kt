package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginReadOnlyHttpCacheManager
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticRedactor
import com.amplayer.navidrome.core.source.PluginDrmLicenseRequest
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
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
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
 * shared package storage, v6 multi-instance registry, remote updates, backup restore, stream
 * coordination, and per-instance network registration to focused collaborators.
 */
class DefaultPluginManager private constructor(
    private val fileStore: PluginEncryptedFileStore,
    private val jsEngine: PluginJsEngine,
    private val httpProxy: PluginHttpProxy,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val lxEnhancerAdapter: LxEnhancerAdapter,
    private val authCoordinator: PluginAuthCoordinator,
    private val snapshotCacheStore: PluginSnapshotCacheStore?,
    private val encryptedStorage: PluginEncryptedStorage?,
    initialUninstallCleanupListeners: Set<PluginUninstallCleanupListener>,
    private val clockMs: () -> Long,
    private val deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities,
    private val diagnosticLogger: PluginDiagnosticLogger,
    private val networkRegistrar: PluginInstanceNetworkRegistrar,
    private val snapshotDelegate: PluginSnapshotControllerDelegate,
    private val httpCacheManager: PluginReadOnlyHttpCacheManager?,
) : PluginManager,
    PluginSnapshotStorageController by snapshotDelegate,
    SourceRegistry,
    StreamUrlResolver,
    ArtworkUrlResolver,
    PluginLyricsResolver,
    PluginOutboundUrlGuard,
    PluginDrmLicenseResolver {

    constructor(
        fileStore: PluginEncryptedFileStore,
        jsEngine: PluginJsEngine,
        httpProxy: PluginHttpProxy,
        musicFreeAdapter: MusicFreePluginAdapter,
        lxEnhancerAdapter: LxEnhancerAdapter,
        authCoordinator: PluginAuthCoordinator,
        snapshotCacheStore: PluginSnapshotCacheStore? = null,
        encryptedStorage: PluginEncryptedStorage? = null,
        initialUninstallCleanupListeners: Set<PluginUninstallCleanupListener> = emptySet(),
        clockMs: () -> Long = System::currentTimeMillis,
        deviceAudioCapabilitiesProvider: () -> DeviceAudioCapabilities = { DeviceAudioCapabilities() },
        diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
        networkRegistrar: PluginInstanceNetworkRegistrar = NoOpPluginInstanceNetworkRegistrar,
        httpCacheManager: PluginReadOnlyHttpCacheManager? = null,
    ) : this(
        fileStore, jsEngine, httpProxy, musicFreeAdapter, lxEnhancerAdapter, authCoordinator,
        snapshotCacheStore, encryptedStorage, initialUninstallCleanupListeners, clockMs,
        deviceAudioCapabilitiesProvider, diagnosticLogger, networkRegistrar,
        PluginSnapshotControllerDelegate(snapshotCacheStore), httpCacheManager,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sourcesByServerId = ConcurrentHashMap<ServerId, MusicSource>()

    private val _authRevision = MutableStateFlow(0L)
    override val authRevision: StateFlow<Long> = _authRevision.asStateFlow()

    private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf())
    override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

    private val packageStorage = PluginPackageStorage(fileStore = fileStore, json = json, clockMs = clockMs)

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
        onInstanceNetworkSyncLocked = { inst ->
            networkRegistrar.onInstanceRegisteredOrUpdated(inst, authCoordinator.getUserVariables(inst.pluginId))
        },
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
        confirmInstall = { confirmInstallPlugin(it) },
    )

    private val backupCoordinator = PluginBackupCoordinator(
        registryStore = registryStore,
        previewFromUrl = ::previewPluginFromUrl,
        previewFromBytes = ::previewPluginFromBytes,
        previewFromSource = ::previewPluginFromSource,
        confirmInstall = ::confirmInstallPlugin,
        installPackageFromPreview = ::installPackageFromPreview,
        createInstance = ::createInstance,
        setPluginEnabled = ::setPluginEnabled,
        attachEnhancer = ::attachEnhancer,
    )

    override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>>
        get() = registryStore.installedPlugins

    override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>>
        get() = registryStore.installedPackages

    init {
        snapshotDelegate.scopeResolver = ::resolveScope
        snapshotDelegate.richScopeResolver = ::resolveRichScope
        httpCacheManager?.activeAccountScopeResolver = ::resolveAccountScope
        if (initialUninstallCleanupListeners.isNotEmpty()) snapshotDelegate.uninstallCleanupListeners.addAll(initialUninstallCleanupListeners)
        registryStore.loadFromDisk(::cleanupInstanceLocked)
        networkRegistrar.observeRouteChanges(flightScope, streamCoordinator::invalidateCoverArtForServer)
    }

    internal suspend fun awaitRegistryMigration() = registryStore.awaitRegistryMigration()

    internal val cachedCodeBundleCountForTest: Int
        get() = packageStorage.cachedBundleCount

    internal fun isCodeBundleCachedForTest(pluginId: String): Boolean {
        val packageId = registryStore.recordsSnapshot[pluginId]?.packageId
            ?: pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
        return packageStorage.isBundleCached(packageId)
    }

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
        val keepPackageIds = if (keepActivePluginId != null) {
            val activeRecord = registryStore.recordsSnapshot[keepActivePluginId]
            val activePkg = activeRecord?.packageId ?: keepActivePluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            val enhancerPkg = activeRecord?.attachedEnhancerId?.let { enhId ->
                registryStore.recordsSnapshot[enhId]?.packageId ?: enhId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            }
            setOfNotNull(activePkg, enhancerPkg)
        } else emptySet()
        packageStorage.trimMemory(keepPackageIds)
        snapshotCacheStore?.trimMemory(keepActivePluginId)
        httpCacheManager?.trimOpenCaches(keepActivePluginId)
    }

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long {
        val snapshotFreed = snapshotDelegate.clearSnapshotCache(serverId)
        val httpFreed = if (serverId == null) httpCacheManager?.clearAll() ?: 0L
        else serverId.pluginIdOrNull?.let { httpCacheManager?.clearPlugin(it) } ?: 0L
        return snapshotFreed + httpFreed
    }

    override fun deviceAudioCapabilities(): DeviceAudioCapabilities =
        deviceAudioCapabilitiesProvider()

    // ==================== PluginManager ====================

    override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
        runSuspendCatching {
            val existingIds = registryStore.withLock {
                (registryStore.packagesById.keys + registryStore.recordsById.keys).toSet()
            }
            musicFreeAdapter.inspectScript(sourceCode, srcUrl, existingIds)
        }.onFailure { err ->
            logLifecycleError(null, "preview_source_failed", "Plugin script preview failed: ${err.message ?: err.javaClass.simpleName}", srcUrl?.let { "srcUrl=${PluginDiagnosticRedactor.redactUrl(it)}" })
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
            require(bytes.size <= PluginZipExtractor.MAX_RAW_ZIP_BYTES) {
                "Plugin ZIP archive (${bytes.size} bytes) exceeds ${PluginZipExtractor.MAX_RAW_ZIP_BYTES} byte limit"
            }
            val extracted = PluginZipExtractor.extractFromZipBytes(bytes)
            val existingIds = registryStore.withLock {
                (registryStore.packagesById.keys + registryStore.recordsById.keys).toSet()
            }
            val preview = musicFreeAdapter.inspectPackage(pkg = extracted, srcUrl = srcUrl, existingPluginIds = existingIds)
            val manifestMulti = parseManifestSupportsMultiInstance(extracted.manifestRawJson, json)
            preview.copy(supportsMultiInstance = preview.supportsMultiInstance || manifestMulti)
        } else {
            require(bytes.size <= MAX_SINGLE_JS_BYTES) {
                "Single-file plugin script (${bytes.size} bytes) exceeds 2 MiB limit ($MAX_SINGLE_JS_BYTES bytes)"
            }
            require(bytes.none { it == 0.toByte() }) {
                "Unsupported binary file; import a .zip/.wlxplugin package or a UTF-8 .js script"
            }
            previewPluginFromSource(bytes.toString(Charsets.UTF_8), srcUrl).getOrThrow()
        }
    }.onFailure { err ->
        logLifecycleError(null, "preview_bytes_failed", "Plugin package preview failed (${fileName ?: "unknown"}): ${err.message ?: err.javaClass.simpleName}")
    }

    override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
        remoteUpdater.previewPluginFromUrl(url).onFailure { err ->
            logLifecycleError(null, "preview_url_failed", "Remote plugin preview failed: ${err.message ?: err.javaClass.simpleName}", "url=${PluginDiagnosticRedactor.redactUrl(url)}")
        }

    override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
        confirmInstallPlugin(preview, PluginInstallOptions())

    override suspend fun confirmInstallPlugin(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions,
    ): Result<PluginImportResult> = runSuspendCatching {
        registryStore.installConfirmed(preview, options, options.autoCreateInstance, ::onInstancesCommittedLocked)
    }.onSuccess { result ->
        val p = result.plugin
        diagnosticLogger.log(
            level = PluginLogLevel.INFO, category = PluginLogCategory.LIFECYCLE, pluginId = p.pluginId,
            event = if (result.replacedExisting) "plugin_upgraded" else "plugin_installed",
            message = "${if (result.replacedExisting) "Upgraded" else "Installed"} '${p.name}' v${p.version ?: "unknown"} (${p.packageFormat.name}, files=${p.packageFileCount})",
            detail = "kind=${p.kind.name} minHost=${p.minHostVersion ?: "none"} domains=${p.declaredDomains.size} createdInstance=${result.createdInstance}",
        )
    }.onFailure { err ->
        logLifecycleError(preview.pluginId, "plugin_install_failed", "Failed to install '${preview.name}': ${err.message ?: err.javaClass.simpleName}")
    }

    override suspend fun installFromZipBytes(
        rawZipBytes: ByteArray,
        srcUrl: String?,
        autoCreateInstance: Boolean,
    ): Result<InstalledPluginPackage> = runSuspendCatching {
        require(PluginZipExtractor.isZipBytes(rawZipBytes)) { "Expected a valid .zip/.wlxplugin package archive" }
        val preview = previewPluginFromBytes(rawZipBytes, "plugin.wlxplugin", srcUrl).getOrThrow()
        installPackageFromPreview(preview, autoCreateInstance).getOrThrow()
    }

    override suspend fun createInstance(
        packageId: String,
        instanceName: String,
        instanceId: String?,
        initialUserVariables: Map<String, String>,
    ): Result<InstalledPlugin> = runSuspendCatching {
        val created = registryStore.createInstance(packageId, instanceName, instanceId)
        val result = if (initialUserVariables.isNotEmpty()) {
            saveUserVariables(created.pluginId, initialUserVariables).getOrThrow()
            registryStore.recordsSnapshot[created.pluginId] ?: created
        } else {
            created
        }
        pruneUnconfiguredGhostInstances(created.packageId)
        result
    }.onSuccess { inst ->
        logLifecycleInfo(inst.pluginId, "instance_created", "Created instance '${inst.name}' for package '${inst.packageId}'")
    }.onFailure { err ->
        logLifecycleError(packageId, "instance_create_failed", "Failed to create instance: ${err.message ?: err.javaClass.simpleName}")
    }

    override suspend fun renameInstance(
        instanceScopeKey: String,
        newName: String,
    ): Result<InstalledPlugin> = runSuspendCatching {
        registryStore.renameInstance(instanceScopeKey, newName)
    }.onSuccess { inst ->
        logLifecycleInfo(inst.pluginId, "instance_renamed", "Renamed instance to '${inst.name}'")
    }

    override suspend fun deleteInstance(instanceScopeKey: String): Result<Unit> = runSuspendCatching {
        registryStore.removeInstance(instanceScopeKey, ::cleanupInstanceLocked)?.let { notifyUninstallListeners(instanceScopeKey, it) }; Unit
    }.onSuccess { logLifecycleInfo(instanceScopeKey, "instance_deleted", "Plugin instance deleted and isolated state cleared") }

    override suspend fun pruneUnconfiguredGhostInstances(packageId: String): Int {
        val removed = registryStore.pruneUnconfiguredGhostInstances(packageId, ::cleanupInstanceLocked)
        for ((scopeKey, serverId) in removed) notifyUninstallListeners(scopeKey, serverId)
        if (removed.isNotEmpty()) logLifecycleInfo(packageId, "ghost_instances_pruned", "Pruned ${removed.size} unconfigured placeholder instance(s)")
        return removed.size
    }

    override suspend fun uninstallPackage(packageId: String): Result<Unit> = runSuspendCatching {
        for ((scopeKey, serverId) in registryStore.removePackage(packageId, ::cleanupInstanceLocked)) {
            notifyUninstallListeners(scopeKey, serverId)
        }
    }.onSuccess { logLifecycleInfo(packageId, "package_uninstalled", "Plugin package and all instances uninstalled") }

    override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
        remoteUpdater.updatePluginFromUrl(pluginId).onFailure { err ->
            logLifecycleError(pluginId, "plugin_update_failed", "Remote plugin update failed: ${err.message ?: err.javaClass.simpleName}")
        }

    override suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> =
        remoteUpdater.checkPluginUpdateFromUrl(pluginId).onSuccess { outcome ->
            logLifecycleInfo(pluginId, "plugin_update_check", "Remote update check outcome=${outcome::class.java.simpleName}")
        }.onFailure { err ->
            logLifecycleError(pluginId, "plugin_update_check_failed", "Remote update check failed: ${err.message ?: err.javaClass.simpleName}")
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
    }.onSuccess { logLifecycleInfo(pluginId, "plugin_enabled_changed", "Plugin enabled=$enabled") }

    override suspend fun uninstallPlugin(pluginId: String): Result<Unit> =
        if (registryStore.withLock { pluginId in registryStore.recordsById }) deleteInstance(pluginId) else uninstallPackage(pluginId)

    override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = runSuspendCatching {
        registryStore.attachEnhancer(primaryPluginId, enhancerPluginId, streamCoordinator::invalidateStreamsForServer)
    }.onSuccess {
        logLifecycleInfo(primaryPluginId, "enhancer_attached", "Attached enhancer=${enhancerPluginId ?: "none"}")
    }

    override suspend fun getUserVariables(pluginId: String): Map<String, String> =
        authCoordinator.getUserVariables(pluginId)

    override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
        runSuspendCatching {
            val (plugin, bundle) = requirePluginAndBundle(pluginId)
            val previousVars = authCoordinator.getUserVariables(pluginId)
            val previousAuthState = plugin.authState
            val previousScope = PluginSnapshotCacheStore.accountScopeKey(previousAuthState)
            networkRegistrar.onInstanceRegisteredOrUpdated(plugin, values)
            val state = try {
                authCoordinator.saveUserVariables(pluginId, bundle.entryCode, plugin.authSpec, values, bundle)
            } catch (t: Throwable) {
                networkRegistrar.onInstanceRegisteredOrUpdated(plugin, previousVars)
                throw t
            }
            val savedVars = authCoordinator.getUserVariables(pluginId)
            networkRegistrar.onInstanceRegisteredOrUpdated(plugin, savedVars)
            val nextScope = PluginSnapshotCacheStore.accountScopeKey(state)
            maybeMigrateSameAccountNicknameScope(pluginId, previousAuthState, state)
            if (previousVars != savedVars || previousScope != nextScope) {
                clearScopeVolatileCaches(pluginId, previousScope, nextScope)
            }
            streamCoordinator.invalidateStreamsForServer(plugin.serverId)
            streamCoordinator.cancelFlightsForServer(plugin.serverId)
            updateAuthState(pluginId, state, forceBumpRevision = true)
            if (plugin.supportsMultiInstance) pruneUnconfiguredGhostInstances(plugin.packageId)
            state
        }

    override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        require(plugin.authSpec.hasQrAuth) { "Plugin '${plugin.name}' does not support QR login" }
        authCoordinator.startQrLogin(pluginId, bundle.entryCode, codeBundle = bundle)
    }

    override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val previousAuthState = plugin.authState
        val previousScope = PluginSnapshotCacheStore.accountScopeKey(previousAuthState)
        val (pollResult, updatedState) = authCoordinator.pollQrLogin(pluginId, bundle.entryCode, plugin.authSpec, key, bundle)
        if (updatedState != null) {
            maybeMigrateSameAccountNicknameScope(pluginId, previousAuthState, updatedState)
            clearScopeVolatileCaches(pluginId, previousScope, PluginSnapshotCacheStore.accountScopeKey(updatedState))
            streamCoordinator.invalidateStreamsForServer(plugin.serverId)
            streamCoordinator.cancelFlightsForServer(plugin.serverId)
            updateAuthState(pluginId, updatedState, forceBumpRevision = pollResult.status == PluginQrStatus.AUTHORIZED)
        }
        pollResult
    }

    override suspend fun submitWebAuthCookies(
        pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?,
    ): Result<PluginAuthState> = submitWebAuthCookies(pluginId, cookiesByDomain, rawCookieHeader, sessionMetadata = null)

    override suspend fun submitWebAuthCookies(
        pluginId: String, cookiesByDomain: Map<String, Map<String, String>>, rawCookieHeader: String?,
        sessionMetadata: PluginWebAuthSessionMetadata?,
    ): Result<PluginAuthState> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val previousAuthState = plugin.authState
        val previousScope = PluginSnapshotCacheStore.accountScopeKey(previousAuthState)
        val effectiveUa = sessionMetadata?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
            ?: plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveLang = sessionMetadata?.acceptLanguage?.trim()?.takeIf { it.isNotEmpty() }
        httpProxy.updatePluginSessionIdentity(pluginId, effectiveUa, effectiveLang)
        val state = authCoordinator.submitWebAuthCookies(
            pluginId, bundle.entryCode, plugin.authSpec, cookiesByDomain, rawCookieHeader, bundle, sessionMetadata,
        )
        maybeMigrateSameAccountNicknameScope(pluginId, previousAuthState, state)
        clearScopeVolatileCaches(pluginId, previousScope, PluginSnapshotCacheStore.accountScopeKey(state))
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
            maybeMigrateSameAccountNicknameScope(pluginId, previousAuthState, state)
            val prevScope = PluginSnapshotCacheStore.accountScopeKey(previousAuthState)
            val nextScope = PluginSnapshotCacheStore.accountScopeKey(state)
            httpCacheManager?.clearScope(pluginId, prevScope)
            if (nextScope != prevScope) httpCacheManager?.clearScope(pluginId, nextScope)
            streamCoordinator.invalidateStreamsForServer(plugin.serverId); streamCoordinator.cancelFlightsForServer(plugin.serverId)
        }
        updateAuthState(pluginId, state, forceBumpRevision = false)
        state
    }

    override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = runSuspendCatching {
        val (plugin, bundle) = requirePluginAndBundle(pluginId)
        val state = authCoordinator.logoutPlugin(pluginId, bundle.entryCode, plugin.authSpec, bundle)
        httpProxy.updatePluginSessionIdentity(
            pluginId, plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() }, null,
        )
        networkRegistrar.onInstanceRegisteredOrUpdated(plugin, emptyMap())
        streamCoordinator.invalidateStreamsForServer(plugin.serverId)
        streamCoordinator.cancelFlightsForServer(plugin.serverId)
        snapshotDelegate.markExplicitLogout(pluginId)
        clearPluginVolatileCaches(pluginId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
        registryStore.exportBackupEntries(includeLocalScripts)

    override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> =
        backupCoordinator.restoreBackupManifest(entries)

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

    override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, hints: StreamResolutionHints): ResolvedStreamMedia? =
        streamCoordinator.resolveStream(song, qualityTier, hints)

    override fun invalidateCachedStream(serverId: ServerId, songId: String) = streamCoordinator.invalidateCachedStream(serverId, songId)
    override suspend fun resolveArtwork(serverId: ServerId, coverArtId: String, sizePx: Int?): ResolvedArtworkMedia? =
        streamCoordinator.resolveArtwork(serverId, coverArtId, sizePx)
    override suspend fun resolveArtworkCandidates(serverId: ServerId, coverArtId: String, sizePx: Int?): List<ResolvedArtworkMedia> =
        streamCoordinator.resolveArtworkCandidates(serverId, coverArtId, sizePx)
    fun invalidateCoverArtForServer(serverId: ServerId) = streamCoordinator.invalidateCoverArtForServer(serverId)
    override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? = streamCoordinator.fetchRawLyrics(song)
    override suspend fun acquireDrmLicense(serverId: ServerId, request: PluginDrmLicenseRequest): Result<ByteArray> =
        streamCoordinator.acquireDrmLicense(serverId, request)

    // ==================== Internal Wiring ====================

    private suspend fun installPackageFromPreview(
        preview: PluginPreviewInfo,
        autoCreateInstance: Boolean,
    ): Result<InstalledPluginPackage> = runSuspendCatching {
        registryStore.installPackageConfirmed(
            preview = preview,
            options = PluginInstallOptions(),
            autoCreateInstance = autoCreateInstance,
            onInstancesCommitted = ::onInstancesCommittedLocked,
        ).installedPackage
    }

    private fun onInstancesCommittedLocked(instances: List<InstalledPlugin>, replacedExisting: Boolean) {
        for (inst in instances) {
            if (replacedExisting) {
                jsEngine.cancelPluginTasks(inst.pluginId)
                clearPluginVolatileCaches(inst.pluginId)
            }
            streamCoordinator.invalidateStreamsForServer(inst.serverId)
            streamCoordinator.cancelFlightsForServer(inst.serverId)
        }
    }

    private fun cleanupInstanceLocked(removed: InstalledPlugin) {
        val scopeKey = removed.pluginId
        jsEngine.cancelPluginTasks(scopeKey)
        httpProxy.removePluginPolicy(scopeKey)
        httpProxy.removePluginNetworkPolicy(scopeKey)
        networkRegistrar.onInstanceRemoved(scopeKey, removed.serverId)
        streamCoordinator.invalidateStreamsForServer(removed.serverId)
        streamCoordinator.cancelFlightsForServer(removed.serverId)
        authCoordinator.clearAllAuthData(scopeKey)
        encryptedStorage?.clear(scopeKey)
        fileStore.deletePluginDirectory(scopeKey)
        deletePluginCachesAndUserState(scopeKey)
    }

    private fun clearPluginVolatileCaches(pluginId: String) {
        snapshotCacheStore?.clearPluginVolatileCaches(pluginId)
        httpCacheManager?.clearPlugin(pluginId)
    }

    private fun clearScopeVolatileCaches(pluginId: String, previousScope: String, nextScope: String) {
        snapshotCacheStore?.clearScopeVolatileCaches(pluginId, previousScope)
        httpCacheManager?.clearScope(pluginId, previousScope)
        if (nextScope != previousScope) {
            snapshotCacheStore?.clearScopeVolatileCaches(pluginId, nextScope)
            httpCacheManager?.clearScope(pluginId, nextScope)
        }
    }

    private fun deletePluginCachesAndUserState(pluginId: String) {
        snapshotDelegate.onPluginDataDeleted(pluginId)
        snapshotCacheStore?.deletePluginData(pluginId)
        httpCacheManager?.clearPlugin(pluginId)
    }

    private suspend fun maybeMigrateSameAccountNicknameScope(
        pluginId: String,
        previousAuthState: PluginAuthState,
        nextAuthState: PluginAuthState,
    ) {
        if (!previousAuthState.loggedIn || !nextAuthState.loggedIn) return
        if (!previousAuthState.account?.id.isNullOrBlank()) return
        val prevNick = previousAuthState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val nextId = nextAuthState.account?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val nextNick = nextAuthState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (prevNick != nextNick) return
        val fromScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = prevNick)
        val toScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = nextId)
        if (fromScope != toScope) {
            snapshotDelegate.migrateSameAccountNicknameScope(
                pluginId = pluginId,
                fromScopeKey = fromScope,
                toScopeKey = toScope,
                newAccountId = nextId,
                nickname = nextNick,
            )
        }
    }

    private suspend fun notifyUninstallListeners(scopeKey: String, serverId: ServerId) {
        for (listener in snapshotDelegate.uninstallCleanupListeners) {
            runSuspendCatching { listener.onPluginUninstalled(scopeKey, serverId) }
        }
    }

    private fun resolveAuthState(pluginId: String): PluginAuthState =
        registryStore.recordsSnapshot[pluginId]?.authState ?: authCoordinator.loadPersistedAuthState(pluginId)

    private fun resolveAccountScope(pluginId: String): String =
        PluginSnapshotCacheStore.accountScopeKey(resolveAuthState(pluginId))

    private fun resolveScope(serverId: ServerId): Pair<String, String>? =
        serverId.pluginIdOrNull?.let { it to resolveAccountScope(it) }

    private fun resolveRichScope(serverId: ServerId): ResolvedPluginScope? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        val authState = resolveAuthState(pluginId)
        return ResolvedPluginScope(
            pluginId = pluginId,
            scopeKey = PluginSnapshotCacheStore.accountScopeKey(authState),
            loggedIn = authState.loggedIn,
            accountId = authState.account?.id?.trim()?.takeIf { it.isNotEmpty() },
            nickname = authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private suspend fun requirePluginAndBundle(pluginId: String): Pair<InstalledPlugin, PluginCodeBundle> =
        registryStore.withLock {
            val plugin = registryStore.recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
            plugin to packageStorage.requireBundle(plugin.packageId)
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
        val bundle = packageStorage.loadBundle(enhancer.packageId) ?: return null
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
                bundleProvider = { packageStorage.requireBundle(plugin.packageId) },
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

    private fun logLifecycleInfo(pluginId: String?, event: String, message: String, detail: String? = null) {
        diagnosticLogger.log(PluginLogLevel.INFO, PluginLogCategory.LIFECYCLE, pluginId, event, message, detail)
    }

    private fun logLifecycleError(pluginId: String?, event: String, message: String, detail: String? = null) {
        diagnosticLogger.log(PluginLogLevel.ERROR, PluginLogCategory.LIFECYCLE, pluginId, event, message, detail)
    }

    companion object {
        const val MAX_SINGLE_JS_BYTES: Int = 2 * 1024 * 1024
    }
}
