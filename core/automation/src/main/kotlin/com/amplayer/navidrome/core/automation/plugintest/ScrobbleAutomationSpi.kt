package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.source.plugin.testing.PLUGIN_TEST_PROTOCOL_VERSION
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestSanitizer
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Strips URLs, credentials, tokens, cookies, and raw payloads from scrobble/playback diagnostics
 * before serialization across ADB or loopback MCP.
 */
object ScrobbleAutomationRedactor {
    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

    fun redactOptional(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val sanitized = PluginTestSanitizer.sanitizeText(trimmed)
        return URL_REGEX.replace(sanitized, "<redacted_url>").take(240)
    }

    fun redactList(items: List<String>): List<String> =
        items.mapNotNull(::redactOptional)
}

@Serializable
data class ScrobbleActiveSessionSummaryDto(
    val hasActiveSession: Boolean = false,
    val serverId: String? = null,
    val accumulatedListenMs: Long = 0L,
    val thresholdMs: Long = 0L,
    val submissionTriggered: Boolean = false,
    val submissionTiming: String? = null,
)

@Serializable
data class ScrobbleServerStatusDto(
    val serverId: String,
    val supportsScrobble: Boolean = false,
    val isAuthenticated: Boolean = true,
    val serverSyncEnabled: Boolean = true,
    val pendingQueueCount: Int = 0,
    val quarantinedCount: Int = 0,
    val deliveredCount: Long = 0L,
    val queuedCount: Long = 0L,
    val quarantinedItemsCount: Long = 0L,
    val lastOutcome: String? = null,
    val lastError: String? = null,
    val lastFailureCode: String? = null,
    val lastFailureEpochMs: Long? = null,
    val isPausedForAuth: Boolean = false,
    val isCoolingDown: Boolean = false,
    val policyTiming: String = "threshold",
    val supportsNowPlaying: Boolean = true,
    val minListenSec: Int = 30,
    val minListenRatio: Double = 0.5,
    val maxBatchSize: Int = 1,
) {
    fun redacted(): ScrobbleServerStatusDto = copy(
        lastOutcome = ScrobbleAutomationRedactor.redactOptional(lastOutcome),
        lastError = ScrobbleAutomationRedactor.redactOptional(lastError),
        lastFailureCode = ScrobbleAutomationRedactor.redactOptional(lastFailureCode),
    )
}

@Serializable
data class ScrobbleStatusToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val globalSyncEnabled: Boolean = true,
    val disabledServerCount: Int = 0,
    val totalPendingCount: Int = 0,
    val totalQuarantinedCount: Int = 0,
    val activeSession: ScrobbleActiveSessionSummaryDto = ScrobbleActiveSessionSummaryDto(),
    val servers: List<ScrobbleServerStatusDto> = emptyList(),
)

@Serializable
data class ScrobbleFlushToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val outcome: String,
    val durationMs: Long = 0L,
    val pendingBefore: Int = 0,
    val pendingAfter: Int = 0,
    val deliveredDelta: Long = 0L,
    val quarantinedDelta: Int = 0,
    val servers: List<ScrobbleServerStatusDto> = emptyList(),
)

@Serializable
data class ScrobbleOutboxClearToolResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val clearedServers: List<String> = emptyList(),
    val clearedPendingCount: Int = 0,
    val clearedQuarantinedCount: Int = 0,
    val totalClearedCount: Int = 0,
    val remainingPendingCount: Int = 0,
    val remainingQuarantinedCount: Int = 0,
)

enum class ScrobbleE2eFinishMode(val wireName: String) {
    NATURAL("natural"),
    SKIP("skip"),
    STOP("stop"),
    NONE("none"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wireName }
        fun fromWireName(raw: String?): ScrobbleE2eFinishMode? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWire::get)
    }
}

data class ScrobbleE2eRequest(
    val requestId: String,
    val pluginId: String? = null,
    val serverId: String? = null,
    val resolvedTrack: PluginTestCachedEntity? = null,
    val songId: String? = null,
    val listenMs: Long? = null,
    val fastSeekBeforeEndMs: Long = DEFAULT_FAST_SEEK_BEFORE_END_MS,
    val finishMode: ScrobbleE2eFinishMode = ScrobbleE2eFinishMode.NATURAL,
    val flushAfterEnd: Boolean = true,
    val requireDelivery: Boolean = true,
    val restorePlaybackContext: Boolean = true,
    val muteDuringTest: Boolean = false,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_FAST_SEEK_BEFORE_END_MS: Long = 2_500L
        const val DEFAULT_TIMEOUT_MS: Long = 30_000L
        const val MAX_TIMEOUT_MS: Long = 120_000L
    }
}

