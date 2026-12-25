package com.amplayer.navidrome.core.subsonic

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.core.network.CredentialCipher
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.storage.ServerEndpointProbeHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

internal fun DataStoreServerRepository(
    dataStore: DataStore<Preferences>,
    credentialCipher: CredentialCipher,
    json: Json,
    certificateRegistry: TofuCertificateRegistry,
    endpointResolver: ServerEndpointResolver,
    httpExecutor: SubsonicHttpExecutor,
    sharedOkHttpClient: OkHttpClient? = null,
    streamingOkHttpClient: OkHttpClient? = null,
    pluginOkHttpClient: OkHttpClient? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
): DataStoreServerRepository = DataStoreServerRepository(
    dataStore = dataStore,
    credentialCipher = credentialCipher,
    json = json,
    certificateRegistry = certificateRegistry,
    probeDelegate = ServerEndpointProbeHelper(
        endpointResolver = endpointResolver,
        httpExecutor = httpExecutor,
        sharedOkHttpClient = sharedOkHttpClient,
    ),
    sharedOkHttpClient = sharedOkHttpClient,
    streamingOkHttpClient = streamingOkHttpClient,
    pluginOkHttpClient = pluginOkHttpClient,
    scope = scope,
)
