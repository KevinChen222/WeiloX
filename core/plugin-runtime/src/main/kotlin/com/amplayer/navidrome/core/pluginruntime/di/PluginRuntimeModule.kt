package com.amplayer.navidrome.core.pluginruntime.di

import android.content.Context
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.IsolatedSandboxPluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AndroidKeystorePluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginSessionIsolator
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamUrlResolver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object PluginRuntimeModule {

    private const val PLUGIN_STORAGE_DIR = "weilox_plugins"

    @Provides
    @Singleton
    fun providePluginSecretCipher(): PluginSecretCipher = AndroidKeystorePluginSecretCipher()

    @Provides
    @Singleton
    fun providePluginEncryptedFileStore(
        @ApplicationContext context: Context,
        cipher: PluginSecretCipher,
    ): PluginEncryptedFileStore = PluginEncryptedFileStore(
        rootDir = File(context.noBackupFilesDir, PLUGIN_STORAGE_DIR),
        cipher = cipher,
    )

    @Provides
    @Singleton
    fun providePluginCookieJarRegistry(
        fileStore: PluginEncryptedFileStore,
    ): PluginCookieJarRegistry = PluginCookieJarRegistry(fileStore)

    @Provides
    @Singleton
    fun providePluginUserVariablesStore(
        fileStore: PluginEncryptedFileStore,
    ): PluginUserVariablesStore = PluginUserVariablesStore(fileStore)

    @Provides
    @Singleton
    fun providePluginHttpProxy(
        cookieJarRegistry: PluginCookieJarRegistry,
    ): PluginHttpProxy = OkHttpPluginHttpProxy(cookieJarRegistry)

    @Provides
    @Singleton
    fun providePluginJsEngine(
        @ApplicationContext context: Context,
        httpProxy: PluginHttpProxy,
    ): PluginJsEngine = IsolatedSandboxPluginJsEngine(
        context = context,
        httpProxy = httpProxy,
    )

    @Provides
    @Singleton
    fun provideMusicFreePluginAdapter(
        jsEngine: PluginJsEngine,
    ): MusicFreePluginAdapter = MusicFreePluginAdapter(jsEngine)

    @Provides
    @Singleton
    fun provideLxEnhancerAdapter(
        jsEngine: PluginJsEngine,
    ): LxEnhancerAdapter = LxEnhancerAdapter(jsEngine)

    @Provides
    @Singleton
    fun providePluginAuthCoordinator(
        adapter: MusicFreePluginAdapter,
        fileStore: PluginEncryptedFileStore,
        cookieJarRegistry: PluginCookieJarRegistry,
        userVariablesStore: PluginUserVariablesStore,
    ): PluginAuthCoordinator = PluginAuthCoordinator(
        adapter = adapter,
        fileStore = fileStore,
        cookieJarRegistry = cookieJarRegistry,
        userVariablesStore = userVariablesStore,
    )

    @Provides
    @Singleton
    fun providePluginSnapshotCacheStore(
        @ApplicationContext context: Context,
    ): PluginSnapshotCacheStore = PluginSnapshotCacheStore(
        rootDir = File(context.cacheDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
    )

    @Provides
    @Singleton
    fun provideDefaultPluginManager(
        fileStore: PluginEncryptedFileStore,
        jsEngine: PluginJsEngine,
        httpProxy: PluginHttpProxy,
        musicFreeAdapter: MusicFreePluginAdapter,
        lxEnhancerAdapter: LxEnhancerAdapter,
        authCoordinator: PluginAuthCoordinator,
        snapshotCacheStore: PluginSnapshotCacheStore,
    ): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = jsEngine,
        httpProxy = httpProxy,
        musicFreeAdapter = musicFreeAdapter,
        lxEnhancerAdapter = lxEnhancerAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = snapshotCacheStore,
    )

    @Provides
    @Singleton
    fun providePluginManager(impl: DefaultPluginManager): PluginManager = impl

    @Provides
    @Singleton
    fun providePluginSnapshotStorageController(
        impl: DefaultPluginManager,
    ): PluginSnapshotStorageController = impl

    @Provides
    @Singleton
    fun provideSourceRegistry(impl: DefaultPluginManager): SourceRegistry = impl

    @Provides
    @Singleton
    fun provideStreamUrlResolver(impl: DefaultPluginManager): StreamUrlResolver = impl

    @Provides
    @Singleton
    fun provideArtworkUrlResolver(impl: DefaultPluginManager): ArtworkUrlResolver = impl

    @Provides
    @Singleton
    fun providePluginLyricsResolver(impl: DefaultPluginManager): PluginLyricsResolver = impl

    @Provides
    @Singleton
    fun providePluginSessionIsolator(impl: DefaultPluginManager): PluginSessionIsolator = impl
}
