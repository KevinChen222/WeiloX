package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Per-server sliding request window and failure cooldown, shared by all outbox entry points. */
internal class SyncRequestBudget(
    private val maxRequests: Int = 90,
    private val windowMs: Long = 30_000L,
    private val clockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    private class State {
        val requests = ArrayDeque<Long>()
        var cooldownUntil: Long? = null
        var failures = 0
    }

    private val states = mutableMapOf<ServerId, State>()

    @Synchronized
    fun tryAcquire(serverId: ServerId): Boolean {
        val state = states.getOrPut(serverId) { State() }
        val now = clockMs()
        if (remaining(state, now) > 0) return false
        state.requests.addLast(now)
        return true
    }

    @Synchronized
    fun delayMs(serverId: ServerId): Long = states[serverId]?.let { remaining(it, clockMs()) } ?: 0

    @Synchronized
    fun succeeded(serverId: ServerId) {
        val state = states[serverId] ?: return
        if ((state.cooldownUntil ?: clockMs()) <= clockMs()) state.failures = 0
    }

    @Synchronized
    fun failed(serverId: ServerId, error: Exception) {
        val state = states.getOrPut(serverId) { State() }
        val baseMs = when {
            !error.isTransientSyncFailure() -> 60_000L
            error.syncHttpStatus() == 429 -> 15_000L
            else -> 1_000L
        }
        val backoffMs = (baseMs shl state.failures).coerceAtMost(120_000L)
        state.failures = (state.failures + 1).coerceAtMost(7)
        val now = clockMs()
        val requested = maxOf(backoffMs, error.syncRetryAfterMs() ?: 0L).coerceAtMost(Long.MAX_VALUE / 2)
        state.cooldownUntil = maxOf(state.cooldownUntil ?: now, now + requested)
    }

    private fun remaining(state: State, now: Long): Long {
        while (state.requests.firstOrNull()?.let { now - it >= windowMs } == true) state.requests.removeFirst()
        val rateDelay = if (state.requests.size >= maxRequests) windowMs - (now - state.requests.first()) else 0L
        return maxOf(rateDelay, state.cooldownUntil?.let { it - now } ?: 0L)
    }
}

/** Only a structured target rejection proves that isolating an item is safe. */
internal fun Exception.isDefinitiveItemRejection(): Boolean = this is SubsonicApiException &&
    code == SubsonicApiException.ERROR_NOT_FOUND && (httpStatusCode == null || httpStatusCode in listOf(400, 404, 410, 422))

internal fun Exception.isTransientSyncFailure(): Boolean = when (this) {
    is SubsonicApiException -> !isAuthenticationError && !isAuthorizationError && syncHttpStatus().isTransientStatus()
    is SubsonicHttpStatusException -> statusCode.isTransientStatus()
    is SSLException -> false
    is IOException -> generateSequence<Throwable>(this) { it.cause }.none { it is SSLException }
    else -> false
}

private fun Int?.isTransientStatus(): Boolean = this == 408 || this == 429 || (this != null && this in 500..599)

private fun Exception.syncHttpStatus(): Int? = when (this) {
    is SubsonicApiException -> httpStatusCode
    is SubsonicHttpStatusException -> statusCode
    else -> null
}

private fun Exception.syncRetryAfterMs(): Long? = when (this) {
    is SubsonicApiException -> retryAfterMs
    is SubsonicHttpStatusException -> retryAfterMs
    else -> null
}
