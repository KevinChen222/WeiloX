package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            crossfadeMode = CrossfadeMode.FIXED,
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
    fun backupV5RoundTripsCrossfadeModeOffFixedAutomixAndStripsOnV2Downgrade() {
        val current = PlaybackSettings(crossfadeDurationSec = 0, crossfadeMode = CrossfadeMode.OFF)

        val automixPayload = AmPlayerBackupPayload(
            crossfadeDurationSec = 5,
            crossfadeModeName = "automix",
        )
        val decodedAutomix = BackupManager.decode(BackupManager.encode(automixPayload)).getOrThrow()
        val restoredAutomix = restoredPlaybackSettings(current, decodedAutomix)
        assertEquals(CrossfadeMode.AUTOMIX, restoredAutomix.crossfadeMode)
        assertEquals(5, restoredAutomix.crossfadeDurationSec)

        val offPayload = AmPlayerBackupPayload(
            crossfadeDurationSec = 0,
            crossfadeModeName = "off",
        )
        val decodedOff = BackupManager.decode(BackupManager.encode(offPayload)).getOrThrow()
        val restoredOff = restoredPlaybackSettings(restoredAutomix, decodedOff)
        assertEquals(CrossfadeMode.OFF, restoredOff.crossfadeMode)
        assertEquals(0, restoredOff.crossfadeDurationSec)

        // Legacy backup without crossfadeModeName maps >0s -> FIXED and 0s -> OFF
        val legacyFixed = AmPlayerBackupPayload(crossfadeDurationSec = 6, crossfadeModeName = null)
        assertEquals(CrossfadeMode.FIXED, restoredPlaybackSettings(restoredAutomix, legacyFixed).crossfadeMode)
        val legacyOff = AmPlayerBackupPayload(crossfadeDurationSec = 0, crossfadeModeName = null)
        assertEquals(CrossfadeMode.OFF, restoredPlaybackSettings(restoredAutomix, legacyOff).crossfadeMode)

        // V2 export strips crossfadeModeName cleanly
        val v2 = BackupManager.assessV2Export(automixPayload) as V2ExportAssessment.Lossless
        assertNull(v2.payload.crossfadeModeName)
    }

    @Test
    fun invalidAudioSettingsAreRejectedBeforePersistence() {
        for (key in listOf("", "raw", "opus:-1", "unknown:128", "aac:128:64")) {
            val invalid = AmPlayerBackupPayload(cellularProfileKey = key)
            assertTrue(key, runCatching { restoredPlaybackSettings(PlaybackSettings(), invalid) }.isFailure)
        }
        val invalid = AmPlayerBackupPayload(crossfadeDurationSec = 99)
        assertTrue(runCatching { restoredPlaybackSettings(PlaybackSettings(), invalid) }.isFailure)

        val invalidMode = AmPlayerBackupPayload(crossfadeModeName = "invalid_dj_mode")
        assertTrue(runCatching { restoredPlaybackSettings(PlaybackSettings(), invalidMode) }.isFailure)

        for (badFadeMs in listOf(-100, 0, 49, 1_001, 5_000)) {
            val invalidFade = AmPlayerBackupPayload(playPauseFadeDurationMs = badFadeMs)
            assertTrue("badFadeMs=$badFadeMs", runCatching { restoredPlaybackSettings(PlaybackSettings(), invalidFade) }.isFailure)
        }
    }

    @Test
    fun backupV6RoundTripsPlayPauseFadePreservesLegacyDefaultsAndStripsOnV2Downgrade() {
        val current = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 350)

        // Older backup with null play/pause fade fields preserves existing device choice
        val legacyPayload = AmPlayerBackupPayload()
        val legacyRestored = restoredPlaybackSettings(current, legacyPayload)
        assertTrue(legacyRestored.playPauseFadeEnabled)
        assertEquals(350, legacyRestored.playPauseFadeDurationMs)

        // Backup v6 with explicit disabled + custom duration round-trips cleanly
        val v6Payload = AmPlayerBackupPayload(
            playPauseFadeEnabled = false,
            playPauseFadeDurationMs = 600,
        )
        val decoded = BackupManager.decode(BackupManager.encode(v6Payload)).getOrThrow()
        val restored = restoredPlaybackSettings(current, decoded)
        assertEquals(false, restored.playPauseFadeEnabled)
        assertEquals(600, restored.playPauseFadeDurationMs)

        // V2 export strips optional v6 play/pause fade fields cleanly
        val v2 = BackupManager.assessV2Export(v6Payload) as V2ExportAssessment.Lossless
        assertNull(v2.payload.playPauseFadeEnabled)
        assertNull(v2.payload.playPauseFadeDurationMs)
    }

    @Test
    fun backupV6RoundTripsDsdOutputModeAndPauseOnDirectFailureWhileKeepingUsbDeviceLocal() {
        val current = PlaybackSettings(
            usbExclusiveEnabled = true,
            selectedUsbDeviceKey = "usb:20b1:3008:uac2",
            dsdOutputMode = com.amplayer.navidrome.core.model.DsdOutputMode.AUTO,
            pauseOnDirectOutputFailure = false,
        )

        val v6 = AmPlayerBackupPayload(
            dsdOutputModeName = "PREFER_NATIVE_DSD",
            pauseOnDirectOutputFailure = true,
        )
        val decoded = BackupManager.decode(BackupManager.encode(v6)).getOrThrow()
        val restored = restoredPlaybackSettings(current, decoded)
        assertEquals(com.amplayer.navidrome.core.model.DsdOutputMode.PREFER_NATIVE_DSD, restored.dsdOutputMode)
        assertEquals(true, restored.pauseOnDirectOutputFailure)
        // USB exclusive device binding stays strictly device-local
        assertEquals(true, restored.usbExclusiveEnabled)
        assertEquals("usb:20b1:3008:uac2", restored.selectedUsbDeviceKey)

        // Legacy v5 names still decode cleanly
        val legacyDop = AmPlayerBackupPayload(dsdOutputModeName = "DOP_WHEN_VERIFIED_BIT_PERFECT")
        assertEquals(
            com.amplayer.navidrome.core.model.DsdOutputMode.PREFER_DOP,
            restoredPlaybackSettings(current, legacyDop).dsdOutputMode,
        )
        val legacyPcm = AmPlayerBackupPayload(dsdOutputModeName = "PCM_CONVERSION")
        assertEquals(
            com.amplayer.navidrome.core.model.DsdOutputMode.ALWAYS_PCM,
            restoredPlaybackSettings(current, legacyPcm).dsdOutputMode,
        )

        val v2 = BackupManager.assessV2Export(v6) as V2ExportAssessment.Lossless
        assertNull(v2.payload.dsdOutputModeName)
        assertNull(v2.payload.pauseOnDirectOutputFailure)
    }
}
