package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PlaybackBackendMode
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

@Serializable
private data class PersistedUserVarDto(
    val key: String,
    val name: String,
    val hint: String? = null,
    val secret: Boolean = false,
    val type: String? = null,
    val options: List<PluginVariableOption> = emptyList(),
    val helpUrl: String? = null,
)

@Serializable
private data class PersistedWebAuthDto(
    val loginUrl: String,
    val userAgent: String? = null,
    val cookieDomains: List<String> = emptyList(),
    val requiredCookies: List<String> = emptyList(),
    val captureCookies: List<String> = emptyList(),
    val targetCookieVariable: String? = null,
    val hint: String? = null,
    val successUrlPatterns: List<String> = emptyList(),
    val autoCapture: Boolean = true,
)

@Serializable
private data class PersistedQrAuthDto(
    val pollIntervalMs: Long = PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS,
    val hint: String? = null,
)

@Serializable
private data class PersistedAuthSpecDto(
    val userVariables: List<PersistedUserVarDto> = emptyList(),
    val webAuth: PersistedWebAuthDto? = null,
    val qrAuth: PersistedQrAuthDto? = null,
    val supportsAuthStatus: Boolean = false,
    val supportsLogout: Boolean = false,
)

@Serializable
private data class PersistedLxInfoDto(
    val supportedSourceKeys: List<String> = emptyList(),
    val supportedQualitiesBySource: Map<String, List<String>> = emptyMap(),
)

/**
 * Serializes [SourceCapabilities] directly in `registry.json` v5 while preserving legacy v1-v4
 * missing-field defaults (`supportsDownload = true`, `supportsPreload = true`) and tolerating
 * unknown [PlaybackBackendMode] enum names on downgrade.
 */
private object PluginPersistedCapabilitiesSerializer :
    JsonTransformingSerializer<SourceCapabilities>(SourceCapabilities.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        val obj = element as? JsonObject ?: return element
        val rawMode = (obj["playbackBackendMode"] as? JsonPrimitive)?.contentOrNull
        val validMode = rawMode != null && runCatching { PlaybackBackendMode.valueOf(rawMode) }.isSuccess
        val needsDownloadDefault = "supportsDownload" !in obj
        val needsPreloadDefault = "supportsPreload" !in obj
        if (validMode && !needsDownloadDefault && !needsPreloadDefault) return obj
        return buildJsonObject {
            for ((k, v) in obj) put(k, v)
            if (!validMode) put("playbackBackendMode", JsonPrimitive(PlaybackBackendMode.MEDIA3_URL.name))
            if (needsDownloadDefault) put("supportsDownload", JsonPrimitive(true))
            if (needsPreloadDefault) put("supportsPreload", JsonPrimitive(true))
        }
    }
}

@Serializable
private data class PersistedPluginRecordDto(
    val pluginId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    @Serializable(with = PluginPersistedCapabilitiesSerializer::class)
    val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
    val supportedSearchTypes: List<String> = emptyList(),
    val declaredDomains: List<String> = emptyList(),
    val authSpec: PersistedAuthSpecDto = PersistedAuthSpecDto(),
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val defaultAudioByteCachePolicy: String = StreamCachePolicy.ALLOW.name,
    val defaultUrlCachePolicy: String? = null,
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val minHostVersion: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val availableUpdateVersion: String? = null,
    val attachedEnhancerId: String? = null,
    val lxInfo: PersistedLxInfoDto? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
    val entryModulePath: String? = null,
    val iconFileName: String? = null,
    val packageFileCount: Int = 1,
    val contentSha256: String? = null,
    val activeRevision: String? = null,
    val librarySections: List<PluginLibrarySectionSpec> = emptyList(),
    val hiddenLibraryCategories: List<String> = emptyList(),
    val customSearchTabs: List<PluginCustomSearchTab> = emptyList(),
)

internal data class PluginUpdateHttpMeta(
    val etag: String? = null,
    val lastModified: String? = null,
)

@Serializable
private data class PluginRegistryFileDto(
    val version: Int = 1,
    val plugins: List<PersistedPluginRecordDto> = emptyList(),
)

private data class LegacyMigrationCandidate(
    val pluginId: String,
    val packageFormat: PluginPackageFormat,
    val srcUrl: String?,
    val expectedSha256: String?,
)

