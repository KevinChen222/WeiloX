package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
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

internal class BackupTransfer internal constructor(
    private val uiPreferences: AppUiPreferencesRepository,
    private val playback: PlaybackSettingsRepository,
    private val lyrics: LyricsPreferencesRepository,
    private val servers: ServerRepository,
    private val listeningStore: ListeningProfileBackupStore = ListeningProfileBackupStore.NoOp,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val pluginManager: PluginManager? = null,
) {
    @Inject
    constructor(
        uiPreferences: AppUiPreferencesRepository,
        playback: PlaybackSettingsRepository,
        lyrics: LyricsPreferencesRepository,
        servers: ServerRepository,
        recommendationStore: DailyRecommendationStore,
        optionalPluginManager: Optional<PluginManager>,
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
    )

    suspend fun snapshot(): AmPlayerBackupPayload {
        val ui = uiPreferences.preferences.first()
        val audio = playback.settings.first()
        val lyricsPrefs = lyrics.currentPreferences()
        val themeMode = runCatching { decodeBackupThemeMode(ui.themeModeName) }
            .getOrDefault(AmThemeMode.SYSTEM)
        val exportedAt = nowMsProvider()
        val baseWithServers = BackupManager.withServers(
            AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = exportedAt,
                themeModeName = encodeBackupThemeMode(themeMode),
                glassTierName = ui.glassTierName,
                wifiProfileKey = audio.wifiProfile.cacheKeySegment,
                cellularProfileKey = audio.cellularProfile.cacheKeySegment,
                streamingQualityCeilingKey = audio.streamingQualityCeiling.wireKey,
                replayGainModeName = encodeBackupReplayGainMode(audio.replayGainMode),
                replayGainPreAmpDb = audio.replayGainPreAmpDb,
                crossfadeDurationSec = audio.crossfadeDurationSec,
                directBypass = audio.directBypass,
                lyricsShowTranslation = lyricsPrefs.showTranslation,
                lyricsShowRomanization = lyricsPrefs.showRomanization,
                lyricsEnableLrcLib = lyricsPrefs.enableLrcLib,
                lyricsEnableAmllTtmlDb = lyricsPrefs.enableAmllTtmlDb,
                otherCacheLimitMb = ui.otherCacheLimitMb,
                cacheRefreshPresetName = encodeBackupCacheRefreshPreset(ui.cacheRefreshPreset),
            ),
            servers,
        )
        val listeningProfiles = buildList {
            for (profile in baseWithServers.servers) {
                val rawId = profile.id?.takeIf(String::isNotBlank) ?: continue
                val kind = ServerKind.entries.find { it.name == profile.kindName } ?: ServerKind.SUBSONIC
                val events = listeningStore.exportListeningEvents(ServerId(rawId), exportedAt)
                if (events.isEmpty()) continue
                add(
                    BackupListeningProfile(
                        serverId = rawId,
                        serverName = profile.name,
                        serverKindName = kind.name,
                        canonicalServerKey = BackupManager.computeCanonicalServerKey(
                            kind = kind,
                            primaryUrl = profile.primaryUrl,
                            username = profile.username,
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
        val plugins = pluginManager?.exportBackupManifest().orEmpty()
        return baseWithServers.copy(
            listeningProfiles = listeningProfiles,
            plugins = plugins,
        )
    }

    suspend fun prepareV2Export(): V2ExportAssessment =
        BackupManager.assessV2Export(snapshot())

    suspend fun restore(payload: AmPlayerBackupPayload) {
        val applied = LinkedHashSet<BackupRestoreStage>()
        val plan = runStage(BackupRestoreStage.VALIDATION, applied) {
            BackupManager.prepareRestorePlan(payload)
        }
        restore(plan)
    }

    internal suspend fun restore(plan: ValidatedBackupRestorePlan) {
        val applied = LinkedHashSet<BackupRestoreStage>()

        runStage(BackupRestoreStage.PLAYBACK, applied) {
            playback.updateSettings { current -> restoredPlaybackSettings(current, plan) }
        }
        applied += BackupRestoreStage.PLAYBACK

        runStage(BackupRestoreStage.APPEARANCE, applied) {
            uiPreferences.setThemeModeName(encodeBackupThemeMode(plan.themeMode))
            uiPreferences.setGlassTierName(plan.glassTierName)
            plan.otherCacheLimitMb?.let { uiPreferences.setOtherCacheLimitMb(it) }
            plan.cacheRefreshPreset?.let { uiPreferences.setCacheRefreshPreset(it) }
        }
        applied += BackupRestoreStage.APPEARANCE

        runStage(BackupRestoreStage.LYRICS, applied) {
            lyrics.setShowTranslation(plan.lyricsShowTranslation)
            lyrics.setShowRomanization(plan.lyricsShowRomanization)
            lyrics.setEnableLrcLib(plan.lyricsEnableLrcLib)
            lyrics.setEnableAmllTtmlDb(plan.lyricsEnableAmllTtmlDb)
        }
        applied += BackupRestoreStage.LYRICS

        if (plan.serverEntries.isNotEmpty()) {
            // Publishing the active server also navigates away from onboarding.
            runStage(BackupRestoreStage.SERVERS, applied) {
                BackupManager.restoreValidatedServers(plan.serverEntries, servers)
            }
            applied += BackupRestoreStage.SERVERS
        }

        if (plan.listeningProfiles.isNotEmpty()) {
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

        val manager = pluginManager
        if (plan.plugins.isNotEmpty() && manager != null) {
            runStage(BackupRestoreStage.PLUGINS, applied) {
                manager.restoreBackupManifest(plan.plugins).getOrThrow()
                manager.installedPlugins.value
                    .filter { it.isPrimarySource && it.enabled }
                    .forEach { plugin ->
                        servers.savePluginServer(
                            serverId = plugin.serverId,
                            name = plugin.name,
                            activateImmediately = false,
                        )
                    }
            }
            applied += BackupRestoreStage.PLUGINS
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
    directBypass = plan.directBypass ?: current.directBypass,
)
