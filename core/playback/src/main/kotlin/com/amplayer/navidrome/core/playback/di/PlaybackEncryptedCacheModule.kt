package com.amplayer.navidrome.core.playback.di

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.SimpleCache
import com.amplayer.navidrome.core.network.PluginOkHttpClient
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheController
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheInspector
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheLifecycleObserver
import com.amplayer.navidrome.core.playback.cache.NextTrackDrmPrewarmer
import com.amplayer.navidrome.core.playback.download.DynamicLruCacheEvictor
import com.amplayer.navidrome.core.playback.download.OfflineStorageDirs
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import java.util.Optional
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Qualifier
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class EncryptedSegmentCacheEvictor

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class EncryptedSegmentSimpleCache

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class EncryptedSegmentCacheDir

/**
 * Holds the active ExoPlayer playback thread [Looper] for guarded [NextTrackDrmPrewarmer]
 * session pre-acquisition without creating circular DI dependencies between `PlaybackEngine` and
 * `NextTrackStreamPreloader`.
 */
@Singleton
internal class PlaybackLooperRegistry {
    private val ref = AtomicReference<Looper?>(null)

    fun set(looper: Looper?) {
        ref.set(looper)
    }

    fun get(): Looper? = ref.get()
}

@UnstableApi
@Module
@InstallIn(SingletonComponent::class)
internal object PlaybackEncryptedCacheModule {

    @Provides
    @Singleton
    internal fun providePlaybackLooperRegistry(): PlaybackLooperRegistry = PlaybackLooperRegistry()

    @Provides
    @Singleton
    @EncryptedSegmentCacheDir
    internal fun provideEncryptedSegmentCacheDir(
        @ApplicationContext context: Context,
    ): File = File(
        context.applicationContext.cacheDir,
        EncryptedSegmentCacheController.ENCRYPTED_SEGMENT_CACHE_DIR_NAME,
    ).apply {
        if (!exists()) mkdirs()
    }

    @Provides
    @Singleton
    @EncryptedSegmentCacheEvictor
    internal fun provideEncryptedSegmentCacheEvictor(): DynamicLruCacheEvictor =
        DynamicLruCacheEvictor(
            PlaybackSettings.DEFAULT_ENCRYPTED_SEGMENT_CACHE_QUOTA_MB.toLong() *
                EncryptedSegmentCacheController.BYTES_PER_MB,
        )

    @Provides
    @Singleton
    @EncryptedSegmentSimpleCache
    internal fun provideEncryptedSegmentSimpleCache(
        @ApplicationContext context: Context,
        @EncryptedSegmentCacheDir cacheDir: File,
        @EncryptedSegmentCacheEvictor evictor: DynamicLruCacheEvictor,
    ): SimpleCache {
        val dbProvider = StandaloneDatabaseProvider(context)
        return SimpleCache(cacheDir, evictor, dbProvider)
    }

    @Provides
    @Singleton
    fun provideEncryptedSegmentCacheController(
        @EncryptedSegmentSimpleCache simpleCache: SimpleCache,
        @EncryptedSegmentCacheEvictor evictor: DynamicLruCacheEvictor,
        @EncryptedSegmentCacheDir cacheDir: File,
        storageDirs: OfflineStorageDirs,
        pluginManager: Optional<PluginManager>,
    ): EncryptedSegmentCacheController {
        val manager = pluginManager.orElse(null)
        return EncryptedSegmentCacheController(
            cache = simpleCache,
            evictor = evictor,
            cacheDir = cacheDir,
            accountScopeProvider = { serverId ->
                EncryptedSegmentCacheLifecycleObserver.resolveAccountScopeHash(manager, serverId)
            },
            forbiddenDirs = listOf(storageDirs.offlineDownloadsDir, storageDirs.streamCacheDir),
        )
    }

    @Provides
    @Singleton
    fun provideEncryptedSegmentCacheInspector(
        controller: EncryptedSegmentCacheController,
    ): EncryptedSegmentCacheInspector = controller

    @Provides
    @Singleton
    internal fun provideNextTrackDrmPrewarmer(
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
        drmLicenseResolver: Optional<PluginDrmLicenseResolver>,
        looperRegistry: PlaybackLooperRegistry,
        encryptedSegmentCacheController: EncryptedSegmentCacheController,
        diagnosticLogger: Optional<PluginDiagnosticLogger>,
    ): NextTrackDrmPrewarmer = NextTrackDrmPrewarmer(
        pluginOkHttpClient = pluginOkHttpClient,
        drmLicenseResolver = drmLicenseResolver.orElse(null),
        playbackLooperProvider = looperRegistry::get,
        cacheStats = encryptedSegmentCacheController,
        diagnosticLogger = diagnosticLogger.orElse(NoOpPluginDiagnosticLogger),
    )

    @Provides
    @Singleton
    internal fun provideEncryptedSegmentCacheLifecycleObserver(
        encryptedSegmentCacheController: EncryptedSegmentCacheController,
        drmPrewarmer: NextTrackDrmPrewarmer,
        pluginManager: Optional<PluginManager>,
    ): EncryptedSegmentCacheLifecycleObserver = EncryptedSegmentCacheLifecycleObserver(
        controller = encryptedSegmentCacheController,
        drmPrewarmer = drmPrewarmer,
        installedPluginsFlow = pluginManager.orElse(null)?.installedPlugins,
    )

    @Provides
    @IntoSet
    fun provideEncryptedSegmentCacheUninstallCleanupListener(
        encryptedSegmentCacheController: dagger.Lazy<EncryptedSegmentCacheController>,
        drmPrewarmer: dagger.Lazy<NextTrackDrmPrewarmer>,
    ): PluginUninstallCleanupListener = PluginUninstallCleanupListener { _, serverId ->
        drmPrewarmer.get().releaseForServer(serverId, "plugin_uninstalled")
        encryptedSegmentCacheController.get().clearServer(serverId)
    }
}
