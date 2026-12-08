package com.amplayer.navidrome

import android.app.Application
import android.content.ComponentCallbacks2
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import com.amplayer.navidrome.widget.GlanceWidgetSync
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ui.feice.mochi.icons.MochiIonicons
import javax.inject.Inject

@HiltAndroidApp
class AmPlayerApp : Application(), SingletonImageLoader.Factory {

    private val appIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Inject
    lateinit var imageLoaderFactory: AmImageLoaderFactory

    @Inject
    lateinit var offlineSyncScheduler: OfflineSyncScheduler

    @Inject
    lateinit var glanceWidgetSync: GlanceWidgetSync

    override fun onCreate() {
        super.onCreate()
        AppUiPreferencesRepository.syncRuntimePolicyFromSharedPrefs(this)
        DebugEventRecorder.install(this)
        LauncherIconSwitcher.reconcileAliasesIfNeeded(this)
        offlineSyncScheduler.startRecovery()
        glanceWidgetSync.start()
        appIoScope.launch {
            runCatching { MochiIonicons.preload(this@AmPlayerApp) }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        imageLoaderFactory.create(context)

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            SingletonImageLoader.get(this).memoryCache?.clear()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        SingletonImageLoader.get(this).memoryCache?.clear()
    }
}
