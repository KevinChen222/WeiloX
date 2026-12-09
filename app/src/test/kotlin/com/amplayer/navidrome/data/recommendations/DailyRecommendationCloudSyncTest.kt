package com.amplayer.navidrome.data.recommendations

import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationSnapshot
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.PlaylistPrivacyException
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.ui.buildLibraryOverviewState
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationCloudSyncTest {

    private val serverId = ServerId("srv-device-a")
    private val server = ServerConfig(
        id = serverId,
        name = "Home NAS",
        primaryUrl = "https://Music.Example.com:443/navidrome/",
        username = "Alice",
    )
    private val scope = DailyScope.from(server)
    private val todayEpochDay = LocalDate.of(2026, 12, 7).toEpochDay()
    private val todayYyyyMmDd = 20261207
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `accountScopeKey normalizes URL and username and excludes local serverId UUID`() {
        val deviceA = ServerConfig(
            id = ServerId("uuid-device-a"),
            name = "Phone",
            primaryUrl = "https://NAS.Example.COM:443/navidrome/",
            username = "Alice",
        )
        val deviceB = ServerConfig(
            id = ServerId("uuid-device-b"),
            name = "Tablet",
            primaryUrl = "https://nas.example.com/navidrome",
            username = " alice ",
        )
        val local = ServerConfig(
            id = ServerId("local:music"),
            name = "Local",
            primaryUrl = "content://local",
            username = "alice",
            kind = ServerKind.LOCAL_FOLDER,
        )

        val keyA = DailyRecommendationCloudSync.computeAccountScopeKey(deviceA)
        val keyB = DailyRecommendationCloudSync.computeAccountScopeKey(deviceB)
        assertEquals("https://nas.example.com/navidrome|alice", keyA)
        assertEquals(keyA, keyB)
        assertFalse(keyA!!.contains("uuid-device"))
        assertNull(DailyRecommendationCloudSync.computeAccountScopeKey(local))
    }

    @Test
    fun `comment protocol formats and parses robustly with unknown fields and invalid inputs`() {
        val original = DailyRecommendationCloudComment(
            day = todayYyyyMmDd,
            tz = "Asia/Shanghai",
            alg = 2,
            ord = 1,
            gen = "dev-alpha",
            at = 1_733_550_000_000L,
        )
        val encoded = DailyRecommendationCloudSync.formatComment(original)
        assertTrue(encoded.startsWith(DailyRecommendationCloudSync.COMMENT_PREFIX))
        assertEquals(original, DailyRecommendationCloudSync.parseComment(encoded))

        val withUnknown = """weilox:reco:v1:{"day":20261207,"tz":"Asia/Shanghai","alg":2,"ord":0,"gen":"dev-1","at":1733550000000,"futureField":"ignored"}"""
        val parsed = DailyRecommendationCloudSync.parseComment(withUnknown)
        assertNotNull(parsed)
        assertEquals(20261207, parsed?.day)
        assertEquals("dev-1", parsed?.gen)

        assertNull(DailyRecommendationCloudSync.parseComment(null))
        assertNull(DailyRecommendationCloudSync.parseComment("plain user comment"))
        assertNull(DailyRecommendationCloudSync.parseComment("weilox:reco:v1:{broken-json"))
        assertNull(DailyRecommendationCloudSync.parseComment("""weilox:reco:v1:{"day":20261207,"tz":"","alg":2,"ord":0,"gen":"d","at":1}"""))
        assertNull(DailyRecommendationCloudSync.parseComment("""weilox:reco:v1:{"day":99,"tz":"UTC","alg":2,"ord":0,"gen":"d","at":1}"""))
    }

    @Test
    fun `tryAdoptRemoteDailySnapshot adopts valid remote snapshot for today owned by user`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-b")

        val otherUserPlaylist = Playlist(
            id = "pl-other",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "bob",
        )
        val ownPlaylist = Playlist(
            id = "pl-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
            comment = DailyRecommendationCloudSync.formatComment(
                DailyRecommendationCloudComment(
                    day = todayYyyyMmDd,
                    tz = "Asia/Shanghai",
                    alg = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
                    ord = 1,
                    gen = "dev-a",
                    at = 1_733_550_000_000L,
                ),
            ),
        )
        val remoteSongs = listOf(song("s1"), song("s2"))
        api.putPlaylist(otherUserPlaylist, listOf(song("wrong")))
        api.putPlaylist(ownPlaylist, remoteSongs)

        val outcome = sync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_010_000L,
        )

        assertNotNull(outcome.adoptedSnapshot)
        assertEquals("pl-reco", outcome.existingPlaylistId)
        assertEquals(1, store.adoptedCalls.size)
        assertEquals(listOf("s1", "s2"), store.adoptedCalls.single().songs.map(Song::id))
        assertEquals(todayYyyyMmDd, store.adoptedCalls.single().calendarDay)
        assertEquals(1, store.adoptedCalls.single().manualOrdinal)
    }

    @Test
    fun `tryAdoptRemoteDailySnapshot ignores stale day or lower ordinal`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-b")

        val yesterdayPlaylist = Playlist(
            id = "pl-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
            comment = DailyRecommendationCloudSync.formatComment(
                DailyRecommendationCloudComment(
                    day = 20261206,
                    tz = "Asia/Shanghai",
                    alg = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
                    ord = 0,
                    gen = "dev-a",
                    at = 1_733_450_000_000L,
                ),
            ),
        )
        api.putPlaylist(yesterdayPlaylist, listOf(song("old-1")))

        val staleOutcome = sync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_010_000L,
        )
        assertNull(staleOutcome.adoptedSnapshot)
        assertEquals("pl-reco", staleOutcome.existingPlaylistId)
        assertTrue(store.adoptedCalls.isEmpty())
    }

    @Test
    fun `publishAndVerifyDailySnapshot converges to earlier writer when peer wins on read-back`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-b")

        val existing = Playlist(
            id = "pl-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
        )
        api.putPlaylist(existing, listOf(song("old")))

        // Simulate concurrent writer (dev-a) with earlier timestamp winning on read-back.
        val peerSongs = listOf(song("peer-1"), song("peer-2"))
        val peerComment = DailyRecommendationCloudSync.formatComment(
            DailyRecommendationCloudComment(
                day = todayYyyyMmDd,
                tz = "Asia/Shanghai",
                alg = 2,
                ord = 0,
                gen = "dev-a",
                at = 1_733_550_000_000L,
            ),
        )
        api.readBackOverride = PlaylistWithSongs(
            playlist = existing.copy(comment = peerComment),
            songs = peerSongs.toImmutableList(),
        )

        val outcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("local-1")),
            nowMs = 1_733_550_005_000L,
            zoneId = zone,
            existingPlaylistId = "pl-reco",
        )

        assertTrue(outcome is PublishVerifyOutcome.AdoptedPeer)
        assertEquals(1, store.adoptedCalls.size)
        assertEquals(listOf("peer-1", "peer-2"), store.adoptedCalls.single().songs.map(Song::id))
    }

    @Test
    fun `concurrent convergence breaks timestamp ties by gen lexicographical order and prefers higher manual ord`() {
        val base = DailyRecommendationCloudComment(
            day = todayYyyyMmDd,
            tz = "Asia/Shanghai",
            alg = 2,
            ord = 0,
            gen = "dev-b",
            at = 1_733_550_000_000L,
        )
        // Same at, peer gen "dev-a" < local "dev-b" -> peer wins.
        assertTrue(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = base,
                remote = base.copy(gen = "dev-a"),
            ),
        )
        // Same at, peer gen "dev-c" > local "dev-b" -> local wins.
        assertFalse(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = base,
                remote = base.copy(gen = "dev-c"),
            ),
        )
        // Manual refresh ord+1 (local ord=1) beats older ord=0 even if peer had earlier timestamp.
        assertFalse(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = base.copy(ord = 1, at = 1_733_550_099_000L),
                remote = base.copy(gen = "dev-a", ord = 0, at = 1_733_550_000_000L),
            ),
        )
        // Peer manual refresh ord=2 beats local ord=1.
        assertTrue(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = base.copy(ord = 1),
                remote = base.copy(gen = "dev-c", ord = 2, at = 1_733_550_099_000L),
            ),
        )
    }

    @Test
    fun `manual refresh ord+1 overwrites remote playlist and falls back to updatePlaylist when createPlaylist replace fails`() = runTest {
        val api = FakeCloudApi().apply { failCreateWithPlaylistId = true }
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-a")

        val existing = Playlist(
            id = "pl-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
        )
        api.putPlaylist(existing, listOf(song("old-1"), song("old-2")))

        val outcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 1,
            algorithmVersion = 2,
            songs = listOf(song("fresh-1"), song("fresh-2")),
            nowMs = 1_733_550_050_000L,
            zoneId = zone,
            existingPlaylistId = "pl-reco",
        )

        assertTrue(outcome is PublishVerifyOutcome.Published)
        val updated = api.getPlaylist(serverId, "pl-reco")
        assertEquals(listOf("fresh-1", "fresh-2"), updated.songs.map(Song::id))
        val parsed = DailyRecommendationCloudSync.parseComment(updated.playlist.comment)
        assertEquals(1, parsed?.ord)
        assertEquals("dev-a", parsed?.gen)
    }

    @Test
    fun `bidirectional dislike sync merges remote dislikes and pushes local-only dislikes`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore(initialDislikes = mutableSetOf("local-bad", "shared-bad"))
        var signalRefreshCalls = 0
        val sync = DailyRecommendationCloudSync(
            api = api,
            syncStore = store,
            signalRefresher = RecommendationServerSignalRefresher { _, _ ->
                signalRefreshCalls++
                5
            },
            deviceTagProvider = { "dev-a" },
        )

        val dislikePlaylist = Playlist(
            id = "pl-dislike",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
            owner = "alice",
        )
        api.putPlaylist(dislikePlaylist, listOf(song("remote-bad"), song("shared-bad")))

        sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_000_000L)

        assertEquals(1, signalRefreshCalls)
        assertTrue("remote-bad" in store.dislikes)
        assertTrue("local-bad" in store.dislikes)
        val remoteIdsAfter = api.getPlaylist(serverId, "pl-dislike").songs.map(Song::id).toSet()
        assertEquals(setOf("remote-bad", "shared-bad", "local-bad"), remoteIdsAfter)
    }

    @Test
    fun `syncDislike removes song from daily reco playlist and appends to dislike playlist`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-a")

        api.putPlaylist(
            Playlist(
                id = "pl-reco",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                owner = "alice",
            ),
            listOf(song("keep-1"), song("hate-1"), song("keep-2")),
        )
        api.putPlaylist(
            Playlist(
                id = "pl-dislike",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                owner = "alice",
            ),
            listOf(song("earlier-bad")),
        )

        sync.syncDislike(server = server, songId = "hate-1")

        assertEquals(listOf("keep-1", "keep-2"), api.getPlaylist(serverId, "pl-reco").songs.map(Song::id))
        assertEquals(listOf("earlier-bad", "hate-1"), api.getPlaylist(serverId, "pl-dislike").songs.map(Song::id))
    }

    @Test
    fun `offline and network errors degrade gracefully without throwing`() = runTest {
        val failingApi = FakeCloudApi().apply { throwOnAllCalls = IOException("offline") }
        val store = FakeSyncStore(initialDislikes = mutableSetOf("local-bad"))
        val sync = DailyRecommendationCloudSync(
            api = failingApi,
            syncStore = store,
            signalRefresher = RecommendationServerSignalRefresher { _, _ -> throw IOException("offline") },
            deviceTagProvider = { "dev-a" },
        )

        sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_000_000L)
        val adopt = sync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_000_000L,
        )
        val publish = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("s1")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )
        sync.syncDislike(server = server, songId = "s1")

        assertNull(adopt.adoptedSnapshot)
        assertEquals(PublishVerifyOutcome.Skipped, publish)
    }

    @Test
    fun `library overview hides daily recommendation system playlists while preserving user playlists`() {
        val playlists = listOf(
            Playlist(id = "u1", serverId = serverId, name = "Late Night Jazz", owner = "alice"),
            Playlist(id = "sys1", serverId = serverId, name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME, owner = "alice"),
            Playlist(id = "u2", serverId = serverId, name = "Workout Mix", owner = "alice"),
            Playlist(id = "sys2", serverId = serverId, name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME, owner = "alice"),
        ).toImmutableList()

        val overview = buildLibraryOverviewState(
            artists = persistentListOf(),
            playlists = playlists,
            genres = persistentListOf(),
            starred = StarredItems(),
            musicFolders = persistentListOf(),
        )

        assertEquals(listOf("Late Night Jazz", "Workout Mix"), overview.playlists.map(Playlist::name))
    }

    @Test
    fun `privacy lock ignores public system playlists in listing and prefers owned private match`() = runTest {
        val publicReco = Playlist(
            id = "pl-public-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
            isPublic = true,
            comment = DailyRecommendationCloudSync.formatComment(
                DailyRecommendationCloudComment(
                    day = todayYyyyMmDd,
                    tz = "Asia/Shanghai",
                    alg = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
                    ord = 0,
                    gen = "dev-a",
                    at = 1_733_550_000_000L,
                ),
            ),
        )
        assertNull(
            DailyRecommendationCloudSync.findOwnedSystemPlaylist(
                playlists = listOf(publicReco),
                username = "alice",
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            ),
        )

        val apiOnlyPublic = FakeCloudApi()
        apiOnlyPublic.putPlaylist(publicReco, listOf(song("pub-1")))
        val storeOnlyPublic = FakeSyncStore()
        val syncOnlyPublic = createSync(apiOnlyPublic, storeOnlyPublic, deviceTag = "dev-b")
        val adoptPublicOnly = syncOnlyPublic.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_010_000L,
        )
        assertNull(adoptPublicOnly.adoptedSnapshot)
        assertNull(adoptPublicOnly.existingPlaylistId)
        assertTrue(storeOnlyPublic.adoptedCalls.isEmpty())

        val privateReco = publicReco.copy(id = "pl-private-reco", isPublic = false)
        assertEquals(
            "pl-private-reco",
            DailyRecommendationCloudSync.findOwnedSystemPlaylist(
                playlists = listOf(publicReco, privateReco),
                username = "alice",
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            )?.id,
        )
    }

    @Test
    fun `privacy lock refuses to adopt or update when getPlaylist detail is public`() = runTest {
        val recoListedPrivate = Playlist(
            id = "pl-reco",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
            isPublic = false,
            comment = DailyRecommendationCloudSync.formatComment(
                DailyRecommendationCloudComment(
                    day = todayYyyyMmDd,
                    tz = "Asia/Shanghai",
                    alg = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
                    ord = 0,
                    gen = "dev-a",
                    at = 1_733_550_000_000L,
                ),
            ),
        )
        val dislikeListedPrivate = Playlist(
            id = "pl-dislike",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
            owner = "alice",
            isPublic = false,
        )

        // 1. tryAdoptRemoteDailySnapshot refuses public detail even when list showed private.
        run {
            val api = FakeCloudApi()
            val store = FakeSyncStore()
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(recoListedPrivate, listOf(song("s1")))
            api.readBackOverride = PlaylistWithSongs(
                playlist = recoListedPrivate.copy(isPublic = true),
                songs = persistentListOf(song("s1")),
            )
            val outcome = sync.tryAdoptRemoteDailySnapshot(
                server = server,
                scope = scope,
                day = todayEpochDay,
                localOrdinal = 0,
                nowMs = 1_733_550_010_000L,
            )
            assertNull(outcome.adoptedSnapshot)
            assertNull(outcome.existingPlaylistId)
            assertTrue(store.adoptedCalls.isEmpty())
        }

        // 2. syncSignalsAndDislikes refuses to merge or write when dislike detail is public.
        run {
            val api = FakeCloudApi()
            val store = FakeSyncStore(initialDislikes = mutableSetOf("local-bad"))
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(dislikeListedPrivate, listOf(song("remote-bad")))
            api.readBackOverride = PlaylistWithSongs(
                playlist = dislikeListedPrivate.copy(isPublic = true),
                songs = persistentListOf(song("remote-bad")),
            )
            sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_010_000L)
            assertFalse("remote-bad" in store.dislikes)
            assertTrue(api.updateCalls.isEmpty())
        }

        // 3. syncDislike refuses to update either playlist if getPlaylist detail is public.
        run {
            val api = FakeCloudApi()
            val store = FakeSyncStore()
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(recoListedPrivate, listOf(song("hate-1")))
            api.putPlaylist(dislikeListedPrivate, listOf(song("earlier-bad")))
            api.getPlaylistOverrides["pl-reco"] = PlaylistWithSongs(
                playlist = recoListedPrivate.copy(isPublic = true),
                songs = persistentListOf(song("hate-1")),
            )
            api.getPlaylistOverrides["pl-dislike"] = PlaylistWithSongs(
                playlist = dislikeListedPrivate.copy(isPublic = true),
                songs = persistentListOf(song("earlier-bad")),
            )
            sync.syncDislike(server = server, songId = "hate-1")
            assertTrue(api.updateCalls.isEmpty())
        }

        // 4. publishAndVerifyDailySnapshot skips and does not fall back on PlaylistPrivacyException or public fallback detail.
        run {
            val api = FakeCloudApi().apply {
                throwPrivacyOnCreateWithPlaylistId = true
            }
            val store = FakeSyncStore()
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(recoListedPrivate, listOf(song("old")))
            val outcome = sync.publishAndVerifyDailySnapshot(
                server = server,
                scope = scope,
                day = todayEpochDay,
                manualOrdinal = 1,
                algorithmVersion = 2,
                songs = listOf(song("fresh-1")),
                nowMs = 1_733_550_020_000L,
                zoneId = zone,
                existingPlaylistId = "pl-reco",
            )
            assertEquals(PublishVerifyOutcome.Skipped, outcome)
            assertTrue(api.updateCalls.isEmpty())
        }

        run {
            val api = FakeCloudApi().apply { failCreateWithPlaylistId = true }
            val store = FakeSyncStore()
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(recoListedPrivate.copy(isPublic = true), listOf(song("old")))
            val outcome = sync.publishAndVerifyDailySnapshot(
                server = server,
                scope = scope,
                day = todayEpochDay,
                manualOrdinal = 1,
                algorithmVersion = 2,
                songs = listOf(song("fresh-1")),
                nowMs = 1_733_550_020_000L,
                zoneId = zone,
                existingPlaylistId = "pl-reco",
            )
            assertEquals(PublishVerifyOutcome.Skipped, outcome)
            assertTrue(api.updateCalls.isEmpty())
        }

        // 5. publishAndVerifyDailySnapshot refuses to adopt peer when readBack detail is public.
        run {
            val api = FakeCloudApi()
            val store = FakeSyncStore()
            val sync = createSync(api, store, deviceTag = "dev-b")
            api.putPlaylist(recoListedPrivate, listOf(song("old")))
            api.readBackOverride = PlaylistWithSongs(
                playlist = recoListedPrivate.copy(isPublic = true),
                songs = persistentListOf(song("peer-1")),
            )
            val outcome = sync.publishAndVerifyDailySnapshot(
                server = server,
                scope = scope,
                day = todayEpochDay,
                manualOrdinal = 0,
                algorithmVersion = 2,
                songs = listOf(song("local-1")),
                nowMs = 1_733_550_020_000L,
                zoneId = zone,
                existingPlaylistId = "pl-reco",
            )
            assertEquals(PublishVerifyOutcome.Skipped, outcome)
            assertTrue(store.adoptedCalls.isEmpty())
        }
    }

    @Test
    fun `all updatePlaylist calls across daily recommendation sync explicitly pass isPublic false`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore(initialDislikes = mutableSetOf("local-bad"))
        val sync = createSync(api, store, deviceTag = "dev-a")

        // 1. publishAndVerifyDailySnapshot creating a new playlist -> updatePlaylist(comment, isPublic = false)
        val createdOutcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("s1"), song("hate-1")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )
        assertTrue(createdOutcome is PublishVerifyOutcome.Published)
        val recoId = (createdOutcome as PublishVerifyOutcome.Published).playlistId

        // 2. publishAndVerifyDailySnapshot overwriting existing via createPlaylist(playlistId) -> updatePlaylist(comment, isPublic = false)
        val replacedOutcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 1,
            algorithmVersion = 2,
            songs = listOf(song("s2"), song("hate-1")),
            nowMs = 1_733_550_010_000L,
            zoneId = zone,
            existingPlaylistId = recoId,
        )
        assertTrue(replacedOutcome is PublishVerifyOutcome.Published)

        // 3. publishAndVerifyDailySnapshot fallback overwrite -> updatePlaylist(comment, isPublic = false, add/remove)
        api.failCreateWithPlaylistId = true
        val fallbackOutcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 2,
            algorithmVersion = 2,
            songs = listOf(song("s3"), song("hate-1")),
            nowMs = 1_733_550_020_000L,
            zoneId = zone,
            existingPlaylistId = recoId,
        )
        assertTrue(fallbackOutcome is PublishVerifyOutcome.Published)
        api.failCreateWithPlaylistId = false

        // 4. syncSignalsAndDislikes adding missing local dislikes -> updatePlaylist(isPublic = false, songIdsToAdd)
        api.putPlaylist(
            Playlist(
                id = "pl-dislike",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
            ),
            listOf(song("remote-bad")),
        )
        sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_030_000L)

        // 5 & 6. syncDislike removing from reco + appending to dislike -> two updatePlaylist(isPublic = false) calls
        sync.syncDislike(server = server, songId = "hate-1")

        assertEquals(6, api.updateCalls.size)
        assertTrue(
            "Expected every updatePlaylist call to pass isPublic = false, got: ${api.updateCalls}",
            api.updateCalls.all { it.isPublic == false },
        )
    }

    @Test
    fun `failed offline dislike is persisted and replayed on next online sync with privacy locks`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-offline", pendingStore = pendingStore)

        api.putPlaylist(
            Playlist(
                id = "pl-reco",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
                comment = DailyRecommendationCloudSync.formatComment(
                    DailyRecommendationCloudComment(
                        day = todayYyyyMmDd,
                        tz = zone.id,
                        alg = 2,
                        ord = 0,
                        gen = "dev-peer",
                        at = 1_733_550_000_000L,
                    ),
                ),
            ),
            listOf(song("keep-1"), song("hate-offline")),
        )
        api.putPlaylist(
            Playlist(
                id = "pl-dislike",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
            ),
            listOf(song("existing-bad")),
        )

        // Simulate offline failure during syncDislike.
        api.throwOnAllCalls = IOException("offline")
        sync.syncDislike(server = server, songId = "hate-offline")
        assertEquals(setOf("hate-offline"), pendingStore.getPendingDislikes(serverId))

        // Recover connectivity: next syncSignalsAndDislikes replays removal from reco + append to dislike.
        api.throwOnAllCalls = null
        sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_010_000L)

        assertTrue(pendingStore.getPendingDislikes(serverId).isEmpty())
        assertEquals(listOf("keep-1"), api.getPlaylist(serverId, "pl-reco").songs.map(Song::id))
        assertEquals(
            setOf("existing-bad", "hate-offline"),
            api.getPlaylist(serverId, "pl-dislike").songs.map(Song::id).toSet(),
        )
        assertTrue(api.updateCalls.all { it.isPublic == false })
    }

    @Test
    fun `offline daily publish keeps only the latest refresh per serverId and day and replays on reconnect`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-offline", pendingStore = pendingStore)

        // First publish fails offline (ord = 0), then a manual refresh happens offline (ord = 1).
        api.throwOnAllCalls = IOException("offline")
        val failedOutcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("old-1"), song("old-2")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )
        assertEquals(PublishVerifyOutcome.Skipped, failedOutcome)

        sync.enqueueOfflinePublish(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 1,
            algorithmVersion = 2,
            songs = listOf(song("new-1"), song("new-2")),
            nowMs = 1_733_550_050_000L,
            zoneId = zone,
        )
        // Only the last refresh for (serverId, day) is retained.
        val queued = pendingStore.getPendingPublish(serverId, todayEpochDay)
        assertNotNull(queued)
        assertEquals(1, queued!!.manualOrdinal)
        assertEquals(listOf("new-1", "new-2"), queued.songIds)

        // Reconnect: remote has no snapshot for today -> pending publish replays to remote and clears queue.
        api.throwOnAllCalls = null
        val flushed = sync.flushPendingOfflineSync(
            server = server,
            scope = scope,
            day = todayEpochDay,
            nowMs = 1_733_550_090_000L,
        )
        assertTrue(flushed)
        assertNull(pendingStore.getPendingPublish(serverId, todayEpochDay))
        val remoteReco = api.getPlaylists(serverId, "alice")
            .first { it.name == DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME }
        val remoteDetail = api.getPlaylist(serverId, remoteReco.id)
        assertFalse(remoteDetail.playlist.isPublic)
        assertEquals(listOf("new-1", "new-2"), remoteDetail.songs.map(Song::id))
        assertEquals(1, DailyRecommendationCloudSync.parseComment(remoteDetail.playlist.comment)?.ord)
        assertTrue(api.updateCalls.all { it.isPublic == false })

        // Subsequent flush with empty queue makes zero extra calls.
        val callsBefore = api.updateCalls.size
        assertFalse(
            sync.flushPendingOfflineSync(
                server = server,
                scope = scope,
                day = todayEpochDay,
                nowMs = 1_733_550_100_000L,
            ),
        )
        assertEquals(callsBefore, api.updateCalls.size)
    }

    @Test
    fun `pending offline publish yields and merges with newer remote today snapshot on reconnect`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore(initialDislikes = linkedSetOf("remote-hate"))
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-offline", pendingStore = pendingStore)

        // Device A generated ord = 0 offline.
        sync.enqueueOfflinePublish(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("offline-1"), song("offline-2")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )

        // Meanwhile Device B already published ord = 1 for today on the server.
        api.putPlaylist(
            Playlist(
                id = "pl-reco",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
                comment = DailyRecommendationCloudSync.formatComment(
                    DailyRecommendationCloudComment(
                        day = todayYyyyMmDd,
                        tz = zone.id,
                        alg = 2,
                        ord = 1,
                        gen = "dev-peer",
                        at = 1_733_550_020_000L,
                    ),
                ),
            ),
            listOf(song("remote-1"), song("remote-hate"), song("remote-2")),
        )

        val outcome = sync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_060_000L,
        )

        assertNotNull(outcome.adoptedSnapshot)
        // Remote snapshot won and merged cleanly by excluding locally disliked song.
        assertEquals(listOf("remote-1", "remote-2"), store.adoptedCalls.single().songs.map(Song::id))
        assertEquals(1, store.adoptedCalls.single().manualOrdinal)
        // Remote playlist was NOT overwritten by stale offline publish.
        assertTrue(api.updateCalls.isEmpty())
        assertNull(pendingStore.getPendingPublish(serverId, todayEpochDay))
    }

    @Test
    fun `privacy lock refuses offline replay against public playlists and does not enqueue privacy failures`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-a", pendingStore = pendingStore)

        api.putPlaylist(
            Playlist(
                id = "pl-reco-priv",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
            ),
            listOf(song("s1")),
        )
        // Server rejects createPlaylist overwrite with PlaylistPrivacyException -> must NOT queue retry.
        api.throwPrivacyOnCreateWithPlaylistId = true
        val outcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = 2,
            songs = listOf(song("s1")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
            existingPlaylistId = "pl-reco-priv",
        )
        assertEquals(PublishVerifyOutcome.Skipped, outcome)
        assertNull(pendingStore.getPendingPublish(serverId, todayEpochDay))

        // If a pending dislike exists while remote dislike playlist turned public, replay refuses to write.
        pendingStore.addPendingDislike(serverId, "hate-1")
        api.putPlaylist(
            Playlist(
                id = "pl-dislike-flip",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
            ),
            emptyList(),
        )
        api.getPlaylistOverrides["pl-dislike-flip"] = PlaylistWithSongs(
            playlist = Playlist(
                id = "pl-dislike-flip",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_DISLIKE_PLAYLIST_NAME,
                owner = "alice",
                isPublic = true,
            ),
            songs = persistentListOf(),
        )
        sync.syncSignalsAndDislikes(server = server, nowMs = 1_733_550_030_000L)
        assertTrue(api.updateCalls.isEmpty())
    }

    @Test
    fun `flushPendingOfflineSync pushes pending v3 snapshot over remote v2 without downgrading`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-v3", pendingStore = pendingStore)

        // Remote cloud playlist still holds today's older alg=2 snapshot (ord=0).
        api.putPlaylist(
            Playlist(
                id = "pl-reco-v2",
                serverId = serverId,
                name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
                owner = "alice",
                isPublic = false,
                comment = DailyRecommendationCloudSync.formatComment(
                    DailyRecommendationCloudComment(
                        day = todayYyyyMmDd,
                        tz = zone.id,
                        alg = 2,
                        ord = 0,
                        gen = "dev-old",
                        at = 1_733_550_000_000L,
                    ),
                ),
            ),
            listOf(song("old-v2-1"), song("old-v2-2")),
        )

        // Local device has a pending alg=3 snapshot (ord=0).
        sync.enqueueOfflinePublish(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
            songs = listOf(song("new-v3-1"), song("new-v3-2")),
            nowMs = 1_733_550_050_000L,
            zoneId = zone,
        )

        val flushed = sync.flushPendingOfflineSync(
            server = server,
            scope = scope,
            day = todayEpochDay,
            nowMs = 1_733_550_090_000L,
        )

        assertTrue(flushed)
        // Must NOT adopt the older v2 snapshot into Room.
        assertTrue(store.adoptedCalls.isEmpty())
        // Pending queue is cleared after successfully pushing v3 to cloud.
        assertNull(pendingStore.getPendingPublish(serverId, todayEpochDay))
        val updated = api.getPlaylist(serverId, "pl-reco-v2")
        assertEquals(listOf("new-v3-1", "new-v3-2"), updated.songs.map(Song::id))
        val parsed = DailyRecommendationCloudSync.parseComment(updated.playlist.comment)
        assertEquals(DAILY_RECOMMENDATIONS_ALGORITHM_VERSION, parsed?.alg)
        assertEquals(0, parsed?.ord)
        assertEquals("dev-v3", parsed?.gen)
    }

    @Test
    fun `tryAdoptRemoteDailySnapshot without pending ignores older algorithm version while preserving playlistId`() = runTest {
        val api = FakeCloudApi()
        val store = FakeSyncStore()
        val sync = createSync(api = api, store = store, deviceTag = "dev-v3")

        val olderAlgPlaylist = Playlist(
            id = "pl-reco-old-alg",
            serverId = serverId,
            name = DailyRecommendationStore.DAILY_RECO_PLAYLIST_NAME,
            owner = "alice",
            isPublic = false,
            comment = DailyRecommendationCloudSync.formatComment(
                DailyRecommendationCloudComment(
                    day = todayYyyyMmDd,
                    tz = zone.id,
                    alg = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION - 1,
                    ord = 2,
                    gen = "dev-v2",
                    at = 1_733_550_000_000L,
                ),
            ),
        )
        api.putPlaylist(olderAlgPlaylist, listOf(song("old-1"), song("old-2")))

        val outcome = sync.tryAdoptRemoteDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_010_000L,
        )

        assertNull(outcome.adoptedSnapshot)
        assertEquals("pl-reco-old-alg", outcome.existingPlaylistId)
        assertEquals(DAILY_RECOMMENDATIONS_ALGORITHM_VERSION - 1, outcome.remoteComment?.alg)
        assertTrue(store.adoptedCalls.isEmpty())
    }

    @Test
    fun `shouldAdoptPeerAfterWrite prioritizes algorithm version and never downgrades alg 3 to alg 2`() {
        val localV3 = DailyRecommendationCloudComment(
            day = todayYyyyMmDd,
            tz = zone.id,
            alg = 3,
            ord = 0,
            gen = "dev-b",
            at = 1_733_550_050_000L,
        )
        // Lower-alg peer never wins, even with earlier timestamp and higher manual ordinal.
        assertFalse(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = localV3,
                remote = localV3.copy(alg = 2, ord = 2, gen = "dev-a", at = 1_733_550_000_000L),
            ),
        )
        // Higher-alg peer wins, even with later timestamp and lower manual ordinal.
        assertTrue(
            DailyRecommendationCloudSync.shouldAdoptPeerAfterWrite(
                local = localV3.copy(ord = 2, at = 1_733_550_000_000L),
                remote = localV3.copy(alg = 4, ord = 0, gen = "dev-z", at = 1_733_550_099_000L),
            ),
        )
    }

    private fun createSync(
        api: SubsonicApiClient,
        store: DailyRecommendationSyncStore,
        deviceTag: String,
        pendingStore: DailyRecommendationPendingSyncStore = InMemoryDailyRecommendationPendingSyncStore(),
    ): DailyRecommendationCloudSync = DailyRecommendationCloudSync(
        api = api,
        syncStore = store,
        signalRefresher = RecommendationServerSignalRefresher { _, _ -> 0 },
        deviceTagProvider = { deviceTag },
        pendingStore = pendingStore,
    )

    private fun song(id: String): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist $id",
    )

    private data class AdoptedCall(
        val calendarDay: Int,
        val manualOrdinal: Int,
        val algorithmVersion: Int,
        val songs: List<Song>,
    )

    private class FakeSyncStore(
        initialDislikes: MutableSet<String> = LinkedHashSet(),
    ) : DailyRecommendationSyncStore {
        val dislikes: MutableSet<String> = initialDislikes
        val adoptedCalls = mutableListOf<AdoptedCall>()

        override suspend fun adoptRemoteSnapshot(
            serverId: ServerId,
            folderKey: String,
            calendarDay: Int,
            manualOrdinal: Int,
            algorithmVersion: Int,
            songs: List<Song>,
            nowMs: Long,
        ): RecommendationSnapshot {
            adoptedCalls += AdoptedCall(calendarDay, manualOrdinal, algorithmVersion, songs)
            return RecommendationSnapshot(
                serverId = serverId,
                folderKey = folderKey,
                day = LocalDate.of(calendarDay / 10_000, (calendarDay / 100) % 100, calendarDay % 100).toEpochDay(),
                revision = 1L,
                generatedAtMs = nowMs,
                manualOrdinal = manualOrdinal,
                provisional = false,
                songs = songs,
                algorithmVersion = algorithmVersion,
            )
        }

        override suspend fun mergeRemoteDislikes(
            serverId: ServerId,
            songIds: Collection<String>,
            nowMs: Long,
        ): Int {
            var added = 0
            songIds.forEach { if (dislikes.add(it)) added++ }
            return added
        }

        override suspend fun listDislikedSongIds(serverId: ServerId): Set<String> = dislikes.toSet()
    }

    private data class UpdateCall(
        val playlistId: String,
        val name: String?,
        val comment: String?,
        val isPublic: Boolean?,
        val songIdsToAdd: List<String>,
        val songIndexesToRemove: List<Int>,
    )

    private class FakeCloudApi : SubsonicApiClient {
        private val playlists = LinkedHashMap<String, Playlist>()
        private val playlistSongs = LinkedHashMap<String, MutableList<Song>>()
        private var nextId = 1
        val updateCalls = mutableListOf<UpdateCall>()
        val getPlaylistOverrides = LinkedHashMap<String, PlaylistWithSongs>()
        var failCreateWithPlaylistId = false
        var throwPrivacyOnCreateWithPlaylistId = false
        var readBackOverride: PlaylistWithSongs? = null
        var throwOnAllCalls: Exception? = null

        fun putPlaylist(playlist: Playlist, songs: List<Song>) {
            playlists[playlist.id] = playlist
            playlistSongs[playlist.id] = songs.toMutableList()
        }

        private fun checkFailure() {
            throwOnAllCalls?.let { throw it }
        }

        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> {
            checkFailure()
            return playlists.values.toImmutableList()
        }

        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs {
            checkFailure()
            getPlaylistOverrides[playlistId]?.let { return it }
            readBackOverride?.let { override ->
                if (override.playlist.id == playlistId) return override
            }
            val pl = checkNotNull(playlists[playlistId]) { "Missing playlist $playlistId" }
            val tracks = playlistSongs[playlistId].orEmpty()
            return PlaylistWithSongs(pl.copy(songCount = tracks.size), tracks.toImmutableList())
        }

        override suspend fun createPlaylist(
            serverId: ServerId,
            name: String,
            songIds: List<String>,
            playlistId: String?,
        ): PlaylistWithSongs {
            checkFailure()
            if (playlistId != null && throwPrivacyOnCreateWithPlaylistId) {
                throw PlaylistPrivacyException(playlistId, "Refusing to overwrite a public playlist.")
            }
            if (playlistId != null && failCreateWithPlaylistId) {
                throw UnsupportedOperationException("createPlaylist replace unsupported")
            }
            val id = playlistId ?: "pl-created-${nextId++}"
            val existing = playlists[id]
            val pl = existing?.copy(name = name, songCount = songIds.size) ?: Playlist(
                id = id,
                serverId = serverId,
                name = name,
                owner = "alice",
                songCount = songIds.size,
            )
            val tracks = songIds.map { Song(id = it, serverId = serverId, title = "Track $it", displayArtist = "Artist") }
            putPlaylist(pl, tracks)
            return PlaylistWithSongs(pl, tracks.toImmutableList())
        }

        override suspend fun updatePlaylist(
            serverId: ServerId,
            playlistId: String,
            name: String?,
            comment: String?,
            isPublic: Boolean?,
            songIdsToAdd: List<String>,
            songIndexesToRemove: List<Int>,
        ) {
            checkFailure()
            updateCalls += UpdateCall(
                playlistId = playlistId,
                name = name,
                comment = comment,
                isPublic = isPublic,
                songIdsToAdd = songIdsToAdd,
                songIndexesToRemove = songIndexesToRemove,
            )
            val pl = checkNotNull(playlists[playlistId]) { "Missing playlist $playlistId" }
            val tracks = playlistSongs.getOrPut(playlistId) { mutableListOf() }
            if (songIndexesToRemove.isNotEmpty()) {
                songIndexesToRemove.sortedDescending().forEach { idx ->
                    if (idx in tracks.indices) tracks.removeAt(idx)
                }
            }
            if (songIdsToAdd.isNotEmpty()) {
                songIdsToAdd.forEach { id ->
                    tracks += Song(id = id, serverId = serverId, title = "Track $id", displayArtist = "Artist")
                }
            }
            playlists[playlistId] = pl.copy(
                name = name ?: pl.name,
                comment = comment ?: pl.comment,
                isPublic = isPublic ?: pl.isPublic,
                songCount = tracks.size,
            )
        }

        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ): OpenSubsonicCapabilities = OpenSubsonicCapabilities()

        override suspend fun ping(server: ServerConfig, secret: String): PingResult = PingResult(isOpenSubsonic = true)
        override suspend fun ping(serverId: ServerId): PingResult = PingResult(isOpenSubsonic = true)
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = throw UnsupportedOperationException()
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = throw UnsupportedOperationException()
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = IndexesResult()
        override suspend fun search3(
            serverId: ServerId,
            query: String,
            artistCount: Int,
            artistOffset: Int,
            albumCount: Int,
            albumOffset: Int,
            songCount: Int,
            songOffset: Int,
            musicFolderId: String?,
        ): SearchResults = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }
}
