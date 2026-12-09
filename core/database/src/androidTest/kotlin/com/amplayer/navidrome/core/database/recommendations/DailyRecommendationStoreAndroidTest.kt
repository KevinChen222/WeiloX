package com.amplayer.navidrome.core.database.recommendations

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.ListeningHistoryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.repository.RoomLocalRootCatalog
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyRecommendationStoreAndroidTest {
    private lateinit var db: AmPlayerDatabase
    private lateinit var store: DailyRecommendationStore
    private val a = ServerId("server-a")
    private val b = ServerId("server-b")
    private val local = ServerId("local:scope")
    private val zone = ZoneId.of("America/New_York")
    private val now = Instant.parse("2025-03-09T04:30:00Z").toEpochMilli()
    private val day = DailyRecommendationRollover.epochDay(now, zone)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AmPlayerDatabase::class.java)
            .allowMainThreadQueries().build()
        store = DailyRecommendationStore(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun sameIdsAndFolderNamesDoNotShareCandidatesEventsSnapshotOrRelations() = runBlocking {
        val dao = db.dailyRecommendationDao()
        db.songDao().upsertSongs(listOf(
            song(a, "same"), song(a, "guess").copy(musicFolderId = "all"), song(a, "other"), song(b, "same"),
        ))
        db.songDao().upsertArtistCrossRefs(listOf(
            SongArtistCrossRef(a.value, "same", "artist-a", "Artist A"),
            SongArtistCrossRef(b.value, "same", "artist-b", "Artist B"),
        ))
        db.songDao().upsertGenreCrossRefs(listOf(
            SongGenreCrossRef(a.value, "same", "Genre A"), SongGenreCrossRef(b.value, "same", "Genre B"),
        ))
        dao.upsertFolderMembership(listOf(
            DailyRecommendationFolderMembershipEntity(a.value, "same", "all"),
            DailyRecommendationFolderMembershipEntity(a.value, "other", "other"),
            DailyRecommendationFolderMembershipEntity(b.value, "same", "other"),
        ))
        val claimA = claim(a, "folder:all")
        val claimB = claim(b, "folder:other")
        val eventTime = System.currentTimeMillis() - 1_000
        store.recordListen(a, claimA.token, "event-a", "same", eventTime, 10_000, false)
        store.recordListen(a, claimA.token, "event-other", "other", eventTime, 10_000, false)
        store.recordListen(b, claimB.token, "event-b", "same", eventTime, 10_000, false)
        store.recordListen(a, claimA.token, "event-a", "same", eventTime, 10_000, false)
        store.recordListen(a, claimA.token, "expired", "same", eventTime - 91 * DAY_MS, 10_000, false)
        store.recordListen(a, claimA.token, "future", "same", eventTime + DAY_MS, 10_000, false)

        assertEquals(listOf("same"), store.readInput(claimA, "all", emptyList()).songs.map { it.id })
        assertEquals(listOf("event-a"), store.readInput(claimA, "all", emptyList()).events.map { it.eventId })
        assertEquals(listOf("event-b"), store.readInput(claimB, "other", emptyList()).events.map { it.eventId })
        assertTrue(store.readInput(claimA, null, emptyList()).songs.isEmpty())
        assertFalse(publish(claimA, listOf("same", "guess"), folder = "all"))
        assertFalse(publish(claimA, listOf("same"), folder = "other"))
        assertTrue(publish(claimA, listOf("same"), folder = "all"))
        assertTrue(publish(claimB, listOf("same"), folder = "other"))
        val aResult = requireNotNull(store.observe(a, "folder:all", day, "all", emptyList()).first()).songs.single()
        assertEquals(a, aResult.serverId)
        assertEquals(listOf("artist-a"), aResult.artists.map { it.id })
        assertEquals(listOf("Genre A"), aResult.genres.toList())
        assertNull(store.observe(a, "all", day, null, emptyList()).first())
        assertEquals(b, store.observe(b, "folder:other", day, "other", emptyList()).first()?.songs?.single()?.serverId)

        // A supplemental list cannot move an already verified member to a different folder.
        assertTrue(store.admitSupplement(claim(a, "folder:other"), listOf(Song(
            serverId = a, id = "same", title = "Stale listing", displayArtist = "A", musicFolderId = "other",
        ))))
        assertTrue(dao.folderMembershipExists(a.value, "same", "all"))
        assertFalse(dao.folderMembershipExists(a.value, "same", "other"))

        store.revoke(a)
        assertNull(store.observe(a, "folder:all", day, "all", emptyList()).first())
        store.deleteSource(a)
        assertNull(store.activate(a))
        assertNull(dao.scope(a.value, "folder:all"))
        assertFalse(dao.folderMembershipExists(a.value, "same", "all"))
        assertEquals(b, store.observe(b, "folder:other", day, "other", emptyList()).first()?.songs?.single()?.serverId)
    }

    @Test
    fun publishIsAtomicAndSameDayCountSurvivesCatalogReset() = runBlocking {
        val dao = db.dailyRecommendationDao()
        db.songDao().upsertSongs(listOf(song(a, "one"), song(a, "two")))
        val stale = claim(a)
        val winner = claim(a)
        assertFalse(publish(stale, listOf("two")))
        assertFalse(publish(winner, listOf("one"), timestamp = now + 4 * 60 * 60_000L)) // wrong logical day (04:30 EDT)
        assertTrue(publish(winner, listOf("one", "two"), ordinal = 1, cursor = "one"))
        assertFalse(publish(winner, listOf("two"))) // a claim can only publish once
        val next = claim(a)

        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER fail_recommendation_items BEFORE INSERT ON daily_reco_items
            WHEN NEW.position = 1 BEGIN SELECT RAISE(ABORT, 'test rollback'); END
        """.trimIndent())
        val failed = runCatching { publish(next, listOf("two", "one"), ordinal = 2, cursor = "two") }
        assertTrue(failed.isFailure)
        val original = requireNotNull(store.observe(a, "all", day, null, emptyList()).first())
        assertEquals(winner.revision, original.revision)
        assertEquals(listOf("one", "two"), original.songs.map { it.id })
        assertEquals(1, original.manualOrdinal)
        assertEquals("one", dao.scope(a.value, "all")?.samplingCursor)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_recommendation_items")

        var checks = 0
        assertFalse(store.publish(next, now, zone.id, 2, 1, false, listOf("two"), null, emptyList(),
            nextCursor = "two", isCurrent = { ++checks < 3 }))
        assertEquals(winner.revision, store.observe(a, "all", day, null, emptyList()).first()?.revision)
        assertEquals("one", dao.scope(a.value, "all")?.samplingCursor)

        store.invalidateCatalog(a)
        assertFalse(publish(next, listOf("two"), ordinal = 2))
        assertNull(store.observe(a, "all", day, null, emptyList()).first())
        assertNull(dao.scope(a.value, "all")?.samplingCursor)
        assertTrue(publish(claim(a), listOf("two")))
        assertEquals(1, store.observe(a, "all", day, null, emptyList()).first()?.manualOrdinal)
        assertNull(store.observe(a, "all", day - 1, null, emptyList()).first())
        assertEquals(day, store.observe(a, "all", day + 1, null, emptyList()).first()?.day)
    }

    @Test
    fun localReconnectKeepsMetadataButRevokedRootFencesOutstandingClaims() = runBlocking {
        val keep = LocalCatalogRoot("keep", "file:///keep", true)
        val remove = LocalCatalogRoot("remove", "file:///remove", true)
        val dao = db.localRootDao()
        db.songDao().upsertSongs(listOf(song(local, "same"), song(a, "same")))
        for (root in listOf(keep, remove)) {
            dao.upsertSnapshot(LocalRootSnapshotEntity(local.value, root.id, root.uri, false, now))
            dao.upsertEntries(listOf(LocalRootEntryEntity(local.value, root.id, LocalRootEntryEntity.SONG, "scan", "same")))
        }
        val selected = claim(local, "local")
        assertTrue(publish(selected, listOf("same"), roots = listOf(keep.id, remove.id)))
        val catalog = RoomLocalRootCatalog(db)
        catalog.pending(local, remove)
        assertEquals(local, store.observe(local, "local", day, null, listOf(remove.id)).first()?.songs?.single()?.serverId)
        assertTrue(store.playableLocalIds(local, listOf(remove.id), listOf("same")).isEmpty())
        assertEquals(setOf("same"), store.playableLocalIds(local, listOf(keep.id), listOf("same")))

        val stale = claim(local, "local")
        catalog.reconcile(local, listOf(keep, remove.copy(enabled = false)))
        assertFalse(publish(stale, listOf("same"), roots = listOf(keep.id, remove.id)))
        assertTrue(store.readInput(claim(local, "local"), null, listOf(remove.id)).songs.isEmpty())
        assertTrue(publish(claim(local, "local"), listOf("same"), roots = listOf(keep.id)))
        assertEquals(listOf("same"), store.observe(local, "local", day, null, listOf(keep.id)).first()?.songs?.map { it.id })
    }

    @Test
    fun heroAlbumsResolveInRankedOrderAndRefreshInLockstepAndDislikeRemovesAtomically() = runBlocking {
        db.albumDao().upsertAlbums(
            listOf(
                AlbumEntity(a.value, "alb-1", "Album One", displayArtist = "Artist 1", isStarred = true, playCount = 40, year = 1995),
                AlbumEntity(a.value, "alb-2", "Album Two", displayArtist = "Artist 2", isStarred = false, playCount = 10, year = 2020),
                AlbumEntity(b.value, "alb-1", "Foreign Album", displayArtist = "Other"),
            ),
        )
        db.albumDao().upsertArtistCrossRefs(
            listOf(
                AlbumArtistCrossRef(a.value, "alb-1", "ar-1", "Artist 1", AlbumArtistCrossRef.ROLE_ALBUM_ARTIST, 0),
                AlbumArtistCrossRef(b.value, "alb-1", "ar-b", "Other", AlbumArtistCrossRef.ROLE_ALBUM_ARTIST, 0),
            ),
        )
        db.artistDao().upsertArtists(listOf(ArtistEntity(a.value, "ar-1", "Artist 1", isStarred = true)))
        db.songDao().upsertSongs(
            listOf(
                song(a, "s1").copy(albumId = "alb-2", bpm = 120),
                song(a, "s2").copy(albumId = "alb-1", bpm = 92),
                song(a, "s3").copy(albumId = "alb-2", bpm = 122),
            ),
        )
        db.songDao().upsertGenreCrossRefs(
            listOf(
                SongGenreCrossRef(a.value, "s1", "Jazz"),
                SongGenreCrossRef(a.value, "s2", "Ambient"),
            ),
        )
        db.playlistDao().upsertPlaylist(PlaylistEntity(a.value, "pl-user", "Favorites", isSmart = false))
        db.playlistDao().upsertPlaylistSongs(listOf(PlaylistSongCrossRef(a.value, "pl-user", "s2", 0)))
        db.playbackPersistenceDao().insertHistoryEntry(
            ListeningHistoryEntity(serverId = a.value, songId = "s3", playedAtEpochMs = now - DAY_MS, durationPlayedMs = 60_000),
        )

        val claim1 = claim(a)
        val inputs = store.readInput(claim1, null, emptyList(), nowMs = now)
        assertEquals(true, inputs.albumSignals["alb-1"]?.isStarred)
        assertEquals(setOf("ar-1"), inputs.starredArtistIds)
        assertEquals(setOf("s2"), inputs.userPlaylistSongIds)
        assertTrue(inputs.legacyHistoryTimestamps.containsKey("s3"))

        assertTrue(
            store.publishItems(
                claim = claim1,
                generatedAtMs = now,
                zoneId = zone.id,
                manualOrdinal = 0,
                algorithmVersion = 2,
                provisional = false,
                items = listOf(
                    PublishedDailyItem("s1", "FAMILIAR", "STARRED"),
                    PublishedDailyItem("s2", "ADJACENT", "PLAYLIST"),
                    PublishedDailyItem("s3", "EXPLORE", "DISCOVERY"),
                ),
                folderId = null,
                enabledRootIds = emptyList(),
                genreAffinity = mapOf("genre:jazz" to 0.8, "genre:ambient" to 0.4),
            ),
        )

        val snap1 = requireNotNull(store.observe(a, "all", day, null, emptyList()).first())
        assertEquals(listOf("alb-2", "alb-1"), snap1.albums.map { it.id })
        assertEquals("Artist 1", snap1.albums[1].albumArtists.single().name)
        assertEquals("STARRED", snap1.itemReasonCodes["s1"])
        assertEquals("ADJACENT", snap1.itemLanes["s2"])
        assertEquals(listOf("Jazz", "Ambient"), store.topAffinityGenres(a, "all", limit = 2))

        // Atomic dislike removes s1, compacts positions, updates itemCount & revision, and updates hero albums
        assertTrue(store.dislikeAndRemoveFromSnapshot(a, "all", day, claim1.token, "s1", now + 1_000))
        val afterDislike = requireNotNull(store.observe(a, "all", day, null, emptyList()).first())
        assertEquals(listOf("s2", "s3"), afterDislike.songs.map { it.id })
        assertEquals(2, afterDislike.itemCount)
        assertTrue(afterDislike.revision > snap1.revision)
        assertEquals(listOf("alb-1", "alb-2"), afterDislike.albums.map { it.id })

        // Intent event and QUALIFIED -> COMPLETED upsert on same eventId
        assertTrue(store.recordIntentEvent(a, "s2", DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST, now + 2_000))
        store.recordListen(a, claim1.token, "ev-upgrade", "s2", now - 5_000, 30_000, DailyRecommendationListenEventEntity.QUALIFIED)
        store.recordListen(a, claim1.token, "ev-upgrade", "s2", now - 5_000, 160_000, DailyRecommendationListenEventEntity.COMPLETED)
        val nextClaim = claim(a)
        val refreshedInputs = store.readInput(nextClaim, null, emptyList(), nowMs = now + 5_000)
        val upgraded = refreshedInputs.events.filter { it.eventId == "ev-upgrade" }
        assertEquals(1, upgraded.size)
        assertEquals(DailyRecommendationListenEventEntity.COMPLETED, upgraded.single().outcome)
        assertEquals(160_000L, upgraded.single().heardMs)
        assertTrue(refreshedInputs.events.any { it.songId == "s1" && it.outcome == DailyRecommendationListenEventEntity.DISLIKE })
        assertTrue(refreshedInputs.events.any { it.songId == "s2" && it.outcome == DailyRecommendationListenEventEntity.ADD_TO_PLAYLIST })
    }

    private fun song(server: ServerId, id: String) = SongEntity(serverId = server.value, id = id, title = id, displayArtist = "Artist")

    private suspend fun claim(server: ServerId, key: String = "all") =
        requireNotNull(store.prepare(server, key, day, requireNotNull(store.activate(server))))

    private suspend fun publish(
        claim: RecommendationClaim,
        songs: List<String>,
        folder: String? = null,
        roots: List<String> = emptyList(),
        ordinal: Int = 0,
        cursor: String? = null,
        timestamp: Long = now,
    ) = store.publish(claim, timestamp, zone.id, ordinal, 1, false, songs, folder, roots, nextCursor = cursor)

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}
