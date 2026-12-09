package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.DailyRecommendationRollover
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.recommendations.DAILY_RECOMMENDATIONS_ALGORITHM_VERSION
import com.amplayer.navidrome.data.recommendations.DailyBuild
import com.amplayer.navidrome.data.recommendations.DailyBuildKind
import com.amplayer.navidrome.data.recommendations.DailyClock
import com.amplayer.navidrome.data.recommendations.DailyRecommendationsData
import com.amplayer.navidrome.data.recommendations.DailyScope
import com.amplayer.navidrome.data.recommendations.DailySnapshot
import com.amplayer.navidrome.data.recommendations.DailySourceTransitions
import java.time.Instant
import java.time.ZoneId
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DailyRecommendationsViewModelTest {
    @Test fun `warm switch only exposes the target and rejects old callbacks`() = runTest {
        val h = harness()
        val oldA = h.vm.state.value
        assertEquals(listOf("A-track"), oldA.songs.map(Song::title))
        h.session.prepareSwitch(B.id)
        assertEquals(B.id, h.vm.state.value.serverId)
        assertTrue(h.vm.state.value.songs.isEmpty())
        assertFalse(h.vm.canActOn(oldA, oldA.songs.first()))
        h.servers.active.value = B
        runCurrent()
        assertEquals(listOf("B-track"), h.vm.state.value.songs.map(Song::title))

        h.session.prepareSwitch(A.id)
        assertEquals(listOf("A-track"), h.vm.state.value.songs.map(Song::title))
        assertFalse(h.vm.canActOn(oldA, oldA.songs.first()))
        h.servers.active.value = A
        runCurrent()
        assertEquals(A.id, h.vm.state.value.songs.single().serverId)
        assertFalse(h.vm.canActOn(oldA, oldA.songs.first()))
        h.session.prepareSwitch(LOCAL.id)
        h.servers.active.value = LOCAL
        runCurrent()
        assertEquals("local", h.vm.state.value.folderKey)
        assertEquals(LOCAL.id, h.vm.state.value.songs.single().serverId)
    }

    @Test fun `folder switch rejects old row actions although the server and song ids match`() = runTest {
        val h = harness()
        val previous = h.vm.state.value
        h.servers.active.value = A.copy(musicFolderId = "jazz")
        runCurrent()
        assertEquals("folder:jazz", h.vm.state.value.folderKey)
        assertEquals(listOf("Jazz-track"), h.vm.state.value.songs.map(Song::title))
        assertFalse(h.vm.canActOn(previous, previous.songs.first()))
    }

    @Test fun `a cancelled generation cannot publish after returning to the same server`() = runTest {
        val h = harness()
        val finish = CompletableDeferred<Unit>()
        var accepted = true
        h.data.buildWork = { guard -> withContext(NonCancellable) { finish.await(); accepted = guard() }; accepted }
        h.vm.refresh()
        runCurrent()
        h.session.prepareSwitch(B.id)
        h.servers.active.value = B
        runCurrent()
        h.session.prepareSwitch(A.id)
        h.servers.active.value = A
        runCurrent()
        finish.complete(Unit)
        runCurrent()
        assertFalse(accepted)
        assertEquals(A.id, h.vm.state.value.serverId)
        assertEquals(A.id, h.vm.state.value.songs.single().serverId)
    }

    @Test fun `local receives its own scope and rejects a wrong-server snapshot`() = runTest {
        val h = harness()
        h.data.rows[DailyScope.from(LOCAL)]?.value = makeSnapshot(B.id, "Wrong-track")
        h.session.prepareSwitch(LOCAL.id)
        h.servers.active.value = LOCAL
        runCurrent()
        assertEquals(LOCAL.id, h.vm.state.value.serverId)
        assertTrue(h.vm.state.value.songs.isEmpty())
    }

    @Test fun `manual refresh respects current snapshot quota and cooldown`() = runTest {
        val h = harness()
        var builds = 0
        h.data.buildWork = { builds++; true }
        val holder = h.data.rows.getValue(DailyScope.from(A))
        holder.value = checkNotNull(holder.value).copy(manualOrdinal = 3)
        runCurrent()
        h.vm.refresh()
        runCurrent()
        assertEquals(0, builds)
        assertEquals(DailyRecommendationMessage.REFRESH_LIMIT, h.vm.state.value.message)
    }

    @Test fun `waits for the matching registered token before any read or build`() = runTest {
        val data = FakeData()
        data.tokens.getValue(A.id).value = null
        data.rows.getValue(DailyScope.from(A)).value = null
        val h = harness(data)
        h.vm.ensureToday()
        h.vm.refresh()
        runCurrent()
        assertTrue(data.reads.isEmpty())
        assertTrue(data.builds.isEmpty())
        data.tokens.getValue(B.id).value = "wrong-source"
        runCurrent()
        assertTrue(data.builds.isEmpty())
        data.tokens.getValue(A.id).value = "registered-a"
        runCurrent()
        assertEquals(listOf("registered-a"), data.builds.map { it.token })
    }

    @Test fun `rapid ABA rejects intermediate persistence and failure reattaches with a new lease`() = runTest {
        val h = harness()
        val old = h.vm.state.value
        val toB = h.transitions.begin(B.id, mirror = true)
        h.session.prepareSwitch(B.id)
        val backToA = h.transitions.begin(A.id, mirror = true)
        h.session.prepareSwitch(A.id)
        h.servers.active.value = B
        runCurrent()
        h.transitions.finish(toB, B)
        assertEquals(A.id, h.vm.state.value.serverId)
        assertFalse(h.vm.canActOn(h.vm.state.value, old.songs.single()))
        // A persistence failure leaves B active. Rollback attaches B, without reviving an old lease.
        h.session.prepareSwitch(B.id)
        h.transitions.finish(backToA, B)
        runCurrent()
        assertEquals(listOf("B-track"), h.vm.state.value.songs.map(Song::title))
        assertFalse(h.vm.canActOn(old, old.songs.single()))
        assertTrue(h.vm.canActOn(h.vm.state.value, h.vm.state.value.songs.single()))
    }

    @Test fun `directory edit invalidates actions before persistence and failure reattaches original directory`() = runTest {
        val h = harness()
        val old = h.vm.state.value
        val edit = h.transitions.begin(A.id, mirror = false)
        assertTrue(h.vm.state.value.songs.isEmpty())
        assertFalse(h.vm.canActOn(old, old.songs.single()))
        h.transitions.finish(edit, A)
        runCurrent()
        assertEquals("all", h.vm.state.value.folderKey)
        assertEquals(listOf("A-track"), h.vm.state.value.songs.map(Song::title))
        assertFalse(h.vm.canActOn(old, old.songs.single()))
    }

    @Test fun `publication guard checks live day even before any clock event`() = runTest {
        val h = harness()
        val finish = CompletableDeferred<Unit>()
        val accepted = mutableListOf<Boolean>()
        h.data.buildWork = { guard -> finish.await(); guard().also(accepted::add) }
        h.vm.refresh()
        runCurrent()
        assertEquals(DailyBuildKind.MANUAL, h.data.builds.single().kind)
        h.clock.now += 24 * 60 * 60_000L
        finish.complete(Unit)
        runCurrent()
        // The first guard belongs to yesterday's build; reconciliation can start a new one.
        assertEquals(false, accepted.firstOrNull())
        assertEquals(h.data.builds.first().day + 1, h.data.builds.last().day)
    }

    @Test fun `disconnect and offline transitions invalidate in-flight remote work without dropping local rows`() = runTest {
        val h = harness()
        val local = makeSnapshot(A.id, "Room-track").copy(provisional = true)
        val finish = CompletableDeferred<Unit>()
        val accepted = mutableListOf<Boolean>()
        h.data.buildWork = { guard ->
            withContext(NonCancellable) { finish.await(); accepted.add(guard()) }
            false
        }
        h.data.rows.getValue(DailyScope.from(A)).value = local
        runCurrent()
        h.vm.ensureToday()
        runCurrent()
        assertEquals(DailyBuildKind.SUPPLEMENT, h.data.builds.single().kind)
        h.data.networkAvailable.value = false
        runCurrent()
        assertFalse(h.vm.state.value.refreshing)
        assertEquals(local.songs, h.vm.state.value.songs)
        h.data.networkAvailable.value = true
        runCurrent()
        assertEquals(2, h.data.builds.size)
        h.data.offline.value = true
        runCurrent()
        finish.complete(Unit)
        runCurrent()
        assertEquals(listOf(false, false), accepted)
        assertEquals(local.songs, h.vm.state.value.songs)
    }

    @Test fun `persisted day flags suppress repeated promotion and repair on reattachment`() = runTest {
        val data = FakeData()
        val scope = DailyScope.from(A)
        data.rows.getValue(scope).value = makeSnapshot(A.id, "Survivor").copy(
            provisional = true, coldUpgradeUsed = true, repairUsed = true, itemCount = 12,
        )
        data.counts.getValue(scope).value = 12
        val h = harness(data)
        h.vm.setVisible(false)
        h.vm.setVisible(true)
        runCurrent()
        advanceTimeBy(601)
        runCurrent()
        assertTrue(data.builds.isEmpty())
    }

    @Test fun `cold promotion uses selected directory count rather than the server total`() = runTest {
        val h = harness()
        val jazz = A.copy(musicFolderId = "jazz")
        val folder = DailyScope.from(jazz)
        h.data.offline.value = true
        h.data.rows.getValue(folder).value = makeSnapshot(A.id, "Jazz-track").copy(provisional = true)
        h.data.counts.getValue(DailyScope.from(A)).value = 12
        h.servers.active.value = jazz
        runCurrent()
        advanceTimeBy(601)
        runCurrent()
        assertTrue(h.data.builds.isEmpty())
        h.data.counts.getValue(folder).value = 8
        runCurrent()
        advanceTimeBy(601)
        runCurrent()
        assertEquals(listOf(DailyBuildKind.UPGRADE), h.data.builds.map { it.kind })
        assertEquals(folder, h.data.builds.single().scope)
    }

    @Test fun `previous snapshot plays its own date and revision rather than todays replacement`() = runTest {
        val data = FakeData()
        val previous = makeSnapshot(A.id, "Yesterday-track").let { it.copy(day = it.day - 1, generatedAtMs = it.generatedAtMs - 86_400_000L) }
        data.rows.getValue(DailyScope.from(A)).value = previous
        val h = harness(data)
        val displayed = h.vm.state.value
        assertTrue(displayed.previous)
        assertEquals(previous.songs, h.vm.readDisplayedPlayable(displayed))
        assertEquals(listOf(previous.day to previous.revision), data.playReads)
        data.rows.getValue(DailyScope.from(A)).value = makeSnapshot(A.id, "Today-track")
        runCurrent()
        assertTrue(h.vm.readDisplayedPlayable(displayed).isEmpty())
    }

    @Test fun `delayed replace guard stays bound to its originating click`() = runTest {
        val coordinator = LibraryPlayIntentCoordinator(backgroundScope)
        var delayed: (() -> Boolean)? = null
        coordinator.launchGuardedReplaceFetch({ true }, { Unit }) { _, guard ->
            // Change the generation after the first stale check, before saving the service action.
            coordinator.launchReplaceFetch({ true }, { Unit }) {}
            delayed = guard
        }
        runCurrent()
        assertFalse(checkNotNull(delayed).invoke())
    }

    @Test fun `recommendedAlbums populates from snapshot and refreshes in lockstep on manual refresh`() = runTest {
        val data = FakeData()
        val scope = DailyScope.from(A)
        val album1 = makeAlbum(A.id, "alb-1", "Album One")
        val album2 = makeAlbum(A.id, "alb-2", "Album Two")
        val album3 = makeAlbum(A.id, "alb-3", "Album Three")
        data.rows.getValue(scope).value = makeSnapshot(A.id, "A-track", albums = listOf(album1, album2))
        data.buildWork = {
            data.rows.getValue(scope).value = makeSnapshot(A.id, "A-track-new", revision = 2, manualOrdinal = 1, albums = listOf(album3))
            true
        }
        val h = harness(data)
        assertEquals(listOf("alb-1", "alb-2"), h.vm.state.value.recommendedAlbums.map(Album::id))

        h.vm.refresh()
        runCurrent()
        assertEquals(listOf("A-track-new"), h.vm.state.value.songs.map(Song::title))
        assertEquals(listOf("alb-3"), h.vm.state.value.recommendedAlbums.map(Album::id))
    }

    @Test fun `recommendedAlbums enforces strict server and folder isolation with zero leakage on switch`() = runTest {
        val data = FakeData()
        val albumA = makeAlbum(A.id, "alb-a", "Album A")
        val albumB = makeAlbum(B.id, "alb-b", "Album B")
        val albumJazz = makeAlbum(A.id, "alb-jazz", "Album Jazz")
        data.rows.getValue(DailyScope.from(A)).value = makeSnapshot(A.id, "A-track", albums = listOf(albumA))
        data.rows.getValue(DailyScope.from(B)).value = makeSnapshot(B.id, "B-track", albums = listOf(albumB))
        data.rows.getValue(DailyScope.from(A.copy(musicFolderId = "jazz"))).value = makeSnapshot(A.id, "Jazz-track", albums = listOf(albumJazz))
        data.rows.getValue(DailyScope.from(LOCAL)).value = makeSnapshot(LOCAL.id, "Local-track", albums = listOf(albumB))

        val h = harness(data)
        assertEquals(listOf("alb-a"), h.vm.state.value.recommendedAlbums.map(Album::id))

        // Synchronous invalidation before server B finishes switching: 0 leakage of A's albums.
        h.session.prepareSwitch(B.id)
        assertTrue(h.vm.state.value.recommendedAlbums.isEmpty())
        h.servers.active.value = B
        runCurrent()
        assertEquals(listOf("alb-b"), h.vm.state.value.recommendedAlbums.map(Album::id))

        // Folder switch inside server A switches recommendedAlbums to the jazz folder only.
        h.session.prepareSwitch(A.id)
        h.servers.active.value = A.copy(musicFolderId = "jazz")
        runCurrent()
        assertEquals(listOf("alb-jazz"), h.vm.state.value.recommendedAlbums.map(Album::id))

        // Wrong-server album inside LOCAL snapshot is rejected completely.
        h.session.prepareSwitch(LOCAL.id)
        h.servers.active.value = LOCAL
        runCurrent()
        assertTrue(h.vm.state.value.recommendedAlbums.isEmpty())
        assertTrue(h.vm.state.value.songs.isEmpty())
    }

    @Test fun `dislike optimistically removes song and persists to data layer`() = runTest {
        val data = FakeData()
        val scope = DailyScope.from(A)
        val song1 = Song(id = "song-1", serverId = A.id, title = "First", displayArtist = "Artist 1")
        val song2 = Song(id = "song-2", serverId = A.id, title = "Second", displayArtist = "Artist 2")
        data.rows.getValue(scope).value = DailySnapshot(
            day = DailyRecommendationRollover.epochDay(INSTANT.toEpochMilli(), ZONE),
            revision = 1,
            generatedAtMs = INSTANT.toEpochMilli(),
            manualOrdinal = 0,
            provisional = false,
            songs = listOf(song1, song2),
        )
        val h = harness(data)
        val displayed = h.vm.state.value
        assertEquals(listOf("song-1", "song-2"), displayed.songs.map(Song::id))

        h.vm.dislike(displayed, song1)
        // Optimistic removal happens synchronously before coroutine completes.
        assertEquals(listOf("song-2"), h.vm.state.value.songs.map(Song::id))
        runCurrent()
        assertEquals(listOf(Triple(scope, "token-a", "song-1")), data.dislikes)

        // Stale state or already-removed song cannot re-trigger dislike.
        h.vm.dislike(displayed, song1)
        runCurrent()
        assertEquals(1, data.dislikes.size)
    }

    @Test fun `older algorithmVersion snapshot triggers automatic upgrade build once`() = runTest {
        val data = FakeData()
        val scope = DailyScope.from(A)
        data.rows.getValue(scope).value = makeSnapshot(A.id, "Legacy-v1-track", algorithmVersion = 1)
        val h = harness(data)

        assertEquals(listOf(DailyBuildKind.UPGRADE), data.builds.map { it.kind })
        assertEquals(1, data.builds.single().previous?.algorithmVersion)

        // Re-evaluating reconcile on the same revision does not loop infinitely.
        h.vm.ensureToday()
        runCurrent()
        assertEquals(1, data.builds.size)

        // Re-entering visibility on the same target/revision does not loop UPGRADE either.
        h.vm.setVisible(false)
        h.vm.setVisible(true)
        runCurrent()
        assertEquals(1, data.builds.size)
    }

    @Test fun `03_59 local time reuses previous calendar day cached snapshot with zero builds`() = runTest {
        val beforeRollover = Instant.parse("2026-10-13T03:59:00Z")
        val logicalDay = DailyRecommendationRollover.epochDay(beforeRollover.toEpochMilli(), ZONE)
        assertEquals(Instant.parse("2026-10-12T12:00:00Z").atZone(ZONE).toLocalDate().toEpochDay(), logicalDay)

        val data = FakeData()
        val scope = DailyScope.from(A)
        data.rows.getValue(scope).value = makeSnapshot(
            serverId = A.id,
            title = "Yesterday-cached-track",
            day = logicalDay,
            generatedAtMs = beforeRollover.toEpochMilli() - 60_000L,
        )
        val clock = TestClock(now = beforeRollover.toEpochMilli())
        val h = harness(data = data, clock = clock)

        assertTrue(data.builds.isEmpty())
        assertFalse(h.vm.state.value.previous)
        assertEquals(logicalDay, h.vm.state.value.day)
        assertEquals(listOf("Yesterday-cached-track"), h.vm.state.value.songs.map(Song::title))

        // Midnight ACTION_DATE_CHANGED before 04:00 does not trigger a rebuild or supplement churn.
        data.clockOrNetworkChanges.emit(Unit)
        runCurrent()
        assertTrue(data.builds.isEmpty())
    }

    @Test fun `crossing 03_59 to 04_00 triggers rollover timer and one ENSURE build`() = runTest {
        val beforeRollover = Instant.parse("2026-10-13T03:59:00Z")
        val previousDay = DailyRecommendationRollover.epochDay(beforeRollover.toEpochMilli(), ZONE)
        val data = FakeData()
        val scope = DailyScope.from(A)
        data.rows.getValue(scope).value = makeSnapshot(
            serverId = A.id,
            title = "Pre-rollover-track",
            day = previousDay,
            generatedAtMs = beforeRollover.toEpochMilli() - 60_000L,
        )
        val clock = TestClock(now = beforeRollover.toEpochMilli())
        val h = harness(data = data, clock = clock)
        assertTrue(data.builds.isEmpty())

        // Advance past 04:00 local rollover (+60 seconds).
        clock.now = Instant.parse("2026-10-13T04:00:00Z").toEpochMilli()
        advanceTimeBy(60_000L)
        runCurrent()

        assertEquals(1, data.builds.size)
        assertEquals(DailyBuildKind.ENSURE, data.builds.single().kind)
        assertEquals(previousDay + 1, data.builds.single().day)
    }

    @Test fun `re-entering visibility and server capability updates reuse today cached snapshot with zero builds`() = runTest {
        val h = harness()
        assertTrue(h.data.builds.isEmpty())
        assertEquals(listOf("A-track"), h.vm.state.value.songs.map(Song::title))
        val initialGeneration = h.vm.state.value.sessionGeneration

        // Server capability/probe update on the same active server with a valid cached snapshot does not churn or rebuild.
        h.servers.active.value = A.copy(capabilities = OpenSubsonicCapabilities(isOpenSubsonic = true))
        runCurrent()
        assertTrue(h.data.builds.isEmpty())
        assertEquals(initialGeneration, h.vm.state.value.sessionGeneration)
        assertEquals(listOf("A-track"), h.vm.state.value.songs.map(Song::title))

        // Background/foreground (ON_STOP -> ON_START) keeps cached songs with zero builds.
        h.vm.setVisible(false)
        h.vm.setVisible(true)
        runCurrent()
        assertTrue(h.data.builds.isEmpty())
        assertFalse(h.vm.state.value.previous)
        assertEquals(listOf("A-track"), h.vm.state.value.songs.map(Song::title))
    }

    private fun TestScope.harness(
        data: FakeData = FakeData(),
        clock: TestClock = TestClock(),
    ): Harness {
        val servers = FakeServers()
        val session = ServerSessionCoordinator({}, {}, { null }, {})
        session.activateServerSession(A.id, false) {}
        val transitions = DailySourceTransitions()
        val vm = DailyRecommendationsViewModel(servers, session, data, clock, backgroundScope, transitions)
        vm.setVisible(true)
        runCurrent()
        return Harness(servers, session, data, vm, clock, transitions)
    }

    private data class Harness(
        val servers: FakeServers,
        val session: ServerSessionCoordinator,
        val data: FakeData,
        val vm: DailyRecommendationsViewModel,
        val clock: TestClock,
        val transitions: DailySourceTransitions,
    )

    private class FakeData : DailyRecommendationsData {
        val rows = mapOf(
            DailyScope.from(A) to MutableStateFlow<DailySnapshot?>(makeSnapshot(A.id, "A-track")),
            DailyScope.from(B) to MutableStateFlow<DailySnapshot?>(makeSnapshot(B.id, "B-track")),
            DailyScope.from(LOCAL) to MutableStateFlow<DailySnapshot?>(makeSnapshot(LOCAL.id, "Local-track")),
            DailyScope.from(A.copy(musicFolderId = "jazz")) to MutableStateFlow<DailySnapshot?>(makeSnapshot(A.id, "Jazz-track")),
        )
        val tokens = listOf(A, B, LOCAL).associate { it.id to MutableStateFlow<String?>("token-${it.id.value}") }
        val counts = rows.keys.associateWith { MutableStateFlow(1) }
        val builds = mutableListOf<DailyBuild>()
        val reads = mutableListOf<DailyScope>()
        val playReads = mutableListOf<Pair<Long, Long>>()
        val dislikes = mutableListOf<Triple<DailyScope, String, String>>()
        val intents = mutableListOf<Triple<ServerId, String, String>>()
        var buildWork: suspend (() -> Boolean) -> Boolean = { false }
        override val queueTitle = "Daily Recommendations"
        override val offline = MutableStateFlow(false)
        override val networkAvailable = MutableStateFlow(true)
        override val clockOrNetworkChanges = MutableSharedFlow<Unit>()
        override fun observeToken(serverId: ServerId) = tokens.getValue(serverId)
        override fun observe(scope: DailyScope, day: Long) = rows.getValue(scope).also { reads += scope }
        override fun observeCatalog(scope: DailyScope) = counts.getValue(scope)
        override suspend fun build(request: DailyBuild, current: () -> Boolean): Boolean {
            builds += request
            return buildWork(current)
        }
        override suspend fun readPlayable(scope: DailyScope, token: String, day: Long, revision: Long): List<Song> {
            playReads += day to revision
            return rows.getValue(scope).value?.takeIf { it.day == day && it.revision == revision }?.songs.orEmpty()
        }
        override suspend fun dislike(scope: DailyScope, token: String, day: Long, songId: String, nowMs: Long): Boolean {
            dislikes += Triple(scope, token, songId)
            return true
        }
        override suspend fun recordIntent(serverId: ServerId, songId: String, outcome: String): Boolean {
            intents += Triple(serverId, songId, outcome)
            return true
        }
    }

    private class FakeServers : ServerRepository {
        val active = MutableStateFlow<ServerConfig?>(A)
        override val servers = MutableStateFlow(listOf(A, B, LOCAL).toImmutableList())
        override val activeServer = active
        override suspend fun setActiveServer(serverId: ServerId) { active.value = servers.value.first { it.id == serverId } }
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) = Result.success(LOCAL)
    }

    private class TestClock(
        var now: Long = INSTANT.toEpochMilli(),
    ) : DailyClock {
        override fun nowMs() = now
        override fun elapsedMs() = 20_000L
        override fun zone() = ZONE
    }

    private companion object {
        val A = ServerConfig(ServerId("a"), "A", "fixture-a", username = "listener")
        val B = ServerConfig(ServerId("b"), "B", "fixture-b", username = "listener")
        val LOCAL = ServerConfig(ServerId("local:fixture"), "Local", "fixture-root", username = "listener", kind = ServerKind.LOCAL_FOLDER)
        val INSTANT = Instant.parse("2026-10-13T12:00:00Z")
        val ZONE: ZoneId = ZoneId.of("UTC")

        fun makeAlbum(serverId: ServerId, id: String, title: String): Album = Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = "Artist",
        )

        fun makeSnapshot(
            serverId: ServerId,
            title: String,
            revision: Long = 1,
            manualOrdinal: Int = 0,
            albums: List<Album> = emptyList(),
            algorithmVersion: Int = DAILY_RECOMMENDATIONS_ALGORITHM_VERSION,
            day: Long = DailyRecommendationRollover.epochDay(INSTANT.toEpochMilli(), ZONE),
            generatedAtMs: Long = INSTANT.toEpochMilli(),
        ): DailySnapshot = DailySnapshot(
            day = day,
            revision = revision,
            generatedAtMs = generatedAtMs,
            manualOrdinal = manualOrdinal,
            provisional = false,
            songs = listOf(Song(id = "same-id", serverId = serverId, title = title, displayArtist = "Artist")),
            albums = albums,
            algorithmVersion = algorithmVersion,
        )
    }
}
