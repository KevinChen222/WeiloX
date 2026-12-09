package com.amplayer.navidrome.ui.player

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.ui.UiSettingsViewModel
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HifiDspUiReducerTest {

    @Test
    fun `previewAutoEq parses EqualizerAPO bands and recommends anti-clipping preamp`() {
        val raw = """
            # Sample AutoEQ profile
            Preamp: -4.2 dB
            Filter 1: ON LSC Fc 105 Hz Gain 3.8 dB Q 0.70
            Filter 2: ON PK Fc 2400 Hz Gain 2.1 dB Q 1.80
            Filter 3: ON HSC Fc 9500 Hz Gain -1.5 dB Q 0.71
            Filter 4: OFF PK Fc 500 Hz Gain 5.0 dB Q 1.0
        """.trimIndent()

        val preview = HifiDspUiReducer.previewAutoEq(raw)
        assertTrue(preview.canApply)
        assertEquals(3, preview.parsedBandCount)
        assertEquals(-4.2, preview.recommendedPreampDb, 0.001)

        val applied = HifiDspUiReducer.applyAutoEq(DspSettings(), preview)
        assertTrue(applied.parametricEq.enabled)
        assertEquals(3, applied.parametricEq.bands.size)
        assertEquals(-4.2, applied.parametricEq.preampDb, 0.001)
        assertEquals(PeqFilterType.LOW_SHELF, applied.parametricEq.bands[0].type)
        assertEquals(PeqFilterType.PEAK, applied.parametricEq.bands[1].type)
        assertEquals(PeqFilterType.HIGH_SHELF, applied.parametricEq.bands[2].type)

        val emptyPreview = HifiDspUiReducer.previewAutoEq("   ")
        assertFalse(emptyPreview.canApply)
        assertEquals(0, emptyPreview.parsedBandCount)
    }

    @Test
    fun `peq band reducer enforces 32-band cap and clamps frequency Q and gain`() {
        var peq = ParametricEqSettings()
        repeat(35) {
            peq = HifiDspUiReducer.addDefaultPeqBand(peq)
        }
        assertEquals(ParametricEqSettings.MAX_BANDS, peq.bands.size)
        assertTrue(peq.enabled)

        peq = HifiDspUiReducer.updatePeqBand(peq, 0) {
            PeqBand(type = PeqFilterType.HIGH_SHELF, frequencyHz = 12_000.0, q = 2.5, gainDb = -6.0)
        }
        assertEquals(PeqFilterType.HIGH_SHELF, peq.bands[0].type)
        assertEquals(12_000.0, peq.bands[0].frequencyHz, 0.01)
        assertEquals(2.5, peq.bands[0].q, 0.01)
        assertEquals(-6.0, peq.bands[0].gainDb, 0.01)

        val afterRemove = HifiDspUiReducer.removePeqBand(peq, 0)
        assertEquals(ParametricEqSettings.MAX_BANDS - 1, afterRemove.bands.size)

        val flattened = HifiDspUiReducer.resetPeqGainsToFlat(
            ParametricEqSettings(
                enabled = true,
                preampDb = -4.5,
                bands = listOf(
                    PeqBand(PeqFilterType.PEAK, 1_000.0, 1.4, 6.0),
                    PeqBand(PeqFilterType.LOW_SHELF, 80.0, 0.7, -3.0),
                ),
            ),
        )
        assertEquals(0.0, flattened.preampDb, 0.001)
        assertTrue(flattened.bands.all { it.gainDb == 0.0 })
        assertEquals(2, flattened.bands.size)
    }

    @Test
    fun `peq response curve accurately evaluates peak boost shelf tilt and log frequency round-trip`() {
        val logT = HifiDspUiReducer.normalizedLogFrequency(1_000.0)
        assertEquals(1_000.0, HifiDspUiReducer.frequencyFromNormalizedLog(logT), 1.0)
        assertEquals(0f, HifiDspUiReducer.normalizedLogFrequency(20.0), 0.0001f)
        assertEquals(1f, HifiDspUiReducer.normalizedLogFrequency(20_000.0), 0.0001f)

        val peakBand = PeqBand(PeqFilterType.PEAK, frequencyHz = 1_000.0, q = 1.4, gainDb = 6.0)
        val peakAtCenter = HifiDspUiReducer.evaluateBiquadMagnitudeDb(peakBand, 1_000.0)
        val peakFarLow = HifiDspUiReducer.evaluateBiquadMagnitudeDb(peakBand, 30.0)
        assertEquals(6.0, peakAtCenter, 0.15)
        assertEquals(0.0, peakFarLow, 0.25)

        val lowShelf = PeqBand(PeqFilterType.LOW_SHELF, frequencyHz = 120.0, q = 0.707, gainDb = -4.0)
        val shelfLow = HifiDspUiReducer.evaluateBiquadMagnitudeDb(lowShelf, 25.0)
        val shelfHigh = HifiDspUiReducer.evaluateBiquadMagnitudeDb(lowShelf, 10_000.0)
        assertTrue(shelfLow < -3.0)
        assertEquals(0.0, shelfHigh, 0.2)

        val curve = HifiDspUiReducer.computePeqResponseCurveDb(
            ParametricEqSettings(enabled = true, preampDb = -2.0, bands = listOf(peakBand)),
            sampleCount = 65,
        )
        assertEquals(65, curve.size)
        assertTrue(curve.all { it.isFinite() && it in -24f..24f })
        assertTrue(curve.max() > 3.0f)
    }

    @Test
    fun `resolveProfile returns default profile when category has no custom entry`() {
        val usb = PerDeviceAudioProfile(
            category = AudioDeviceCategory.USB_DAC,
            directBypass = true,
            safeVolumeRestorePercent = 50,
        )
        val map = mapOf(AudioDeviceCategory.USB_DAC to usb)
        assertEquals(usb, HifiDspUiReducer.resolveProfile(map, AudioDeviceCategory.USB_DAC))

        val btDefault = HifiDspUiReducer.resolveProfile(map, AudioDeviceCategory.BLUETOOTH)
        assertEquals(AudioDeviceCategory.BLUETOOTH, btDefault.category)
        assertFalse(btDefault.directBypass)
        assertEquals(60, btDefault.safeVolumeRestorePercent)
    }

    @Test
    fun `UiSettingsViewModel persists output backend buffer profile DSP and per-device profiles`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tempFile = File.createTempFile("ui-prefs-hifi", ".preferences_pb")
        tempFile.delete()
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = vmScope, produceFile = { tempFile })
            val uiPrefsRepo = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            val playbackSettingsRepo = InMemoryPlaybackSettingsRepository()
            val vm = UiSettingsViewModel(
                uiPreferencesRepository = uiPrefsRepo,
                playbackSettingsRepository = playbackSettingsRepo,
                scopeOverride = vmScope,
            )

            vm.updateOutputBackendPreference(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT)
            vm.updateBufferProfile(AudioBufferProfile.HIRES_RESILIENT)
            vm.updateDsdOutputMode(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT)
            val customDsp = DspSettings(
                parametricEq = ParametricEqSettings(
                    enabled = true,
                    preampDb = -3.0,
                    bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.4, 3.0)),
                ),
                limiter = LimiterSettings(enabled = true, thresholdDb = -0.5),
                balance = 0.15f,
                mono = false,
                crossfeed = 0.25f,
                dither = DitherMode.TPDF,
            )
            vm.updateDspSettings(customDsp)
            vm.setPerDeviceProfilesEnabled(true)
            val dacProfile = PerDeviceAudioProfile(
                category = AudioDeviceCategory.USB_DAC,
                directBypass = true,
                safeVolumeRestorePercent = 45,
            )
            vm.updatePerDeviceProfile(dacProfile)

            val converged = withTimeout(3_000L) {
                vm.playbackSettings.first {
                    it.outputBackendPreference == AudioOutputBackendPreference.ANDROID14_BIT_PERFECT &&
                        it.bufferProfile == AudioBufferProfile.HIRES_RESILIENT &&
                        it.dsdOutputMode == DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT &&
                        it.dspSettings == customDsp &&
                        it.perDeviceProfilesEnabled &&
                        it.perDeviceProfiles[AudioDeviceCategory.USB_DAC] == dacProfile
                }
            }
            assertEquals(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, converged.outputBackendPreference)
            assertEquals(AudioBufferProfile.HIRES_RESILIENT, converged.bufferProfile)
            assertEquals(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT, converged.dsdOutputMode)
            assertEquals(customDsp, converged.dspSettings)
            assertEquals(dacProfile, converged.perDeviceProfiles[AudioDeviceCategory.USB_DAC])
        } finally {
            vmScope.cancel()
            tempFile.delete()
        }
    }

    private class InMemoryPlaybackSettingsRepository : PlaybackSettingsRepository {
        private val _settings = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = _settings

        override suspend fun updateWifiProfile(profile: TranscodeProfile) = _settings.update { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = _settings.update { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = _settings.update { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = _settings.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = _settings.update { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = _settings.update { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = _settings.update { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = _settings.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) =
            _settings.update { it.copy(offlineDownloadQuality = quality) }
        override suspend fun updatePlaybackSpeed(speed: Float) = _settings.update { it.copy(playbackSpeed = speed) }
        override suspend fun updateLockPitch(lockPitch: Boolean) = _settings.update { it.copy(lockPitch = lockPitch) }
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) =
            _settings.update { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = _settings.update(transform)
    }
}
