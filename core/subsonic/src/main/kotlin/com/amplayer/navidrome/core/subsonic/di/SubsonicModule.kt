package com.amplayer.navidrome.core.subsonic.di

import android.content.Context
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.ServerProbeDelegate
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.AndroidNetworkRouteObserver
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.ServerEndpointProbeHelper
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
internal annotation class SubsonicJson

@Module
@InstallIn(SingletonComponent::class)
internal abstract class SubsonicOptionalBindingsModule {
    @BindsOptionalOf
    abstract fun bindOptionalArtworkUrlResolver(): ArtworkUrlResolver
}

@Module
@InstallIn(SingletonComponent::class)
internal object SubsonicModule {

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
    internal fun provideServerEndpointResolver(
        @ApplicationContext context: Context,
    ): ServerEndpointResolver = ServerEndpointResolver().also { resolver ->
        AndroidNetworkRouteObserver(context = context, resolver = resolver)
    }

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
    fun provideServerProbeDelegate(
        endpointResolver: ServerEndpointResolver,
        httpExecutor: SubsonicHttpExecutor,
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
    ): ServerProbeDelegate = ServerEndpointProbeHelper(
        endpointResolver = endpointResolver,
        httpExecutor = httpExecutor,
        sharedOkHttpClient = sharedOkHttpClient,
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
    fun provideCoverArtUrlProvider(
        serverRepository: ServerRepository,
        endpointResolver: ServerEndpointResolver,
        certificateRegistry: TofuCertificateRegistry,
        @SharedOkHttpClient sharedOkHttpClient: OkHttpClient,
        artworkUrlResolver: Optional<ArtworkUrlResolver>,
    ): CoverArtUrlProvider = DefaultCoverArtUrlProvider(
        serverRepository = serverRepository,
        endpointResolver = endpointResolver,
        certificateRegistry = certificateRegistry,
        sharedOkHttpClient = sharedOkHttpClient,
        artworkUrlResolver = artworkUrlResolver.orElse(null),
    )
}
