package com.amplayer.navidrome.core.subsonic.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.amplayer.navidrome.core.subsonic.AndroidKeystoreCredentialCipher
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.CredentialCipher
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SharedOkHttpClient
import com.amplayer.navidrome.core.subsonic.StreamingOkHttpClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.AndroidNetworkRouteObserver
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.subsonic.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.subsonic.tls.TofuCertificateRegistry
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class SubsonicJson

@Qualifier
@Retention(AnnotationRetention.BINARY)
internal annotation class ServerPreferencesDataStore

@Module
@InstallIn(SingletonComponent::class)
internal object SubsonicModule {

    private const val SERVER_PREFERENCES_FILE = "amplayer_subsonic_servers"

    @Provides
    @Singleton
    @SubsonicJson
    internal fun provideSubsonicJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    internal fun provideTofuCertificateRegistry(): TofuCertificateRegistry =
        TofuCertificateRegistry()

    @Provides
    @Singleton
    internal fun provideServerEndpointResolver(
        @ApplicationContext context: Context,
    ): ServerEndpointResolver = ServerEndpointResolver().also { resolver ->
        AndroidNetworkRouteObserver(context = context, resolver = resolver)
    }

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
    internal fun provideSubsonicHttpExecutor(
        @SharedOkHttpClient okHttpClient: OkHttpClient,
        @SubsonicJson json: Json,
        certificateRegistry: TofuCertificateRegistry,
        endpointResolver: ServerEndpointResolver,
    ): SubsonicHttpExecutor = SubsonicHttpExecutor(
        okHttpClient = okHttpClient,
        json = json,
        certificateRegistry = certificateRegistry,
        endpointResolver = endpointResolver,
    )

    @Provides
    @Singleton
    fun provideServerRepository(
        @ServerPreferencesDataStore dataStore: DataStore<Preferences>,
        credentialCipher: CredentialCipher,
        @SubsonicJson json: Json,
        certificateRegistry: TofuCertificateRegistry,
        endpointResolver: ServerEndpointResolver,
        httpExecutor: SubsonicHttpExecutor,
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
        @StreamingOkHttpClient streamingOkHttpClient: OkHttpClient,
    ): ServerRepository = DataStoreServerRepository(
        dataStore = dataStore,
        credentialCipher = credentialCipher,
        json = json,
        certificateRegistry = certificateRegistry,
        endpointResolver = endpointResolver,
        httpExecutor = httpExecutor,
        sharedOkHttpClient = sharedOkHttpClient,
        streamingOkHttpClient = streamingOkHttpClient,
    )

    @Provides
    @Singleton
    fun provideSubsonicApiClient(
        serverRepository: ServerRepository,
        httpExecutor: SubsonicHttpExecutor,
    ): SubsonicApiClient = DefaultSubsonicApiClient(
        serverRepository = serverRepository,
        httpExecutor = httpExecutor,
    )

    @Provides
    @Singleton
    fun provideCoverArtworkCache(
        @ApplicationContext context: Context,
    ): CoverArtworkCache = CoverArtworkCache.getOrCreate(context)

    @Provides
    @Singleton
    fun provideCoverArtUrlProvider(
        serverRepository: ServerRepository,
        endpointResolver: ServerEndpointResolver,
        certificateRegistry: TofuCertificateRegistry,
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
    ): CoverArtUrlProvider = DefaultCoverArtUrlProvider(
        serverRepository = serverRepository,
        endpointResolver = endpointResolver,
        certificateRegistry = certificateRegistry,
        sharedOkHttpClient = sharedOkHttpClient,
    )
}
