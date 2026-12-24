package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.local.LocalScannerConfigStore
import java.util.Optional
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal enum class BackupRestoreStage {
    VALIDATION,
    PLAYBACK,
    APPEARANCE,
    LYRICS,
    SERVERS,
    LOCAL_SCANNER,
    LISTENING_PROFILE,
    PLUGINS,
}

/**
 * Secret-free structured error raised when backup restore fails, reporting which preference stages
 * were already persisted before [failedStage] failed.
 */
internal class BackupRestoreException(
    val appliedStages: Set<BackupRestoreStage>,
    val failedStage: BackupRestoreStage,
    cause: Throwable,
) : RuntimeException(
    "Backup restore failed at $failedStage after applying ${appliedStages.joinToString()}",
    cause,
)

/** Narrow persistence contract for reading and idempotently importing listening behavior profiles. */
internal interface ListeningProfileBackupStore {
    suspend fun exportListeningEvents(serverId: ServerId, nowMs: Long): List<RecommendationListenEvent>
    suspend fun importListeningEvents(serverId: ServerId, events: List<RecommendationListenEvent>): Int

    companion object {
        val NoOp: ListeningProfileBackupStore = object : ListeningProfileBackupStore {
            override suspend fun exportListeningEvents(serverId: ServerId, nowMs: Long): List<RecommendationListenEvent> =
                emptyList()

            override suspend fun importListeningEvents(
                serverId: ServerId,
                events: List<RecommendationListenEvent>,
            ): Int = 0
        }
    }
}

/** Narrow persistence contract for reading and restoring local folder scan rules. */
internal interface LocalScannerBackupStore {
    suspend fun readConfig(): LocalScannerConfig
    suspend fun writeConfig(config: LocalScannerConfig)
}

internal class BackupTransfer internal constructor(
    private val uiPreferences: AppUiPreferencesRepository,
    private val playback: PlaybackSettingsRepository,
    private val lyrics: LyricsPreferencesRepository,
    private val servers: ServerRepository,
    private val listeningStore: ListeningProfileBackupStore = ListeningProfileBackupStore.NoOp,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val pluginManager: PluginManager? = null,
    private val localScannerStore: LocalScannerBackupStore? = null,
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
        )
    }

    suspend fun snapshot(
        selection: BackupSectionSelection = BackupSectionSelection.All,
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
                    add(
                        BackupListeningProfile(
                            serverId = config.id.value,
                            serverName = config.name,
                            serverKindName = config.kind.name,
                            canonicalServerKey = BackupManager.computeCanonicalServerKey(
                                kind = config.kind,
                                primaryUrl = config.primaryUrl,
                                username = config.username,
                            ),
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
        val plugins = if (selection.plugins) {
            pluginManager?.exportBackupManifest(includeLocalScripts = includeLocalScripts)
                .orEmpty()
                .let { list ->
                    if (includeLocalScripts) {
                        list
                    } else {
                        list.map { it.copy(localScriptSource = null, localPackageBase64 = null) }
                    }
                }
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
        )
    }

    suspend fun prepareV2Export(): V2ExportAssessment =
        BackupManager.assessV2Export(snapshot(BackupSectionSelection.All))

    suspend fun restore(
        payload: AmPlayerBackupPayload,
        selection: BackupSectionSelection = payload.computeRestoreAvailability().availableSelection,
    ) {
        val applied = LinkedHashSet<BackupRestoreStage>()
        val plan = runStage(BackupRestoreStage.VALIDATION, applied) {
            BackupManager.prepareRestorePlan(payload)
        }
        restore(plan, selection)
    }

    internal suspend fun restore(
        plan: ValidatedBackupRestorePlan,
        selection: BackupSectionSelection = plan.availableSelection,
    ) {
        val applied = LinkedHashSet<BackupRestoreStage>()
        val effective = selection.intersect(plan.availableSelection)
        if (!effective.hasAnySelected) return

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
        if (effective.plugins && plan.plugins.isNotEmpty() && manager != null) {
            runStage(BackupRestoreStage.PLUGINS, applied) {
                manager.restoreBackupManifest(plan.plugins).getOrThrow()
            }
            applied += BackupRestoreStage.PLUGINS
        }

        val installedPrimaryPlugins: List<InstalledPlugin> = if (effective.plugins && manager != null) {
            manager.installedPlugins.value.filter { it.isPrimarySource && it.enabled }
        } else {
            emptyList()
        }
        val installedPrimaryPluginServerIds: Set<ServerId> =
            installedPrimaryPlugins.mapTo(HashSet()) { it.serverId }

        if (effective.servers || effective.localFolders || effective.plugins) {
            val filteredEntries = plan.serverEntries.filter { entry ->
                when (entry.config.kind) {
                    ServerKind.SUBSONIC -> effective.servers
                    ServerKind.LOCAL_FOLDER -> effective.localFolders
                    ServerKind.PLUGIN -> effective.plugins &&
                        entry.config.id in installedPrimaryPluginServerIds
                }
            }
            val hadExplicitActive = filteredEntries.any { it.config.isActive }
            if (filteredEntries.isNotEmpty()) {
                // Publishing the active server also navigates away from onboarding.
                runStage(BackupRestoreStage.SERVERS, applied) {
                    val normalizedSubset = BackupManager.filterAndNormalizeServersForBackup(
                        entries = filteredEntries,
                        includeSubsonic = effective.servers,
                        includeLocalFolders = effective.localFolders,
                        includePlugins = effective.plugins,
                    )
                    BackupManager.restoreValidatedServers(normalizedSubset, servers)
                    if (!hadExplicitActive && previousActiveId != null) {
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

        if (effective.listeningProfiles && plan.listeningProfiles.isNotEmpty()) {
            runStage(BackupRestoreStage.LISTENING_PROFILE, applied) {
                val availableServers = servers.servers.first().ifEmpty {
                    plan.serverEntries.map { it.config }
                }
                for (profile in plan.listeningProfiles) {
                    val targetServerId = BackupManager.resolveListeningProfileTargetServerId(
                        profile = profile,
                        targetServers = availableServers,
                    ) ?: continue
                    listeningStore.importListeningEvents(targetServerId, profile.events)
                }
            }
            applied += BackupRestoreStage.LISTENING_PROFILE
        }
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

internal fun restoredPlaybackSettings(
    current: PlaybackSettings,
    payload: AmPlayerBackupPayload,
): PlaybackSettings = restoredPlaybackSettings(current, BackupManager.prepareRestorePlan(payload))

internal fun restoredPlaybackSettings(
    current: PlaybackSettings,
    plan: ValidatedBackupRestorePlan,
): PlaybackSettings = current.copy(
    wifiProfile = plan.wifiProfile,
    cellularProfile = plan.cellularProfile,
    streamingQualityCeiling = plan.streamingQualityCeiling ?: current.streamingQualityCeiling,
    replayGainMode = plan.replayGainMode,
    replayGainPreAmpDb = plan.replayGainPreAmpDb,
    crossfadeDurationSec = plan.crossfadeDurationSec,
    crossfadeMode = plan.crossfadeMode ?: CrossfadeMode.fromLegacyDurationSec(plan.crossfadeDurationSec),
    directBypass = plan.directBypass ?: current.directBypass,
    outputBackendPreference = plan.outputBackendPreference ?: current.outputBackendPreference,
    bufferProfile = plan.bufferProfile ?: current.bufferProfile,
    dsdOutputMode = plan.dsdOutputMode ?: current.dsdOutputMode,
    perDeviceProfilesEnabled = plan.perDeviceProfilesEnabled ?: current.perDeviceProfilesEnabled,
)
