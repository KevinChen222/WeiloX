package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.SongLyricsOffsetProjection
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLyricsCacheRepositoryTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `save, observe, updateUserOffsetMs with clamping, and delete work with server isolation`() = runTest {
        val dao = InMemoryLyricsCacheDao()
        val repository = RoomLyricsCacheRepository(dao)

        assertNull(repository.getCachedLyrics(serverA, "song-1"))
        assertNull(repository.observeCachedLyrics(serverA, "song-1").first())

        val initial = CachedLyricsRecord(
            serverId = serverA,
            songId = "song-1",
            source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
            language = "en",
            displayTitle = "Instant Crush",
            displayArtist = "Daft Punk",
            offsetMs = -100L,
            userOffsetMs = 3_500L, // Should clamp to +2000ms
            isSynced = true,
            formatVersion = 1,
            payloadJson = """{"lines":[{"startTimeMs":12000,"text":"Hello"}]}""",
            cachedAtEpochMs = 1_700_000_000_000L,
        )
        repository.saveCachedLyrics(initial)

        val fetched = repository.getCachedLyrics(serverA, "song-1")
        assertEquals(CachedLyricsRecord.MAX_USER_OFFSET_MS, fetched?.userOffsetMs)
        assertEquals(-100L, fetched?.offsetMs)
        assertEquals(LyricsSource.OPEN_SUBSONIC_STRUCTURED, fetched?.source)
        assertEquals(initial.payloadJson, fetched?.payloadJson)
        assertNull(repository.getCachedLyrics(serverB, "song-1"))

        repository.updateUserOffsetMs(serverA, "song-1", -4_000L)
        val clampedLow = repository.observeCachedLyrics(serverA, "song-1").first()
        assertEquals(CachedLyricsRecord.MIN_USER_OFFSET_MS, clampedLow?.userOffsetMs)
        assertEquals(initial.payloadJson, clampedLow?.payloadJson)

        repository.updateUserOffsetMs(serverA, "song-1", 400L)
        assertEquals(400L, repository.getCachedLyrics(serverA, "song-1")?.userOffsetMs)

        repository.deleteCachedLyrics(serverA, "song-1")
        assertNull(repository.getCachedLyrics(serverA, "song-1"))
    }

    @Test
    fun `unknown source strings safely fall back to LOCAL_CACHE`() {
        val legacyEntity = SongLyricsCacheEntity(
            serverId = "srv-a",
            songId = "song-legacy",
            source = "UNKNOWN_FUTURE_SOURCE",
            language = "ja",
            rawPayload = "{}",
            cachedAtEpochMs = 42L,
            userOffsetMs = 200L,
            formatVersion = 2,
        )
        val record = legacyEntity.toCachedLyricsRecord()
        assertEquals(LyricsSource.LOCAL_CACHE, record.source)
        assertEquals(200L, record.userOffsetMs)
        assertEquals(2, record.formatVersion)
        assertTrue(record.payloadJson == "{}")
    }

    private class InMemoryLyricsCacheDao : LyricsCacheDao {
        private val store = MutableStateFlow<Map<Pair<String, String>, SongLyricsCacheEntity>>(emptyMap())

        override suspend fun upsert(entry: SongLyricsCacheEntity) {
            store.value = store.value + ((entry.serverId to entry.songId) to entry)
        }

        override suspend fun getBySongId(serverId: String, songId: String): SongLyricsCacheEntity? =
            store.value[serverId to songId]

        override fun observeBySongId(serverId: String, songId: String): Flow<SongLyricsCacheEntity?> =
            store.map { it[serverId to songId] }

        override fun observeNonZeroUserOffsets(serverId: String): Flow<List<SongLyricsOffsetProjection>> =
            store.map { map ->
                map.values
                    .filter { it.serverId == serverId && it.userOffsetMs != 0L }
                    .map { SongLyricsOffsetProjection(songId = it.songId, userOffsetMs = it.userOffsetMs) }
            }

        override suspend fun updateUserOffsetMs(serverId: String, songId: String, userOffsetMs: Long): Int {
            val key = serverId to songId
            val current = store.value[key] ?: return 0
            store.value = store.value + (key to current.copy(userOffsetMs = userOffsetMs))
            return 1
        }

        override suspend fun deleteBySongId(serverId: String, songId: String) {
            store.value = store.value - (serverId to songId)
        }

        override suspend fun deleteByServer(serverId: String) {
            store.value = store.value.filterKeys { it.first != serverId }
        }
    }
}
