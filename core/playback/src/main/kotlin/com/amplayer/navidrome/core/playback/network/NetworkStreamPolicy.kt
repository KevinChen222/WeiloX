package com.amplayer.navidrome.core.playback.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Observes Android [ConnectivityManager] meteredness to switch seamlessly between
 * Wi-Fi lossless streaming and cellular Opus transcoding profiles (M2.3).
 */
interface NetworkStreamPolicy {
    val isMetered: StateFlow<Boolean>
    val hasNetwork: Flow<Boolean> get() = flowOf(true)

    fun currentProfile(settings: PlaybackSettings): TranscodeProfile =
        resolveProfile(settings = settings, isMetered = isMetered.value)

    companion object {
        fun resolveProfile(
            settings: PlaybackSettings,
            isMetered: Boolean,
        ): TranscodeProfile = if (isMetered) {
            settings.cellularProfile
        } else {
            settings.wifiProfile
        }
    }
}

internal class AndroidNetworkStreamPolicy(
    context: Context,
) : NetworkStreamPolicy {

    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private val _isMetered = MutableStateFlow(queryIsMetered())
    override val isMetered: StateFlow<Boolean> = _isMetered.asStateFlow()
    private val _hasNetwork = MutableStateFlow(queryHasNetwork())
    override val hasNetwork: StateFlow<Boolean> = _hasNetwork.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _hasNetwork.value = true
            _isMetered.value = queryIsMetered()
        }

        override fun onLost(network: Network) {
            refreshNetworkState()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) {
            val metered = !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            _isMetered.value = metered
        }
    }

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    private fun refreshNetworkState() {
        _hasNetwork.value = queryHasNetwork()
        _isMetered.value = queryIsMetered()
    }

    // A default network can reach a LAN server even if Android cannot validate internet access.
    private fun queryHasNetwork(): Boolean {
        val cm = connectivityManager ?: return true
        return runCatching { cm.activeNetwork != null }.getOrDefault(true)
    }

    private fun queryIsMetered(): Boolean {
        val cm = connectivityManager ?: return false
        return runCatching {
            val activeNetwork = cm.activeNetwork
            val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (caps != null) {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            } else {
                cm.isActiveNetworkMetered
            }
        }.getOrDefault(false)
    }
}
