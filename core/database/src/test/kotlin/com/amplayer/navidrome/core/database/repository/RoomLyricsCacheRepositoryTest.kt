package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.SongLyricsOffsetProjection
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.SongLyricsUserOffsetEntity
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLyricsCacheRepositoryTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `save, observe, updateUserOffsetMs with clamping, and cache delete preserve user offset`() = runTest {
        val cacheDao = InMemoryLyricsCacheDao()
        val offsetDao = InMemorySongLyricsUserOffsetDao()
        val repository = RoomLyricsCacheRepository(cacheDao, offsetDao)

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
            formatVersion = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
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

        // Clearing cached lyrics payload must retain userOffsetMs in song_lyrics_user_offsets.
        repository.deleteCachedLyrics(serverA, "song-1")
        assertNull(cacheDao.getBySongId(serverA.value, "song-1"))
        val afterClear = repository.getCachedLyrics(serverA, "song-1")
        assertNotNull(afterClear)
        assertEquals(400L, afterClear?.userOffsetMs)
        assertEquals(0, afterClear?.formatVersion)
        assertEquals("", afterClear?.payloadJson)

        // Next re-fetch saving lyrics with default offset 0 still merges preserved +400ms.
        repository.saveCachedLyrics(initial.copy(userOffsetMs = 0L))
        assertEquals(400L, repository.observeCachedLyrics(serverA, "song-1").first()?.userOffsetMs)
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

    @Test
    fun `adjustUserOffsetMs accumulates deltas with clamping and overflow protection`() = runTest {
        val cacheDao = InMemoryLyricsCacheDao()
        val offsetDao = InMemorySongLyricsUserOffsetDao()
        val repository = RoomLyricsCacheRepository(cacheDao, offsetDao, clockMs = { 5_000L })

        repository.saveCachedLyrics(
            CachedLyricsRecord(
                serverId = serverA,
                songId = "song-1",
                source = LyricsSource.OPEN_SUBSONIC_STRUCTURED,
                userOffsetMs = 0L,
                isSynced = true,
                formatVersion = CachedLyricsRecord.CURRENT_FORMAT_VERSION,
                payloadJson = """{"lines":[]}""",
                cachedAtEpochMs = 1_000L,
            ),
        )

        assertEquals(100L, repository.adjustUserOffsetMs(serverA, "song-1", 100L))
        assertEquals(200L, repository.adjustUserOffsetMs(serverA, "song-1", 100L))
        assertEquals(2_000L, repository.adjustUserOffsetMs(serverA, "song-1", 3_000L))
        assertEquals(1_900L, repository.adjustUserOffsetMs(serverA, "song-1", -100L))
        assertEquals(-2_000L, repository.adjustUserOffsetMs(serverA, "song-1", Long.MIN_VALUE))
        assertEquals(-1_900L, repository.adjustUserOffsetMs(serverA, "song-1", 100L))
        assertEquals(2_000L, repository.adjustUserOffsetMs(serverA, "song-1", Long.MAX_VALUE))

        val stored = repository.getCachedLyrics(serverA, "song-1")
        assertEquals(2_000L, stored?.userOffsetMs)
        assertEquals(CachedLyricsRecord.CURRENT_FORMAT_VERSION, stored?.formatVersion)
        assertEquals("""{"lines":[]}""", stored?.payloadJson)
    }

    @Test
    fun `adjustUserOffsetMs and updateUserOffsetMs persist to offset table without inserting placeholder cache rows`() = runTest {
        val cacheDao = InMemoryLyricsCacheDao()
        val offsetDao = InMemorySongLyricsUserOffsetDao()
        val repository = RoomLyricsCacheRepository(cacheDao, offsetDao, clockMs = { 9_000L })

        // Reset or zero delta on a missing row leaves both tables empty.
        repository.updateUserOffsetMs(serverA, "song-missing", 0L)
        assertNull(repository.getCachedLyrics(serverA, "song-missing"))
        assertEquals(0L, repository.adjustUserOffsetMs(serverA, "song-missing", 0L))
        assertNull(repository.getCachedLyrics(serverA, "song-missing"))
        assertNull(cacheDao.getBySongId(serverA.value, "song-missing"))

        // Non-zero adjustment writes to song_lyrics_user_offsets only, never inserting formatVersion=0 into song_lyrics_cache.
        assertEquals(100L, repository.adjustUserOffsetMs(serverA, "song-missing", 100L))
        assertNull(cacheDao.getBySongId(serverA.value, "song-missing"))
        assertEquals(100L, offsetDao.getBySongId(serverA.value, "song-missing")?.userOffsetMs)

        val merged = repository.getCachedLyrics(serverA, "song-missing")
        assertEquals(100L, merged?.userOffsetMs)
        assertEquals(0, merged?.formatVersion)
        assertEquals("", merged?.payloadJson)
        assertEquals(LyricsSource.LOCAL_CACHE, merged?.source)
        assertEquals(9_000L, merged?.cachedAtEpochMs)
        assertNull(repository.getCachedLyrics(serverB, "song-missing"))

        // Resetting back to 0 deletes the offset row so uncached songs return null cleanly.
        assertEquals(200L, repository.adjustUserOffsetMs(serverA, "song-missing", 100L))
        repository.updateUserOffsetMs(serverA, "song-missing", 0L)
        assertNull(offsetDao.getBySongId(serverA.value, "song-missing"))
        assertNull(repository.getCachedLyrics(serverA, "song-missing"))

        // Direct non-zero update on server B stays isolated and never inserts a cache placeholder.
        repository.updateUserOffsetMs(serverB, "song-missing", -300L)
        assertNull(cacheDao.getBySongId(serverB.value, "song-missing"))
        val serverBMerged = repository.getCachedLyrics(serverB, "song-missing")
        assertEquals(-300L, serverBMerged?.userOffsetMs)
        assertEquals(0, serverBMerged?.formatVersion)
        assertEquals("", serverBMerged?.payloadJson)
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

    private class InMemorySongLyricsUserOffsetDao : SongLyricsUserOffsetDao {
        private val store = MutableStateFlow<Map<Pair<String, String>, SongLyricsUserOffsetEntity>>(emptyMap())

        override suspend fun upsert(entry: SongLyricsUserOffsetEntity) {
            store.value = store.value + ((entry.serverId to entry.songId) to entry)
        }

        override suspend fun getBySongId(serverId: String, songId: String): SongLyricsUserOffsetEntity? =
            store.value[serverId to songId]

        override fun observeBySongId(serverId: String, songId: String): Flow<SongLyricsUserOffsetEntity?> =
            store.map { it[serverId to songId] }

        override fun observeNonZeroUserOffsets(serverId: String): Flow<List<SongLyricsOffsetProjection>> =
            store.map { map ->
                map.values
                    .filter { it.serverId == serverId && it.userOffsetMs != 0L }
                    .map { SongLyricsOffsetProjection(songId = it.songId, userOffsetMs = it.userOffsetMs) }
            }

        override suspend fun deleteBySongId(serverId: String, songId: String) {
            store.value = store.value - (serverId to songId)
        }

        override suspend fun deleteByServer(serverId: String) {
            store.value = store.value.filterKeys { it.first != serverId }
        }
    }
}
