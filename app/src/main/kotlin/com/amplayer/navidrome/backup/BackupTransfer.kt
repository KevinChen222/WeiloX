package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.local.LocalScannerConfigStore
import java.util.Optional
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal class BackupTransfer internal constructor(
    private val uiPreferences: AppUiPreferencesRepository,
    private val playback: PlaybackSettingsRepository,
    private val lyrics: LyricsPreferencesRepository,
    private val servers: ServerRepository,
    private val listeningStore: ListeningProfileBackupStore = ListeningProfileBackupStore.NoOp,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val pluginManager: PluginManager? = null,
    private val localScannerStore: LocalScannerBackupStore? = null,
    private val tofuCertificateRegistry: TofuCertificateRegistry? = null,
) {
    @Inject
    constructor(
        uiPreferences: AppUiPreferencesRepository,
        playback: PlaybackSettingsRepository,
        lyrics: LyricsPreferencesRepository,
        servers: ServerRepository,
        recommendationStore: DailyRecommendationStore,
        optionalPluginManager: Optional<PluginManager>,
        localScannerConfigStore: LocalScannerConfigStore,
        tofuCertificateRegistry: TofuCertificateRegistry,
    ) : this(
        uiPreferences = uiPreferences,
        playback = playback,
        lyrics = lyrics,
        servers = servers,
        listeningStore = object : ListeningProfileBackupStore {
            override suspend fun exportListeningEvents(serverId: ServerId, nowMs: Long): List<RecommendationListenEvent> =
                recommendationStore.exportListeningEvents(serverId, nowMs)

            override suspend fun importListeningEvents(
                serverId: ServerId,
                events: List<RecommendationListenEvent>,
            ): Int = recommendationStore.importListeningEvents(serverId, events)
        },
        pluginManager = optionalPluginManager.orElse(null),
        localScannerStore = object : LocalScannerBackupStore {
            override suspend fun readConfig(): LocalScannerConfig = localScannerConfigStore.config.first()
            override suspend fun writeConfig(config: LocalScannerConfig) = localScannerConfigStore.update { config }
        },
        tofuCertificateRegistry = tofuCertificateRegistry,
    )

    suspend fun inspectExportCounts(): BackupExportCounts {
        val currentServers = servers.servers.first()
        val remoteServers = currentServers.filter { it.isSubsonic }
        val totalEndpoints = remoteServers.sumOf { config ->
            val endpoints = config.resolvedEndpoints()
            if (endpoints.isNotEmpty()) endpoints.size
            else 1 + config.fallbackUrls.ifEmpty { listOfNotNull(config.fallbackUrl) }.size
        }
        val localCount = currentServers.count { it.isLocalFolder }
        val installedPlugins = pluginManager?.installedPlugins?.value.orEmpty()
        val localOnlyPlugins = installedPlugins.count { it.srcUrl.isNullOrBlank() }
        val selfHostedPlugins = installedPlugins.count(BackupV6PluginCodec::isSelfHostedEndpointPlugin)
        val nowMs = nowMsProvider()
        val listeningCount = currentServers.sumOf { config ->
            listeningStore.exportListeningEvents(config.id, nowMs).size
        }
        return BackupExportCounts(
            remoteServerCount = remoteServers.size,
            totalRemoteEndpointCount = totalEndpoints,
            localFolderCount = localCount,
            pluginCount = installedPlugins.size,
            localOnlyPluginCount = localOnlyPlugins,
            listeningEventCount = listeningCount,
            selfHostedPluginCount = selfHostedPlugins,
        )
    }

    suspend fun snapshot(
        selection: BackupSectionSelection = BackupSectionSelection.All,
        includeSelfHostedPluginCredentials: Boolean = selection.effectiveIncludeSelfHostedPluginCredentials,
    ): AmPlayerBackupPayload {
        require(selection.hasAnySelected) { "At least one backup section must be selected" }
        val exportedAt = nowMsProvider()
        val ui = if (selection.appearanceAndPrefs) uiPreferences.preferences.first() else null
        val audio = if (selection.appearanceAndPrefs || selection.audioAndHiFi) playback.settings.first() else null
        val lyricsPrefs = if (selection.appearanceAndPrefs) lyrics.currentPreferences() else null
        val themeMode = ui?.let {
            runSuspendCatching { decodeBackupThemeMode(it.themeModeName) }.getOrDefault(AmThemeMode.SYSTEM)
        }

        val serverEntries: List<ServerBackupEntry> = when {
            selection.servers -> {
                BackupManager.filterAndNormalizeServersForBackup(
                    entries = servers.exportBackupServers(),
                    includeSubsonic = true,
                    includeLocalFolders = selection.localFolders,
                    includePlugins = selection.plugins,
                )
            }
            selection.localFolders || selection.plugins -> {
                // Never touch Subsonic credential storage when servers are unchecked.
                val nonSubsonicEntries = servers.servers.first()
                    .filter { !it.isSubsonic }
                    .map { ServerBackupEntry(config = it, credential = null) }
                BackupManager.filterAndNormalizeServersForBackup(
                    entries = nonSubsonicEntries,
                    includeSubsonic = false,
                    includeLocalFolders = selection.localFolders,
                    includePlugins = selection.plugins,
                )
            }
            else -> emptyList()
        }
        val backupServerProfiles = BackupManager.toBackupProfiles(serverEntries)

        val scannerConfig = if (selection.localFolders && localScannerStore != null) {
            val currentConfig = localScannerStore.readConfig()
            val hasLocalFolderEntries = serverEntries.any { it.config.isLocalFolder }
            currentConfig.takeIf { hasLocalFolderEntries || it != LocalScannerConfig() }
        } else {
            null
        }

        val listeningProfiles = if (selection.listeningProfiles) {
            val allCurrentServers = servers.servers.first()
            buildList {
                for (config in allCurrentServers) {
                    val events = listeningStore.exportListeningEvents(config.id, exportedAt)
                    if (events.isEmpty()) continue
                    val canonicalKey = when (config.kind) {
                        ServerKind.PLUGIN -> BackupV6PluginCodec.computePrimaryCanonicalKeyForPlugin(
                            pluginManager = pluginManager,
                            serverId = config.id,
                        )
                        else -> BackupManager.computeCanonicalServerKey(
                            kind = config.kind,
                            primaryUrl = config.primaryUrl,
                            username = config.username,
                        )
                    }
                    add(
                        BackupListeningProfile(
                            serverId = config.id.value,
                            serverName = config.name,
                            serverKindName = config.kind.name,
                            canonicalServerKey = canonicalKey,
                            events = events.map { ev ->
                                BackupListenEvent(
                                    id = ev.eventId,
                                    songId = ev.songId,
                                    at = ev.occurredAtMs,
                                    heardMs = ev.heardMs,
                                    outcome = ev.outcome,
                                )
                            },
                        ),
                    )
                }
            }
        } else {
            emptyList()
        }

        val includeLocalScripts = selection.effectiveIncludeLocalPluginScripts
        val exportPluginCredentials = selection.plugins && includeSelfHostedPluginCredentials
        val manager = pluginManager
        val plugins = if (selection.plugins && manager != null) {
            BackupV6PluginCodec.deduplicateAndNormalizePluginEntries(
                entries = manager.exportBackupManifest(includeLocalScripts = includeLocalScripts),
                includeLocalScripts = includeLocalScripts,
            )
        } else {
            emptyList()
        }
        val pluginInstanceConfigs = if (selection.plugins && manager != null) {
            BackupV6PluginCodec.exportInstanceConfigs(
                pluginManager = manager,
                includeSelfHostedPluginCredentials = exportPluginCredentials,
            )
        } else {
            emptyList()
        }

        val defaults = AmPlayerBackupPayload()
        return AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = exportedAt,
            includedSections = selection.toIncludedSectionKeys(),
            themeModeName = themeMode?.let(::encodeBackupThemeMode) ?: defaults.themeModeName,
            glassTierName = ui?.glassTierName ?: defaults.glassTierName,
            wifiProfileKey = if (selection.audioAndHiFi && audio != null) audio.wifiProfile.cacheKeySegment else defaults.wifiProfileKey,
            cellularProfileKey = if (selection.audioAndHiFi && audio != null) audio.cellularProfile.cacheKeySegment else defaults.cellularProfileKey,
            streamingQualityCeilingKey = if (selection.audioAndHiFi && audio != null) audio.streamingQualityCeiling.wireKey else null,
            replayGainModeName = if (selection.audioAndHiFi && audio != null) encodeBackupReplayGainMode(audio.replayGainMode) else defaults.replayGainModeName,
            replayGainPreAmpDb = if (selection.audioAndHiFi && audio != null) audio.replayGainPreAmpDb else defaults.replayGainPreAmpDb,
            crossfadeDurationSec = if (selection.audioAndHiFi && audio != null) audio.crossfadeDurationSec else defaults.crossfadeDurationSec,
            crossfadeModeName = if (selection.audioAndHiFi && audio != null) encodeBackupCrossfadeMode(audio.effectiveCrossfadeMode) else null,
            directBypass = if (selection.audioAndHiFi && audio != null) audio.directBypass else null,
            audioCacheLimitMb = if (selection.appearanceAndPrefs && audio != null) audio.cacheSizeLimitMb else null,
            outputBackendPreferenceName = if (selection.audioAndHiFi && audio != null) encodeBackupOutputBackendPreference(audio.outputBackendPreference) else null,
            bufferProfileName = if (selection.audioAndHiFi && audio != null) encodeBackupBufferProfile(audio.bufferProfile) else null,
            dsdOutputModeName = if (selection.audioAndHiFi && audio != null) encodeBackupDsdOutputMode(audio.dsdOutputMode) else null,
            perDeviceProfilesEnabled = if (selection.audioAndHiFi && audio != null) audio.perDeviceProfilesEnabled else null,
            lyricsShowTranslation = lyricsPrefs?.showTranslation ?: defaults.lyricsShowTranslation,
            lyricsShowRomanization = lyricsPrefs?.showRomanization ?: defaults.lyricsShowRomanization,
            lyricsEnableLrcLib = lyricsPrefs?.enableLrcLib ?: defaults.lyricsEnableLrcLib,
            lyricsEnableAmllTtmlDb = lyricsPrefs?.enableAmllTtmlDb ?: defaults.lyricsEnableAmllTtmlDb,
            otherCacheLimitMb = ui?.otherCacheLimitMb,
            cacheRefreshPresetName = ui?.cacheRefreshPreset?.let(::encodeBackupCacheRefreshPreset),
            swipeRightAction = ui?.swipeRightAction?.let(::encodeBackupTrackSwipeAction),
            swipeLeftAction = ui?.swipeLeftAction?.let(::encodeBackupTrackSwipeAction),
            homeSectionOrder = ui?.orderedHomeSections?.let(::encodeBackupHomeSectionKeys),
            hiddenHomeSections = ui?.hiddenHomeSections?.let { encodeBackupHomeSectionKeys(it).sorted() },
            pluginHomeSectionOrders = ui?.pluginHomeSectionOrders
                ?.takeIf { it.isNotEmpty() }
                ?.let(::encodeBackupPluginHomeSectionOrders),
            cloudQueueSyncEnabled = ui?.cloudQueueSyncEnabled,
            cloudQueueAutoResumeEnabled = ui?.cloudQueueAutoResumeEnabled,
            predictiveBackEnabled = ui?.predictiveBackEnabled,
            pinnedBottomBarTabs = ui?.pinnedBottomBarTabs?.let(::encodeBackupPinnedBottomBarTabs),
            includePrereleaseUpdates = ui?.includePrereleaseUpdates,
            artistPageStyle = ui?.artistPageStyle?.let(::encodeBackupArtistPageStyle),
            servers = backupServerProfiles,
            localScannerConfig = scannerConfig,
            listeningProfiles = listeningProfiles,
            plugins = plugins,
            pluginInstanceConfigs = pluginInstanceConfigs,
        )
    }

    suspend fun prepareV2Export(): V2ExportAssessment =
        BackupManager.assessV2Export(snapshot(BackupSectionSelection.All))

    suspend fun restore(
        payload: AmPlayerBackupPayload,
        selection: BackupSectionSelection = payload.computeRestoreAvailability().availableSelection,
    ): BackupRestoreSummary {
        val applied = LinkedHashSet<BackupRestoreStage>()
        val plan = runStage(BackupRestoreStage.VALIDATION, applied) {
            BackupManager.prepareRestorePlan(payload)
        }
        return restore(plan, selection)
    }

    internal suspend fun restore(
        plan: ValidatedBackupRestorePlan,
        selection: BackupSectionSelection = plan.availableSelection,
    ): BackupRestoreSummary {
        val applied = LinkedHashSet<BackupRestoreStage>()
        val effective = selection.intersect(plan.availableSelection)
        if (!effective.hasAnySelected) {
            return BackupRestoreSummary(restoredSchemaVersion = plan.schemaVersion)
        }

        if (effective.audioAndHiFi) {
            runStage(BackupRestoreStage.PLAYBACK, applied) {
                playback.updateSettings { current -> restoredPlaybackSettings(current, plan) }
            }
            applied += BackupRestoreStage.PLAYBACK
        }

        if (effective.appearanceAndPrefs) {
            runStage(BackupRestoreStage.APPEARANCE, applied) {
                uiPreferences.setThemeModeName(encodeBackupThemeMode(plan.themeMode))
                uiPreferences.setGlassTierName(plan.glassTierName)
                plan.otherCacheLimitMb?.let { uiPreferences.setOtherCacheLimitMb(it) }
                plan.cacheRefreshPreset?.let { uiPreferences.setCacheRefreshPreset(it) }
                plan.swipeRightAction?.let { uiPreferences.setSwipeRightAction(it) }
                plan.swipeLeftAction?.let { uiPreferences.setSwipeLeftAction(it) }
                plan.homeSectionOrder?.let { uiPreferences.setHomeSectionOrder(it) }
                plan.hiddenHomeSections?.let { uiPreferences.setHiddenHomeSections(it) }
                plan.pluginHomeSectionOrders?.let { uiPreferences.setAllPluginHomeSectionOrders(it) }
                plan.cloudQueueSyncEnabled?.let { uiPreferences.setCloudQueueSyncEnabled(it) }
                plan.cloudQueueAutoResumeEnabled?.let { uiPreferences.setCloudQueueAutoResumeEnabled(it) }
                plan.predictiveBackEnabled?.let { uiPreferences.setPredictiveBackEnabled(it) }
                plan.pinnedBottomBarTabs?.let { uiPreferences.setPinnedBottomBarTabs(it) }
                plan.includePrereleaseUpdates?.let { uiPreferences.setIncludePrereleaseUpdates(it) }
                plan.artistPageStyle?.let { uiPreferences.setArtistPageStyle(it) }
                plan.audioCacheLimitMb?.let { playback.updateCacheSizeLimitMb(it) }
            }
            applied += BackupRestoreStage.APPEARANCE

            runStage(BackupRestoreStage.LYRICS, applied) {
                lyrics.setShowTranslation(plan.lyricsShowTranslation)
                lyrics.setShowRomanization(plan.lyricsShowRomanization)
                lyrics.setEnableLrcLib(plan.lyricsEnableLrcLib)
                lyrics.setEnableAmllTtmlDb(plan.lyricsEnableAmllTtmlDb)
            }
            applied += BackupRestoreStage.LYRICS
        }

        val previousActiveId = servers.activeServer.first()?.id
        val manager = pluginManager
        var restoredPluginCount = 0
        var restoredPluginInstanceConfigCount = 0
        if (effective.plugins && manager != null) {
            if (plan.plugins.isNotEmpty()) {
                runStage(BackupRestoreStage.PLUGINS, applied) {
                    restoredPluginCount = manager.restoreBackupManifest(plan.plugins).getOrThrow()
                }
                applied += BackupRestoreStage.PLUGINS
            }
            if (plan.pluginInstanceConfigs.isNotEmpty()) {
                runStage(BackupRestoreStage.PLUGINS, applied) {
                    restoredPluginInstanceConfigCount = BackupV6PluginCodec.restoreInstanceConfigs(
                        configs = plan.pluginInstanceConfigs,
                        pluginManager = manager,
                        tofuCertificateRegistry = tofuCertificateRegistry,
                    )
                }
                applied += BackupRestoreStage.PLUGINS
            }
        }

        val installedPrimaryPlugins: List<InstalledPlugin> = if (effective.plugins && manager != null) {
            manager.installedPlugins.value.filter { it.isPrimarySource && it.enabled }
        } else {
            emptyList()
        }
        val installedPrimaryPluginServerIds: Set<ServerId> =
            installedPrimaryPlugins.mapTo(HashSet()) { it.serverId }

        var restoredLocalFolderCount = 0
        var legacyRestoreResult = LegacySubsonicRestoreResult()

        if (effective.servers || effective.localFolders || effective.plugins) {
            val legacySubsonicEntries = if (effective.servers) {
                plan.serverEntries.filter { it.config.kind == ServerKind.SUBSONIC }
            } else {
                emptyList()
            }
            if (legacySubsonicEntries.isNotEmpty()) {
                runStage(BackupRestoreStage.SERVERS, applied) {
                    legacyRestoreResult = BackupLegacySubsonicRestoreHelper.restoreLegacySubsonicServers(
                        legacyEntries = legacySubsonicEntries,
                        pluginManager = manager,
                        serverRepository = servers,
                        tofuCertificateRegistry = tofuCertificateRegistry,
                    )
                }
                if (legacyRestoreResult.migratedServerIds.isNotEmpty()) {
                    applied += BackupRestoreStage.SERVERS
                }
            }

            val nonLegacyEntries = plan.serverEntries.filter { entry ->
                when (entry.config.kind) {
                    ServerKind.SUBSONIC -> false
                    ServerKind.LOCAL_FOLDER -> effective.localFolders
                    ServerKind.PLUGIN -> effective.plugins &&
                        entry.config.id in installedPrimaryPluginServerIds
                }
            }
            val hadExplicitActive = nonLegacyEntries.any { it.config.isActive } ||
                legacyRestoreResult.activatedPluginServerId != null
            if (nonLegacyEntries.isNotEmpty()) {
                runStage(BackupRestoreStage.SERVERS, applied) {
                    val normalizedSubset = BackupManager.filterAndNormalizeServersForBackup(
                        entries = nonLegacyEntries,
                        includeSubsonic = false,
                        includeLocalFolders = effective.localFolders,
                        includePlugins = effective.plugins,
                    )
                    BackupManager.restoreValidatedServers(normalizedSubset, servers)
                    restoredLocalFolderCount = normalizedSubset.count { it.config.isLocalFolder }
                    when {
                        legacyRestoreResult.activatedPluginServerId != null ->
                            servers.setActiveServer(legacyRestoreResult.activatedPluginServerId)
                        !hadExplicitActive && previousActiveId != null ->
                            servers.setActiveServer(previousActiveId)
                    }
                }
                applied += BackupRestoreStage.SERVERS
            }

            if (effective.plugins && installedPrimaryPlugins.isNotEmpty()) {
                val syncStage = if (BackupRestoreStage.PLUGINS in applied) {
                    BackupRestoreStage.SERVERS
                } else {
                    BackupRestoreStage.PLUGINS
                }
                runStage(syncStage, applied) {
                    val existingById = servers.servers.first().associateBy { it.id }
                    installedPrimaryPlugins.forEach { plugin ->
                        val existing = existingById[plugin.serverId]
                        if (existing == null || existing.name != plugin.name) {
                            servers.savePluginServer(
                                serverId = plugin.serverId,
                                name = plugin.name,
                                activateImmediately = false,
                            )
                        }
                    }
                    if (!hadExplicitActive && previousActiveId != null) {
                        servers.setActiveServer(previousActiveId)
                    }
                }
                if (syncStage == BackupRestoreStage.PLUGINS) {
                    applied += BackupRestoreStage.PLUGINS
                }
            }

            val scannerConfig = plan.localScannerConfig
            val scannerStore = localScannerStore
            if (effective.localFolders && scannerConfig != null && scannerStore != null) {
                runStage(BackupRestoreStage.LOCAL_SCANNER, applied) {
                    scannerStore.writeConfig(scannerConfig)
                }
                applied += BackupRestoreStage.LOCAL_SCANNER
            }
        }

        var restoredListeningEventCount = 0
        if (effective.listeningProfiles && plan.listeningProfiles.isNotEmpty()) {
            runStage(BackupRestoreStage.LISTENING_PROFILE, applied) {
                val availableServers = servers.servers.first().ifEmpty {
                    plan.serverEntries.map { it.config }
                }
                val pluginKeysByServer = BackupV6PluginCodec.computeCanonicalKeysByPluginServer(manager)
                for (profile in plan.listeningProfiles) {
                    val targetServerId = BackupLegacySubsonicRestoreHelper.resolveListeningProfileTarget(
                        profile = profile,
                        availableServers = availableServers,
                        migratedLegacyServerIds = legacyRestoreResult.migratedServerIds,
                        pluginCanonicalKeysByServerId = pluginKeysByServer,
                    ) ?: continue
                    restoredListeningEventCount += listeningStore.importListeningEvents(targetServerId, profile.events)
                }
            }
            applied += BackupRestoreStage.LISTENING_PROFILE
        }

        return BackupRestoreSummary(
            restoredSchemaVersion = plan.schemaVersion,
            restoredLocalFolderCount = restoredLocalFolderCount,
            restoredPluginCount = restoredPluginCount,
            restoredPluginInstanceConfigCount = restoredPluginInstanceConfigCount,
            restoredListeningEventCount = restoredListeningEventCount,
            migratedLegacySubsonicServerCount = legacyRestoreResult.migratedServerNames.size,
            migratedLegacySubsonicServerNames = legacyRestoreResult.migratedServerNames,
            deferredLegacySubsonicServerCount = legacyRestoreResult.deferredServerNames.size,
            deferredLegacySubsonicServerNames = legacyRestoreResult.deferredServerNames,
        )
    }

    private inline fun <T> runStage(
        stage: BackupRestoreStage,
        applied: Set<BackupRestoreStage>,
        block: () -> T,
    ): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        throw BackupRestoreException(
            appliedStages = applied.toSet(),
            failedStage = stage,
            cause = error,
        )
    }
}
