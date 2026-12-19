package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.entity.ListeningHistoryEntity
import com.amplayer.navidrome.core.database.mapper.assemblePlaybackQueueSnapshot
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.mapper.toItemEntities
import com.amplayer.navidrome.core.database.mapper.toStateEntity
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomPlaybackPersistenceRepository @Inject constructor(
    private val database: AmPlayerDatabase,
) : PlaybackPersistenceRepository {

    private val songDao = database.songDao()
    private val playbackDao = database.playbackPersistenceDao()

    override suspend fun saveQueueSnapshot(
        serverId: ServerId,
        snapshot: PlaybackQueueSnapshot,
    ) {
        val nowMs = System.currentTimeMillis()
        val uniqueSongs = snapshot.items
            .asSequence()
            .map { item ->
                if (item.song.serverId == serverId) item.song else item.song.copy(serverId = serverId)
            }
            .distinctBy { it.id }
            .toList()

        val stateEntity = snapshot.toStateEntity(
            serverId = serverId,
            updatedAtEpochMs = nowMs,
        )
        val itemEntities = snapshot.toItemEntities(serverId = serverId)

        database.withTransaction {
            if (uniqueSongs.isNotEmpty()) {
                songDao.insertMissingSongsWithRefs(
                    serverId = serverId.value,
                    songs = uniqueSongs.map { it.toEntity() },
                    artistRefs = uniqueSongs.flatMap { it.toArtistCrossRefs() },
                    genreRefs = uniqueSongs.flatMap { it.toGenreCrossRefs() },
                )
            }
            playbackDao.upsertQueueState(stateEntity)
            playbackDao.deleteQueueItemsByServer(serverId.value)
            if (itemEntities.isNotEmpty()) {
                playbackDao.upsertQueueItems(itemEntities)
            }
        }
    }

    override suspend fun updatePlaybackPosition(
        serverId: ServerId,
        currentIndex: Int,
        positionMs: Long,
    ) {
        playbackDao.updatePlaybackPosition(
            serverId = serverId.value,
            currentIndex = currentIndex.coerceAtLeast(-1),
            positionMs = positionMs.coerceAtLeast(0L),
            updatedAtEpochMs = System.currentTimeMillis(),
        )
    }

    override suspend fun loadQueueSnapshot(
        serverId: ServerId,
    ): PlaybackQueueSnapshot? = database.withTransaction {
        val state = playbackDao.getQueueState(serverId.value) ?: return@withTransaction null
        val itemEntities = playbackDao.getQueueItems(serverId.value)
        if (itemEntities.isEmpty()) {
            return@withTransaction assemblePlaybackQueueSnapshot(
                state = state,
                itemEntities = emptyList(),
                songsById = emptyMap(),
            )
        }

        val songsById = LinkedHashMap<String, Song>(itemEntities.size)
        itemEntities
            .map { it.songId }
            .distinct()
            .chunked(SQLITE_BIND_CHUNK_SIZE)
            .forEach { chunk ->
                songDao.getSongsByIds(serverId = serverId.value, songIds = chunk)
                    .forEach { relation ->
                        val domain = relation.toDomain()
                        songsById[domain.id] = domain
                    }
            }

        assemblePlaybackQueueSnapshot(
            state = state,
            itemEntities = itemEntities,
            songsById = songsById,
        )
    }

    override suspend fun recordPlayHistory(
        song: Song,
        playedAtEpochMs: Long,
        durationPlayedMs: Long,
    ) {
        database.withTransaction {
            songDao.insertMissingSongsWithRefs(
                serverId = song.serverId.value,
                songs = listOf(song.toEntity()),
                artistRefs = song.toArtistCrossRefs(),
                genreRefs = song.toGenreCrossRefs(),
            )
            playbackDao.insertHistoryEntry(
                ListeningHistoryEntity(
                    serverId = song.serverId.value,
                    songId = song.id,
                    playedAtEpochMs = playedAtEpochMs,
                    durationPlayedMs = durationPlayedMs.coerceAtLeast(0L),
                ),
            )
        }
    }

    override fun observeRecentHistory(
        serverId: ServerId,
        limit: Int,
    ): Flow<ImmutableList<Song>> = playbackDao.observeRecentHistory(
        serverId = serverId.value,
        limit = limit.coerceAtLeast(1),
    ).distinctUntilChanged().map { relations ->
        relations.map { it.toDomain() }.toImmutableList()
    }

    override suspend fun setSongStarredLocal(
        serverId: ServerId,
        songId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        songDao.setSongStarred(
            serverId = serverId.value,
            songId = songId,
            isStarred = isStarred,
            starredAtEpochMs = if (isStarred) starredAtEpochMs else null,
        )
    }

    override suspend fun ensureSongStubs(songs: List<Song>) {
        if (songs.isEmpty()) return
        val groupedByServer = songs.groupBy { it.serverId }
        database.withTransaction {
            groupedByServer.forEach { (serverId, serverSongs) ->
                val uniqueSongs = serverSongs.distinctBy { it.id }
                songDao.insertMissingSongsWithRefs(
                    serverId = serverId.value,
                    songs = uniqueSongs.map { it.toEntity() },
                    artistRefs = uniqueSongs.flatMap { it.toArtistCrossRefs() },
                    genreRefs = uniqueSongs.flatMap { it.toGenreCrossRefs() },
                )
            }
        }
    }

    override suspend fun setSongStarredLocal(
        song: Song,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        val effectiveStarredAt = if (isStarred) starredAtEpochMs else null
        database.withTransaction {
            songDao.insertMissingSongsWithRefs(
                serverId = song.serverId.value,
                songs = listOf(song.toEntity()),
                artistRefs = song.toArtistCrossRefs(),
                genreRefs = song.toGenreCrossRefs(),
            )
            songDao.setSongStarred(
                serverId = song.serverId.value,
                songId = song.id,
                isStarred = isStarred,
                starredAtEpochMs = effectiveStarredAt,
            )
        }
    }

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}
