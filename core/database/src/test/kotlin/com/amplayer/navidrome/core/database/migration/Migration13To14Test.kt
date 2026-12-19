package com.amplayer.navidrome.core.database.migration

import androidx.paging.PagingSource
import androidx.sqlite.db.SupportSQLiteDatabase
import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.dao.OfflineDownloadDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.OfflineDownloadEntity
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.database.repository.RoomOfflineDownloadStore
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Types
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM SQLite-JDBC verification for Room v13 -> v14 (`sourcePayloadJson` columns) as well as
 * on-demand plugin song stub upserts, star persistence, and download enqueue roundtrips against the
 * exported `14.json` schema with `PRAGMA foreign_keys = ON`.
 */
class Migration13To14Test {

    @Test
    fun `migration 13 to 14 preserves v13 data and adds nullable sourcePayloadJson to songs, albums, artists, playlists`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v13 = loadSchemaJson(13)
            val v14 = loadSchemaJson(14)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v13)

            connection.execute(
                """
                INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles)
                VALUES ('server-a', 'art-13', 'V13 Artist', 4, 1, '["artist"]')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'server-a', 'alb-13', 'V13 Album', 'V13 Artist', '["Jazz"]', 10, 2400, 7, 1, 0, '{}'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, composers, relativeDirectoryPath,
                    fileName, isHiRes, bpm, playedAtEpochMs
                ) VALUES (
                    'server-a', 'song-13', 'V13 Track', 'alb-13', 'V13 Album', 'V13 Artist', 1, 215000,
                    9000, 11, 1, 0, '[]', '', 'track.flac', 0, 120, 1733550000000
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO playlists (
                    serverId, id, name, isPublic, songCount, durationSec, isSmart, isReadOnly
                ) VALUES (
                    'server-a', 'pl-13', 'V13 Playlist', 1, 1, 215, 0, 0
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position)
                VALUES ('server-a', 'pl-13', 'song-13', 0)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_13_14.migrate(connection.asSupportSqliteDatabase())

            for (table in listOf("songs", "albums", "artists", "playlists")) {
                val expected = tableEntity(v14, table)
                val actualCols = connection.tableColumns(table)
                assertEquals("Columns mismatch on $table", expectedColumnsFor(expected), actualCols)
                assertEquals("TEXT" to false, actualCols["sourcePayloadJson"])
                assertEquals("Indices mismatch on $table", expectedIndexNamesFor(expected), connection.tableIndexNames(table))
            }

            // Existing v13 rows preserved with NULL sourcePayloadJson
            connection.queryRow("SELECT title, playCount, isStarred, playedAtEpochMs, sourcePayloadJson FROM songs WHERE id = 'song-13'") { rs ->
                assertEquals("V13 Track", rs.getString(1))
                assertEquals(11L, rs.getLong(2))
                assertEquals(1, rs.getInt(3))
                assertEquals(1733550000000L, rs.getLong(4))
                assertNull(rs.getString(5))
            }
            connection.queryRow("SELECT title, sourcePayloadJson FROM albums WHERE id = 'alb-13'") { rs ->
                assertEquals("V13 Album", rs.getString(1))
                assertNull(rs.getString(2))
            }
            connection.queryRow("SELECT name, sourcePayloadJson FROM artists WHERE id = 'art-13'") { rs ->
                assertEquals("V13 Artist", rs.getString(1))
                assertNull(rs.getString(2))
            }
            connection.queryRow("SELECT name, sourcePayloadJson FROM playlists WHERE id = 'pl-13'") { rs ->
                assertEquals("V13 Playlist", rs.getString(1))
                assertNull(rs.getString(2))
            }

            // All 4 tables accept arbitrary JSON payloads after migration
            val payload = """{"opaqueKey":"k-123","nested":{"quality":"lossless"}}"""
            connection.execute("UPDATE songs SET sourcePayloadJson = '$payload' WHERE id = 'song-13'")
            connection.execute("UPDATE albums SET sourcePayloadJson = '$payload' WHERE id = 'alb-13'")
            connection.execute("UPDATE artists SET sourcePayloadJson = '$payload' WHERE id = 'art-13'")
            connection.execute("UPDATE playlists SET sourcePayloadJson = '$payload' WHERE id = 'pl-13'")

            for (table in listOf("songs", "albums", "artists", "playlists")) {
                connection.queryRow("SELECT sourcePayloadJson FROM $table LIMIT 1") { rs ->
                    assertEquals(payload, rs.getString(1))
                }
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 10 through 14 chain matches every non-FTS table in exported v14 schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v10 = loadSchemaJson(10)
            val v14 = loadSchemaJson(14)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v10)
            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, isExplicit
                ) VALUES ('srv-chain', 's-10', 'Chain Song', 'Artist', 1, 180000, 1024, 3, 1, 0)
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            DatabaseMigrations.MIGRATION_10_11.migrate(supportDb)
            DatabaseMigrations.MIGRATION_11_12.migrate(supportDb)
            DatabaseMigrations.MIGRATION_12_13.migrate(supportDb)
            DatabaseMigrations.MIGRATION_13_14.migrate(supportDb)

            val v14Entities = v14.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v14Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on $tableName after v10->v14 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v10->v14 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `stub upsert, star persistence, and download enqueue preserve sourcePayloadJson and foreign keys`() = runTest {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v14 = loadSchemaJson(14)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v14)

            val pluginServer = ServerId.forPlugin("demo-source")
            val songDao = JdbcV14SongDao(connection)
            val downloadDao = InMemoryOfflineDownloadDao()
            val downloadStore = RoomOfflineDownloadStore(downloadDao, songDao)

            val payload = """{"hash":"abc123","albumAudioId":98765,"extra":"keep-me"}"""
            val pluginSong = Song(
                id = "trk-1",
                serverId = pluginServer,
                title = "Cloud Track",
                albumId = "alb-cloud-1",
                albumTitle = "Cloud Album",
                displayArtist = "Cloud Artist",
                artistId = "art-cloud-1",
                artists = persistentListOf(ArtistRef("art-cloud-1", "Cloud Artist")),
                genres = persistentListOf("Pop"),
                coverArtId = "https://art.example.invalid/1.jpg",
                durationMs = 240_000L,
                sourcePayloadJson = payload,
            )

            // 1. Download enqueue persists missing song stub with sourcePayloadJson & cross-refs.
            val downloadRecord = OfflineDownloadRecord(
                serverId = pluginServer,
                songId = pluginSong.id,
                localFilePath = "/offline/demo/trk-1.flac",
                format = "raw",
                maxBitRateKbps = 0,
                status = DownloadStatus.QUEUED,
                createdAtEpochMs = 1_000L,
            )
            downloadStore.upsertWithSongStub(pluginSong, downloadRecord)

            val fetchedForDownload = downloadStore.getSong(pluginServer, pluginSong.id)
            assertNotNull(fetchedForDownload)
            assertEquals(payload, fetchedForDownload?.sourcePayloadJson)
            assertEquals(listOf("Cloud Artist"), fetchedForDownload?.artists?.map { it.name })
            assertEquals(listOf("Pop"), fetchedForDownload?.genres)
            assertEquals(DownloadStatus.QUEUED, downloadStore.getDownload(pluginServer, pluginSong.id)?.status)

            // 2. Starring an already-present or brand-new on-demand plugin track keeps sourcePayloadJson.
            val starredSong = pluginSong.copy(
                id = "trk-star",
                title = "Starred Cloud Track",
                sourcePayloadJson = """{"opaque":"star-payload"}""",
            )
            songDao.insertMissingSongsWithRefs(
                serverId = pluginServer.value,
                songs = listOf(starredSong.toEntity()),
                artistRefs = starredSong.toArtistCrossRefs(),
                genreRefs = starredSong.toGenreCrossRefs(),
            )
            songDao.setSongStarred(
                serverId = pluginServer.value,
                songId = starredSong.id,
                isStarred = true,
                starredAtEpochMs = 5_000L,
            )

            // 3. Re-running insertMissingSongsWithRefs with a stale stub does NOT clobber starred flag or payload.
            val staleStub = starredSong.copy(
                title = "Stale Title",
                isStarred = false,
                starredAtEpochMs = null,
                sourcePayloadJson = """{"opaque":"should-not-overwrite"}""",
            )
            songDao.insertMissingSongsWithRefs(
                serverId = pluginServer.value,
                songs = listOf(staleStub.toEntity()),
                artistRefs = staleStub.toArtistCrossRefs(),
                genreRefs = staleStub.toGenreCrossRefs(),
            )
            val afterStaleStub = checkNotNull(songDao.getSong(pluginServer.value, starredSong.id)).toDomain()
            assertEquals("Starred Cloud Track", afterStaleStub.title)
            assertTrue(afterStaleStub.isStarred)
            assertEquals(5_000L, afterStaleStub.starredAtEpochMs)
            assertEquals("""{"opaque":"star-payload"}""", afterStaleStub.sourcePayloadJson)

            // 4. Backfill behavior: if a song row existed with NULL payload, insertMissingSongsWithRefs fills ONLY sourcePayloadJson.
            val bareSong = pluginSong.copy(id = "trk-bare", title = "Bare Track", sourcePayloadJson = null)
            songDao.insertMissingSongsWithRefs(
                serverId = pluginServer.value,
                songs = listOf(bareSong.toEntity()),
                artistRefs = bareSong.toArtistCrossRefs(),
                genreRefs = bareSong.toGenreCrossRefs(),
            )
            songDao.setSongStarred(pluginServer.value, bareSong.id, isStarred = true, starredAtEpochMs = 8_000L)
            assertNull(songDao.getSong(pluginServer.value, bareSong.id)?.toDomain()?.sourcePayloadJson)

            val payloadStub = bareSong.copy(
                title = "Ignored Stale Title",
                isStarred = false,
                sourcePayloadJson = """{"backfilled":true}""",
            )
            songDao.insertMissingSongsWithRefs(
                serverId = pluginServer.value,
                songs = listOf(payloadStub.toEntity()),
                artistRefs = payloadStub.toArtistCrossRefs(),
                genreRefs = payloadStub.toGenreCrossRefs(),
            )
            val afterBackfill = checkNotNull(songDao.getSong(pluginServer.value, bareSong.id)).toDomain()
            assertEquals("Bare Track", afterBackfill.title)
            assertTrue(afterBackfill.isStarred)
            assertEquals(8_000L, afterBackfill.starredAtEpochMs)
            assertEquals("""{"backfilled":true}""", afterBackfill.sourcePayloadJson)

            // 5. upsertSongsWithRefs(preserveExistingMetadata = true) preserves sourcePayloadJson when incoming is null.
            songDao.upsertSongsWithRefs(
                serverId = pluginServer.value,
                songs = listOf(afterBackfill.copy(title = "Updated Title", sourcePayloadJson = null).toEntity()),
                artistRefs = afterBackfill.toArtistCrossRefs(),
                genreRefs = afterBackfill.toGenreCrossRefs(),
                preserveExistingMetadata = true,
            )
            val afterPreserveUpsert = checkNotNull(songDao.getSong(pluginServer.value, bareSong.id)).toDomain()
            assertEquals("Updated Title", afterPreserveUpsert.title)
            assertEquals("""{"backfilled":true}""", afterPreserveUpsert.sourcePayloadJson)
            assertTrue(afterPreserveUpsert.isStarred)

            // 6. PlaybackPersistenceRepository.setSongStarredLocal(song, ...) inserts missing stub + stars cleanly.
            val persistence = object : PlaybackPersistenceRepository {
                override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
                override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
                override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
                override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
                override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
                override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) {
                    songDao.setSongStarred(serverId.value, songId, isStarred, if (isStarred) starredAtEpochMs else null)
                }
                override suspend fun ensureSongStubs(songs: List<Song>) {
                    songs.groupBy { it.serverId }.forEach { (srv, list) ->
                        songDao.insertMissingSongsWithRefs(
                            serverId = srv.value,
                            songs = list.map { it.toEntity() },
                            artistRefs = list.flatMap { it.toArtistCrossRefs() },
                            genreRefs = list.flatMap { it.toGenreCrossRefs() },
                        )
                    }
                }
            }
            val onDemandTrack = pluginSong.copy(
                id = "trk-on-demand-star",
                title = "On-Demand Track",
                sourcePayloadJson = """{"opaqueId":"od-77"}""",
            )
            persistence.setSongStarredLocal(onDemandTrack, isStarred = true, starredAtEpochMs = 9_999L)
            val starredOnDemand = checkNotNull(songDao.getSong(pluginServer.value, onDemandTrack.id)).toDomain()
            assertTrue(starredOnDemand.isStarred)
            assertEquals(9_999L, starredOnDemand.starredAtEpochMs)
            assertEquals("""{"opaqueId":"od-77"}""", starredOnDemand.sourcePayloadJson)

            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    private class JdbcV14SongDao(private val connection: Connection) : SongDao {

        override suspend fun upsertSongs(songs: List<SongEntity>) {
            songs.forEach { upsertSong(it) }
        }

        override suspend fun upsertSong(song: SongEntity) {
            connection.prepareStatement(
                """
                INSERT INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist,
                    coverArtId, trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType,
                    bitRateKbps, bitDepth, samplingRateHz, channelCount, playCount, isStarred,
                    starredAtEpochMs, userRating, path, musicFolderId, isExplicit, createdAtEpochMs,
                    composers, relativeDirectoryPath, fileName, isHiRes, bpm, playedAtEpochMs,
                    sourcePayloadJson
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
                    playCount = excluded.playCount,
                    isStarred = excluded.isStarred,
                    starredAtEpochMs = excluded.starredAtEpochMs,
                    userRating = excluded.userRating,
                    path = excluded.path,
                    musicFolderId = excluded.musicFolderId,
                    isExplicit = excluded.isExplicit,
                    createdAtEpochMs = excluded.createdAtEpochMs,
                    composers = excluded.composers,
                    relativeDirectoryPath = excluded.relativeDirectoryPath,
                    fileName = excluded.fileName,
                    isHiRes = excluded.isHiRes,
                    bpm = excluded.bpm,
                    playedAtEpochMs = excluded.playedAtEpochMs,
                    sourcePayloadJson = excluded.sourcePayloadJson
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
                    bitRateKbps, bitDepth, samplingRateHz, channelCount, playCount, isStarred,
                    starredAtEpochMs, userRating, path, musicFolderId, isExplicit, createdAtEpochMs,
                    composers, relativeDirectoryPath, fileName, isHiRes, bpm, playedAtEpochMs,
                    sourcePayloadJson
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { stmt ->
                stmt.bindSong(song)
                stmt.executeUpdate()
            }
            if (affected == 0) -1L else 1L
        }

        override suspend fun backfillSourcePayloadIfMissing(
            serverId: String,
            songId: String,
            sourcePayloadJson: String,
        ) {
            connection.prepareStatement(
                """
                UPDATE songs
                SET sourcePayloadJson = ?
                WHERE serverId = ?
                  AND id = ?
                  AND (sourcePayloadJson IS NULL OR sourcePayloadJson = '')
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, sourcePayloadJson)
                stmt.setString(2, serverId)
                stmt.setString(3, songId)
                stmt.executeUpdate()
            }
        }

        override suspend fun findSongIdsWithMissingSourcePayload(
            serverId: String,
            songIds: List<String>,
        ): List<String> {
            if (songIds.isEmpty()) return emptyList()
            val placeholders = songIds.joinToString(",") { "?" }
            return connection.prepareStatement(
                """
                SELECT id
                FROM songs
                WHERE serverId = ?
                  AND id IN ($placeholders)
                  AND (sourcePayloadJson IS NULL OR sourcePayloadJson = '')
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
                stmt.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }

        override suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity> {
            if (songIds.isEmpty()) return emptyList()
            val placeholders = songIds.joinToString(",") { "?" }
            return connection.prepareStatement(
                "SELECT * FROM songs WHERE serverId = ? AND id IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
                stmt.executeQuery().use { rs ->
                    buildList { while (rs.next()) add(rs.toSongEntity()) }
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
            refs.forEach { ref ->
                connection.prepareStatement(
                    """
                    INSERT OR REPLACE INTO song_artist_cross_ref
                    (serverId, songId, artistId, artistName, role, position)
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

        override suspend fun insertArtistCrossRefsIgnore(refs: List<SongArtistCrossRef>) {
            refs.forEach { ref ->
                connection.prepareStatement(
                    """
                    INSERT OR IGNORE INTO song_artist_cross_ref
                    (serverId, songId, artistId, artistName, role, position)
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
            refs.forEach { ref ->
                connection.prepareStatement(
                    """
                    INSERT OR REPLACE INTO song_genre_cross_ref
                    (serverId, songId, genreName, position)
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

        override suspend fun insertGenreCrossRefsIgnore(refs: List<SongGenreCrossRef>) {
            refs.forEach { ref ->
                connection.prepareStatement(
                    """
                    INSERT OR IGNORE INTO song_genre_cross_ref
                    (serverId, songId, genreName, position)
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

        override suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations> = emptyList()

        override suspend fun getSongsByIds(serverId: String, songIds: List<String>): List<SongWithRelations> {
            val entities = getSongEntitiesByIds(serverId, songIds)
            if (entities.isEmpty()) return emptyList()
            val placeholders = songIds.joinToString(",") { "?" }
            val artists = connection.prepareStatement(
                "SELECT * FROM song_artist_cross_ref WHERE serverId = ? AND songId IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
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
            val genres = connection.prepareStatement(
                "SELECT * FROM song_genre_cross_ref WHERE serverId = ? AND songId IN ($placeholders)",
            ).use { stmt ->
                stmt.setString(1, serverId)
                songIds.forEachIndexed { idx, id -> stmt.setString(idx + 2, id) }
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

            return entities.map { entity ->
                SongWithRelations(
                    song = entity,
                    artistRefs = artists[entity.id].orEmpty(),
                    genreRefs = genres[entity.id].orEmpty(),
                )
            }
        }

        override suspend fun setSongStarred(
            serverId: String,
            songId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) {
            connection.prepareStatement(
                "UPDATE songs SET isStarred = ?, starredAtEpochMs = ? WHERE serverId = ? AND id = ?",
            ).use { stmt ->
                stmt.setInt(1, if (isStarred) 1 else 0)
                if (starredAtEpochMs == null) stmt.setNull(2, Types.INTEGER) else stmt.setLong(2, starredAtEpochMs)
                stmt.setString(3, serverId)
                stmt.setString(4, songId)
                stmt.executeUpdate()
            }
        }

        override suspend fun setSongRating(
            serverId: String,
            songId: String,
            rating: Int?,
        ) {
            connection.prepareStatement(
                "UPDATE songs SET userRating = ? WHERE serverId = ? AND id = ?",
            ).use { stmt ->
                if (rating == null) stmt.setNull(1, Types.INTEGER) else stmt.setInt(1, rating)
                stmt.setString(2, serverId)
                stmt.setString(3, songId)
                stmt.executeUpdate()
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
            setLong(21, song.playCount)
            setInt(22, if (song.isStarred) 1 else 0)
            setNullableLong(23, song.starredAtEpochMs)
            setNullableInt(24, song.userRating)
            setNullableString(25, song.path)
            setNullableString(26, song.musicFolderId)
            setInt(27, if (song.isExplicit) 1 else 0)
            setNullableLong(28, song.createdAtEpochMs)
            setString(29, Json.encodeToString(song.composers))
            setString(30, song.relativeDirectoryPath)
            setString(31, song.fileName)
            setInt(32, if (song.isHiRes) 1 else 0)
            setNullableInt(33, song.bpm)
            setNullableLong(34, song.playedAtEpochMs)
            setNullableString(35, song.sourcePayloadJson)
        }

        private fun java.sql.PreparedStatement.setNullableString(index: Int, value: String?) {
            if (value == null) setNull(index, Types.VARCHAR) else setString(index, value)
        }

        private fun java.sql.PreparedStatement.setNullableInt(index: Int, value: Int?) {
            if (value == null) setNull(index, Types.INTEGER) else setInt(index, value)
        }

        private fun java.sql.PreparedStatement.setNullableLong(index: Int, value: Long?) {
            if (value == null) setNull(index, Types.INTEGER) else setLong(index, value)
        }

        private fun ResultSet.toSongEntity(): SongEntity = SongEntity(
            serverId = getString("serverId"),
            id = getString("id"),
            title = getString("title"),
            albumId = getString("albumId"),
            albumTitle = getString("albumTitle"),
            displayArtist = getString("displayArtist"),
            artistId = getString("artistId"),
            displayAlbumArtist = getString("displayAlbumArtist"),
            coverArtId = getString("coverArtId"),
            trackNumber = getObject("trackNumber")?.let { (it as Number).toInt() },
            discNumber = getInt("discNumber"),
            year = getObject("year")?.let { (it as Number).toInt() },
            durationMs = getLong("durationMs"),
            sizeBytes = getLong("sizeBytes"),
            suffix = getString("suffix"),
            contentType = getString("contentType"),
            bitRateKbps = getObject("bitRateKbps")?.let { (it as Number).toInt() },
            bitDepth = getObject("bitDepth")?.let { (it as Number).toInt() },
            samplingRateHz = getObject("samplingRateHz")?.let { (it as Number).toInt() },
            channelCount = getObject("channelCount")?.let { (it as Number).toInt() },
            playCount = getLong("playCount"),
            isStarred = getInt("isStarred") == 1,
            starredAtEpochMs = getObject("starredAtEpochMs")?.let { (it as Number).toLong() },
            userRating = getObject("userRating")?.let { (it as Number).toInt() },
            path = getString("path"),
            musicFolderId = getString("musicFolderId"),
            isExplicit = getInt("isExplicit") == 1,
            createdAtEpochMs = getObject("createdAtEpochMs")?.let { (it as Number).toLong() },
            composers = Json.decodeFromString(getString("composers")),
            relativeDirectoryPath = getString("relativeDirectoryPath"),
            fileName = getString("fileName"),
            isHiRes = getInt("isHiRes") == 1,
            bpm = getObject("bpm")?.let { (it as Number).toInt() },
            playedAtEpochMs = getObject("playedAtEpochMs")?.let { (it as Number).toLong() },
            sourcePayloadJson = getString("sourcePayloadJson"),
        )

        override suspend fun recordScrobblePlay(serverId: String, songId: String, playedAtEpochMs: Long) = unsupported()
        override fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>> = unsupported()
        override suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations> = unsupported()
        override suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations> = unsupported()
        override suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations> = unsupported()
        override suspend fun getTopSongsByArtist(serverId: String, artistId: String, limit: Int): List<SongWithRelations> = unsupported()
        override suspend fun getSongGenreCoverSamples(
            serverId: String,
            musicFolderId: String?,
        ): List<com.amplayer.navidrome.core.database.dao.SongGenreCoverRow> = unsupported()
        override suspend fun getAllByServer(serverId: String): List<SongEntity> = unsupported()
        override fun observeSongsByArtist(serverId: String, artistId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeSongsByGenre(serverId: String, genreName: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeSongsByPlaylist(serverId: String, playlistId: String): Flow<List<SongWithRelations>> = unsupported()
        override suspend fun getSongsByPlaylist(serverId: String, playlistId: String): List<SongWithRelations> = unsupported()
        override fun observeStarredSongs(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override suspend fun clearStarredFlags(serverId: String) = unsupported()
        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) = unsupported()
        override fun observeStarredCountByServer(serverId: String): Flow<Int> = unsupported()
        override suspend fun countByServer(serverId: String): Int = unsupported()
        override fun observeSongCountByServer(serverId: String): Flow<Int> = unsupported()
        override suspend fun countSongsBeforeTitlePrefix(serverId: String, prefix: String): Int = unsupported()
        override suspend fun countSongsBeforeArtistPrefix(serverId: String, prefix: String): Int = unsupported()
        override fun observeAllSongsByTitle(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeAllSongsByArtist(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeAllSongsByRecentlyAdded(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeAllSongsByReleaseYear(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun observeAllSongsByDuration(serverId: String): Flow<List<SongWithRelations>> = unsupported()
        override fun pagingSourceAllSongsByTitle(serverId: String): PagingSource<Int, SongWithRelations> = unsupported()
        override fun pagingSourceAllSongsByArtist(serverId: String): PagingSource<Int, SongWithRelations> = unsupported()
        override fun pagingSourceAllSongsByRecentlyAdded(serverId: String): PagingSource<Int, SongWithRelations> = unsupported()
        override fun pagingSourceAllSongsByReleaseYear(serverId: String): PagingSource<Int, SongWithRelations> = unsupported()
        override fun pagingSourceAllSongsByDuration(serverId: String): PagingSource<Int, SongWithRelations> = unsupported()
        override suspend fun deleteByServer(serverId: String) = unsupported()

        private fun unsupported(): Nothing = error("Unused in Migration13To14Test")
    }

    private class InMemoryOfflineDownloadDao : OfflineDownloadDao {
        private val entries = MutableStateFlow<Map<Pair<String, String>, OfflineDownloadEntity>>(emptyMap())

        override fun observeAll(serverId: String): Flow<List<OfflineDownloadEntity>> =
            entries.map { map ->
                map.values.filter { it.serverId == serverId }.sortedByDescending { it.createdAtEpochMs }
            }

        override fun observeSongIdsByStatus(serverId: String, completedStatus: String): Flow<List<String>> =
            entries.map { map ->
                map.values.filter { it.serverId == serverId && it.status == completedStatus }.map { it.songId }
            }

        override suspend fun getDownload(serverId: String, songId: String): OfflineDownloadEntity? =
            entries.value[serverId to songId]

        override suspend fun upsert(entity: OfflineDownloadEntity) {
            entries.value = entries.value + ((entity.serverId to entity.songId) to entity)
        }

        override suspend fun updateProgress(
            serverId: String,
            songId: String,
            bytesDownloaded: Long,
            totalBytes: Long,
            status: String,
        ) {
            val current = entries.value[serverId to songId] ?: return
            upsert(current.copy(bytesDownloaded = bytesDownloaded, totalBytes = totalBytes, status = status))
        }

        override suspend fun markCompleted(
            serverId: String,
            songId: String,
            localFilePath: String,
            totalBytes: Long,
            completedStatus: String,
            completedAtEpochMs: Long,
        ) {
            val current = entries.value[serverId to songId] ?: return
            upsert(
                current.copy(
                    localFilePath = localFilePath,
                    bytesDownloaded = totalBytes,
                    totalBytes = totalBytes,
                    status = completedStatus,
                    completedAtEpochMs = completedAtEpochMs,
                    errorMessage = null,
                ),
            )
        }

        override suspend fun markStatus(
            serverId: String,
            songId: String,
            status: String,
            errorMessage: String?,
        ) {
            val current = entries.value[serverId to songId] ?: return
            upsert(current.copy(status = status, errorMessage = errorMessage))
        }

        override suspend fun delete(serverId: String, songId: String) {
            entries.value = entries.value - (serverId to songId)
        }

        override suspend fun deleteAllByServer(serverId: String) {
            entries.value = entries.value.filterKeys { it.first != serverId }
        }
    }

    private fun Connection.installSchema(schema: JsonObject) {
        val db = schema.getValue("database").jsonObject
        for (item in db.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) {
                execute(trigger.jsonPrimitive.content)
            }
        }
        for (query in db.getValue("setupQueries").jsonArray) {
            execute(query.jsonPrimitive.content)
        }
    }

    private fun Connection.queryRow(sql: String, block: (ResultSet) -> Unit) {
        createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                assertTrue("Expected row for: $sql", rs.next())
                block(rs)
            }
        }
    }

    private fun Connection.metadata(sql: String): List<List<String>> = createStatement().use { stmt ->
        stmt.executeQuery(sql).use { rs ->
            buildList {
                val columns = rs.metaData.columnCount
                while (rs.next()) add((1..columns).map { rs.getString(it).orEmpty() })
            }
        }
    }

    private fun Connection.tableColumns(tableName: String): Map<String, Pair<String, Boolean>> {
        val columns = LinkedHashMap<String, Pair<String, Boolean>>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info('$tableName')").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    val type = rs.getString("type")
                    val notNull = rs.getInt("notnull") == 1
                    columns[name] = type to notNull
                }
            }
        }
        return columns
    }

    private fun Connection.tableIndexNames(tableName: String): Set<String> {
        val names = LinkedHashSet<String>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA index_list('$tableName')").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    if (!name.startsWith("sqlite_autoindex_")) {
                        names += name
                    }
                }
            }
        }
        return names
    }

    private fun expectedColumnsFor(entityObj: JsonObject): Map<String, Pair<String, Boolean>> =
        entityObj.getValue("fields").jsonArray.associate { elem ->
            val field = elem.jsonObject
            val colName = field.getValue("columnName").jsonPrimitive.content
            val affinity = field.getValue("affinity").jsonPrimitive.content
            val notNull = field["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
            colName to (affinity to notNull)
        }

    private fun expectedIndexNamesFor(entityObj: JsonObject): Set<String> =
        entityObj["indices"]?.jsonArray.orEmpty()
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }
            .toSet()

    private fun loadSchemaJson(version: Int): JsonObject {
        val relativePath = "com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"
        val fromResource = Migration13To14Test::class.java.getResource("/$relativePath")?.readText()
        val raw = fromResource ?: listOf(
            File("schemas/$relativePath"),
            File("core/database/schemas/$relativePath"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("Room schema $relativePath not found on classpath or under schemas/")
        return Json.parseToJsonElement(raw).jsonObject
    }

    private fun tableEntity(schema: JsonObject, tableName: String) =
        schema.getValue("database").jsonObject
            .getValue("entities").jsonArray
            .first { it.jsonObject.getValue("tableName").jsonPrimitive.content == tableName }
            .jsonObject

    private fun Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.asSupportSqliteDatabase(): SupportSQLiteDatabase =
        Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    execute(args[0] as String)
                    Unit
                }
                else -> error("Unexpected SupportSQLiteDatabase call during migration: ${method.name}")
            }
        } as SupportSQLiteDatabase
}
