package com.amplayer.navidrome

import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import coil3.SingletonImageLoader
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.ui.AppleMusicAppShell
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.playlists.PlaylistEditorViewModel
import com.amplayer.navidrome.ui.requestHighestRefreshRateMode
import com.amplayer.navidrome.ui.updateAdaptiveRefreshRateHint
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var playbackController: PlaybackController

    private val playlistEditorViewModel: PlaylistEditorViewModel by viewModels()
    private val serverSessionViewModel: ServerSessionViewModel by viewModels()
    private val libraryBrowseViewModel: LibraryBrowseViewModel by viewModels()
    private val uiSettingsViewModel: UiSettingsViewModel by viewModels()
    private val lyricsViewModel: LyricsViewModel by viewModels()
    private val downloadsViewModel: DownloadsViewModel by viewModels()

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestHighestRefreshRateMode()
        enableEdgeToEdge()
        val launchShortcutAction = intent?.action
        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val configuration = LocalConfiguration.current
            val isWideLayout = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded ||
                configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true },
            ) {
                AppleMusicAppShell(
                    serverSessionViewModel = serverSessionViewModel,
                    libraryBrowseViewModel = libraryBrowseViewModel,
                    uiSettingsViewModel = uiSettingsViewModel,
                    playlistEditorViewModel = playlistEditorViewModel,
                    lyricsViewModel = lyricsViewModel,
                    downloadsViewModel = downloadsViewModel,
                    initialShortcutAction = launchShortcutAction,
                    isWideLayout = isWideLayout,
                    onDarkModeResolved = { isDark ->
                        val style = if (isDark) {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        }
                        enableEdgeToEdge(
                            statusBarStyle = style,
                            navigationBarStyle = style,
                        )
                    },
                    onSystemBarStylesResolved = { darkStatusBar, darkNavigationBar ->
                        val statusStyle = if (darkStatusBar) {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        }
                        val navStyle = if (darkNavigationBar) {
                            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                        }
                        enableEdgeToEdge(
                            statusBarStyle = statusStyle,
                            navigationBarStyle = navStyle,
                        )
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        playbackController.connect()
        AmAppShortcuts.publishDynamicShortcuts(
            context = this,
            lastTrackTitle = playbackController.playbackState.value.currentSong?.title,
        )
        updateAdaptiveRefreshRateHint(isActiveMotion = true)
    }

    override fun onStop() {
        updateAdaptiveRefreshRateHint(isActiveMotion = false)
        playbackController.disconnect()
        // M7.3: Proactively release non-essential decoded cover bitmaps when entering background
        runCatching { SingletonImageLoader.get(this).memoryCache?.clear() }
        super.onStop()
    }
}
