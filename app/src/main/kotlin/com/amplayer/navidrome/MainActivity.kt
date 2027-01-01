package com.amplayer.navidrome

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.ui.AppleMusicAppShell
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.ServerSessionViewModel
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkRuntime
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.lyrics.LyricsViewModel
import com.amplayer.navidrome.ui.navigation.PredictiveBackPolicy
import com.amplayer.navidrome.ui.playlists.PlaylistEditorViewModel
import com.amplayer.navidrome.ui.plugin.PendingPluginDeepLink
import com.amplayer.navidrome.ui.plugin.PluginDeepLinkParser
import com.amplayer.navidrome.ui.requestHighestRefreshRateMode
import com.amplayer.navidrome.ui.updateAdaptiveRefreshRateHint
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var automationLifecycleGuard: AutomationLifecycleGuard

    @Inject
    lateinit var animatedArtworkRuntime: AnimatedArtworkRuntime

    private val playlistEditorViewModel: PlaylistEditorViewModel by viewModels()
    private val serverSessionViewModel: ServerSessionViewModel by viewModels()
    private val libraryBrowseViewModel: LibraryBrowseViewModel by viewModels()
    private val uiSettingsViewModel: UiSettingsViewModel by viewModels()
    private val lyricsViewModel: LyricsViewModel by viewModels()
    private val downloadsViewModel: DownloadsViewModel by viewModels()
    private val pendingPluginDeepLink = MutableStateFlow<PendingPluginDeepLink?>(null)
    private val deepLinkTokenSeq = AtomicLong(0L)

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestHighestRefreshRateMode()
        enableEdgeToEdge()
        val initialPredictiveBackEnabled = AppUiPreferencesRepository.readPersistedPredictiveBackEnabled(this)
        val rootPredictiveBackGuardCallback = object : OnBackPressedCallback(
            PredictiveBackPolicy.shouldEnableRootBackInterceptor(initialPredictiveBackEnabled),
        ) {
            override fun handleOnBackPressed() {
                if (isTaskRoot) {
                    moveTaskToBack(false)
                } else {
                    finishAfterTransition()
                }
            }
        }
        // Registered before setContent so it stays at the bottom of OnBackPressedDispatcher's LIFO
        // stack: in-app BackHandlers always win first, and at the root tab this suppresses
        // Android's predictive back-to-home animation whenever the user toggle is OFF.
        onBackPressedDispatcher.addCallback(this, rootPredictiveBackGuardCallback)
        val launchShortcutAction = intent?.action
        if (savedInstanceState == null) {
            capturePluginDeepLink(intent)
        }
        setContent {
            val predictiveBackEnabled by uiSettingsViewModel.predictiveBackEnabled.collectAsStateWithLifecycle()
            LaunchedEffect(predictiveBackEnabled) {
                rootPredictiveBackGuardCallback.isEnabled =
                    PredictiveBackPolicy.shouldEnableRootBackInterceptor(predictiveBackEnabled)
            }
            val windowSizeClass = calculateWindowSizeClass(this)
            val configuration = LocalConfiguration.current
            val isWideLayout = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded ||
                configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val activeDeepLink by pendingPluginDeepLink.collectAsStateWithLifecycle()
            val liveCoverPainterHolder = remember { NowPlayingLiveCoverPainterHolder() }

            CompositionLocalProvider(LocalNowPlayingLiveCoverPainterHolder provides liveCoverPainterHolder) {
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
                        pendingPluginDeepLink = activeDeepLink,
                        onConsumePluginDeepLink = { consumedToken ->
                            if (pendingPluginDeepLink.value?.token == consumedToken) {
                                pendingPluginDeepLink.value = null
                            }
                        },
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
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (
            ev?.actionMasked == MotionEvent.ACTION_DOWN &&
            ::automationLifecycleGuard.isInitialized &&
            !automationLifecycleGuard.isFastPathIdle() &&
            !com.amplayer.navidrome.automation.ui.AppAutomationTouchInjector.isDispatchingSyntheticTouch
        ) {
            automationLifecycleGuard.onUserTouchDown()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::automationLifecycleGuard.isInitialized) {
            automationLifecycleGuard.onWindowFocusChanged(hasFocus)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        capturePluginDeepLink(intent)
    }

    private fun capturePluginDeepLink(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val dataUri = incoming.data ?: return
        if (!PluginDeepLinkParser.isPluginInstallDeepLink(dataUri)) return
        pendingPluginDeepLink.value = PendingPluginDeepLink(
            rawUri = dataUri.toString(),
            token = deepLinkTokenSeq.incrementAndGet(),
        )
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
        if (::animatedArtworkRuntime.isInitialized) {
            animatedArtworkRuntime.videoPool.releaseDecoder(
                AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
            )
        }
        super.onStop()
    }
}