@Serializable
data class ScrobbleE2eOutcome(
    val ok: Boolean,
    val serverId: String? = null,
    val finishMode: String = ScrobbleE2eFinishMode.NATURAL.wireName,
    val playingObserved: Boolean = false,
    val fastSeekPerformed: Boolean = false,
    val trackEndedObserved: Boolean = false,
    val accumulatedListenMs: Long = 0L,
    val thresholdMs: Long = 0L,
    val thresholdReached: Boolean = false,
    val submissionTriggered: Boolean = false,
    val pendingBefore: Int = 0,
    val pendingAfter: Int = 0,
    val queuedDelta: Long = 0L,
    val deliveredBefore: Long = 0L,
    val deliveredAfter: Long = 0L,
    val deliveredDelta: Long = 0L,
    val quarantinedDelta: Int = 0,
    val flushAttempted: Boolean = false,
    val flushOutcome: String? = null,
    val lastOutcome: String? = null,
    val lastError: String? = null,
    val muteApplied: Boolean = false,
    val volumeRestored: Boolean = false,
    val playbackContextRestored: Boolean = false,
    val durationMs: Long = 0L,
    val failedStage: String? = null,
    val rootCauseCategory: PluginTestRootCauseCategory? = null,
    val actual: String? = null,
    val contractChecks: List<PluginTestContractCheck> = emptyList(),
    val verifiableFixHints: List<String> = emptyList(),
) {
    fun redacted(): ScrobbleE2eOutcome = copy(
        lastOutcome = ScrobbleAutomationRedactor.redactOptional(lastOutcome),
        lastError = ScrobbleAutomationRedactor.redactOptional(lastError),
        actual = ScrobbleAutomationRedactor.redactOptional(actual),
        failedStage = ScrobbleAutomationRedactor.redactOptional(failedStage),
        verifiableFixHints = ScrobbleAutomationRedactor.redactList(verifiableFixHints),
        contractChecks = contractChecks.map { check ->
            check.copy(
                expected = ScrobbleAutomationRedactor.redactOptional(check.expected).orEmpty(),
                actual = ScrobbleAutomationRedactor.redactOptional(check.actual).orEmpty(),
                message = ScrobbleAutomationRedactor.redactOptional(check.message),
            )
        },
    )
}

@Serializable
data class ScrobbleE2eToolResponse(
    val ok: Boolean,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val outcome: ScrobbleE2eOutcome,
)

/**
 * Narrow SPI bound via `@BindsOptionalOf` in `:core:automation` and implemented by `:app` to
 * inspect redacted scrobble status, flush outbox entries, clear outbox hygiene state, and drive
 * real accelerated playback-to-scrobble E2E runs.
 */
interface ScrobbleAutomationSpi {
    suspend fun getStatus(serverIdFilter: String? = null): ScrobbleStatusToolResponse

    suspend fun flush(
        serverIdFilter: String? = null,
        timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS,
    ): ScrobbleFlushToolResponse

    suspend fun clearOutbox(
        serverIdFilter: String? = null,
        includePending: Boolean = true,
        includeQuarantined: Boolean = true,
    ): ScrobbleOutboxClearToolResponse

    suspend fun runScrobbleE2e(request: ScrobbleE2eRequest): ScrobbleE2eOutcome

    companion object {
        const val DEFAULT_FLUSH_TIMEOUT_MS: Long = 15_000L
    }
}

enum class PlaybackControlAction(val wireName: String) {
    PLAY_TRACK("play_track"),
    PAUSE("pause"),
    RESUME("resume"),
    SEEK_MS("seek_ms"),
    NEXT("next"),
    PREVIOUS("previous"),
    STOP("stop"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wireName }
        fun fromWireName(raw: String?): PlaybackControlAction? =
            raw?.trim()?.lowercase(Locale.ROOT)?.let(byWire::get)
    }
}

data class PlaybackControlRequest(
    val requestId: String,
    val action: PlaybackControlAction,
    val pluginId: String? = null,
    val serverId: String? = null,
    val songId: String? = null,
    val resolvedTrack: PluginTestCachedEntity? = null,
    val positionMs: Long? = null,
    val muteDuringTest: Boolean = false,
    val waitForStateMs: Long = DEFAULT_WAIT_MS,
) {
    companion object {
        const val DEFAULT_WAIT_MS: Long = 3_000L
        const val DEFAULT_PLAY_TRACK_WAIT_MS: Long = 5_000L
        const val MAX_WAIT_MS: Long = 30_000L
    }
}

@Serializable
data class PlaybackControlToolResponse(
    val ok: Boolean,
    val protocolVersion: Int = PLUGIN_TEST_PROTOCOL_VERSION,
    val requestId: String,
    val action: String,
    val transitionObserved: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasQueue: Boolean = false,
    val queueSize: Int = 0,
    val currentQueueIndex: Int = -1,
    val currentServerId: String? = null,
    val currentSongId: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackErrorCode: String? = null,
    val muteApplied: Boolean = false,
    val volumeRestored: Boolean = false,
    val durationMsElapsed: Long = 0L,
    val message: String? = null,
) {
    fun redacted(): PlaybackControlToolResponse = copy(
        playbackErrorCode = ScrobbleAutomationRedactor.redactOptional(playbackErrorCode),
        message = ScrobbleAutomationRedactor.redactOptional(message),
    )
}

/**
 * Narrow SPI bound via `@BindsOptionalOf` in `:core:automation` and implemented by `:app` to
 * execute standalone playback transport controls with optional `NonCancellable` mute guarding.
 */
interface PlaybackControlSpi {
    suspend fun executeControl(request: PlaybackControlRequest): PlaybackControlToolResponse
}
