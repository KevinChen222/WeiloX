package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Concurrency guard and flight registry shared by all five plugin detail pagination flows in
 * [DetailRouteCoordinator].
 *
 * Fencing invariants:
 * - Each `(slot, routeKey)` maintains a monotonic request token and active [Job] in thread-safe
 *   maps so superseded, cancelled, or out-of-order responses can never commit stale pages,
 *   regress errors after newer successes, or clear a newer flight's loading flag.
 * - Captures `(epoch, serverId, authRevision, isLoggedIn)` before suspension and re-validates
 *   session, token, auth scope, and any caller-provided precondition (e.g. podcast sort order)
 *   before committing results or errors.
 * - Uses a single suspension point per launched coroutine with flat `try/finally` plus
 *   `job.invokeOnCompletion` so cancellation before the first suspension point or during fetch
 *   always clears loading state without leaving stale jobs behind.
 */
internal class DetailLoadMoreGuard(
    private val scope: CoroutineScope,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val currentPluginLibraryState: () -> PluginLibraryState,
) {
    enum class Slot {
        ARTIST_ALBUMS,
        ARTIST_SONGS,
        PLAYLIST_SONGS,
        ALBUM_SONGS,
        PODCAST_EPISODES,
    }

    internal data class AuthScopeSnapshot(
        val authRevision: Long,
        val isLoggedIn: Boolean,
    )

    internal data class FlightContext(
        val slot: Slot,
        val key: DetailRouteKey,
        val epoch: Long,
        val token: Long,
        val authScope: AuthScopeSnapshot,
    )

    private data class SlotKey(
        val slot: Slot,
        val key: DetailRouteKey,
    )

    private val stateLock = Any()
    private val jobs = ConcurrentHashMap<SlotKey, Job>()
    private val tokens = ConcurrentHashMap<SlotKey, AtomicLong>()

    fun captureAuthScope(serverId: ServerId): AuthScopeSnapshot {
        val state = currentPluginLibraryState()
        return if (state.serverId == serverId) {
            AuthScopeSnapshot(authRevision = state.authRevision, isLoggedIn = state.isLoggedIn)
        } else {
            AuthScopeSnapshot(authRevision = 0L, isLoggedIn = false)
        }
    }

    fun isActive(slot: Slot, key: DetailRouteKey): Boolean =
        jobs[SlotKey(slot, key)]?.isActive == true

    fun isTokenCurrent(slot: Slot, key: DetailRouteKey, token: Long): Boolean =
        tokens[SlotKey(slot, key)]?.get() == token

    fun isFlightCurrent(
        flight: FlightContext,
        extraCurrentCheck: () -> Boolean = { true },
    ): Boolean = sessionCoordinator.isSessionCurrent(flight.epoch, flight.key.serverId) &&
        isTokenCurrent(flight.slot, flight.key, flight.token) &&
        captureAuthScope(flight.key.serverId) == flight.authScope &&
        extraCurrentCheck()

    /**
     * Launches a fenced pagination flight with a single suspension point ([fetch]), flat
     * `try/finally`, and pre-body cancellation cleanup via `job.invokeOnCompletion`.
     *
     * Returns `null` without mutating state when [key]'s server is not the active session.
     */
    fun <T> launchFlight(
        slot: Slot,
        key: DetailRouteKey,
        markLoading: () -> Unit,
        clearLoading: () -> Unit,
        extraCurrentCheck: () -> Boolean = { true },
        fetch: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Throwable) -> Unit,
    ): Job? {
        val serverId = key.serverId
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return null

        val slotKey = SlotKey(slot, key)
        val authScope = captureAuthScope(serverId)
        val token: Long
        val previousJob: Job?
        synchronized(stateLock) {
            token = tokens.computeIfAbsent(slotKey) { AtomicLong(0L) }.incrementAndGet()
            previousJob = jobs.remove(slotKey)
            markLoading()
        }
        previousJob?.cancel()

        val flight = FlightContext(
            slot = slot,
            key = key,
            epoch = epoch,
            token = token,
            authScope = authScope,
        )

        val job = scope.launch {
            try {
                val result = runSuspendCatching { fetch() }
                if (isFlightCurrent(flight, extraCurrentCheck)) {
                    result.fold(
                        onSuccess = onSuccess,
                        onFailure = onFailure,
                    )
                }
            } finally {
                clearLoadingIfTokenCurrent(slotKey, token, clearLoading)
            }
        }

        val superseded = synchronized(stateLock) {
            if (isTokenCurrent(slot, key, token)) {
                jobs[slotKey] = job
                false
            } else {
                true
            }
        }
        if (superseded) {
            job.cancel()
        }
        job.invokeOnCompletion {
            jobs.remove(slotKey, job)
            clearLoadingIfTokenCurrent(slotKey, token, clearLoading)
        }
        return job
    }

    private fun clearLoadingIfTokenCurrent(
        slotKey: SlotKey,
        token: Long,
        clearLoading: () -> Unit,
    ) {
        synchronized(stateLock) {
            if (tokens[slotKey]?.get() == token) {
                clearLoading()
            }
        }
    }

    /**
     * Cancels the in-flight pagination job for `(slot, key)`, advances its token so late responses
     * can never commit, and runs [clearLoading] atomically under [stateLock] to prevent races with
     * concurrent [launchFlight] calls.
     */
    fun cancel(
        slot: Slot,
        key: DetailRouteKey,
        clearLoading: () -> Unit = {},
    ) {
        val slotKey = SlotKey(slot, key)
        val cancelledJob = synchronized(stateLock) {
            tokens.computeIfAbsent(slotKey) { AtomicLong(0L) }.incrementAndGet()
            val removed = jobs.remove(slotKey)
            clearLoading()
            removed
        }
        cancelledJob?.cancel()
    }

    /**
     * Cancels all in-flight pagination jobs for [serverId], advances every matching token, and
     * runs [onTokensAdvanced] atomically under [stateLock].
     */
    fun cancelByServer(
        serverId: ServerId,
        onTokensAdvanced: () -> Unit = {},
    ) {
        val cancelledJobs = synchronized(stateLock) {
            tokens.forEach { (slotKey, counter) ->
                if (slotKey.key.serverId == serverId) {
                    counter.incrementAndGet()
                }
            }
            val removed = jobs.keys.filter { it.key.serverId == serverId }.mapNotNull { slotKey ->
                tokens.computeIfAbsent(slotKey) { AtomicLong(0L) }.incrementAndGet()
                jobs.remove(slotKey)
            }
            onTokensAdvanced()
            removed
        }
        cancelledJobs.forEach { it.cancel() }
    }

    /**
     * Cancels all in-flight pagination jobs across all slots and keys, advances every token, and
     * runs [clearAllLoading] atomically under [stateLock].
     */
    fun cancelAll(
        clearAllLoading: () -> Unit = {},
    ) {
        val cancelledJobs = synchronized(stateLock) {
            tokens.values.forEach { it.incrementAndGet() }
            val removed = jobs.keys.toList().mapNotNull { slotKey ->
                tokens.computeIfAbsent(slotKey) { AtomicLong(0L) }.incrementAndGet()
                jobs.remove(slotKey)
            }
            clearAllLoading()
            removed
        }
        cancelledJobs.forEach { it.cancel() }
    }
}
