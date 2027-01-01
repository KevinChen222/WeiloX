package com.amplayer.navidrome

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Process
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import com.amplayer.navidrome.automation.AppAutomationLifecycleObserver
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.cover.AmImageLoaderFactory
import com.amplayer.navidrome.core.designsystem.fluid.FluidArtworkProcessor
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginSessionIsolator
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.data.AppLocaleController
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.migration.LegacySubsonicMigrationCoordinator
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.artwork.AnimatedArtworkRuntime
import com.amplayer.navidrome.ui.plugin.PluginServerSyncBridge
import com.amplayer.navidrome.ui.settings.LauncherIconSwitcher
import com.amplayer.navidrome.widget.GlanceWidgetSync
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ui.feice.mochi.icons.MochiIonicons

@HiltAndroidApp
class AmPlayerApp : Application(), SingletonImageLoader.Factory {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AppEntryPoint {
        fun imageLoaderFactory(): AmImageLoaderFactory
        fun offlineSyncScheduler(): OfflineSyncScheduler
        fun glanceWidgetSync(): GlanceWidgetSync
        fun serverSessionCoordinator(): ServerSessionCoordinator
        fun pluginServerSyncBridge(): PluginServerSyncBridge
        fun optionalPluginManager(): Optional<PluginManager>
        fun optionalPluginSessionIsolator(): Optional<PluginSessionIsolator>
        fun adaptivePrefetchCache(): InMemoryAdaptivePrefetchCache
        fun automationLifecycleObserver(): AppAutomationLifecycleObserver
        fun adbAutomationSessionManager(): AdbAutomationSessionManager
        fun loopbackMcpServer(): LoopbackMcpServer
        fun streamingDiagnosticsZipPackager(): StreamingDiagnosticsZipPackager
        fun legacySubsonicMigrationCoordinator(): LegacySubsonicMigrationCoordinator
        fun animatedArtworkRuntime(): AnimatedArtworkRuntime
    }

    private val appIoScope by lazy(LazyThreadSafetyMode.NONE) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    private fun entryPoint(): AppEntryPoint =
        EntryPointAccessors.fromApplication(this, AppEntryPoint::class.java)

    override fun onCreate() {
        super.onCreate()
        // The QuickJS plugin sandbox runs with android:isolatedProcess="true", where
        // SharedPreferences, disk caches, and system services are forbidden. Keep Application
        // startup strictly no-op in isolated processes.
        if (Process.isIsolated()) return

        AppLocaleController.syncStoredLanguage(this)
        AppUiPreferencesRepository.syncRuntimePolicyFromSharedPrefs(this)
        DebugEventRecorder.install(this)
        LauncherIconSwitcher.reconcileAliasesIfNeeded(this)
        val deps = entryPoint()
        appIoScope.launch {
            runSuspendCatching { deps.legacySubsonicMigrationCoordinator().recoverPendingOfflineRelocations() }
        }
        registerActivityLifecycleCallbacks(deps.automationLifecycleObserver())
        deps.loopbackMcpServer().startObservingSession()
        deps.serverSessionCoordinator().registerIsolationListener { nextServerId ->
            deps.optionalPluginSessionIsolator().ifPresent { it.onActiveSourceSwitched(nextServerId) }
            val sessionManager = deps.adbAutomationSessionManager()
            val grants = sessionManager.sessionState.value.playlistGrants
            if (grants.isNotEmpty()) {
                val affectedServers = grants.keys.mapTo(LinkedHashSet()) { it.serverId }
                for (serverId in affectedServers) {
                    sessionManager.onServerAccountChanged(serverId = serverId, newAccountRef = null)
                }
            }
        }
        deps.pluginServerSyncBridge().start()
        deps.offlineSyncScheduler().startRecovery()
        deps.glanceWidgetSync().start()
        appIoScope.launch {
            runSuspendCatching { MochiIonicons.preload(this@AmPlayerApp) }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        entryPoint().imageLoaderFactory().create(context)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (Process.isIsolated()) return
        val plan = AppMemoryTrimPolicy.planForTrimLevel(level)
        if (!plan.shouldHandle) return
        applyMemoryTrimPlan(plan = plan, artworkTrimLevel = level)
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        if (Process.isIsolated()) return
        applyMemoryTrimPlan(
            plan = AppMemoryTrimPolicy.planForLowMemory(),
            artworkTrimLevel = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
        )
    }

    private fun applyMemoryTrimPlan(plan: AppMemoryTrimPlan, artworkTrimLevel: Int) {
        AppMemoryTrimPolicy.applyToCoilMemoryCache(
            memoryCache = SingletonImageLoader.get(this).memoryCache,
            action = plan.coilCacheAction,
        )
        if (plan.trimArtworkCaches) {
            CoverArtworkCache.trimMemory(artworkTrimLevel)
            FluidArtworkProcessor.trimMemory(artworkTrimLevel)
        }
        val deps = entryPoint()
        if (shouldTrimAnimatedArtworkWarmRamCache(plan)) {
            deps.animatedArtworkRuntime().trimMemory()
            deps.animatedArtworkRuntime().videoPool.releaseDecoder("trim_memory")
        }
        if (plan.clearAdaptivePrefetch) {
            deps.adaptivePrefetchCache().clear()
        }
        deps.streamingDiagnosticsZipPackager().trimCache(aggressive = plan.aggressiveDiagnosticsTrim)
        val keepActivePluginId = if (plan.keepActivePlugin) {
            deps.serverSessionCoordinator().currentServerId()?.pluginIdOrNull
        } else {
            null
        }
        deps.optionalPluginManager().ifPresent { it.trimMemory(keepActivePluginId = keepActivePluginId) }
    }
}

internal fun shouldTrimAnimatedArtworkWarmRamCache(plan: AppMemoryTrimPlan): Boolean =
    plan.coilCacheAction == CoilMemoryCacheTrimAction.CLEAR
