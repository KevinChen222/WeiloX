package com.amplayer.navidrome.core.playback.di

import android.content.Context
import android.media.AudioManager
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.SimpleCache
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.dao.PlaybackPersistenceDao
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.DataStorePlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.DefaultPlaybackController
import com.amplayer.navidrome.core.playback.PlaybackAudioOutputController
import com.amplayer.navidrome.core.playback.PlaybackCacheController
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackDownloadController
import com.amplayer.navidrome.core.playback.PlaybackEngine
import com.amplayer.navidrome.core.playback.PlaybackLyricsBridgeController
import com.amplayer.navidrome.core.playback.PlaybackRemoteQueueSyncController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackTransportController
import com.amplayer.navidrome.core.playback.auto.AndroidAutoMediaTree
import com.amplayer.navidrome.core.playback.autoplay.AutoplayRadioController
import com.amplayer.navidrome.core.playback.cache.AdaptiveNextTrackPrewarmer
import com.amplayer.navidrome.core.playback.cache.AudioCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.cache.SubsonicResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.crossfade.AndroidMediaCodecAutomixDecoder
import com.amplayer.navidrome.core.playback.crossfade.AutomixAnalysisCoordinator
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineDownloadManager
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.playback.download.StreamCacheController
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.dsp.AndroidAudioEffectSessionBroadcaster
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.lyrics.BuiltInStatusBarLyricsSinks
import com.amplayer.navidrome.core.playback.lyrics.ExternalLyricsSource
import com.amplayer.navidrome.core.playback.lyrics.StatusBarLyricsBridge
import com.amplayer.navidrome.core.playback.media.MediaMetadataMapper
import com.amplayer.navidrome.core.playback.network.AndroidNetworkStreamPolicy
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.playback.network.NetworkStreamPolicy
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import com.amplayer.navidrome.core.playback.sync.OfflineSyncDelivery
import com.amplayer.navidrome.core.playback.sync.OfflineSyncScheduler
import com.amplayer.navidrome.core.playback.sync.PodcastResumeTracker
import com.amplayer.navidrome.core.playback.sync.RecommendationListenResult
import com.amplayer.navidrome.core.playback.sync.RecommendationListenStore
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleReporter
import com.amplayer.navidrome.core.playback.sync.ScrobbleSubmissionSink
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.playback.sync.WorkManagerOfflineSyncScheduler
import com.amplayer.navidrome.core.playback.timer.SleepTimerController
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginSandboxKeepAlive
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.PluginOkHttpClient
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.core.subsonic.StreamingOkHttpClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.Closeable
import java.util.Optional
import java.util.concurrent.RejectedExecutionException
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class PlaybackSettingsDataStore

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PlaybackOptionalBindingsModule {
    @BindsOptionalOf
    abstract fun bindOptionalStreamUrlResolver(): StreamUrlResolver

    @BindsOptionalOf
    abstract fun bindOptionalSourceRegistry(): SourceRegistry

    @BindsOptionalOf
    abstract fun bindOptionalPluginSnapshotStorageController(): PluginSnapshotStorageController

    @BindsOptionalOf
    abstract fun bindOptionalPluginDrmLicenseResolver(): PluginDrmLicenseResolver

    @BindsOptionalOf
    abstract fun bindOptionalPluginManager(): PluginManager

    @BindsOptionalOf
    abstract fun bindOptionalPluginSandboxKeepAlive(): PluginSandboxKeepAlive

    @BindsOptionalOf
    abstract fun bindOptionalPluginDiagnosticLogger(): PluginDiagnosticLogger
}

internal class OfflineModeFlagHolder(
    settingsRepository: PlaybackSettingsRepository,
    externalScope: CoroutineScope? = null,
) : Closeable {
    @Volatile
    var isOfflineMode: Boolean = false
        private set

    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observerJob: Job = scope.launch {
        settingsRepository.settings.collectLatest { settings ->
            isOfflineMode = settings.offlineMode
        }
    }

    override fun close() {
        observerJob.cancel()
        if (ownsScope) {
            scope.cancel()
        }
    }
}

