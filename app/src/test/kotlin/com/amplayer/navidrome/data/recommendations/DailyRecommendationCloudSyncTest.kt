package com.amplayer.navidrome.data.recommendations

import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.buildLibraryOverviewState
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
            sourceRegistry = api,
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
            sourceRegistry = failingApi,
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

    @Test
    fun `privacy lock-back re-locks playlist inside NonCancellable when server flips created or replaced playlist public`() = runTest {
        val api = FakeCloudApi().apply { flipPublicOnCreate = true }
        val store = FakeSyncStore()
        val pendingStore = InMemoryDailyRecommendationPendingSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-lock", pendingStore = pendingStore)

        val outcome = sync.publishAndVerifyDailySnapshot(
            server = server,
            scope = scope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
            songs = listOf(song("s1")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )

        assertEquals(PublishVerifyOutcome.Skipped, outcome)
        assertNull(pendingStore.getPendingPublish(serverId, todayEpochDay))
        assertTrue(
            "Expected privacy lock-back call with isPublic=false",
            api.updateCalls.any { it.isPublic == false },
        )
        val created = api.getPlaylists(serverId).single()
        assertFalse("Created playlist must be locked back to private", created.isPublic)
    }

    @Test
    fun `cloud sync skips gracefully with zero calls for local folders or sources lacking playlist write capabilities`() = runTest {
        val localServer = ServerConfig(
            id = ServerId("local:music"),
            name = "Local",
            primaryUrl = "content://local",
            username = "local",
            kind = ServerKind.LOCAL_FOLDER,
        )
        val ordinaryPluginId = ServerId("plugin:ordinary.stream")
        val ordinaryPluginServer = ServerConfig(
            id = ordinaryPluginId,
            name = "Ordinary Plugin",
            primaryUrl = "plugin://ordinary.stream",
            username = "alice",
            kind = ServerKind.PLUGIN,
        )
        val noReplaceApi = FakeCloudApi(
            serverId = ordinaryPluginId,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserPlaylists = true,
                supportsPlaylistCreate = true,
                supportsPlaylistEditTracks = true,
                supportsPlaylistMetadataUpdate = true,
                supportsPlaylistTrackReplacement = false,
            ),
        )
        val store = FakeSyncStore()
        val sync = createSync(noReplaceApi, store, deviceTag = "dev-skip")

        assertFalse(sync.canSync(localServer))
        assertFalse(sync.canSync(ordinaryPluginServer))
        assertNull(sync.fetchAccountPlaylists(localServer))
        assertNull(sync.fetchAccountPlaylists(ordinaryPluginServer))

        sync.syncSignalsAndDislikes(ordinaryPluginServer, nowMs = 1_733_550_000_000L)
        val adopt = sync.tryAdoptRemoteDailySnapshot(
            server = ordinaryPluginServer,
            scope = DailyScope.from(ordinaryPluginServer),
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_000_000L,
        )
        val publish = sync.publishAndVerifyDailySnapshot(
            server = ordinaryPluginServer,
            scope = DailyScope.from(ordinaryPluginServer),
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
            songs = listOf(Song(id = "p1", serverId = ordinaryPluginId, title = "P1", displayArtist = "A")),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )
        sync.syncDislike(ordinaryPluginServer, songId = "p1")

        assertNull(adopt.adoptedSnapshot)
        assertEquals(PublishVerifyOutcome.Skipped, publish)
        assertEquals(0, noReplaceApi.totalCalls)
    }

    @Test
    fun `plugin source supports cloud recommendation publish and adopt even when ServerConfig username is blank`() = runTest {
        val pluginServerId = ServerId("plugin:weilox.navidrome@home")
        val pluginServer = ServerConfig(
            id = pluginServerId,
            name = "Navidrome Plugin",
            primaryUrl = "https://music.example.com",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        val pluginScope = DailyScope.from(pluginServer)
        val api = FakeCloudApi(serverId = pluginServerId)
        val store = FakeSyncStore()
        val sync = createSync(api, store, deviceTag = "dev-plugin")

        assertTrue(sync.canSync(pluginServer))
        val track = Song(id = "ps-1", serverId = pluginServerId, title = "Plugin Song", displayArtist = "Artist")
        val published = sync.publishAndVerifyDailySnapshot(
            server = pluginServer,
            scope = pluginScope,
            day = todayEpochDay,
            manualOrdinal = 0,
            algorithmVersion = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
            songs = listOf(track),
            nowMs = 1_733_550_000_000L,
            zoneId = zone,
        )
        assertTrue(published is PublishVerifyOutcome.Published)
        val playlistId = (published as PublishVerifyOutcome.Published).playlistId
        assertFalse(api.getPlaylist(pluginServerId, playlistId).playlist.isPublic)

        val peerSync = createSync(api, FakeSyncStore(), deviceTag = "dev-plugin-peer")
        val adopted = peerSync.tryAdoptRemoteDailySnapshot(
            server = pluginServer,
            scope = pluginScope,
            day = todayEpochDay,
            localOrdinal = 0,
            nowMs = 1_733_550_050_000L,
        )
        assertNotNull(adopted.adoptedSnapshot)
        assertEquals(playlistId, adopted.existingPlaylistId)
        assertEquals(listOf("ps-1"), adopted.adoptedSnapshot?.songs?.map(Song::id))
    }

    private fun createSync(
        api: SourceRegistry,
        store: DailyRecommendationSyncStore,
        deviceTag: String,
        pendingStore: DailyRecommendationPendingSyncStore = InMemoryDailyRecommendationPendingSyncStore(),
    ): DailyRecommendationCloudSync = DailyRecommendationCloudSync(
        sourceRegistry = api,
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

    private class FakeCloudApi(
        private val serverId: ServerId = ServerId("srv-device-a"),
        private val capabilities: SourceCapabilities = CLOUD_RECO_CAPABILITIES,
    ) : SourceRegistry {
        private val playlists = LinkedHashMap<String, Playlist>()
        private val playlistSongs = LinkedHashMap<String, MutableList<Song>>()
        private var nextId = 1
        val updateCalls = mutableListOf<UpdateCall>()
        val getPlaylistOverrides = LinkedHashMap<String, PlaylistWithSongs>()
        var failCreateWithPlaylistId = false
        var throwPrivacyOnCreateWithPlaylistId = false
        var flipPublicOnCreate = false
        var readBackOverride: PlaylistWithSongs? = null
        var throwOnAllCalls: Exception? = null
        var totalCalls: Int = 0
            private set

        fun putPlaylist(playlist: Playlist, songs: List<Song>) {
            playlists[playlist.id] = playlist
            playlistSongs[playlist.id] = songs.toMutableList()
        }

        private fun checkFailure() {
            totalCalls++
            throwOnAllCalls?.let { throw it }
        }

        fun getPlaylists(serverId: ServerId, username: String? = null): ImmutableList<Playlist> =
            playlists.values.toImmutableList()

        fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs {
            val pl = checkNotNull(playlists[playlistId]) { "Missing playlist $playlistId" }
            val tracks = playlistSongs[playlistId].orEmpty()
            return PlaylistWithSongs(pl.copy(songCount = tracks.size), tracks.toImmutableList())
        }

        private val musicSource = object : MusicSource {
            override val serverId: ServerId = this@FakeCloudApi.serverId
            override val displayName: String = "Fake Cloud Source"
            override val capabilities: SourceCapabilities = this@FakeCloudApi.capabilities

            override suspend fun resolveStream(
                song: Song,
                qualityTier: AudioQualityTier,
                forceRefresh: Boolean,
            ): ResolvedStreamMedia? = null

            override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> = runCatching {
                checkFailure()
                PluginUserPlaylistsPage(created = playlists.values.toImmutableList(), isEnd = true)
            }

            override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> = runCatching {
                checkFailure()
                val detail = getPlaylistOverrides[playlist.id]
                    ?: readBackOverride?.takeIf { it.playlist.id == playlist.id }
                    ?: getPlaylist(serverId, playlist.id)
                PluginPlaylistDetail(
                    playlist = detail.playlist,
                    page = PluginCatalogPage(items = detail.songs, isEnd = true),
                )
            }

            override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> = runCatching {
                checkFailure()
                val id = "pl-created-${nextId++}"
                val pl = Playlist(
                    id = id,
                    serverId = serverId,
                    name = request.title,
                    owner = "alice",
                    isPublic = if (flipPublicOnCreate) true else !request.isPrivate,
                    songCount = request.initialSongs.size,
                )
                val tracks = request.initialSongs.map {
                    Song(id = it.id, serverId = serverId, title = "Track ${it.id}", displayArtist = "Artist")
                }
                putPlaylist(pl, tracks)
                pl
            }

            override suspend fun replacePlaylistTracks(
                playlist: Playlist,
                songs: List<Song>,
                request: PluginPlaylistReplaceRequest,
            ): Result<PlaylistWithSongs> = runCatching {
                checkFailure()
                if (throwPrivacyOnCreateWithPlaylistId) {
                    throw PlaylistPrivacyException(playlist.id, "Refusing to overwrite a public playlist.")
                }
                if (failCreateWithPlaylistId) {
                    throw UnsupportedOperationException("replacePlaylistTracks unsupported")
                }
                val existing = playlists[playlist.id]
                val isPublic = request.isPrivate?.let { !it } ?: existing?.isPublic ?: false
                val pl = existing?.copy(
                    name = request.name ?: existing.name,
                    songCount = songs.size,
                    isPublic = isPublic,
                ) ?: Playlist(
                    id = playlist.id,
                    serverId = serverId,
                    name = request.name ?: playlist.name,
                    owner = "alice",
                    isPublic = isPublic,
                    songCount = songs.size,
                )
                val tracks = songs.map {
                    Song(id = it.id, serverId = serverId, title = "Track ${it.id}", displayArtist = "Artist")
                }
                putPlaylist(pl, tracks)
                PlaylistWithSongs(pl, tracks.toImmutableList())
            }

            override suspend fun updatePlaylistMetadata(
                playlist: Playlist,
                patch: PluginPlaylistMetadataPatch,
            ): Result<Playlist> = runCatching {
                checkFailure()
                val isPublic = patch.isPrivate?.let { !it }
                updateCalls += UpdateCall(
                    playlistId = playlist.id,
                    name = patch.title,
                    comment = patch.description,
                    isPublic = isPublic,
                    songIdsToAdd = emptyList(),
                    songIndexesToRemove = emptyList(),
                )
                val current = checkNotNull(playlists[playlist.id]) { "Missing playlist ${playlist.id}" }
                val updated = current.copy(
                    name = patch.title ?: current.name,
                    comment = patch.description ?: current.comment,
                    isPublic = isPublic ?: current.isPublic,
                )
                playlists[playlist.id] = updated
                updated
            }

            override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> = runCatching {
                checkFailure()
                val tracks = playlistSongs.getOrPut(playlist.id) { mutableListOf() }
                songs.forEach { song ->
                    tracks += Song(id = song.id, serverId = serverId, title = "Track ${song.id}", displayArtist = "Artist")
                }
                playlists[playlist.id]?.let { playlists[playlist.id] = it.copy(songCount = tracks.size) }
            }

            override suspend fun removeSongsFromPlaylist(
                playlist: Playlist,
                songs: List<Song>,
                songIndexes: List<Int>,
            ): Result<Unit> = runCatching {
                checkFailure()
                val tracks = playlistSongs.getOrPut(playlist.id) { mutableListOf() }
                songIndexes.sortedDescending().forEach { idx ->
                    if (idx in tracks.indices) tracks.removeAt(idx)
                }
                playlists[playlist.id]?.let { playlists[playlist.id] = it.copy(songCount = tracks.size) }
            }
        }

        private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf(musicSource))
        override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

        override fun getSource(serverId: ServerId): MusicSource? =
            musicSource.takeIf { it.serverId == serverId }

        override fun capabilitiesFor(serverId: ServerId): SourceCapabilities? =
            getSource(serverId)?.capabilities ?: super.capabilitiesFor(serverId)

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private companion object {
        val CLOUD_RECO_CAPABILITIES: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsFullCatalogSync = true,
            supportsUserPlaylists = true,
            supportsPlaylistCreate = true,
            supportsPlaylistEditTracks = true,
            supportsPlaylistMetadataUpdate = true,
            supportsPlaylistTrackReplacement = true,
        )
    }
}
