package com.amplayer.navidrome.core.pluginruntime.di

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.diagnostics.PluginDiagnosticLogStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginRateLimitStateStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginReadOnlyHttpCacheManager
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginInstanceNetworkRegistrar
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.manager.PluginInstanceNetworkRegistrar
import com.amplayer.navidrome.core.pluginruntime.media.AndroidDeviceAudioCapabilitiesProvider
import com.amplayer.navidrome.core.pluginruntime.media.DeviceAudioCapabilitiesProvider
import com.amplayer.navidrome.core.pluginruntime.sandbox.IsolatedSandboxPluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.ServerEndpointSandboxBridge
import com.amplayer.navidrome.core.pluginruntime.security.AndroidKeystorePluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginSandboxKeepAlive
import com.amplayer.navidrome.core.source.PluginSessionIsolator
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamUrlResolver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PluginRuntimeMultibindingsModule {
    @Multibinds
    abstract fun bindPluginUninstallCleanupListeners(): Set<PluginUninstallCleanupListener>
}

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
    fun providePluginEncryptedStorage(
        fileStore: PluginEncryptedFileStore,
    ): PluginEncryptedStorage = PluginEncryptedStorage(fileStore)

    @Provides
    @Singleton
    fun providePluginDiagnosticLogStore(
        @ApplicationContext context: Context,
    ): PluginDiagnosticLogStore = PluginDiagnosticLogStore(
        storageFile = File(
            File(context.cacheDir, PluginDiagnosticLogStore.DIAGNOSTICS_DIR_NAME),
            PluginDiagnosticLogStore.LOG_FILE_NAME,
        ),
    )

    @Provides
    @Singleton
    fun providePluginDiagnosticLogger(
        store: PluginDiagnosticLogStore,
    ): PluginDiagnosticLogger = store

    @Provides
    @Singleton
    fun providePluginRateLimitStateStore(): PluginRateLimitStateStore = PluginRateLimitStateStore()

    @Provides
    @Singleton
    fun providePluginRateLimitInspector(
        store: PluginRateLimitStateStore,
    ): PluginRateLimitInspector = store

    @Provides
    @Singleton
    fun providePluginReadOnlyHttpCacheManager(
        @ApplicationContext context: Context,
    ): PluginReadOnlyHttpCacheManager = PluginReadOnlyHttpCacheManager(
        cacheRootDir = context.cacheDir,
    )

    @Provides
    @Singleton
    fun providePluginHttpProxy(
        @ApplicationContext context: Context,
        cookieJarRegistry: PluginCookieJarRegistry,
        diagnosticLogger: PluginDiagnosticLogger,
        rateLimitStateStore: PluginRateLimitStateStore,
        certificateRegistry: TofuCertificateRegistry,
        endpointResolver: ServerEndpointResolver,
        perSourceTrafficBudget: PerSourceTrafficBudget,
        httpCacheManager: PluginReadOnlyHttpCacheManager,
    ): PluginHttpProxy {
        val defaultUserAgentProvider = AsyncDefaultUserAgentProvider(
            resolveRawUserAgent = { WebSettings.getDefaultUserAgent(context) },
        )
        return OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieJarRegistry,
            diagnosticLogger = diagnosticLogger,
            defaultUserAgentProvider = defaultUserAgentProvider,
            defaultAcceptLanguageProvider = {
                OkHttpPluginHttpProxy.formatAcceptLanguageHeader(resolveHostLocaleTag(context))
            },
            rateLimitStateStore = rateLimitStateStore,
            certificateRegistry = certificateRegistry,
            endpointResolver = endpointResolver,
            perSourceTrafficBudget = perSourceTrafficBudget,
            httpCacheManager = httpCacheManager,
        )
    }

    @Provides
    @Singleton
    fun provideServerEndpointSandboxBridge(
        endpointResolver: ServerEndpointResolver,
        certificateRegistry: TofuCertificateRegistry,
    ): ServerEndpointSandboxBridge = ServerEndpointSandboxBridge(
        endpointResolver = endpointResolver,
        certificateRegistry = certificateRegistry,
    )

    @Provides
    @Singleton
    fun providePluginInstanceNetworkRegistrar(
        certificateRegistry: TofuCertificateRegistry,
        endpointResolver: ServerEndpointResolver,
        httpProxy: PluginHttpProxy,
        effectivePolicyRegistry: PluginEffectiveNetworkPolicyRegistry,
        perSourceTrafficBudget: PerSourceTrafficBudget,
    ): PluginInstanceNetworkRegistrar = DefaultPluginInstanceNetworkRegistrar(
        certificateRegistry = certificateRegistry,
        endpointResolver = endpointResolver,
        httpProxy = httpProxy,
        effectivePolicyRegistry = effectivePolicyRegistry,
        perSourceTrafficBudget = perSourceTrafficBudget,
    )

    @Provides
    @Singleton
    fun providePluginJsEngine(
        @ApplicationContext context: Context,
        httpProxy: PluginHttpProxy,
        diagnosticLogger: PluginDiagnosticLogger,
        endpointSandboxBridge: ServerEndpointSandboxBridge,
    ): PluginJsEngine = IsolatedSandboxPluginJsEngine(
        context = context,
        httpProxy = httpProxy,
        diagnosticLogger = diagnosticLogger,
        endpointContextProvider = endpointSandboxBridge,
        endpointOutcomeReporter = endpointSandboxBridge,
    )

    @Provides
    @Singleton
    fun providePluginSandboxKeepAlive(
        jsEngine: PluginJsEngine,
    ): PluginSandboxKeepAlive = (jsEngine as? PluginSandboxKeepAlive) ?: PluginSandboxKeepAlive { }

    @Provides
    @Singleton
    fun provideDeviceAudioCapabilitiesProvider(): DeviceAudioCapabilitiesProvider =
        AndroidDeviceAudioCapabilitiesProvider()

    @Provides
    @Singleton
    fun provideMusicFreePluginAdapter(
        @ApplicationContext context: Context,
        jsEngine: PluginJsEngine,
        httpProxy: PluginHttpProxy,
        encryptedStorage: PluginEncryptedStorage,
        deviceAudioCapabilitiesProvider: DeviceAudioCapabilitiesProvider,
        diagnosticLogger: PluginDiagnosticLogger,
    ): MusicFreePluginAdapter = MusicFreePluginAdapter(
        jsEngine = jsEngine,
        encryptedStorage = encryptedStorage,
        hostVersionProvider = { resolveHostVersionName(context) },
        languageProvider = { resolveHostLanguageTag(context) },
        deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider::invoke,
        diagnosticLogger = diagnosticLogger,
        httpProxy = httpProxy,
    )

    @Provides
    @Singleton
    fun provideLxEnhancerAdapter(
        @ApplicationContext context: Context,
        jsEngine: PluginJsEngine,
        encryptedStorage: PluginEncryptedStorage,
        diagnosticLogger: PluginDiagnosticLogger,
    ): LxEnhancerAdapter = LxEnhancerAdapter(
        jsEngine = jsEngine,
        encryptedStorage = encryptedStorage,
        languageProvider = { resolveHostLanguageTag(context) },
        diagnosticLogger = diagnosticLogger,
    )

    @Provides
    @Singleton
    fun providePluginAuthCoordinator(
        adapter: MusicFreePluginAdapter,
        fileStore: PluginEncryptedFileStore,
        cookieJarRegistry: PluginCookieJarRegistry,
        userVariablesStore: PluginUserVariablesStore,
        diagnosticLogger: PluginDiagnosticLogger,
    ): PluginAuthCoordinator = PluginAuthCoordinator(
        adapter = adapter,
        fileStore = fileStore,
        cookieJarRegistry = cookieJarRegistry,
        userVariablesStore = userVariablesStore,
        diagnosticLogger = diagnosticLogger,
    )

    @Provides
    @Singleton
    fun providePluginSnapshotCacheStore(
        @ApplicationContext context: Context,
    ): PluginSnapshotCacheStore = PluginSnapshotCacheStore(
        rootDir = File(context.cacheDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
        persistentRootDir = File(context.filesDir, PluginSnapshotCacheStore.PERSISTENT_STATE_DIR_NAME),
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
        encryptedStorage: PluginEncryptedStorage,
        uninstallCleanupListeners: Set<@JvmSuppressWildcards PluginUninstallCleanupListener>,
        deviceAudioCapabilitiesProvider: DeviceAudioCapabilitiesProvider,
        diagnosticLogger: PluginDiagnosticLogger,
        networkRegistrar: PluginInstanceNetworkRegistrar,
        httpCacheManager: PluginReadOnlyHttpCacheManager,
    ): DefaultPluginManager = DefaultPluginManager(
        fileStore = fileStore,
        jsEngine = jsEngine,
        httpProxy = httpProxy,
        musicFreeAdapter = musicFreeAdapter,
        lxEnhancerAdapter = lxEnhancerAdapter,
        authCoordinator = authCoordinator,
        snapshotCacheStore = snapshotCacheStore,
        encryptedStorage = encryptedStorage,
        initialUninstallCleanupListeners = uninstallCleanupListeners,
        deviceAudioCapabilitiesProvider = deviceAudioCapabilitiesProvider::invoke,
        diagnosticLogger = diagnosticLogger,
        networkRegistrar = networkRegistrar,
        httpCacheManager = httpCacheManager,
    )

    private fun resolveHostLocale(context: Context): Locale =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                val appLocales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
                if (appLocales != null && !appLocales.isEmpty) appLocales[0] else null
            }.getOrNull()
        } else {
            null
        } ?: Locale.getDefault()

    private fun resolveHostLocaleTag(context: Context): String =
        resolveHostLocale(context)
            .toLanguageTag()
            .takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
            ?: resolveHostLanguageTag(context)

    private fun resolveHostLanguageTag(context: Context): String {
        val locale = resolveHostLocale(context)
        return if (locale.language.equals("zh", ignoreCase = true)) "zh-CN" else "en"
    }

    @Suppress("DEPRECATION")
    private fun resolveHostVersionName(context: Context): String = runCatching {
        context.packageManager
            .getPackageInfo(context.packageName, 0)
            ?.versionName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull() ?: MusicFreePluginAdapter.DEFAULT_HOST_VERSION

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

    @Provides
    @Singleton
    fun providePluginOutboundUrlGuard(impl: DefaultPluginManager): PluginOutboundUrlGuard = impl

    @Provides
    @Singleton
    fun providePluginDrmLicenseResolver(impl: DefaultPluginManager): com.amplayer.navidrome.core.source.PluginDrmLicenseResolver = impl

    @Provides
    @Singleton
    fun providePluginRuntimeTestBridge(
        @ApplicationContext context: Context,
        fileStore: PluginEncryptedFileStore,
        jsEngine: PluginJsEngine,
        lxEnhancerAdapter: LxEnhancerAdapter,
        userVariablesStore: PluginUserVariablesStore,
        snapshotCacheStore: PluginSnapshotCacheStore,
    ): com.amplayer.navidrome.core.pluginruntime.testing.PluginRuntimeTestBridge =
        com.amplayer.navidrome.core.pluginruntime.testing.DefaultPluginRuntimeTestBridge(
            fileStore = fileStore,
            jsEngine = jsEngine,
            lxEnhancerAdapter = lxEnhancerAdapter,
            userVariablesStore = userVariablesStore,
            snapshotCacheStore = snapshotCacheStore,
            hostVersionProvider = { resolveHostVersionName(context) },
            languageProvider = { resolveHostLanguageTag(context) },
        )
}