/**
 * Owns atomic `registry.json` v5 persistence, lock-free [recordsSnapshot] reads, and unified
 * `SINGLE_JS` + `ZIP_PACKAGE` silent version migration.
 */
internal class PluginRegistryStore(
    private val fileStore: PluginEncryptedFileStore,
    private val packageStorage: PluginPackageStorage,
    private val authCoordinator: PluginAuthCoordinator,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val httpProxy: PluginHttpProxy,
    private val migrationScope: CoroutineScope,
    private val json: Json,
    private val clockMs: () -> Long,
    private val onSourcesPublishedLocked: (List<InstalledPlugin>) -> Unit,
) {
    val mutationMutex = Mutex()
    val recordsById = LinkedHashMap<String, InstalledPlugin>()

    @Volatile
    var recordsSnapshot: ImmutableMap<String, InstalledPlugin> = persistentMapOf()
        private set

    val updateHttpMetaById = ConcurrentHashMap<String, PluginUpdateHttpMeta>()
    val pendingUpdateMetaBySha = ConcurrentHashMap<String, PluginUpdateHttpMeta>()

    private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
    val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins.asStateFlow()

    @Volatile
    private var registryMigrationJob: Job? = null

    suspend fun awaitRegistryMigration() {
        registryMigrationJob?.join()
    }

    suspend fun <T> withLock(block: suspend () -> T): T = mutationMutex.withLock { block() }

    fun loadFromDisk() {
        val raw = fileStore.readPlainText(REGISTRY_RELATIVE_PATH)
        val fileDto = raw?.let { runCatching { json.decodeFromString(PluginRegistryFileDto.serializer(), it) }.getOrNull() }
        if (fileDto == null) {
            packageStorage.recoverAndSweepOnBoot(emptyMap())
            return
        }

        recordsById.clear()
        packageStorage.clearAll()
        updateHttpMetaById.clear()
        val activeRevisions = LinkedHashMap<String, ActiveRevisionEntry>(fileDto.plugins.size)
        for (dto in fileDto.plugins) {
            val hydrated = packageStorage.hydrateOnBoot(
                pluginId = dto.pluginId,
                packageFormat = dto.packageFormat,
                dtoPackageFileCount = dto.packageFileCount,
                dtoIconFileName = dto.iconFileName,
                dtoContentSha256 = dto.contentSha256,
                dtoActiveRevision = dto.activeRevision,
            ) ?: continue
            val authState = authCoordinator.loadPersistedAuthState(dto.pluginId)
            val installed = dto.toDomain(
                authState = authState,
                resolvedIconFilePath = hydrated.iconFilePath,
                resolvedPackageFileCount = hydrated.packageFileCount,
                resolvedContentSha256 = hydrated.contentSha256,
            )
            recordsById[installed.pluginId] = installed
            activeRevisions[installed.pluginId] = ActiveRevisionEntry(installed.packageFormat, hydrated.activeRevision)
            if (dto.etag != null || dto.lastModified != null) {
                updateHttpMetaById[installed.pluginId] = PluginUpdateHttpMeta(etag = dto.etag, lastModified = dto.lastModified)
            }
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
            httpProxy.updatePluginNetworkPolicy(installed.pluginId, installed.networkPolicy)
            syncPluginSessionIdentity(installed)
        }
        packageStorage.recoverAndSweepOnBoot(activeRevisions)
        rebuildPublishedStateLocked()

        if (fileDto.version < CURRENT_REGISTRY_VERSION && recordsById.isNotEmpty()) {
            val candidates = recordsById.values.map { p ->
                LegacyMigrationCandidate(p.pluginId, p.packageFormat, p.srcUrl, packageStorage.contentSha256(p.pluginId))
            }
            val previousVersion = fileDto.version.coerceAtMost(CURRENT_REGISTRY_VERSION - 1)
            registryMigrationJob = migrationScope.launch {
                silentlyReinspectLegacyPlugins(candidates, fallbackVersion = previousVersion)
            }
        }
    }

    fun persistRegistryLocked(version: Int = CURRENT_REGISTRY_VERSION) {
        val dto = PluginRegistryFileDto(
            version = version,
            plugins = recordsById.values.map { plugin ->
                plugin.toDto(
                    httpMeta = updateHttpMetaById[plugin.pluginId],
                    entryModulePath = packageStorage.entryModulePath(plugin.pluginId),
                    iconFileName = packageStorage.iconFileName(plugin.pluginId),
                    contentSha256 = packageStorage.contentSha256(plugin.pluginId) ?: plugin.contentSha256,
                    activeRevision = packageStorage.activeRevision(plugin.pluginId),
                )
            },
        )
        fileStore.writePlainText(REGISTRY_RELATIVE_PATH, json.encodeToString(PluginRegistryFileDto.serializer(), dto))
    }

    fun rebuildPublishedStateLocked() {
        recordsSnapshot = recordsById.toImmutableMap()
        val list = recordsById.values.toList()
        _installedPlugins.value = list.toImmutableList()
        onSourcesPublishedLocked(list)
    }

    fun persistAndPublishLocked(version: Int = CURRENT_REGISTRY_VERSION) {
        persistRegistryLocked(version)
        rebuildPublishedStateLocked()
    }

    suspend fun installConfirmed(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions = PluginInstallOptions(),
        onPluginCommitted: (ServerId, Boolean) -> Unit,
    ): PluginImportResult = mutationMutex.withLock {
        val now = clockMs()
        val existing = recordsById[preview.pluginId]
        val persistedAuth = if (existing != null) authCoordinator.loadPersistedAuthState(preview.pluginId) else PluginAuthState()
        val normalizedPolicy = preview.requestPolicy.normalized()
        val normalizedNetworkPolicy = preview.networkPolicy.normalized()
        val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) normalizedPolicy.applyTo(preview.capabilities) else preview.capabilities
        val staged = packageStorage.stageRevision(preview)
        val resolvedSrcUrl = preview.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (options.preserveExistingSrcUrl) existing?.srcUrl else null
        val preservedEnabled = existing?.enabled ?: true
        val preservedLxEnabled = existing?.lxEnhancerInfo?.enabled ?: preservedEnabled
        val installed = InstalledPlugin(
            pluginId = preview.pluginId,
            serverId = ServerId.forPlugin(preview.pluginId),
            name = preview.name,
            author = preview.author,
            version = preview.version,
            description = preview.description,
            srcUrl = resolvedSrcUrl,
            kind = preview.kind,
            enabled = preservedEnabled,
            capabilities = effectiveCapabilities,
            supportedSearchTypes = preview.supportedSearchTypes,
            declaredDomains = preview.declaredDomains,
            authSpec = preview.authSpec,
            authState = persistedAuth,
            requestPolicy = normalizedPolicy,
            defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
            defaultUrlCachePolicy = staged.resolvedUrlCachePolicy,
            networkPolicy = normalizedNetworkPolicy,
            requestHeaders = preview.requestHeaders,
            minHostVersion = preview.minHostVersion,
            availableUpdateVersion = null,
            lastUpdateCheckMs = if (existing != null && resolvedSrcUrl != null) now else (existing?.lastUpdateCheckMs ?: 0L),
            attachedEnhancerId = existing?.attachedEnhancerId,
            lxEnhancerInfo = preview.lxEnhancerInfo?.copy(enabled = preservedLxEnabled),
            installedAtEpochMs = existing?.installedAtEpochMs ?: now,
            updatedAtEpochMs = now,
            packageFormat = preview.packageFormat,
            iconFilePath = staged.iconFilePath,
            packageFileCount = staged.effectiveFileCount,
            librarySections = preview.librarySections,
            hiddenLibraryCategories = preview.hiddenLibraryCategories,
            customSearchTabs = preview.customSearchTabs,
            contentSha256 = staged.contentSha256,
        )
        commitStagedLocked(installed, existing, staged, pendingUpdateMetaBySha.remove(preview.sha256Digest), onPluginCommitted)
        PluginImportResult(plugin = installed, replacedExisting = existing != null, warnings = preview.warnings)
    }

    private fun commitStagedLocked(
        installed: InstalledPlugin,
        existing: InstalledPlugin?,
        staged: StagedPluginRevision,
        pendingMeta: PluginUpdateHttpMeta?,
        onPluginCommitted: (ServerId, Boolean) -> Unit,
    ) {
        val pluginId = installed.pluginId
        val prevStorage = packageStorage.snapshotMetadata(pluginId)
        val prevHttpMeta = updateHttpMetaById[pluginId]
        recordsById[pluginId] = installed
        if (pendingMeta != null) updateHttpMetaById[pluginId] = pendingMeta
        packageStorage.applyStagedInMemory(staged)
        try {
            persistRegistryLocked()
        } catch (t: Throwable) {
            if (existing != null) recordsById[pluginId] = existing else recordsById.remove(pluginId)
            if (prevHttpMeta != null) updateHttpMetaById[pluginId] = prevHttpMeta else updateHttpMetaById.remove(pluginId)
            packageStorage.restoreMetadata(pluginId, prevStorage)
            packageStorage.deleteStagedRevision(staged)
            throw t
        }
        httpProxy.updatePluginPolicy(pluginId, installed.requestPolicy)
        httpProxy.updatePluginNetworkPolicy(pluginId, installed.networkPolicy)
        syncPluginSessionIdentity(installed)
        onPluginCommitted(installed.serverId, existing != null)
        rebuildPublishedStateLocked()
        runCatching { packageStorage.sweepSupersededAfterCommit(staged) }
    }

    suspend fun setEnabled(
        pluginId: String,
        enabled: Boolean,
        onDisabled: (ServerId) -> Unit,
    ) = mutationMutex.withLock {
        val current = recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
        if (current.enabled == enabled) return@withLock
        if (!enabled) onDisabled(current.serverId)
        recordsById[pluginId] = current.copy(
            enabled = enabled,
            lxEnhancerInfo = current.lxEnhancerInfo?.copy(enabled = enabled),
            updatedAtEpochMs = clockMs(),
        )
        persistAndPublishLocked()
    }

    suspend fun removePlugin(
        pluginId: String,
        onCleanupLocked: (InstalledPlugin) -> Unit,
    ): ServerId? = mutationMutex.withLock {
        val removed = recordsById.remove(pluginId) ?: return@withLock null
        onCleanupLocked(removed)
        packageStorage.deletePluginFiles(pluginId)
        updateHttpMetaById.remove(pluginId)
        if (removed.isLxEnhancer) {
            for ((id, plugin) in recordsById.entries.toList()) {
                if (plugin.attachedEnhancerId == pluginId) {
                    recordsById[id] = plugin.copy(attachedEnhancerId = null, updatedAtEpochMs = clockMs())
                }
            }
        }
        persistAndPublishLocked()
        removed.serverId
    }

    suspend fun attachEnhancer(
        primaryPluginId: String,
        enhancerPluginId: String?,
        onStreamsInvalidated: (ServerId) -> Unit,
    ) = mutationMutex.withLock {
        val primary = recordsById[primaryPluginId] ?: error("Primary plugin '$primaryPluginId' is not installed")
        require(primary.isPrimarySource) { "Plugin '$primaryPluginId' is not a primary source" }
        if (enhancerPluginId != null) {
            val enhancer = recordsById[enhancerPluginId] ?: error("LX enhancer '$enhancerPluginId' is not installed")
            require(enhancer.isLxEnhancer) { "Plugin '$enhancerPluginId' is not an LX enhancer" }
        }
        recordsById[primaryPluginId] = primary.copy(
            attachedEnhancerId = enhancerPluginId,
            updatedAtEpochMs = clockMs(),
        )
        onStreamsInvalidated(primary.serverId)
        persistAndPublishLocked()
    }

    suspend fun updateAuthState(
        pluginId: String,
        state: PluginAuthState,
        forceBumpRevision: Boolean,
        onBumpRevision: () -> Unit,
    ) = mutationMutex.withLock {
        val current = recordsById[pluginId] ?: return@withLock
        val changed = current.authState.loggedIn != state.loggedIn || current.authState.account != state.account
        recordsById[pluginId] = current.copy(authState = state, updatedAtEpochMs = clockMs())
        rebuildPublishedStateLocked()
        if (forceBumpRevision || changed) onBumpRevision()
    }

    suspend fun exportBackupEntries(includeLocalScripts: Boolean): List<PluginBackupEntry> =
        mutationMutex.withLock {
            recordsById.values.map { plugin ->
                val includeLocal = includeLocalScripts && plugin.srcUrl.isNullOrBlank()
                PluginBackupEntry(
                    pluginId = plugin.pluginId,
                    name = plugin.name,
                    srcUrl = plugin.srcUrl,
                    version = plugin.version,
                    enabled = plugin.enabled,
                    attachedEnhancerId = plugin.attachedEnhancerId,
                    kind = plugin.kind,
                    localScriptSource = if (includeLocal && plugin.packageFormat == PluginPackageFormat.SINGLE_JS) packageStorage.exportLocalScriptSource(plugin.pluginId) else null,
                    localPackageBase64 = if (includeLocal && plugin.packageFormat == PluginPackageFormat.ZIP_PACKAGE) packageStorage.exportLocalPackageBase64(plugin.pluginId) else null,
                )
            }
        }

    /**
     * Re-resolves localized metadata (`name`, `description`, `userVariables`, `librarySections`,
     * `customSearchTabs`, `webAuth.hint`, `qrAuth.hint`) for every installed plugin from persisted
     * `packages/<pluginId>/plugin.json` + `locales/<lang>.json` (for `ZIP_PACKAGE`) or stored `.js`
     * script `i18n` map (for `SINGLE_JS`), without reinstalling or touching credentials/storage.
     */
    suspend fun refreshLocalizedMetadata(): Boolean {
        val snapshot = mutationMutex.withLock { recordsById.values.toList() }
        if (snapshot.isEmpty()) return false

        val updates = LinkedHashMap<String, InstalledPlugin>()
        for (plugin in snapshot) {
            val relocalized = runSuspendCatching {
                when (plugin.packageFormat) {
                    PluginPackageFormat.ZIP_PACKAGE -> {
                        val manifestAndLocales = packageStorage.loadManifestAndLocales(plugin.pluginId)
                        val fastRelocalized = manifestAndLocales?.let { (manifest, locales) ->
                            musicFreeAdapter.relocalizePackageMetadata(plugin, manifest, locales)
                        }
                        fastRelocalized ?: run {
                            val zipBytes = packageStorage.repackPackageZipBytes(plugin.pluginId)
                                ?: return@runSuspendCatching null
                            val extracted = PluginZipExtractor.extractFromZipBytes(zipBytes)
                            val preview = musicFreeAdapter.inspectPackage(
                                pkg = extracted,
                                srcUrl = plugin.srcUrl,
                                enforceMinHostVersion = false,
                            )
                            applyLocalizedPreview(plugin, preview)
                        }
                    }
                    PluginPackageFormat.SINGLE_JS -> {
                        val scriptCode = packageStorage.readSingleJsFromDisk(plugin.pluginId)
                            ?: return@runSuspendCatching null
                        val preview = musicFreeAdapter.inspectScript(
                            sourceCode = scriptCode,
                            srcUrl = plugin.srcUrl,
                            enforceMinHostVersion = false,
                        )
                        applyLocalizedPreview(plugin, preview)
                    }
                }
            }.getOrNull() ?: continue

            if (relocalized != plugin) {
                updates[plugin.pluginId] = relocalized
            }
        }

        if (updates.isEmpty()) return false
        mutationMutex.withLock {
            var changed = false
            for ((pluginId, updated) in updates) {
                val latest = recordsById[pluginId] ?: continue
                recordsById[pluginId] = latest.copy(
                    name = updated.name,
                    description = updated.description,
                    authSpec = updated.authSpec,
                    librarySections = updated.librarySections,
                    customSearchTabs = updated.customSearchTabs,
                    lxEnhancerInfo = latest.lxEnhancerInfo?.copy(
                        name = updated.name,
                        description = updated.description,
                    ),
                )
                changed = true
            }
            if (changed) {
                persistAndPublishLocked()
            }
            return changed
        }
    }

    private fun applyLocalizedPreview(
        current: InstalledPlugin,
        preview: PluginPreviewInfo,
    ): InstalledPlugin = current.copy(
        name = preview.name,
        description = preview.description,
        authSpec = current.authSpec.copy(
            userVariables = preview.authSpec.userVariables,
            webAuth = preview.authSpec.webAuth ?: current.authSpec.webAuth,
            qrAuth = if (current.authSpec.qrAuth != null) {
                preview.authSpec.qrAuth ?: current.authSpec.qrAuth
            } else {
                null
            },
        ),
        librarySections = preview.librarySections,
        customSearchTabs = preview.customSearchTabs,
        lxEnhancerInfo = current.lxEnhancerInfo?.copy(
            name = preview.name,
            description = preview.description,
        ),
    )

    /**
     * Silently re-inspects installed `SINGLE_JS` scripts and `ZIP_PACKAGE` archives when migrating
     * `registry.json` to [CURRENT_REGISTRY_VERSION] so already-installed plugins discover newly
     * added capability flags without touching Keystore-encrypted cookies, `userVariables`, or auth state.
     */
    private suspend fun silentlyReinspectLegacyPlugins(
        candidates: List<LegacyMigrationCandidate>,
        fallbackVersion: Int = LEGACY_REGISTRY_VERSION,
    ) {
        var allSucceeded = true
        var anyUpdated = false
        for (candidate in candidates) {
            val preview = runSuspendCatching {
                when (candidate.packageFormat) {
                    PluginPackageFormat.SINGLE_JS -> {
                        val scriptCode = packageStorage.readSingleJsFromDisk(candidate.pluginId)
                            ?: error("Missing script for '${candidate.pluginId}'")
                        musicFreeAdapter.inspectScript(
                            sourceCode = scriptCode,
                            srcUrl = candidate.srcUrl,
                            enforceMinHostVersion = false,
                        )
                    }
                    PluginPackageFormat.ZIP_PACKAGE -> {
                        val zipBytes = packageStorage.repackPackageZipBytes(candidate.pluginId)
                            ?: error("Missing package files for '${candidate.pluginId}'")
                        val extracted = PluginZipExtractor.extractFromZipBytes(zipBytes)
                        musicFreeAdapter.inspectPackage(
                            pkg = extracted,
                            srcUrl = candidate.srcUrl,
                            enforceMinHostVersion = false,
                        )
                    }
                }
            }.getOrNull()
            if (preview == null) {
                allSucceeded = false
                continue
            }
            mutationMutex.withLock {
                val latest = recordsById[candidate.pluginId] ?: return@withLock
                if (candidate.expectedSha256 != null &&
                    packageStorage.contentSha256(candidate.pluginId) != candidate.expectedSha256
                ) {
                    return@withLock
                }
                val normalizedPolicy = preview.requestPolicy.normalized()
                val normalizedNetworkPolicy = preview.networkPolicy.normalized()
                val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) {
                    normalizedPolicy.applyTo(preview.capabilities)
                } else {
                    preview.capabilities
                }
                val updated = latest.copy(
                    name = preview.name,
                    author = preview.author ?: latest.author,
                    version = preview.version ?: latest.version,
                    description = preview.description ?: latest.description,
                    srcUrl = preview.srcUrl ?: latest.srcUrl,
                    kind = preview.kind,
                    capabilities = effectiveCapabilities,
                    supportedSearchTypes = preview.supportedSearchTypes,
                    declaredDomains = preview.declaredDomains,
                    authSpec = preview.authSpec,
                    requestPolicy = normalizedPolicy,
                    defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
                    networkPolicy = normalizedNetworkPolicy,
                    requestHeaders = preview.requestHeaders,
                    minHostVersion = preview.minHostVersion,
                    librarySections = preview.librarySections,
                    hiddenLibraryCategories = preview.hiddenLibraryCategories,
                    customSearchTabs = preview.customSearchTabs,
                    lxEnhancerInfo = preview.lxEnhancerInfo?.copy(
                        pluginId = latest.pluginId,
                        enabled = latest.enabled,
                    ),
                    updatedAtEpochMs = clockMs(),
                )
                recordsById[candidate.pluginId] = updated
                httpProxy.updatePluginPolicy(candidate.pluginId, normalizedPolicy)
                httpProxy.updatePluginNetworkPolicy(candidate.pluginId, normalizedNetworkPolicy)
                syncPluginSessionIdentity(updated)
                anyUpdated = true
            }
        }
        mutationMutex.withLock {
            if (anyUpdated) {
                rebuildPublishedStateLocked()
            }
            if (allSucceeded) {
                persistRegistryLocked(version = CURRENT_REGISTRY_VERSION)
            } else if (anyUpdated) {
                persistRegistryLocked(version = fallbackVersion)
            }
        }
    }

    private fun syncPluginSessionIdentity(plugin: InstalledPlugin) {
        val persistedMeta = authCoordinator.loadPersistedSessionMetadata(plugin.pluginId)
        val effectiveUa = persistedMeta?.userAgent
            ?: plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveLang = persistedMeta?.acceptLanguage
        httpProxy.updatePluginSessionIdentity(
            pluginId = plugin.pluginId,
            userAgent = effectiveUa,
            acceptLanguage = effectiveLang,
        )
    }

    companion object {
        const val LEGACY_REGISTRY_VERSION = 1
        const val CURRENT_REGISTRY_VERSION = 5
        const val REGISTRY_RELATIVE_PATH = "registry.json"
    }
}

