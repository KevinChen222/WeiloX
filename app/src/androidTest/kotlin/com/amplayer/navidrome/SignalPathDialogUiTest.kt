package com.amplayer.navidrome

import android.media.AudioDeviceInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.designsystem.theme.AppleMusicTheme
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.player.NowPlayingMediaInfoDialog
import com.amplayer.navidrome.ui.player.PlayerMediaInfo
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.junit.Rule
import org.junit.Test

class SignalPathDialogUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dialogShowsFiveStagesTracksOfflineDeviceAndReleasesRouteOnDismiss() {
        val visible = mutableStateOf(true)
        val observers = AtomicInteger()
        val output = MutableStateFlow<PlaybackOutputDevice?>(PlaybackOutputDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, null))
        val devices = output.onStart { observers.incrementAndGet() }.onCompletion { observers.decrementAndGet() }
        compose.setContent {
            AppleMusicTheme(themeMode = AmThemeMode.LIGHT) {
                if (visible.value) {
                    NowPlayingMediaInfoDialog(
                        mediaInfo = PlayerMediaInfo("FLAC", false),
                        playbackState = PlaybackUiState(offlineMode = true, directBypass = true),
                        onDismiss = { visible.value = false },
                        devices = devices,
                    )
                }
            }
        }
        compose.waitUntil(5_000) { observers.get() == 1 }
        for (title in listOf(
            R.string.signal_stage_source, R.string.signal_stage_decoder, R.string.signal_stage_dsp,
            R.string.signal_stage_track, R.string.signal_stage_route,
        )) {
            compose.onNodeWithText(compose.activity.getString(title)).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.signal_speaker)).performScrollTo().assertIsDisplayed()
        output.value = PlaybackOutputDevice(AudioDeviceInfo.TYPE_USB_DEVICE, "USB test DAC")
        compose.onNodeWithText("USB test DAC").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.signal_done)).performClick()
        compose.waitUntil(5_000) { observers.get() == 0 }
        compose.onNodeWithText("USB test DAC").assertDoesNotExist()
    }
}
