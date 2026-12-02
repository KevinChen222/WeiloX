package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomLyricsCacheRepository internal constructor(
    private val lyricsCacheDao: LyricsCacheDao,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : LyricsCacheRepository {

    @Inject
    constructor(
        lyricsCacheDao: LyricsCacheDao,
    ) : this(
        lyricsCacheDao = lyricsCacheDao,
        clockMs = System::currentTimeMillis,
    )

    override fun observeCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): Flow<CachedLyricsRecord?> = lyricsCacheDao
        .observeBySongId(serverId = serverId.value, songId = songId)
        .map { entity -> entity?.toCachedLyricsRecord() }

    override suspend fun getCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): CachedLyricsRecord? = lyricsCacheDao
        .getBySongId(serverId = serverId.value, songId = songId)
        ?.toCachedLyricsRecord()

    override suspend fun saveCachedLyrics(record: CachedLyricsRecord) {
        lyricsCacheDao.upsert(record.toEntity())
    }

    override suspend fun updateUserOffsetMs(
        serverId: ServerId,
        songId: String,
        userOffsetMs: Long,
    ) {
        lyricsCacheDao.setUserOffsetMs(
            serverId = serverId.value,
            songId = songId,
            userOffsetMs = userOffsetMs,
            nowEpochMs = clockMs(),
        )
    }

    override suspend fun adjustUserOffsetMs(
        serverId: ServerId,
        songId: String,
        deltaMs: Long,
    ): Long = lyricsCacheDao.adjustUserOffsetMs(
        serverId = serverId.value,
        songId = songId,
        deltaMs = deltaMs,
        nowEpochMs = clockMs(),
    )

    override suspend fun deleteCachedLyrics(
        serverId: ServerId,
        songId: String,
    ) {
        lyricsCacheDao.deleteBySongId(serverId = serverId.value, songId = songId)
    }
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
