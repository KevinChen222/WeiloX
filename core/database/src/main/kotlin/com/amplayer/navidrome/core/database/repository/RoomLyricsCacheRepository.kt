package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.SongLyricsUserOffsetEntity
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomLyricsCacheRepository internal constructor(
    private val lyricsCacheDao: LyricsCacheDao,
    private val userOffsetDao: SongLyricsUserOffsetDao,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block -> block() },
) : LyricsCacheRepository {

    @Inject
    constructor(
        database: AmPlayerDatabase,
        lyricsCacheDao: LyricsCacheDao,
        userOffsetDao: SongLyricsUserOffsetDao,
    ) : this(
        lyricsCacheDao = lyricsCacheDao,
        userOffsetDao = userOffsetDao,
        clockMs = System::currentTimeMillis,
        runInTransaction = { block -> database.withTransaction { block() } },
    )

    override fun observeCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): Flow<CachedLyricsRecord?> = combine(
        lyricsCacheDao.observeBySongId(serverId = serverId.value, songId = songId).distinctUntilChanged(),
        userOffsetDao.observeBySongId(serverId = serverId.value, songId = songId).distinctUntilChanged(),
    ) { cacheEntity, offsetEntity ->
        mergeLyricsAndOffset(
            serverId = serverId,
            songId = songId,
            cacheEntity = cacheEntity,
            offsetEntity = offsetEntity,
        )
    }.distinctUntilChanged()

    override suspend fun getCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): CachedLyricsRecord? = mergeLyricsAndOffset(
        serverId = serverId,
        songId = songId,
        cacheEntity = lyricsCacheDao.getBySongId(serverId = serverId.value, songId = songId),
        offsetEntity = userOffsetDao.getBySongId(serverId = serverId.value, songId = songId),
    )

    override suspend fun saveCachedLyrics(record: CachedLyricsRecord) {
        val clampedInputOffset = CachedLyricsRecord.clampUserOffsetMs(record.userOffsetMs)
        runInTransaction {
            val existingOffset = userOffsetDao.getBySongId(
                serverId = record.serverId.value,
                songId = record.songId,
            )
            if (existingOffset == null && clampedInputOffset != 0L) {
                userOffsetDao.upsert(
                    SongLyricsUserOffsetEntity(
                        serverId = record.serverId.value,
                        songId = record.songId,
                        userOffsetMs = clampedInputOffset,
                        updatedAtEpochMs = clockMs(),
                    ),
                )
            }
            val effectiveOffset = existingOffset?.let { CachedLyricsRecord.clampUserOffsetMs(it.userOffsetMs) }
                ?: clampedInputOffset
            lyricsCacheDao.upsert(record.copy(userOffsetMs = effectiveOffset).toEntity())
        }
    }

    override suspend fun updateUserOffsetMs(
        serverId: ServerId,
        songId: String,
        userOffsetMs: Long,
    ) {
        runInTransaction {
            val clamped = userOffsetDao.setUserOffsetMs(
                serverId = serverId.value,
                songId = songId,
                userOffsetMs = userOffsetMs,
                nowEpochMs = clockMs(),
            )
            // Mirror onto an existing cache row when present without ever inserting a placeholder row.
            lyricsCacheDao.updateUserOffsetMs(
                serverId = serverId.value,
                songId = songId,
                userOffsetMs = clamped,
            )
        }
    }

    override suspend fun adjustUserOffsetMs(
        serverId: ServerId,
        songId: String,
        deltaMs: Long,
    ): Long {
        var clamped = 0L
        runInTransaction {
            clamped = userOffsetDao.adjustUserOffsetMs(
                serverId = serverId.value,
                songId = songId,
                deltaMs = deltaMs,
                nowEpochMs = clockMs(),
            )
            lyricsCacheDao.updateUserOffsetMs(
                serverId = serverId.value,
                songId = songId,
                userOffsetMs = clamped,
            )
        }
        return clamped
    }

    override suspend fun deleteCachedLyrics(
        serverId: ServerId,
        songId: String,
    ) {
        // Only removes volatile cached lyrics payload; user offsets survive in song_lyrics_user_offsets.
        lyricsCacheDao.deleteBySongId(serverId = serverId.value, songId = songId)
    }
}

internal fun mergeLyricsAndOffset(
    serverId: ServerId,
    songId: String,
    cacheEntity: SongLyricsCacheEntity?,
    offsetEntity: SongLyricsUserOffsetEntity?,
): CachedLyricsRecord? {
    val effectiveOffset = CachedLyricsRecord.clampUserOffsetMs(offsetEntity?.userOffsetMs ?: 0L)
    if (cacheEntity != null) {
        return cacheEntity.toCachedLyricsRecord().copy(userOffsetMs = effectiveOffset)
    }
    if (offsetEntity != null && effectiveOffset != 0L) {
        return CachedLyricsRecord(
            serverId = serverId,
            songId = songId,
            source = LyricsSource.LOCAL_CACHE,
            userOffsetMs = effectiveOffset,
            formatVersion = 0,
            payloadJson = "",
            cachedAtEpochMs = offsetEntity.updatedAtEpochMs,
        )
    }
    return null
}

internal fun SongLyricsCacheEntity.toCachedLyricsRecord(): CachedLyricsRecord = CachedLyricsRecord(
    serverId = ServerId(serverId),
    songId = songId,
    source = LyricsSource.entries.firstOrNull { it.name == source } ?: LyricsSource.LOCAL_CACHE,
    language = language,
    displayTitle = displayTitle,
    displayArtist = displayArtist,
    offsetMs = offsetMs,
    userOffsetMs = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs),
    isSynced = isSynced,
    formatVersion = formatVersion,
    payloadJson = rawPayload,
    cachedAtEpochMs = cachedAtEpochMs,
)

internal fun CachedLyricsRecord.toEntity(): SongLyricsCacheEntity = SongLyricsCacheEntity(
    serverId = serverId.value,
    songId = songId,
    source = source.name,
    language = language,
    displayTitle = displayTitle,
    displayArtist = displayArtist,
    offsetMs = offsetMs,
    isSynced = isSynced,
    rawPayload = payloadJson,
    cachedAtEpochMs = cachedAtEpochMs,
    userOffsetMs = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs),
    formatVersion = formatVersion,
)
