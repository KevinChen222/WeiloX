package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.local.LocalScannerConfig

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
