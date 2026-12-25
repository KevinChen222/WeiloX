package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerRouteRuntimeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional remote-server connectivity probe and runtime routing state delegate supplied by a
 * protocol module (e.g., `:core:subsonic`) to [com.amplayer.navidrome.core.network.storage.DataStoreServerRepository].
 */
interface ServerProbeDelegate {
    val routeRuntimeStates: StateFlow<Map<ServerId, ServerRouteRuntimeState>>
        get() = EMPTY_ROUTE_STATES

    fun syncServers(servers: Collection<ServerConfig>) = Unit

    fun invalidate(serverId: ServerId) = Unit

    suspend fun probeServerEndpoints(
        server: ServerConfig,
        allEndpoints: List<ServerEndpoint>,
        targets: List<ServerEndpoint>,
        secret: String?,
    ): Map<String, EndpointHealthSnapshot> = emptyMap()

    suspend fun probeDraftEndpoints(
        draft: ServerDraft,
        rawEndpoints: List<ServerEndpoint>,
        targets: List<ServerEndpoint>,
        existingServer: ServerConfig?,
        resolvedSecret: String?,
    ): Map<String, EndpointHealthSnapshot> = emptyMap()

    suspend fun probeHandshakeCapabilities(
        probeConfig: ServerConfig,
        resolvedSecret: String,
        routeServerId: ServerId?,
    ): OpenSubsonicCapabilities =
        throw UnsupportedOperationException("Remote server connection probing is unavailable")

    companion object {
        private val EMPTY_ROUTE_STATES: StateFlow<Map<ServerId, ServerRouteRuntimeState>> =
            MutableStateFlow<Map<ServerId, ServerRouteRuntimeState>>(emptyMap()).asStateFlow()

        val NO_OP: ServerProbeDelegate = object : ServerProbeDelegate {}
    }
}