/**
 * Lock-free, single-flight async provider for the host WebView User-Agent.
 *
 * `WebSettings.getDefaultUserAgent(context)` initializes Chromium WebView via Android's main Looper
 * and parks calling background threads on a `CountDownLatch` awaiting the main thread. Holding any
 * lock across that call deadlocks if the main thread reads the User-Agent concurrently. Callers
 * always return immediately with zero locking while the first call dispatches one background lookup.
 */
internal class AsyncDefaultUserAgentProvider(
    private val resolveRawUserAgent: () -> String?,
    private val sanitizeUserAgent: (String) -> String = OkHttpPluginHttpProxy::stripWebViewMarkerFromUserAgent,
    private val fallbackUserAgent: String = OkHttpPluginHttpProxy.DEFAULT_USER_AGENT,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : () -> String {

    private val cachedUa = AtomicReference<String?>(null)
    private val resolutionStarted = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    override fun invoke(): String {
        cachedUa.get()?.let { return it }
        if (resolutionStarted.compareAndSet(false, true)) {
            scope.launch {
                val resolved = runSuspendCatching { resolveRawUserAgent() }
                    .getOrNull()
                    ?.let { raw -> runSuspendCatching { sanitizeUserAgent(raw) }.getOrNull() }
                    ?.let(OkHttpPluginHttpProxy::sanitizeHeaderValue)
                    ?.takeIf { it.isNotBlank() }
                if (resolved != null) {
                    cachedUa.compareAndSet(null, resolved)
                }
            }
        }
        return cachedUa.get() ?: fallbackUserAgent
    }
}
