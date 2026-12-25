package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.data.RecentlyPlayedContainerStorage
import com.amplayer.navidrome.data.RecentlyPlayedContainerStore
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Crash-recoverable, idempotent coordinator migrating legacy native Subsonic servers into
 * isolated multi-instance `weilox.navidrome` plugin instances without losing credentials,
 * multi-endpoint routes, TOFU pins, Room data, or permanent offline downloads.
 *
 * Security & durability invariants:
 * - Never deletes or mutates legacy servers when `weilox.navidrome` is not installed.
 * - Keeps decrypted credentials strictly in memory (never written to logs or temporary files).
 * - Deletes the legacy server entry only after database remapping and offline file relocation
 *   both succeed.
 */
@Singleton
class LegacySubsonicMigrationCoordinator internal constructor(
    private val serverRepository: ServerRepository,
    private val pluginManager: PluginManager?,
    private val tofuCertificateRegistry: TofuCertificateRegistry,
    private val offlineStorageDirs: OfflineStorageDirs,
    private val databaseRemapper: LegacyDatabaseRemapper = LegacyDatabaseRemapper.NoOp,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val recentlyPlayedContainerStore: RecentlyPlayedContainerStorage? = null,
) {
    @Inject
    constructor(
        serverRepository: ServerRepository,
        optionalPluginManager: Optional<PluginManager>,
        tofuCertificateRegistry: TofuCertificateRegistry,
        offlineStorageDirs: OfflineStorageDirs,
        optionalDatabaseRemapper: Optional<LegacyDatabaseRemapper>,
        recentlyPlayedContainerStore: RecentlyPlayedContainerStore,
    ) : this(
        serverRepository = serverRepository,
        pluginManager = optionalPluginManager.orElse(null),
        tofuCertificateRegistry = tofuCertificateRegistry,
        offlineStorageDirs = offlineStorageDirs,
        databaseRemapper = optionalDatabaseRemapper.orElse(LegacyDatabaseRemapper.NoOp),
        recentlyPlayedContainerStore = recentlyPlayedContainerStore,
    )

    private val migrationMutex = Mutex()
    private val inProgressIds = MutableStateFlow<Set<ServerId>>(emptySet())
    private val failureReasonsByServerId = MutableStateFlow<Map<ServerId, String>>(emptyMap())
    private val pendingRelocationCount = MutableStateFlow(0)

    val uiState: Flow<LegacyMigrationUiState> = combine(
        serverRepository.servers,
        pluginManager?.installedPackages ?: flowOf<ImmutableList<InstalledPluginPackage>>(persistentListOf()),
        inProgressIds,
        failureReasonsByServerId,
        pendingRelocationCount,
    ) { servers, packages, inProgress, failures, pendingRelocations ->
        val navidromePkg = packages.firstOrNull { it.packageId == NAVIDROME_PACKAGE_ID }
        val isInstalled = navidromePkg != null
        val candidates = servers
            .filter { it.isSubsonic }
            .map { config ->
                val targetId = LegacyMigrationIdMapper.targetServerId(config.id)
                val failureReason = failures[config.id]
                val status = when {
                    config.id in inProgress -> LegacyMigrationCandidateStatus.MIGRATING
                    !isInstalled -> LegacyMigrationCandidateStatus.PLUGIN_REQUIRED
                    failureReason != null -> LegacyMigrationCandidateStatus.FAILED
                    else -> LegacyMigrationCandidateStatus.READY
                }
                LegacyMigrationCandidate(
                    oldServerId = config.id,
                    targetServerId = targetId,
                    name = config.name,
                    primaryUrl = config.primaryUrl,
                    endpointCount = config.resolvedEndpoints().size.coerceAtLeast(1),
                    username = config.username,
                    authMode = config.authMode,
                    isActive = config.isActive,
                    hasPinnedCertificate = config.hasPinnedCertificate,
                    status = status,
                    errorMessage = failureReason,
                )
            }
            .toImmutableList()

        LegacyMigrationUiState(
            isNavidromePluginInstalled = isInstalled,
            installedNavidromeVersion = navidromePkg?.version,
            candidates = candidates,
            pendingOfflineRelocationCount = pendingRelocations,
            inProgressServerIds = inProgress.toImmutableSet(),
        )
    }

    /**
     * Migrates a single legacy Subsonic server [oldServerId] to
     * `plugin:weilox.navidrome@<deterministicInstanceId>`.
     */
    suspend fun migrateServer(oldServerId: ServerId): LegacyMigrationOutcome = migrationMutex.withLock {
        val manager = pluginManager
        val isNavidromeInstalled = manager != null &&
            manager.installedPackages.value.any { it.packageId == NAVIDROME_PACKAGE_ID }
        if (!isNavidromeInstalled) {
            return@withLock LegacyMigrationOutcome.PluginNotInstalled(oldServerId)
        }

        val config = serverRepository.servers.first().firstOrNull { it.id == oldServerId && it.isSubsonic }
            ?: return@withLock LegacyMigrationOutcome.ServerNotFound(oldServerId)

        inProgressIds.update { it + oldServerId }
        failureReasonsByServerId.update { it - oldServerId }
        try {
            executeMigrationLocked(manager = manager, config = config)
        } finally {
            inProgressIds.update { it - oldServerId }
        }
    }

    /**
     * Migrates every remaining legacy Subsonic server in deterministic order.
     */
    suspend fun migrateAllPending(): List<LegacyMigrationOutcome> {
        val pendingIds = serverRepository.servers.first()
            .filter { it.isSubsonic }
            .map { it.id }
        if (pendingIds.isEmpty()) return emptyList()
        return pendingIds.map { migrateServer(it) }
    }

    /**
     * Deletes all legacy native `ServerKind.SUBSONIC` server configs and their TOFU pins without
     * running a Room database rewrite, giving upgrading users a fast clean slate to re-add
     * servers via the Navidrome plugin.
     */
    suspend fun clearLegacyServers(): Result<Int> = migrationMutex.withLock {
        runSuspendCatching {
            val allServers = serverRepository.servers.first()
            val legacyServers = allServers.filter { it.isSubsonic }
            if (legacyServers.isEmpty()) return@runSuspendCatching 0

            val activeWasLegacy = legacyServers.any { it.isActive }
            val fallbackActive = if (activeWasLegacy) {
                allServers.firstOrNull { !it.isSubsonic }?.id
            } else {
                null
            }
            var cleared = 0
            for (legacy in legacyServers) {
                serverRepository.deleteServer(legacy.id)
                runSuspendCatching { tofuCertificateRegistry.removeEndpointPins(legacy.id) }
                runSuspendCatching { recentlyPlayedContainerStore?.clear(legacy.id) }
                failureReasonsByServerId.update { it - legacy.id }
                cleared++
            }
            if (fallbackActive != null) {
                runSuspendCatching { serverRepository.setActiveServer(fallbackActive) }
            }
            cleared
        }
    }

    /**
     * Resumes any crash-interrupted `DB_REMAPPED` offline file relocations at startup before
     * orphan cleanup executes. Safe and idempotent to invoke multiple times.
     */
    suspend fun recoverPendingOfflineRelocations(): Int = migrationMutex.withLock {
        val pending = runSuspendCatching { databaseRemapper.listPendingOfflineRelocations() }
            .getOrElse { return@withLock 0 }
        pendingRelocationCount.value = pending.size
        if (pending.isEmpty()) return@withLock 0

        var recovered = 0
        val currentServersById = runSuspendCatching {
            serverRepository.servers.first().associateBy { it.id }
        }.getOrDefault(emptyMap())

        for (item in pending) {
            val relocated = withContext(ioDispatcher) {
                LegacyOfflineDirectoryRelocator.relocateServerDirectory(
                    offlineDownloadsDir = offlineStorageDirs.offlineDownloadsDir,
                    oldServerId = item.oldServerId,
                    newServerId = item.newServerId,
                )
            }
            if (relocated.isFailure) continue

            val marked = runSuspendCatching {
                databaseRemapper.markOfflineFilesRelocated(
                    oldServerId = item.oldServerId,
                    completedAtEpochMs = clockMs(),
                )
            }
            if (marked.isFailure) continue

            // Finish deferred legacy cleanup if a crash occurred between DB remap and server deletion.
            val lingeringLegacy = currentServersById[item.oldServerId]
            val targetPluginInstalled = pluginManager?.installedPlugins?.value
                ?.any { it.serverId == item.newServerId } == true
            if (lingeringLegacy != null && lingeringLegacy.isSubsonic && targetPluginInstalled) {
                runSuspendCatching {
                    serverRepository.savePluginServer(
                        serverId = item.newServerId,
                        name = lingeringLegacy.name,
                        activateImmediately = lingeringLegacy.isActive,
                    )
                    serverRepository.deleteServer(item.oldServerId)
                    tofuCertificateRegistry.removeEndpointPins(item.oldServerId)
                    runSuspendCatching { recentlyPlayedContainerStore?.clear(item.oldServerId) }
                    if (lingeringLegacy.isActive) {
                        serverRepository.setActiveServer(item.newServerId)
                    }
                }
            }
            recovered++
        }

        val remaining = runSuspendCatching { databaseRemapper.listPendingOfflineRelocations().size }
            .getOrDefault((pending.size - recovered).coerceAtLeast(0))
        pendingRelocationCount.value = remaining
        recovered
    }

    private suspend fun executeMigrationLocked(
        manager: PluginManager,
        config: ServerConfig,
    ): LegacyMigrationOutcome {
        val oldServerId = config.id
        val instanceId = LegacyMigrationIdMapper.deterministicInstanceId(oldServerId)
        val newServerId = ServerId.forPluginInstance(NAVIDROME_PACKAGE_ID, instanceId)
        val scopeKey = requireNotNull(newServerId.pluginScopeKeyOrNull)

        // Step 1: Decrypt secret strictly in memory.
        val secretResult = runSuspendCatching {
            serverRepository.getDecryptedSecret(oldServerId)
        }
        val decryptedSecret = secretResult.getOrElse {
            return recordFailure(oldServerId, LegacyMigrationStage.CREDENTIAL_READ, "Unable to read encrypted server credential")
        }

        // Step 2: Build host-managed ENDPOINT_LIST + user variables payload.
        val builtPayload = runSuspendCatching {
            LegacySubsonicMigrationPayloadBuilder.build(config, decryptedSecret)
        }.getOrElse {
            return recordFailure(oldServerId, LegacyMigrationStage.PRECHECK, "Invalid legacy server endpoint configuration")
        }

        // Step 3: Idempotently create or reuse plugin:weilox.navidrome@<instanceId>.
        val existingInstance = manager.installedPlugins.value.firstOrNull { it.pluginId == scopeKey }
        val reusedExisting = existingInstance != null
        val instanceResult = if (reusedExisting) {
            runSuspendCatching {
                manager.saveUserVariables(scopeKey, builtPayload.userVariables).getOrThrow()
            }
        } else {
            runSuspendCatching {
                manager.createInstance(
                    packageId = NAVIDROME_PACKAGE_ID,
                    instanceName = config.name,
                    instanceId = instanceId,
                    initialUserVariables = builtPayload.userVariables,
                ).getOrThrow()
            }
        }
        if (instanceResult.isFailure) {
            return recordFailure(
                oldServerId,
                LegacyMigrationStage.PLUGIN_INSTANCE,
                "Failed to provision Navidrome plugin instance",
            )
        }

        // Step 4: Migrate TOFU pins onto the new plugin ServerId before removing old pins.
        val tofuResult = runSuspendCatching {
            tofuCertificateRegistry.updateEndpointPins(newServerId, builtPayload.resolvedEndpoints)
        }
        if (tofuResult.isFailure) {
            return recordFailure(oldServerId, LegacyMigrationStage.TOFU_PINS, "Failed to migrate TLS certificate pins")
        }

        // Step 5: Atomically remap all Room rows & rewrite offline_downloads localFilePath prefixes.
        val oldPrefix = LegacyOfflineDirectoryRelocator.canonicalDirPrefix(
            offlineStorageDirs.offlineDownloadsDir,
            oldServerId,
        )
        val newPrefix = LegacyOfflineDirectoryRelocator.canonicalDirPrefix(
            offlineStorageDirs.offlineDownloadsDir,
            newServerId,
        )
        val dbResult = runSuspendCatching {
            databaseRemapper.remapServerId(
                oldServerId = oldServerId,
                newServerId = newServerId,
                oldOfflineDirPrefix = oldPrefix,
                newOfflineDirPrefix = newPrefix,
            ).getOrThrow()
        }
        if (dbResult.isFailure) {
            return recordFailure(oldServerId, LegacyMigrationStage.DATABASE_REMAP, "Failed to remap local library database")
        }

        // Step 6: Atomically relocate permanent offline download files & mark ledger COMPLETED.
        val relocationResult = runSuspendCatching {
            withContext(ioDispatcher) {
                LegacyOfflineDirectoryRelocator.relocateServerDirectory(
                    offlineDownloadsDir = offlineStorageDirs.offlineDownloadsDir,
                    oldServerId = oldServerId,
                    newServerId = newServerId,
                ).getOrThrow()
            }
        }.getOrElse {
            pendingRelocationCount.update { it + 1 }
            return recordFailure(oldServerId, LegacyMigrationStage.OFFLINE_FILES, "Failed to relocate offline download files")
        }

        val markRelocatedResult = runSuspendCatching {
            databaseRemapper.markOfflineFilesRelocated(
                oldServerId = oldServerId,
                completedAtEpochMs = clockMs(),
            )
        }
        if (markRelocatedResult.isFailure) {
            pendingRelocationCount.update { it + 1 }
            return recordFailure(
                oldServerId,
                LegacyMigrationStage.OFFLINE_FILES,
                "Failed to record offline file relocation completion",
            )
        }

        // Step 7: Only after DB + file relocation succeed, register plugin server & remove legacy config.
        val cleanupResult = runSuspendCatching {
            serverRepository.savePluginServer(
                serverId = newServerId,
                name = config.name,
                activateImmediately = config.isActive,
            ).getOrThrow()
            serverRepository.deleteServer(oldServerId)
            tofuCertificateRegistry.removeEndpointPins(oldServerId)
            runSuspendCatching { recentlyPlayedContainerStore?.clear(oldServerId) }
            if (config.isActive) {
                serverRepository.setActiveServer(newServerId)
            }
        }
        if (cleanupResult.isFailure) {
            return recordFailure(
                oldServerId,
                LegacyMigrationStage.LEGACY_CLEANUP,
                "Failed to finalize legacy server removal",
            )
        }
        runSuspendCatching { manager.pruneUnconfiguredGhostInstances(NAVIDROME_PACKAGE_ID) }

        return LegacyMigrationOutcome.Migrated(
            oldServerId = oldServerId,
            newServerId = newServerId,
            reusedExistingInstance = reusedExisting,
            relocatedOfflineFileCount = relocationResult.relocatedFileCount,
        )
    }

    private fun recordFailure(
        oldServerId: ServerId,
        stage: LegacyMigrationStage,
        safeReason: String,
    ): LegacyMigrationOutcome.Failed {
        failureReasonsByServerId.update { it + (oldServerId to safeReason) }
        return LegacyMigrationOutcome.Failed(
            oldServerId = oldServerId,
            stage = stage,
            reason = safeReason,
        )
    }
}
