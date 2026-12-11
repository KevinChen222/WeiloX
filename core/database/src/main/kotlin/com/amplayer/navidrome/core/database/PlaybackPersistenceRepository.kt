package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow

/**
 * Room-backed persistence contract for playback queue recovery (M2.8), local listening history,
 * and optimistic local favorite state updates (M2.12).
 */
interface PlaybackPersistenceRepository {

    suspend fun saveQueueSnapshot(
        serverId: ServerId,
        snapshot: PlaybackQueueSnapshot,
    )

    suspend fun updatePlaybackPosition(
        serverId: ServerId,
        currentIndex: Int,
        positionMs: Long,
    )

    suspend fun loadQueueSnapshot(
        serverId: ServerId,
    ): PlaybackQueueSnapshot?

    suspend fun recordPlayHistory(
        song: Song,
        playedAtEpochMs: Long,
        durationPlayedMs: Long = 0L,
    )

    fun observeRecentHistory(
        serverId: ServerId,
        limit: Int = 50,
    ): Flow<ImmutableList<Song>>

    suspend fun setSongStarredLocal(
        serverId: ServerId,
        songId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long? = null,
    )

    /**
     * Persists missing on-demand song stubs (including artist/genre cross-refs and
     * `sourcePayloadJson`) without overwriting existing catalog rows or favorite flags.
     */
    suspend fun ensureSongStubs(songs: List<Song>) {}

    suspend fun ensureSongStub(song: Song) = ensureSongStubs(listOf(song))

    /**
     * Atomically inserts a missing song stub (preserving `sourcePayloadJson`) before updating its
     * local favorite flag so on-demand plugin/cloud tracks can be starred safely.
     */
    suspend fun setSongStarredLocal(
        song: Song,
        isStarred: Boolean,
        starredAtEpochMs: Long? = null,
    ) {
        ensureSongStub(song)
        setSongStarredLocal(
            serverId = song.serverId,
            songId = song.id,
            isStarred = isStarred,
            starredAtEpochMs = starredAtEpochMs,
        )
    }
}
