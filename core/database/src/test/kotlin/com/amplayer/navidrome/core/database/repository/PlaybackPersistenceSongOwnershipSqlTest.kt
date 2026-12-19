package com.amplayer.navidrome.core.database.repository

import androidx.paging.PagingSource
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.ListeningHistoryEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueItemEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueStateEntity
import com.amplayer.navidrome.core.database.entity.ReplayGainEmbedded
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.database.mapper.assemblePlaybackQueueSnapshot
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.mapper.toItemEntities
import com.amplayer.navidrome.core.database.mapper.toStateEntity
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types

/**
 * JVM SQLite-JDBC contract tests exercising [SongDao.insertMissingSongsWithRefs] against the
 * exported v7 Room schema with foreign keys and FTS4 triggers enabled.
 */
class PlaybackPersistenceSongOwnershipSqlTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")
    private val localServer = ServerId("local:cue-test")

    @Test
    fun `late stale queue snapshot preserves refreshed song metadata, star flag, and cross-refs`() = runTest {
        withV7Database { harness ->
            val staleSong = Song(
                id = "song-1",
                serverId = serverA,
                title = "Original Title",
                displayArtist = "Old Artist",
                artists = persistentListOf(ArtistRef("art-old", "Old Artist")),
                albumArtists = persistentListOf(ArtistRef("art-old", "Old Artist")),
                genres = persistentListOf("Old Genre"),
                playCount = 1L,
                isStarred = false,
                starredAtEpochMs = null,
                composers = persistentListOf("Old Composer"),
            )
            val refreshedSong = staleSong.copy(
                title = "Refreshed Title",
                displayArtist = "New Artist",
                artists = persistentListOf(ArtistRef("art-1", "New Artist"), ArtistRef("art-2", "Featured")),
                albumArtists = persistentListOf(ArtistRef("art-1", "New Artist")),
                genres = persistentListOf("Jazz", "Fusion"),
                playCount = 42L,
                isStarred = true,
                starredAtEpochMs = 9_999L,
                composers = persistentListOf("New Composer"),
            )

            harness.upsertCatalogSongs(serverA, listOf(refreshedSong))
            val staleSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(
                    PlaybackQueueItem("q-0", staleSong, QueueSection.CURRENT, originalIndex = 0, addedAtEpochMs = 100L),
                ),
                currentIndex = 0,
                positionMs = 12_345L,
                repeatMode = RepeatMode.ALL,
            )

            harness.saveQueueSnapshot(serverA, staleSnapshot)

            val stored = checkNotNull(harness.songDao.getSong(serverA.value, "song-1")).toDomain()
            assertEquals("Refreshed Title", stored.title)
            assertTrue(stored.isStarred)
            assertEquals(9_999L, stored.starredAtEpochMs)
            assertEquals(42L, stored.playCount)
            assertEquals(listOf("New Artist", "Featured"), stored.artists.map { it.name })
            assertEquals(listOf("Jazz", "Fusion"), stored.genres)
            assertEquals(listOf("New Composer"), stored.composers)

            val restored = checkNotNull(harness.loadQueueSnapshot(serverA))
            assertEquals(1, restored.items.size)
            assertEquals("q-0", restored.items.single().queueItemId)
            assertEquals(12_345L, restored.positionMs)
            assertEquals(stored, restored.items.single().song)
        }
    }

    @Test
    fun `late stale history write preserves refreshed song metadata and remains queryable`() = runTest {
        withV7Database { harness ->
            val staleSong = Song(
                id = "hist-1",
                serverId = serverA,
                title = "Old History Title",
                displayArtist = "Old",
                artists = persistentListOf(ArtistRef("old-a", "Old")),
                genres = persistentListOf("Pop"),
                isStarred = false,
            )
            val refreshedSong = staleSong.copy(
                title = "Fresh Catalog Title",
                displayArtist = "Fresh",
                artists = persistentListOf(ArtistRef("new-a", "Fresh")),
                genres = persistentListOf("Electronic"),
                isStarred = true,
                starredAtEpochMs = 7_777L,
            )

            harness.upsertCatalogSongs(serverA, listOf(refreshedSong))
            harness.recordPlayHistory(staleSong, playedAtEpochMs = 5_000L, durationPlayedMs = 60_000L)

            val stored = checkNotNull(harness.songDao.getSong(serverA.value, "hist-1")).toDomain()
            assertEquals("Fresh Catalog Title", stored.title)
            assertTrue(stored.isStarred)
            assertEquals(7_777L, stored.starredAtEpochMs)
            assertEquals(listOf("Fresh"), stored.artists.map { it.name })
            assertEquals(listOf("Electronic"), stored.genres)

            val recent = harness.queryRecentHistory(serverA, limit = 10)
            assertEquals(listOf(stored), recent)
        }
    }

    @Test
    fun `missing song is inserted with cross-refs while same song id across servers stays isolated`() = runTest {
        withV7Database { harness ->
            val songServerA = Song(
                id = "shared-id",
                serverId = serverA,
                title = "Server A Fresh",
                displayArtist = "Artist A",
                artists = persistentListOf(ArtistRef("a-1", "Artist A")),
                genres = persistentListOf("Rock"),
                isStarred = true,
                starredAtEpochMs = 1_111L,
            )
            val missingRadioA = Song(
                id = "radio-only",
                serverId = serverA,
                title = "Radio Track",
                displayArtist = "King Crimson",
                artists = persistentListOf(ArtistRef("kc", "King Crimson"), ArtistRef("rf", "Robert Fripp")),
                genres = persistentListOf("Prog", "Art Rock"),
            )
            val songServerB = Song(
                id = "shared-id",
                serverId = serverB,
                title = "Server B Track",
                displayArtist = "Artist B",
                artists = persistentListOf(ArtistRef("b-1", "Artist B")),
                genres = persistentListOf("Ambient"),
                isStarred = false,
            )

            harness.upsertCatalogSongs(serverA, listOf(songServerA))

            harness.saveQueueSnapshot(
                serverA,
                PlaybackQueueSnapshot(
                    items = persistentListOf(
                        PlaybackQueueItem("qa-0", songServerA.copy(title = "Stale A", isStarred = false), QueueSection.CURRENT, 0, 10L),
                        PlaybackQueueItem("qa-1", missingRadioA, QueueSection.AUTOPLAY, 1, 20L),
                    ),
                    currentIndex = 0,
                    positionMs = 5_000L,
                ),
            )
            harness.saveQueueSnapshot(
                serverB,
                PlaybackQueueSnapshot(
                    items = persistentListOf(
                        PlaybackQueueItem("qb-0", songServerB, QueueSection.CURRENT, 0, 30L),
                    ),
                    currentIndex = 0,
                    positionMs = 2_000L,
                ),
            )
            harness.recordPlayHistory(songServerB.copy(title = "Stale B", isStarred = true), playedAtEpochMs = 9_000L, durationPlayedMs = 30_000L)

            val restoredA = checkNotNull(harness.loadQueueSnapshot(serverA))
            assertEquals("Server A Fresh", restoredA.items[0].song.title)
            assertTrue(restoredA.items[0].song.isStarred)
            assertEquals(listOf("Artist A"), restoredA.items[0].song.artists.map { it.name })
            assertEquals("Radio Track", restoredA.items[1].song.title)
            assertEquals(listOf("King Crimson", "Robert Fripp"), restoredA.items[1].song.artists.map { it.name })
            assertEquals(listOf("Prog", "Art Rock"), restoredA.items[1].song.genres)

            val restoredB = checkNotNull(harness.loadQueueSnapshot(serverB))
            assertEquals("Server B Track", restoredB.items.single().song.title)
            assertFalse(restoredB.items.single().song.isStarred)
            assertEquals(listOf("Artist B"), restoredB.items.single().song.artists.map { it.name })
            assertEquals(listOf("Ambient"), restoredB.items.single().song.genres)
            assertEquals(listOf("Server B Track"), harness.queryRecentHistory(serverB, 5).map { it.title })
        }
    }

    @Test
    fun `local CUE tracks keep refreshed catalog metadata and cold-restore clip spans`() = runTest {
        withV7Database { harness ->
            val uri = "content://music/document/primary%3AMusic%2Falbum.flac"
            val span1Fresh = LocalCuePlaybackPath(uri, 0L, 125_500L)
            val span1Stale = LocalCuePlaybackPath(uri, 0L, 120_000L)
            val span2 = LocalCuePlaybackPath(uri, 125_500L, null)

            val refreshedCue1 = Song(
                id = "local-cue:1",
                serverId = localServer,
                title = "Movement I (Remastered)",
                displayArtist = "Soloist",
                artists = persistentListOf(ArtistRef("solo", "Soloist")),
                genres = persistentListOf("Classical"),
                isStarred = true,
                starredAtEpochMs = 4_444L,
                path = span1Fresh.encode(),
            )
            val staleCue1 = refreshedCue1.copy(
                title = "Movement I",
                artists = persistentListOf(),
                genres = persistentListOf(),
                isStarred = false,
                starredAtEpochMs = null,
                path = span1Stale.encode(),
            )
            val uncachedCue2 = Song(
                id = "local-cue:2",
                serverId = localServer,
                title = "Movement II",
                displayArtist = "Soloist",
                artists = persistentListOf(ArtistRef("solo", "Soloist")),
                genres = persistentListOf("Classical"),
                path = span2.encode(),
            )

            harness.upsertCatalogSongs(localServer, listOf(refreshedCue1))
            harness.saveQueueSnapshot(
                localServer,
                PlaybackQueueSnapshot(
                    items = persistentListOf(
                        PlaybackQueueItem("qc-0", staleCue1, QueueSection.CURRENT, 0, 100L),
                        PlaybackQueueItem("qc-1", uncachedCue2, QueueSection.CONTINUATION, 1, 200L),
                    ),
                    currentIndex = 0,
                    positionMs = 43_210L,
                ),
            )
            harness.recordPlayHistory(staleCue1, playedAtEpochMs = 8_000L, durationPlayedMs = 43_210L)

            val restored = checkNotNull(harness.loadQueueSnapshot(localServer))
            assertEquals(43_210L, restored.positionMs)
            assertEquals("Movement I (Remastered)", restored.items[0].song.title)
            assertTrue(restored.items[0].song.isStarred)
            assertEquals(span1Fresh, LocalCuePlaybackPath.decode(restored.items[0].song.path))
            assertEquals(span2, LocalCuePlaybackPath.decode(restored.items[1].song.path))
            assertEquals(listOf("Movement I (Remastered)"), harness.queryRecentHistory(localServer, 5).map { it.title })
        }
    }

    private suspend fun withV7Database(block: suspend (JdbcPlaybackHarness) -> Unit) {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
            connection.installSchemaV7()
            block(JdbcPlaybackHarness(connection))
        }
    }

    private class JdbcPlaybackHarness(private val connection: Connection) {
        val songDao = JdbcSongDao(connection)

        suspend fun upsertCatalogSongs(serverId: ServerId, songs: List<Song>) {
            songDao.upsertSongsWithRefs(
                serverId = serverId.value,
                songs = songs.map { it.toEntity() },
                artistRefs = songs.flatMap { it.toArtistCrossRefs() },
                genreRefs = songs.flatMap { it.toGenreCrossRefs() },
            )
        }

        suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) {
            val uniqueSongs = snapshot.items
                .asSequence()
                .map { item ->
                    if (item.song.serverId == serverId) item.song else item.song.copy(serverId = serverId)
                }
                .distinctBy { it.id }
                .toList()
            inTransaction {
                if (uniqueSongs.isNotEmpty()) {
                    songDao.insertMissingSongsWithRefs(
                        serverId = serverId.value,
                        songs = uniqueSongs.map { it.toEntity() },
                        artistRefs = uniqueSongs.flatMap { it.toArtistCrossRefs() },
                        genreRefs = uniqueSongs.flatMap { it.toGenreCrossRefs() },
                    )
                }
                upsertQueueState(snapshot.toStateEntity(serverId, updatedAtEpochMs = 1_000L))
                deleteQueueItemsByServer(serverId.value)
                upsertQueueItems(snapshot.toItemEntities(serverId))
            }
        }

        suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
            val state = getQueueState(serverId.value) ?: return null
            val items = getQueueItems(serverId.value)
            val songsById = if (items.isEmpty()) {
                emptyMap()
            } else {
                songDao.getSongsByIds(serverId.value, items.map { it.songId }.distinct())
                    .associate { rel -> rel.song.id to rel.toDomain() }
            }
            return assemblePlaybackQueueSnapshot(state, items, songsById)
        }

        suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) {
            inTransaction {
                songDao.insertMissingSongsWithRefs(
                    serverId = song.serverId.value,
                    songs = listOf(song.toEntity()),
                    artistRefs = song.toArtistCrossRefs(),
                    genreRefs = song.toGenreCrossRefs(),
                )
                insertHistory(
                    ListeningHistoryEntity(
                        serverId = song.serverId.value,
                        songId = song.id,
                        playedAtEpochMs = playedAtEpochMs,
                        durationPlayedMs = durationPlayedMs.coerceAtLeast(0L),
                    ),
                )
            }
        }

        suspend fun queryRecentHistory(serverId: ServerId, limit: Int): List<Song> {
            val ids = connection.prepareStatement(
                """
                SELECT songs.id FROM songs
                INNER JOIN listening_history AS h
                    ON songs.serverId = h.serverId AND songs.id = h.songId
                WHERE h.serverId = ?
                ORDER BY h.playedAtEpochMs DESC, h.id DESC
                LIMIT ?
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, serverId.value)
                stmt.setInt(2, limit)
                stmt.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.getString(1)) }
                }
            }
            if (ids.isEmpty()) return emptyList()
            val byId = songDao.getSongsByIds(serverId.value, ids.distinct()).associate { it.song.id to it.toDomain() }
            return ids.mapNotNull { byId[it] }
        }

        private suspend fun inTransaction(block: suspend () -> Unit) {
            connection.autoCommit = false
            try {
                block()
                connection.commit()
            } catch (t: Throwable) {
                connection.rollback()
                throw t
            } finally {
                connection.autoCommit = true
            }
        }

        private fun upsertQueueState(state: PlaybackQueueStateEntity) {
            connection.prepareStatement(
                """
                INSERT INTO playback_queue_state (
                    serverId, currentIndex, positionMs, repeatMode, isShuffleEnabled, isAutoplayEnabled,
                    sourceTitle, sourceType, sourceId, updatedAtEpochMs
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(serverId) DO UPDATE SET
                    currentIndex = excluded.currentIndex,
                    positionMs = excluded.positionMs,
                    repeatMode = excluded.repeatMode,
                    isShuffleEnabled = excluded.isShuffleEnabled,
                    isAutoplayEnabled = excluded.isAutoplayEnabled,
                    sourceTitle = excluded.sourceTitle,
                    sourceType = excluded.sourceType,
                    sourceId = excluded.sourceId,
                    updatedAtEpochMs = excluded.updatedAtEpochMs
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, state.serverId)
                stmt.setInt(2, state.currentIndex)
                stmt.setLong(3, state.positionMs)
                stmt.setString(4, state.repeatMode)
                stmt.setInt(5, if (state.isShuffleEnabled) 1 else 0)
                stmt.setInt(6, if (state.isAutoplayEnabled) 1 else 0)
                stmt.setNullableString(7, state.sourceTitle)
                stmt.setNullableString(8, state.sourceType)
                stmt.setNullableString(9, state.sourceId)
                stmt.setLong(10, state.updatedAtEpochMs)
                stmt.executeUpdate()
            }
        }

        private fun deleteQueueItemsByServer(serverId: String) {
            connection.prepareStatement("DELETE FROM playback_queue_items WHERE serverId = ?").use { stmt ->
                stmt.setString(1, serverId)
                stmt.executeUpdate()
            }
        }

        private fun upsertQueueItems(items: List<PlaybackQueueItemEntity>) {
            for (item in items) {
                connection.prepareStatement(
                    """
                    INSERT INTO playback_queue_items (
                        serverId, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(serverId, orderIndex) DO UPDATE SET
                        queueItemId = excluded.queueItemId,
                        originalIndex = excluded.originalIndex,
                        section = excluded.section,
                        songId = excluded.songId,
                        addedAtEpochMs = excluded.addedAtEpochMs
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, item.serverId)
                    stmt.setInt(2, item.orderIndex)
                    stmt.setString(3, item.queueItemId)
                    stmt.setInt(4, item.originalIndex)
                    stmt.setString(5, item.section)
                    stmt.setString(6, item.songId)
                    stmt.setLong(7, item.addedAtEpochMs)
                    stmt.executeUpdate()
                }
            }
        }

        private fun getQueueState(serverId: String): PlaybackQueueStateEntity? =
            connection.prepareStatement("SELECT * FROM playback_queue_state WHERE serverId = ? LIMIT 1").use { stmt ->
                stmt.setString(1, serverId)
                stmt.executeQuery().use { rs ->
                    if (!rs.next()) return@use null
                    PlaybackQueueStateEntity(
                        serverId = rs.getString("serverId"),
                        currentIndex = rs.getInt("currentIndex"),
                        positionMs = rs.getLong("positionMs"),
                        repeatMode = rs.getString("repeatMode"),
                        isShuffleEnabled = rs.getInt("isShuffleEnabled") != 0,
                        isAutoplayEnabled = rs.getInt("isAutoplayEnabled") != 0,
                        sourceTitle = rs.getString("sourceTitle"),
                        sourceType = rs.getString("sourceType"),
                        sourceId = rs.getString("sourceId"),
                        updatedAtEpochMs = rs.getLong("updatedAtEpochMs"),
                    )
                }
            }

        private fun getQueueItems(serverId: String): List<PlaybackQueueItemEntity> =
            connection.prepareStatement(
                "SELECT * FROM playback_queue_items WHERE serverId = ? ORDER BY orderIndex ASC",
            ).use { stmt ->
                stmt.setString(1, serverId)
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                PlaybackQueueItemEntity(
                                    serverId = rs.getString("serverId"),
                                    orderIndex = rs.getInt("orderIndex"),
                                    queueItemId = rs.getString("queueItemId"),
                                    originalIndex = rs.getInt("originalIndex"),
                                    section = rs.getString("section"),
                                    songId = rs.getString("songId"),
                                    addedAtEpochMs = rs.getLong("addedAtEpochMs"),
                                ),
                            )
                        }
                    }
                }
            }

        private fun insertHistory(entry: ListeningHistoryEntity) {
            connection.prepareStatement(
                """
                INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs)
                VALUES (?, ?, ?, ?)
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, entry.serverId)
                stmt.setString(2, entry.songId)
                stmt.setLong(3, entry.playedAtEpochMs)
                stmt.setLong(4, entry.durationPlayedMs)
                stmt.executeUpdate()
            }
        }
    }

    private class JdbcSongDao(private val connection: Connection) : SongDao {

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            for (song in songs) upsertSong(song)
        }

        override suspend fun upsertSong(song: SongEntity) {
            connection.prepareStatement(
                """
                INSERT INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist,
                    coverArtId, trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType,
                    bitRateKbps, bitDepth, samplingRateHz, channelCount,
                    rg_trackGainDb, rg_albumGainDb, rg_trackPeak, rg_albumPeak, rg_baseGainDb, rg_fallbackGainDb,
                    playCount, isStarred, starredAtEpochMs, userRating, path, musicFolderId, isExplicit,
                    createdAtEpochMs, composers
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(serverId, id) DO UPDATE SET
                    title = excluded.title,
                    albumId = excluded.albumId,
                    albumTitle = excluded.albumTitle,
                    displayArtist = excluded.displayArtist,
                    artistId = excluded.artistId,
                    displayAlbumArtist = excluded.displayAlbumArtist,
                    coverArtId = excluded.coverArtId,
                    trackNumber = excluded.trackNumber,
                    discNumber = excluded.discNumber,
                    year = excluded.year,
                    durationMs = excluded.durationMs,
                    sizeBytes = excluded.sizeBytes,
                    suffix = excluded.suffix,
                    contentType = excluded.contentType,
                    bitRateKbps = excluded.bitRateKbps,
                    bitDepth = excluded.bitDepth,
                    samplingRateHz = excluded.samplingRateHz,
                    channelCount = excluded.channelCount,
                    rg_trackGainDb = excluded.rg_trackGainDb,
                    rg_albumGainDb = excluded.rg_albumGainDb,
                    rg_trackPeak = excluded.rg_trackPeak,
                    rg_albumPeak = excluded.rg_albumPeak,
                    rg_baseGainDb = excluded.rg_baseGainDb,
                    rg_fallbackGainDb = excluded.rg_fallbackGainDb,
                    playCount = excluded.playCount,
                    isStarred = excluded.isStarred,
                    starredAtEpochMs = excluded.starredAtEpochMs,
                    userRating = excluded.userRating,
                    path = excluded.path,
                    musicFolderId = excluded.musicFolderId,
                    isExplicit = excluded.isExplicit,
                    createdAtEpochMs = excluded.createdAtEpochMs,
                    composers = excluded.composers
                """.trimIndent(),
            ).use { stmt ->
                stmt.bindSong(song)
                stmt.executeUpdate()
            }
        }

        override suspend fun insertSongsIgnore(songs: List<SongEntity>): List<Long> = songs.map { song ->
            val affected = connection.prepareStatement(
                """
                INSERT OR IGNORE INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist,
                    coverArtId, trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType,
                    bitRateKbps, bitDepth, samplingRateHz, channelCount,
                    rg_trackGainDb, rg_albumGainDb, rg_trackPeak, rg_albumPeak, rg_baseGainDb, rg_fallbackGainDb,
                    playCount, isStarred, starredAtEpochMs, userRating, path, musicFolderId, isExplicit,
                    createdAtEpochMs, composers
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { stmt ->
                stmt.bindSong(song)
                stmt.executeUpdate()
            }
            if (affected == 0) {
                -1L
            } else {
                connection.createStatement().use { stmt ->
                    stmt.executeQuery("SELECT last_insert_rowid()").use { rs ->
                        check(rs.next())
                        rs.getLong(1)
                    }
                }
            }
        }

        override suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>) {
            if (songIds.isEmpty()) return
            val placeholders = songIds.joinToString(",") { "?" }
            connection.prepareStatement(
                "DELETE FROM song_artist_cross_ref WHERE serverId = ? AND songId IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
                stmt.executeUpdate()
            }
        }

        override suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>) {
            for (ref in refs) {
                connection.prepareStatement(
                    """
                    INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(serverId, songId, artistId, role) DO UPDATE SET
                        artistName = excluded.artistName,
                        position = excluded.position
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, ref.serverId)
                    stmt.setString(2, ref.songId)
                    stmt.setString(3, ref.artistId)
                    stmt.setString(4, ref.artistName)
                    stmt.setString(5, ref.role)
                    stmt.setInt(6, ref.position)
                    stmt.executeUpdate()
                }
            }
        }

        override suspend fun insertArtistCrossRefsIgnore(refs: List<SongArtistCrossRef>) {
            for (ref in refs) {
                connection.prepareStatement(
                    """
                    INSERT OR IGNORE INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, ref.serverId)
                    stmt.setString(2, ref.songId)
                    stmt.setString(3, ref.artistId)
                    stmt.setString(4, ref.artistName)
                    stmt.setString(5, ref.role)
                    stmt.setInt(6, ref.position)
                    stmt.executeUpdate()
                }
            }
        }

        override suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>) {
            if (songIds.isEmpty()) return
            val placeholders = songIds.joinToString(",") { "?" }
            connection.prepareStatement(
                "DELETE FROM song_genre_cross_ref WHERE serverId = ? AND songId IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
                stmt.executeUpdate()
            }
        }

        override suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>) {
            for (ref in refs) {
                connection.prepareStatement(
                    """
                    INSERT INTO song_genre_cross_ref (serverId, songId, genreName, position)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(serverId, songId, genreName) DO UPDATE SET
                        position = excluded.position
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, ref.serverId)
                    stmt.setString(2, ref.songId)
                    stmt.setString(3, ref.genreName)
                    stmt.setInt(4, ref.position)
                    stmt.executeUpdate()
                }
            }
        }

        override suspend fun insertGenreCrossRefsIgnore(refs: List<SongGenreCrossRef>) {
            for (ref in refs) {
                connection.prepareStatement(
                    """
                    INSERT OR IGNORE INTO song_genre_cross_ref (serverId, songId, genreName, position)
                    VALUES (?, ?, ?, ?)
                    """.trimIndent(),
                ).use { stmt ->
                    stmt.setString(1, ref.serverId)
                    stmt.setString(2, ref.songId)
                    stmt.setString(3, ref.genreName)
                    stmt.setInt(4, ref.position)
                    stmt.executeUpdate()
                }
            }
        }

        override suspend fun getSong(serverId: String, songId: String): SongWithRelations? =
            getSongsByIds(serverId, listOf(songId)).singleOrNull()

        override suspend fun findSongIdsWithMissingSourcePayload(
            serverId: String,
            songIds: List<String>,
        ): List<String> = emptyList()

        override suspend fun backfillSourcePayloadIfMissing(
            serverId: String,
            songId: String,
            sourcePayloadJson: String,
        ) {
            // v7 schema test fixture does not include the v14 sourcePayloadJson column.
        }

        override suspend fun getSongsByIds(serverId: String, songIds: List<String>): List<SongWithRelations> {
            if (songIds.isEmpty()) return emptyList()
            val placeholders = songIds.joinToString(",") { "?" }
            val songs = connection.prepareStatement(
                "SELECT * FROM songs WHERE serverId = ? AND id IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
                stmt.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.toSongEntity()) }
                }
            }
            if (songs.isEmpty()) return emptyList()
            // Match Room @Relation(parentColumn = "id", entityColumn = "songId") so cross-server filtering is verified too.
            val artistRefsBySongId = connection.prepareStatement(
                "SELECT * FROM song_artist_cross_ref WHERE songId IN ($placeholders)",
            ).use { stmt ->
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 1, id) }
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                SongArtistCrossRef(
                                    serverId = rs.getString("serverId"),
                                    songId = rs.getString("songId"),
                                    artistId = rs.getString("artistId"),
                                    artistName = rs.getString("artistName"),
                                    role = rs.getString("role"),
                                    position = rs.getInt("position"),
                                ),
                            )
                        }
                    }
                }
            }.groupBy { it.songId }
            val genreRefsBySongId = connection.prepareStatement(
                "SELECT * FROM song_genre_cross_ref WHERE songId IN ($placeholders)",
            ).use { stmt ->
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 1, id) }
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(
                                SongGenreCrossRef(
                                    serverId = rs.getString("serverId"),
                                    songId = rs.getString("songId"),
                                    genreName = rs.getString("genreName"),
                                    position = rs.getInt("position"),
                                ),
                            )
                        }
                    }
                }
            }.groupBy { it.songId }
            return songs.map { entity ->
                SongWithRelations(
                    song = entity,
                    artistRefs = artistRefsBySongId[entity.id].orEmpty(),
                    genreRefs = genreRefsBySongId[entity.id].orEmpty(),
                )
            }
        }

        override suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity> =
            getSongsByIds(serverId, songIds).map { it.song }
        override suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations> = error("Unused")
        override suspend fun setSongStarred(serverId: String, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = error("Unused")
        override suspend fun setSongRating(serverId: String, songId: String, rating: Int?) = error("Unused")
        override suspend fun recordScrobblePlay(serverId: String, songId: String, playedAtEpochMs: Long) = error("Unused")
        override fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>> = error("Unused")
        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> = error("Unused")
        override suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations> = error("Unused")
        override suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations> = error("Unused")
        override suspend fun getTopSongsByArtist(serverId: String, artistId: String, limit: Int): List<SongWithRelations> = error("Unused")
        override suspend fun getSongGenreCoverSamples(
            serverId: String,
            musicFolderId: String?,
        ): List<com.amplayer.navidrome.core.database.dao.SongGenreCoverRow> = error("Unused")
        override suspend fun getAllByServer(serverId: String): List<SongEntity> = error("Unused")
        override fun observeSongsByArtist(serverId: String, artistId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeSongsByGenre(serverId: String, genreName: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeSongsByPlaylist(serverId: String, playlistId: String): Flow<List<SongWithRelations>> = error("Unused")
        override suspend fun getSongsByPlaylist(serverId: String, playlistId: String): List<SongWithRelations> = error("Unused")
        override fun observeStarredSongs(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override suspend fun clearStarredFlags(serverId: String) = error("Unused")
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = error("Unused")
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = error("Unused")
        override fun observeSongCountByServer(serverId: String): Flow<Int> = error("Unused")
        override suspend fun countSongsBeforeTitlePrefix(serverId: String, prefix: String): Int = error("Unused")
        override suspend fun countSongsBeforeArtistPrefix(serverId: String, prefix: String): Int = error("Unused")
        override fun observeAllSongsByTitle(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeAllSongsByArtist(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeAllSongsByRecentlyAdded(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeAllSongsByReleaseYear(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun observeAllSongsByDuration(serverId: String): Flow<List<SongWithRelations>> = error("Unused")
        override fun pagingSourceAllSongsByTitle(serverId: String): PagingSource<Int, SongWithRelations> = error("Unused")
        override fun pagingSourceAllSongsByArtist(serverId: String): PagingSource<Int, SongWithRelations> = error("Unused")
        override fun pagingSourceAllSongsByRecentlyAdded(serverId: String): PagingSource<Int, SongWithRelations> = error("Unused")
        override fun pagingSourceAllSongsByReleaseYear(serverId: String): PagingSource<Int, SongWithRelations> = error("Unused")
        override fun pagingSourceAllSongsByDuration(serverId: String): PagingSource<Int, SongWithRelations> = error("Unused")
        override suspend fun countByServer(serverId: String): Int = error("Unused")
        override suspend fun deleteByServer(serverId: String) = error("Unused")
    }
}

private fun Connection.installSchemaV7() {
    val resource = "/com.amplayer.navidrome.core.database.AmPlayerDatabase/7.json"
    val schema = checkNotNull(PlaybackPersistenceSongOwnershipSqlTest::class.java.getResource(resource)).readText()
    val database = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject
    createStatement().use { stmt ->
        for (item in database.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            stmt.execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                stmt.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) {
                stmt.execute(trigger.jsonPrimitive.content)
            }
        }
        for (query in database.getValue("setupQueries").jsonArray) {
            stmt.execute(query.jsonPrimitive.content)
        }
    }
}

private fun java.sql.PreparedStatement.bindSong(song: SongEntity) {
    setString(1, song.serverId)
    setString(2, song.id)
    setString(3, song.title)
    setNullableString(4, song.albumId)
    setNullableString(5, song.albumTitle)
    setString(6, song.displayArtist)
    setNullableString(7, song.artistId)
    setNullableString(8, song.displayAlbumArtist)
    setNullableString(9, song.coverArtId)
    setNullableInt(10, song.trackNumber)
    setInt(11, song.discNumber)
    setNullableInt(12, song.year)
    setLong(13, song.durationMs)
    setLong(14, song.sizeBytes)
    setNullableString(15, song.suffix)
    setNullableString(16, song.contentType)
    setNullableInt(17, song.bitRateKbps)
    setNullableInt(18, song.bitDepth)
    setNullableInt(19, song.samplingRateHz)
    setNullableInt(20, song.channelCount)
    val rg = song.replayGain
    setNullableDouble(21, rg?.trackGainDb)
    setNullableDouble(22, rg?.albumGainDb)
    setNullableDouble(23, rg?.trackPeak)
    setNullableDouble(24, rg?.albumPeak)
    setNullableDouble(25, rg?.baseGainDb)
    setNullableDouble(26, rg?.fallbackGainDb)
    setLong(27, song.playCount)
    setInt(28, if (song.isStarred) 1 else 0)
    setNullableLong(29, song.starredAtEpochMs)
    setNullableInt(30, song.userRating)
    setNullableString(31, song.path)
    setNullableString(32, song.musicFolderId)
    setInt(33, if (song.isExplicit) 1 else 0)
    setNullableLong(34, song.createdAtEpochMs)
    setString(35, Json.encodeToString(song.composers))
}

private fun ResultSet.toSongEntity(): SongEntity {
    val rgTrackGain = getDouble("rg_trackGainDb").takeUnless { wasNull() }
    val rgAlbumGain = getDouble("rg_albumGainDb").takeUnless { wasNull() }
    val rgTrackPeak = getDouble("rg_trackPeak").takeUnless { wasNull() }
    val rgAlbumPeak = getDouble("rg_albumPeak").takeUnless { wasNull() }
    val rgBaseGain = getDouble("rg_baseGainDb").takeUnless { wasNull() }
    val rgFallbackGain = getDouble("rg_fallbackGainDb").takeUnless { wasNull() }
    val rg = if (
        rgTrackGain != null || rgAlbumGain != null || rgTrackPeak != null ||
        rgAlbumPeak != null || rgBaseGain != null || rgFallbackGain != null
    ) {
        ReplayGainEmbedded(rgTrackGain, rgAlbumGain, rgTrackPeak, rgAlbumPeak, rgBaseGain, rgFallbackGain)
    } else {
        null
    }
    return SongEntity(
        serverId = getString("serverId"),
        id = getString("id"),
        title = getString("title"),
        albumId = getString("albumId"),
        albumTitle = getString("albumTitle"),
        displayArtist = getString("displayArtist"),
        artistId = getString("artistId"),
        displayAlbumArtist = getString("displayAlbumArtist"),
        coverArtId = getString("coverArtId"),
        trackNumber = getInt("trackNumber").takeUnless { wasNull() },
        discNumber = getInt("discNumber"),
        year = getInt("year").takeUnless { wasNull() },
        durationMs = getLong("durationMs"),
        sizeBytes = getLong("sizeBytes"),
        suffix = getString("suffix"),
        contentType = getString("contentType"),
        bitRateKbps = getInt("bitRateKbps").takeUnless { wasNull() },
        bitDepth = getInt("bitDepth").takeUnless { wasNull() },
        samplingRateHz = getInt("samplingRateHz").takeUnless { wasNull() },
        channelCount = getInt("channelCount").takeUnless { wasNull() },
        replayGain = rg,
        playCount = getLong("playCount"),
        isStarred = getInt("isStarred") != 0,
        starredAtEpochMs = getLong("starredAtEpochMs").takeUnless { wasNull() },
        userRating = getInt("userRating").takeUnless { wasNull() },
        path = getString("path"),
        musicFolderId = getString("musicFolderId"),
        isExplicit = getInt("isExplicit") != 0,
        createdAtEpochMs = getLong("createdAtEpochMs").takeUnless { wasNull() },
        composers = Json.decodeFromString<List<String>>(getString("composers")),
    )
}

private fun java.sql.PreparedStatement.setNullableString(index: Int, value: String?) {
    if (value != null) setString(index, value) else setNull(index, Types.VARCHAR)
}

private fun java.sql.PreparedStatement.setNullableInt(index: Int, value: Int?) {
    if (value != null) setInt(index, value) else setNull(index, Types.INTEGER)
}

private fun java.sql.PreparedStatement.setNullableLong(index: Int, value: Long?) {
    if (value != null) setLong(index, value) else setNull(index, Types.INTEGER)
}

private fun java.sql.PreparedStatement.setNullableDouble(index: Int, value: Double?) {
    if (value != null) setDouble(index, value) else setNull(index, Types.REAL)
}
