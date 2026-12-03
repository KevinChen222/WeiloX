package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPlaybackSettingsTest {
    @Test
    fun restoresBothNetworkProfilesAndAudioSettingsWithoutResettingOtherPreferences() {
        val current = PlaybackSettings(offlineMode = true, cacheSizeLimitMb = 512)
        val payload = AmPlayerBackupPayload(
            wifiProfileKey = "flac:0",
            cellularProfileKey = "opus:96",
            replayGainModeName = "TRACK",
            replayGainPreAmpDb = 2.5,
            crossfadeDurationSec = 4,
        )
        val expected = current.copy(
            wifiProfile = TranscodeProfile(AudioFormat.FLAC),
            cellularProfile = TranscodeProfile(AudioFormat.OPUS, 96),
            replayGainMode = ReplayGainMode.TRACK,
            replayGainPreAmpDb = 2.5,
            crossfadeDurationSec = 4,
        )
        assertEquals(expected, restoredPlaybackSettings(current, payload))
    }

    @Test
    fun olderBackupsPreserveDirectModeAndNewBackupsRestoreAnExplicitChoice() {
        val current = PlaybackSettings(directBypass = true)
        assertTrue(restoredPlaybackSettings(current, AmPlayerBackupPayload()).directBypass)
        val exported = AmPlayerBackupPayload(directBypass = false)
        val imported = BackupManager.decode(BackupManager.encode(exported)).getOrThrow()
        assertEquals(false, restoredPlaybackSettings(current, imported).directBypass)
    }

    @Test
    fun invalidAudioSettingsAreRejectedBeforePersistence() {
        for (key in listOf("", "raw", "opus:-1", "unknown:128", "aac:128:64")) {
            val invalid = AmPlayerBackupPayload(cellularProfileKey = key)
            assertTrue(key, runCatching { restoredPlaybackSettings(PlaybackSettings(), invalid) }.isFailure)
        }
        val invalid = AmPlayerBackupPayload(crossfadeDurationSec = 99)
        assertTrue(runCatching { restoredPlaybackSettings(PlaybackSettings(), invalid) }.isFailure)
    }
}
