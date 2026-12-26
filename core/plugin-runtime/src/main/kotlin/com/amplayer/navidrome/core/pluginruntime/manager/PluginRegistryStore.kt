package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private data class LegacyMigrationCandidate(
    val packageId: String,
    val packageFormat: PluginPackageFormat,
    val srcUrl: String?,
    val expectedSha256: String?,
)

internal data class PackageInstallOutcome(
    val installedPackage: InstalledPluginPackage,
    val packageRecord: InstalledPackageRecord,
    val primaryInstance: InstalledPlugin?,
    val replacedExisting: Boolean,
)

/**
 * Owns atomic `registry.json` v6 persistence (shared packages + per-instance records), lock-free
 * [recordsSnapshot] reads, seamless v5 -> v6 schema upgrade, and legacy v1-v4 silent re-inspection.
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
    private val onInstanceNetworkSyncLocked: (InstalledPlugin) -> Unit = {},
) {
    val mutationMutex = Mutex()
    val packagesById = LinkedHashMap<String, InstalledPackageRecord>()
    val recordsById = LinkedHashMap<String, InstalledPlugin>()

    @Volatile
    var recordsSnapshot: ImmutableMap<String, InstalledPlugin> = persistentMapOf()
        private set

    val updateHttpMetaById = ConcurrentHashMap<String, PluginUpdateHttpMeta>()
    val pendingUpdateMetaBySha = ConcurrentHashMap<String, PluginUpdateHttpMeta>()

    private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
    val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins.asStateFlow()

    private val _installedPackages = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(persistentListOf())
    val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = _installedPackages.asStateFlow()

    @Volatile
    private var registryMigrationJob: Job? = null

    suspend fun awaitRegistryMigration() {
        registryMigrationJob?.join()
    }

    suspend fun <T> withLock(block: suspend () -> T): T = mutationMutex.withLock { block() }

    fun loadFromDisk(onBootGhostCleanup: (InstalledPlugin) -> Unit = {}) {
        val raw = fileStore.readPlainText(REGISTRY_RELATIVE_PATH)
        val fileDto = raw?.let { runCatching { json.decodeFromString(PluginRegistryFileDto.serializer(), it) }.getOrNull() }
        if (fileDto == null) {
            packageStorage.recoverAndSweepOnBoot(emptyMap())
            return
        }

        packagesById.clear()
        recordsById.clear()
        packageStorage.clearAll()
        updateHttpMetaById.clear()

        val packageDtos = LinkedHashMap<String, PersistedPluginPackageDto>()
        for (pkgDto in fileDto.packages) {
            packageDtos[pkgDto.packageId] = pkgDto
        }
        for (pluginDto in fileDto.plugins) {
            val pkgId = pluginDto.resolvedPackageId()
            if (pkgId !in packageDtos) {
                packageDtos[pkgId] = pluginDto.synthesizePackageDto()
            }
        }

        val activeRevisions = LinkedHashMap<String, ActiveRevisionEntry>(packageDtos.size)
        for ((pkgId, pkgDto) in packageDtos) {
            val hydrated = packageStorage.hydrateOnBoot(
                pluginId = pkgId,
                packageFormat = pkgDto.packageFormat,
                dtoPackageFileCount = pkgDto.packageFileCount,
                dtoIconFileName = pkgDto.iconFileName,
                dtoContentSha256 = pkgDto.contentSha256,
                dtoActiveRevision = pkgDto.activeRevision,
            ) ?: continue
            val pkgRecord = pkgDto.toDomain(
                resolvedIconFilePath = hydrated.iconFilePath,
                resolvedPackageFileCount = hydrated.packageFileCount,
                resolvedContentSha256 = hydrated.contentSha256,
            )
            packagesById[pkgId] = pkgRecord
            activeRevisions[pkgId] = ActiveRevisionEntry(pkgRecord.packageFormat, hydrated.activeRevision)
            if (pkgDto.etag != null || pkgDto.lastModified != null) {
                updateHttpMetaById[pkgId] = PluginUpdateHttpMeta(etag = pkgDto.etag, lastModified = pkgDto.lastModified)
            }
        }

        for (dto in fileDto.plugins) {
            val pkgId = dto.resolvedPackageId()
            val pkgRecord = packagesById[pkgId] ?: continue
            val authState = authCoordinator.loadPersistedAuthState(dto.pluginId)
            val installed = dto.toDomain(
                authState = authState,
                resolvedIconFilePath = pkgRecord.iconFilePath,
                resolvedPackageFileCount = pkgRecord.packageFileCount,
                resolvedContentSha256 = pkgRecord.contentSha256,
                packageRecord = pkgRecord,
            )
            recordsById[installed.pluginId] = installed
            if ((dto.etag != null || dto.lastModified != null) && !updateHttpMetaById.containsKey(pkgId)) {
                updateHttpMetaById[pkgId] = PluginUpdateHttpMeta(etag = dto.etag, lastModified = dto.lastModified)
            }
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
            httpProxy.updatePluginNetworkPolicy(installed.pluginId, installed.networkPolicy)
            syncPluginSessionIdentity(installed)
            onInstanceNetworkSyncLocked(installed)
        }

        var prunedGhostsOnBoot = false
        for (pkgId in packagesById.keys.toList()) {
            if (pruneUnconfiguredGhostInstancesLocked(pkgId, onBootGhostCleanup).isNotEmpty()) {
                prunedGhostsOnBoot = true
            }
        }
        packageStorage.recoverAndSweepOnBoot(activeRevisions)
        rebuildPublishedStateLocked()

        val hasEntries = packagesById.isNotEmpty() || recordsById.isNotEmpty()
        if (fileDto.version < V5_REGISTRY_VERSION && hasEntries) {
            val candidates = packagesById.values.map { p ->
                LegacyMigrationCandidate(p.packageId, p.packageFormat, p.srcUrl, packageStorage.contentSha256(p.packageId))
            }
            val previousVersion = fileDto.version.coerceAtMost(V5_REGISTRY_VERSION - 1)
            registryMigrationJob = migrationScope.launch {
                silentlyReinspectLegacyPlugins(candidates, fallbackVersion = previousVersion)
            }
        } else if (hasEntries && (prunedGhostsOnBoot || fileDto.version < CURRENT_REGISTRY_VERSION || fileDto.packages.isEmpty())) {
            persistRegistryLocked(version = CURRENT_REGISTRY_VERSION)
        }
    }

    fun persistRegistryLocked(version: Int = CURRENT_REGISTRY_VERSION) {
        val dto = PluginRegistryFileDto(
            version = version,
            packages = packagesById.values.map { pkg ->
                val id = pkg.packageId
                pkg.toDto(
                    httpMeta = updateHttpMetaById[id], entryModulePath = packageStorage.entryModulePath(id),
                    iconFileName = packageStorage.iconFileName(id),
                    contentSha256 = packageStorage.contentSha256(id) ?: pkg.contentSha256,
                    activeRevision = packageStorage.activeRevision(id),
                )
            },
            plugins = recordsById.values.map { plugin ->
                val id = plugin.packageId
                plugin.toDto(
                    httpMeta = updateHttpMetaById[id], entryModulePath = packageStorage.entryModulePath(id),
                    iconFileName = packageStorage.iconFileName(id),
                    contentSha256 = packageStorage.contentSha256(id) ?: plugin.contentSha256,
                    activeRevision = packageStorage.activeRevision(id),
                )
            },
        )
        fileStore.writePlainText(REGISTRY_RELATIVE_PATH, json.encodeToString(PluginRegistryFileDto.serializer(), dto))
    }

    fun rebuildPublishedStateLocked() {
        recordsSnapshot = recordsById.toImmutableMap()
        val pluginList = recordsById.values.toList()
        _installedPlugins.value = pluginList.toImmutableList()
        val scopeKeysByPackage = LinkedHashMap<String, MutableList<String>>()
        for (plugin in pluginList) {
            scopeKeysByPackage.getOrPut(plugin.packageId) { ArrayList() }.add(plugin.pluginId)
        }
        _installedPackages.value = packagesById.values.map { pkg ->
            pkg.toPublicPackage(scopeKeysByPackage[pkg.packageId].orEmpty())
        }.toImmutableList()
        onSourcesPublishedLocked(pluginList)
    }

    fun persistAndPublishLocked(version: Int = CURRENT_REGISTRY_VERSION) {
        persistRegistryLocked(version)
        rebuildPublishedStateLocked()
    }

    suspend fun installConfirmed(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions = PluginInstallOptions(),
        autoCreateInstance: Boolean? = options.autoCreateInstance,
        onInstancesCommitted: (List<InstalledPlugin>, Boolean) -> Unit,
    ): PluginImportResult {
        val outcome = installPackageConfirmed(
            preview = preview,
            options = options,
            autoCreateInstance = autoCreateInstance,
            onInstancesCommitted = onInstancesCommitted,
        )
        val primary = outcome.primaryInstance
        val templatePlugin = primary ?: outcome.packageRecord.createInstanceRecord(
            scopeKey = outcome.installedPackage.packageId,
            serverId = ServerId.forPlugin(outcome.installedPackage.packageId),
            instanceId = null,
            displayName = outcome.installedPackage.name,
            authState = PluginAuthState(),
            enabled = false,
            installedAt = outcome.installedPackage.installedAtEpochMs,
            updatedAt = outcome.installedPackage.updatedAtEpochMs,
        )
        return PluginImportResult(
            plugin = templatePlugin,
            replacedExisting = outcome.replacedExisting,
            warnings = preview.warnings,
            installedPackage = outcome.installedPackage,
            createdInstance = primary != null,
        )
    }

    suspend fun installPackageConfirmed(
        preview: PluginPreviewInfo,
        options: PluginInstallOptions = PluginInstallOptions(),
        autoCreateInstance: Boolean? = null,
        onInstancesCommitted: (List<InstalledPlugin>, Boolean) -> Unit,
    ): PackageInstallOutcome = mutationMutex.withLock {
        val now = clockMs()
        val packageId = preview.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
        val existingPkg = packagesById[packageId]
        val existingInstances = recordsById.values.filter { it.packageId == packageId }
        val replacedExisting = existingPkg != null || existingInstances.isNotEmpty()
        val staged = packageStorage.stageRevision(preview)
        val resolvedSrcUrl = preview.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (options.preserveExistingSrcUrl) existingPkg?.srcUrl ?: existingInstances.firstOrNull()?.srcUrl else null
        val nextPkg = buildPackageRecordFromPreview(preview, staged, existingPkg, resolvedSrcUrl, now)
        val effectiveAutoCreate = autoCreateInstance ?: options.autoCreateInstance ?: !nextPkg.supportsMultiInstance

        val nextInstances: List<InstalledPlugin> = when {
            existingInstances.isNotEmpty() -> existingInstances.map { existing ->
                val persistedAuth = authCoordinator.loadPersistedAuthState(existing.pluginId)
                nextPkg.applyUpgradeToInstance(existing, now).copy(authState = persistedAuth)
            }
            nextPkg.supportsMultiInstance && !effectiveAutoCreate -> emptyList()
            nextPkg.supportsMultiInstance -> {
                val instId = generateInstanceIdLocked(packageId, nextPkg.name, now)
                val scopeKey = "$packageId${ServerId.INSTANCE_SEPARATOR}$instId"
                listOf(
                    nextPkg.createInstanceRecord(
                        scopeKey = scopeKey, serverId = ServerId.forPluginInstance(packageId, instId),
                        instanceId = instId, displayName = nextPkg.name,
                        authState = PluginAuthState(), installedAt = now, updatedAt = now,
                    ),
                )
            }
            else -> {
                val persistedAuth = if (existingPkg != null) authCoordinator.loadPersistedAuthState(packageId) else PluginAuthState()
                listOf(
                    nextPkg.createInstanceRecord(
                        scopeKey = packageId, serverId = ServerId.forPlugin(packageId),
                        instanceId = null, displayName = nextPkg.name,
                        authState = persistedAuth, installedAt = existingPkg?.installedAtEpochMs ?: now, updatedAt = now,
                    ),
                )
            }
        }

        commitPackageStagedLocked(
            packageRecord = nextPkg, existingPkg = existingPkg, nextInstances = nextInstances,
            existingInstances = existingInstances, staged = staged,
            pendingMeta = pendingUpdateMetaBySha.remove(preview.sha256Digest),
            replacedExisting = replacedExisting, onInstancesCommitted = onInstancesCommitted,
        )
        val publicPkg = nextPkg.toPublicPackage(nextInstances.map { it.pluginId })
        PackageInstallOutcome(publicPkg, nextPkg, nextInstances.firstOrNull(), replacedExisting)
    }

    private fun commitPackageStagedLocked(
        packageRecord: InstalledPackageRecord,
        existingPkg: InstalledPackageRecord?,
        nextInstances: List<InstalledPlugin>,
        existingInstances: List<InstalledPlugin>,
        staged: StagedPluginRevision,
        pendingMeta: PluginUpdateHttpMeta?,
        replacedExisting: Boolean,
        onInstancesCommitted: (List<InstalledPlugin>, Boolean) -> Unit,
    ) {
        val packageId = packageRecord.packageId
        val prevStorage = packageStorage.snapshotMetadata(packageId)
        val prevHttpMeta = updateHttpMetaById[packageId]
        val prevByScope = existingInstances.associateBy { it.pluginId }

        packagesById[packageId] = packageRecord
        for (inst in nextInstances) {
            recordsById[inst.pluginId] = inst
        }
        if (pendingMeta != null) updateHttpMetaById[packageId] = pendingMeta
        packageStorage.applyStagedInMemory(staged)
        try {
            persistRegistryLocked()
        } catch (t: Throwable) {
            if (existingPkg != null) packagesById[packageId] = existingPkg else packagesById.remove(packageId)
            for (inst in nextInstances) {
                val prev = prevByScope[inst.pluginId]
                if (prev != null) recordsById[inst.pluginId] = prev else recordsById.remove(inst.pluginId)
            }
            if (prevHttpMeta != null) updateHttpMetaById[packageId] = prevHttpMeta else updateHttpMetaById.remove(packageId)
            packageStorage.restoreMetadata(packageId, prevStorage)
            packageStorage.deleteStagedRevision(staged)
            throw t
        }
        for (inst in nextInstances) {
            httpProxy.updatePluginPolicy(inst.pluginId, inst.requestPolicy)
            httpProxy.updatePluginNetworkPolicy(inst.pluginId, inst.networkPolicy)
            syncPluginSessionIdentity(inst)
            onInstanceNetworkSyncLocked(inst)
        }
        onInstancesCommitted(nextInstances, replacedExisting)
        rebuildPublishedStateLocked()
        runCatching { packageStorage.sweepSupersededAfterCommit(staged) }
    }

    suspend fun createInstance(
        packageId: String,
        instanceName: String,
        instanceId: String? = null,
    ): InstalledPlugin = mutationMutex.withLock {
        val cleanPkgId = packageId.trim()
        val cleanName = instanceName.trim()
        require(ServerId.isValidPluginPackageId(cleanPkgId)) { "Invalid plugin package id: '$cleanPkgId'" }
        require(cleanName.isNotEmpty()) { "Instance name must not be blank" }
        val pkg = packagesById[cleanPkgId] ?: error("Plugin package '$cleanPkgId' is not installed")
        require(pkg.supportsMultiInstance) { "Plugin package '$cleanPkgId' does not support multiple instances" }
        require(pkg.kind == PluginKind.PRIMARY) { "Only primary source packages support multiple instances" }

        val now = clockMs()
        val resolvedInstanceId = if (instanceId != null) {
            val trimmed = instanceId.trim()
            require(ServerId.isValidPluginInstanceId(trimmed)) { "Invalid plugin instance id: '$trimmed'" }
            trimmed
        } else {
            generateInstanceIdLocked(cleanPkgId, cleanName, now)
        }
        val scopeKey = "$cleanPkgId${ServerId.INSTANCE_SEPARATOR}$resolvedInstanceId"
        require(scopeKey !in recordsById) { "Plugin instance '$scopeKey' already exists" }

        val created = pkg.createInstanceRecord(
            scopeKey = scopeKey,
            serverId = ServerId.forPluginInstance(cleanPkgId, resolvedInstanceId),
            instanceId = resolvedInstanceId,
            displayName = cleanName,
            authState = authCoordinator.loadPersistedAuthState(scopeKey),
            installedAt = now,
            updatedAt = now,
        )
        recordsById[scopeKey] = created
        try {
            persistRegistryLocked()
        } catch (t: Throwable) {
            recordsById.remove(scopeKey)
            throw t
        }
        httpProxy.updatePluginPolicy(scopeKey, created.requestPolicy)
        httpProxy.updatePluginNetworkPolicy(scopeKey, created.networkPolicy)
        syncPluginSessionIdentity(created)
        onInstanceNetworkSyncLocked(created)
        rebuildPublishedStateLocked()
        created
    }

    suspend fun renameInstance(
        instanceScopeKey: String,
        newName: String,
    ): InstalledPlugin = mutationMutex.withLock {
        val cleanName = newName.trim()
        require(cleanName.isNotEmpty()) { "Instance name must not be blank" }
        val current = recordsById[instanceScopeKey] ?: error("Plugin instance '$instanceScopeKey' is not installed")
        val updated = current.copy(name = cleanName, updatedAtEpochMs = clockMs())
        recordsById[instanceScopeKey] = updated
        persistAndPublishLocked()
        updated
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

    suspend fun removeInstance(
        instanceScopeKey: String,
        onCleanupLocked: (InstalledPlugin) -> Unit,
    ): ServerId? = mutationMutex.withLock {
        val removed = recordsById.remove(instanceScopeKey) ?: return@withLock null
        onCleanupLocked(removed)
        detachEnhancerReferencesLocked(removed)
        val pkg = packagesById[removed.packageId]
        val hasSiblings = recordsById.values.any { it.packageId == removed.packageId }
        val keepPackage = (pkg?.supportsMultiInstance == true) || hasSiblings
        if (!keepPackage) {
            packagesById.remove(removed.packageId)
            packageStorage.deletePluginFiles(removed.packageId)
            updateHttpMetaById.remove(removed.packageId)
        }
        persistAndPublishLocked()
        removed.serverId
    }

    suspend fun removePackage(
        packageId: String,
        onCleanupInstanceLocked: (InstalledPlugin) -> Unit,
    ): List<Pair<String, ServerId>> = mutationMutex.withLock {
        val cleanPkgId = packageId.trim()
        val matchingInstances = recordsById.values.filter { it.packageId == cleanPkgId }
        if (matchingInstances.isEmpty() && cleanPkgId !in packagesById) return@withLock emptyList()

        val removedPairs = ArrayList<Pair<String, ServerId>>(matchingInstances.size)
        for (inst in matchingInstances) {
            recordsById.remove(inst.pluginId)
            onCleanupInstanceLocked(inst)
            detachEnhancerReferencesLocked(inst)
            removedPairs.add(inst.pluginId to inst.serverId)
        }
        packagesById.remove(cleanPkgId)
        packageStorage.deletePluginFiles(cleanPkgId)
        updateHttpMetaById.remove(cleanPkgId)
        persistAndPublishLocked()
        removedPairs
    }

    suspend fun pruneUnconfiguredGhostInstances(
        packageId: String,
        onCleanupLocked: (InstalledPlugin) -> Unit,
    ): List<Pair<String, ServerId>> = mutationMutex.withLock {
        val removed = pruneUnconfiguredGhostInstancesLocked(packageId.trim(), onCleanupLocked)
        if (removed.isNotEmpty()) persistAndPublishLocked()
        removed
    }

    private fun pruneUnconfiguredGhostInstancesLocked(
        packageId: String,
        onCleanupLocked: (InstalledPlugin) -> Unit,
    ): List<Pair<String, ServerId>> {
        val pkg = packagesById[packageId] ?: return emptyList()
        val matching = recordsById.values.filter { it.packageId == packageId }
        val ghostKeys = PluginGhostInstancePruner.findPrunableGhostScopeKeys(pkg, matching, authCoordinator::getUserVariables)
        if (ghostKeys.isEmpty()) return emptyList()
        val removed = ArrayList<Pair<String, ServerId>>(ghostKeys.size)
        for (scopeKey in ghostKeys) {
            val inst = recordsById.remove(scopeKey) ?: continue
            onCleanupLocked(inst)
            detachEnhancerReferencesLocked(inst)
            removed.add(inst.pluginId to inst.serverId)
        }
        return removed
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

    fun updatePackageCheckMetadataLocked(
        packageId: String,
        availableUpdateVersion: String?,
        lastUpdateCheckMs: Long,
        httpMeta: PluginUpdateHttpMeta? = null,
    ): Boolean {
        if (httpMeta != null && (httpMeta.etag != null || httpMeta.lastModified != null)) {
            updateHttpMetaById[packageId] = httpMeta
        }
        var changed = false
        packagesById[packageId]?.let { pkg ->
            packagesById[packageId] = pkg.copy(
                availableUpdateVersion = availableUpdateVersion,
                lastUpdateCheckMs = lastUpdateCheckMs,
            )
            changed = true
        }
        for ((scopeKey, rec) in recordsById.entries.toList()) {
            if (rec.packageId == packageId) {
                recordsById[scopeKey] = rec.copy(availableUpdateVersion = availableUpdateVersion, lastUpdateCheckMs = lastUpdateCheckMs)
                changed = true
            }
        }
        return changed
    }

    suspend fun exportBackupEntries(includeLocalScripts: Boolean): List<PluginBackupEntry> =
        mutationMutex.withLock {
            val exportedPackagePayloads = HashSet<String>()
            recordsById.values.map { plugin ->
                val isFirstForPackage = exportedPackagePayloads.add(plugin.packageId)
                val includeLocal = includeLocalScripts && plugin.srcUrl.isNullOrBlank() && isFirstForPackage
                val pkgId = plugin.packageId
                PluginBackupEntry(
                    pluginId = plugin.pluginId, name = plugin.name, srcUrl = plugin.srcUrl, version = plugin.version,
                    enabled = plugin.enabled, attachedEnhancerId = plugin.attachedEnhancerId, kind = plugin.kind,
                    localScriptSource = if (includeLocal && plugin.packageFormat == PluginPackageFormat.SINGLE_JS) packageStorage.exportLocalScriptSource(pkgId) else null,
                    localPackageBase64 = if (includeLocal && plugin.packageFormat == PluginPackageFormat.ZIP_PACKAGE) packageStorage.exportLocalPackageBase64(pkgId) else null,
                    packageId = pkgId.takeIf { plugin.isMultiInstance }, instanceId = plugin.instanceId,
                    instanceName = plugin.name.takeIf { plugin.instanceId != null }, supportsMultiInstance = plugin.supportsMultiInstance,
                )
            }
        }

    suspend fun refreshLocalizedMetadata(): Boolean {
        val snapshot = mutationMutex.withLock { recordsById.values.toList() }
        if (snapshot.isEmpty()) return false

        val updates = LinkedHashMap<String, InstalledPlugin>()
        val relocalizedByPackage = LinkedHashMap<String, InstalledPlugin>()
        for (plugin in snapshot) {
            val relocalized = relocalizedByPackage[plugin.packageId]?.let { template ->
                plugin.copy(
                    name = if (plugin.instanceId != null) plugin.name else template.name,
                    description = template.description,
                    authSpec = template.authSpec,
                    librarySections = template.librarySections,
                    customSearchTabs = template.customSearchTabs,
                    lxEnhancerInfo = plugin.lxEnhancerInfo?.copy(name = template.name, description = template.description),
                )
            } ?: runSuspendCatching {
                when (plugin.packageFormat) {
                    PluginPackageFormat.ZIP_PACKAGE -> {
                        val manifestAndLocales = packageStorage.loadManifestAndLocales(plugin.packageId)
                        val fastRelocalized = manifestAndLocales?.let { (manifest, locales) ->
                            musicFreeAdapter.relocalizePackageMetadata(plugin, manifest, locales)
                        }
                        fastRelocalized ?: run {
                            val zipBytes = packageStorage.repackPackageZipBytes(plugin.packageId)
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
                        val scriptCode = packageStorage.readSingleJsFromDisk(plugin.packageId)
                            ?: return@runSuspendCatching null
                        val preview = musicFreeAdapter.inspectScript(
                            sourceCode = scriptCode,
                            srcUrl = plugin.srcUrl,
                            enforceMinHostVersion = false,
                        )
                        applyLocalizedPreview(plugin, preview)
                    }
                }
            }.getOrNull()?.also { relocalizedByPackage[plugin.packageId] = it } ?: continue

            val effectiveUpdated = if (plugin.instanceId != null) relocalized.copy(name = plugin.name) else relocalized
            if (effectiveUpdated != plugin) {
                updates[plugin.pluginId] = effectiveUpdated
            }
        }

        if (updates.isEmpty()) return false
        mutationMutex.withLock {
            var changed = false
            for ((pkgId, template) in relocalizedByPackage) {
                packagesById[pkgId]?.let { pkg ->
                    packagesById[pkgId] = pkg.copy(
                        name = template.name,
                        description = template.description,
                        authSpec = template.authSpec,
                        librarySections = template.librarySections,
                        customSearchTabs = template.customSearchTabs,
                    )
                }
            }
            for ((pluginId, updated) in updates) {
                val latest = recordsById[pluginId] ?: continue
                recordsById[pluginId] = latest.copy(
                    name = if (latest.instanceId != null) latest.name else updated.name,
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
            if (changed) persistAndPublishLocked()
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
                        val scriptCode = packageStorage.readSingleJsFromDisk(candidate.packageId)
                            ?: error("Missing script for '${candidate.packageId}'")
                        musicFreeAdapter.inspectScript(
                            sourceCode = scriptCode,
                            srcUrl = candidate.srcUrl,
                            enforceMinHostVersion = false,
                        )
                    }
                    PluginPackageFormat.ZIP_PACKAGE -> {
                        val zipBytes = packageStorage.repackPackageZipBytes(candidate.packageId)
                            ?: error("Missing package files for '${candidate.packageId}'")
                        val extracted = PluginZipExtractor.extractFromZipBytes(zipBytes)
                        val inspected = musicFreeAdapter.inspectPackage(
                            pkg = extracted,
                            srcUrl = candidate.srcUrl,
                            enforceMinHostVersion = false,
                        )
                        val manifestMulti = parseManifestSupportsMultiInstance(extracted.manifestRawJson, json)
                        inspected.copy(supportsMultiInstance = inspected.supportsMultiInstance || manifestMulti)
                    }
                }
            }.getOrNull()
            if (preview == null) {
                allSucceeded = false
                continue
            }
            mutationMutex.withLock {
                val latestPkg = packagesById[candidate.packageId] ?: return@withLock
                if (candidate.expectedSha256 != null &&
                    packageStorage.contentSha256(candidate.packageId) != candidate.expectedSha256
                ) {
                    return@withLock
                }
                val now = clockMs()
                val normalizedPolicy = preview.requestPolicy.normalized()
                val normalizedNetworkPolicy = preview.networkPolicy.normalized()
                val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) {
                    normalizedPolicy.applyTo(preview.capabilities)
                } else {
                    preview.capabilities
                }
                val updatedPkg = latestPkg.copy(
                    name = preview.name,
                    author = preview.author ?: latestPkg.author,
                    version = preview.version ?: latestPkg.version,
                    description = preview.description ?: latestPkg.description,
                    srcUrl = preview.srcUrl ?: latestPkg.srcUrl,
                    kind = preview.kind,
                    supportsMultiInstance = preview.supportsMultiInstance || latestPkg.supportsMultiInstance,
                    capabilities = effectiveCapabilities,
                    supportedSearchTypes = preview.supportedSearchTypes,
                    declaredDomains = preview.declaredDomains,
                    authSpec = preview.authSpec,
                    requestPolicy = normalizedPolicy, scrobblePolicy = preview.scrobblePolicy.normalized(),
                    defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
                    networkPolicy = normalizedNetworkPolicy,
                    requestHeaders = preview.requestHeaders,
                    minHostVersion = preview.minHostVersion,
                    librarySections = preview.librarySections,
                    hiddenLibraryCategories = preview.hiddenLibraryCategories,
                    customSearchTabs = preview.customSearchTabs,
                    lxEnhancerInfo = preview.lxEnhancerInfo,
                    updatedAtEpochMs = now,
                )
                packagesById[candidate.packageId] = updatedPkg
                for ((scopeKey, latest) in recordsById.entries.toList()) {
                    if (latest.packageId != candidate.packageId) continue
                    val updated = updatedPkg.applyUpgradeToInstance(latest, now)
                    recordsById[scopeKey] = updated
                    httpProxy.updatePluginPolicy(scopeKey, normalizedPolicy)
                    httpProxy.updatePluginNetworkPolicy(scopeKey, normalizedNetworkPolicy)
                    syncPluginSessionIdentity(updated)
                    onInstanceNetworkSyncLocked(updated)
                }
                anyUpdated = true
            }
        }
        mutationMutex.withLock {
            if (anyUpdated) rebuildPublishedStateLocked()
            if (allSucceeded) {
                persistRegistryLocked(version = CURRENT_REGISTRY_VERSION)
            } else if (anyUpdated) {
                persistRegistryLocked(version = fallbackVersion)
            }
        }
    }

    private fun detachEnhancerReferencesLocked(removed: InstalledPlugin) {
        if (!removed.isLxEnhancer) return
        for ((id, plugin) in recordsById.entries.toList()) {
            if (plugin.attachedEnhancerId == removed.pluginId) {
                recordsById[id] = plugin.copy(attachedEnhancerId = null, updatedAtEpochMs = clockMs())
            }
        }
    }

    private fun generateInstanceIdLocked(packageId: String, instanceName: String, nowMs: Long): String {
        var attempt = 0
        while (true) {
            val seed = "$packageId|$instanceName|$nowMs|$attempt"
            val candidate = "inst_${MusicFreePluginAdapter.sha256Hex(seed).take(8)}"
            val scopeKey = "$packageId${ServerId.INSTANCE_SEPARATOR}$candidate"
            if (scopeKey !in recordsById) return candidate
            attempt++
        }
    }

    private fun syncPluginSessionIdentity(plugin: InstalledPlugin) {
        val persistedMeta = authCoordinator.loadPersistedSessionMetadata(plugin.pluginId)
        val effectiveUa = persistedMeta?.userAgent
            ?: plugin.authSpec.webAuth?.userAgent?.trim()?.takeIf { it.isNotEmpty() }
        httpProxy.updatePluginSessionIdentity(plugin.pluginId, effectiveUa, persistedMeta?.acceptLanguage)
    }

    companion object {
        const val LEGACY_REGISTRY_VERSION = 1
        const val V5_REGISTRY_VERSION = 5
        const val CURRENT_REGISTRY_VERSION = 6
        const val REGISTRY_RELATIVE_PATH = "registry.json"
    }
}
