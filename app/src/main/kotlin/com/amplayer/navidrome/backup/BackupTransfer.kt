package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal enum class BackupRestoreStage {
    VALIDATION,
    PLAYBACK,
    APPEARANCE,
    LYRICS,
    SERVERS,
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

internal class BackupTransfer @Inject constructor(
    private val uiPreferences: AppUiPreferencesRepository,
    private val playback: PlaybackSettingsRepository,
    private val lyrics: LyricsPreferencesRepository,
    private val servers: ServerRepository,
) {
    suspend fun snapshot(): AmPlayerBackupPayload {
        val ui = uiPreferences.preferences.first()
        val audio = playback.settings.first()
        val lyricsPrefs = lyrics.currentPreferences()
        val themeMode = runCatching { decodeBackupThemeMode(ui.themeModeName) }
            .getOrDefault(AmThemeMode.SYSTEM)
        return BackupManager.withServers(
            AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = System.currentTimeMillis(),
                themeModeName = encodeBackupThemeMode(themeMode),
                glassTierName = ui.glassTierName,
                wifiProfileKey = audio.wifiProfile.cacheKeySegment,
                cellularProfileKey = audio.cellularProfile.cacheKeySegment,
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
    replayGainMode = plan.replayGainMode,
    replayGainPreAmpDb = plan.replayGainPreAmpDb,
    crossfadeDurationSec = plan.crossfadeDurationSec,
    directBypass = plan.directBypass ?: current.directBypass,
)
