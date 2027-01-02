package com.amplayer.navidrome.core.playback

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.buffer.AmLoadControlFactory
import com.amplayer.navidrome.core.playback.di.evictConnectionPoolOffMainThread
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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
        assertEquals(CrossfadeMode.OFF, defaults.crossfadeMode)
        assertEquals(CrossfadeMode.OFF, defaults.effectiveCrossfadeMode)
        assertEquals(0, defaults.effectivePreloadCrossfadeSec)
        assertEquals(1024, defaults.cacheSizeLimitMb)
        assertFalse(defaults.directBypass)
        assertEquals(DsdOutputMode.AUTO, defaults.dsdOutputMode)
        assertFalse(defaults.usbExclusiveEnabled)
        assertFalse(defaults.pauseOnDirectOutputFailure)
        assertEquals(AudioQualityTier.HI_RES, defaults.streamingQualityCeiling)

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
        assertEquals(CrossfadeMode.FIXED, updated.crossfadeMode)
        assertEquals(12, updated.effectivePreloadCrossfadeSec)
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

        // Stage 4 Hi-Fi output backend, buffer profile, DSP & per-device profile persistence
        val customDsp = DspSettings(
            parametricEq = ParametricEqSettings(
                enabled = true,
                preampDb = -4.5,
                bands = listOf(
                    PeqBand(PeqFilterType.LOW_SHELF, 90.0, 0.71, 3.5),
                    PeqBand(PeqFilterType.PEAK, 3_500.0, 1.4, -2.0),
                ),
            ),
            limiter = LimiterSettings(enabled = true, thresholdDb = -1.5),
            replayGainPreventClipping = false,
            balance = -0.25f,
            mono = true,
            crossfeed = 0.4f,
            dither = DitherMode.TPDF,
        )
        val dacProfile = PerDeviceAudioProfile(
            category = AudioDeviceCategory.USB_DAC,
            directBypass = true,
            peq = customDsp.parametricEq,
            replayGainMode = ReplayGainMode.TRACK,
            crossfeed = 0.15f,
            safeVolumeRestorePercent = 50,
        )
        repository.updateOutputBackendPreference(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT)
        repository.updateDsdOutputMode(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT)
        repository.updateBufferProfile(AudioBufferProfile.HIRES_RESILIENT)
        repository.updateDspSettings(customDsp)
        repository.updatePerDeviceProfilesEnabled(true)
        repository.updatePerDeviceProfile(dacProfile)

        val hifi = repository.settings.first()
        assertEquals(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, hifi.outputBackendPreference)
        assertEquals(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT, hifi.dsdOutputMode)
        assertEquals(AudioBufferProfile.HIRES_RESILIENT, hifi.bufferProfile)
        assertEquals(customDsp, hifi.dspSettings)
        assertTrue(hifi.perDeviceProfilesEnabled)
        assertEquals(dacProfile, hifi.perDeviceProfiles[AudioDeviceCategory.USB_DAC])

        // Streaming quality ceiling persistence across all 5 tiers and updateSettings()
        for (tier in AudioQualityTier.CEILING_ORDER) {
            repository.updateStreamingQualityCeiling(tier)
            assertEquals(tier, repository.settings.first().streamingQualityCeiling)
        }
        repository.updateSettings { it.copy(streamingQualityCeiling = AudioQualityTier.LOSSLESS) }
        assertEquals(AudioQualityTier.LOSSLESS, repository.settings.first().streamingQualityCeiling)

        // 3-state CrossfadeMode persistence & Automix preload budget
        repository.updateCrossfadeMode(CrossfadeMode.AUTOMIX)
        val automix = repository.settings.first()
        assertEquals(CrossfadeMode.AUTOMIX, automix.crossfadeMode)
        assertEquals(CrossfadeMode.AUTOMIX, automix.effectiveCrossfadeMode)
        assertTrue(automix.isCrossfadeOrAutomixEnabled)
        assertTrue(automix.effectivePreloadCrossfadeSec >= PlaybackSettings.AUTOMIX_PRELOAD_CROSSFADE_BUDGET_SEC)

        repository.updateCrossfadeMode(CrossfadeMode.OFF)
        val off = repository.settings.first()
        assertEquals(CrossfadeMode.OFF, off.crossfadeMode)
        assertEquals(0, off.crossfadeDurationSec)
        assertFalse(off.isCrossfadeOrAutomixEnabled)

        repository.updateCrossfadeMode(CrossfadeMode.FIXED)
        val fixedRestored = repository.settings.first()
        assertEquals(CrossfadeMode.FIXED, fixedRestored.crossfadeMode)
        assertEquals(PlaybackSettings.DEFAULT_ENABLED_FIXED_CROSSFADE_SEC, fixedRestored.crossfadeDurationSec)

        // Play/pause fade defaults ON at 500ms, clamps/snaps 50..1000 step 50, and retains duration across disable/enable
        assertTrue(defaults.playPauseFadeEnabled)
        assertEquals(500, PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS)
        assertEquals(500, defaults.playPauseFadeDurationMs)

        repository.updatePlayPauseFadeDurationMs(425) // snaps to 450ms
        assertEquals(450, repository.settings.first().playPauseFadeDurationMs)
        repository.updatePlayPauseFadeDurationMs(10) // clamps to 50ms
        assertEquals(PlaybackSettings.MIN_PLAY_PAUSE_FADE_MS, repository.settings.first().playPauseFadeDurationMs)
        repository.updatePlayPauseFadeDurationMs(2_500) // clamps to 1000ms
        assertEquals(PlaybackSettings.MAX_PLAY_PAUSE_FADE_MS, repository.settings.first().playPauseFadeDurationMs)
        repository.updatePlayPauseFadeDurationMs(350)
        repository.updatePlayPauseFadeEnabled(false)

        val disabledFade = repository.settings.first()
        assertFalse(disabledFade.playPauseFadeEnabled)
        assertEquals(350, disabledFade.playPauseFadeDurationMs)

        // Re-enabling restores the previously chosen duration
        repository.updatePlayPauseFadeEnabled(true)
        val reEnabledFade = repository.settings.first()
        assertTrue(reEnabledFade.playPauseFadeEnabled)
        assertEquals(350, reEnabledFade.playPauseFadeDurationMs)
    }

    @Test
    fun playPauseFadeSettings_resetRemovesKey_preservesExplicit200_andUnrelatedUpdatesDoNotMaterializeDefault() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("play_pause_fade_settings.preferences_pb") },
        )
        val repository = DataStorePlaybackSettingsRepository(dataStore)
        val keyFadeEnabled = booleanPreferencesKey("play_pause_fade_enabled")
        val keyFadeDurationMs = intPreferencesKey("play_pause_fade_duration_ms")

        // 1. Fresh store resolves default 500ms without materializing keys on disk
        val initial = repository.settings.first()
        assertTrue(initial.playPauseFadeEnabled)
        assertEquals(500, initial.playPauseFadeDurationMs)
        assertFalse(keyFadeEnabled in dataStore.data.first())
        assertFalse(keyFadeDurationMs in dataStore.data.first())

        // 2. Unrelated full updateSettings (legacy backup restore / per-device audio profile) must NOT materialize default keys
        repository.updateSettings { it.copy(cacheSizeLimitMb = 2048, offlineMode = true) }
        val afterUnrelatedFullUpdate = dataStore.data.first()
        assertFalse("Unrelated updateSettings must not materialize play_pause_fade_enabled", keyFadeEnabled in afterUnrelatedFullUpdate)
        assertFalse("Unrelated updateSettings must not materialize play_pause_fade_duration_ms", keyFadeDurationMs in afterUnrelatedFullUpdate)
        assertEquals(500, repository.settings.first().playPauseFadeDurationMs)

        // 3. Scrobble partial updates bypass full updateSettings and do not materialize fade keys
        val serverA = ServerId("srv-scrobble-a")
        repository.updateScrobbleHistorySyncEnabled(false)
        repository.updateServerScrobbleSyncEnabled(serverA, false)
        val afterScrobble = repository.settings.first()
        assertFalse(afterScrobble.scrobbleHistorySyncEnabled)
        assertFalse(afterScrobble.isServerScrobbleSyncEnabled(serverA))
        assertFalse(keyFadeEnabled in dataStore.data.first())
        assertFalse(keyFadeDurationMs in dataStore.data.first())
        repository.updateServerScrobbleSyncEnabled(serverA, true)
        assertTrue(repository.settings.first().isServerScrobbleSyncEnabled(serverA))

        // 4. Explicit user choice of 200ms is persisted and NEVER auto-migrated to 500ms across unrelated updates
        repository.updatePlayPauseFadeDurationMs(200)
        assertEquals(200, dataStore.data.first()[keyFadeDurationMs])
        repository.updateSettings { it.copy(wifiOnlyDownloads = false) }
        assertEquals(200, dataStore.data.first()[keyFadeDurationMs])
        assertEquals(200, repository.settings.first().playPauseFadeDurationMs)

        // 5. resetPlayPauseFadeDurationMs removes the persisted key so unset follows DEFAULT_PLAY_PAUSE_FADE_MS (500)
        repository.resetPlayPauseFadeDurationMs()
        assertFalse("Reset must remove persisted duration key", keyFadeDurationMs in dataStore.data.first())
        assertEquals(500, repository.settings.first().playPauseFadeDurationMs)

        // 6. Full updateSettings with explicit non-default values DOES persist them (e.g. Backup v6 restore)
        repository.updateSettings { it.copy(playPauseFadeEnabled = false, playPauseFadeDurationMs = 200) }
        val afterExplicitBackup = dataStore.data.first()
        assertEquals(false, afterExplicitBackup[keyFadeEnabled])
        assertEquals(200, afterExplicitBackup[keyFadeDurationMs])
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
        assertEquals(900, AmLoadControlFactory.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(3_000, AmLoadControlFactory.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertFalse(AmLoadControlFactory.PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS)
        AmLoadControlFactory.create(AudioBufferProfile.STANDARD)
        AmLoadControlFactory.create(AudioBufferProfile.HIRES_RESILIENT)
    }

    @Test
    fun evictConnectionPoolOffMainThread_closesIdleSocketOnDispatcherThreadAndHandlesShutdown() {
        val callerThread = Thread.currentThread()
        val executedThread = AtomicReference<Thread?>()
        val ranLatch = CountDownLatch(1)
        val rawExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "test-okhttp-evictor").apply { isDaemon = true }
        }
        val trackingExecutor = object : java.util.concurrent.AbstractExecutorService() {
            override fun execute(command: Runnable) {
                rawExecutor.execute {
                    executedThread.set(Thread.currentThread())
                    try {
                        command.run()
                    } finally {
                        ranLatch.countDown()
                    }
                }
            }
            override fun shutdown() = rawExecutor.shutdown()
            override fun shutdownNow(): MutableList<Runnable> = rawExecutor.shutdownNow()
            override fun isShutdown(): Boolean = rawExecutor.isShutdown
            override fun isTerminated(): Boolean = rawExecutor.isTerminated
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean =
                rawExecutor.awaitTermination(timeout, unit)
        }
        val client = OkHttpClient.Builder()
            .dispatcher(Dispatcher(trackingExecutor))
            .build()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("ok"))
            client.newCall(Request.Builder().url(server.url("/ping")).build()).execute().use { resp ->
                assertTrue(resp.isSuccessful)
            }
            assertEquals(1, client.connectionPool.idleConnectionCount())

            evictConnectionPoolOffMainThread(client)
            assertTrue("Eviction task should run on dispatcher executor", ranLatch.await(5, TimeUnit.SECONDS))
            assertNotSame(callerThread, executedThread.get())
            assertEquals("test-okhttp-evictor", executedThread.get()?.name)
            assertEquals(0, client.connectionPool.idleConnectionCount())
        }

        // Calling after dispatcher shutdown must not throw RejectedExecutionException.
        trackingExecutor.shutdownNow()
        evictConnectionPoolOffMainThread(client)
    }
}
