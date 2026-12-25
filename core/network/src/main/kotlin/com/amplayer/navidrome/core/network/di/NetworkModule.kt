package com.amplayer.navidrome.core.network.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amplayer.navidrome.core.network.AndroidKeystoreCredentialCipher
import com.amplayer.navidrome.core.network.AndroidNetworkRouteObserver
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.CredentialCipher
import com.amplayer.navidrome.core.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.network.PluginOkHttpClient
import com.amplayer.navidrome.core.network.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.ServerProbeDelegate
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import com.amplayer.navidrome.core.network.StreamingOkHttpClient
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.PerSourceTrafficBudget
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import dagger.BindsOptionalOf
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.Optional
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class NetworkJson

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class ServerPreferencesDataStore

@Module
@InstallIn(SingletonComponent::class)
internal abstract class NetworkOptionalBindingsModule {
    @BindsOptionalOf
    abstract fun bindOptionalPluginOutboundUrlGuard(): PluginOutboundUrlGuard

    @BindsOptionalOf
    abstract fun bindOptionalServerProbeDelegate(): ServerProbeDelegate

    @BindsOptionalOf
    abstract fun bindOptionalArtworkUrlResolver(): ArtworkUrlResolver
}

@Module
@InstallIn(SingletonComponent::class)
internal object NetworkModule {

    private const val SERVER_PREFERENCES_FILE = "amplayer_subsonic_servers"

    @Provides
    @Singleton
    @NetworkJson
    internal fun provideNetworkJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideTofuCertificateRegistry(): TofuCertificateRegistry =
        TofuCertificateRegistry()

    @Provides
    @Singleton
    fun provideServerEndpointResolver(
        @ApplicationContext context: Context,
    ): ServerEndpointResolver = ServerEndpointResolver().also { resolver ->
        AndroidNetworkRouteObserver(context = context, resolver = resolver)
    }

    @Provides
    @Singleton
    fun providePerSourceTrafficBudget(): PerSourceTrafficBudget =
        DefaultPerSourceTrafficBudget()

    @Provides
    @Singleton
    fun providePluginEffectiveNetworkPolicyRegistry(): PluginEffectiveNetworkPolicyRegistry =
        PluginEffectiveNetworkPolicyRegistry()

    @Provides
    @Singleton
    @SharedOkHttpClient
    @Suppress("DEPRECATION") // The int-flags overload also supports API 29–32.
    fun provideSharedOkHttpClient(
        @ApplicationContext context: Context,
        registry: TofuCertificateRegistry,
    ): OkHttpClient = SharedOkHttpClientFactory.create(
        registry = registry,
        appVersionName = requireNotNull(context.packageManager.getPackageInfo(context.packageName, 0).versionName),
    )

    @Provides
    @Singleton
    @StreamingOkHttpClient
    fun provideStreamingOkHttpClient(
        @SharedOkHttpClient sharedClient: OkHttpClient,
    ): OkHttpClient = SharedOkHttpClientFactory.createStreamingClient(sharedClient = sharedClient)

    @Provides
    @Singleton
    @PluginOkHttpClient
    @Suppress("DEPRECATION") // The int-flags overload also supports API 29–32.
    fun providePluginOkHttpClient(
        @ApplicationContext context: Context,
        outboundUrlGuard: Optional<PluginOutboundUrlGuard>,
        effectivePolicyRegistry: PluginEffectiveNetworkPolicyRegistry,
        certificateRegistry: TofuCertificateRegistry,
        trafficBudget: PerSourceTrafficBudget,
    ): OkHttpClient = PluginOkHttpClientFactory.create(
        appVersionName = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
        outboundUrlGuard = effectivePolicyRegistry.wrap(outboundUrlGuard.orElse(PluginOutboundUrlGuard.DEFAULT)),
        certificateRegistry = certificateRegistry,
        trafficBudget = trafficBudget,
    )

    @Provides
    @Singleton
    fun provideCredentialCipher(): CredentialCipher = AndroidKeystoreCredentialCipher()

    @Provides
    @Singleton
    @ServerPreferencesDataStore
    internal fun provideServerPreferencesDataStore(
        @ApplicationContext context: Context,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        produceFile = { context.preferencesDataStoreFile(SERVER_PREFERENCES_FILE) },
    )

    @Provides
    @Singleton
    fun provideServerRepository(
        @ServerPreferencesDataStore dataStore: DataStore<Preferences>,
        credentialCipher: CredentialCipher,
        @NetworkJson json: Json,
        certificateRegistry: TofuCertificateRegistry,
        probeDelegate: Optional<ServerProbeDelegate>,
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
        @StreamingOkHttpClient streamingOkHttpClient: OkHttpClient,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
    ): ServerRepository = DataStoreServerRepository(
        dataStore = dataStore,
        credentialCipher = credentialCipher,
        json = json,
        certificateRegistry = certificateRegistry,
        probeDelegate = probeDelegate.orElse(ServerProbeDelegate.NO_OP),
        sharedOkHttpClient = sharedOkHttpClient,
        streamingOkHttpClient = streamingOkHttpClient,
        pluginOkHttpClient = pluginOkHttpClient,
    )

    @Provides
    @Singleton
    fun provideCoverArtworkCache(
        @ApplicationContext context: Context,
        @PluginOkHttpClient pluginOkHttpClient: OkHttpClient,
    ): CoverArtworkCache = CoverArtworkCache.getOrCreate(context).also { cache ->
        cache.attachPluginClient(pluginOkHttpClient)
    }

    @Provides
    @Singleton
    fun provideCoverArtUrlProvider(
        endpointResolver: ServerEndpointResolver,
        artworkUrlResolver: Optional<ArtworkUrlResolver>,
    ): CoverArtUrlProvider = DefaultCoverArtUrlProvider(
        endpointResolver = endpointResolver,
        artworkUrlResolver = artworkUrlResolver.orElse(null),
    )
}
