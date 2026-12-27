package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Marker exception thrown when a plugin's `scrobble` hook resolves without throwing but explicitly
 * returns `false`, so delivery and now-playing paths treat it as a rejection rather than success.
 */
internal class ScrobbleRejectedFalseException(
    message: String = "Scrobble hook returned false",
) : Exception(message)

/**
 * Redacted active scrobble tracking progress surfaced to L2 diagnostics (zero song titles, IDs,
 * URLs, tokens, or PII).
 */
data class ActiveScrobbleSessionSnapshot(
    val hasActiveSession: Boolean = false,
    val serverId: ServerId? = null,
    val accumulatedListenMs: Long = 0L,
    val thresholdMs: Long = 0L,
    val submissionTriggered: Boolean = false,
    val submissionTiming: String? = null,
)

/**
 * Per-server scrobble sync diagnostic snapshot surfaced to plugin detail UI and ADB diagnostics.
 */
data class ServerScrobbleDiagnosticsSnapshot(
    val serverId: ServerId,
    val lastFailureCode: String? = null,
    val lastFailureMessage: String? = null,
    val lastFailureEpochMs: Long? = null,
    val isPausedForAuth: Boolean = false,
    val isCoolingDown: Boolean = false,
    val cooldownUntilElapsedMs: Long? = null,
    val deliveredItemsCount: Long = 0L,
    val queuedItemsCount: Long = 0L,
    val quarantinedItemsCount: Long = 0L,
    val lastOutcome: String? = null,
)

/**
 * Process-wide scrobble outbox and now-playing diagnostics ledger.
 */
