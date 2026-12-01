package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.first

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
        return BackupManager.withServers(
            AmPlayerBackupPayload(
                exportedAtEpochMs = System.currentTimeMillis(),
                themeModeName = ui.themeModeName,
                glassTierName = ui.glassTierName,
                wifiProfileKey = audio.wifiProfile.cacheKeySegment,
                cellularProfileKey = audio.cellularProfile.cacheKeySegment,
                replayGainModeName = audio.replayGainMode.name,
                replayGainPreAmpDb = audio.replayGainPreAmpDb,
                crossfadeDurationSec = audio.crossfadeDurationSec,
                lyricsShowTranslation = lyricsPrefs.showTranslation,
                lyricsShowRomanization = lyricsPrefs.showRomanization,
                lyricsEnableLrcLib = lyricsPrefs.enableLrcLib,
                lyricsEnableAmllTtmlDb = lyricsPrefs.enableAmllTtmlDb,
            ),
            servers,
        )
    }

    suspend fun restore(payload: AmPlayerBackupPayload) {
        val theme = AmThemeMode.valueOf(payload.themeModeName)
        playback.updateSettings { current -> restoredPlaybackSettings(current, payload) }
        uiPreferences.setThemeModeName(theme.name)
        uiPreferences.setGlassTierName(payload.glassTierName)
        lyrics.setShowTranslation(payload.lyricsShowTranslation)
        lyrics.setShowRomanization(payload.lyricsShowRomanization)
        lyrics.setEnableLrcLib(payload.lyricsEnableLrcLib)
        lyrics.setEnableAmllTtmlDb(payload.lyricsEnableAmllTtmlDb)
        // Publishing the active server also navigates away from onboarding.
        BackupManager.restoreServers(payload, servers)
    }
}

internal fun restoredPlaybackSettings(current: PlaybackSettings, payload: AmPlayerBackupPayload) = current.copy(
    wifiProfile = parseProfile(payload.wifiProfileKey),
    cellularProfile = parseProfile(payload.cellularProfileKey),
    replayGainMode = ReplayGainMode.valueOf(payload.replayGainModeName),
    replayGainPreAmpDb = payload.replayGainPreAmpDb,
    crossfadeDurationSec = payload.crossfadeDurationSec,
)

private fun parseProfile(key: String): TranscodeProfile {
    val format = AudioFormat.entries.first { it.apiFormatParam == key.substringBefore(':') && it != AudioFormat.UNKNOWN }
    return TranscodeProfile(format, key.substringAfter(':', "").toInt())
}
