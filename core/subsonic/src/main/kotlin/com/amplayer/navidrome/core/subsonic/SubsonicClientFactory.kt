package com.amplayer.navidrome.core.subsonic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.core.network.CredentialCipher
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.subsonic.di.SubsonicModule
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.ServerEndpointProbeHelper
import okhttp3.OkHttpClient

/**
 * Assembles a standalone [ServerRepository] and [SubsonicApiClient] pair using the
 * production Subsonic JSON configuration, HTTP executor, and DTO mappers.
 */
object SubsonicClientFactory {
    fun create(
        dataStore: DataStore<Preferences>,
        credentialCipher: CredentialCipher,
        okHttpClient: OkHttpClient,
        certificateRegistry: TofuCertificateRegistry = TofuCertificateRegistry(),
    ): Pair<ServerRepository, SubsonicApiClient> {
        val json = SubsonicModule.provideSubsonicJson()
        val endpointResolver = ServerEndpointResolver()
        val httpExecutor = SubsonicHttpExecutor(
            okHttpClient = okHttpClient,
            json = json,
            certificateRegistry = certificateRegistry,
            endpointResolver = endpointResolver,
        )
        val probeDelegate = ServerEndpointProbeHelper(
            endpointResolver = endpointResolver,
            httpExecutor = httpExecutor,
            sharedOkHttpClient = okHttpClient,
        )
        val serverRepository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = credentialCipher,
            json = json,
            certificateRegistry = certificateRegistry,
            probeDelegate = probeDelegate,
            sharedOkHttpClient = okHttpClient,
        )
        val apiClient = DefaultSubsonicApiClient(
            serverRepository = serverRepository,
            httpExecutor = httpExecutor,
        )
        return serverRepository to apiClient
    }
}