class ScrobbleDiagnostics(
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val write: (String) -> Unit = {},
) {
    constructor(write: (String) -> Unit) : this(epochClockMs = System::currentTimeMillis, write = write)

    private val perServer = ConcurrentHashMap<ServerId, ServerScrobbleDiagnosticsSnapshot>()
    private val _snapshots = MutableStateFlow<Map<ServerId, ServerScrobbleDiagnosticsSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<ServerId, ServerScrobbleDiagnosticsSnapshot>> = _snapshots.asStateFlow()

    @Volatile
    var globalSyncEnabled: Boolean = true
        private set

    @Volatile
    var disabledServerIds: Set<String> = emptySet()
        private set

    fun updateSettingsState(globalEnabled: Boolean, disabledServerIds: Set<String>) {
        this.globalSyncEnabled = globalEnabled
        this.disabledServerIds = disabledServerIds.toSet()
    }

    fun snapshotFor(serverId: ServerId): ServerScrobbleDiagnosticsSnapshot =
        perServer[serverId] ?: ServerScrobbleDiagnosticsSnapshot(serverId = serverId)

    fun allSnapshots(): Map<ServerId, ServerScrobbleDiagnosticsSnapshot> =
        perServer.toMap()

    fun queued(serverId: ServerId? = null) {
        write("outbox_queued items=1")
        if (serverId != null) {
            mutateServer(serverId) { it.copy(queuedItemsCount = it.queuedItemsCount + 1L) }
        }
    }

    fun delivered(batches: Int, items: Int, serverId: ServerId? = null) {
        if (batches > 0) write("outbox_delivered batches=$batches items=$items")
        if (serverId != null && items > 0) {
            recordServerDelivered(serverId, items)
        }
    }

    fun recordServerDelivered(serverId: ServerId, items: Int) {
        if (items <= 0) return
        mutateServer(serverId) {
            it.copy(
                lastFailureCode = null,
                lastFailureMessage = null,
                isPausedForAuth = false,
                isCoolingDown = false,
                cooldownUntilElapsedMs = null,
                deliveredItemsCount = it.deliveredItemsCount + items.toLong(),
                lastOutcome = OUTCOME_OK,
            )
        }
    }

    fun nowPlaying(error: Exception?, serverId: ServerId? = null) {
        write(if (error == null) "now_playing_delivered" else "now_playing_failed ${reason(error)}")
        if (serverId == null) return
        if (error == null) {
            mutateServer(serverId) {
                if (it.lastFailureCode == null) it.copy(lastOutcome = OUTCOME_OK) else it
            }
            return
        }
        val code = classifyErrorCode(error)
        val outcome = classifyOutcome(error)
        mutateServer(serverId) {
            it.copy(
                lastFailureCode = code,
                lastFailureMessage = error.message?.take(160),
                lastFailureEpochMs = epochClockMs(),
                isPausedForAuth = it.isPausedForAuth || isAuthFailure(error),
                isCoolingDown = it.isCoolingDown || isRateLimitFailure(error),
                lastOutcome = outcome,
            )
        }
    }

    fun retained(items: Int, error: Exception, serverId: ServerId? = null) {
        write("outbox_retained batches=1 items=$items ${reason(error)}")
        if (serverId != null) {
            mutateServer(serverId) {
                it.copy(
                    lastFailureCode = classifyErrorCode(error),
                    lastFailureMessage = error.message?.take(160),
                    lastFailureEpochMs = epochClockMs(),
                    lastOutcome = classifyOutcome(error),
                )
            }
        }
    }

    fun paused(
        serverId: ServerId,
        items: Int,
        error: Exception,
        isAuthPause: Boolean,
        cooldownUntilElapsedMs: Long? = null,
    ) {
        write("outbox_retained batches=1 items=$items ${reason(error)}")
        mutateServer(serverId) {
            it.copy(
                lastFailureCode = classifyErrorCode(error),
                lastFailureMessage = error.message?.take(160),
                lastFailureEpochMs = epochClockMs(),
                isPausedForAuth = isAuthPause,
                isCoolingDown = !isAuthPause,
                cooldownUntilElapsedMs = cooldownUntilElapsedMs,
                lastOutcome = classifyOutcome(error),
            )
        }
    }

    fun pausedForUnauthenticated(serverId: ServerId) {
        write("outbox_paused kind=auth category=source_authentication source_code=AUTH_REQUIRED")
        mutateServer(serverId) {
            it.copy(
                lastFailureCode = PluginErrorCode.AUTH_REQUIRED.name,
                lastFailureMessage = "Authentication required",
                lastFailureEpochMs = epochClockMs(),
                isPausedForAuth = true,
                lastOutcome = PluginErrorCode.AUTH_REQUIRED.name,
            )
        }
    }

    fun clearPause(serverId: ServerId) {
        if (!perServer.containsKey(serverId)) return
        mutateServer(serverId) {
            it.copy(
                isPausedForAuth = false,
                isCoolingDown = false,
                cooldownUntilElapsedMs = null,
            )
        }
    }

    fun quarantined(error: Exception, serverId: ServerId? = null) {
        write("outbox_quarantined items=1 ${reason(error)}")
        if (serverId != null) {
            mutateServer(serverId) {
                it.copy(
                    lastFailureCode = classifyErrorCode(error),
                    lastFailureMessage = error.message?.take(160),
                    lastFailureEpochMs = epochClockMs(),
                    quarantinedItemsCount = it.quarantinedItemsCount + 1L,
                    lastOutcome = classifyOutcome(error),
                )
            }
        }
    }

    private fun mutateServer(
        serverId: ServerId,
        transform: (ServerScrobbleDiagnosticsSnapshot) -> ServerScrobbleDiagnosticsSnapshot,
    ) {
        perServer.compute(serverId) { _, existing ->
            transform(existing ?: ServerScrobbleDiagnosticsSnapshot(serverId = serverId))
        }
        _snapshots.value = perServer.toMap()
    }

    private fun isAuthFailure(error: Exception): Boolean =
        error is PluginSourceException &&
            (error.code == PluginErrorCode.AUTH_REQUIRED || error.code == PluginErrorCode.AUTH_EXPIRED)

    private fun isRateLimitFailure(error: Exception): Boolean =
        error is PluginSourceException && error.code == PluginErrorCode.RATE_LIMITED

    private fun classifyOutcome(error: Exception): String = when (error) {
        is ScrobbleRejectedFalseException -> OUTCOME_RETURNED_FALSE
        else -> classifyErrorCode(error)
    }

    private fun classifyErrorCode(error: Exception): String = when (error) {
        is ScrobbleRejectedFalseException -> CODE_SCROBBLE_REJECTED_FALSE
        is PluginSourceException -> error.code.name
        is SSLException -> "TLS_ERROR"
        is InsecureHttpNotAllowedException -> "INSECURE_HTTP"
        is SocketTimeoutException -> "TIMEOUT"
        is UnknownHostException -> "DNS_ERROR"
        is IOException -> "NETWORK_IO"
        else -> "UNEXPECTED"
    }

    private fun reason(error: Exception): String = when (error) {
        is ScrobbleRejectedFalseException -> "category=rejected_false source_code=$CODE_SCROBBLE_REJECTED_FALSE"
        is PluginSourceException -> {
            val category = when (error.code) {
                PluginErrorCode.AUTH_REQUIRED, PluginErrorCode.AUTH_EXPIRED -> "source_authentication"
                PluginErrorCode.RATE_LIMITED -> "rate_limited"
                PluginErrorCode.TIMEOUT -> "timeout"
                PluginErrorCode.NETWORK -> "network_io"
                else -> "source"
            }
            "category=$category source_code=${error.code.name}" +
                (error.httpStatus?.let { " http_status=$it" } ?: "")
        }
        is SSLException -> "category=tls"
        is InsecureHttpNotAllowedException -> "category=insecure_http"
        is SocketTimeoutException -> "category=timeout"
        is UnknownHostException -> "category=dns"
        is IOException -> "category=network_io"
        else -> "category=unexpected"
    }

    companion object {
        const val TAG = "WeiloXScrobble"
        const val CODE_SCROBBLE_REJECTED_FALSE = "SCROBBLE_REJECTED_FALSE"
        const val OUTCOME_OK = "ok"
        const val OUTCOME_RETURNED_FALSE = "returned_false"
    }
}
