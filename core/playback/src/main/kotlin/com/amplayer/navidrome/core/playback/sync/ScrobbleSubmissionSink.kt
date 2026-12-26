package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe set of currently active in-progress `track_end` draft session keys shared between
 * [ScrobbleTracker] and [OfflineSyncDelivery] without introducing a DI cycle.
 */
class ScrobbleActiveDraftsRegistry {
    private val keys = ConcurrentHashMap.newKeySet<String>()

    fun add(sessionKey: String) {
        if (sessionKey.isNotBlank()) keys.add(sessionKey)
    }

    fun remove(sessionKey: String) {
        keys.remove(sessionKey)
    }

    fun snapshot(): Set<String> = keys.toSet()
}

/**
 * Rich scrobble/progress payload emitted by [ScrobbleTracker] to [ScrobbleSubmissionSink].
 */
data class ScrobbleSubmissionEvent(
    val song: Song,
    val playedAtEpochMs: Long,
    val startedAtEpochMs: Long? = playedAtEpochMs,
    val endedAtEpochMs: Long? = null,
    val playedDurationMs: Long? = null,
    val durationMs: Long? = song.durationMs.takeIf { it > 0L },
    val startPositionMs: Long? = null,
    val endPositionMs: Long? = null,
    val playbackSpeed: Float? = null,
    val endReason: ScrobbleEndReason? = null,
    val eventType: ScrobbleEventType = ScrobbleEventType.THRESHOLD,
    val mediaType: ScrobbleMediaType = ScrobbleMediaType.SONG,
    val sourceContext: ScrobbleSourceContext? = null,
    val isOfflinePlayback: Boolean = false,
    val sessionKey: String? = null,
    val isDraft: Boolean = false,
)

/** Accepts one qualified play. The implementation owns delivery, persistence and retries. */
fun interface ScrobbleSubmissionSink {
    /** Returns after acceptance. Recoverable storage failures must be retried without losing the tuple. */
    suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long)

    /** Accepts a rich scrobble submission or podcast progress event. */
    suspend fun submitEvent(event: ScrobbleSubmissionEvent) {
        submit(event.song.serverId, event.song.id, event.playedAtEpochMs)
    }

    /** Persists or refreshes a crash-recoverable local draft for `track_end` scrobble policies. */
    suspend fun upsertDraft(event: ScrobbleSubmissionEvent) = Unit

    /** Deletes an in-progress draft when privacy sync is disabled or a session is cancelled. */
    suspend fun deleteDraft(serverId: ServerId, sessionKey: String) = Unit
}
