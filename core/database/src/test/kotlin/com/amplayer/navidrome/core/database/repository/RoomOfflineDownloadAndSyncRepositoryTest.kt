package com.amplayer.navidrome.core.database.repository

import androidx.paging.PagingSource
import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.OfflineDownloadDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.dao.SongLyricsOffsetProjection
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.OfflineDownloadEntity
import com.amplayer.navidrome.core.database.entity.PendingScrobbleEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity
import com.amplayer.navidrome.core.database.entity.SongLyricsUserOffsetEntity
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class RoomOfflineDownloadAndSyncRepositoryTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")

    @Test
    fun `offline download store lifecycle, completed ids, and server isolation work as expected`() = runTest {
        val dao = InMemoryOfflineDownloadDao()
        val store = RoomOfflineDownloadStore(dao)

        val recordA1 = OfflineDownloadRecord(
            serverId = serverA,
            songId = "song-1",
            localFilePath = "/files/offline_downloads/srv-a/song-1.flac",
            format = "raw",
            maxBitRateKbps = 0,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = 0L,
            totalBytes = 24_000_000L,
            albumId = "alb-1",
            createdAtEpochMs = 1_000L,
        )
        val recordA2 = OfflineDownloadRecord(
            serverId = serverA,
            songId = "song-2",
            localFilePath = "/files/offline_downloads/srv-a/song-2.opus",
            format = "opus",
            maxBitRateKbps = 192,
            status = DownloadStatus.QUEUED,
            bytesDownloaded = 0L,
            totalBytes = 4_000_000L,
            playlistId = "pl-1",
            createdAtEpochMs = 2_000L,
        )
        val recordB1 = recordA1.copy(
            serverId = serverB,
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = 24_000_000L,
            completedAtEpochMs = 2_500L,
        )

        store.upsert(recordA1)
        store.upsert(recordA2)
        store.upsert(recordB1)

        assertEquals(listOf("song-2", "song-1"), store.observeAll(serverA).first().map { it.songId })
        assertTrue(store.observeCompletedSongIds(serverA).first().isEmpty())
        assertEquals(setOf("song-1"), store.observeCompletedSongIds(serverB).first())

        store.updateProgress(serverA, "song-1", bytesDownloaded = 12_000_000L, totalBytes = 24_000_000L)
        val downloading = store.getDownload(serverA, "song-1")
        assertEquals(DownloadStatus.DOWNLOADING, downloading?.status)
        assertEquals(12_000_000L, downloading?.bytesDownloaded)

        store.markStatus(serverA, "song-2", DownloadStatus.FAILED, errorMessage = "Wi-Fi required")
        val failed = store.getDownload(serverA, "song-2")
        assertEquals(DownloadStatus.FAILED, failed?.status)
        assertEquals("Wi-Fi required", failed?.errorMessage)

        store.markCompleted(
            serverId = serverA,
            songId = "song-1",
            localFilePath = "/files/offline_downloads/srv-a/song-1.flac",
            totalBytes = 24_500_000L,
            completedAtEpochMs = 5_000L,
        )
        val completed = store.getDownload(serverA, "song-1")
        assertEquals(DownloadStatus.COMPLETED, completed?.status)
        assertEquals(24_500_000L, completed?.bytesDownloaded)
        assertEquals(24_500_000L, completed?.totalBytes)
        assertEquals(5_000L, completed?.completedAtEpochMs)
        assertNull(completed?.errorMessage)
        assertEquals(setOf("song-1"), store.observeCompletedSongIds(serverA).first())

        store.delete(serverA, "song-2")
        assertEquals(listOf("song-1"), store.observeAll(serverA).first().map { it.songId })

        store.deleteAll(serverA)
        assertTrue(store.observeAll(serverA).first().isEmpty())
        assertEquals(setOf("song-1"), store.observeCompletedSongIds(serverB).first())
    }

    @Test
    fun `transitional PUBLISHING and DELETING statuses round trip and stay excluded from completed song ids`() = runTest {
        val dao = InMemoryOfflineDownloadDao()
        val store = RoomOfflineDownloadStore(dao)

        val publishing = OfflineDownloadRecord(
            serverId = serverA,
            songId = "song-pub",
            localFilePath = "/files/offline_downloads/srv-a/song-pub.flac",
            status = DownloadStatus.PUBLISHING,
            bytesDownloaded = 5_000L,
            totalBytes = 5_000L,
            createdAtEpochMs = 1_000L,
        )
        val completed = OfflineDownloadRecord(
            serverId = serverA,
            songId = "song-done",
            localFilePath = "/files/offline_downloads/srv-a/song-done.flac",
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = 6_000L,
            totalBytes = 6_000L,
            createdAtEpochMs = 2_000L,
            completedAtEpochMs = 2_500L,
        )

        store.upsert(publishing)
        store.upsert(completed)

        assertEquals(DownloadStatus.PUBLISHING, store.getDownload(serverA, "song-pub")?.status)
        assertEquals(setOf("song-done"), store.observeCompletedSongIds(serverA).first())

        store.markStatus(serverA, "song-done", DownloadStatus.DELETING, errorMessage = "Delete failed")
        val deleting = store.getDownload(serverA, "song-done")
        assertEquals(DownloadStatus.DELETING, deleting?.status)
        assertEquals("Delete failed", deleting?.errorMessage)
        assertTrue(store.observeCompletedSongIds(serverA).first().isEmpty())

        store.markCompleted(
            serverId = serverA,
            songId = "song-pub",
            localFilePath = publishing.localFilePath,
            totalBytes = 5_000L,
            completedAtEpochMs = 3_000L,
        )
        assertEquals(setOf("song-pub"), store.observeCompletedSongIds(serverA).first())
    }

    @Test
    fun `unknown download status safely falls back to FAILED`() {
        val entity = OfflineDownloadEntity(
            serverId = "srv-a",
            songId = "song-x",
            localFilePath = "/tmp/x",
            format = "raw",
            maxBitRateKbps = 0,
            status = "UNKNOWN_STATUS",
            bytesDownloaded = 10L,
            totalBytes = 100L,
            createdAtEpochMs = 1L,
        )
        assertEquals(DownloadStatus.FAILED, entity.toDomain().status)
    }

    @Test
    fun `sync mutation repository manages scrobbles, star mutations, optimistic flags, and lyrics offsets`() = runTest {
        val syncDao = InMemorySyncMutationDao()
        val albumDao = FakeAlbumDao()
        val artistDao = FakeArtistDao()
        val userOffsetDao = InMemorySongLyricsUserOffsetDaoForSync()
        val scrobblePlays = mutableListOf<Triple<String, String, Long>>()
        val songDao = java.lang.reflect.Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, args ->
            when (method.name) {
                "recordScrobblePlay" -> {
                    scrobblePlays += Triple(args[0] as String, args[1] as String, args[2] as Long)
                    Unit
                }
                else -> error("Unexpected SongDao call: ${method.name}")
            }
        } as SongDao
        val repo = RoomSyncMutationRepository(
            syncMutationDao = syncDao,
            albumDao = albumDao,
            artistDao = artistDao,
            userOffsetDao = userOffsetDao,
            songDao = songDao,
        )

        // 1. Scrobbles ordered chronologically with retry and delete
        val sc2 = repo.enqueueScrobble(serverA, "song-late", playedAtEpochMs = 20_000L)
        val sc1 = repo.enqueueScrobble(serverA, "song-early", playedAtEpochMs = 10_000L)
        assertEquals(sc1, repo.enqueueScrobble(serverA, "song-early", playedAtEpochMs = 10_000L))
        repo.enqueueScrobble(serverB, "song-early", playedAtEpochMs = 10_000L)

        val pendingA = repo.getPendingScrobbles(serverA)
        assertEquals(listOf(sc1, sc2), pendingA.map { it.id })
        assertEquals(listOf("song-early", "song-late"), pendingA.map { it.songId })

        // A duplicate does not reset retry state, and a failed old play does not block newer events.
        repo.incrementScrobbleRetry(listOf(sc1))
        assertEquals(sc1, repo.enqueueScrobble(serverA, "song-early", playedAtEpochMs = 10_000L))
        assertEquals(listOf(sc2, sc1), repo.getPendingScrobbles(serverA).map { it.id })
        assertEquals(0, repo.getPendingScrobbles(serverA).first { it.id == sc2 }.retryCount)

        repo.deleteScrobbles(listOf(sc1))
        assertEquals(listOf(sc2), repo.getPendingScrobbles(serverA).map { it.id })
        assertEquals(1, repo.getPendingScrobbles(serverB).size)
        assertEquals(1, repo.countPendingSyncMutations(serverA))
        assertEquals(1, repo.countPendingSyncMutations(serverB))

        // 2. Star mutations ordered by createdAtEpochMs
        val m1 = repo.enqueueStarMutation(serverA, StarTargetType.ALBUM, "alb-1", isStarred = true, createdAtEpochMs = 100L)
        val m2 = repo.enqueueStarMutation(serverA, StarTargetType.ARTIST, "art-1", isStarred = false, createdAtEpochMs = 200L)
        val m3 = repo.enqueueStarMutation(serverA, StarTargetType.SONG, "song-1", isStarred = true, createdAtEpochMs = 150L)
        assertEquals(4, repo.countPendingSyncMutations(serverA))
        assertEquals(1, repo.countPendingSyncMutations(serverB))

        val pendingStars = repo.getPendingStarMutations(serverA)
        assertEquals(listOf(m1, m3, m2), pendingStars.map { it.id })
        assertEquals(
            listOf(StarTargetType.ALBUM, StarTargetType.SONG, StarTargetType.ARTIST),
            pendingStars.map { it.targetType },
        )
        repo.deleteStarMutations(listOf(m1, m3))
        assertEquals(listOf(m2), repo.getPendingStarMutations(serverA).map { it.id })

        // 3. Coalescing uses insertion order even if the wall clock moves backwards.
        val superseded = repo.enqueueStarMutation(serverA, StarTargetType.SONG, "same", true, 1_000L)
        val claimed = repo.enqueueStarMutation(serverA, StarTargetType.SONG, "same", false, 900L)
        val newest = repo.enqueueStarMutation(serverA, StarTargetType.SONG, "same", true, 800L, inFlightId = claimed)
        val otherType = repo.enqueueStarMutation(serverA, StarTargetType.ALBUM, "same", false, 700L)
        val otherServer = repo.enqueueStarMutation(serverB, StarTargetType.SONG, "same", false, 600L)
        assertEquals(setOf(m2, claimed, newest, otherType), repo.getPendingStarMutations(serverA).map { it.id }.toSet())
        assertFalse(syncDao.stars.containsKey(superseded))
        repo.compactStarMutations(serverA)
        assertFalse(syncDao.stars.containsKey(claimed))
        assertEquals(listOf(otherServer), repo.getPendingStarMutations(serverB).map { it.id })
        repo.quarantineStarMutation(newest)
        repo.quarantineScrobble(sc2)
        assertEquals(setOf(m2, otherType), repo.getPendingStarMutations(serverA).map { it.id }.toSet())
        assertTrue(repo.getPendingScrobbles(serverA).isEmpty())
        assertEquals(2, repo.countPendingSyncMutations(serverA))
        assertEquals(2, repo.countPendingSyncMutations(serverB))
        assertEquals("REJECTED:SONG", syncDao.stars[newest]?.targetType)
        assertEquals(-1, syncDao.scrobbles[sc2]?.retryCount)
        assertEquals(sc2, repo.enqueueScrobble(serverA, "song-late", 20_000L))

        // 4. Optimistic local album and artist star updates
        albumDao.seed(AlbumEntity(serverId = serverA.value, id = "alb-1", title = "Discovery", displayArtist = "Daft Punk"))
        artistDao.seed(ArtistEntity(serverId = serverA.value, id = "art-1", name = "Daft Punk"))

        repo.setAlbumStarredLocal(serverA, "alb-1", isStarred = true, starredAtEpochMs = 999L)
        assertTrue(albumDao.get(serverA.value, "alb-1")!!.isStarred)
        assertEquals(999L, albumDao.get(serverA.value, "alb-1")!!.starredAtEpochMs)

        repo.setAlbumStarredLocal(serverA, "alb-1", isStarred = false, starredAtEpochMs = 1234L)
        assertFalse(albumDao.get(serverA.value, "alb-1")!!.isStarred)
        assertNull(albumDao.get(serverA.value, "alb-1")!!.starredAtEpochMs)

        repo.setArtistStarredLocal(serverA, "art-1", isStarred = true, starredAtEpochMs = 888L)
        assertTrue(artistDao.get(serverA.value, "art-1")!!.isStarred)

        // 4b. Optimistic local scrobble play update delegates to SongDao.recordScrobblePlay
        repo.recordScrobblePlayLocal(serverA, "song-1", playedAtEpochMs = 55_000L)
        repo.recordScrobblePlayLocal(serverA, "   ", playedAtEpochMs = 55_000L)
        assertEquals(listOf(Triple(serverA.value, "song-1", 55_000L)), scrobblePlays)
        assertEquals(888L, artistDao.get(serverA.value, "art-1")!!.starredAtEpochMs)

        // 5. Lyrics offsets export & restore via dedicated song_lyrics_user_offsets table with clamping
        userOffsetDao.upsert(
            SongLyricsUserOffsetEntity(
                serverId = serverA.value,
                songId = "song-cached",
                userOffsetMs = 100L,
                updatedAtEpochMs = 100L,
            ),
        )
        repo.restoreLyricsOffsets(
            serverId = serverA,
            offsetsBySongId = mapOf(
                "song-cached" to 5_000L,
                "song-cold" to -350L,
                "song-zero" to 0L,
            ),
        )

        val observedOffsets = repo.observeAllLyricsOffsets(serverA).first()
        assertEquals(
            mapOf(
                "song-cached" to CachedLyricsRecord.MAX_USER_OFFSET_MS,
                "song-cold" to -350L,
            ),
            observedOffsets,
        )
        assertEquals(CachedLyricsRecord.MAX_USER_OFFSET_MS, userOffsetDao.getBySongId(serverA.value, "song-cached")?.userOffsetMs)
        assertEquals(-350L, userOffsetDao.getBySongId(serverA.value, "song-cold")?.userOffsetMs)
        assertNull(userOffsetDao.getBySongId(serverA.value, "song-zero"))

        // 6. Scrobble drafts, finalization dedup, orphan promotion, and cap + TTL pruning
        val draftRecord = com.amplayer.navidrome.core.database.PendingScrobbleRecord(
            serverId = serverA,
            songId = "song-draft",
            playedAtEpochMs = 100_000L,
            playedDurationMs = 35_000L,
            eventType = "ended",
            sessionKey = "song-draft:100000",
            isDraft = true,
        )
        val draftId = repo.enqueueScrobble(draftRecord)
        assertEquals(0, repo.countPendingScrobbles(serverA))
        assertTrue(repo.getPendingScrobbles(serverA).isEmpty())

        // Finalizing the same sessionKey updates in place and marks non-draft (at most one row).
        val finalizedId = repo.enqueueScrobble(
            draftRecord.copy(playedDurationMs = 180_000L, endReason = "completed", isDraft = false),
        )
        assertEquals(draftId, finalizedId)
        assertEquals(1, repo.countPendingScrobbles(serverA))
        assertEquals(180_000L, repo.getPendingScrobbles(serverA).single().playedDurationMs)

        // Second draft survives crash until promoted as orphan.
        repo.enqueueScrobble(
            draftRecord.copy(songId = "song-orphan", playedAtEpochMs = 110_000L, sessionKey = "song-orphan:110000", isDraft = true),
        )
        assertEquals(1, repo.countPendingScrobbles(serverA))
        assertEquals(1, repo.promoteOrphanScrobbleDrafts(activeSessionKeys = setOf("other:1")))
        assertEquals(2, repo.countPendingScrobbles(serverA))

        // TTL + max-entries cap pruning
        repo.enqueueScrobble(serverA, "song-expired", playedAtEpochMs = 1_000L)
        repo.enqueueScrobble(serverA, "song-newest", playedAtEpochMs = 200_000L)
        val pruned = repo.pruneScrobbles(serverA, maxEntries = 2, minTimestampEpochMs = 50_000L)
        assertTrue(pruned >= 2)
        assertEquals(listOf("song-orphan", "song-newest"), repo.getPendingScrobbles(serverA).map { it.songId })
    }

    private class InMemoryOfflineDownloadDao : OfflineDownloadDao {
        private val store = MutableStateFlow<Map<Pair<String, String>, OfflineDownloadEntity>>(emptyMap())

        override fun observeAll(serverId: String): Flow<List<OfflineDownloadEntity>> = store.map { map ->
            map.values
                .filter { it.serverId == serverId }
                .sortedWith(compareByDescending<OfflineDownloadEntity> { it.createdAtEpochMs }.thenBy { it.songId })
        }

        override fun observeSongIdsByStatus(serverId: String, completedStatus: String): Flow<List<String>> =
            store.map { map ->
                map.values
                    .filter { it.serverId == serverId && it.status == completedStatus }
                    .map { it.songId }
            }

        override suspend fun getDownload(serverId: String, songId: String): OfflineDownloadEntity? =
            store.value[serverId to songId]

        override suspend fun upsert(entity: OfflineDownloadEntity) {
            store.value = store.value + ((entity.serverId to entity.songId) to entity)
        }

        override suspend fun updateProgress(
            serverId: String,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: String,
        ) {
            val current = store.value[serverId to songId] ?: return
            store.value = store.value + (
                (serverId to songId) to current.copy(
                    bytesDownloaded = bytesDownloaded,
                    totalBytes = totalBytes,
                    status = status,
                    errorMessage = null,
                )
            )
        }

        override suspend fun markCompleted(
            serverId: String,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedStatus: String,
            completedAtEpochMs: Long,
        ) {
            val current = store.value[serverId to songId] ?: return
            store.value = store.value + (
                (serverId to songId) to current.copy(
                    localFilePath = localFilePath,
                    bytesDownloaded = totalBytes,
                    totalBytes = totalBytes,
                    status = completedStatus,
                    completedAtEpochMs = completedAtEpochMs,
                    errorMessage = null,
                )
            )
        }

        override suspend fun markStatus(
            serverId: String,
            songId: String,
            status: String,
            errorMessage: String?,
        ) {
            val current = store.value[serverId to songId] ?: return
            store.value = store.value + (
                (serverId to songId) to current.copy(
                    status = status,
                    errorMessage = errorMessage,
                )
            )
        }

        override suspend fun delete(serverId: String, songId: String) {
            store.value = store.value - (serverId to songId)
        }

        override suspend fun deleteAllByServer(serverId: String) {
            store.value = store.value.filterKeys { it.first != serverId }
        }
    }

    private class InMemorySyncMutationDao : SyncMutationDao {
        private val scrobbleIdGen = AtomicLong(1L)
        private val starIdGen = AtomicLong(1L)
        val scrobbles = LinkedHashMap<Long, PendingScrobbleEntity>()
        val stars = LinkedHashMap<Long, PendingStarMutationEntity>()

        override suspend fun insertScrobble(entity: PendingScrobbleEntity): Long {
            val id = scrobbleIdGen.getAndIncrement()
            scrobbles[id] = entity.copy(id = id)
            return id
        }

        override suspend fun updateScrobble(entity: PendingScrobbleEntity) {
            if (entity.id in scrobbles) {
                scrobbles[entity.id] = entity
            }
        }

        override suspend fun findPendingScrobbleBySessionKey(serverId: String, sessionKey: String): PendingScrobbleEntity? =
            scrobbles.values
                .filter { it.serverId == serverId && it.sessionKey == sessionKey }
                .minByOrNull { it.id }

        override suspend fun findPendingScrobbleId(serverId: String, songId: String, playedAtEpochMs: Long): Long? =
            scrobbles.values.firstOrNull {
                it.serverId == serverId && it.songId == songId && it.playedAtEpochMs == playedAtEpochMs
            }?.id

        override suspend fun getPendingScrobbles(serverId: String, limit: Int): List<PendingScrobbleEntity> =
            scrobbles.values
                .filter { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }
                .sortedWith(compareBy({ it.retryCount }, { it.playedAtEpochMs }, { it.id }))
                .take(limit)

        override suspend fun countPendingScrobbles(serverId: String): Int =
            scrobbles.values.count { it.serverId == serverId && it.retryCount >= 0 && !it.isDraft }

        override suspend fun countQuarantinedScrobbles(serverId: String): Int =
            scrobbles.values.count { it.serverId == serverId && it.retryCount < 0 }

        override suspend fun listScrobbleServerIds(): List<String> =
            scrobbles.values.map { it.serverId }.distinct()

        override suspend fun deletePendingScrobblesByServer(serverId: String): Int {
            var removed = 0
            val iter = scrobbles.entries.iterator()
            while (iter.hasNext()) {
                val v = iter.next().value
                if (v.serverId == serverId && v.retryCount >= 0) {
                    iter.remove()
                    removed++
                }
            }
            return removed
        }

        override suspend fun deleteQuarantinedScrobblesByServer(serverId: String): Int {
            var removed = 0
            val iter = scrobbles.entries.iterator()
            while (iter.hasNext()) {
                val v = iter.next().value
                if (v.serverId == serverId && v.retryCount < 0) {
                    iter.remove()
                    removed++
                }
            }
            return removed
        }

        override suspend fun deleteScrobbleDraft(serverId: String, sessionKey: String) {
            scrobbles.entries.removeIf {
                it.value.serverId == serverId && it.value.sessionKey == sessionKey && it.value.isDraft
            }
        }

        override suspend fun promoteAllOrphanScrobbleDrafts(): Int {
            var count = 0
            scrobbles.entries.forEach { entry ->
                if (entry.value.isDraft) {
                    entry.setValue(entry.value.copy(isDraft = false))
                    count++
                }
            }
            return count
        }

        override suspend fun promoteOrphanScrobbleDraftsExcluding(activeSessionKeys: List<String>): Int {
            val active = activeSessionKeys.toSet()
            var count = 0
            scrobbles.entries.forEach { entry ->
                val v = entry.value
                if (v.isDraft && (v.sessionKey == null || v.sessionKey !in active)) {
                    entry.setValue(v.copy(isDraft = false))
                    count++
                }
            }
            return count
        }

        override suspend fun deleteExpiredScrobbles(serverId: String, minTimestampEpochMs: Long): Int {
            var removed = 0
            val iter = scrobbles.entries.iterator()
            while (iter.hasNext()) {
                val v = iter.next().value
                if (v.serverId == serverId && !v.isDraft && v.playedAtEpochMs < minTimestampEpochMs) {
                    iter.remove()
                    removed++
                }
            }
            return removed
        }

        override suspend fun deleteExcessOldestScrobbles(serverId: String, keepCount: Int): Int {
            val keepIds = scrobbles.values
                .filter { it.serverId == serverId && !it.isDraft }
                .sortedWith(compareByDescending<PendingScrobbleEntity> { it.playedAtEpochMs }.thenByDescending { it.id })
                .take(keepCount)
                .map { it.id }
                .toSet()
            var removed = 0
            val iter = scrobbles.entries.iterator()
            while (iter.hasNext()) {
                val v = iter.next().value
                if (v.serverId == serverId && !v.isDraft && v.id !in keepIds) {
                    iter.remove()
                    removed++
                }
            }
            return removed
        }

        override suspend fun deleteScrobbles(ids: List<Long>) {
            ids.forEach { scrobbles.remove(it) }
        }

        override suspend fun incrementScrobbleRetry(ids: List<Long>) {
            ids.forEach { id ->
                scrobbles[id]?.let { scrobbles[id] = it.copy(retryCount = it.retryCount + 1) }
            }
        }

        override suspend fun quarantineScrobble(id: Long) {
            scrobbles[id]?.let { scrobbles[id] = it.copy(retryCount = -1) }
        }

        override suspend fun deleteScrobblesByServer(serverId: String) {
            scrobbles.entries.removeIf { it.value.serverId == serverId }
        }

        override suspend fun insertStarMutation(entity: PendingStarMutationEntity): Long {
            val id = starIdGen.getAndIncrement()
            stars[id] = entity.copy(id = id)
            return id
        }

        override suspend fun deleteSupersededStarTarget(serverId: String, targetType: String, targetId: String, inFlightId: Long?) {
            stars.values.removeAll { it.serverId == serverId && it.targetType == targetType && it.targetId == targetId && it.id != inFlightId }
        }

        override suspend fun compactStarMutations(serverId: String) {
            val latest = getPendingStarMutations(serverId, Int.MAX_VALUE)
                .groupBy { it.targetType to it.targetId }.values.map { rows -> rows.maxBy { it.id }.id }.toSet()
            stars.values.removeAll { it.serverId == serverId && it.targetType in activeTypes && it.id !in latest }
        }

        override suspend fun quarantineStarMutation(id: Long) {
            stars[id]?.takeIf { it.targetType in activeTypes }?.let { stars[id] = it.copy(targetType = "REJECTED:${it.targetType}") }
        }

        private val activeTypes = StarTargetType.entries.map { it.name }.toSet()

        override suspend fun getPendingStarMutations(serverId: String, limit: Int): List<PendingStarMutationEntity> =
            stars.values
                .filter { it.serverId == serverId && it.targetType in activeTypes }
                .sortedWith(compareBy<PendingStarMutationEntity> { it.createdAtEpochMs }.thenBy { it.id })
                .take(limit)

        override suspend fun countPendingStarMutations(serverId: String): Int =
            stars.values.count { it.serverId == serverId && it.targetType in activeTypes }

        override suspend fun deleteStarMutations(ids: List<Long>) {
            ids.forEach { stars.remove(it) }
        }

        override suspend fun deleteStarMutationsByServer(serverId: String) {
            stars.entries.removeIf { it.value.serverId == serverId }
        }
    }

    private class FakeAlbumDao : AlbumDao {
        private val albums = LinkedHashMap<Pair<String, String>, AlbumEntity>()

        fun seed(album: AlbumEntity) {
            albums[album.serverId to album.id] = album
        }

        fun get(serverId: String, albumId: String): AlbumEntity? = albums[serverId to albumId]

        override suspend fun setAlbumStarred(
            serverId: String,
            albumId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) {
            val current = albums[serverId to albumId] ?: return
            albums[serverId to albumId] = current.copy(
                isStarred = isStarred,
                starredAtEpochMs = starredAtEpochMs,
            )
        }

        override suspend fun upsertAlbums(albums: List<AlbumEntity>) = Unit
        override suspend fun upsertAlbum(album: AlbumEntity) = Unit
        override suspend fun getCopyrightByIds(
            serverId: String,
            albumIds: List<String>,
        ): List<com.amplayer.navidrome.core.database.dao.AlbumCopyrightRow> =
            albumIds.mapNotNull { id ->
                albums[serverId to id]?.copyright?.let {
                    com.amplayer.navidrome.core.database.dao.AlbumCopyrightRow(id, it)
                }
            }
        override suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity> =
            albumIds.mapNotNull { id -> albums[serverId to id] }
        override suspend fun getExistingListEntryAlbumIds(
            serverId: String,
            listType: String,
            filterKey: String,
            albumIds: List<String>,
        ): List<String> = emptyList()
        override suspend fun deleteArtistCrossRefsForAlbums(serverId: String, albumIds: List<String>) = Unit
        override suspend fun upsertArtistCrossRefs(refs: List<AlbumArtistCrossRef>) = Unit
        override suspend fun upsertListEntries(entries: List<AlbumListEntryEntity>) = Unit
        override suspend fun clearListEntries(serverId: String, listType: String, filterKey: String) = Unit
        override suspend fun deleteAllListEntriesByServer(serverId: String) = Unit
        override fun pagingSourceForList(serverId: String, listType: String, filterKey: String): PagingSource<Int, AlbumWithRelations> =
            error("Not used")
        override fun pagingSourceByReleaseYearDesc(serverId: String, musicFolderId: String?): PagingSource<Int, AlbumWithRelations> =
            error("Not used")
        override fun pagingSourceByReleaseYearAsc(serverId: String, musicFolderId: String?): PagingSource<Int, AlbumWithRelations> =
            error("Not used")
        override suspend fun getAlbumsForList(serverId: String, listType: String, filterKey: String, limit: Int): List<AlbumWithRelations> =
            emptyList()
        override fun observeAlbum(serverId: String, albumId: String): Flow<AlbumWithRelations?> = error("Not used")
        override suspend fun getAlbum(serverId: String, albumId: String): AlbumWithRelations? = null
        override fun observeAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> = error("Not used")
        override suspend fun getAlbumsByArtist(serverId: String, artistId: String): List<AlbumWithRelations> = emptyList()
        override fun observeAppearsOnAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> = error("Not used")
        override suspend fun getAllByServer(serverId: String): List<AlbumEntity> =
            albums.values.filter { it.serverId == serverId }
        override fun observeStarredAlbums(serverId: String): Flow<List<AlbumWithRelations>> = error("Not used")
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = Unit
        override fun observeStarredCountByServer(serverId: String): Flow<Int> =
            kotlinx.coroutines.flow.flowOf(albums.values.count { it.serverId == serverId && it.isStarred })
        override fun observeCountByServer(serverId: String, musicFolderId: String?): Flow<Int> =
            kotlinx.coroutines.flow.flowOf(
                albums.values.count {
                    it.serverId == serverId && (musicFolderId == null || it.musicFolderId == musicFolderId)
                },
            )

        override suspend fun countByServer(serverId: String): Int = 0
        override suspend fun getAlbumGenreCoverSamples(
            serverId: String,
            musicFolderId: String?,
            limit: Int,
        ): List<com.amplayer.navidrome.core.database.dao.AlbumGenreCoverRow> = emptyList()
        override suspend fun getByGenreListCoverSamples(
            serverId: String,
            listType: String,
        ): List<com.amplayer.navidrome.core.database.dao.ByGenreListCoverRow> = emptyList()
        override suspend fun deleteByServer(serverId: String) = Unit
        override suspend fun getTopPickCandidateAlbumIds(
            serverId: String,
            musicFolderId: String?,
            since30dMs: Long,
            dailySeed: Long,
            maxCandidates: Int,
        ): List<String> = emptyList()
        override suspend fun getAlbumsWithRelationsByIds(
            serverId: String,
            albumIds: List<String>,
        ): List<AlbumWithRelations> = emptyList()
        override suspend fun getTopPickSongAggregatesByAlbumIds(
            serverId: String,
            albumIds: List<String>,
        ): List<com.amplayer.navidrome.core.database.dao.TopPickAlbumSongAggregateRow> = emptyList()
        override suspend fun getTopPickHistoryAggregatesByAlbumIds(
            serverId: String,
            albumIds: List<String>,
            since30dMs: Long,
            since24hMs: Long,
        ): List<com.amplayer.navidrome.core.database.dao.TopPickAlbumHistoryAggregateRow> = emptyList()
    }

    private class FakeArtistDao : ArtistDao {
        private val artists = LinkedHashMap<Pair<String, String>, ArtistEntity>()

        fun seed(artist: ArtistEntity) {
            artists[artist.serverId to artist.id] = artist
        }

        fun get(serverId: String, artistId: String): ArtistEntity? = artists[serverId to artistId]

        override suspend fun setArtistStarred(
            serverId: String,
            artistId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) {
            val current = artists[serverId to artistId] ?: return
            artists[serverId to artistId] = current.copy(
                isStarred = isStarred,
                starredAtEpochMs = starredAtEpochMs,
            )
        }

        override suspend fun upsertArtists(artists: List<ArtistEntity>) = Unit
        override suspend fun upsertArtist(artist: ArtistEntity) = Unit
        override suspend fun getArtist(serverId: String, artistId: String): ArtistEntity? = artists[serverId to artistId]
        override suspend fun getAllByServer(serverId: String): List<ArtistEntity> =
            artists.values.filter { it.serverId == serverId }
        override suspend fun getArtistsByIds(serverId: String, artistIds: List<String>): List<ArtistEntity> =
            artistIds.mapNotNull { artists[serverId to it] }
        override suspend fun getRandomArtists(serverId: String, limit: Int): List<ArtistEntity> =
            artists.values.filter { it.serverId == serverId }.take(limit)
        override suspend fun getAllIdsByServer(serverId: String): List<String> =
            artists.values.filter { it.serverId == serverId }.map { it.id }
        override suspend fun deleteByIds(serverId: String, artistIds: List<String>) {
            artistIds.forEach { artists.remove(serverId to it) }
        }
        override fun observeCountByServer(serverId: String): Flow<Int> =
            kotlinx.coroutines.flow.flowOf(artists.values.count { it.serverId == serverId })
        override fun observeStarredCountByServer(serverId: String): Flow<Int> =
            kotlinx.coroutines.flow.flowOf(artists.values.count { it.serverId == serverId && it.isStarred })
        override fun observeArtists(serverId: String): Flow<List<ArtistEntity>> = error("Not used")
        override fun observeArtist(serverId: String, artistId: String): Flow<ArtistEntity?> = error("Not used")
        override fun observeStarredArtists(serverId: String): Flow<List<ArtistEntity>> = error("Not used")
        override suspend fun clearStarredFlags(serverId: String) = Unit
        override suspend fun deleteByServer(serverId: String) = Unit
    }

    private class InMemorySongLyricsUserOffsetDaoForSync : SongLyricsUserOffsetDao {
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
