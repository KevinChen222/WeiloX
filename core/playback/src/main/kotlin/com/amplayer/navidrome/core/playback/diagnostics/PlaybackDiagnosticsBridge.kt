package com.amplayer.navidrome.core.playback.diagnostics

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackFailure
import com.amplayer.navidrome.core.playback.stream.classifyPlaybackPluginErrorCode
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary

/**
 * Immutable playback diagnostic snapshot extracted from [PlaybackUiState],
 * [PlaybackAudioTelemetry], and [PluginDiagnosticFailureSummary].
 */
data class PlaybackDiagnosticSnapshot(
    val queueItemId: String? = null,
    val queueIndex: Int = -1,
    val queueSize: Int = 0,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val decoderMode: String? = null,
    val xRunCount: Int? = null,
    val resolvedQualityTier: String? = null,
    val errorCode: String? = null,
    val playPauseFadePhase: String? = null,
    val lastPlayPauseFadeEvent: String? = null,
    val lastPlayPauseFadeDurationMs: Int? = null,
    val lastPlayPauseFadeReason: String? = null,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Lock-free diagnostics bridge for playback queue, audio telemetry, and failure classification.
 *
 * Every recording method checks [DiagnosticsGate.BIT_PLAYBACK] on its first line so inactive
 * paths incur zero allocations, zero locks, and zero callbacks.
 */
object PlaybackDiagnosticsBridge {

    @Volatile
    private var latestSnapshot: PlaybackDiagnosticSnapshot = PlaybackDiagnosticSnapshot()

    @Volatile
    private var lastFailureErrorCode: String? = null

    /**
     * Purely extracts a [PlaybackDiagnosticSnapshot] from [state] and an optional [failureSummary].
     */
    fun extractSnapshot(
        state: PlaybackUiState,
        failureSummary: PluginDiagnosticFailureSummary? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ): PlaybackDiagnosticSnapshot {
        val queue = state.queueSnapshot
        val telemetry = state.audioTelemetry
        val resolvedErrorCode = resolveErrorCode(state = state, failureSummary = failureSummary)
        return PlaybackDiagnosticSnapshot(
            queueItemId = queue.currentItem?.queueItemId ?: telemetry?.queueItemId,
            queueIndex = queue.currentIndex,
            queueSize = queue.items.size,
            isPlaying = state.isPlaying,
            isBuffering = state.isBuffering,
            decoderMode = telemetry?.decoderMode?.name,
            xRunCount = telemetry?.xRunCount,
            resolvedQualityTier = telemetry?.resolvedQualityTier?.name,
            errorCode = resolvedErrorCode,
            updatedMonoNanos = nowMonoNanos,
        )
    }

    /**
     * Records a live [PlaybackUiState] snapshot when [DiagnosticsGate.BIT_PLAYBACK] is active.
     */
    fun recordState(
        state: PlaybackUiState,
        failureSummary: PluginDiagnosticFailureSummary? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        if (state.errorMessage == null && state.errorPluginCode == null && failureSummary == null) {
            lastFailureErrorCode = null
        }
        latestSnapshot = extractSnapshot(
            state = state,
            failureSummary = failureSummary,
            nowMonoNanos = nowMonoNanos,
        )
    }

    /**
     * Records an incremental [PlaybackAudioTelemetry] update onto the active diagnostic snapshot.
     */
    fun recordTelemetry(
        telemetry: PlaybackAudioTelemetry,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        val current = latestSnapshot
        latestSnapshot = current.copy(
            queueItemId = telemetry.queueItemId,
            decoderMode = telemetry.decoderMode?.name ?: current.decoderMode,
            xRunCount = telemetry.xRunCount ?: current.xRunCount,
            resolvedQualityTier = telemetry.resolvedQualityTier?.name ?: current.resolvedQualityTier,
            updatedMonoNanos = nowMonoNanos,
        )
    }

    /**
     * Records a classified failure summary from `PlaybackFailureDiagnostics`.
     */
    fun recordFailureSummary(
        summary: PluginDiagnosticFailureSummary,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        val code = summary.media3ErrorCodeName?.takeIf { it.isNotBlank() }
            ?: summary.failureKind.takeIf { it.isNotBlank() }
        recordFailureCode(errorCode = code, nowMonoNanos = nowMonoNanos)
    }

    /**
     * Classifies and records a raw playback [Throwable] using `PlaybackFailureDiagnostics`.
     */
    @OptIn(UnstableApi::class)
    fun recordFailureThrowable(
        error: Throwable,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        val pluginCode = classifyPlaybackPluginErrorCode(error)?.name
        val media3Code = (error as? PlaybackException)?.errorCode
            ?: (error as? DataSourceException)?.reason
        val media3Name = media3Code?.let(PlaybackException::getErrorCodeName)
        val kindName = classifyPlaybackFailure(error).name
        val resolved = pluginCode ?: media3Name ?: kindName
        recordFailureCode(errorCode = resolved, nowMonoNanos = nowMonoNanos)
    }

    /**
     * Records an explicit failure error code string when [DiagnosticsGate.BIT_PLAYBACK] is active.
     */
    fun recordFailureCode(
        errorCode: String?,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        lastFailureErrorCode = errorCode
        latestSnapshot = latestSnapshot.copy(
            errorCode = errorCode,
            updatedMonoNanos = nowMonoNanos,
        )
    }

    /**
     * Records a sanitized play/pause fade transition event when [DiagnosticsGate.BIT_PLAYBACK] is active.
     */
    fun recordPlayPauseFade(
        phase: String,
        event: String,
        durationMs: Int,
        reason: String,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        latestSnapshot = latestSnapshot.copy(
            playPauseFadePhase = phase,
            lastPlayPauseFadeEvent = event,
            lastPlayPauseFadeDurationMs = durationMs,
            lastPlayPauseFadeReason = reason,
            updatedMonoNanos = nowMonoNanos,
        )
    }

    fun snapshot(): PlaybackDiagnosticSnapshot = latestSnapshot

    fun reset() {
        lastFailureErrorCode = null
        latestSnapshot = PlaybackDiagnosticSnapshot()
    }

    private fun resolveErrorCode(
        state: PlaybackUiState,
        failureSummary: PluginDiagnosticFailureSummary?,
    ): String? {
        state.errorPluginCode?.name?.let { return it }
        failureSummary?.media3ErrorCodeName?.takeIf { it.isNotBlank() }?.let { return it }
        failureSummary?.failureKind?.takeIf { it.isNotBlank() }?.let { return it }
        if (state.errorMessage != null) {
            return lastFailureErrorCode ?: "PLAYBACK_ERROR"
        }
        return null
    }
}
