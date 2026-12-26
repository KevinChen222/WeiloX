package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.ServerId

/**
 * Per-(serverId, authRevision) exponential failure cooldown for non-forced plugin library loads.
 * Prevents navigation re-mounts from storming a failing plugin endpoint while allowing explicit
 * retries (`force = true`), successes, or session/account switches to clear backoff immediately.
 */
internal class PluginLoaderFailureBackoff(
    private val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
) {
    private val lock = Any()
    private var serverId: ServerId? = null
    private var authRevision: Long = Long.MIN_VALUE
    private var lastFailedAtMs: Long = 0L
    private var consecutiveFailures: Int = 0

    fun isCoolingDown(serverId: ServerId, authRevision: Long, nowMs: Long): Boolean = synchronized(lock) {
        if (consecutiveFailures <= 0) return false
        if (this.serverId != serverId || this.authRevision != authRevision) {
            clearLocked()
            return false
        }
        val elapsedMs = nowMs - lastFailedAtMs
        elapsedMs in 0L until currentDelayMsLocked()
    }

    fun recordFailure(serverId: ServerId, authRevision: Long, nowMs: Long) {
        synchronized(lock) {
            if (this.serverId != serverId || this.authRevision != authRevision) {
                this.serverId = serverId
                this.authRevision = authRevision
                consecutiveFailures = 1
            } else {
                consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(MAX_EXPONENT_STEPS)
            }
            lastFailedAtMs = nowMs
        }
    }

    fun clear() {
        synchronized(lock) {
            clearLocked()
        }
    }

    private fun currentDelayMsLocked(): Long {
        val shift = (consecutiveFailures - 1).coerceIn(0, MAX_EXPONENT_STEPS)
        val scaled = baseDelayMs shl shift
        return if (scaled <= 0L || scaled > maxDelayMs) maxDelayMs else scaled
    }

    private fun clearLocked() {
        serverId = null
        authRevision = Long.MIN_VALUE
        lastFailedAtMs = 0L
        consecutiveFailures = 0
    }

    companion object {
        const val DEFAULT_BASE_DELAY_MS = 15_000L
        const val DEFAULT_MAX_DELAY_MS = 60_000L
        private const val MAX_EXPONENT_STEPS = 4
    }
}
