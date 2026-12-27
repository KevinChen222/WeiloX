package com.amplayer.navidrome.core.playback.di

import android.content.Context
import android.util.Log
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.sync.OfflineSyncDelivery
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.ScrobbleActiveDraftsRegistry
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleReporter
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.sync.WorkManagerOfflineSyncScheduler
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.Closeable
import java.util.Optional
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Mirrors live scrobble privacy settings into synchronous readers and [ScrobbleDiagnostics].
 */
internal class ScrobbleSettingsHolder(
    settingsRepository: PlaybackSettingsRepository,
    diagnostics: ScrobbleDiagnostics,
    externalScope: CoroutineScope? = null,
) : Closeable {
    @Volatile
    var currentSettings: PlaybackSettings = PlaybackSettings()
        private set

    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observerJob: Job = scope.launch {
        settingsRepository.settings.collectLatest { settings ->
            currentSettings = settings
            diagnostics.updateSettingsState(
                globalEnabled = settings.scrobbleHistorySyncEnabled,
                disabledServerIds = settings.disabledScrobbleServerIds,
            )
        }
    }

    fun isHistorySyncEnabled(serverId: ServerId): Boolean =
        currentSettings.isScrobbleSyncEnabledFor(serverId)

    override fun close() {
        observerJob.cancel()
        if (ownsScope) scope.cancel()
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object PlaybackScrobbleModule {

    @Provides
    @Singleton
    fun provideScrobbleDiagnostics(): ScrobbleDiagnostics =
        ScrobbleDiagnostics { message -> Log.i(ScrobbleDiagnostics.TAG, message) }

    @Provides
    @Singleton
    fun provideScrobbleActiveDraftsRegistry(): ScrobbleActiveDraftsRegistry =
        ScrobbleActiveDraftsRegistry()

    @Provides
    @Singleton
    fun provideScrobbleSettingsHolder(
        settingsRepository: PlaybackSettingsRepository,
        diagnostics: ScrobbleDiagnostics,
    ): ScrobbleSettingsHolder = ScrobbleSettingsHolder(settingsRepository, diagnostics)

    @Provides
    @Singleton
    fun provideOfflineSyncScheduler(
        @ApplicationContext context: Context,
        settingsRepository: PlaybackSettingsRepository,
        optionalPluginManager: Optional<PluginManager>,
    ): OfflineSyncScheduler {
        val scheduler = WorkManagerOfflineSyncScheduler(context, settingsRepository)
        val manager = optionalPluginManager.orElse(null)
        if (manager != null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                manager.authRevision.drop(1).distinctUntilChanged().collect {
                    scheduler.scheduleSync()
                }
            }
        }
        return scheduler
    }

    @Provides
    @Singleton
    fun provideOfflineSyncDelivery(
        repository: SyncMutationRepository,
        sourceRegistry: Optional<SourceRegistry>,
        starSyncManager: StarSyncManager,
        diagnostics: ScrobbleDiagnostics,
        settingsHolder: ScrobbleSettingsHolder,
        optionalPluginManager: Optional<PluginManager>,
        activeDraftsRegistry: ScrobbleActiveDraftsRegistry,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
    ): OfflineSyncDelivery {
        val manager = optionalPluginManager.orElse(null)
        return OfflineSyncDelivery(
            repository = repository,
            sourceRegistry = sourceRegistry.orElse(null),
            starSyncManager = starSyncManager,
            diagnostics = diagnostics,
            isHistorySyncEnabled = settingsHolder::isHistorySyncEnabled,
            isAuthenticated = { serverId -> isServerAuthenticated(manager, serverId) },
            authRevisionProvider = { manager?.authRevision?.value ?: 0L },
            activeDraftSessionKeysProvider = activeDraftsRegistry::snapshot,
            diagnosticLogger = optionalDiagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        )
    }

    @Provides
    @Singleton
    fun provideScrobbleSubmissionSink(
        syncMutationRepository: SyncMutationRepository,
        syncScheduler: OfflineSyncScheduler,
        diagnostics: ScrobbleDiagnostics,
        delivery: OfflineSyncDelivery,
        settingsRepository: PlaybackSettingsRepository,
        settingsHolder: ScrobbleSettingsHolder,
        networkStreamPolicy: NetworkStreamPolicy,
        sourceRegistry: Optional<SourceRegistry>,
        optionalPluginManager: Optional<PluginManager>,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
    ): ScrobbleSubmissionSink {
        val registry = sourceRegistry.orElse(null)
        val manager = optionalPluginManager.orElse(null)
        return ScrobbleReporter(
            repository = syncMutationRepository,
            scheduler = syncScheduler,
            diagnostics = diagnostics,
            supportsScrobble = { serverId -> registry?.capabilitiesFor(serverId)?.supportsScrobble == true },
            isHistorySyncEnabled = settingsHolder::isHistorySyncEnabled,
            scrobblePolicyFor = { serverId -> registry?.scrobblePolicyFor(serverId) ?: PluginScrobblePolicy.DEFAULT },
            isAuthenticated = { serverId -> isServerAuthenticated(manager, serverId) },
            diagnosticLogger = optionalDiagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        ) { serverId ->
            delivery.sendOnlinePage(serverId) {
                !settingsRepository.settings.first().offlineMode && networkStreamPolicy.hasNetwork.first()
            }
        }
    }

    @Provides
    @Singleton
    fun provideScrobbleTracker(
        sourceRegistry: Optional<SourceRegistry>,
        submissionSink: ScrobbleSubmissionSink,
        diagnostics: ScrobbleDiagnostics,
        settingsRepository: PlaybackSettingsRepository,
        settingsHolder: ScrobbleSettingsHolder,
        networkStreamPolicy: NetworkStreamPolicy,
        optionalPluginManager: Optional<PluginManager>,
        activeDraftsRegistry: ScrobbleActiveDraftsRegistry,
        optionalDiagnosticLogger: Optional<PluginDiagnosticLogger>,
    ): ScrobbleTracker {
        val manager = optionalPluginManager.orElse(null)
        return ScrobbleTracker(
            sourceRegistry = sourceRegistry.orElse(null),
            submissionSink = submissionSink,
            reportNowPlayingForServer = { serverId, err -> diagnostics.nowPlaying(err, serverId) },
            canSendNowPlaying = combine(settingsRepository.settings, networkStreamPolicy.hasNetwork) { settings, hasNetwork ->
                hasNetwork && !settings.offlineMode && settings.scrobbleHistorySyncEnabled
            },
            isHistorySyncEnabled = settingsHolder::isHistorySyncEnabled,
            isAuthenticated = { serverId -> isServerAuthenticated(manager, serverId) },
            isOfflinePlaybackProvider = { settingsHolder.currentSettings.offlineMode },
            activeDraftsRegistry = activeDraftsRegistry,
            diagnosticLogger = optionalDiagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        )
    }

    private fun isServerAuthenticated(manager: PluginManager?, serverId: ServerId): Boolean {
        val plugin = manager?.installedPlugins?.value?.firstOrNull { it.serverId == serverId } ?: return true
        return !plugin.capabilities.supportsUserAuth || plugin.authState.loggedIn
    }
}