private fun InstalledPlugin.toDto(
    httpMeta: PluginUpdateHttpMeta? = null,
    entryModulePath: String? = null,
    iconFileName: String? = null,
    contentSha256: String? = null,
    activeRevision: String? = null,
): PersistedPluginRecordDto = PersistedPluginRecordDto(
    pluginId = pluginId,
    name = name,
    author = author,
    version = version,
    description = description,
    srcUrl = srcUrl,
    kind = kind,
    enabled = enabled,
    capabilities = capabilities,
    supportedSearchTypes = supportedSearchTypes.map { it.name },
    declaredDomains = declaredDomains.toList(),
    authSpec = PersistedAuthSpecDto(
        userVariables = authSpec.userVariables.map {
            PersistedUserVarDto(it.key, it.name, it.hint, it.secret, it.type.wireKey, it.options, it.safeHelpUrl)
        },
        webAuth = authSpec.webAuth?.let {
            PersistedWebAuthDto(
                loginUrl = it.loginUrl,
                userAgent = it.userAgent,
                cookieDomains = it.cookieDomains.toList(),
                requiredCookies = it.requiredCookies.toList(),
                captureCookies = it.captureCookies.toList(),
                targetCookieVariable = it.targetCookieVariable,
                hint = it.hint,
                successUrlPatterns = it.successUrlPatterns.toList(),
                autoCapture = it.autoCapture,
            )
        },
        qrAuth = authSpec.qrAuth?.let { PersistedQrAuthDto(it.pollIntervalMs, it.hint) },
        supportsAuthStatus = authSpec.supportsAuthStatus,
        supportsLogout = authSpec.supportsLogout,
    ),
    requestPolicy = requestPolicy.normalized(),
    defaultAudioByteCachePolicy = defaultAudioByteCachePolicy.name,
    defaultUrlCachePolicy = defaultUrlCachePolicy.name,
    networkPolicy = networkPolicy.normalized(),
    requestHeaders = requestHeaders,
    minHostVersion = minHostVersion,
    etag = httpMeta?.etag,
    lastModified = httpMeta?.lastModified,
    lastUpdateCheckMs = lastUpdateCheckMs,
    availableUpdateVersion = availableUpdateVersion,
    attachedEnhancerId = attachedEnhancerId,
    lxInfo = lxEnhancerInfo?.let { info ->
        PersistedLxInfoDto(
            supportedSourceKeys = info.supportedSourceKeys.toList(),
            supportedQualitiesBySource = info.supportedQualitiesBySource.mapValues { (_, list) -> list.map { it.wireKey } },
        )
    },
    installedAtEpochMs = installedAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
    packageFormat = packageFormat,
    entryModulePath = entryModulePath,
    iconFileName = iconFileName,
    packageFileCount = packageFileCount,
    contentSha256 = contentSha256,
    activeRevision = activeRevision,
    librarySections = librarySections.toList(),
    hiddenLibraryCategories = hiddenLibraryCategories.toList(),
    customSearchTabs = customSearchTabs.toList(),
)

