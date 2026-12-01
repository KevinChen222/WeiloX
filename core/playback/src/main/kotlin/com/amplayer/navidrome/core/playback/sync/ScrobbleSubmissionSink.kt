package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId

/** Accepts one qualified play. The implementation owns delivery, persistence and retries. */
fun interface ScrobbleSubmissionSink {
    /** Returns after acceptance. Recoverable storage failures must be retried without losing the tuple. */
    suspend fun submit(serverId: ServerId, songId: String, playedAtEpochMs: Long)
}