@UnstableApi
@Module
@InstallIn(SingletonComponent::class)
internal object PlaybackModule {

    private const val SETTINGS_PREFERENCES_FILE = "amplayer_playback_settings"

    @Provides
    @Singleton
    @PlaybackSettingsDataStore
    internal fun providePlaybackSettingsDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        produceFile = { context.preferencesDataStoreFile(SETTINGS_PREFERENCES_FILE) },
    )

    @Provides
    @Singleton
    fun providePlaybackSettingsRepository(
        @PlaybackSettingsDataStore dataStore: DataStore<Preferences>,
    ): PlaybackSettingsRepository = DataStorePlaybackSettingsRepository(dataStore)

    @Provides
    @Singleton
    fun provideNetworkStreamPolicy(
        @ApplicationContext context: Context,
    ): NetworkStreamPolicy = AndroidNetworkStreamPolicy(context)

    @Provides
    @Singleton
    fun provideAudioCacheKeyFactory(): AudioCacheKeyFactory = AudioCacheKeyFactory()

    @Provides
    @Singleton
    fun provideOfflineStorageDirs(
        @ApplicationContext context: Context,
    ): OfflineStorageDirs = OfflineStorageDirs.fromContext(context).apply {
        ensureDirectoriesExist()
    }

    @Provides
    @Singleton
    fun provideDynamicLruCacheEvictor(): DynamicLruCacheEvictor =
        DynamicLruCacheEvictor(
            PlaybackSettings.DEFAULT_CACHE_SIZE_LIMIT_MB.toLong() * StreamCacheController.BYTES_PER_MB,
        )

    @Provides
    @Singleton
    fun provideSimpleCache(
        @ApplicationContext context: Context,
        storageDirs: OfflineStorageDirs,
        evictor: DynamicLruCacheEvictor,
    ): SimpleCache {
        val dbProvider = StandaloneDatabaseProvider(context)
        return SimpleCache(storageDirs.streamCacheDir, evictor, dbProvider)
    }

    @Provides
    @Singleton
    fun provideStreamCacheController(
        simpleCache: SimpleCache,
        evictor: DynamicLruCacheEvictor,
        storageDirs: OfflineStorageDirs,
    ): StreamCacheController = StreamCacheController(
        cache = simpleCache,
        evictor = evictor,
        storageDirs = storageDirs,
    )

    @Provides
    @Singleton
    fun provideSubsonicResolvingDataSourceFactory(
        @StreamingOkHttpClient streamingOkHttpClient: OkHttpClient,
        coverArtUrlProvider: CoverArtUrlProvider,
        serverRepository: ServerRepository,
    ): SubsonicResolvingDataSourceFactory = SubsonicResolvingDataSourceFactory(
        okHttpClient = streamingOkHttpClient,
        coverArtUrlProvider = coverArtUrlProvider,
        serverRepository = serverRepository,
    )

    @Provides
    @Singleton
    fun provideInMemoryAdaptivePrefetchCache(): InMemoryAdaptivePrefetchCache =
        InMemoryAdaptivePrefetchCache()

    @Provides
    @Singleton
    internal fun provideAdaptiveNextTrackPrewarmer(
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache,
    ): AdaptiveNextTrackPrewarmer = AdaptiveNextTrackPrewarmer(
        pluginOkHttpClient = pluginOkHttpClient,
        prefetchCache = adaptivePrefetchCache,
    )

    @Provides
    @Singleton
    fun provideStreamResolvingDataSourceFactory(
        subsonicResolvingDataSourceFactory: SubsonicResolvingDataSourceFactory,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        streamUrlResolver: Optional<StreamUrlResolver>,
        sourceRegistry: Optional<SourceRegistry>,
        downloadStore: OfflineDownloadStore,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache,
        diagnosticLogger: Optional<PluginDiagnosticLogger>,
    ): StreamResolvingDataSourceFactory {
        val registry = sourceRegistry.orElse(null)
        return StreamResolvingDataSourceFactory(
            subsonicFactory = subsonicResolvingDataSourceFactory,
            pluginOkHttpClient = pluginOkHttpClient,
            streamUrlResolver = streamUrlResolver.orElse(null),
            sourceCapabilitiesLookup = { serverId -> registry?.capabilitiesFor(serverId) },
            songLookup = downloadStore::getSong,
            adaptivePrefetchCache = adaptivePrefetchCache,
            diagnosticLogger = diagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        )
    }

    @Provides
    @Singleton
    fun provideOfflineDownloadManager(
        @ApplicationContext context: Context,
        downloadStore: OfflineDownloadStore,
        coverArtUrlProvider: CoverArtUrlProvider,
        @StreamingOkHttpClient streamingOkHttpClient: OkHttpClient,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        streamCacheController: StreamCacheController,
        storageDirs: OfflineStorageDirs,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
        streamUrlResolver: Optional<StreamUrlResolver>,
        sourceRegistry: Optional<SourceRegistry>,
    ): OfflineDownloadManager {
        val registry = sourceRegistry.orElse(null)
        return OfflineDownloadManager(
            downloadStore = downloadStore,
            coverArtUrlProvider = coverArtUrlProvider,
            streamingOkHttpClient = streamingOkHttpClient,
            streamCacheController = streamCacheController,
            storageDirs = storageDirs,
            settingsRepository = settingsRepository,
            networkStreamPolicy = networkStreamPolicy,
            streamUrlResolver = streamUrlResolver.orElse(null),
            sourceCapabilitiesLookup = { serverId -> registry?.capabilitiesFor(serverId) },
            pluginOkHttpClient = pluginOkHttpClient,
            context = context,
        )
    }

    @Provides
    @IntoSet
    fun provideOfflineDownloadPluginUninstallCleanupListener(
        offlineDownloadManager: dagger.Lazy<OfflineDownloadManager>,
        streamResolvingFactory: dagger.Lazy<StreamResolvingDataSourceFactory>,
        adaptivePrefetchCache: dagger.Lazy<InMemoryAdaptivePrefetchCache>,
    ): PluginUninstallCleanupListener = PluginUninstallCleanupListener { pluginId, serverId ->
        streamResolvingFactory.get().invalidateCachedStreams(serverId)
        adaptivePrefetchCache.get().invalidateServer(serverId)
        offlineDownloadManager.get().onPluginUninstalled(pluginId, serverId)
    }

    @Provides
    @Singleton
    fun providePodcastResumeTracker(
        snapshotStorageController: Optional<PluginSnapshotStorageController>,
    ): PodcastResumeTracker = PodcastResumeTracker(
        snapshotStorageController = snapshotStorageController.orElse(null),
    )

    @Provides
    @Singleton
    internal fun provideOfflineModeFlagHolder(
        settingsRepository: PlaybackSettingsRepository,
    ): OfflineModeFlagHolder = OfflineModeFlagHolder(settingsRepository)

    @Provides
    @Singleton
    fun provideUnifiedAudioDataSourceFactory(
        @ApplicationContext context: Context,
        simpleCache: SimpleCache,
        upstreamFactory: StreamResolvingDataSourceFactory,
        cacheKeyFactory: AudioCacheKeyFactory,
        offlineDownloadManager: OfflineDownloadManager,
        streamCacheController: StreamCacheController,
        offlineModeFlagHolder: OfflineModeFlagHolder,
    ): UnifiedAudioDataSourceFactory = UnifiedAudioDataSourceFactory(
        simpleCache = simpleCache,
        remoteUpstreamFactory = upstreamFactory,
        cacheKeyFactory = cacheKeyFactory,
        offlineFileLookup = { serverId, songId ->
            offlineDownloadManager.resolveCompletedOfflineFile(serverId, songId)
        },
        isOfflineMode = { offlineModeFlagHolder.isOfflineMode },
        isStreamCacheEnabled = { streamCacheController.isStreamCacheEnabled },
        contentDataSourceFactory = DataSource.Factory { ContentDataSource(context) },
        offlineFileIsOriginal = offlineDownloadManager::completedFileIsSourceOriginal,
        shouldBypassStreamCache = upstreamFactory::shouldBypassStreamCache,
        pluginStreamCacheCheck = upstreamFactory::resolveAllowsDiskCacheBlocking,
        pluginStreamTelemetryLookup = upstreamFactory::peekResolvedStreamTelemetry,
        offlineUnavailableMessageProvider = {
            context.getString(com.amplayer.navidrome.core.playback.R.string.playback_offline_mode_unavailable)
        },
    )

    @Provides
    @Singleton
    internal fun provideNextTrackStreamPreloader(
        simpleCache: SimpleCache,
        upstreamFactory: StreamResolvingDataSourceFactory,
        @StreamingOkHttpClient streamingOkHttpClient: OkHttpClient,
        cacheKeyFactory: AudioCacheKeyFactory,
        offlineDownloadManager: OfflineDownloadManager,
        streamCacheController: StreamCacheController,
        sourceRegistry: Optional<SourceRegistry>,
        adaptiveNextTrackPrewarmer: AdaptiveNextTrackPrewarmer,
    ): NextTrackStreamPreloader {
        val registry = sourceRegistry.orElse(null)
        return NextTrackStreamPreloader(
            cache = simpleCache,
            backgroundUpstreamFactory = upstreamFactory.createBackgroundPreloadFactory(streamingOkHttpClient),
            cacheKeyFactory = cacheKeyFactory,
            offlineFileLookup = { serverId, songId ->
                offlineDownloadManager.resolveCompletedOfflineFile(serverId, songId)
            },
            isStreamCacheEnabled = { streamCacheController.isStreamCacheEnabled },
            sourceCapabilitiesLookup = { serverId -> registry?.capabilitiesFor(serverId) },
            onPluginSongPrepared = upstreamFactory::registerSong,
            pluginStreamResolver = upstreamFactory::resolvePluginStream,
            onAdaptiveStreamPrewarmed = upstreamFactory::retainPrewarmedAdaptiveStream,
            adaptivePrewarmer = adaptiveNextTrackPrewarmer,
        )
    }

    @Provides
    @Singleton
    fun provideSubsonicMediaSourceFactory(
        unifiedDataSourceFactory: UnifiedAudioDataSourceFactory,
        streamResolvingFactory: StreamResolvingDataSourceFactory,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        drmLicenseResolver: Optional<PluginDrmLicenseResolver>,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache,
        diagnosticLogger: Optional<PluginDiagnosticLogger>,
        outboundUrlGuard: Optional<PluginOutboundUrlGuard>,
    ): SubsonicMediaSourceFactory = SubsonicMediaSourceFactory(
        unifiedDataSourceFactory = unifiedDataSourceFactory,
        loadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
        streamResolvingFactory = streamResolvingFactory,
        pluginOkHttpClient = pluginOkHttpClient,
        drmLicenseResolver = drmLicenseResolver.orElse(null),
        adaptivePrefetchCache = adaptivePrefetchCache,
        diagnosticLogger = diagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        outboundUrlGuard = outboundUrlGuard.orElse(PluginOutboundUrlGuard.DEFAULT),
    )

    @Provides
    @Singleton
    fun provideSleepTimerController(): SleepTimerController = SleepTimerController()

    @Provides
    @Singleton
    fun provideAudioEffectsManager(
        @ApplicationContext context: Context,
    ): AudioEffectsManager = AudioEffectsManager(
        sessionBroadcaster = AndroidAudioEffectSessionBroadcaster(context.applicationContext),
    )

    @Provides
    @Singleton
    fun provideStatusBarLyricsBridge(
        @ApplicationContext context: Context,
    ): StatusBarLyricsBridge = StatusBarLyricsBridge(
        initialSinks = BuiltInStatusBarLyricsSinks.createDefaults(context),
    )

    @Provides
    @Singleton
    fun provideOfflineSyncScheduler(
        @ApplicationContext context: Context,
        settingsRepository: PlaybackSettingsRepository,
    ): OfflineSyncScheduler = WorkManagerOfflineSyncScheduler(context, settingsRepository)

    @Provides
    @Singleton
    fun provideScrobbleDiagnostics(): ScrobbleDiagnostics =
        ScrobbleDiagnostics { message -> Log.i(ScrobbleDiagnostics.TAG, message) }

    @Provides
    @Singleton
    fun provideScrobbleSubmissionSink(
        syncMutationRepository: SyncMutationRepository,
        syncScheduler: OfflineSyncScheduler,
        diagnostics: ScrobbleDiagnostics,
        delivery: OfflineSyncDelivery,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
    ): ScrobbleSubmissionSink = ScrobbleReporter(syncMutationRepository, syncScheduler, diagnostics) { serverId ->
        delivery.sendOnlinePage(serverId) {
            !settingsRepository.settings.first().offlineMode && networkStreamPolicy.hasNetwork.first()
        }
    }

    @Provides
    @Singleton
    fun provideScrobbleTracker(
        subsonicApiClient: SubsonicApiClient,
        submissionSink: ScrobbleSubmissionSink,
        diagnostics: ScrobbleDiagnostics,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
    ): ScrobbleTracker = ScrobbleTracker(
        subsonicApiClient = subsonicApiClient,
        submissionSink = submissionSink,
        reportNowPlaying = diagnostics::nowPlaying,
        canSendNowPlaying = combine(settingsRepository.settings, networkStreamPolicy.hasNetwork) { settings, hasNetwork ->
            hasNetwork && !settings.offlineMode
        },
    )

    @Provides
    @Singleton
    fun provideStarSyncManager(
        persistenceRepository: PlaybackPersistenceRepository,
        syncMutationRepository: SyncMutationRepository,
        libraryRepository: LibraryRepository,
        subsonicApiClient: SubsonicApiClient,
        syncScheduler: OfflineSyncScheduler,
        offlineModeFlagHolder: OfflineModeFlagHolder,
    ): StarSyncManager = StarSyncManager(
        persistenceRepository = persistenceRepository,
        syncMutationRepository = syncMutationRepository,
        libraryRepository = libraryRepository,
        subsonicApiClient = subsonicApiClient,
        syncScheduler = syncScheduler,
        isOfflineMode = { offlineModeFlagHolder.isOfflineMode },
    )

    @Provides
    @Singleton
    fun provideAutoplayRadioController(
        subsonicApiClient: SubsonicApiClient,
    ): AutoplayRadioController = AutoplayRadioController(subsonicApiClient)

    @Provides
    @Singleton
    fun provideAndroidAutoMediaTree(
        @ApplicationContext context: Context,
        serverRepository: ServerRepository,
        persistenceRepository: PlaybackPersistenceRepository,
        libraryRepository: LibraryRepository,
        subsonicApiClient: SubsonicApiClient,
        coverArtUrlProvider: CoverArtUrlProvider,
    ): AndroidAutoMediaTree = AndroidAutoMediaTree(
        serverRepository = serverRepository,
        persistenceRepository = persistenceRepository,
        libraryRepository = libraryRepository,
        subsonicApiClient = subsonicApiClient,
        coverArtUrlProvider = coverArtUrlProvider,
        context = context,
    )

    @Provides
    @Singleton
    internal fun provideMediaMetadataMapper(
        @ApplicationContext context: Context,
        @SharedOkHttpClient okHttpClient: OkHttpClient,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        coverArtUrlProvider: CoverArtUrlProvider,
        coverArtworkCache: CoverArtworkCache,
        streamResolvingFactory: StreamResolvingDataSourceFactory,
    ): MediaMetadataMapper = MediaMetadataMapper(
        okHttpClient = okHttpClient,
        coverArtUrlProvider = coverArtUrlProvider,
        coverArtworkCache = coverArtworkCache,
        context = context,
        pluginOkHttpClient = pluginOkHttpClient,
        onPluginSongPrepared = streamResolvingFactory::registerSong,
    )

    @Provides
    @Singleton
    internal fun provideAutomixAnalysisCoordinator(
        @ApplicationContext context: Context,
        simpleCache: SimpleCache,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache,
        offlineDownloadManager: OfflineDownloadManager,
        streamResolvingFactory: StreamResolvingDataSourceFactory,
    ): AutomixAnalysisCoordinator = AutomixAnalysisCoordinator(
        decoder = AndroidMediaCodecAutomixDecoder(context),
        offlineFileLookup = { serverId, songId ->
            offlineDownloadManager.resolveCompletedOfflineFile(serverId, songId)
        },
        simpleCache = simpleCache,
        adaptivePrefetchCache = adaptivePrefetchCache,
        peekPluginStream = streamResolvingFactory::peekFreshPluginStream,
        peekPluginTelemetry = streamResolvingFactory::peekResolvedStreamTelemetry,
        ownsScope = true,
    )

    @Provides
    @Singleton
    internal fun providePlaybackEngine(
        @ApplicationContext context: Context,
        settingsRepository: PlaybackSettingsRepository,
        networkStreamPolicy: NetworkStreamPolicy,
        autoplayRadioController: AutoplayRadioController,
        mediaMetadataMapper: MediaMetadataMapper,
        persistenceRepository: PlaybackPersistenceRepository,
        serverRepository: ServerRepository,
        sleepTimerController: SleepTimerController,
        audioEffectsManager: AudioEffectsManager,
        statusBarLyricsBridge: StatusBarLyricsBridge,
        scrobbleTracker: ScrobbleTracker,
        starSyncManager: StarSyncManager,
        offlineDownloadManager: OfflineDownloadManager,
        streamCacheController: StreamCacheController,
        syncScheduler: OfflineSyncScheduler,
        externalLyricsSource: ExternalLyricsSource,
        recommendationStore: DailyRecommendationStore,
        nextTrackPreloader: NextTrackStreamPreloader,
        streamResolvingFactory: StreamResolvingDataSourceFactory,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        podcastResumeTracker: PodcastResumeTracker,
        pluginManager: Optional<PluginManager>,
        pluginSandboxKeepAlive: Optional<PluginSandboxKeepAlive>,
        diagnosticLogger: Optional<PluginDiagnosticLogger>,
        subsonicApiClient: SubsonicApiClient,
        sourceRegistry: Optional<SourceRegistry>,
        playbackPersistenceDao: PlaybackPersistenceDao,
        automixAnalysisCoordinator: AutomixAnalysisCoordinator,
    ): PlaybackEngine = PlaybackEngine(
        settingsRepository = settingsRepository,
        networkStreamPolicy = networkStreamPolicy,
        autoplayRadioController = autoplayRadioController,
        mediaMetadataMapper = mediaMetadataMapper,
        persistenceRepository = persistenceRepository,
        serverRepository = serverRepository,
        sleepTimerController = sleepTimerController,
        audioEffectsManager = audioEffectsManager,
        statusBarLyricsBridge = statusBarLyricsBridge,
        scrobbleTracker = scrobbleTracker,
        starSyncManager = starSyncManager,
        offlineDownloadManager = offlineDownloadManager,
        streamCacheController = streamCacheController,
        syncScheduler = syncScheduler,
        externalLyricsSource = externalLyricsSource,
        recommendationStore = object : RecommendationListenStore {
            override suspend fun tokenFor(serverId: ServerId): String? =
                recommendationStore.tokenFor(serverId)

            override suspend fun record(token: String, result: RecommendationListenResult) {
                recommendationStore.recordListen(
                    serverId = result.serverId,
                    token = token,
                    eventId = result.eventId,
                    songId = result.songId,
                    occurredAtMs = result.occurredAtMs,
                    heardMs = result.heardMs,
                    outcome = result.outcome,
                )
            }
        },
        audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager,
        nextTrackPreloader = nextTrackPreloader,
        podcastResumeTracker = podcastResumeTracker,
        onSourceSwitched = { previous ->
            if (previous != null && previous.isPluginId) {
                streamResolvingFactory.invalidateCachedStreams(previous)
            }
        },
        onPluginQualityCeilingChanged = { serverId, songId ->
            if (serverId != null && !songId.isNullOrBlank()) {
                streamResolvingFactory.invalidateCachedStream(serverId, songId)
            }
            streamResolvingFactory.invalidateCachedStreams(serverId)
        },
        pluginAuthRevision = pluginManager.orElse(null)?.authRevision,
        onPluginAuthRevisionChanged = {
            streamResolvingFactory.invalidateCachedStreams(null)
        },
        resolveString = { resId, args ->
            if (args.isEmpty()) {
                context.getString(resId)
            } else {
                context.getString(resId, *args)
            }
        },
        onPluginRetryCurrentTrack = { serverId, songId ->
            streamResolvingFactory.requestForceRefreshNext(serverId, songId)
        },
        onPluginCompatibleFallback = streamResolvingFactory::requestCompatibleFallbackNext,
        onNetworkSwitched = {
            evictConnectionPoolOffMainThread(pluginOkHttpClient)
        },
        pluginSandboxKeepAlive = pluginSandboxKeepAlive.orElse(null),
        pluginDiagnosticLogger = diagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
        subsonicApiClient = subsonicApiClient,
        sourceRegistry = sourceRegistry.orElse(null),
        localQueueUpdatedAtProvider = { serverId ->
            playbackPersistenceDao.getQueueState(serverId.value)?.updatedAtEpochMs ?: 0L
        },
        automixAnalyzer = automixAnalysisCoordinator,
    )

    @Provides
    @Singleton
    fun providePlaybackController(
        @ApplicationContext context: Context,
        playbackEngine: PlaybackEngine,
    ): PlaybackController = DefaultPlaybackController(
        context = context,
        playbackEngine = playbackEngine,
    )

    @Provides
    fun providePlaybackTransportController(
        controller: PlaybackController,
    ): PlaybackTransportController = controller

    @Provides
    fun providePlaybackDownloadController(
        controller: PlaybackController,
    ): PlaybackDownloadController = controller

    @Provides
    fun providePlaybackCacheController(
        controller: PlaybackController,
    ): PlaybackCacheController = controller

    @Provides
    fun providePlaybackAudioOutputController(
        controller: PlaybackController,
    ): PlaybackAudioOutputController = controller

    @Provides
    fun providePlaybackLyricsBridgeController(
        controller: PlaybackController,
    ): PlaybackLyricsBridgeController = controller

    @Provides
    fun providePlaybackRemoteQueueSyncController(
        controller: PlaybackController,
    ): PlaybackRemoteQueueSyncController = controller
}

internal fun evictConnectionPoolOffMainThread(client: OkHttpClient) {
    // Non-blocking off-main-thread eviction prevents NetworkOnMainThreadException when
    // RealConnectionPool.evictAll() closes idle TLS/HTTP2 sockets after a network switch.
    try {
        client.dispatcher.executorService.execute {
            client.connectionPool.evictAll()
        }
    } catch (_: RejectedExecutionException) {
        // Dispatcher executor has already shut down.
    }
}