private fun PersistedPluginRecordDto.toDomain(
    authState: PluginAuthState,
    resolvedIconFilePath: String? = null,
    resolvedPackageFileCount: Int = packageFileCount.coerceAtLeast(1),
    resolvedContentSha256: String? = contentSha256,
): InstalledPlugin {
    val normalizedPolicy = requestPolicy.normalized()
    val domainCaps = if (kind == PluginKind.PRIMARY) normalizedPolicy.applyTo(capabilities) else capabilities
    val domainAuthSpec = PluginAuthSpec(
        userVariables = authSpec.userVariables.map {
            val parsedType = PluginVariableType.fromWireKey(it.type)
            val effectiveSecret = it.secret || parsedType == PluginVariableType.PASSWORD
            val resolvedType = when {
                effectiveSecret -> PluginVariableType.PASSWORD
                parsedType != null -> parsedType
                else -> PluginVariableType.TEXT
            }
            PluginUserVariableSpec(
                key = it.key,
                name = it.name,
                hint = it.hint,
                secret = effectiveSecret,
                type = resolvedType,
                options = it.options,
                helpUrl = it.helpUrl?.trim()?.takeIf { url ->
                    url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
                },
            )
        }.toImmutableList(),
        webAuth = authSpec.webAuth?.let {
            PluginWebAuthSpec(
                loginUrl = it.loginUrl,
                userAgent = it.userAgent,
                cookieDomains = it.cookieDomains.toImmutableList(),
                requiredCookies = it.requiredCookies.toImmutableList(),
                captureCookies = it.captureCookies.toList().toImmutableList(),
                targetCookieVariable = it.targetCookieVariable,
                hint = it.hint,
                successUrlPatterns = it.successUrlPatterns.toImmutableList(),
                autoCapture = it.autoCapture,
            )
        },
        qrAuth = authSpec.qrAuth?.let {
            PluginQrAuthSpec(it.pollIntervalMs.coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS), it.hint)
        },
        supportsAuthStatus = authSpec.supportsAuthStatus,
        supportsLogout = authSpec.supportsLogout,
    )
    val domainLxInfo = if (kind == PluginKind.LX_ENHANCER) {
        PluginLxEnhancerInfo(
            pluginId = pluginId,
            name = name,
            version = version,
            author = author,
            description = description,
            srcUrl = srcUrl,
            supportedSourceKeys = lxInfo?.supportedSourceKeys.orEmpty().toImmutableSet(),
            supportedQualitiesBySource = lxInfo?.supportedQualitiesBySource.orEmpty().mapValues { (_, list) ->
                list.mapNotNull { AudioQualityTier.fromWireKey(it) }.toImmutableList()
            }.toImmutableMap(),
            enabled = enabled,
        )
    } else {
        null
    }

    return InstalledPlugin(
        pluginId = pluginId,
        serverId = ServerId.forPlugin(pluginId),
        name = name,
        author = author,
        version = version,
        description = description,
        srcUrl = srcUrl,
        kind = kind,
        enabled = enabled,
        capabilities = domainCaps,
        supportedSearchTypes = supportedSearchTypes.mapNotNull { runCatching { PluginSearchType.valueOf(it) }.getOrNull() }.toImmutableSet(),
        declaredDomains = declaredDomains.toImmutableList(),
        authSpec = domainAuthSpec,
        authState = authState,
        requestPolicy = normalizedPolicy,
        defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(defaultAudioByteCachePolicy) ?: StreamCachePolicy.ALLOW,
        defaultUrlCachePolicy = StreamCachePolicy.fromWireKey(defaultUrlCachePolicy) ?: StreamCachePolicy.NO_STORE,
        networkPolicy = networkPolicy.normalized(),
        requestHeaders = requestHeaders,
        minHostVersion = minHostVersion,
        availableUpdateVersion = availableUpdateVersion,
        lastUpdateCheckMs = lastUpdateCheckMs,
        attachedEnhancerId = attachedEnhancerId,
        lxEnhancerInfo = domainLxInfo,
        installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        packageFormat = packageFormat,
        iconFilePath = resolvedIconFilePath,
        packageFileCount = resolvedPackageFileCount,
        librarySections = librarySections.toImmutableList(),
        hiddenLibraryCategories = hiddenLibraryCategories.toImmutableList(),
        customSearchTabs = customSearchTabs.toImmutableList(),
        contentSha256 = resolvedContentSha256,
    )
}
