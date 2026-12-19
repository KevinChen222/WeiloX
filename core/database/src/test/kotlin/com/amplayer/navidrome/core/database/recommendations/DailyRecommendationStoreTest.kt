package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.AlbumSignalRow
import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.DailyRecommendationEventRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationItemKey
import com.amplayer.navidrome.core.database.dao.ExposedSongDayRow
import com.amplayer.navidrome.core.database.dao.GenreSongCountRow
import com.amplayer.navidrome.core.database.dao.LegacyHistoryRow
import com.amplayer.navidrome.core.database.dao.RowIdRange
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationAffinityEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationStoreTest {
    private val serverA = ServerId("server-a")
    private val serverB = ServerId("server-b")
    private val localServer = ServerId("local:music")
    private val now = Instant.parse("2025-05-01T12:00:00Z").toEpochMilli()
    private val day = DailyRecommendationRollover.epochDay(now, ZoneOffset.UTC)

    @Test
    fun `observe resolves up to 8 distinct scoped hero albums in ranked order and refreshes on new revision`() = runTest {
        withStore { conn, store, notify ->
            // Seed 10 albums on serverA + 1 identically-ID'd album on serverB (isolation check)
            for (i in 1..10) {
                conn.insertAlbum(serverA.value, "alb-$i", "Album $i", "Artist $i", genres = """["Jazz"]""")
                conn.insertAlbumArtist(serverA.value, "alb-$i", "ar-$i", "Artist $i")
                conn.insertSong(serverA.value, "s-$i", "Song $i", albumId = "alb-$i", bpm = 100 + i)
            }
            // Extra song on alb-1 to test distinct deduplication
            conn.insertSong(serverA.value, "s-1b", "Song 1B", albumId = "alb-1")
            conn.insertAlbum(serverB.value, "alb-1", "Foreign Album 1", "Foreign Artist", genres = """["Metal"]""")
            conn.insertAlbumArtist(serverB.value, "alb-1", "ar-foreign", "Foreign Artist")

            val token = requireNotNull(store.activate(serverA))
            val claim1 = requireNotNull(store.prepare(serverA, "all", day, token))
            val items1 = listOf(
                PublishedDailyItem("s-9", "FAMILIAR", "STARRED"),
                PublishedDailyItem("s-1", "ADJACENT", "SIMILAR"),
                PublishedDailyItem("s-1b", "EXPLORE", "DISCOVERY"), // duplicate album alb-1
                PublishedDailyItem("s-7", "FAMILIAR", "FREQUENT"),
                PublishedDailyItem("s-5", "ADJACENT", "GENRE"),
                PublishedDailyItem("s-3", "EXPLORE", "ERA"),
                PublishedDailyItem("s-2", "FAMILIAR", "PLAYLIST"),
                PublishedDailyItem("s-4", "ADJACENT", "BPM_MATCH"),
                PublishedDailyItem("s-6", "EXPLORE", "ARTIST"),
                PublishedDailyItem("s-8", "FAMILIAR", "COMPOSER_LABEL"),
            )
            assertTrue(
                store.publishItems(
                    claim = claim1,
                    generatedAtMs = now,
                    zoneId = "UTC",
                    manualOrdinal = 0,
                    algorithmVersion = 2,
                    provisional = false,
                    items = items1,
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )
            notify()

            val snap1 = requireNotNull(store.observe(serverA, "all", day, null, emptyList()).first())
            // Max 10 (MAX_HERO_ALBUMS + 2) distinct candidate albums so Slot 0 dedupe still fills the shelf; foreign serverB never leaks
            assertEquals(listOf("alb-9", "alb-1", "alb-7", "alb-5", "alb-3", "alb-2", "alb-4", "alb-6", "alb-8"), snap1.albums.map { it.id })
            assertEquals("Artist 1", snap1.albums[1].albumArtists.single().name)
            assertEquals(listOf("Jazz"), snap1.albums[1].genres.toList())
            assertEquals("STARRED", snap1.itemReasonCodes["s-9"])
            assertEquals("FAMILIAR", snap1.itemLanes["s-9"])
            assertEquals("BPM_MATCH", snap1.itemReasonCodes["s-4"])

            // Publish revision 2 ("New Mix") -> albums update in lockstep!
            val claim2 = requireNotNull(store.prepare(serverA, "all", day, token))
            assertTrue(
                store.publishItems(
                    claim = claim2,
                    generatedAtMs = now + 60_000L,
                    zoneId = "UTC",
                    manualOrdinal = 1,
                    algorithmVersion = 2,
                    provisional = false,
                    items = listOf(
                        PublishedDailyItem("s-10", "FAMILIAR", "STARRED"),
                        PublishedDailyItem("s-2", "ADJACENT", "GENRE"),
                    ),
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )
            notify()

            val snap2 = requireNotNull(store.observe(serverA, "all", day, null, emptyList()).first())
            assertEquals(claim2.revision, snap2.revision)
            assertEquals(listOf("alb-10", "alb-2"), snap2.albums.map { it.id })
        }
    }

    @Test
    fun `readInput enriches albumSignals, starredArtists, userPlaylists, coldStartHistory, and fixes folder and local bias`() = runTest {
        withStore { conn, store, _ ->
            // Online folder scope test: seed 300 songs where the starred & playlist songs sort LAST by id ("zzz-*")
            conn.insertAlbum(serverA.value, "alb-star", "Starred Alb", "Art", isStarred = true, playCount = 50, year = 1998)
            conn.insertArtist(serverA.value, "art-star", "Starred Art", isStarred = true)
            conn.insertArtist(serverB.value, "art-foreign", "Foreign Art", isStarred = true)
            for (i in 1..270) {
                val id = "a-%03d".format(i)
                conn.insertSong(serverA.value, id, "Track $i")
                conn.insertFolderMembership(serverA.value, id, "f1")
            }
            conn.insertSong(serverA.value, "zzz-star", "Hidden Favorite", albumId = "alb-star", isStarred = true, bpm = 124)
            conn.insertFolderMembership(serverA.value, "zzz-star", "f1")
            conn.insertSong(serverA.value, "zzz-pl", "Playlist Track", albumId = "alb-star")
            conn.insertFolderMembership(serverA.value, "zzz-pl", "f1")
            conn.insertSong(serverA.value, "zzz-smart", "Smart Track")
            conn.insertFolderMembership(serverA.value, "zzz-smart", "f1")
            conn.insertSong(serverA.value, "zzz-hist", "Legacy Track")
            conn.insertFolderMembership(serverA.value, "zzz-hist", "f1")

            conn.insertPlaylist(serverA.value, "pl-user", "User Mix", isSmart = false)
            conn.insertPlaylistSong(serverA.value, "pl-user", "zzz-pl", 0)
            conn.insertPlaylist(serverA.value, "pl-smart", "Smart Mix", isSmart = true)
            conn.insertPlaylistSong(serverA.value, "pl-smart", "zzz-smart", 0)
            conn.insertListeningHistory(serverA.value, "zzz-hist", now - 5 * DAY_MS)

            val token = requireNotNull(store.activate(serverA))
            val claim = requireNotNull(store.prepare(serverA, "folder:f1", day, token))
            val inputs = store.readInput(claim, "f1", emptyList(), nowMs = now)
            val ids = inputs.songs.map { it.id }.toSet()
            assertTrue("Folder starred song must not be missed past 256 cursor", "zzz-star" in ids)
            assertTrue("Folder playlist song must not be missed past 256 cursor", "zzz-pl" in ids)
            assertTrue("Legacy history song must be included on cold start", "zzz-hist" in ids)
            assertEquals(true, inputs.albumSignals["alb-star"]?.isStarred)
            assertEquals(50L, inputs.albumSignals["alb-star"]?.playCount)
            assertEquals(1998, inputs.albumSignals["alb-star"]?.year)
            assertEquals(setOf("art-star"), inputs.starredArtistIds)
            assertEquals(setOf("zzz-pl"), inputs.userPlaylistSongIds)
            assertEquals(now - 5 * DAY_MS, inputs.legacyHistoryTimestamps["zzz-hist"])
            assertEquals(124, inputs.songs.first { it.id == "zzz-star" }.bpm)

            // Once 10 positive events exist, legacyHistoryTimestamps is skipped!
            for (i in 1..10) {
                store.recordListen(
                    serverA, token, "ev-$i", "a-%03d".format(i), now - i * 10_000L, 45_000L,
                    DailyRecommendationListenEventEntity.COMPLETED,
                )
            }
            val warmClaim = requireNotNull(store.prepare(serverA, "folder:f1", day, token))
            val warmInputs = store.readInput(warmClaim, "f1", emptyList(), nowMs = now)
            assertTrue("Legacy history must not be queried once >= 10 positive events exist", warmInputs.legacyHistoryTimestamps.isEmpty())

            // Local scope sampling bias check
            conn.insertLocalRoot(localServer.value, "root-1")
            for (i in 1..270) {
                val id = "l-%03d".format(i)
                conn.insertSong(localServer.value, id, "Local $i")
                conn.insertLocalEntry(localServer.value, "root-1", id)
            }
            conn.insertSong(localServer.value, "zzz-local-star", "Local Star", isStarred = true)
            conn.insertLocalEntry(localServer.value, "root-1", "zzz-local-star")
            val localToken = requireNotNull(store.activate(localServer))
            val localClaim = requireNotNull(store.prepare(localServer, "local", day, localToken))
            val localInputs = store.readInput(localClaim, null, listOf("root-1"), nowMs = now)
            assertTrue("Local starred song must be included past 256 cursor", localInputs.songs.any { it.id == "zzz-local-star" })
        }
    }

    @Test
    fun `dislikeAndRemoveFromSnapshot, intent events, upsert upgrade, and topAffinityGenres work atomically`() = runTest {
        withStore { conn, store, _ ->
            conn.insertAlbum(serverA.value, "alb-1", "Alb 1", "Art 1")
            conn.insertAlbum(serverA.value, "alb-2", "Alb 2", "Art 2")
            conn.insertSong(serverA.value, "s1", "One", albumId = "alb-1")
            conn.insertSong(serverA.value, "s2", "Two", albumId = "alb-2")
            conn.insertSong(serverA.value, "s3", "Three", albumId = "alb-2")
            conn.insertSongGenre(serverA.value, "s1", "Dream Pop")
            conn.insertSongGenre(serverA.value, "s2", "Post-Rock")

            val token = requireNotNull(store.activate(serverA))
            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            assertTrue(
                store.publishItems(
                    claim = claim,
                    generatedAtMs = now,
                    zoneId = "UTC",
                    manualOrdinal = 0,
                    algorithmVersion = 2,
                    provisional = false,
                    items = listOf(
                        PublishedDailyItem("s1", "FAMILIAR", "STARRED"),
                        PublishedDailyItem("s2", "ADJACENT", "GENRE"),
                        PublishedDailyItem("s3", "EXPLORE", "DISCOVERY"),
                    ),
                    folderId = null,
                    enabledRootIds = emptyList(),
                    genreAffinity = mapOf("genre:dream pop" to 0.9, "genre:post-rock" to 0.5),
                ),
            )

            assertEquals(listOf("Dream Pop", "Post-Rock"), store.topAffinityGenres(serverA, "all", limit = 2))

            // Wrong token rejected
            assertFalse(store.dislikeAndRemoveFromSnapshot(serverA, "all", day, "wrong-token", "s1", now + 1_000L))

            // Valid dislike atomically removes s1, compacts positions 0..1, updates count & revision, records DISLIKE
            val beforeRev = requireNotNull(store.observe(serverA, "all", day, null, emptyList()).first()).revision
            assertTrue(store.dislikeAndRemoveFromSnapshot(serverA, "all", day, token, "s1", now + 2_000L))
            val after = requireNotNull(store.observe(serverA, "all", day, null, emptyList()).first())
            assertEquals(listOf("s2", "s3"), after.songs.map { it.id })
            assertEquals(2, after.itemCount)
            assertTrue(after.revision > beforeRev)
            assertEquals(listOf("alb-2"), after.albums.map { it.id })
            assertEquals(listOf(0, 1), conn.queryPositions(serverA.value, "all", day))

            // Record intent event & QUALIFIED -> COMPLETED upsert on same eventId
            assertTrue(store.recordIntentEvent(serverA, "s2", DailyRecommendationListenEventEntity.PLAY_NEXT, now + 3_000L))
            store.recordListen(serverA, token, "same-ev", "s2", now - 1_000L, 30_000L, DailyRecommendationListenEventEntity.QUALIFIED)
            store.recordListen(serverA, token, "same-ev", "s2", now - 1_000L, 170_000L, DailyRecommendationListenEventEntity.COMPLETED)

            val claim2 = requireNotNull(store.prepare(serverA, "all", day, token))
            val refreshed = store.readInput(claim2, null, emptyList(), nowMs = now + 5_000L)
            val upgraded = refreshed.events.filter { it.eventId == "same-ev" }
            assertEquals(1, upgraded.size)
            assertEquals(DailyRecommendationListenEventEntity.COMPLETED, upgraded.single().outcome)
            assertEquals(170_000L, upgraded.single().heardMs)
            assertTrue(refreshed.events.any { it.songId == "s1" && it.outcome == DailyRecommendationListenEventEntity.DISLIKE })
            assertTrue(refreshed.events.any { it.songId == "s2" && it.outcome == DailyRecommendationListenEventEntity.PLAY_NEXT })
        }
    }

    @Test
    fun `readInput does not open a write transaction`() = runTest {
        var txCount = 0
        withStore(onTransaction = { txCount++ }) { conn, store, _ ->
            conn.insertSong(serverA.value, "s1", "Track 1", isStarred = true)
            val token = requireNotNull(store.activate(serverA))
            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            txCount = 0
            val inputs = store.readInput(claim, null, emptyList(), nowMs = now)
            assertEquals(listOf("s1"), inputs.songs.map { it.id })
            assertEquals("readInput must not open a Room write transaction", 0, txCount)
        }
    }

    @Test
    fun `recordIntents writes a deduplicated batch in a single transaction and enforces authorization`() = runTest {
        var txCount = 0
        withStore(onTransaction = { txCount++ }) { conn, store, _ ->
            conn.insertSong(serverA.value, "s1", "Track 1")
            conn.insertSong(serverA.value, "s2", "Track 2")
            conn.insertSong(serverA.value, "s3", "Track 3")

            val token = requireNotNull(store.activate(serverA))

            // Invalid inputs short-circuit before opening a transaction
            txCount = 0
            assertFalse(store.recordIntents(serverA, emptyList(), DailyRecommendationListenEventEntity.PLAY_NEXT, now))
            assertFalse(store.recordIntents(serverA, listOf(" ", ""), DailyRecommendationListenEventEntity.PLAY_NEXT, now))
            assertFalse(store.recordIntents(serverA, listOf("s1"), DailyRecommendationListenEventEntity.COMPLETED, now))
            assertFalse(store.recordIntents(serverA, listOf("s1"), DailyRecommendationListenEventEntity.PLAY_NEXT, -1L))
            assertEquals("Invalid batch intent calls must not open transactions", 0, txCount)

            // Valid batch writes all distinct non-blank songIds inside ONE transaction
            assertTrue(
                store.recordIntents(
                    serverId = serverA,
                    songIds = listOf("s1", "s2", "s1", " ", "s3"),
                    outcome = DailyRecommendationListenEventEntity.PLAY_NEXT,
                    occurredAtMs = now + 1_000L,
                ),
            )
            assertEquals("Batch recordIntents must use exactly one transaction", 1, txCount)

            // Wrong token is rejected
            assertFalse(
                store.recordIntents(
                    serverId = serverA,
                    songIds = listOf("s1"),
                    outcome = DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST,
                    occurredAtMs = now + 2_000L,
                    token = "wrong-token",
                ),
            )

            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            val inputs = store.readInput(claim, null, emptyList(), nowMs = now + 5_000L)
            val recorded = inputs.events.filter { it.outcome == DailyRecommendationListenEventEntity.PLAY_NEXT }
            assertEquals(setOf("s1", "s2", "s3"), recorded.map { it.songId }.toSet())
            assertEquals(3, recorded.size)
            assertTrue(inputs.events.none { it.outcome == DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST })

            // Revoked source rejects batch intents
            store.revoke(serverA)
            assertFalse(
                store.recordIntents(
                    serverId = serverA,
                    songIds = listOf("s1", "s2"),
                    outcome = DailyRecommendationListenEventEntity.PLAY_NEXT,
                    occurredAtMs = now + 6_000L,
                ),
            )
        }
    }

    @Test
    fun `readInput populates off-pool signalSongs and unifies cold-start threshold with Ranker`() = runTest {
        withStore { conn, store, _ ->
            // Seed 350 songs: a-001..a-260 fill the 256 cursor sample; z-001..z-090 sit past the cursor
            for (i in 1..260) {
                conn.insertSong(serverA.value, "a-%03d".format(i), "Filler $i")
            }
            conn.insertAlbum(serverA.value, "alb-offpool", "Offpool Album", "Offpool Artist", year = 1994)
            for (i in 1..90) {
                conn.insertSong(
                    serverA.value,
                    "z-%03d".format(i),
                    "Event Track $i",
                    albumId = if (i == 90) "alb-offpool" else null,
                )
            }
            conn.insertSong(serverA.value, "z-legacy", "Legacy Track")
            conn.insertListeningHistory(serverA.value, "z-legacy", now - 5 * DAY_MS)

            val token = requireNotNull(store.activate(serverA))
            // 10 COMPLETED events on the SAME song on the SAME day -> capped at 3 (< 10 cold start!),
            // plus 1 QUALIFIED event with heardMs = 0 (rejected) -> still cold start!
            for (i in 1..10) {
                store.recordListen(
                    serverA, token, "same-day-$i", "a-001", now - i * 1_000L, 45_000L,
                    DailyRecommendationListenEventEntity.COMPLETED,
                )
            }
            store.recordListen(
                serverA, token, "zero-heard", "a-002", now - 20_000L, 0L,
                DailyRecommendationListenEventEntity.QUALIFIED,
            )
            val coldClaim = requireNotNull(store.prepare(serverA, "all", day, token))
            val coldInputs = store.readInput(coldClaim, null, emptyList(), nowMs = now, zoneId = ZoneOffset.UTC)
            assertTrue(
                "Per-song-day cap (3) + zero-heard rejection means < 10 accepted positive events; legacy history must load",
                "z-legacy" in coldInputs.legacyHistoryTimestamps,
            )

            // Record events on 80 distinct z-* songs (z-001..z-080) with z-090 oldest so z-090 falls outside the 64 recent cap
            store.recordListen(
                serverA, token, "ev-old-90", "z-090", now - 20 * DAY_MS, 50_000L,
                DailyRecommendationListenEventEntity.COMPLETED,
            )
            for (i in 1..75) {
                store.recordListen(
                    serverA, token, "ev-recent-$i", "z-%03d".format(i), now - i * 1_000L, 50_000L,
                    DailyRecommendationListenEventEntity.COMPLETED,
                )
            }
            val warmClaim = requireNotNull(store.prepare(serverA, "all", day, token))
            val warmInputs = store.readInput(warmClaim, null, emptyList(), nowMs = now, zoneId = ZoneOffset.UTC)
            assertTrue("Warm start (>= 10 accepted positive events) skips legacy history", warmInputs.legacyHistoryTimestamps.isEmpty())
            assertFalse("z-090 should be outside the 64 recent candidate cap", warmInputs.songs.any { it.id == "z-090" })
            assertTrue("Off-pool event song z-090 must be returned in signalSongs", warmInputs.signalSongs.any { it.id == "z-090" })
            assertEquals("Off-pool album signal must also be populated", 1994, warmInputs.albumSignals["alb-offpool"]?.year)
        }
    }

    @Test
    fun `dislike events survive 90-day window, pruning, and trim caps`() = runTest {
        withStore { conn, store, _ ->
            conn.insertSong(serverA.value, "s-disliked", "Disliked Song")
            conn.insertSong(serverA.value, "s-expired", "Expired Normal Song")
            conn.insertSong(serverA.value, "s-recent", "Recent Normal Song")

            val token = requireNotNull(store.activate(serverA))
            // 400-day-old DISLIKE (well beyond 90-day retention)
            store.recordListen(
                serverA, token, "ev-dislike-old", "s-disliked", now - 400 * DAY_MS, 0L,
                DailyRecommendationListenEventEntity.DISLIKE,
            )
            // 100-day-old normal event (should be pruned)
            store.recordListen(
                serverA, token, "ev-normal-expired", "s-expired", now - 100 * DAY_MS, 40_000L,
                DailyRecommendationListenEventEntity.COMPLETED,
            )
            // Recent normal event
            store.recordListen(
                serverA, token, "ev-normal-recent", "s-recent", now - DAY_MS, 40_000L,
                DailyRecommendationListenEventEntity.COMPLETED,
            )

            store.prune(serverA, day, now)
            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            val inputs = store.readInput(claim, null, emptyList(), nowMs = now)
            val eventIds = inputs.events.map { it.eventId }.toSet()
            assertTrue("Old DISLIKE must survive prune and 90-day cutoff", "ev-dislike-old" in eventIds)
            assertFalse("Expired non-DISLIKE event must be pruned", "ev-normal-expired" in eventIds)
            assertTrue("Recent normal event must be present", "ev-normal-recent" in eventIds)

            // Also verify trimListenEvents (maxEvents = 1) never trims DISLIKE
            val dao = JdbcDailyRecommendationDao(conn)
            store.recordListen(
                serverA, token, "ev-normal-recent-2", "s-recent", now - 2 * DAY_MS, 40_000L,
                DailyRecommendationListenEventEntity.COMPLETED,
            )
            dao.trimListenEvents(serverA.value, maxEvents = 1, batchSize = 10)
            val remainingDislikes = dao.dislikeEvents(serverA.value, now)
            assertEquals(listOf("ev-dislike-old"), remainingDislikes.map { it.eventId })
        }
    }

    @Test
    fun `starred and playlist candidate sampling prioritizes recent stars and rotates deterministically by day`() = runTest {
        withStore { conn, store, _ ->
            // Seed 300 neutral filler songs (f-001..f-300) so cursor sampling (256) doesn't pull s-* or p-*
            for (i in 1..300) {
                conn.insertSong(serverA.value, "f-%03d".format(i), "Filler $i")
            }
            // Seed 120 starred songs where NEWEST starredAt have SMALLEST ids (s-001..s-032)
            // and OLDEST starredAt have LARGEST ids (s-033..s-120) — opposite of old ORDER BY id DESC!
            for (i in 1..120) {
                conn.insertSong(
                    serverA.value,
                    "s-%03d".format(i),
                    "Starred $i",
                    isStarred = true,
                    starredAtEpochMs = now - i * DAY_MS,
                )
            }
            // Seed 120 playlist songs
            conn.insertPlaylist(serverA.value, "pl-1", "My Mix", isSmart = false)
            for (i in 1..120) {
                val id = "p-%03d".format(i)
                conn.insertSong(serverA.value, id, "Playlist $i")
                conn.insertPlaylistSong(serverA.value, "pl-1", id, i)
            }

            val token = requireNotNull(store.activate(serverA))
            val claimDay1a = requireNotNull(store.prepare(serverA, "all", day, token))
            val inputDay1a = store.readInput(claimDay1a, null, emptyList(), nowMs = now)
            val claimDay1b = requireNotNull(store.prepare(serverA, "all", day, token))
            val inputDay1b = store.readInput(claimDay1b, null, emptyList(), nowMs = now)
            val claimDay2 = requireNotNull(store.prepare(serverA, "all", day + 1, token))
            val inputDay2 = store.readInput(claimDay2, null, emptyList(), nowMs = now + DAY_MS)

            val starsDay1a = inputDay1a.songs.map { it.id }.filter { it.startsWith("s-") }.toSet()
            val starsDay1b = inputDay1b.songs.map { it.id }.filter { it.startsWith("s-") }.toSet()
            val starsDay2 = inputDay2.songs.map { it.id }.filter { it.startsWith("s-") }.toSet()

            // Top 32 most recently starred (s-001..s-032) are always present on both days
            val newest32 = (1..32).map { "s-%03d".format(it) }.toSet()
            assertTrue("Newest 32 starred songs must be included on day 1", starsDay1a.containsAll(newest32))
            assertTrue("Newest 32 starred songs must be included on day 2", starsDay2.containsAll(newest32))
            assertEquals("Same day sampling must be deterministic", starsDay1a, starsDay1b)
            assertTrue("Older starred pool must rotate across days", starsDay1a != starsDay2)

            val plDay1a = inputDay1a.songs.map { it.id }.filter { it.startsWith("p-") }.toSet()
            val plDay1b = inputDay1b.songs.map { it.id }.filter { it.startsWith("p-") }.toSet()
            val plDay2 = inputDay2.songs.map { it.id }.filter { it.startsWith("p-") }.toSet()
            val first64PlaylistIds = (1..64).map { "p-%03d".format(it) }.toSet()
            assertEquals("Same day playlist sampling must be deterministic", plDay1a, plDay1b)
            assertTrue("Playlist candidates must not be fixed to first 64 by songId", plDay1a != first64PlaylistIds)
            assertTrue("Playlist candidates must rotate across days", plDay1a != plDay2)
        }
    }

    @Test
    fun `readInput excludes system daily reco playlists and propagates accountScopeKey, playedAtEpochMs, and userRating`() = runTest {
        withStore { conn, store, _ ->
            conn.insertSong(serverA.value, "s-user", "User Track", userRating = 5, playedAtEpochMs = now - 3_600_000L)
            conn.insertSong(serverA.value, "s-reco", "System Reco Track")
            conn.insertSong(serverA.value, "s-dislike", "System Dislike Track")

            conn.insertPlaylist(serverA.value, "pl-normal", "Road Trip", isSmart = false)
            conn.insertPlaylistSong(serverA.value, "pl-normal", "s-user", 0)
            conn.insertPlaylist(serverA.value, "pl-sys-reco", DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME, isSmart = false)
            conn.insertPlaylistSong(serverA.value, "pl-sys-reco", "s-reco", 0)
            conn.insertPlaylist(serverA.value, "pl-sys-dislike", DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME, isSmart = false)
            conn.insertPlaylistSong(serverA.value, "pl-sys-dislike", "s-dislike", 0)

            val token = requireNotNull(store.activate(serverA))
            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            val inputs = store.readInput(
                claim = claim,
                folderId = null,
                enabledRootIds = emptyList(),
                nowMs = now,
                accountScopeKey = "https://music.example.com|alice",
            )
            assertEquals(setOf("s-user"), inputs.userPlaylistSongIds)
            assertEquals("https://music.example.com|alice", inputs.accountScopeKey)
            val userSong = inputs.songs.first { it.id == "s-user" }
            assertEquals(5, userSong.userRating)
            assertEquals(now - 3_600_000L, userSong.playedAtEpochMs)
        }
    }

    @Test
    fun `adoptRemoteSnapshot inserts only missing songs, preserves existing rows, and persists snapshot`() = runTest {
        withStore { conn, store, _ ->
            conn.insertSong(
                serverA.value,
                "s-existing",
                "Existing Catalog Title",
                isStarred = true,
                bpm = 126,
                userRating = 4,
                playedAtEpochMs = now - 10_000L,
            )
            val remoteSongs = listOf(
                Song(
                    id = "s-existing",
                    serverId = serverA,
                    title = "Stale Remote Title",
                    displayArtist = "Artist",
                    isStarred = false,
                ),
                Song(
                    id = "s-remote-new",
                    serverId = serverA,
                    title = "Fresh Remote Track",
                    displayArtist = "Remote Artist",
                    userRating = 5,
                    playedAtEpochMs = now - 5_000L,
                ),
            )

            // Adopt using YYYYMMDD calendarDay and manualOrdinal=2 (jumping from 0 -> 2).
            val adopted = store.adoptRemoteSnapshot(
                serverId = serverA,
                folderKey = "all",
                calendarDay = 20250501,
                manualOrdinal = 2,
                algorithmVersion = 3,
                songs = remoteSongs,
                nowMs = now,
            )
            requireNotNull(adopted)
            assertEquals(day, adopted.day)
            assertEquals(2, adopted.manualOrdinal)
            assertEquals(3, adopted.algorithmVersion)
            assertEquals(listOf("s-existing", "s-remote-new"), adopted.songs.map { it.id })
            // Existing row was NOT overwritten by stale remote metadata.
            assertEquals("Existing Catalog Title", adopted.songs[0].title)
            assertTrue(adopted.songs[0].isStarred)
            assertEquals(126, adopted.songs[0].bpm)
            // Missing row was inserted cleanly with its server signals.
            assertEquals("Fresh Remote Track", adopted.songs[1].title)
            assertEquals(5, adopted.songs[1].userRating)
            assertEquals(now - 5_000L, adopted.songs[1].playedAtEpochMs)
        }
    }

    @Test
    fun `mergeRemoteDislikes and listDislikedSongIds are idempotent and work before songs exist`() = runTest {
        withStore { conn, store, _ ->
            val token = requireNotNull(store.activate(serverA))
            conn.insertSong(serverA.value, "s-local-dislike", "Local Disliked")
            assertTrue(
                store.recordIntentEvent(
                    serverId = serverA,
                    songId = "s-local-dislike",
                    outcome = DailyRecommendationListenEventEntity.DISLIKE,
                    occurredAtMs = now - 1_000L,
                    token = token,
                ),
            )

            val added1 = store.mergeRemoteDislikes(
                serverId = serverA,
                songIds = listOf("s-local-dislike", "s-remote-1", "s-remote-2", "s-remote-1", " "),
                nowMs = now,
            )
            assertEquals(2, added1)
            assertEquals(
                setOf("s-local-dislike", "s-remote-1", "s-remote-2"),
                store.listDislikedSongIds(serverA),
            )

            val added2 = store.mergeRemoteDislikes(
                serverId = serverA,
                songIds = listOf("s-remote-1", "s-remote-2", "s-remote-3"),
                nowMs = now + 1_000L,
            )
            assertEquals(1, added2)
            assertEquals(
                setOf("s-local-dislike", "s-remote-1", "s-remote-2", "s-remote-3"),
                store.listDislikedSongIds(serverA),
            )
            assertEquals(0, store.mergeRemoteDislikes(serverA, listOf("s-remote-3"), now + 2_000L))
        }
    }

    @Test
    fun `readInput returns recentExposureDaysAgo within 45 days using latest day and excluding today without write tx`() = runTest {
        var txCount = 0
        withStore(onTransaction = { txCount++ }) { conn, store, _ ->
            val allSongIds = listOf("s-expired", "s-edge45", "s-multi", "s-today-past", "s-today-only", "s-folder", "s-local")
            for (id in allSongIds) {
                conn.insertSong(serverA.value, id, "Title $id")
            }
            conn.insertFolderMembership(serverA.value, "s-folder", "f1")
            conn.insertFolderMembership(serverA.value, "s-today-only", "f1")

            val token = requireNotNull(store.activate(serverA))
            suspend fun publishDay(folderKey: String, folderId: String?, targetDay: Long, songIds: List<String>) {
                val c = requireNotNull(store.prepare(serverA, folderKey, targetDay, token))
                val generatedAt = now - (day - targetDay) * DAY_MS
                assertTrue(
                    store.publish(
                        claim = c,
                        generatedAtMs = generatedAt,
                        zoneId = "UTC",
                        manualOrdinal = 0,
                        algorithmVersion = 2,
                        provisional = false,
                        songIds = songIds,
                        folderId = folderId,
                        enabledRootIds = emptyList(),
                    ),
                )
            }

            publishDay("all", null, day - 46, listOf("s-expired"))
            publishDay("all", null, day - 45, listOf("s-edge45"))
            publishDay("all", null, day - 20, listOf("s-multi"))
            publishDay("all", null, day - 12, listOf("s-today-past"))
            publishDay("all", null, day - 3, listOf("s-multi"))
            publishDay("all", null, day, listOf("s-today-only", "s-today-past"))

            val claimAll = requireNotNull(store.prepare(serverA, "all", day, token))
            txCount = 0
            val inputsAll = store.readInput(claimAll, null, emptyList(), nowMs = now)
            assertEquals("readInput must remain strictly read-only", 0, txCount)
            assertEquals(
                mapOf(
                    "s-multi" to 3,
                    "s-today-past" to 12,
                    "s-edge45" to 45,
                ),
                inputsAll.recentExposureDaysAgo,
            )
            assertEquals(setOf("s-multi", "s-today-past", "s-edge45"), inputsAll.exposedIds)

            // Folder scope check
            publishDay("folder:f1", "f1", day - 7, listOf("s-folder"))
            publishDay("folder:f1", "f1", day, listOf("s-today-only"))
            val claimFolder = requireNotNull(store.prepare(serverA, "folder:f1", day, token))
            val inputsFolder = store.readInput(claimFolder, "f1", emptyList(), nowMs = now)
            assertEquals(mapOf("s-folder" to 7), inputsFolder.recentExposureDaysAgo)
            assertEquals(setOf("s-folder"), inputsFolder.exposedIds)

            // Local scope check
            conn.insertLocalRoot(localServer.value, "root-1")
            conn.insertSong(localServer.value, "l-past", "Local Past")
            conn.insertSong(localServer.value, "l-today", "Local Today")
            conn.insertLocalEntry(localServer.value, "root-1", "l-past")
            conn.insertLocalEntry(localServer.value, "root-1", "l-today")
            val localToken = requireNotNull(store.activate(localServer))
            val localPastClaim = requireNotNull(store.prepare(localServer, "local", day - 19, localToken))
            assertTrue(
                store.publish(
                    claim = localPastClaim,
                    generatedAtMs = now - 19 * DAY_MS,
                    zoneId = "UTC",
                    manualOrdinal = 0,
                    algorithmVersion = 2,
                    provisional = false,
                    songIds = listOf("l-past"),
                    folderId = null,
                    enabledRootIds = listOf("root-1"),
                ),
            )
            val localTodayClaim = requireNotNull(store.prepare(localServer, "local", day, localToken))
            assertTrue(
                store.publish(
                    claim = localTodayClaim,
                    generatedAtMs = now,
                    zoneId = "UTC",
                    manualOrdinal = 0,
                    algorithmVersion = 2,
                    provisional = false,
                    songIds = listOf("l-today"),
                    folderId = null,
                    enabledRootIds = listOf("root-1"),
                ),
            )
            val localReadClaim = requireNotNull(store.prepare(localServer, "local", day, localToken))
            val localInputs = store.readInput(localReadClaim, null, listOf("root-1"), nowMs = now)
            assertEquals(mapOf("l-past" to 19), localInputs.recentExposureDaysAgo)
        }
    }

    @Test
    fun `prune retains 45 days of snapshots and removes older snapshots`() = runTest {
        assertEquals(45, DailyRecommendationStore.SNAPSHOT_RETENTION_DAYS)
        withStore { conn, store, _ ->
            conn.insertSong(serverA.value, "s1", "Track 1")
            val token = requireNotNull(store.activate(serverA))

            // Publish 47 consecutive days: (day - 46) .. day
            for (offset in 46 downTo 0) {
                val targetDay = day - offset
                val claim = requireNotNull(store.prepare(serverA, "all", targetDay, token))
                assertTrue(
                    store.publish(
                        claim = claim,
                        generatedAtMs = now - offset * DAY_MS,
                        zoneId = "UTC",
                        manualOrdinal = 0,
                        algorithmVersion = 2,
                        provisional = false,
                        songIds = listOf("s1"),
                        folderId = null,
                        enabledRootIds = emptyList(),
                    ),
                )
            }

            store.prune(serverA, day, now)
            val remainingDays = conn.querySnapshotDays(serverA.value, "all")
            assertEquals(45, remainingDays.size)
            assertEquals((day - 44..day).toList(), remainingDays)
            assertFalse("day - 46 must be pruned", (day - 46) in remainingDays)
            assertTrue("day - 44 must be retained", (day - 44) in remainingDays)
            assertTrue("day - 30 must be retained", (day - 30) in remainingDays)
            assertTrue("today must be retained", day in remainingDays)
        }
    }

    @Test
    fun `exportListeningEvents and importListeningEvents preserve 90-day events plus permanent dislikes idempotently`() = runTest {
        withStore { conn, store, _ ->
            val tokenA = requireNotNull(store.activate(serverA))
            // Seed events on serverA without even requiring songs in catalog (backup resilience)
            store.recordListen(serverA, tokenA, "ev-recent", "song-1", now - 10 * DAY_MS, 180_000L, DailyRecommendationListenEventEntity.COMPLETED)
            store.recordListen(serverA, tokenA, "ev-expired", "song-2", now - 95 * DAY_MS, 120_000L, DailyRecommendationListenEventEntity.QUALIFIED)
            store.recordListen(serverA, tokenA, "ev-old-dislike", "song-3", now - 365 * DAY_MS, 0L, DailyRecommendationListenEventEntity.DISLIKE)
            store.recordListen(serverA, tokenA, "ev-skip", "song-4", now - 2 * DAY_MS, 5_000L, DailyRecommendationListenEventEntity.EARLY_SKIP)

            val exported = store.exportListeningEvents(serverA, nowMs = now)
            assertEquals(setOf("ev-recent", "ev-old-dislike", "ev-skip"), exported.map { it.eventId }.toSet())
            assertFalse("Non-DISLIKE events older than 90 days must be pruned on export", exported.any { it.eventId == "ev-expired" })
            assertTrue("Permanent DISLIKE older than 90 days must be retained on export", exported.any { it.eventId == "ev-old-dislike" })

            // Import into a brand-new serverB (no prior active source) and verify activation + idempotency
            val importedCount1 = store.importListeningEvents(serverB, exported)
            assertEquals(3, importedCount1)
            assertTrue("Target source must be activated on import", store.tokenFor(serverB) != null)

            // Add an existing local event on serverB, then re-import the same backup -> existing preserved & no duplicates
            val tokenB = requireNotNull(store.tokenFor(serverB))
            store.recordListen(serverB, tokenB, "ev-existing-b", "song-9", now - 1 * DAY_MS, 200_000L, DailyRecommendationListenEventEntity.REPLAY)
            val importedCount2 = store.importListeningEvents(serverB, exported)
            assertEquals(3, importedCount2)

            val afterB = store.exportListeningEvents(serverB, nowMs = now)
            assertEquals(setOf("ev-recent", "ev-old-dislike", "ev-skip", "ev-existing-b"), afterB.map { it.eventId }.toSet())
            assertEquals(setOf("song-3"), store.listDislikedSongIds(serverB))

            // Revoke serverB and re-import -> re-activates cleanly
            store.revoke(serverB)
            assertEquals(null, store.tokenFor(serverB))
            assertEquals(3, store.importListeningEvents(serverB, exported))
            assertTrue(store.tokenFor(serverB) != null)
        }
    }

    @Test
    fun `snapshot export helpers stream scoped songs, albums, and signals accurately in bounded batches`() = runTest {
        withStore { conn, store, _ ->
            conn.insertAlbum(serverA.value, "alb-1", "Album One", "Artist 1", isStarred = true, playCount = 12, year = 2001)
            conn.insertAlbum(serverA.value, "alb-2", "Album Two", "Artist 2", isStarred = false, playCount = 3, year = 2020)
            conn.insertAlbum(serverB.value, "alb-foreign", "Foreign", "Other")
            conn.insertArtist(serverA.value, "art-1", "Artist 1", isStarred = true)
            for (i in 1..7) {
                val id = "s-%02d".format(i)
                conn.insertSong(serverA.value, id, "Song $i", albumId = if (i <= 4) "alb-1" else "alb-2", isStarred = i == 1, bpm = 110 + i)
                conn.insertSongGenre(serverA.value, id, "Jazz")
            }
            conn.insertSong(serverB.value, "s-foreign", "Foreign Song")
            conn.insertPlaylist(serverA.value, "pl-1", "My Mix", isSmart = false)
            conn.insertPlaylistSong(serverA.value, "pl-1", "s-02", 0)
            conn.insertListeningHistory(serverA.value, "s-03", now - 3 * DAY_MS)

            val token = requireNotNull(store.activate(serverA))
            store.recordListen(serverA, token, "ev-1", "s-01", now - 2 * DAY_MS, 180_000L, DailyRecommendationListenEventEntity.COMPLETED)
            store.recordListen(serverA, token, "ev-dis", "s-07", now - 200 * DAY_MS, 0L, DailyRecommendationListenEventEntity.DISLIKE)

            val claim = requireNotNull(store.prepare(serverA, "all", day - 2, token))
            assertTrue(
                store.publishItems(
                    claim = claim,
                    generatedAtMs = now - 2 * DAY_MS,
                    zoneId = "UTC",
                    manualOrdinal = 0,
                    algorithmVersion = 2,
                    provisional = false,
                    items = listOf(PublishedDailyItem("s-04", "EXPLORE", "DISCOVERY")),
                    folderId = null,
                    enabledRootIds = emptyList(),
                    nextCursor = "s-04",
                ),
            )

            val collectedSongs = mutableListOf<Song>()
            var songBatches = 0
            val totalSongs = store.forEachScopedSongBatch(serverA, "all", null, emptyList(), batchSize = 3) { batch ->
                songBatches++
                collectedSongs += batch
            }
            assertEquals(7, totalSongs)
            assertEquals(3, songBatches)
            assertEquals((1..7).map { "s-%02d".format(it) }, collectedSongs.map { it.id })
            assertTrue(collectedSongs.all { it.genres.contains("Jazz") })

            val collectedAlbums = mutableListOf<AlbumSnapshotRow>()
            var albumBatches = 0
            val totalAlbums = store.forEachAlbumSnapshotBatch(serverA, batchSize = 1) { batch ->
                albumBatches++
                collectedAlbums += batch
            }
            assertEquals(2, totalAlbums)
            assertEquals(2, albumBatches)
            assertEquals(listOf("alb-1", "alb-2"), collectedAlbums.map { it.id })
            assertEquals("Album One", collectedAlbums[0].title)
            assertEquals(true, collectedAlbums[0].isStarred)

            val signals = store.readSnapshotSignals(serverA, "all", null, emptyList(), nowMs = now, zoneId = ZoneOffset.UTC)
            assertEquals("s-04", signals.samplingCursor)
            assertEquals(listOf("art-1"), signals.starredArtistIds)
            assertEquals(listOf("s-02"), signals.userPlaylistSongIds)
            assertEquals(setOf("ev-1", "ev-dis"), signals.listenEvents.map { it.eventId }.toSet())
            assertEquals(mapOf("s-03" to (now - 3 * DAY_MS)), signals.legacyHistory)
            assertEquals(mapOf("s-04" to 2), signals.recentExposureDaysAgo)
        }
    }

    @Test
    fun `targeted recall reads scoped artist and genre windows and genre counts`() = runTest {
        withStore { conn, store, _ ->
            for (i in 1..12) {
                val id = "s-%02d".format(i)
                conn.insertSong(serverA.value, id, "Song $i")
                conn.insertSongGenre(serverA.value, id, if (i <= 8) "Jazz" else "Rock")
                conn.exec(
                    "INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position) VALUES (?, ?, ?, ?, 'ARTIST', 0)",
                    serverA.value, id, if (i % 2 == 0) "even" else "odd", "Artist",
                )
            }
            conn.insertSong(serverB.value, "s-01", "Foreign")
            conn.insertSongGenre(serverB.value, "s-01", "Jazz")

            val token = requireNotNull(store.activate(serverA))
            val claim = requireNotNull(store.prepare(serverA, "all", day, token))
            val jazzFromEnd = store.readTargetedCandidates(
                claim, null, emptyList(),
                listOf(TargetedWindowRequest(TargetedWindowRequest.Kind.GENRE, "Jazz", listOf(0.99), windowSize = 3)),
            ).map(Song::id)
            // A window starting at the last Jazz row wraps to the first rows of the same genre.
            assertEquals(listOf("s-08", "s-01", "s-02"), jazzFromEnd)

            val evenFromStart = store.readTargetedCandidates(
                claim, null, emptyList(),
                listOf(TargetedWindowRequest(TargetedWindowRequest.Kind.ARTIST, "even", listOf(0.0), windowSize = 2)),
            ).map(Song::id)
            assertEquals(listOf("s-02", "s-04"), evenFromStart)

            val missing = store.readTargetedCandidates(
                claim, null, emptyList(),
                listOf(TargetedWindowRequest(TargetedWindowRequest.Kind.GENRE, "Polka", listOf(0.5), windowSize = 4)),
            )
            assertTrue(missing.isEmpty())

            val counts = store.genreCatalogCounts(serverA, listOf("Jazz", "Rock", "Polka"))
            assertEquals(12, counts.totalSongs)
            assertEquals(mapOf("Jazz" to 8, "Rock" to 4), counts.songsByGenreName)
            assertEquals(listOf("s-03"), store.readSongs(serverA, listOf("s-03", "missing")).map(Song::id))
        }
    }

    @Test
    fun `publishItems validates generatedAtMs against 0400 local rollover logical day`() = runTest {
        withStore { conn, store, _ ->
            conn.insertSong(serverA.value, "s-1", "Song 1")
            val zone = ZoneId.of("Asia/Shanghai")
            val logicalPreviousDay = LocalDate.of(2026, 12, 8).toEpochDay()
            val calendarNextDay = LocalDate.of(2026, 12, 9).toEpochDay()
            val at0230 = ZonedDateTime.of(2026, 12, 9, 2, 30, 0, 0, zone).toInstant().toEpochMilli()
            val at0400 = ZonedDateTime.of(2026, 12, 9, 4, 0, 0, 0, zone).toInstant().toEpochMilli()

            val token = requireNotNull(store.activate(serverA))

            // 02:30 local time belongs to previous logical day (2026-12-08): mismatched calendar day is rejected.
            val mismatchedClaim = requireNotNull(store.prepare(serverA, "all", calendarNextDay, token))
            assertFalse(
                store.publishItems(
                    claim = mismatchedClaim,
                    generatedAtMs = at0230,
                    zoneId = zone.id,
                    manualOrdinal = 0,
                    algorithmVersion = 3,
                    provisional = false,
                    items = listOf(PublishedDailyItem("s-1", "FAMILIAR", "STARRED")),
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )

            // 02:30 local time succeeds with the 04:00-shifted logical claim.day (2026-12-08).
            val preRolloverClaim = requireNotNull(store.prepare(serverA, "all", logicalPreviousDay, token))
            assertTrue(
                store.publishItems(
                    claim = preRolloverClaim,
                    generatedAtMs = at0230,
                    zoneId = zone.id,
                    manualOrdinal = 0,
                    algorithmVersion = 3,
                    provisional = false,
                    items = listOf(PublishedDailyItem("s-1", "FAMILIAR", "STARRED")),
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )
            assertEquals(
                logicalPreviousDay,
                store.observe(serverA, "all", logicalPreviousDay, null, emptyList()).first()?.day,
            )

            // At 04:00 local time, previous logical day is rejected and new logical day (2026-12-09) succeeds.
            val staleDayClaim = requireNotNull(store.prepare(serverA, "all", logicalPreviousDay, token))
            assertFalse(
                store.publishItems(
                    claim = staleDayClaim,
                    generatedAtMs = at0400,
                    zoneId = zone.id,
                    manualOrdinal = 1,
                    algorithmVersion = 3,
                    provisional = false,
                    items = listOf(PublishedDailyItem("s-1", "FAMILIAR", "STARRED")),
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )
            val postRolloverClaim = requireNotNull(store.prepare(serverA, "all", calendarNextDay, token))
            assertTrue(
                store.publishItems(
                    claim = postRolloverClaim,
                    generatedAtMs = at0400,
                    zoneId = zone.id,
                    manualOrdinal = 0,
                    algorithmVersion = 3,
                    provisional = false,
                    items = listOf(PublishedDailyItem("s-1", "FAMILIAR", "STARRED")),
                    folderId = null,
                    enabledRootIds = emptyList(),
                ),
            )
            assertEquals(
                calendarNextDay,
                store.observe(serverA, "all", calendarNextDay, null, emptyList()).first()?.day,
            )
        }
    }

    private suspend fun withStore(
        onTransaction: () -> Unit = {},
        block: suspend (Connection, DailyRecommendationStore, () -> Unit) -> Unit,
    ) {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV13Schema()
            val invalidations = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
            val dao = JdbcDailyRecommendationDao(conn)
            val songDao = Proxy.newProxyInstance(
                SongDao::class.java.classLoader,
                arrayOf(SongDao::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "insertMissingSongsWithRefs" -> {
                        @Suppress("UNCHECKED_CAST")
                        val songEntities = args[1] as List<SongEntity>
                        for (song in songEntities.distinctBy { it.id }) {
                            conn.exec(
                                """
                                INSERT OR IGNORE INTO songs (serverId, id, title, albumId, displayArtist, discNumber, durationMs,
                                    sizeBytes, playCount, isStarred, starredAtEpochMs, userRating, isExplicit, composers,
                                    relativeDirectoryPath, fileName, isHiRes, bpm, playedAtEpochMs)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '[]', '', '', 0, ?, ?)
                                """.trimIndent(),
                                song.serverId,
                                song.id,
                                song.title,
                                song.albumId,
                                song.displayArtist,
                                song.discNumber,
                                song.durationMs,
                                song.sizeBytes,
                                song.playCount,
                                if (song.isStarred) 1 else 0,
                                song.starredAtEpochMs,
                                song.userRating,
                                if (song.isExplicit) 1 else 0,
                                song.bpm,
                                song.playedAtEpochMs,
                            )
                        }
                        Unit
                    }
                    else -> error("Unexpected SongDao call: ${method.name}")
                }
            } as SongDao
            val store = DailyRecommendationStore(
                dao = dao,
                songDao = songDao,
                transactionRunner = { tx ->
                    onTransaction()
                    tx()
                },
                invalidationFlow = { invalidations.onStart { emit(Unit) } },
            )
            block(conn, store) { invalidations.tryEmit(Unit) }
        }
    }

    private fun Connection.installV13Schema() {
        val relativePath = "com.amplayer.navidrome.core.database.AmPlayerDatabase/13.json"
        val raw = DailyRecommendationStoreTest::class.java.getResource("/$relativePath")?.readText()
            ?: listOf(File("schemas/$relativePath"), File("core/database/schemas/$relativePath"))
                .firstOrNull { it.isFile }?.readText()
            ?: error("Room schema 13.json not found")
        val db = Json.parseToJsonElement(raw).jsonObject.getValue("database").jsonObject
        exec("PRAGMA foreign_keys = ON")
        for (item in db.getValue("entities").jsonArray) {
            val entity: JsonObject = item.jsonObject
            if (entity.containsKey("ftsVersion")) continue
            val table = entity.getValue("tableName").jsonPrimitive.content
            exec(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                exec(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
    }

    private fun Connection.exec(sql: String, vararg args: Any?) {
        prepareStatement(sql).use { stmt ->
            args.forEachIndexed { idx, arg -> stmt.setObject(idx + 1, arg) }
            stmt.executeUpdate()
        }
    }

    private fun Connection.insertAlbum(
        serverId: String,
        id: String,
        title: String,
        artist: String,
        genres: String = "[]",
        isStarred: Boolean = false,
        playCount: Long = 0L,
        year: Int? = null,
    ) {
        exec(
            """
            INSERT INTO albums (serverId, id, title, displayArtist, genres, songCount, durationSec,
                playCount, isStarred, isCompilation, discTitles, year)
            VALUES (?, ?, ?, ?, ?, 1, 180, ?, ?, 0, '{}', ?)
            """.trimIndent(),
            serverId, id, title, artist, genres, playCount, if (isStarred) 1 else 0, year,
        )
    }

    private fun Connection.insertAlbumArtist(serverId: String, albumId: String, artistId: String, artistName: String) {
        exec(
            "INSERT INTO album_artist_cross_ref (serverId, albumId, artistId, artistName, role, position) VALUES (?, ?, ?, ?, 'ALBUM_ARTIST', 0)",
            serverId, albumId, artistId, artistName,
        )
    }

    private fun Connection.insertArtist(serverId: String, id: String, name: String, isStarred: Boolean) {
        exec(
            "INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles) VALUES (?, ?, ?, 1, ?, '[]')",
            serverId, id, name, if (isStarred) 1 else 0,
        )
    }

    private fun Connection.insertSong(
        serverId: String,
        id: String,
        title: String,
        albumId: String? = null,
        isStarred: Boolean = false,
        bpm: Int? = null,
        starredAtEpochMs: Long? = null,
        userRating: Int? = null,
        playedAtEpochMs: Long? = null,
    ) {
        exec(
            """
            INSERT INTO songs (serverId, id, title, albumId, displayArtist, discNumber, durationMs,
                sizeBytes, playCount, isStarred, starredAtEpochMs, userRating, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes, bpm, playedAtEpochMs)
            VALUES (?, ?, ?, ?, 'Artist', 1, 180000, 1024, 0, ?, ?, ?, 0, '[]', '', '', 0, ?, ?)
            """.trimIndent(),
            serverId, id, title, albumId, if (isStarred) 1 else 0, starredAtEpochMs, userRating, bpm, playedAtEpochMs,
        )
    }

    private fun Connection.insertSongGenre(serverId: String, songId: String, genre: String) {
        exec(
            "INSERT INTO song_genre_cross_ref (serverId, songId, genreName, position) VALUES (?, ?, ?, 0)",
            serverId, songId, genre,
        )
    }

    private fun Connection.insertFolderMembership(serverId: String, songId: String, folderId: String) {
        exec(
            "INSERT INTO daily_reco_folder_membership (serverId, songId, folderId) VALUES (?, ?, ?)",
            serverId, songId, folderId,
        )
    }

    private fun Connection.insertLocalRoot(serverId: String, rootId: String) {
        exec(
            "INSERT INTO local_root_snapshots (serverId, rootId, uri, pendingReconnect, lastScannedAtEpochMs) VALUES (?, ?, 'file:///music', 0, ?)",
            serverId, rootId, now,
        )
    }

    private fun Connection.insertLocalEntry(serverId: String, rootId: String, songId: String) {
        exec(
            "INSERT INTO local_root_entries (serverId, rootId, kind, scanId, itemId) VALUES (?, ?, 'song', ?, ?)",
            serverId, rootId, songId, songId,
        )
    }

    private fun Connection.insertPlaylist(serverId: String, id: String, name: String, isSmart: Boolean) {
        exec(
            "INSERT INTO playlists (serverId, id, name, isPublic, songCount, durationSec, isSmart, isReadOnly) VALUES (?, ?, ?, 0, 1, 180, ?, 0)",
            serverId, id, name, if (isSmart) 1 else 0,
        )
    }

    private fun Connection.insertPlaylistSong(serverId: String, playlistId: String, songId: String, pos: Int) {
        exec(
            "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES (?, ?, ?, ?)",
            serverId, playlistId, songId, pos,
        )
    }

    private fun Connection.insertListeningHistory(serverId: String, songId: String, playedAtMs: Long) {
        exec(
            "INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES (?, ?, ?, 60000)",
            serverId, songId, playedAtMs,
        )
    }

    private fun Connection.queryPositions(serverId: String, folderKey: String, day: Long): List<Int> {
        prepareStatement(
            "SELECT position FROM daily_reco_items WHERE serverId = ? AND folderKey = ? AND day = ? ORDER BY position ASC",
        ).use { stmt ->
            stmt.setString(1, serverId)
            stmt.setString(2, folderKey)
            stmt.setLong(3, day)
            stmt.executeQuery().use { rs ->
                return buildList { while (rs.next()) add(rs.getInt(1)) }
            }
        }
    }

    private fun Connection.querySnapshotDays(serverId: String, folderKey: String): List<Long> {
        prepareStatement(
            "SELECT day FROM daily_reco_snapshots WHERE serverId = ? AND folderKey = ? ORDER BY day ASC",
        ).use { stmt ->
            stmt.setString(1, serverId)
            stmt.setString(2, folderKey)
            stmt.executeQuery().use { rs ->
                return buildList { while (rs.next()) add(rs.getLong(1)) }
            }
        }
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}

private class JdbcDailyRecommendationDao(private val conn: Connection) : DailyRecommendationDao {
    private fun <T> query(sql: String, args: List<Any?>, map: (java.sql.ResultSet) -> T): List<T> =
        conn.prepareStatement(sql).use { stmt ->
            args.forEachIndexed { idx, arg -> stmt.setObject(idx + 1, arg) }
            stmt.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } }
        }

    private fun <T> query(sql: String, vararg args: Any?, map: (java.sql.ResultSet) -> T): List<T> =
        query(sql, args.asList(), map)

    private fun update(sql: String, vararg args: Any?): Int =
        conn.prepareStatement(sql).use { stmt ->
            args.forEachIndexed { idx, arg -> stmt.setObject(idx + 1, arg) }
            stmt.executeUpdate()
        }

    private fun placeholders(n: Int) = List(n) { "?" }.joinToString(",")

    override suspend fun source(serverId: String): DailyRecommendationSourceEntity? = query(
        "SELECT * FROM daily_reco_sources WHERE serverId = ? LIMIT 1", serverId,
    ) { rs ->
        DailyRecommendationSourceEntity(
            rs.getString("serverId"), rs.getString("kind"), rs.getString("lifecycleToken"),
            rs.getString("state"), rs.getObject("remoteNotBeforeMs")?.let { (it as Number).toLong() },
        )
    }.singleOrNull()

    override suspend fun upsertSource(source: DailyRecommendationSourceEntity) {
        update(
            """
            INSERT INTO daily_reco_sources (serverId, kind, lifecycleToken, state, remoteNotBeforeMs)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(serverId) DO UPDATE SET kind = excluded.kind, lifecycleToken = excluded.lifecycleToken,
                state = excluded.state, remoteNotBeforeMs = excluded.remoteNotBeforeMs
            """.trimIndent(),
            source.serverId, source.kind, source.lifecycleToken, source.state, source.remoteNotBeforeMs,
        )
    }

    override suspend fun revokeSource(serverId: String, state: String, lifecycleToken: String): Int =
        update("UPDATE daily_reco_sources SET state = ?, lifecycleToken = ? WHERE serverId = ?", state, lifecycleToken, serverId)

    override suspend fun setRemoteNotBefore(serverId: String, token: String, notBeforeMs: Long): Int =
        update("UPDATE daily_reco_sources SET remoteNotBeforeMs = ? WHERE serverId = ? AND lifecycleToken = ? AND state = 'ACTIVE'", notBeforeMs, serverId, token)

    override suspend fun deleteSource(serverId: String) {
        update("DELETE FROM daily_reco_sources WHERE serverId = ?", serverId)
    }

    override suspend fun scope(serverId: String, folderKey: String): DailyRecommendationScopeStateEntity? = query(
        "SELECT * FROM daily_reco_scope_state WHERE serverId = ? AND folderKey = ? LIMIT 1", serverId, folderKey,
    ) { rs ->
        DailyRecommendationScopeStateEntity(
            rs.getString("serverId"), rs.getString("folderKey"), rs.getString("samplingCursor"),
            rs.getObject("lastManualAtMs")?.let { (it as Number).toLong() },
            rs.getLong("lastAccessAtMs"), rs.getInt("algorithmVersion"),
            rs.getLong("requestSeq"), rs.getLong("catalogEpoch"),
        )
    }.singleOrNull()

    override suspend fun upsertScope(scope: DailyRecommendationScopeStateEntity) {
        update(
            """
            INSERT INTO daily_reco_scope_state (serverId, folderKey, samplingCursor, lastManualAtMs, lastAccessAtMs, algorithmVersion, requestSeq, catalogEpoch)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(serverId, folderKey) DO UPDATE SET samplingCursor = excluded.samplingCursor,
                lastManualAtMs = excluded.lastManualAtMs, lastAccessAtMs = excluded.lastAccessAtMs,
                algorithmVersion = excluded.algorithmVersion, requestSeq = excluded.requestSeq, catalogEpoch = excluded.catalogEpoch
            """.trimIndent(),
            scope.serverId, scope.folderKey, scope.samplingCursor, scope.lastManualAtMs,
            scope.lastAccessAtMs, scope.algorithmVersion, scope.requestSeq, scope.catalogEpoch,
        )
    }

    override suspend fun advanceScopeRequest(serverId: String, folderKey: String, lastAccessAtMs: Long, algorithmVersion: Int): Int =
        update(
            "UPDATE daily_reco_scope_state SET requestSeq = requestSeq + 1, lastAccessAtMs = ?, algorithmVersion = ? WHERE serverId = ? AND folderKey = ?",
            lastAccessAtMs, algorithmVersion, serverId, folderKey,
        )

    override suspend fun invalidateCatalog(serverId: String): Int =
        update("UPDATE daily_reco_scope_state SET catalogEpoch = catalogEpoch + 1, requestSeq = requestSeq + 1, samplingCursor = NULL WHERE serverId = ?", serverId)

    override suspend fun deleteFolderMembership(serverId: String) {
        update("DELETE FROM daily_reco_folder_membership WHERE serverId = ?", serverId)
    }

    override suspend fun upsertFolderMembership(rows: List<DailyRecommendationFolderMembershipEntity>) {
        rows.forEach {
            update(
                "INSERT INTO daily_reco_folder_membership (serverId, songId, folderId) VALUES (?, ?, ?) ON CONFLICT(serverId, songId) DO UPDATE SET folderId = excluded.folderId",
                it.serverId, it.songId, it.folderId,
            )
        }
    }

    override suspend fun insertMissingFolderMembership(rows: List<DailyRecommendationFolderMembershipEntity>) {
        rows.forEach {
            update("INSERT OR IGNORE INTO daily_reco_folder_membership (serverId, songId, folderId) VALUES (?, ?, ?)", it.serverId, it.songId, it.folderId)
        }
    }

    override suspend fun validSnapshot(serverId: String, folderKey: String, day: Long): DailyRecommendationSnapshotEntity? = query(
        """
        SELECT h.* FROM daily_reco_snapshots AS h
        INNER JOIN daily_reco_sources AS r ON r.serverId = h.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p ON p.serverId = h.serverId AND p.folderKey = h.folderKey AND p.catalogEpoch = h.catalogEpoch
        WHERE h.serverId = ? AND h.folderKey = ? AND h.day BETWEEN (? - 7) AND ?
        ORDER BY h.day DESC LIMIT 1
        """.trimIndent(),
        serverId, folderKey, day, day,
    ) { mapSnapshot(it) }.singleOrNull()

    private fun mapSnapshot(rs: java.sql.ResultSet) = DailyRecommendationSnapshotEntity(
        rs.getString("serverId"), rs.getString("folderKey"), rs.getLong("day"), rs.getLong("revision"),
        rs.getString("state"), rs.getInt("algorithmVersion"), rs.getLong("generatedAtMs"), rs.getString("zoneId"),
        rs.getInt("manualOrdinal"), rs.getInt("itemCount"), rs.getInt("coldUpgradeUsed") != 0,
        rs.getInt("repairUsed") != 0, rs.getLong("catalogEpoch"),
    )

    override suspend fun allItemIds(serverId: String, folderKey: String, day: Long): List<DailyRecommendationItemKey> = query(
        """
        SELECT i.position, i.songId, i.lane, i.reasonCode FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_sources AS r ON r.serverId = i.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p ON p.serverId = i.serverId AND p.folderKey = i.folderKey AND p.catalogEpoch = h.catalogEpoch
        INNER JOIN songs AS s ON s.serverId = i.serverId AND s.id = i.songId
        WHERE i.serverId = ? AND i.folderKey = ? AND i.day = ?
        ORDER BY i.position ASC
        """.trimIndent(),
        serverId, folderKey, day,
    ) { DailyRecommendationItemKey(it.getInt("position"), it.getString("songId"), it.getString("lane"), it.getString("reasonCode")) }

    override suspend fun folderItemIds(serverId: String, folderKey: String, day: Long, folderId: String): List<DailyRecommendationItemKey> = query(
        """
        SELECT i.position, i.songId, i.lane, i.reasonCode FROM daily_reco_items AS i
        INNER JOIN daily_reco_folder_membership AS m ON m.serverId = i.serverId AND m.songId = i.songId AND m.folderId = ?
        WHERE i.serverId = ? AND i.folderKey = ? AND i.day = ?
        ORDER BY i.position ASC
        """.trimIndent(),
        folderId, serverId, folderKey, day,
    ) { DailyRecommendationItemKey(it.getInt("position"), it.getString("songId"), it.getString("lane"), it.getString("reasonCode")) }

    override suspend fun localItemIds(serverId: String, folderKey: String, day: Long, enabledRootIds: List<String>): List<DailyRecommendationItemKey> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT i.position, i.songId, i.lane, i.reasonCode FROM daily_reco_items AS i
            INNER JOIN local_root_entries AS e ON e.serverId = i.serverId AND e.itemId = i.songId AND e.kind = 'song'
            WHERE i.serverId = ? AND i.folderKey = ? AND i.day = ? AND e.rootId IN (${placeholders(enabledRootIds.size)})
            GROUP BY i.position, i.songId, i.lane, i.reasonCode ORDER BY i.position ASC
            """.trimIndent(),
            listOf<Any?>(serverId, folderKey, day) + enabledRootIds,
        ) { DailyRecommendationItemKey(it.getInt("position"), it.getString("songId"), it.getString("lane"), it.getString("reasonCode")) }

    override suspend fun candidateIdsAll(serverId: String, after: String, limit: Int): List<String> =
        query("SELECT id FROM songs WHERE serverId = ? AND id > ? ORDER BY id ASC LIMIT ?", serverId, after, limit) { it.getString(1) }

    override suspend fun starredCandidates(serverId: String, limit: Int): List<String> =
        query("SELECT id FROM songs WHERE serverId = ? AND isStarred = 1 ORDER BY COALESCE(starredAtEpochMs, 0) DESC, id DESC LIMIT ?", serverId, limit) { it.getString(1) }

    override suspend fun frequentCandidates(serverId: String, limit: Int): List<String> =
        query("SELECT id FROM songs WHERE serverId = ? AND playCount > 0 ORDER BY playCount DESC, id DESC LIMIT ?", serverId, limit) { it.getString(1) }

    override suspend fun newestCandidates(serverId: String, limit: Int): List<String> =
        query("SELECT id FROM songs WHERE serverId = ? AND createdAtEpochMs IS NOT NULL ORDER BY createdAtEpochMs DESC, id DESC LIMIT ?", serverId, limit) { it.getString(1) }

    override suspend fun starredCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String> = query(
        "SELECT s.id FROM songs AS s INNER JOIN daily_reco_folder_membership AS m ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = ? WHERE s.serverId = ? AND s.isStarred = 1 ORDER BY COALESCE(s.starredAtEpochMs, 0) DESC, s.id DESC LIMIT ?",
        folderId, serverId, limit,
    ) { it.getString(1) }

    override suspend fun frequentCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String> = query(
        "SELECT s.id FROM songs AS s INNER JOIN daily_reco_folder_membership AS m ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = ? WHERE s.serverId = ? AND s.playCount > 0 ORDER BY s.playCount DESC, s.id DESC LIMIT ?",
        folderId, serverId, limit,
    ) { it.getString(1) }

    override suspend fun newestCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String> = query(
        "SELECT s.id FROM songs AS s INNER JOIN daily_reco_folder_membership AS m ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = ? WHERE s.serverId = ? AND s.createdAtEpochMs IS NOT NULL ORDER BY s.createdAtEpochMs DESC, s.id DESC LIMIT ?",
        folderId, serverId, limit,
    ) { it.getString(1) }

    override suspend fun starredCandidatesLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT s.id FROM songs AS s WHERE s.serverId = ? AND s.isStarred = 1 AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            ) ORDER BY COALESCE(s.starredAtEpochMs, 0) DESC, s.id DESC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun newestCandidatesLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT s.id FROM songs AS s WHERE s.serverId = ? AND s.createdAtEpochMs IS NOT NULL AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            ) ORDER BY s.createdAtEpochMs DESC, s.id DESC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun scopedSongs(serverId: String, ids: List<String>): List<SongEntity> =
        if (ids.isEmpty()) emptyList() else query(
            "SELECT * FROM songs WHERE serverId = ? AND id IN (${placeholders(ids.size)})",
            listOf<Any?>(serverId) + ids,
        ) { rs ->
            SongEntity(
                serverId = rs.getString("serverId"),
                id = rs.getString("id"),
                title = rs.getString("title"),
                albumId = rs.getString("albumId"),
                displayArtist = rs.getString("displayArtist"),
                playCount = rs.getLong("playCount"),
                isStarred = rs.getInt("isStarred") != 0,
                userRating = rs.getObject("userRating")?.let { (it as Number).toInt() },
                bpm = rs.getObject("bpm")?.let { (it as Number).toInt() },
                playedAtEpochMs = rs.getObject("playedAtEpochMs")?.let { (it as Number).toLong() },
            )
        }

    override suspend fun scopedArtists(serverId: String, ids: List<String>): List<SongArtistCrossRef> =
        if (ids.isEmpty()) emptyList() else query(
            "SELECT * FROM song_artist_cross_ref WHERE serverId = ? AND songId IN (${placeholders(ids.size)})",
            listOf<Any?>(serverId) + ids,
        ) { SongArtistCrossRef(it.getString("serverId"), it.getString("songId"), it.getString("artistId"), it.getString("artistName"), it.getString("role"), it.getInt("position")) }

    override suspend fun scopedGenres(serverId: String, ids: List<String>): List<SongGenreCrossRef> =
        if (ids.isEmpty()) emptyList() else query(
            "SELECT * FROM song_genre_cross_ref WHERE serverId = ? AND songId IN (${placeholders(ids.size)})",
            listOf<Any?>(serverId) + ids,
        ) { SongGenreCrossRef(it.getString("serverId"), it.getString("songId"), it.getString("genreName"), it.getInt("position")) }

    override suspend fun scopedAlbums(serverId: String, ids: List<String>): List<AlbumEntity> =
        if (ids.isEmpty()) emptyList() else query(
            "SELECT * FROM albums WHERE serverId = ? AND id IN (${placeholders(ids.size)})",
            listOf<Any?>(serverId) + ids,
        ) { rs ->
            val genresJson = rs.getString("genres").orEmpty()
            val genres = runCatching { Json.parseToJsonElement(genresJson).jsonArray.map { it.jsonPrimitive.content } }.getOrDefault(emptyList())
            AlbumEntity(
                serverId = rs.getString("serverId"),
                id = rs.getString("id"),
                title = rs.getString("title"),
                displayArtist = rs.getString("displayArtist"),
                genres = genres,
                isStarred = rs.getInt("isStarred") != 0,
                playCount = rs.getLong("playCount"),
                year = rs.getObject("year")?.let { (it as Number).toInt() },
            )
        }

    override suspend fun scopedAlbumArtists(serverId: String, ids: List<String>): List<AlbumArtistCrossRef> =
        if (ids.isEmpty()) emptyList() else query(
            "SELECT * FROM album_artist_cross_ref WHERE serverId = ? AND albumId IN (${placeholders(ids.size)})",
            listOf<Any?>(serverId) + ids,
        ) { AlbumArtistCrossRef(it.getString("serverId"), it.getString("albumId"), it.getString("artistId"), it.getString("artistName"), it.getString("role"), it.getInt("position")) }

    override suspend fun scopedAlbumSignals(serverId: String, albumIds: List<String>): List<AlbumSignalRow> =
        if (albumIds.isEmpty()) emptyList() else query(
            "SELECT id, isStarred, playCount, year FROM albums WHERE serverId = ? AND id IN (${placeholders(albumIds.size)})",
            listOf<Any?>(serverId) + albumIds,
        ) { AlbumSignalRow(it.getString("id"), it.getInt("isStarred") != 0, it.getLong("playCount"), it.getObject("year")?.let { v -> (v as Number).toInt() }) }

    override suspend fun starredArtistIds(serverId: String): List<String> =
        query("SELECT id FROM artists WHERE serverId = ? AND isStarred = 1", serverId) { it.getString(1) }

    override suspend fun userPlaylistSongIdsAll(serverId: String, limit: Int): List<String> = query(
        "SELECT r.songId FROM playlist_song_cross_ref AS r INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId WHERE r.serverId = ? AND p.isSmart = 0 AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐') GROUP BY r.songId ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC LIMIT ?",
        serverId, limit,
    ) { it.getString(1) }

    override suspend fun userPlaylistSongIdsFolder(serverId: String, folderId: String, limit: Int): List<String> = query(
        """
        SELECT r.songId FROM playlist_song_cross_ref AS r
        INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId
        INNER JOIN daily_reco_folder_membership AS m ON m.serverId = r.serverId AND m.songId = r.songId AND m.folderId = ?
        WHERE r.serverId = ? AND p.isSmart = 0 AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐') GROUP BY r.songId ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC LIMIT ?
        """.trimIndent(),
        folderId, serverId, limit,
    ) { it.getString(1) }

    override suspend fun userPlaylistSongIdsLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT r.songId FROM playlist_song_cross_ref AS r
            INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId
            WHERE r.serverId = ? AND p.isSmart = 0 AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐') AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = r.serverId AND e.itemId = r.songId AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            ) GROUP BY r.songId ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun legacyHistoryAll(serverId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow> = query(
        "SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs FROM listening_history AS h INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId WHERE h.serverId = ? AND h.playedAtEpochMs BETWEEN ? AND ? GROUP BY h.songId ORDER BY playedAtEpochMs DESC, h.songId ASC LIMIT ?",
        serverId, cutoffMs, nowMs, limit,
    ) { LegacyHistoryRow(it.getString(1), it.getLong(2)) }

    override suspend fun legacyHistoryFolder(serverId: String, folderId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow> = query(
        """
        SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs FROM listening_history AS h
        INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId
        INNER JOIN daily_reco_folder_membership AS m ON m.serverId = h.serverId AND m.songId = h.songId AND m.folderId = ?
        WHERE h.serverId = ? AND h.playedAtEpochMs BETWEEN ? AND ?
        GROUP BY h.songId ORDER BY playedAtEpochMs DESC, h.songId ASC LIMIT ?
        """.trimIndent(),
        folderId, serverId, cutoffMs, nowMs, limit,
    ) { LegacyHistoryRow(it.getString(1), it.getLong(2)) }

    override suspend fun legacyHistoryLocal(serverId: String, enabledRootIds: List<String>, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs FROM listening_history AS h
            INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId
            WHERE h.serverId = ? AND h.playedAtEpochMs BETWEEN ? AND ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = h.serverId AND e.itemId = h.songId AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            ) GROUP BY h.songId ORDER BY playedAtEpochMs DESC, h.songId ASC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, cutoffMs, nowMs) + enabledRootIds + listOf<Any?>(limit),
        ) { LegacyHistoryRow(it.getString(1), it.getLong(2)) }

    override suspend fun updateAfterPublish(serverId: String, folderKey: String, cursor: String?, now: Long, manual: Boolean, algorithmVersion: Int) {
        update(
            "UPDATE daily_reco_scope_state SET samplingCursor = COALESCE(?, samplingCursor), lastAccessAtMs = ?, lastManualAtMs = CASE WHEN ? THEN ? ELSE lastManualAtMs END, algorithmVersion = ? WHERE serverId = ? AND folderKey = ?",
            cursor, now, if (manual) 1 else 0, now, algorithmVersion, serverId, folderKey,
        )
    }

    override suspend fun candidateIdsFolder(serverId: String, folderId: String, after: String, limit: Int): List<String> = query(
        "SELECT songId FROM daily_reco_folder_membership WHERE serverId = ? AND folderId = ? AND songId > ? ORDER BY songId ASC LIMIT ?",
        serverId, folderId, after, limit,
    ) { it.getString(1) }

    override suspend fun candidateIdsLocal(serverId: String, enabledRootIds: List<String>, after: String, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT s.id FROM songs AS s WHERE s.serverId = ? AND s.id > ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            ) ORDER BY s.id ASC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, after) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun listenEvents(serverId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow> = query(
        "SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId WHERE e.serverId = ? AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN ? AND ? ORDER BY e.occurredAtMs DESC, e.eventId DESC LIMIT ?",
        serverId, cutoffMs, nowMs, limit,
    ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun listenEventsFolder(serverId: String, folderId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow> = query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        INNER JOIN daily_reco_folder_membership AS m ON m.serverId = e.serverId AND m.songId = e.songId AND m.folderId = ?
        WHERE e.serverId = ? AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN ? AND ? ORDER BY e.occurredAtMs DESC, e.eventId DESC LIMIT ?
        """.trimIndent(),
        folderId, serverId, cutoffMs, nowMs, limit,
    ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun listenEventsLocal(serverId: String, enabledRootIds: List<String>, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e
            INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
            WHERE e.serverId = ? AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN ? AND ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS re
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = re.serverId AND rs.rootId = re.rootId AND rs.pendingReconnect = 0
                WHERE re.serverId = e.serverId AND re.itemId = e.songId AND re.kind = 'song' AND re.rootId IN (${placeholders(enabledRootIds.size)})
            ) ORDER BY e.occurredAtMs DESC, e.eventId DESC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, cutoffMs, nowMs) + enabledRootIds + listOf<Any?>(limit),
        ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun dislikeEvents(serverId: String, nowMs: Long): List<DailyRecommendationEventRow> = query(
        "SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId WHERE e.serverId = ? AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= ? ORDER BY e.occurredAtMs DESC, e.eventId DESC",
        serverId, nowMs,
    ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun dislikeEventsFolder(serverId: String, folderId: String, nowMs: Long): List<DailyRecommendationEventRow> = query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        INNER JOIN daily_reco_folder_membership AS m ON m.serverId = e.serverId AND m.songId = e.songId AND m.folderId = ?
        WHERE e.serverId = ? AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= ? ORDER BY e.occurredAtMs DESC, e.eventId DESC
        """.trimIndent(),
        folderId, serverId, nowMs,
    ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun dislikeEventsLocal(serverId: String, enabledRootIds: List<String>, nowMs: Long): List<DailyRecommendationEventRow> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome FROM daily_reco_listen_events AS e
            INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
            WHERE e.serverId = ? AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS re
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = re.serverId AND rs.rootId = re.rootId AND rs.pendingReconnect = 0
                WHERE re.serverId = e.serverId AND re.itemId = e.songId AND re.kind = 'song' AND re.rootId IN (${placeholders(enabledRootIds.size)})
            ) ORDER BY e.occurredAtMs DESC, e.eventId DESC
            """.trimIndent(),
            listOf<Any?>(serverId, nowMs) + enabledRootIds,
        ) { DailyRecommendationEventRow(it.getString(1), it.getString(2), it.getLong(3), it.getLong(4), it.getString(5)) }

    override suspend fun exposedIdsAll(serverId: String, folderKey: String, day: Long, firstDay: Long, limit: Int): List<String> = emptyList()
    override suspend fun exposedIdsFolder(serverId: String, folderKey: String, folderId: String, day: Long, firstDay: Long, limit: Int): List<String> = emptyList()
    override suspend fun exposedIdsLocal(serverId: String, folderKey: String, enabledRootIds: List<String>, day: Long, firstDay: Long, limit: Int): List<String> = emptyList()

    override suspend fun exposedSongDaysAll(
        serverId: String,
        folderKey: String,
        day: Long,
        firstDay: Long,
        limit: Int,
    ): List<ExposedSongDayRow> = query(
        """
        SELECT i.songId AS songId, MAX(i.day) AS lastDay
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        WHERE i.serverId = ? AND i.folderKey = ? AND i.day < ? AND i.day >= ?
        GROUP BY i.songId
        ORDER BY lastDay DESC, i.songId ASC
        LIMIT ?
        """.trimIndent(),
        serverId, folderKey, day, firstDay, limit,
    ) { ExposedSongDayRow(it.getString("songId"), it.getLong("lastDay")) }

    override suspend fun exposedSongDaysFolder(
        serverId: String,
        folderKey: String,
        folderId: String,
        day: Long,
        firstDay: Long,
        limit: Int,
    ): List<ExposedSongDayRow> = query(
        """
        SELECT i.songId AS songId, MAX(i.day) AS lastDay
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = i.serverId AND m.songId = i.songId AND m.folderId = ?
        WHERE i.serverId = ? AND i.folderKey = ? AND i.day < ? AND i.day >= ?
        GROUP BY i.songId
        ORDER BY lastDay DESC, i.songId ASC
        LIMIT ?
        """.trimIndent(),
        folderId, serverId, folderKey, day, firstDay, limit,
    ) { ExposedSongDayRow(it.getString("songId"), it.getLong("lastDay")) }

    override suspend fun exposedSongDaysLocal(
        serverId: String,
        folderKey: String,
        enabledRootIds: List<String>,
        day: Long,
        firstDay: Long,
        limit: Int,
    ): List<ExposedSongDayRow> = if (enabledRootIds.isEmpty()) {
        emptyList()
    } else {
        query(
            """
            SELECT i.songId AS songId, MAX(i.day) AS lastDay
            FROM daily_reco_items AS i
            INNER JOIN daily_reco_snapshots AS h
              ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
            INNER JOIN local_root_entries AS e
              ON e.serverId = i.serverId AND e.itemId = i.songId AND e.kind = 'song'
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE i.serverId = ? AND i.folderKey = ? AND i.day < ? AND i.day >= ?
              AND e.rootId IN (${placeholders(enabledRootIds.size)})
            GROUP BY i.songId
            ORDER BY lastDay DESC, i.songId ASC
            LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, folderKey, day, firstDay) + enabledRootIds + listOf<Any?>(limit),
        ) { ExposedSongDayRow(it.getString("songId"), it.getLong("lastDay")) }
    }

    override suspend fun upsertListenEvent(event: DailyRecommendationListenEventEntity) {
        update(
            """
            INSERT INTO daily_reco_listen_events (serverId, eventId, songId, occurredAtMs, outcome, heardMs)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(serverId, eventId) DO UPDATE SET songId = excluded.songId,
                occurredAtMs = excluded.occurredAtMs, outcome = excluded.outcome, heardMs = excluded.heardMs
            """.trimIndent(),
            event.serverId, event.eventId, event.songId, event.occurredAtMs, event.outcome, event.heardMs,
        )
    }

    override suspend fun upsertListenEvents(events: List<DailyRecommendationListenEventEntity>) {
        events.forEach { upsertListenEvent(it) }
    }

    override suspend fun songExists(serverId: String, songId: String): Boolean =
        query("SELECT 1 FROM songs WHERE serverId = ? AND id = ? LIMIT 1", serverId, songId) { 1 }.isNotEmpty()

    override suspend fun folderMembershipExists(serverId: String, songId: String, folderId: String): Boolean =
        query("SELECT 1 FROM daily_reco_folder_membership WHERE serverId = ? AND songId = ? AND folderId = ? LIMIT 1", serverId, songId, folderId) { 1 }.isNotEmpty()

    override suspend fun localMembershipExists(serverId: String, songId: String, enabledRootIds: List<String>): Boolean =
        enabledRootIds.isNotEmpty() && query(
            "SELECT 1 FROM local_root_entries WHERE serverId = ? AND itemId = ? AND kind = 'song' AND rootId IN (${placeholders(enabledRootIds.size)}) LIMIT 1",
            listOf<Any?>(serverId, songId) + enabledRootIds,
        ) { 1 }.isNotEmpty()

    override suspend fun countExistingSongs(serverId: String, songIds: List<String>): Int =
        if (songIds.isEmpty()) {
            0
        } else {
            query(
                "SELECT COUNT(DISTINCT id) FROM songs WHERE serverId = ? AND id IN (${placeholders(songIds.size)})",
                listOf<Any?>(serverId) + songIds,
            ) { it.getInt(1) }.single()
        }

    override suspend fun countExistingFolderMemberships(serverId: String, folderId: String, songIds: List<String>): Int =
        if (songIds.isEmpty()) {
            0
        } else {
            query(
                "SELECT COUNT(DISTINCT songId) FROM daily_reco_folder_membership WHERE serverId = ? AND folderId = ? AND songId IN (${placeholders(songIds.size)})",
                listOf<Any?>(serverId, folderId) + songIds,
            ) { it.getInt(1) }.single()
        }

    override suspend fun countExistingLocalMemberships(serverId: String, songIds: List<String>, enabledRootIds: List<String>): Int =
        if (songIds.isEmpty() || enabledRootIds.isEmpty()) {
            0
        } else {
            query(
                """
                SELECT COUNT(DISTINCT e.itemId)
                FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs
                  ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.itemId
                WHERE e.serverId = ? AND e.kind = 'song'
                  AND e.itemId IN (${placeholders(songIds.size)})
                  AND e.rootId IN (${placeholders(enabledRootIds.size)})
                """.trimIndent(),
                listOf<Any?>(serverId) + songIds + enabledRootIds,
            ) { it.getInt(1) }.single()
        }

    override suspend fun snapshotForDay(serverId: String, folderKey: String, day: Long): DailyRecommendationSnapshotEntity? = query(
        "SELECT * FROM daily_reco_snapshots WHERE serverId = ? AND folderKey = ? AND day = ?", serverId, folderKey, day,
    ) { mapSnapshot(it) }.singleOrNull()

    override suspend fun updateSnapshot(
        serverId: String, folderKey: String, day: Long, revision: Long, state: String,
        algorithmVersion: Int, generatedAtMs: Long, zoneId: String, manualOrdinal: Int,
        itemCount: Int, coldUpgradeUsed: Boolean, repairUsed: Boolean, catalogEpoch: Long,
    ): Int = update(
        "UPDATE daily_reco_snapshots SET revision = ?, state = ?, algorithmVersion = ?, generatedAtMs = ?, zoneId = ?, manualOrdinal = ?, itemCount = ?, coldUpgradeUsed = ?, repairUsed = ?, catalogEpoch = ? WHERE serverId = ? AND folderKey = ? AND day = ?",
        revision, state, algorithmVersion, generatedAtMs, zoneId, manualOrdinal, itemCount,
        if (coldUpgradeUsed) 1 else 0, if (repairUsed) 1 else 0, catalogEpoch, serverId, folderKey, day,
    )

    override suspend fun updateSnapshotRevisionAndCount(serverId: String, folderKey: String, day: Long, revision: Long, itemCount: Int): Int =
        update("UPDATE daily_reco_snapshots SET revision = ?, itemCount = ? WHERE serverId = ? AND folderKey = ? AND day = ?", revision, itemCount, serverId, folderKey, day)

    override suspend fun insertSnapshot(snapshot: DailyRecommendationSnapshotEntity) {
        update(
            "INSERT INTO daily_reco_snapshots (serverId, folderKey, day, revision, state, algorithmVersion, generatedAtMs, zoneId, manualOrdinal, itemCount, coldUpgradeUsed, repairUsed, catalogEpoch) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            snapshot.serverId, snapshot.folderKey, snapshot.day, snapshot.revision, snapshot.state, snapshot.algorithmVersion,
            snapshot.generatedAtMs, snapshot.zoneId, snapshot.manualOrdinal, snapshot.itemCount,
            if (snapshot.coldUpgradeUsed) 1 else 0, if (snapshot.repairUsed) 1 else 0, snapshot.catalogEpoch,
        )
    }

    override suspend fun rawSnapshotItems(serverId: String, folderKey: String, day: Long): List<DailyRecommendationItemEntity> = query(
        "SELECT * FROM daily_reco_items WHERE serverId = ? AND folderKey = ? AND day = ? ORDER BY position ASC",
        serverId, folderKey, day,
    ) { DailyRecommendationItemEntity(it.getString("serverId"), it.getString("folderKey"), it.getLong("day"), it.getInt("position"), it.getString("songId"), it.getString("lane"), it.getString("reasonCode")) }

    override suspend fun deleteItems(serverId: String, folderKey: String, day: Long) {
        update("DELETE FROM daily_reco_items WHERE serverId = ? AND folderKey = ? AND day = ?", serverId, folderKey, day)
    }

    override suspend fun insertItems(items: List<DailyRecommendationItemEntity>) {
        items.forEach {
            update(
                "INSERT INTO daily_reco_items (serverId, folderKey, day, position, songId, lane, reasonCode) VALUES (?, ?, ?, ?, ?, ?, ?)",
                it.serverId, it.folderKey, it.day, it.position, it.songId, it.lane, it.reasonCode,
            )
        }
    }

    override suspend fun deleteOldSnapshots(serverId: String, oldestDay: Long, cutoffMs: Long): Int = update(
        "DELETE FROM daily_reco_snapshots WHERE serverId = ? AND day < ? AND generatedAtMs < ?",
        serverId, oldestDay, cutoffMs,
    )

    override suspend fun folderKeys(serverId: String): List<String> = query(
        "SELECT folderKey FROM daily_reco_scope_state WHERE serverId = ?",
        serverId,
    ) { it.getString(1) }

    override suspend fun trimSnapshots(serverId: String, folderKey: String, day: Long, maxSnapshots: Int): Int = update(
        """
        DELETE FROM daily_reco_snapshots WHERE serverId = ? AND folderKey = ? AND day IN (
            SELECT day FROM daily_reco_snapshots WHERE serverId = ? AND folderKey = ?
            ORDER BY CASE WHEN day <= ? THEN day END DESC, day ASC
            LIMIT -1 OFFSET ?
        )
        """.trimIndent(),
        serverId, folderKey, serverId, folderKey, day, maxSnapshots,
    )
    override suspend fun deleteExpiredListenEvents(serverId: String, cutoffMs: Long, batchSize: Int): Int = update(
        """
        DELETE FROM daily_reco_listen_events WHERE serverId = ? AND eventId IN (
            SELECT eventId FROM daily_reco_listen_events
            WHERE serverId = ? AND outcome != 'DISLIKE' AND occurredAtMs < ?
            ORDER BY occurredAtMs ASC, eventId ASC LIMIT ?
        )
        """.trimIndent(),
        serverId, serverId, cutoffMs, batchSize,
    )

    override suspend fun trimListenEvents(serverId: String, maxEvents: Int, batchSize: Int): Int = update(
        """
        DELETE FROM daily_reco_listen_events WHERE serverId = ? AND eventId IN (
            SELECT eventId FROM daily_reco_listen_events
            WHERE serverId = ? AND outcome != 'DISLIKE'
            ORDER BY occurredAtMs DESC, eventId DESC LIMIT ? OFFSET ?
        )
        """.trimIndent(),
        serverId, serverId, batchSize, maxEvents,
    )

    override suspend fun insertAffinities(rows: List<DailyRecommendationAffinityEntity>) {
        rows.forEach {
            update(
                "INSERT INTO daily_reco_affinity (serverId, folderKey, dimension, affinityKey, weight, computedAtMs, algorithmVersion) VALUES (?, ?, ?, ?, ?, ?, ?)",
                it.serverId, it.folderKey, it.dimension, it.affinityKey, it.weight, it.computedAtMs, it.algorithmVersion,
            )
        }
    }

    override suspend fun clearScopeAffinity(serverId: String, folderKey: String) {
        update("DELETE FROM daily_reco_affinity WHERE serverId = ? AND folderKey = ?", serverId, folderKey)
    }

    override suspend fun deleteAffinity(serverId: String) {
        update("DELETE FROM daily_reco_affinity WHERE serverId = ?", serverId)
    }

    override suspend fun topAffinityGenreKeys(serverId: String, folderKey: String, limit: Int): List<String> = query(
        "SELECT affinityKey FROM daily_reco_affinity WHERE serverId = ? AND folderKey = ? AND dimension = 'genre' AND weight > 0 ORDER BY weight DESC, affinityKey ASC LIMIT ?",
        serverId, folderKey, limit,
    ) { it.getString(1) }

    override suspend fun canonicalGenreName(serverId: String, lowerName: String): String? = query(
        "SELECT genreName FROM song_genre_cross_ref WHERE serverId = ? AND LOWER(genreName) = ? LIMIT 1",
        serverId, lowerName,
    ) { it.getString(1) }.singleOrNull()

    override suspend fun topFallbackGenresAll(serverId: String, limit: Int): List<String> = query(
        "SELECT genreName FROM song_genre_cross_ref WHERE serverId = ? GROUP BY genreName ORDER BY COUNT(*) DESC, genreName ASC LIMIT ?",
        serverId, limit,
    ) { it.getString(1) }

    override suspend fun topFallbackGenresFolder(serverId: String, folderId: String, limit: Int): List<String> = query(
        "SELECT g.genreName FROM song_genre_cross_ref AS g INNER JOIN daily_reco_folder_membership AS m ON m.serverId = g.serverId AND m.songId = g.songId AND m.folderId = ? WHERE g.serverId = ? GROUP BY g.genreName ORDER BY COUNT(*) DESC, g.genreName ASC LIMIT ?",
        folderId, serverId, limit,
    ) { it.getString(1) }

    override suspend fun playableLocalIds(serverId: String, enabledRootIds: List<String>, songIds: List<String>): List<String> = emptyList()

    override suspend fun allDislikedSongIds(serverId: String): List<String> = query(
        "SELECT DISTINCT songId FROM daily_reco_listen_events WHERE serverId = ? AND outcome = 'DISLIKE'",
        serverId,
    ) { it.getString(1) }

    override suspend fun exportNonDislikeEvents(
        serverId: String,
        cutoffMs: Long,
        nowMs: Long,
        limit: Int,
    ): List<DailyRecommendationEventRow> = query(
        """
        SELECT eventId, songId, occurredAtMs, heardMs, outcome
        FROM daily_reco_listen_events
        WHERE serverId = ? AND outcome != 'DISLIKE' AND occurredAtMs BETWEEN ? AND ?
        ORDER BY occurredAtMs DESC, eventId DESC
        LIMIT ?
        """.trimIndent(),
        serverId, cutoffMs, nowMs, limit,
    ) { DailyRecommendationEventRow(it.getString("eventId"), it.getString("songId"), it.getLong("occurredAtMs"), it.getLong("heardMs"), it.getString("outcome")) }

    override suspend fun exportDislikeEvents(serverId: String): List<DailyRecommendationEventRow> = query(
        """
        SELECT eventId, songId, occurredAtMs, heardMs, outcome
        FROM daily_reco_listen_events
        WHERE serverId = ? AND outcome = 'DISLIKE'
        ORDER BY occurredAtMs DESC, eventId DESC
        """.trimIndent(),
        serverId,
    ) { DailyRecommendationEventRow(it.getString("eventId"), it.getString("songId"), it.getLong("occurredAtMs"), it.getLong("heardMs"), it.getString("outcome")) }

    override suspend fun albumSnapshotBatch(serverId: String, after: String, limit: Int): List<AlbumSnapshotRow> = query(
        """
        SELECT id, title, isStarred, playCount, year
        FROM albums
        WHERE serverId = ? AND id > ?
        ORDER BY id ASC
        LIMIT ?
        """.trimIndent(),
        serverId, after, limit,
    ) { rs ->
        AlbumSnapshotRow(
            id = rs.getString("id"),
            title = rs.getString("title"),
            isStarred = rs.getInt("isStarred") != 0,
            playCount = rs.getLong("playCount"),
            year = rs.getObject("year")?.let { (it as Number).toInt() },
        )
    }

    private fun rowIdRange(sql: String, vararg args: Any?): RowIdRange = query(sql, *args) { rs ->
        RowIdRange(rs.getObject(1)?.let { (it as Number).toLong() }, rs.getObject(2)?.let { (it as Number).toLong() })
    }.single()

    override suspend fun genreRowIdRange(serverId: String, genreName: String): RowIdRange = rowIdRange(
        "SELECT MIN(rowid), MAX(rowid) FROM song_genre_cross_ref WHERE serverId = ? AND genreName = ?", serverId, genreName,
    )

    override suspend fun artistRowIdRange(serverId: String, artistId: String): RowIdRange = rowIdRange(
        "SELECT MIN(rowid), MAX(rowid) FROM song_artist_cross_ref WHERE serverId = ? AND artistId = ? AND role = 'ARTIST'", serverId, artistId,
    )

    override suspend fun genreWindowAll(serverId: String, genreName: String, fromRowId: Long, limit: Int): List<String> = query(
        "SELECT x.songId FROM song_genre_cross_ref AS x WHERE x.serverId = ? AND x.genreName = ? AND x.rowid >= ? ORDER BY x.rowid ASC LIMIT ?",
        serverId, genreName, fromRowId, limit,
    ) { it.getString(1) }

    override suspend fun genreWindowFolder(serverId: String, folderId: String, genreName: String, fromRowId: Long, limit: Int): List<String> = query(
        "SELECT x.songId FROM song_genre_cross_ref AS x INNER JOIN daily_reco_folder_membership AS m ON m.serverId = x.serverId AND m.songId = x.songId AND m.folderId = ? WHERE x.serverId = ? AND x.genreName = ? AND x.rowid >= ? ORDER BY x.rowid ASC LIMIT ?",
        folderId, serverId, genreName, fromRowId, limit,
    ) { it.getString(1) }

    override suspend fun genreWindowLocal(serverId: String, enabledRootIds: List<String>, genreName: String, fromRowId: Long, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT x.songId FROM song_genre_cross_ref AS x WHERE x.serverId = ? AND x.genreName = ? AND x.rowid >= ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = x.serverId AND e.itemId = x.songId AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            )
            ORDER BY x.rowid ASC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, genreName, fromRowId) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun artistWindowAll(serverId: String, artistId: String, fromRowId: Long, limit: Int): List<String> = query(
        "SELECT x.songId FROM song_artist_cross_ref AS x WHERE x.serverId = ? AND x.artistId = ? AND x.role = 'ARTIST' AND x.rowid >= ? ORDER BY x.rowid ASC LIMIT ?",
        serverId, artistId, fromRowId, limit,
    ) { it.getString(1) }

    override suspend fun artistWindowFolder(serverId: String, folderId: String, artistId: String, fromRowId: Long, limit: Int): List<String> = query(
        "SELECT x.songId FROM song_artist_cross_ref AS x INNER JOIN daily_reco_folder_membership AS m ON m.serverId = x.serverId AND m.songId = x.songId AND m.folderId = ? WHERE x.serverId = ? AND x.artistId = ? AND x.role = 'ARTIST' AND x.rowid >= ? ORDER BY x.rowid ASC LIMIT ?",
        folderId, serverId, artistId, fromRowId, limit,
    ) { it.getString(1) }

    override suspend fun artistWindowLocal(serverId: String, enabledRootIds: List<String>, artistId: String, fromRowId: Long, limit: Int): List<String> =
        if (enabledRootIds.isEmpty()) emptyList() else query(
            """
            SELECT x.songId FROM song_artist_cross_ref AS x WHERE x.serverId = ? AND x.artistId = ? AND x.role = 'ARTIST' AND x.rowid >= ? AND EXISTS (
                SELECT 1 FROM local_root_entries AS e
                INNER JOIN local_root_snapshots AS rs ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
                WHERE e.serverId = x.serverId AND e.itemId = x.songId AND e.kind = 'song' AND e.rootId IN (${placeholders(enabledRootIds.size)})
            )
            ORDER BY x.rowid ASC LIMIT ?
            """.trimIndent(),
            listOf<Any?>(serverId, artistId, fromRowId) + enabledRootIds + listOf<Any?>(limit),
        ) { it.getString(1) }

    override suspend fun genreSongCounts(serverId: String, genreNames: List<String>): List<GenreSongCountRow> =
        if (genreNames.isEmpty()) emptyList() else query(
            "SELECT genreName, COUNT(*) FROM song_genre_cross_ref WHERE serverId = ? AND genreName IN (${placeholders(genreNames.size)}) GROUP BY genreName",
            listOf<Any?>(serverId) + genreNames,
        ) { GenreSongCountRow(it.getString(1), it.getInt(2)) }

    override suspend fun songCount(serverId: String): Int =
        query("SELECT COUNT(*) FROM songs WHERE serverId = ?", serverId) { it.getInt(1) }.single()

    override suspend fun songPageAll(serverId: String, after: String, limit: Int): List<SongEntity> =
        scopedSongs(serverId, candidateIdsAll(serverId, after, limit)).sortedBy { it.id }

    override suspend fun artistRefsInRange(serverId: String, after: String, last: String): List<SongArtistCrossRef> = query(
        "SELECT * FROM song_artist_cross_ref WHERE serverId = ? AND songId > ? AND songId <= ?", serverId, after, last,
    ) { SongArtistCrossRef(it.getString("serverId"), it.getString("songId"), it.getString("artistId"), it.getString("artistName"), it.getString("role"), it.getInt("position")) }

    override suspend fun genreRefsInRange(serverId: String, after: String, last: String): List<SongGenreCrossRef> = query(
        "SELECT * FROM song_genre_cross_ref WHERE serverId = ? AND songId > ? AND songId <= ?", serverId, after, last,
    ) { SongGenreCrossRef(it.getString("serverId"), it.getString("songId"), it.getString("genreName"), it.getInt("position")) }
}
