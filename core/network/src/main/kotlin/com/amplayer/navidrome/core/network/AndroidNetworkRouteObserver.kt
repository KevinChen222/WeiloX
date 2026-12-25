package com.amplayer.navidrome.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.amplayer.navidrome.core.model.EndpointNetworkScope

/**
 * Passively observes Android network transport changes and notifies [ServerEndpointResolver]
 * so stale endpoint health snapshots are revalidated on the next real request (0 background probes).
 */
internal class AndroidNetworkRouteObserver(
    context: Context,
    private val resolver: ServerEndpointResolver,
) {
    private val appContext: Context = context.applicationContext
    private val connectivityManager: ConnectivityManager? = runCatching {
        appContext.getSystemService(ConnectivityManager::class.java)
    }.getOrNull()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            publishCurrentTransport()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) {
            publishFromCapabilities(networkCapabilities)
        }

        override fun onLost(network: Network) {
            publishCurrentTransport()
        }
    }

    init {
        publishCurrentTransport()
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
        }
    }

    private fun publishCurrentTransport() {
        val cm = connectivityManager ?: return
        val caps = runCatching { cm.activeNetwork?.let(cm::getNetworkCapabilities) }.getOrNull()
        publishFromCapabilities(caps)
    }

    private fun publishFromCapabilities(caps: NetworkCapabilities?) {
        if (caps == null) {
            resolver.onNetworkChanged(
                networkTypeLabel = null,
                transportScope = null,
                routeInfo = NetworkRouteInfo(
                    type = NetworkRouteInfo.TYPE_OFFLINE,
                    isMetered = false,
                    label = "",
                ),
            )
            return
        }
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val (type, label, scope) = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ->
                Triple(NetworkRouteInfo.TYPE_VPN, "VPN", EndpointNetworkScope.VPN)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                Triple(NetworkRouteInfo.TYPE_WIFI, "Wi-Fi", EndpointNetworkScope.WIFI_OR_LAN)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                Triple(
                    NetworkRouteInfo.TYPE_ETHERNET,
                    appContext.getString(R.string.network_route_lan),
                    EndpointNetworkScope.WIFI_OR_LAN,
                )
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                Triple(
                    NetworkRouteInfo.TYPE_CELLULAR,
                    appContext.getString(R.string.network_route_cellular),
                    EndpointNetworkScope.CELLULAR,
                )
            else -> Triple(NetworkRouteInfo.TYPE_UNKNOWN, "", null)
        }
        resolver.onNetworkChanged(
            networkTypeLabel = label.takeIf { it.isNotEmpty() },
            transportScope = scope,
            routeInfo = NetworkRouteInfo(
                type = type,
                isMetered = isMetered,
                label = label,
            ),
        )
    }
}
