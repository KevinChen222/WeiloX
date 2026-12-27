package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Emits strictly redacted scrobble state-machine events into [PluginDiagnosticLogger].
 *
 * Never records track titles, artist/album names, song IDs, URLs, tokens, cookies, or raw
 * exception messages — only structured enum codes, counts, timings, and server identifiers.
 */
internal object ScrobbleDiagnosticLogBridge {

    const val EVENT_THRESHOLD_REACHED: String = "scrobble_threshold_reached"
    const val EVENT_DRAFT_PROMOTED: String = "scrobble_draft_promoted"
    const val EVENT_ENQUEUED: String = "scrobble_enqueued"
    const val EVENT_DELIVERED_OK: String = "scrobble_delivered_ok"
    const val EVENT_RETURNED_FALSE: String = "scrobble_returned_false"
    const val EVENT_BACKOFF: String = "scrobble_backoff"
    const val EVENT_QUARANTINED: String = "scrobble_quarantined"
    const val EVENT_NOW_PLAYING_OK: String = "scrobble_now_playing_ok"
    const val EVENT_NOW_PLAYING_FAILED: String = "scrobble_now_playing_failed"

    fun onThresholdReached(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        timing: ScrobbleSubmissionTiming,
        listenMs: Long,
        thresholdMs: Long,
    ) {
        logger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_THRESHOLD_REACHED,
            message = "timing=${timing.wireKey} listenMs=${listenMs.coerceAtLeast(0L)} thresholdMs=${thresholdMs.coerceAtLeast(0L)}",
        )
    }

    fun onDraftPromoted(
        logger: PluginDiagnosticLogger,
        serverId: ServerId?,
        count: Int,
        reason: String,
        endReason: ScrobbleEndReason? = null,
        listenMs: Long? = null,
    ) {
        val parts = buildList {
            add("count=${count.coerceAtLeast(0)}")
            add("reason=$reason")
            endReason?.let { add("endReason=${it.wireKey}") }
            listenMs?.let { add("listenMs=${it.coerceAtLeast(0L)}") }
        }
        logger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId?.pluginIdOrNull,
            event = EVENT_DRAFT_PROMOTED,
            message = parts.joinToString(" "),
        )
    }

    fun onEnqueued(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        eventType: String?,
        mediaType: String?,
        endReason: String?,
        isOffline: Boolean?,
    ) {
        val parts = buildList {
            add("eventType=${eventType ?: "threshold"}")
            add("mediaType=${mediaType ?: "song"}")
            endReason?.let { add("endReason=$it") }
            isOffline?.let { add("offline=$it") }
        }
        logger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_ENQUEUED,
            message = parts.joinToString(" "),
        )
    }

    fun onDeliveredOk(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        items: Int,
        hasMore: Boolean,
    ) {
        logger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_DELIVERED_OK,
            message = "items=${items.coerceAtLeast(0)} hasMore=$hasMore",
        )
    }

    fun onReturnedFalse(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        phase: String,
        items: Int,
        action: String,
        retryCount: Int? = null,
    ) {
        val parts = buildList {
            add("phase=$phase")
            add("items=${items.coerceAtLeast(0)}")
            add("action=$action")
            retryCount?.let { add("retryCount=${it.coerceAtLeast(0)}") }
        }
        logger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_RETURNED_FALSE,
            message = parts.joinToString(" "),
        )
    }

    fun onBackoff(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        reason: String,
        error: Exception? = null,
        items: Int = 0,
        nextRetryCount: Int? = null,
        cooldownMs: Long? = null,
    ) {
        val parts = buildList {
            add("reason=$reason")
            add("code=${classifySafeCode(error)}")
            httpStatusOf(error)?.let { add("httpStatus=$it") }
            if (items > 0) add("items=$items")
            nextRetryCount?.let { add("nextRetryCount=${it.coerceAtLeast(0)}") }
            cooldownMs?.let { add("cooldownMs=${it.coerceAtLeast(0L)}") }
        }
        logger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_BACKOFF,
            message = parts.joinToString(" "),
        )
    }

    fun onQuarantined(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        reason: String,
        error: Exception,
        retryCount: Int,
    ) {
        val parts = buildList {
            add("reason=$reason")
            add("code=${classifySafeCode(error)}")
            httpStatusOf(error)?.let { add("httpStatus=$it") }
            add("retryCount=${retryCount.coerceAtLeast(0)}")
        }
        logger.log(
            level = PluginLogLevel.ERROR,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_QUARANTINED,
            message = parts.joinToString(" "),
        )
    }

    fun onNowPlayingResult(
        logger: PluginDiagnosticLogger,
        serverId: ServerId,
        error: Exception?,
    ) {
        if (error == null) {
            logger.log(
                level = PluginLogLevel.DEBUG,
                category = PluginLogCategory.PLAYBACK,
                pluginId = serverId.pluginIdOrNull,
                event = EVENT_NOW_PLAYING_OK,
                message = "phase=now_playing ok=true",
            )
            return
        }
        if (error is ScrobbleRejectedFalseException) {
            onReturnedFalse(
                logger = logger,
                serverId = serverId,
                phase = "now_playing",
                items = 1,
                action = "rejected",
            )
            return
        }
        val statusSuffix = httpStatusOf(error)?.let { " httpStatus=$it" }.orEmpty()
        logger.log(
            level = PluginLogLevel.WARN,
            category = PluginLogCategory.PLAYBACK,
            pluginId = serverId.pluginIdOrNull,
            event = EVENT_NOW_PLAYING_FAILED,
            message = "phase=now_playing code=${classifySafeCode(error)}$statusSuffix",
        )
    }

    private fun classifySafeCode(error: Exception?): String = when (error) {
        null -> "AUTH_REQUIRED"
        is ScrobbleRejectedFalseException -> ScrobbleDiagnostics.CODE_SCROBBLE_REJECTED_FALSE
        is PluginSourceException -> error.code.name
        is SSLException -> "TLS_ERROR"
        is InsecureHttpNotAllowedException -> "INSECURE_HTTP"
        is SocketTimeoutException -> "TIMEOUT"
        is UnknownHostException -> "DNS_ERROR"
        is IOException -> "NETWORK_IO"
        else -> "UNEXPECTED"
    }

    private fun httpStatusOf(error: Exception?): Int? = (error as? PluginSourceException)?.httpStatus
}
