package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import java.util.UUID

internal data class RecommendationListenResult(
    val serverId: ServerId,
    val songId: String,
    val eventId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val earlySkip: Boolean,
    val outcome: String = if (earlySkip) OUTCOME_EARLY_SKIP else OUTCOME_QUALIFIED,
) {
    companion object {
        const val OUTCOME_QUALIFIED = "QUALIFIED"
        const val OUTCOME_COMPLETED = "COMPLETED"
        const val OUTCOME_REPLAY = "REPLAY"
        const val OUTCOME_MID_ABANDON = "MID_ABANDON"
        const val OUTCOME_EARLY_SKIP = "EARLY_SKIP"
    }
}

internal interface RecommendationListenStore {
    suspend fun tokenFor(serverId: ServerId): String?
    suspend fun record(token: String, result: RecommendationListenResult)
}

/** One logical round on the player looper. No network, storage, or scheduling occurs here. */
internal class RecommendationListenTracker(
    private val elapsedMs: () -> Long,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val onResult: (RecommendationListenResult) -> Unit,
) {
    private data class Sample(val positionMs: Long, val elapsedMs: Long, val speed: Double)

    private class Round(val serverId: ServerId, val songId: String, var durationMs: Long) {
        var eventId: String? = null
        var startedAtMs: Long? = null
        var heardMs = 0.0
        var sample: Sample? = null
        var qualifiedEmitted = false
        var completedEmitted = false
        var terminalEmitted = false
    }

    private var round: Round? = null

    fun select(serverId: ServerId, songId: String, durationMs: Long) {
        finish()
        round = Round(serverId, songId, durationMs)
    }

    fun sample(positionMs: Long, playing: Boolean, durationMs: Long, speed: Float, rebase: Boolean = false) {
        val selected = round ?: return
        if (selected.completedEmitted || selected.terminalEmitted) return
        if (durationMs > 0) selected.durationMs = durationMs
        val now = elapsedMs()
        if (!rebase) credit(selected, positionMs, now)
        val canSample = playing && speed.isFinite() && speed > 0
        if (canSample && selected.startedAtMs == null) {
            selected.startedAtMs = wallMs()
            selected.eventId = UUID.randomUUID().toString()
        }
        selected.sample = if (canSample) Sample(positionMs, now, speed.toDouble()) else null
    }

    /** Settle the last continuous sample, then wait for a fresh baseline, without ending the round. */
    fun pause(finalPositionMs: Long? = null) {
        val selected = round ?: return
        finalPositionMs?.let { credit(selected, it, elapsedMs()) }
        selected.sample = null
    }

    fun discontinuity(oldPositionMs: Long, newPositionMs: Long) {
        val selected = round ?: return
        val previous = selected.sample ?: return
        val now = elapsedMs()
        credit(selected, oldPositionMs, now)
        selected.sample = previous.copy(positionMs = newPositionMs, elapsedMs = now)
    }

    fun finish(finalPositionMs: Long? = null, userSkip: Boolean = false, replay: Boolean = false) {
        val selected = round ?: return
        round = null
        if (selected.terminalEmitted) return
        finalPositionMs?.let { accumulate(selected, it, elapsedMs()) }
        if (replay && selected.heardMs >= REPLAY_MIN_HEARD_MS) {
            selected.qualifiedEmitted = true
            selected.completedEmitted = true
            selected.terminalEmitted = true
            emit(selected, RecommendationListenResult.OUTCOME_REPLAY)
            return
        }
        if (meetsCompletedThreshold(selected)) {
            if (!selected.completedEmitted) {
                selected.qualifiedEmitted = true
                selected.completedEmitted = true
                emit(selected, RecommendationListenResult.OUTCOME_COMPLETED)
            }
            return
        }
        if (userSkip && !selected.completedEmitted) {
            val skipLimit = if (selected.durationMs > 0) minOf(15_000.0, selected.durationMs * 0.20) else 15_000.0
            if (!selected.qualifiedEmitted && selected.heardMs >= 1_000.0 && selected.heardMs < skipLimit) {
                selected.terminalEmitted = true
                emit(selected, RecommendationListenResult.OUTCOME_EARLY_SKIP)
                return
            }
            if (selected.durationMs > 0 && selected.heardMs >= skipLimit && selected.heardMs < selected.durationMs * 0.50) {
                selected.terminalEmitted = true
                emit(selected, RecommendationListenResult.OUTCOME_MID_ABANDON)
                return
            }
        }
        if (!selected.qualifiedEmitted && selected.heardMs >= qualifyThreshold(selected)) {
            selected.qualifiedEmitted = true
            emit(selected, RecommendationListenResult.OUTCOME_QUALIFIED)
        }
    }

    private fun accumulate(selected: Round, positionMs: Long, now: Long) {
        if (selected.completedEmitted || selected.terminalEmitted) return
        val previous = selected.sample ?: return
        val movement = positionMs - previous.positionMs
        val elapsed = now - previous.elapsedMs
        if (movement > 0 && elapsed > 0) selected.heardMs += minOf(movement / previous.speed, elapsed.toDouble())
    }

    private fun credit(selected: Round, positionMs: Long, now: Long) {
        if (selected.completedEmitted || selected.terminalEmitted) return
        accumulate(selected, positionMs, now)
        if (meetsCompletedThreshold(selected)) {
            selected.qualifiedEmitted = true
            selected.completedEmitted = true
            emit(selected, RecommendationListenResult.OUTCOME_COMPLETED)
        } else if (!selected.qualifiedEmitted && selected.heardMs >= qualifyThreshold(selected)) {
            selected.qualifiedEmitted = true
            emit(selected, RecommendationListenResult.OUTCOME_QUALIFIED)
        }
    }

    private fun qualifyThreshold(selected: Round): Double =
        if (selected.durationMs > 0) (selected.durationMs / 2.0).coerceIn(1_000.0, 30_000.0) else 30_000.0

    private fun meetsCompletedThreshold(selected: Round): Boolean =
        selected.durationMs > 0 && selected.heardMs >= maxOf(COMPLETED_MIN_HEARD_MS, selected.durationMs * COMPLETED_RATIO)

    private fun emit(selected: Round, outcome: String) {
        val startedAtMs = selected.startedAtMs ?: return
        val eventId = selected.eventId ?: return
        onResult(
            RecommendationListenResult(
                serverId = selected.serverId,
                songId = selected.songId,
                eventId = eventId,
                occurredAtMs = startedAtMs,
                heardMs = selected.heardMs.toLong(),
                earlySkip = outcome == RecommendationListenResult.OUTCOME_EARLY_SKIP,
                outcome = outcome,
            ),
        )
    }

    private companion object {
        const val COMPLETED_MIN_HEARD_MS = 15_000.0
        const val COMPLETED_RATIO = 0.85
        const val REPLAY_MIN_HEARD_MS = 10_000.0
    }
}
