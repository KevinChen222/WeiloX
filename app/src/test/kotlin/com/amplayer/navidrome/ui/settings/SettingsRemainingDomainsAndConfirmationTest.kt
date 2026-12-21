package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.AudioQualityTier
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsRemainingDomainsAndConfirmationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun appearanceAndAudioBindersRouteEachCallbackToExactOwnerAndRebindCleanly() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val repo1 = RecordingPlaybackSettingsRepository()
                val uiPrefsRepo1 = AppUiPreferencesRepository(
                    PreferenceDataStoreFactory.create(scope = scope) {
                        File(tempFolder.root, "r09_host1.preferences_pb")
                    },
                    context = null,
                )
                val vm1 = UiSettingsViewModel(uiPrefsRepo1, repo1, scopeOverride = scope)

                val repo2 = RecordingPlaybackSettingsRepository()
                val uiPrefsRepo2 = AppUiPreferencesRepository(
                    PreferenceDataStoreFactory.create(scope = scope) {
                        File(tempFolder.root, "r09_host2.preferences_pb")
                    },
                    context = null,
                )
                val vm2 = UiSettingsViewModel(uiPrefsRepo2, repo2, scopeOverride = scope)

                var appearance = bindSettingsAppearanceActions(vm1)
                var audio = bindSettingsAudioActions(vm1)

                appearance.onSelectThemeMode(AmThemeMode.OLED_BLACK)
                appearance.onSelectGlassTier(LiquidGlassTier.BALANCED_HAZE)
                appearance.onSetGlassBlurStrength(0.65f)

                val prefs1 = uiPrefsRepo1.preferences.first {
                    it.themeModeName == AmThemeMode.OLED_BLACK.name &&
                        it.glassTierName == LiquidGlassTier.BALANCED_HAZE.name &&
                        it.glassBlurStrength == 0.65f
                }
                assertEquals(AmThemeMode.OLED_BLACK.name, prefs1.themeModeName)
                assertEquals(LiquidGlassTier.BALANCED_HAZE.name, prefs1.glassTierName)
                assertEquals(0.65f, prefs1.glassBlurStrength, 0.001f)

                val wifiProfile = TranscodeProfile(format = AudioFormat.FLAC, maxBitRateKbps = 0)
                val cellularProfile = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 128)
                val customProfile = PerDeviceAudioProfile(
                    category = AudioDeviceCategory.USB_DAC,
                    directBypass = true,
                )
                audio.onUpdateWifiProfile(wifiProfile)
                audio.onUpdateCellularProfile(cellularProfile)
                audio.onUpdateStreamingQualityCeiling(AudioQualityTier.HIGH)
                audio.onUpdateReplayGainMode(ReplayGainMode.ALBUM)
                audio.onUpdateReplayGainPreAmpDb(2.5)
                audio.onUpdateCrossfadeDurationSec(4)
                audio.onUpdateCrossfadeMode(CrossfadeMode.FIXED, 6)
                audio.onDirectBypass(true)
                audio.onUpdateOutputBackendPreference(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY)
                audio.onUpdateBufferProfile(AudioBufferProfile.HIRES_RESILIENT)
                audio.onUpdateDsdOutputMode(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT)
                audio.onUpdateDspSettings(DspSettings(mono = true))
                audio.onSetPerDeviceProfilesEnabled(true)
                audio.onUpdatePerDeviceProfile(customProfile)

                val settled1 = repo1.settings.first {
                    it.wifiProfile == wifiProfile &&
                        it.cellularProfile == cellularProfile &&
                        it.streamingQualityCeiling == AudioQualityTier.HIGH &&
                        it.replayGainMode == ReplayGainMode.ALBUM &&
                        it.replayGainPreAmpDb == 2.5 &&
                        it.crossfadeDurationSec == 6 &&
                        it.crossfadeMode == CrossfadeMode.FIXED &&
                        it.directBypass &&
                        it.outputBackendPreference == AudioOutputBackendPreference.AAUDIO_LOW_LATENCY &&
                        it.bufferProfile == AudioBufferProfile.HIRES_RESILIENT &&
                        it.dsdOutputMode == DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT &&
                        it.dspSettings.mono &&
                        it.perDeviceProfilesEnabled &&
                        it.perDeviceProfiles[AudioDeviceCategory.USB_DAC]?.directBypass == true
                }
                assertTrue(settled1.directBypass)
                val vm1WritesBeforeRebind = repo1.writeCount

                // Rebind to host 2: subsequent calls must hit ONLY vm2 with zero stale calls to vm1.
                appearance = bindSettingsAppearanceActions(vm2)
                audio = bindSettingsAudioActions(vm2)

                appearance.onSelectThemeMode(AmThemeMode.LIGHT)
                audio.onDirectBypass(true)

                val prefs2 = uiPrefsRepo2.preferences.first { it.themeModeName == AmThemeMode.LIGHT.name }
                val settled2 = repo2.settings.first { it.directBypass }
                assertEquals(AmThemeMode.LIGHT.name, prefs2.themeModeName)
                assertTrue(settled2.directBypass)
                assertEquals(vm1WritesBeforeRebind, repo1.writeCount)
                assertEquals(AmThemeMode.OLED_BLACK.name, uiPrefsRepo1.preferences.first().themeModeName)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun audioActionsDefaultCrossfadeModeDelegatesToDurationSetter() {
        val durations = mutableListOf<Int>()
        val actions = SettingsAudioActions(
            onUpdateCrossfadeDurationSec = { durations += it },
        )

        actions.onUpdateCrossfadeMode(CrossfadeMode.OFF, 5)
        actions.onUpdateCrossfadeMode(CrossfadeMode.FIXED, null)
        actions.onUpdateCrossfadeMode(CrossfadeMode.FIXED, 7)
        actions.onUpdateCrossfadeMode(CrossfadeMode.AUTOMIX, 4)

        assertEquals(listOf(0, 3, 7), durations)
    }

    @Test
    fun navigationActionsRouteEachCallbackOnceAndRebindCleanly() {
        val firstHostEvents = mutableListOf<String>()
        val secondHostEvents = mutableListOf<String>()
        val serverId = ServerId("srv-home")

        var actions = SettingsNavigationActions(
            onBack = { firstHostEvents += "back" },
            onOpenServerManager = { firstHostEvents += "servers" },
            onOpenLicenses = { firstHostEvents += "licenses" },
            onSetBackgroundCatalogSyncEnabled = { id, enabled -> firstHostEvents += "sync:${id.value}:$enabled" },
            onRebuildCatalogIndex = { firstHostEvents += "rebuild" },
            onRescanActiveLocalFolder = { firstHostEvents += "rescan" },
            onSignOut = { firstHostEvents += "signOut" },
        )

        actions.onBack()
        actions.onOpenServerManager()
        actions.onOpenLicenses()
        actions.onSetBackgroundCatalogSyncEnabled(serverId, false)
        actions.onRebuildCatalogIndex()
        actions.onRescanActiveLocalFolder()
        actions.onSignOut()

        assertEquals(
            listOf("back", "servers", "licenses", "sync:srv-home:false", "rebuild", "rescan", "signOut"),
            firstHostEvents,
        )

        actions = SettingsNavigationActions(
            onBack = { secondHostEvents += "back" },
            onOpenServerManager = { secondHostEvents += "servers" },
            onOpenLicenses = { secondHostEvents += "licenses" },
            onRebuildCatalogIndex = { secondHostEvents += "rebuild" },
        )
        actions.onBack()
        actions.onOpenServerManager()
        actions.onOpenLicenses()
        actions.onRebuildCatalogIndex()

        assertEquals(7, firstHostEvents.size)
        assertEquals(listOf("back", "servers", "licenses", "rebuild"), secondHostEvents)
    }

    @Test
    fun confirmationDialogStateGuardsDoubleTapCancelDismissAndReopen() {
        val dialog = SettingsConfirmationDialogState()
        var submissions = 0

        // Confirm while closed does nothing.
        assertFalse(dialog.isVisible)
        assertFalse(dialog.confirm { submissions += 1 })
        assertEquals(0, submissions)

        // Opening is idempotent (cannot open duplicate dialog).
        dialog.open()
        assertTrue(dialog.isVisible)
        dialog.open()
        assertTrue(dialog.isVisible)

        // Cancel / outside tap / Back dismisses cleanly with zero submissions.
        dialog.dismiss()
        assertFalse(dialog.isVisible)
        assertFalse(dialog.confirm { submissions += 1 })
        assertEquals(0, submissions)

        // Re-opening after cancel and rapid double-tapping confirm executes strictly once.
        dialog.open()
        assertTrue(dialog.isVisible)
        assertTrue(dialog.confirm { submissions += 1 })
        assertFalse(dialog.isVisible)
        assertFalse(dialog.confirm { submissions += 1 })
        assertEquals(1, submissions)

        // Subsequent open cycle works cleanly.
        dialog.open()
        assertTrue(dialog.isVisible)
        assertTrue(dialog.confirm { submissions += 1 })
        assertEquals(2, submissions)
    }

    @Test
    fun subPageTransitionsPreserveDirectionAndRootReset() {
        val toHifi = openSettingsSubPage(SettingsSubPage.HIFI_DSP)
        assertEquals(SettingsSubPage.HIFI_DSP, toHifi.activeSubPage)
        assertTrue(toHifi.isForward)

        val toCustomization = openSettingsSubPage(SettingsSubPage.CUSTOMIZATION)
        assertEquals(SettingsSubPage.CUSTOMIZATION, toCustomization.activeSubPage)
        assertTrue(toCustomization.isForward)

        val backToRoot = popSettingsSubPageToRoot()
        assertEquals(SettingsSubPage.ROOT, backToRoot.activeSubPage)
        assertFalse(backToRoot.isForward)
    }

    private class RecordingPlaybackSettingsRepository : PlaybackSettingsRepository {
        private val state = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = state
        var writeCount: Int = 0
            private set

        private fun mutate(transform: (PlaybackSettings) -> PlaybackSettings) {
            writeCount += 1
            state.update(transform)
        }

        override suspend fun updateWifiProfile(profile: TranscodeProfile) = mutate { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = mutate { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = mutate { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = mutate { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = mutate { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = mutate { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = mutate { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = mutate { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) = mutate { it.copy(offlineDownloadQuality = quality) }
        override suspend fun updatePlaybackSpeed(speed: Float) = mutate { it.copy(playbackSpeed = speed) }
        override suspend fun updateLockPitch(lockPitch: Boolean) = mutate { it.copy(lockPitch = lockPitch) }
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) = mutate { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = mutate(transform)
    }
}
