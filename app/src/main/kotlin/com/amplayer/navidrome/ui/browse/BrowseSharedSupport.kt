package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.debug.DebugEventRecorder
import com.amplayer.navidrome.ui.RouteDetailStateCache
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow

internal const val BROWSE_DETAIL_CACHE_LIMIT: Int = RouteDetailStateCache.DEFAULT_MAX_ENTRIES

internal fun isRemotePluginPlaylist(serverId: ServerId, playlistId: String): Boolean =
    serverId.isPluginId &&
        !(playlistId.isNotBlank() && Playlist(id = playlistId, serverId = serverId, name = "_").isDevicePlaylist)

internal fun recordHomeRefreshDiagnostic(message: String) {
    try {
        DebugEventRecorder.log("HOME", message)
    } catch (_: RuntimeException) {
        // Host JVM unit tests run against unmocked android.util.Log stubs.
    }
}

/**
 * Shared refresh job slot and lock-free monotonic request token guarding Listen Now / local-scan
 * refreshes across Subsonic, Local Folder, and Plugin browse coordinators without holding a mutex
 * across network or sandbox IPC.
 */
internal class BrowseRefreshSlot {
    @Volatile
    var activeJob: Job? = null

    private val requestToken = AtomicLong(0L)

    fun nextToken(): Long = requestToken.incrementAndGet()

    fun isCurrentToken(token: Long): Boolean = requestToken.get() == token

    fun cancelActive() {
        requestToken.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
    }

    suspend fun awaitActive() {
        activeJob?.join()
    }
}

internal fun <T, R> StateFlow<T>.mapBrowseState(transform: (T) -> R): StateFlow<R> =
    BrowseDerivedStateFlow(this, transform)

private class BrowseDerivedStateFlow<T, R>(
    private val upstream: StateFlow<T>,
    private val transform: (T) -> R,
) : StateFlow<R> {
    override val replayCache: List<R>
        get() = listOf(value)

    override val value: R
        get() = transform(upstream.value)

    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        var hasEmitted = false
        var lastValue: Any? = null
        upstream.collect { raw ->
            val mapped = transform(raw)
            if (!hasEmitted || lastValue != mapped) {
                hasEmitted = true
                lastValue = mapped
                collector.emit(mapped)
            }
        }
    }
}
