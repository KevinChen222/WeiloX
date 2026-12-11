package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.EvictableLyricsRow
import com.amplayer.navidrome.core.database.dao.EvictableServerEntityId
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.OtherCacheSql
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.dao.ServerCacheBytesRow
import com.amplayer.navidrome.core.database.entity.CacheFreshnessLedgerEntity
import com.amplayer.navidrome.core.database.entity.RemoteTrackProbeEntity
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types

class OtherCacheProtectionTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")
    private val localServer = ServerId("local:music")

    @Test
    fun `clearRemoteOtherCache clears remote caches while 100 percent preserving all protected data`() = runTest {
        openV13Sqlite().use { conn ->
            var now = 100_000L
            val harness = SqliteOtherCacheHarness(conn, clockMs = { now })

            // 1. Local library (local:music): artist, album, song, scanned playlist, local lyrics
            conn.seedArtist("local:music", "loc-art-1", "Local Artist")
            conn.seedAlbum("local:music", "loc-alb-1", "Local Album", "loc-art-1")
            conn.seedSong("local:music", "loc-song-1", "Local Track", "loc-alb-1", "loc-art-1")
            conn.seedPlaylist("local:music", "local-m3u:1", "Local M3U")
            conn.seedPlaylistEntry("local:music", "local-m3u:1", "loc-song-1", 0)
            conn.seedLyricsCache("local:music", "loc-song-1", """{"lines":[{"text":"local lyrics"}]}""", 10_000L)

            // 2. Remote server A — PROTECTED rows across all 5 protected categories:
            // (a) Offline downloads + referenced song/album/artist + featured artist cross-ref
            conn.seedArtist("srv-a", "art-dl", "Download Artist")
            conn.seedArtist("srv-a", "art-dl-feat", "Featured Artist")
            conn.seedAlbum("srv-a", "alb-dl", "Download Album", "art-dl")
            conn.seedAlbumArtistRef("srv-a", "alb-dl", "art-dl-feat")
            conn.seedSong("srv-a", "song-dl", "Download Track", "alb-dl", "art-dl")
            conn.seedSongArtistRef("srv-a", "song-dl", "art-dl-feat")
            conn.execute(
                """
                INSERT INTO offline_downloads (
                    serverId, songId, localFilePath, format, maxBitRateKbps, status,
                    bytesDownloaded, totalBytes, albumId, createdAtEpochMs
                ) VALUES ('srv-a', 'song-dl', '/files/song-dl.flac', 'raw', 0, 'COMPLETED', 1000, 1000, 'alb-dl', 100)
                """.trimIndent(),
            )

            // (b) Device playlist + ordered entries + referenced songs/albums/artists
            conn.seedArtist("srv-a", "art-dp", "Device Playlist Artist")
            conn.seedAlbum("srv-a", "alb-dp", "Device Playlist Album", "art-dp")
            conn.seedSong("srv-a", "song-dp-1", "Device Track 1", "alb-dp", "art-dp")
            conn.seedSong("srv-a", "song-dp-2", "Device Track 2", "alb-dp", "art-dp")
            conn.seedPlaylist("srv-a", "device-playlist:roadtrip", "Road Trip")
            conn.seedPlaylistEntry("srv-a", "device-playlist:roadtrip", "song-dp-2", 0)
            conn.seedPlaylistEntry("srv-a", "device-playlist:roadtrip", "song-dp-1", 1)

            // (c) Playback queue state & items + referenced song/album/artist
            conn.seedArtist("srv-a", "art-q", "Queue Artist")
            conn.seedAlbum("srv-a", "alb-q", "Queue Album", "art-q")
            conn.seedSong("srv-a", "song-q", "Queue Track", "alb-q", "art-q")
            conn.execute(
                """
                INSERT INTO playback_queue_state (
                    serverId, currentIndex, positionMs, repeatMode, isShuffleEnabled, isAutoplayEnabled, updatedAtEpochMs
                ) VALUES ('srv-a', 0, 12000, 'OFF', 0, 0, 500)
                """.trimIndent(),
            )
            conn.execute(
                """
                INSERT INTO playback_queue_items (
                    serverId, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs
                ) VALUES ('srv-a', 0, 'q-item-1', 0, 'PRIMARY', 'song-q', 500)
                """.trimIndent(),
            )

            // (d) Listening history, pending scrobbles, pending star mutations + referenced rows
            conn.seedArtist("srv-a", "art-hist", "History Artist")
            conn.seedAlbum("srv-a", "alb-hist", "History Album", "art-hist")
            conn.seedSong("srv-a", "song-hist", "History Track", "alb-hist", "art-hist")
            conn.execute(
                "INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES ('srv-a', 'song-hist', 600, 120000)",
            )

            conn.seedArtist("srv-a", "art-scrob", "Scrobble Artist")
            conn.seedAlbum("srv-a", "alb-scrob", "Scrobble Album", "art-scrob")
            conn.seedSong("srv-a", "song-scrob", "Scrobble Track", "alb-scrob", "art-scrob")
            conn.execute(
                "INSERT INTO pending_scrobbles (serverId, songId, playedAtEpochMs, retryCount) VALUES ('srv-a', 'song-scrob', 700, 0)",
            )

            conn.seedArtist("srv-a", "art-star", "Starred Artist")
            conn.seedAlbum("srv-a", "alb-star", "Starred Album", "art-star")
            conn.seedSong("srv-a", "song-star", "Starred Track", "alb-star", "art-star")
            conn.execute(
                "INSERT INTO pending_star_mutations (serverId, targetType, targetId, isStarred, createdAtEpochMs) VALUES ('srv-a', 'SONG', 'song-star', 1, 800)",
            )
            conn.execute(
                "INSERT INTO pending_star_mutations (serverId, targetType, targetId, isStarred, createdAtEpochMs) VALUES ('srv-a', 'ALBUM', 'alb-star', 1, 801)",
            )
            conn.execute(
                "INSERT INTO pending_star_mutations (serverId, targetType, targetId, isStarred, createdAtEpochMs) VALUES ('srv-a', 'ARTIST', 'art-star', 1, 802)",
            )

            // (e) User lyrics offsets (even for a song whose lyrics cache gets cleared!)
            conn.execute(
                "INSERT INTO song_lyrics_user_offsets (serverId, songId, userOffsetMs, updatedAtEpochMs) VALUES ('srv-a', 'song-cache-only', 400, 900)",
            )
            conn.execute(
                "INSERT INTO song_lyrics_user_offsets (serverId, songId, userOffsetMs, updatedAtEpochMs) VALUES ('srv-a', 'song-dl', -250, 901)",
            )

            // 3. Remote server A — CLEARABLE cache rows:
            conn.seedArtist("srv-a", "art-cache", "Cached Artist")
            conn.seedAlbum("srv-a", "alb-cache", "Cached Album", "art-cache")
            conn.seedSong("srv-a", "song-cache-only", "Cached Track", "alb-cache", "art-cache")
            conn.seedPlaylist("srv-a", "remote-pl-1", "Server Playlist")
            conn.seedPlaylistEntry("srv-a", "remote-pl-1", "song-cache-only", 0)
            conn.execute(
                "INSERT INTO album_list_entries (serverId, listType, filterKey, albumId, sortOrder) VALUES ('srv-a', 'NEWEST', 'genre=|folder=', 'alb-cache', 0)",
            )
            conn.execute(
                "INSERT INTO remote_keys (serverId, listType, filterKey, nextOffset, lastUpdatedEpochMs, endOfPaginationReached) VALUES ('srv-a', 'NEWEST', 'genre=|folder=', 50, 1000, 0)",
            )
            conn.execute("INSERT INTO genres (serverId, name, songCount, albumCount) VALUES ('srv-a', 'Jazz', 10, 2)")
            conn.execute("INSERT INTO music_folders (serverId, id, name) VALUES ('srv-a', 'f-1', 'Main')")
            conn.seedLyricsCache("srv-a", "song-cache-only", """{"lines":[{"text":"remote cached lyrics"}]}""", 10_000L)
            conn.seedProbe("srv-a", "song-cache-only", "fp-1", """[{"codec":"ALAC"}]""", true, 10_000L, 10_000L, 512L)
            harness.repo.markValidated(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-cache")

            // Estimate before clear should count ONLY clearable ephemeral caches (ledger, lyrics, probe),
            // while estimateLibraryIndexBytes accounts separately for persistent synced catalog tables.
            val before = harness.repo.estimateDatabaseOtherCacheBytes()
            val libraryIndexBefore = harness.repo.estimateLibraryIndexBytes(serverA)
            assertTrue("Expected positive ledger metadata bytes", before.metadataBytes > 0L)
            assertTrue("Expected positive lyrics bytes", before.lyricsBytes > 0L)
            assertTrue("Expected positive probe bytes", before.probeBytes > 0L)
            assertTrue("Expected positive persistent library index bytes", libraryIndexBefore > 0L)
            assertEquals(0L, harness.repo.estimateLibraryIndexBytes(localServer))

            val genBefore = harness.repo.currentGeneration()
            val freed = harness.repo.clearRemoteOtherCache(null)

            assertEquals(genBefore + 1L, harness.repo.currentGeneration())
            assertEquals(before.totalBytes, freed)
            val after = harness.repo.estimateDatabaseOtherCacheBytes()
            assertEquals(0L, after.metadataBytes)
            assertEquals(0L, after.lyricsBytes)
            assertEquals(0L, after.probeBytes)

            // Verify ONLY ephemeral remote caches (lyrics, probe, freshness ledger) were cleared:
            assertEquals(0, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'srv-a'"))
            assertEquals(0, conn.count("SELECT COUNT(*) FROM remote_track_probe_cache WHERE serverId = 'srv-a'"))
            assertEquals(0, conn.count("SELECT COUNT(*) FROM cache_freshness_ledger WHERE serverId = 'srv-a'"))

            // Verify 100% of persistent synced remote catalog index survived routine "Other Cache" clear:
            assertEquals(listOf("song-cache-only"), conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a' AND id = 'song-cache-only'"))
            assertEquals(listOf("alb-cache"), conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a' AND id = 'alb-cache'"))
            assertEquals(listOf("art-cache"), conn.strings("SELECT id FROM artists WHERE serverId = 'srv-a' AND id = 'art-cache'"))
            assertEquals(listOf("remote-pl-1"), conn.strings("SELECT id FROM playlists WHERE serverId = 'srv-a' AND id = 'remote-pl-1'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM album_list_entries WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM remote_keys WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM genres WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM music_folders WHERE serverId = 'srv-a'"))
            assertEquals(libraryIndexBefore, harness.repo.estimateLibraryIndexBytes(serverA))

            // Verify 100% of local library & local lyrics survived:
            assertEquals(listOf("loc-song-1"), conn.strings("SELECT id FROM songs WHERE serverId = 'local:music'"))
            assertEquals(listOf("loc-alb-1"), conn.strings("SELECT id FROM albums WHERE serverId = 'local:music'"))
            assertEquals(listOf("loc-art-1"), conn.strings("SELECT id FROM artists WHERE serverId = 'local:music'"))
            assertEquals(listOf("local-m3u:1"), conn.strings("SELECT id FROM playlists WHERE serverId = 'local:music'"))
            assertEquals(listOf("loc-song-1"), conn.strings("SELECT songId FROM song_lyrics_cache WHERE serverId = 'local:music'"))

            // Verify 100% of protected remote songs, albums, artists, ordered device playlist, queue, history, pending sync, and offsets survived:
            assertEquals(
                setOf("song-dl", "song-dp-1", "song-dp-2", "song-q", "song-hist", "song-scrob", "song-star", "song-cache-only"),
                conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                setOf("alb-dl", "alb-dp", "alb-q", "alb-hist", "alb-scrob", "alb-star", "alb-cache"),
                conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                setOf("art-dl", "art-dl-feat", "art-dp", "art-q", "art-hist", "art-scrob", "art-star", "art-cache"),
                conn.strings("SELECT id FROM artists WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                setOf("device-playlist:roadtrip", "remote-pl-1"),
                conn.strings("SELECT id FROM playlists WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                listOf("song-dp-2", "song-dp-1"),
                conn.strings("SELECT songId FROM playlist_song_cross_ref WHERE serverId = 'srv-a' AND playlistId = 'device-playlist:roadtrip' ORDER BY position ASC"),
            )
            assertEquals(1, conn.count("SELECT COUNT(*) FROM offline_downloads WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM playback_queue_state WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM playback_queue_items WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM listening_history WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM pending_scrobbles WHERE serverId = 'srv-a'"))
            assertEquals(3, conn.count("SELECT COUNT(*) FROM pending_star_mutations WHERE serverId = 'srv-a'"))
            assertEquals(
                listOf("song-cache-only:400", "song-dl:-250"),
                conn.strings("SELECT songId || ':' || userOffsetMs FROM song_lyrics_user_offsets WHERE serverId = 'srv-a' ORDER BY songId ASC"),
            )
        }
    }

    @Test
    fun `clearGeneration blocks stale in-flight markValidated writes and scopes server clear safely`() = runTest {
        openV13Sqlite().use { conn ->
            val now = 50_000L
            val harness = SqliteOtherCacheHarness(conn, clockMs = { now })

            conn.seedLyricsCache("srv-a", "s1", """{"lines":[]}""", 10_000L)
            conn.seedLyricsCache("srv-b", "s2", """{"lines":[]}""", 10_000L)
            conn.seedLyricsCache("local:music", "s3", """{"lines":[]}""", 10_000L)

            val inFlightGen = harness.repo.currentGeneration()

            // Clearing a local server is a strict no-op.
            assertEquals(0L, harness.repo.clearRemoteOtherCache(localServer))
            assertEquals(inFlightGen, harness.repo.currentGeneration())
            assertEquals(1, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'local:music'"))

            // Clearing srv-a leaves srv-b untouched and bumps generation.
            assertTrue(harness.repo.clearRemoteOtherCache(serverA) > 0L)
            assertEquals(inFlightGen + 1L, harness.repo.currentGeneration())
            assertEquals(0, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'srv-a'"))
            assertEquals(1, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'srv-b'"))

            // An in-flight write captured before clear must be rejected by expectedGeneration guard.
            harness.repo.markValidated(
                serverId = serverA,
                kind = CacheResourceKind.ALBUM_TRACKS,
                resourceId = "alb-stale",
                expectedGeneration = inFlightGen,
            )
            assertFalse(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-stale"))
            assertNull(harness.ledgerDao.getEntry("srv-a", "", CacheResourceKind.ALBUM_TRACKS.name, "alb-stale", ""))

            // A fresh write after clear succeeds cleanly.
            harness.repo.markValidated(
                serverId = serverA,
                kind = CacheResourceKind.ALBUM_TRACKS,
                resourceId = "alb-fresh",
                expectedGeneration = harness.repo.currentGeneration(),
            )
            assertTrue(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-fresh"))
        }
    }

    @Test
    fun `ledger enforces completeness, clock rollback, and keeps touchAccessed separate from TTL`() = runTest {
        openV13Sqlite().use { conn ->
            var now = 1_000_000L
            val ttl = 60_000L
            val harness = SqliteOtherCacheHarness(conn, clockMs = { now }, ttlProvider = { ttl })

            // PARTIAL is never authoritative.
            harness.repo.markValidated(
                serverId = serverA,
                kind = CacheResourceKind.ALBUM_TRACKS,
                resourceId = "alb-partial",
                completeness = CacheCompleteness.PARTIAL,
            )
            assertFalse(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-partial"))

            // FULL is authoritative within TTL.
            harness.repo.markValidated(
                serverId = serverA,
                kind = CacheResourceKind.ALBUM_TRACKS,
                resourceId = "alb-full",
                completeness = CacheCompleteness.FULL,
            )
            assertTrue(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-full"))

            // Frequent LRU touches advance lastAccessedAtEpochMs without extending lastValidatedAtEpochMs.
            now = 1_050_000L
            harness.repo.touchAccessed(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-full")
            val touched = harness.ledgerDao.getEntry("srv-a", "", CacheResourceKind.ALBUM_TRACKS.name, "alb-full", "")
            assertNotNull(touched)
            assertEquals(1_000_000L, touched!!.lastValidatedAtEpochMs)
            assertEquals(1_050_000L, touched.lastAccessedAtEpochMs)
            assertTrue(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-full"))

            // Reaching validatedAt + ttl expires even though lastAccessed was only 10s ago.
            now = 1_060_000L
            assertFalse(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-full"))

            // Clock rollback below lastValidatedAtEpochMs also treats entry as stale.
            now = 999_999L
            assertFalse(harness.repo.isFresh(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-full"))
        }
    }

    @Test
    fun `evictToQuota evicts oldest accessed entries to 90 percent while protecting user data`() = runTest {
        openV13Sqlite().use { conn ->
            var now = 10_000L
            val harness = SqliteOtherCacheHarness(conn, clockMs = { now })

            // Seed protected offline download + user offset + local lyrics.
            conn.seedArtist("srv-a", "art-dl", "DL Artist")
            conn.seedAlbum("srv-a", "alb-dl", "DL Album", "art-dl")
            conn.seedSong("srv-a", "song-dl", "DL Song", "alb-dl", "art-dl")
            conn.execute(
                """
                INSERT INTO offline_downloads (
                    serverId, songId, localFilePath, format, maxBitRateKbps, status,
                    bytesDownloaded, totalBytes, albumId, createdAtEpochMs
                ) VALUES ('srv-a', 'song-dl', '/dl/a.flac', 'raw', 0, 'COMPLETED', 100, 100, 'alb-dl', 1)
                """.trimIndent(),
            )
            conn.execute(
                "INSERT INTO song_lyrics_user_offsets (serverId, songId, userOffsetMs, updatedAtEpochMs) VALUES ('srv-a', 'lyr-old', 350, 100)",
            )
            conn.seedLyricsCache("local:music", "loc-1", "L".repeat(2_000), 100L)

            // Seed 3 remote lyrics with distinct LRU access timestamps (old < mid < new).
            conn.seedLyricsCache("srv-a", "lyr-old", "A".repeat(1_000), 1_000L)
            conn.seedLyricsCache("srv-a", "lyr-mid", "B".repeat(1_000), 2_000L)
            conn.seedLyricsCache("srv-a", "lyr-new", "C".repeat(1_000), 3_000L)

            // Seed 3 remote probes with distinct LRU access timestamps.
            conn.seedProbe("srv-a", "prb-old", "fp1", """[{"codec":"ALAC"}]""", true, 1_000L, 1_000L, 1_000L)
            conn.seedProbe("srv-a", "prb-mid", "fp2", """[{"codec":"ALAC"}]""", true, 2_000L, 2_000L, 1_000L)
            conn.seedProbe("srv-a", "prb-new", "fp3", """[{"codec":"ALAC"}]""", true, 3_000L, 3_000L, 1_000L)

            // Seed 2 synced remote albums + 3 freshness ledger entries with distinct access times.
            conn.seedAlbum("srv-a", "alb-old", "Old Album ".repeat(40), null)
            conn.seedSong("srv-a", "s-old", "Old Song ".repeat(40), "alb-old", null)
            now = 1_000L
            harness.repo.markValidated(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-old")

            conn.seedAlbum("srv-a", "alb-mid", "Mid Album ".repeat(40), null)
            now = 3_000L
            harness.repo.markValidated(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-mid")

            conn.seedAlbum("srv-a", "alb-new", "New Album ".repeat(40), null)
            conn.seedSong("srv-a", "s-new", "New Song ".repeat(40), "alb-new", null)
            now = 5_000L
            harness.repo.markValidated(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-new")

            val tightAllocation = OtherCacheQuotaAllocation(
                totalLimitBytes = 10_000L,
                remoteArtworkBytes = 5_000L,
                metadataBytes = 200L, // 3 ledger rows = 480B; 90% of 200 = 180B -> evicts old & mid ledger rows, keeps alb-new ledger
                lyricsBytes = 1_400L, // 90% = 1_260 -> evicts lyr-old & lyr-mid, keeps lyr-new
                probeBytes = 1_200L, // 90% = 1_080 -> evicts prb-old & prb-mid, keeps prb-new
                localPreviewBytes = 1_000L,
            )

            val freed = harness.repo.evictToQuota(tightAllocation)
            assertTrue("Expected quota eviction to free bytes", freed > 0L)

            val after = harness.repo.estimateDatabaseOtherCacheBytes()
            assertTrue("Lyrics bytes (${after.lyricsBytes}) should be <= 90% target", after.lyricsBytes <= 1_260L)
            assertTrue("Probe bytes (${after.probeBytes}) should be <= 90% target", after.probeBytes <= 1_080L)
            assertTrue("Metadata ledger bytes (${after.metadataBytes}) should be <= 90% target", after.metadataBytes <= 180L)

            // Most recently accessed ephemeral entries survived while oldest were evicted.
            assertEquals(listOf("lyr-new"), conn.strings("SELECT songId FROM song_lyrics_cache WHERE serverId = 'srv-a'"))
            assertEquals(listOf("prb-new"), conn.strings("SELECT songId FROM remote_track_probe_cache WHERE serverId = 'srv-a'"))
            assertEquals(listOf("alb-new"), conn.strings("SELECT resourceId FROM cache_freshness_ledger WHERE serverId = 'srv-a'"))

            // Persistent synced catalog rows (songs & albums) MUST NEVER be evicted by evictToQuota!
            assertTrue("alb-old must remain in persistent catalog", "alb-old" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))
            assertTrue("s-old must remain in persistent catalog", "s-old" in conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'"))
            assertTrue("alb-new must remain in persistent catalog", "alb-new" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))
            assertTrue("s-new must remain in persistent catalog", "s-new" in conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'"))

            // All protected rows remained untouched.
            assertTrue("song-dl must be protected", "song-dl" in conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'"))
            assertTrue("alb-dl must be protected", "alb-dl" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))
            assertEquals(listOf("loc-1"), conn.strings("SELECT songId FROM song_lyrics_cache WHERE serverId = 'local:music'"))
            assertEquals(listOf("lyr-old:350"), conn.strings("SELECT songId || ':' || userOffsetMs FROM song_lyrics_user_offsets WHERE serverId = 'srv-a'"))
        }
    }

    private fun openV13Sqlite(): Connection {
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        val v13Path = "com.amplayer.navidrome.core.database.AmPlayerDatabase/13.json"
        val raw = OtherCacheProtectionTest::class.java.getResource("/$v13Path")?.readText()
            ?: listOf(File("schemas/$v13Path"), File("core/database/schemas/$v13Path")).first { it.isFile }.readText()
        val v13 = Json.parseToJsonElement(raw).jsonObject
        val db = v13.getValue("database").jsonObject
        for (item in db.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            conn.execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                conn.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) {
                conn.execute(trigger.jsonPrimitive.content)
            }
        }
        conn.execute("PRAGMA foreign_keys = ON")
        return conn
    }

    @Test
    fun `starred rows and daily reco items plus referenced albums and artists are protected globally and per server`() = runTest {
        openV13Sqlite().use { conn ->
            val harness = SqliteOtherCacheHarness(conn, clockMs = { 100_000L })

            // Server A: locally starred song (no pending_star_mutations) + its album, primary artist, featured artist, and album featured artist
            conn.seedArtist("srv-a", "art-star-song", "Starred Song Artist")
            conn.seedArtist("srv-a", "art-star-song-feat", "Starred Song Featured")
            conn.seedArtist("srv-a", "art-star-song-alb-feat", "Starred Song Album Featured")
            conn.seedAlbum("srv-a", "alb-star-song", "Album Of Starred Song", "art-star-song")
            conn.seedAlbumArtistRef("srv-a", "alb-star-song", "art-star-song-alb-feat")
            conn.seedSong("srv-a", "song-star-local", "Locally Starred Song", "alb-star-song", "art-star-song", isStarred = true)
            conn.seedSongArtistRef("srv-a", "song-star-local", "art-star-song-feat")

            // Server A: directly starred album (unstarred songs inside it) + its primary & featured artists
            conn.seedArtist("srv-a", "art-star-alb", "Starred Album Artist")
            conn.seedArtist("srv-a", "art-star-alb-feat", "Starred Album Featured")
            conn.seedAlbum("srv-a", "alb-star-only", "Directly Starred Album", "art-star-alb", isStarred = true)
            conn.seedAlbumArtistRef("srv-a", "alb-star-only", "art-star-alb-feat")
            conn.seedSong("srv-a", "song-in-star-alb", "Unstarred Song In Starred Album", "alb-star-only", "art-star-alb")

            // Server A: directly starred artist with no starred albums or songs
            conn.seedArtist("srv-a", "art-star-only", "Directly Starred Artist", isStarred = true)

            // Server A: song referenced by daily_reco_items + its album and artists
            conn.seedArtist("srv-a", "art-reco", "Daily Reco Artist")
            conn.seedArtist("srv-a", "art-reco-feat", "Daily Reco Featured")
            conn.seedAlbum("srv-a", "alb-reco", "Daily Reco Album", "art-reco")
            conn.seedSong("srv-a", "song-reco", "Daily Reco Song", "alb-reco", "art-reco")
            conn.seedSongArtistRef("srv-a", "song-reco", "art-reco-feat")
            conn.seedDailyRecoItem("srv-a", "all", day = 20200L, position = 0, songId = "song-reco")

            // Server A: unprotected clearable rows (including one whose id collides with a protected row on srv-b)
            conn.seedArtist("srv-a", "art-clear", "Clearable Artist")
            conn.seedAlbum("srv-a", "alb-clear", "Clearable Album", "art-clear")
            conn.seedSong("srv-a", "song-clear", "Clearable Song", "alb-clear", "art-clear")
            conn.seedArtist("srv-a", "shared-id", "Unstarred Shared Artist A")
            conn.seedAlbum("srv-a", "shared-id", "Unstarred Shared Album A", "shared-id")
            conn.seedSong("srv-a", "shared-id", "Unstarred Shared Song A", "shared-id", "shared-id")

            // Server B: protected rows sharing the same 'shared-id' to verify server isolation
            conn.seedArtist("srv-b", "shared-id", "Starred Shared Artist B", isStarred = true)
            conn.seedAlbum("srv-b", "shared-id", "Starred Shared Album B", "shared-id", isStarred = true)
            conn.seedSong("srv-b", "shared-id", "Starred Shared Song B", "shared-id", "shared-id", isStarred = true)
            conn.seedDailyRecoItem("srv-b", "all", day = 20200L, position = 0, songId = "shared-id")

            // Plugin source: locally starred song & daily reco item
            conn.seedArtist("plugin:demo", "p-art-star", "Plugin Artist")
            conn.seedAlbum("plugin:demo", "p-alb-star", "Plugin Album", "p-art-star")
            conn.seedSong("plugin:demo", "p-song-star", "Plugin Starred Track", "p-alb-star", "p-art-star", isStarred = true)
            conn.seedSong("plugin:demo", "p-song-clear", "Plugin Clearable Track", "p-alb-star", "p-art-star")

            // Verify oldest-unprotected eviction queries exclude starred & daily-reco rows
            val evictableSongIdsA = harness.ledgerDao.getOldestUnprotectedRemoteSongs(100)
                .filter { it.serverId == "srv-a" }.map { it.id }.toSet()
            assertEquals(setOf("song-in-star-alb", "song-clear", "shared-id"), evictableSongIdsA)
            val evictableAlbumIdsA = harness.ledgerDao.getOldestUnprotectedRemoteAlbums(100)
                .filter { it.serverId == "srv-a" }.map { it.id }.toSet()
            assertEquals(setOf("alb-clear", "shared-id"), evictableAlbumIdsA)

            // Per-server targeted deletions protect starred songs, daily_reco_items songs, and starred/referenced albums
            harness.ledgerDao.deleteUnprotectedSongsByIds("srv-a", listOf("song-star-local", "song-reco", "song-clear"))
            assertEquals(
                setOf("song-star-local", "song-reco", "song-in-star-alb", "shared-id"),
                conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'").toSet(),
            )
            harness.ledgerDao.deleteUnprotectedSongsForAlbum("srv-a", "alb-star-song")
            harness.ledgerDao.deleteUnprotectedSongsForAlbum("srv-a", "alb-reco")
            harness.ledgerDao.deleteUnprotectedAlbumById("srv-a", "alb-star-only")
            harness.ledgerDao.deleteUnprotectedAlbumById("srv-a", "alb-star-song")
            harness.ledgerDao.deleteUnprotectedAlbumById("srv-a", "alb-reco")
            assertTrue("song-star-local must survive album song prune", "song-star-local" in conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'"))
            assertTrue("song-reco must survive album song prune", "song-reco" in conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'"))
            assertTrue("alb-star-only must survive deleteUnprotectedAlbumById", "alb-star-only" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))
            assertTrue("alb-star-song must survive deleteUnprotectedAlbumById", "alb-star-song" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))
            assertTrue("alb-reco must survive deleteUnprotectedAlbumById", "alb-reco" in conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'"))

            // Per-server catalog rebuild delete on srv-a deletes unprotected rows (including srv-a's unstarred shared-id)
            // while keeping all starred + daily_reco rows and leaving srv-b and plugin:demo untouched.
            harness.ledgerDao.deleteUnprotectedRemoteSongs("srv-a")
            harness.ledgerDao.deleteUnprotectedRemoteAlbums("srv-a")
            harness.ledgerDao.deleteUnprotectedRemoteArtists("srv-a")

            assertEquals(
                setOf("song-star-local", "song-reco"),
                conn.strings("SELECT id FROM songs WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                setOf("alb-star-song", "alb-star-only", "alb-reco"),
                conn.strings("SELECT id FROM albums WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(
                setOf(
                    "art-star-song",
                    "art-star-song-feat",
                    "art-star-song-alb-feat",
                    "art-star-alb",
                    "art-star-alb-feat",
                    "art-star-only",
                    "art-reco",
                    "art-reco-feat",
                ),
                conn.strings("SELECT id FROM artists WHERE serverId = 'srv-a'").toSet(),
            )
            assertEquals(0L, harness.ledgerDao.estimateClearableSongsBytes("srv-a"))
            assertEquals(0L, harness.ledgerDao.estimateClearableAlbumsBytes("srv-a"))
            assertEquals(0L, harness.ledgerDao.estimateClearableArtistsBytes("srv-a"))

            // Global delete (serverId = null) deletes plugin:demo's unstarred song while keeping starred rows across all servers
            harness.ledgerDao.deleteUnprotectedRemoteSongs(null)
            harness.ledgerDao.deleteUnprotectedRemoteAlbums(null)
            harness.ledgerDao.deleteUnprotectedRemoteArtists(null)

            assertEquals(listOf("shared-id"), conn.strings("SELECT id FROM songs WHERE serverId = 'srv-b'"))
            assertEquals(listOf("shared-id"), conn.strings("SELECT id FROM albums WHERE serverId = 'srv-b'"))
            assertEquals(listOf("shared-id"), conn.strings("SELECT id FROM artists WHERE serverId = 'srv-b'"))
            assertEquals(listOf("p-song-star"), conn.strings("SELECT id FROM songs WHERE serverId = 'plugin:demo'"))
            assertEquals(listOf("p-alb-star"), conn.strings("SELECT id FROM albums WHERE serverId = 'plugin:demo'"))
            assertEquals(listOf("p-art-star"), conn.strings("SELECT id FROM artists WHERE serverId = 'plugin:demo'"))
            assertEquals(0L, harness.ledgerDao.estimateClearableSongsBytes(null))
            assertEquals(0L, harness.ledgerDao.estimateClearableAlbumsBytes(null))
            assertEquals(0L, harness.ledgerDao.estimateClearableArtistsBytes(null))
        }
    }

    @Test
    fun `large catalog estimation and deletion execute in linear time without correlated nested loops`() = runTest {
        openV13Sqlite().use { conn ->
            val harness = SqliteOtherCacheHarness(conn, clockMs = { 100_000L })

            // Verify SQLite query plans use materialized CTEs + indexed LEFT-JOIN anti-joins with ZERO
            // correlated subqueries on both estimation and deletion queries (avoiding SQLite's O(N * M)
            // multi-column row-value NOT IN NULL-check scan).
            val estimateQueries = listOf(
                OtherCacheSql.ESTIMATE_CLEARABLE_SONGS_BYTES_SQL,
                OtherCacheSql.ESTIMATE_CLEARABLE_ALBUMS_BYTES_SQL,
                OtherCacheSql.ESTIMATE_CLEARABLE_ARTISTS_BYTES_SQL,
            )
            val deleteQueries = listOf(
                OtherCacheSql.DELETE_UNPROTECTED_REMOTE_SONGS_SQL,
                OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ALBUMS_SQL,
                OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ARTISTS_SQL,
            )
            for (serverFilter in listOf<String?>(null, "srv-a")) {
                for (sql in estimateQueries + deleteQueries) {
                    val planLines = conn.queryListNamed("EXPLAIN QUERY PLAN $sql", mapOf("serverId" to serverFilter)) { rs ->
                        rs.getString(4)
                    }
                    assertFalse(
                        "Query plan must not contain CORRELATED subqueries:\n${planLines.joinToString("\n")}",
                        planLines.any { it.contains("CORRELATED", ignoreCase = true) },
                    )
                    assertTrue(
                        "Query plan must use indexed LEFT-JOIN anti-join:\n${planLines.joinToString("\n")}",
                        planLines.any {
                            it.contains("AUTOMATIC COVERING INDEX", ignoreCase = true) &&
                                it.contains("LEFT-JOIN", ignoreCase = true)
                        },
                    )
                }
                for (sql in deleteQueries) {
                    val planLines = conn.queryListNamed("EXPLAIN QUERY PLAN $sql", mapOf("serverId" to serverFilter)) { rs ->
                        rs.getString(4)
                    }
                    assertTrue(
                        "Delete query plan must delete via direct rowid seek:\n${planLines.joinToString("\n")}",
                        planLines.any { it.contains("INTEGER PRIMARY KEY (rowid=?)", ignoreCase = true) },
                    )
                }
            }

            // Seed a large realistic catalog (2,000 artists, 4,000 albums, 20,000 songs + history/queue/downloads).
            conn.autoCommit = false
            try {
                conn.prepareStatement(
                    "INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles) VALUES ('srv-a', ?, ?, 2, 0, '[]')",
                ).use { st ->
                    for (i in 0 until 2_000) {
                        st.setString(1, "art-$i")
                        st.setString(2, "Artist $i")
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.prepareStatement(
                    """
                    INSERT INTO albums (
                        serverId, id, title, displayArtist, artistId, genres, songCount, durationSec,
                        playCount, isStarred, isCompilation, discTitles
                    ) VALUES ('srv-a', ?, ?, 'Artist', ?, '[]', 5, 900, 0, 0, 0, '{}')
                    """.trimIndent(),
                ).use { st ->
                    for (i in 0 until 4_000) {
                        st.setString(1, "alb-$i")
                        st.setString(2, "Album $i")
                        st.setString(3, "art-${i % 2_000}")
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.prepareStatement(
                    """
                    INSERT INTO songs (
                        serverId, id, title, albumId, displayArtist, artistId, discNumber, durationMs,
                        sizeBytes, playCount, isStarred, isExplicit, composers
                    ) VALUES ('srv-a', ?, ?, ?, 'Artist', ?, 1, 180000, 1024, 0, 0, 0, '[]')
                    """.trimIndent(),
                ).use { st ->
                    for (i in 0 until 20_000) {
                        val alb = i % 4_000
                        st.setString(1, "song-$i")
                        st.setString(2, "Song $i")
                        st.setString(3, "alb-$alb")
                        st.setString(4, "art-${alb % 2_000}")
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.prepareStatement(
                    "INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES ('srv-a', ?, ?, 120000)",
                ).use { st ->
                    for (i in 0 until 200) {
                        st.setString(1, "song-$i")
                        st.setLong(2, 1_000L + i)
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.prepareStatement(
                    """
                    INSERT INTO playback_queue_items (
                        serverId, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs
                    ) VALUES ('srv-a', ?, ?, ?, 'PRIMARY', ?, 500)
                    """.trimIndent(),
                ).use { st ->
                    for (i in 0 until 100) {
                        st.setInt(1, i)
                        st.setString(2, "q-$i")
                        st.setInt(3, i)
                        st.setString(4, "song-${200 + i}")
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.seedPlaylist("srv-a", "device-playlist:favs", "Favs")
                conn.prepareStatement(
                    "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('srv-a', 'device-playlist:favs', ?, ?)",
                ).use { st ->
                    for (i in 0 until 50) {
                        st.setString(1, "song-${300 + i}")
                        st.setInt(2, i)
                        st.addBatch()
                    }
                    st.executeBatch()
                }
                conn.commit()
            } finally {
                conn.autoCommit = true
            }

            // Timed library index & other-cache estimation must finish far below O(N^2) blowup times.
            val startNs = System.nanoTime()
            val indexBytes = harness.repo.estimateLibraryIndexBytes(null)
            val estimated = harness.repo.estimateDatabaseOtherCacheBytes(null)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("Expected positive persistent library index bytes", indexBytes > 0L)
            assertEquals(0L, estimated.metadataBytes)
            assertTrue("Large-catalog estimation took ${elapsedMs}ms (must be < 2000ms)", elapsedMs < 2_000L)

            // Routine clearRemoteOtherCache preserves all 20,000 synced songs, 4,000 albums, 2,000 artists.
            harness.repo.clearRemoteOtherCache(null)
            assertEquals(20_000, conn.count("SELECT COUNT(*) FROM songs WHERE serverId = 'srv-a'"))
            assertEquals(4_000, conn.count("SELECT COUNT(*) FROM albums WHERE serverId = 'srv-a'"))
            assertEquals(2_000, conn.count("SELECT COUNT(*) FROM artists WHERE serverId = 'srv-a'"))

            // Explicit catalog rebuild SQL (used by rebuildServerCatalogIndex) deletes unprotected catalog
            // rapidly in linear time while protecting all 350 referenced songs/albums/artists.
            val rebuildStartNs = System.nanoTime()
            harness.ledgerDao.deleteUnprotectedRemoteSongs("srv-a")
            harness.ledgerDao.deleteUnprotectedRemoteAlbums("srv-a")
            harness.ledgerDao.deleteUnprotectedRemoteArtists("srv-a")
            val rebuildElapsedMs = (System.nanoTime() - rebuildStartNs) / 1_000_000L
            assertTrue("Large-catalog rebuild delete took ${rebuildElapsedMs}ms (must be < 5000ms)", rebuildElapsedMs < 5_000L)
            assertEquals(350, conn.count("SELECT COUNT(*) FROM songs WHERE serverId = 'srv-a'"))
            assertEquals(350, conn.count("SELECT COUNT(*) FROM albums WHERE serverId = 'srv-a'"))
            assertEquals(350, conn.count("SELECT COUNT(*) FROM artists WHERE serverId = 'srv-a'"))
        }
    }

    @Test
    fun `concurrent estimateDatabaseOtherCacheBytes calls coalesce into a single in-flight query`() = runTest {
        openV13Sqlite().use { conn ->
            val baseLedger = JdbcCacheFreshnessLedgerDao(conn)
            baseLedger.upsert(
                CacheFreshnessLedgerEntity(
                    serverId = "srv-a",
                    folderScope = "",
                    resourceKind = CacheResourceKind.ALBUM_TRACKS.name,
                    resourceId = "alb-1",
                    variant = "",
                    lastValidatedAtEpochMs = 100_000L,
                    lastAccessedAtEpochMs = 100_000L,
                    lastAttemptAtEpochMs = 100_000L,
                    retryNotBeforeEpochMs = 0L,
                    completeness = CacheCompleteness.FULL.name,
                    etag = null,
                    approxBytes = 160L,
                    generation = 0L,
                ),
            )
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var queryRuns = 0
            val gatedLedger = object : CacheFreshnessLedgerDao by baseLedger {
                override suspend fun estimateRemoteMetadataLedgerBytes(serverId: String?): Long {
                    queryRuns++
                    entered.complete(Unit)
                    release.await()
                    return baseLedger.estimateRemoteMetadataLedgerBytes(serverId)
                }
            }
            val repo = RoomOtherCacheRepository(
                ledgerDao = gatedLedger,
                lyricsCacheDao = JdbcLyricsCacheDao(conn),
                probeDao = JdbcRemoteTrackProbeDao(conn),
                runInTransaction = { it() },
                clockMs = { 100_000L },
            )

            val callers = List(5) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    repo.estimateDatabaseOtherCacheBytes(null)
                }
            }
            entered.await()
            release.complete(Unit)
            val results = callers.awaitAll()
            assertEquals(1, queryRuns)
            assertEquals(1, results.distinct().size)
            assertTrue(results.first().metadataBytes > 0L)
        }
    }

    @Test
    fun `estimateDatabaseOtherCacheBytesByServer groups lyrics probe and metadata per server and isolates plugin clear`() = runTest {
        openV13Sqlite().use { conn ->
            val pluginA = ServerId.forPlugin("alpha")
            val pluginB = ServerId.forPlugin("beta")
            val harness = SqliteOtherCacheHarness(conn, clockMs = { 200_000L })

            // Local library must be excluded from breakdown and clearing
            conn.seedLyricsCache("local:music", "loc-1", """{"lines":["local"]}""", 10_000L)
            harness.repo.markValidated(localServer, CacheResourceKind.ALBUM_TRACKS, resourceId = "loc-alb")

            // Subsonic server A: metadata + lyrics + probe
            conn.seedLyricsCache(serverA.value, "s-a1", """{"lines":["subsonic-lyrics"]}""", 10_000L)
            conn.seedProbe(serverA.value, "s-a1", "fp-a1", """[{"codec":"FLAC"}]""", true, 10_000L, 10_000L, 420L)
            harness.repo.markValidated(serverA, CacheResourceKind.ALBUM_TRACKS, resourceId = "alb-a1")

            // Plugin A: lyrics + probe + metadata
            conn.seedLyricsCache(pluginA.value, "p-a1", """{"lines":["plugin-a-lyrics-123456"]}""", 10_000L)
            conn.seedProbe(pluginA.value, "p-a1", "fp-pa1", """[{"codec":"FLAC"}]""", true, 10_000L, 10_000L, 640L)
            harness.repo.markValidated(pluginA, CacheResourceKind.HOME_DYNAMIC_FEED, resourceId = "home")

            // Plugin B: lyrics only
            conn.seedLyricsCache(pluginB.value, "p-b1", """{"lines":["plugin-b"]}""", 10_000L)

            val byServer = harness.repo.estimateDatabaseOtherCacheBytesByServer()
            assertFalse("Local server must never appear in remote breakdown", byServer.containsKey(localServer.value))
            assertEquals(setOf(serverA.value, pluginA.value, pluginB.value), byServer.keys)
            assertEquals(harness.repo.estimateDatabaseOtherCacheBytes(serverA).totalBytes, byServer[serverA.value])
            assertEquals(harness.repo.estimateDatabaseOtherCacheBytes(pluginA).totalBytes, byServer[pluginA.value])
            assertEquals(harness.repo.estimateDatabaseOtherCacheBytes(pluginB).totalBytes, byServer[pluginB.value])
            assertEquals(harness.repo.estimateDatabaseOtherCacheBytes(null).totalBytes, byServer.values.sum())

            // Clearing plugin:alpha removes ONLY plugin:alpha (e.g. single-source clear or uninstall cleanup)
            val expectedPluginAFreed = byServer.getValue(pluginA.value)
            val freedPluginA = harness.repo.clearRemoteOtherCache(pluginA)
            assertEquals(expectedPluginAFreed, freedPluginA)

            val afterPluginAClear = harness.repo.estimateDatabaseOtherCacheBytesByServer()
            assertFalse(afterPluginAClear.containsKey(pluginA.value))
            assertEquals(byServer[serverA.value], afterPluginAClear[serverA.value])
            assertEquals(byServer[pluginB.value], afterPluginAClear[pluginB.value])
            assertEquals(1, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'local:music'"))

            // Clearing null wipes all remaining remote sources while preserving local:music
            val freedAll = harness.repo.clearRemoteOtherCache(null)
            assertEquals(afterPluginAClear.values.sum(), freedAll)
            assertTrue(harness.repo.estimateDatabaseOtherCacheBytesByServer().isEmpty())
            assertEquals(1, conn.count("SELECT COUNT(*) FROM song_lyrics_cache WHERE serverId = 'local:music'"))
        }
    }

    private class SqliteOtherCacheHarness(
        private val conn: Connection,
        clockMs: () -> Long,
        ttlProvider: (CacheResourceKind) -> Long = { 60_000L },
    ) {
        val ledgerDao = JdbcCacheFreshnessLedgerDao(conn)
        val lyricsDao = JdbcLyricsCacheDao(conn)
        val probeDao = JdbcRemoteTrackProbeDao(conn)
        val repo = RoomOtherCacheRepository(
            ledgerDao = ledgerDao,
            lyricsCacheDao = lyricsDao,
            probeDao = probeDao,
            runInTransaction = { block -> block() },
            clockMs = clockMs,
            ttlProvider = ttlProvider,
        )
    }

    private class JdbcCacheFreshnessLedgerDao(private val conn: Connection) : CacheFreshnessLedgerDao {
        override suspend fun upsert(entry: CacheFreshnessLedgerEntity) {
            conn.prepareStatement(
                """
                INSERT OR REPLACE INTO cache_freshness_ledger (
                    serverId, folderScope, resourceKind, resourceId, variant,
                    lastValidatedAtEpochMs, lastAccessedAtEpochMs, lastAttemptAtEpochMs,
                    retryNotBeforeEpochMs, completeness, etag, approxBytes, generation
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
            ).use { st ->
                st.setString(1, entry.serverId)
                st.setString(2, entry.folderScope)
                st.setString(3, entry.resourceKind)
                st.setString(4, entry.resourceId)
                st.setString(5, entry.variant)
                st.setLong(6, entry.lastValidatedAtEpochMs)
                st.setLong(7, entry.lastAccessedAtEpochMs)
                st.setLong(8, entry.lastAttemptAtEpochMs)
                st.setLong(9, entry.retryNotBeforeEpochMs)
                st.setString(10, entry.completeness)
                if (entry.etag == null) st.setNull(11, Types.VARCHAR) else st.setString(11, entry.etag)
                st.setLong(12, entry.approxBytes)
                st.setLong(13, entry.generation)
                st.executeUpdate()
            }
        }

        override suspend fun getEntry(
            serverId: String,
            folderScope: String,
            resourceKind: String,
            resourceId: String,
            variant: String,
        ): CacheFreshnessLedgerEntity? = conn.prepareStatement(
            """
            SELECT serverId, folderScope, resourceKind, resourceId, variant,
                   lastValidatedAtEpochMs, lastAccessedAtEpochMs, lastAttemptAtEpochMs,
                   retryNotBeforeEpochMs, completeness, etag, approxBytes, generation
            FROM cache_freshness_ledger
            WHERE serverId = ? AND folderScope = ? AND resourceKind = ? AND resourceId = ? AND variant = ?
            LIMIT 1
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, folderScope)
            st.setString(3, resourceKind)
            st.setString(4, resourceId)
            st.setString(5, variant)
            st.executeQuery().use { rs ->
                if (!rs.next()) return null
                CacheFreshnessLedgerEntity(
                    serverId = rs.getString(1),
                    folderScope = rs.getString(2),
                    resourceKind = rs.getString(3),
                    resourceId = rs.getString(4),
                    variant = rs.getString(5),
                    lastValidatedAtEpochMs = rs.getLong(6),
                    lastAccessedAtEpochMs = rs.getLong(7),
                    lastAttemptAtEpochMs = rs.getLong(8),
                    retryNotBeforeEpochMs = rs.getLong(9),
                    completeness = rs.getString(10),
                    etag = rs.getString(11),
                    approxBytes = rs.getLong(12),
                    generation = rs.getLong(13),
                )
            }
        }

        override suspend fun touchAccessed(
            serverId: String,
            folderScope: String,
            resourceKind: String,
            resourceId: String,
            variant: String,
            accessedAtEpochMs: Long,
        ) {
            conn.prepareStatement(
                """
                UPDATE cache_freshness_ledger SET lastAccessedAtEpochMs = ?
                WHERE serverId = ? AND folderScope = ? AND resourceKind = ? AND resourceId = ? AND variant = ?
                """.trimIndent(),
            ).use { st ->
                st.setLong(1, accessedAtEpochMs)
                st.setString(2, serverId)
                st.setString(3, folderScope)
                st.setString(4, resourceKind)
                st.setString(5, resourceId)
                st.setString(6, variant)
                st.executeUpdate()
            }
        }

        override suspend fun deleteEntry(
            serverId: String,
            folderScope: String,
            resourceKind: String,
            resourceId: String,
            variant: String,
        ) {
            conn.prepareStatement(
                """
                DELETE FROM cache_freshness_ledger
                WHERE serverId = ? AND folderScope = ? AND resourceKind = ? AND resourceId = ? AND variant = ?
                """.trimIndent(),
            ).use { st ->
                st.setString(1, serverId)
                st.setString(2, folderScope)
                st.setString(3, resourceKind)
                st.setString(4, resourceId)
                st.setString(5, variant)
                st.executeUpdate()
            }
        }

        override suspend fun deleteByServer(serverId: String) {
            conn.execNamed("DELETE FROM cache_freshness_ledger WHERE serverId = :serverId", mapOf("serverId" to serverId))
        }

        override suspend fun deleteByServerAndKind(serverId: String, resourceKind: String) {
            conn.execNamed(
                "DELETE FROM cache_freshness_ledger WHERE serverId = :serverId AND resourceKind = :resourceKind",
                mapOf("serverId" to serverId, "resourceKind" to resourceKind),
            )
        }

        override suspend fun deleteByServerKindAndResource(serverId: String, resourceKind: String, resourceId: String) {
            conn.execNamed(
                "DELETE FROM cache_freshness_ledger WHERE serverId = :serverId AND resourceKind = :resourceKind AND resourceId = :resourceId",
                mapOf("serverId" to serverId, "resourceKind" to resourceKind, "resourceId" to resourceId),
            )
        }

        override suspend fun deleteByServerAndResource(serverId: String, resourceId: String) {
            conn.execNamed(
                "DELETE FROM cache_freshness_ledger WHERE serverId = :serverId AND resourceId = :resourceId",
                mapOf("serverId" to serverId, "resourceId" to resourceId),
            )
        }

        override suspend fun deleteRemote(serverId: String?) {
            conn.execNamed(
                "DELETE FROM cache_freshness_ledger WHERE serverId NOT GLOB 'local:*' AND (:serverId IS NULL OR serverId = :serverId)",
                mapOf("serverId" to serverId),
            )
        }

        override suspend fun getOldestRemoteEntries(resourceKinds: List<String>, limit: Int): List<CacheFreshnessLedgerEntity> {
            val sql = """
                SELECT serverId, folderScope, resourceKind, resourceId, variant,
                       lastValidatedAtEpochMs, lastAccessedAtEpochMs, lastAttemptAtEpochMs,
                       retryNotBeforeEpochMs, completeness, etag, approxBytes, generation
                FROM cache_freshness_ledger
                WHERE serverId NOT GLOB 'local:*' AND resourceKind IN (:resourceKinds)
                ORDER BY lastAccessedAtEpochMs ASC, lastValidatedAtEpochMs ASC
                LIMIT :limit
            """.trimIndent()
            return conn.queryListNamed(sql, mapOf("resourceKinds" to resourceKinds, "limit" to limit)) { rs ->
                CacheFreshnessLedgerEntity(
                    serverId = rs.getString(1),
                    folderScope = rs.getString(2),
                    resourceKind = rs.getString(3),
                    resourceId = rs.getString(4),
                    variant = rs.getString(5),
                    lastValidatedAtEpochMs = rs.getLong(6),
                    lastAccessedAtEpochMs = rs.getLong(7),
                    lastAttemptAtEpochMs = rs.getLong(8),
                    retryNotBeforeEpochMs = rs.getLong(9),
                    completeness = rs.getString(10),
                    etag = rs.getString(11),
                    approxBytes = rs.getLong(12),
                    generation = rs.getLong(13),
                )
            }
        }

        override suspend fun deleteRemoteLyricsCache(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_LYRICS_CACHE_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteRemoteKeys(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_KEYS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteRemoteAlbumListEntries(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_ALBUM_LIST_ENTRIES_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteRemoteGenres(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_GENRES_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteRemoteMusicFolders(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_MUSIC_FOLDERS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteRemoteNonDevicePlaylists(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_NON_DEVICE_PLAYLISTS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteUnprotectedRemoteSongs(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_SONGS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteUnprotectedRemoteAlbums(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ALBUMS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteUnprotectedRemoteArtists(serverId: String?) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_REMOTE_ARTISTS_SQL, mapOf("serverId" to serverId))

        override suspend fun deleteUnprotectedSongsByIds(serverId: String, songIds: List<String>) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_SONGS_BY_IDS_SQL, mapOf("serverId" to serverId, "songIds" to songIds))

        override suspend fun deleteUnprotectedSongsForAlbum(serverId: String, albumId: String) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_SONGS_FOR_ALBUM_SQL, mapOf("serverId" to serverId, "albumId" to albumId))

        override suspend fun deleteUnprotectedAlbumById(serverId: String, albumId: String) =
            conn.execNamed(OtherCacheSql.DELETE_UNPROTECTED_ALBUM_BY_ID_SQL, mapOf("serverId" to serverId, "albumId" to albumId))

        override suspend fun deleteRemoteNonDevicePlaylistById(serverId: String, playlistId: String) =
            conn.execNamed(OtherCacheSql.DELETE_REMOTE_NON_DEVICE_PLAYLIST_BY_ID_SQL, mapOf("serverId" to serverId, "playlistId" to playlistId))

        override suspend fun estimateRemoteLyricsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_LYRICS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteLyricsBytesByServer(): List<ServerCacheBytesRow> =
            conn.queryListNamed(OtherCacheSql.ESTIMATE_REMOTE_LYRICS_BYTES_BY_SERVER_SQL, emptyMap()) { rs ->
                ServerCacheBytesRow(rs.getString(1), rs.getLong(2))
            }

        override suspend fun estimateClearableSongsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_CLEARABLE_SONGS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateClearableAlbumsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_CLEARABLE_ALBUMS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateClearableArtistsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_CLEARABLE_ARTISTS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateClearablePlaylistsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_CLEARABLE_PLAYLISTS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateClearablePlaylistRefsBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_CLEARABLE_PLAYLIST_REFS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteListEntriesBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_LIST_ENTRIES_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteKeysBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_KEYS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteGenresBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_GENRES_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteMusicFoldersBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_MUSIC_FOLDERS_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteMetadataLedgerBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun estimateRemoteMetadataLedgerBytesByServer(): List<ServerCacheBytesRow> =
            conn.queryListNamed(OtherCacheSql.ESTIMATE_REMOTE_METADATA_LEDGER_BYTES_BY_SERVER_SQL, emptyMap()) { rs ->
                ServerCacheBytesRow(rs.getString(1), rs.getLong(2))
            }

        override suspend fun estimateRemoteLibraryIndexBytes(serverId: String?): Long =
            conn.queryLongNamed(OtherCacheSql.ESTIMATE_REMOTE_LIBRARY_INDEX_BYTES_SQL, mapOf("serverId" to serverId))

        override suspend fun getOldestRemoteLyricsForEviction(limit: Int): List<EvictableLyricsRow> =
            conn.queryListNamed(OtherCacheSql.SELECT_OLDEST_REMOTE_LYRICS_FOR_EVICTION_SQL, mapOf("limit" to limit)) { rs ->
                EvictableLyricsRow(rs.getString(1), rs.getString(2), rs.getLong(3))
            }

        override suspend fun getOldestUnprotectedRemoteSongs(limit: Int): List<EvictableServerEntityId> =
            conn.queryListNamed(OtherCacheSql.SELECT_OLDEST_UNPROTECTED_REMOTE_SONGS_SQL, mapOf("limit" to limit)) { rs ->
                EvictableServerEntityId(rs.getString(1), rs.getString(2))
            }

        override suspend fun getOldestUnprotectedRemoteAlbums(limit: Int): List<EvictableServerEntityId> =
            conn.queryListNamed(OtherCacheSql.SELECT_OLDEST_UNPROTECTED_REMOTE_ALBUMS_SQL, mapOf("limit" to limit)) { rs ->
                EvictableServerEntityId(rs.getString(1), rs.getString(2))
            }

        override suspend fun getOldestRemoteNonDevicePlaylists(limit: Int): List<EvictableServerEntityId> =
            conn.queryListNamed(OtherCacheSql.SELECT_OLDEST_REMOTE_NON_DEVICE_PLAYLISTS_SQL, mapOf("limit" to limit)) { rs ->
                EvictableServerEntityId(rs.getString(1), rs.getString(2))
            }
    }

    private class JdbcLyricsCacheDao(private val conn: Connection) : LyricsCacheDao {
        override suspend fun upsert(entry: SongLyricsCacheEntity) = error("Unused")
        override suspend fun getBySongId(serverId: String, songId: String): SongLyricsCacheEntity? = error("Unused")
        override fun observeBySongId(serverId: String, songId: String): Flow<SongLyricsCacheEntity?> = error("Unused")
        override suspend fun updateUserOffsetMs(serverId: String, songId: String, userOffsetMs: Long): Int = error("Unused")
        override suspend fun deleteBySongId(serverId: String, songId: String) {
            conn.execNamed(
                "DELETE FROM song_lyrics_cache WHERE serverId = :serverId AND songId = :songId",
                mapOf("serverId" to serverId, "songId" to songId),
            )
        }
        override suspend fun deleteByServer(serverId: String) {
            conn.execNamed("DELETE FROM song_lyrics_cache WHERE serverId = :serverId", mapOf("serverId" to serverId))
        }
    }

    private class JdbcRemoteTrackProbeDao(private val conn: Connection) : RemoteTrackProbeDao {
        override suspend fun upsert(entry: RemoteTrackProbeEntity) = error("Unused")
        override suspend fun getBySongId(serverId: String, songId: String): RemoteTrackProbeEntity? = error("Unused")
        override suspend fun touchAccessed(serverId: String, songId: String, accessedAtEpochMs: Long) = error("Unused")
        override suspend fun deleteBySongId(serverId: String, songId: String) {
            conn.execNamed(
                "DELETE FROM remote_track_probe_cache WHERE serverId = :serverId AND songId = :songId",
                mapOf("serverId" to serverId, "songId" to songId),
            )
        }
        override suspend fun deleteByServer(serverId: String) {
            conn.execNamed("DELETE FROM remote_track_probe_cache WHERE serverId = :serverId", mapOf("serverId" to serverId))
        }
        override suspend fun deleteRemote(serverId: String?) {
            conn.execNamed(
                "DELETE FROM remote_track_probe_cache WHERE serverId NOT GLOB 'local:*' AND (:serverId IS NULL OR serverId = :serverId)",
                mapOf("serverId" to serverId),
            )
        }
        override suspend fun getOldestRemoteProbes(limit: Int): List<RemoteTrackProbeEntity> = conn.queryListNamed(
            """
            SELECT serverId, songId, sourceFingerprint, payloadJson, isSupported,
                   validatedAtEpochMs, lastAccessedAtEpochMs, approxBytes
            FROM remote_track_probe_cache
            WHERE serverId NOT GLOB 'local:*'
            ORDER BY lastAccessedAtEpochMs ASC, validatedAtEpochMs ASC
            LIMIT :limit
            """.trimIndent(),
            mapOf("limit" to limit),
        ) { rs ->
            RemoteTrackProbeEntity(
                serverId = rs.getString(1),
                songId = rs.getString(2),
                sourceFingerprint = rs.getString(3),
                payloadJson = rs.getString(4),
                isSupported = rs.getInt(5) != 0,
                validatedAtEpochMs = rs.getLong(6),
                lastAccessedAtEpochMs = rs.getLong(7),
                approxBytes = rs.getLong(8),
            )
        }

        override suspend fun estimateRemoteBytes(serverId: String?): Long = conn.queryLongNamed(
            """
            SELECT COALESCE(
                SUM(
                    CASE WHEN approxBytes > 0 THEN approxBytes
                    ELSE LENGTH(CAST(payloadJson AS BLOB)) + LENGTH(CAST(sourceFingerprint AS BLOB)) + 128
                    END
                ),
                0
            )
            FROM remote_track_probe_cache
            WHERE serverId NOT GLOB 'local:*'
              AND (:serverId IS NULL OR serverId = :serverId)
            """.trimIndent(),
            mapOf("serverId" to serverId),
        )

        override suspend fun estimateRemoteBytesByServer(): List<ServerCacheBytesRow> = conn.queryListNamed(
            """
            SELECT
                serverId,
                COALESCE(
                    SUM(
                        CASE WHEN approxBytes > 0 THEN approxBytes
                        ELSE LENGTH(CAST(payloadJson AS BLOB)) + LENGTH(CAST(sourceFingerprint AS BLOB)) + 128
                        END
                    ),
                    0
                ) AS totalBytes
            FROM remote_track_probe_cache
            WHERE serverId NOT GLOB 'local:*'
            GROUP BY serverId
            """.trimIndent(),
            emptyMap(),
        ) { rs ->
            ServerCacheBytesRow(rs.getString(1), rs.getLong(2))
        }
    }

    private fun Connection.seedArtist(
        serverId: String,
        id: String,
        name: String,
        isStarred: Boolean = false,
    ) {
        prepareStatement(
            "INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles) VALUES (?, ?, ?, 1, ?, '[]')",
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, id)
            st.setString(3, name)
            st.setInt(4, if (isStarred) 1 else 0)
            st.executeUpdate()
        }
    }

    private fun Connection.seedAlbum(
        serverId: String,
        id: String,
        title: String,
        artistId: String?,
        isStarred: Boolean = false,
    ) {
        prepareStatement(
            """
            INSERT INTO albums (
                serverId, id, title, displayArtist, artistId, genres, songCount, durationSec,
                playCount, isStarred, isCompilation, discTitles
            ) VALUES (?, ?, ?, 'Artist', ?, '[]', 1, 180, 0, ?, 0, '{}')
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, id)
            st.setString(3, title)
            if (artistId == null) st.setNull(4, Types.VARCHAR) else st.setString(4, artistId)
            st.setInt(5, if (isStarred) 1 else 0)
            st.executeUpdate()
        }
    }

    private fun Connection.seedAlbumArtistRef(serverId: String, albumId: String, artistId: String) {
        prepareStatement(
            "INSERT INTO album_artist_cross_ref (serverId, albumId, artistId, artistName, role, position) VALUES (?, ?, ?, 'Art', 'ARTIST', 0)",
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, albumId)
            st.setString(3, artistId)
            st.executeUpdate()
        }
    }

    private fun Connection.seedSong(
        serverId: String,
        id: String,
        title: String,
        albumId: String?,
        artistId: String?,
        isStarred: Boolean = false,
    ) {
        prepareStatement(
            """
            INSERT INTO songs (
                serverId, id, title, albumId, displayArtist, artistId, discNumber, durationMs,
                sizeBytes, playCount, isStarred, isExplicit, composers
            ) VALUES (?, ?, ?, ?, 'Artist', ?, 1, 180000, 1024, 0, ?, 0, '[]')
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, id)
            st.setString(3, title)
            if (albumId == null) st.setNull(4, Types.VARCHAR) else st.setString(4, albumId)
            if (artistId == null) st.setNull(5, Types.VARCHAR) else st.setString(5, artistId)
            st.setInt(6, if (isStarred) 1 else 0)
            st.executeUpdate()
        }
    }

    private fun Connection.seedDailyRecoItem(
        serverId: String,
        folderKey: String,
        day: Long,
        position: Int,
        songId: String,
    ) {
        prepareStatement(
            """
            INSERT OR IGNORE INTO daily_reco_sources (serverId, kind, lifecycleToken, state)
            VALUES (?, 'REMOTE', 'tok-1', 'ACTIVE')
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.executeUpdate()
        }
        prepareStatement(
            """
            INSERT OR IGNORE INTO daily_reco_scope_state (
                serverId, folderKey, lastAccessAtMs, algorithmVersion, requestSeq, catalogEpoch
            ) VALUES (?, ?, 1000, 3, 1, 1)
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, folderKey)
            st.executeUpdate()
        }
        prepareStatement(
            """
            INSERT OR IGNORE INTO daily_reco_snapshots (
                serverId, folderKey, day, revision, state, algorithmVersion, generatedAtMs,
                zoneId, manualOrdinal, itemCount, coldUpgradeUsed, repairUsed, catalogEpoch
            ) VALUES (?, ?, ?, 1, 'READY', 3, 1000, 'UTC', 0, 1, 0, 0, 1)
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, folderKey)
            st.setLong(3, day)
            st.executeUpdate()
        }
        prepareStatement(
            """
            INSERT INTO daily_reco_items (serverId, folderKey, day, position, songId, lane)
            VALUES (?, ?, ?, ?, ?, 'FAMILIAR')
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, folderKey)
            st.setLong(3, day)
            st.setInt(4, position)
            st.setString(5, songId)
            st.executeUpdate()
        }
    }

    private fun Connection.seedSongArtistRef(serverId: String, songId: String, artistId: String) {
        prepareStatement(
            "INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position) VALUES (?, ?, ?, 'Art', 'ARTIST', 0)",
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, songId)
            st.setString(3, artistId)
            st.executeUpdate()
        }
    }

    private fun Connection.seedPlaylist(serverId: String, id: String, name: String) {
        prepareStatement(
            "INSERT INTO playlists (serverId, id, name, isPublic, songCount, durationSec, isSmart, isReadOnly) VALUES (?, ?, ?, 0, 1, 180, 0, 0)",
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, id)
            st.setString(3, name)
            st.executeUpdate()
        }
    }

    private fun Connection.seedPlaylistEntry(serverId: String, playlistId: String, songId: String, position: Int) {
        prepareStatement(
            "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES (?, ?, ?, ?)",
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, playlistId)
            st.setString(3, songId)
            st.setInt(4, position)
            st.executeUpdate()
        }
    }

    private fun Connection.seedLyricsCache(serverId: String, songId: String, payload: String, cachedAt: Long) {
        prepareStatement(
            """
            INSERT INTO song_lyrics_cache (
                serverId, songId, source, offsetMs, isSynced, rawPayload, cachedAtEpochMs, userOffsetMs, formatVersion
            ) VALUES (?, ?, 'OPEN_SUBSONIC_STRUCTURED', 0, 1, ?, ?, 0, 2)
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, songId)
            st.setString(3, payload)
            st.setLong(4, cachedAt)
            st.executeUpdate()
        }
    }

    private fun Connection.seedProbe(
        serverId: String,
        songId: String,
        fingerprint: String,
        payloadJson: String,
        isSupported: Boolean,
        validatedAt: Long,
        lastAccessedAt: Long,
        approxBytes: Long,
    ) {
        prepareStatement(
            """
            INSERT INTO remote_track_probe_cache (
                serverId, songId, sourceFingerprint, payloadJson, isSupported,
                validatedAtEpochMs, lastAccessedAtEpochMs, approxBytes
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { st ->
            st.setString(1, serverId)
            st.setString(2, songId)
            st.setString(3, fingerprint)
            st.setString(4, payloadJson)
            st.setInt(5, if (isSupported) 1 else 0)
            st.setLong(6, validatedAt)
            st.setLong(7, lastAccessedAt)
            st.setLong(8, approxBytes)
            st.executeUpdate()
        }
    }
}

private val NAMED_PARAM_REGEX = Regex(":([A-Za-z_][A-Za-z0-9_]*)")

private fun compileNamedSql(sql: String, params: Map<String, Any?>): Pair<String, List<Any?>> {
    val bound = ArrayList<Any?>()
    val compiled = NAMED_PARAM_REGEX.replace(sql) { match ->
        val name = match.groupValues[1]
        val value = params[name]
        if (value is List<*>) {
            value.forEach { bound += it }
            value.joinToString(",") { "?" }
        } else {
            bound += value
            "?"
        }
    }
    return compiled to bound
}

private fun Connection.bindAndPrepare(sql: String, params: Map<String, Any?>) =
    compileNamedSql(sql, params).let { (compiled, values) ->
        prepareStatement(compiled).apply {
            values.forEachIndexed { idx, value ->
                val pos = idx + 1
                when (value) {
                    null -> setNull(pos, Types.VARCHAR)
                    is String -> setString(pos, value)
                    is Int -> setInt(pos, value)
                    is Long -> setLong(pos, value)
                    is Boolean -> setInt(pos, if (value) 1 else 0)
                    else -> setObject(pos, value)
                }
            }
        }
    }

private fun Connection.execNamed(sql: String, params: Map<String, Any?>) {
    bindAndPrepare(sql, params).use { it.executeUpdate() }
}

private fun Connection.queryLongNamed(sql: String, params: Map<String, Any?>): Long =
    bindAndPrepare(sql, params).use { st ->
        st.executeQuery().use { rs -> if (rs.next()) rs.getLong(1) else 0L }
    }

private fun <T> Connection.queryListNamed(
    sql: String,
    params: Map<String, Any?>,
    mapper: (java.sql.ResultSet) -> T,
): List<T> = bindAndPrepare(sql, params).use { st ->
    st.executeQuery().use { rs ->
        buildList {
            while (rs.next()) add(mapper(rs))
        }
    }
}

private fun Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

private fun Connection.strings(sql: String): List<String> = createStatement().use { st ->
    st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
}

private fun Connection.count(sql: String): Int = createStatement().use { st ->
    st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else 0 }
}
