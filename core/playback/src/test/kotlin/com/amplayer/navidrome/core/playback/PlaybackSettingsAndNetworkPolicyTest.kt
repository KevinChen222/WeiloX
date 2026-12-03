package com.amplayer.navidrome.core.playback

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.buffer.AmLoadControlFactory
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackSettingsAndNetworkPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun settingsRepository_persistsAndClampsAllPlaybackSettings() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("playback_settings.preferences_pb") },
        )
        val repository = DataStorePlaybackSettingsRepository(dataStore)

        val defaults = repository.settings.first()
        assertEquals(TranscodeProfile.WiFiDefault, defaults.wifiProfile)
        assertEquals(TranscodeProfile.CellularDefault, defaults.cellularProfile)
        assertTrue(defaults.wifiProfile.isOriginalStream)
        assertTrue(defaults.cellularProfile.isOriginalStream)
        assertEquals(OfflineDownloadQuality.ORIGINAL_LOSSLESS, defaults.offlineDownloadQuality)
        assertEquals(ReplayGainMode.AUTO, defaults.replayGainMode)
        assertEquals(0.0, defaults.replayGainPreAmpDb, 1e-6)
        assertEquals(0, defaults.crossfadeDurationSec)
        assertEquals(1024, defaults.cacheSizeLimitMb)
        assertFalse(defaults.directBypass)

        repository.updateWifiProfile(TranscodeProfile(AudioFormat.FLAC, 0))
        repository.updateCellularProfile(TranscodeProfile.DataSaver)
        repository.updateReplayGainMode(ReplayGainMode.ALBUM)
        repository.updateReplayGainPreAmpDb(18.5) // clamped to 12.0
        repository.updateCrossfadeDurationSec(20) // clamped to 12
        repository.updateCacheSizeLimitMb(2048)
        repository.updateOfflineMode(true)
        repository.updateWifiOnlyDownloads(false)
        repository.updateOfflineDownloadQuality(OfflineDownloadQuality.OPUS_SPACE_SAVER)
        repository.updatePlaybackSpeed(1.37f) // snapped to 1.35x
        repository.updateLockPitch(false)
        repository.updateStatusBarLyricsEnabled(true)
        repository.setDirectBypass(true)

        val updated = repository.settings.first()
        assertEquals(AudioFormat.FLAC, updated.wifiProfile.format)
        assertEquals(TranscodeProfile.DataSaver, updated.cellularProfile)
        assertEquals(ReplayGainMode.ALBUM, updated.replayGainMode)
        assertEquals(12.0, updated.replayGainPreAmpDb, 1e-6)
        assertEquals(12, updated.crossfadeDurationSec)
        assertEquals(2048, updated.cacheSizeLimitMb)
        assertEquals(true, updated.offlineMode)
        assertEquals(false, updated.wifiOnlyDownloads)
        assertEquals(OfflineDownloadQuality.OPUS_SPACE_SAVER, updated.offlineDownloadQuality)
        assertEquals(1.35f, updated.playbackSpeed, 1e-4f)
        assertEquals(false, updated.lockPitch)
        assertEquals(true, updated.statusBarLyricsEnabled)
        assertTrue(updated.directBypass)
        assertEquals(1f, updated.effectiveSpeedConfig.sanitizedSpeed, 0f)
        assertTrue(updated.effectiveSpeedConfig.lockPitch)

        repository.setDirectBypass(false)
        val dspRestored = repository.settings.first()
        assertEquals(updated.copy(directBypass = false), dspRestored)
        assertEquals(1.35f, dspRestored.effectiveSpeedConfig.sanitizedSpeed, 1e-4f)
        assertFalse(dspRestored.effectiveSpeedConfig.lockPitch)

        // Stream cache limit 0 MB (disabled) must be accepted
        repository.updateCacheSizeLimitMb(0)
        assertEquals(0, repository.settings.first().cacheSizeLimitMb)
    }

    @Test
    fun networkStreamPolicy_selectsWifiOrCellularProfileByMeteredness() {
        val defaultSettings = PlaybackSettings()
        assertTrue(NetworkStreamPolicy.resolveProfile(defaultSettings, isMetered = false).isOriginalStream)
        assertTrue(NetworkStreamPolicy.resolveProfile(defaultSettings, isMetered = true).isOriginalStream)

        val customCellular = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 160)
        val settings = PlaybackSettings(
            wifiProfile = TranscodeProfile.WiFiDefault,
            cellularProfile = customCellular,
        )
        assertEquals(
            TranscodeProfile.WiFiDefault,
            NetworkStreamPolicy.resolveProfile(settings, isMetered = false),
        )
        assertEquals(
            customCellular,
            NetworkStreamPolicy.resolveProfile(settings, isMetered = true),
        )
    }

    @Test
    fun loadControlFactory_enforces12MbHardCapAndRadioWindowConstants() {
        assertEquals(12 * 1024 * 1024, AmLoadControlFactory.TARGET_BUFFER_BYTES)
        assertEquals(15_000, AmLoadControlFactory.MIN_BUFFER_MS)
        assertEquals(60_000, AmLoadControlFactory.MAX_BUFFER_MS)
        assertEquals(1_500, AmLoadControlFactory.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(3_000, AmLoadControlFactory.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertFalse(AmLoadControlFactory.PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS)
    }
}
