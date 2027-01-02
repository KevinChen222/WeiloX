package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun backupV5RoundTripsCrossfadeModeOffFixedAutomix() {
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
    fun backupV6RoundTripsPlayPauseFadeAndPreservesLegacyDefaults() {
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

        // Fresh default settings without fade fields in backup keep the 500 ms default,
        // while an explicit 200 ms choice in Backup v6 round-trips cleanly as 200 ms.
        val freshDefault = restoredPlaybackSettings(PlaybackSettings(), legacyPayload)
        assertEquals(500, freshDefault.playPauseFadeDurationMs)

        val explicit200 = AmPlayerBackupPayload(
            playPauseFadeEnabled = true,
            playPauseFadeDurationMs = 200,
        )
        val decoded200 = BackupManager.decode(BackupManager.encode(explicit200)).getOrThrow()
        assertEquals(200, restoredPlaybackSettings(PlaybackSettings(), decoded200).playPauseFadeDurationMs)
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
    }

    @Test
    fun backupV6RoundTripsFullPrecisionParametricEqAndPreservesOtherDspSettings() {
        val existingOtherDsp = DspSettings(
            parametricEq = ParametricEqSettings(
                enabled = false,
                preampDb = -4.0,
                bands = listOf(PeqBand(PeqFilterType.PEAK, 500.0, 1.0, 2.0)),
            ),
            limiter = LimiterSettings(enabled = true, thresholdDb = -1.5),
            replayGainPreventClipping = false,
            balance = -0.25f,
            mono = true,
            crossfeed = 0.4f,
            dither = DitherMode.TPDF,
        )
        val current = PlaybackSettings(
            dspSettings = existingOtherDsp,
            playPauseFadeEnabled = false,
            playPauseFadeDurationMs = 450,
        )

        val expectedPeq = ParametricEqSettings(
            enabled = true,
            preampDb = -1.25,
            bands = listOf(
                PeqBand(PeqFilterType.LOW_SHELF, 105.0, 0.7071067811865476, 3.75),
                PeqBand(PeqFilterType.PEAK, 1234.0, 12.34, -3.45),
                PeqBand(PeqFilterType.HIGH_SHELF, 12345.67, 15.99, 2.125),
            ),
        )
        val payload = AmPlayerBackupPayload(
            parametricEq = encodeBackupParametricEq(expectedPeq),
        )

        val encoded = BackupManager.encode(payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(expectedPeq, plan.parametricEq)

        val restored = restoredPlaybackSettings(current, plan)
        assertEquals(expectedPeq, restored.dspSettings.parametricEq)
        assertEquals(1234.0, restored.dspSettings.parametricEq.bands[1].frequencyHz, 0.0)
        assertEquals(12.34, restored.dspSettings.parametricEq.bands[1].q, 0.0)
        assertEquals(-3.45, restored.dspSettings.parametricEq.bands[1].gainDb, 0.0)
        assertEquals(-1.25, restored.dspSettings.parametricEq.preampDb, 0.0)
        assertEquals(0.7071067811865476, restored.dspSettings.parametricEq.bands[0].q, 0.0)
        // Unrelated DSP & fade fields stay intact
        assertEquals(existingOtherDsp.limiter, restored.dspSettings.limiter)
        assertEquals(existingOtherDsp.replayGainPreventClipping, restored.dspSettings.replayGainPreventClipping)
        assertEquals(existingOtherDsp.balance, restored.dspSettings.balance)
        assertEquals(existingOtherDsp.mono, restored.dspSettings.mono)
        assertEquals(existingOtherDsp.crossfeed, restored.dspSettings.crossfeed)
        assertEquals(existingOtherDsp.dither, restored.dspSettings.dither)
        assertFalse(restored.playPauseFadeEnabled)
        assertEquals(450, restored.playPauseFadeDurationMs)
    }

    @Test
    fun backupParametricEqClampsOutOfRangeFiltersInvalidTypesAndCapsAt32Bands() {
        val rawBands = buildList {
            add(BackupPeqBand(typeName = "UNKNOWN_FILTER", frequencyHz = 1000.0, q = 1.0, gainDb = 2.0))
            add(BackupPeqBand(typeName = "PEAK", frequencyHz = Double.NaN, q = 1.0, gainDb = 1.0))
            add(BackupPeqBand(typeName = "PEAK", frequencyHz = 1000.0, q = Double.POSITIVE_INFINITY, gainDb = 1.0))
            add(BackupPeqBand(typeName = "PEAK", frequencyHz = 1000.0, q = 1.0, gainDb = Double.NEGATIVE_INFINITY))
            add(BackupPeqBand(typeName = "LOW_SHELF", frequencyHz = 5.0, q = 0.01, gainDb = -40.0))
            add(BackupPeqBand(typeName = "HIGH_SHELF", frequencyHz = 48000.0, q = 30.0, gainDb = 40.0))
            repeat(35) { idx ->
                add(BackupPeqBand(typeName = "PEAK", frequencyHz = 100.0 + idx * 50.0, q = 1.5, gainDb = 0.5))
            }
        }
        val payload = AmPlayerBackupPayload(
            parametricEq = BackupParametricEq(
                enabled = true,
                preampDb = -99.0,
                bands = rawBands,
            ),
        )
        val plan = BackupManager.prepareRestorePlan(payload)
        val peq = requireNotNull(plan.parametricEq)
        assertTrue(peq.enabled)
        assertEquals(-24.0, peq.preampDb, 0.0)
        assertEquals(ParametricEqSettings.MAX_BANDS, peq.bands.size)
        assertEquals(PeqBand(PeqFilterType.LOW_SHELF, 20.0, 0.1, -24.0), peq.bands[0])
        assertEquals(PeqBand(PeqFilterType.HIGH_SHELF, 20_000.0, 16.0, 24.0), peq.bands[1])

        // Non-finite preamp falls back safely to 0.0
        val nanPreampPlan = BackupManager.prepareRestorePlan(
            AmPlayerBackupPayload(
                parametricEq = BackupParametricEq(
                    enabled = true,
                    preampDb = Double.NaN,
                    bands = emptyList(),
                ),
            ),
        )
        assertEquals(0.0, requireNotNull(nanPreampPlan.parametricEq).preampDb, 0.0)
    }

    @Test
    fun legacyBackupWithoutParametricEqPreservesExistingUserPeq() {
        val existingPeq = ParametricEqSettings(
            enabled = true,
            preampDb = -2.75,
            bands = listOf(PeqBand(PeqFilterType.PEAK, 1234.0, 4.25, -3.5)),
        )
        val current = PlaybackSettings(
            dspSettings = DspSettings(parametricEq = existingPeq),
        )
        val legacyJson = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()
        val decoded = BackupManager.decode(legacyJson).getOrThrow()
        assertNull(decoded.parametricEq)
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertNull(plan.parametricEq)
        val restored = restoredPlaybackSettings(current, plan)
        assertEquals(existingPeq, restored.dspSettings.parametricEq)
    }
}
