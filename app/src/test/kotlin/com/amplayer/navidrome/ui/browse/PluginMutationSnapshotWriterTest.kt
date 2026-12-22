package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.artist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.podcast
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginMutationSnapshotWriterTest {

    @Test
    fun `write-through persistLikedSongsMutation queued before account switch does not pollute account 2 snapshot`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = true,
            )
            try {
                runCurrent()
                h.coordinator.updateState {
                    it.mergeLikedSongsPage(
                        PluginCatalogPage(
                            items = persistentListOf(song("acc1-existing", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 10_000L,
                    ).withSongLikedOptimistic(song("acc1-new-like", serverAId), liked = true)
                }

                h.coordinator.persistLikedSongsMutation(serverAId, song("acc1-new-like", serverAId), liked = true)

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()

                assertNull(
                    "Account 1 queued persistLikedSongsMutation must not write into Account 2 snapshot scope",
                    storage.likedSongsFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.likedSongsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `all five mutation types stay isolated across account switch cancelPluginLibraryJobs and resetSessionState`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            try {
                // Queue all five mutation types on Account 1, then cancelPluginLibraryJobs() before they run.
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-cancel"), liked = true)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al-cancel"), saved = true)
                h.coordinator.persistFollowedArtistsMutation(serverAId, artist("ar-cancel"), followed = true)
                h.coordinator.persistPlaylistsMutation(serverAId) { existing ->
                    existing.copy(subscribed = persistentListOf(playlist("pl-cancel")))
                }
                h.coordinator.persistSubscribedPodcastsMutation(serverAId, podcast("pod-cancel"), subscribed = true)

                h.coordinator.cancelPluginLibraryJobs()
                advanceUntilIdle()

                assertEquals(0, storage.likedSongsSaveCalls.get())
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
                assertEquals(0, storage.followedArtistsSaveCalls.get())
                assertEquals(0, storage.playlistSaveCalls.get())
                assertEquals(0, storage.subscribedPodcastsSaveCalls.get())

                // Queue all five again on Account 1, then switch to Account 2 before execution.
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-acc1"), liked = true)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al-acc1"), saved = true)
                h.coordinator.persistFollowedArtistsMutation(serverAId, artist("ar-acc1"), followed = true)
                h.coordinator.persistPlaylistsMutation(serverAId) { existing ->
                    existing.copy(subscribed = persistentListOf(playlist("pl-acc1")))
                }
                h.coordinator.persistSubscribedPodcastsMutation(serverAId, podcast("pod-acc1"), subscribed = true)

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()

                assertNull(storage.likedSongsFor(serverAId, "acc-2"))
                assertNull(storage.savedAlbumsFor(serverAId, "acc-2"))
                assertNull(storage.followedArtistsFor(serverAId, "acc-2"))
                assertNull(storage.playlistsFor(serverAId, "acc-2"))
                assertNull(storage.subscribedPodcastsFor(serverAId, "acc-2"))

                // Sync state to Account 2, queue writes, then resetSessionState() before execution.
                h.coordinator.updateState { it.copy(authRevision = 2L) }
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-reset"), liked = true)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al-reset"), saved = true)
                h.coordinator.persistFollowedArtistsMutation(serverAId, artist("ar-reset"), followed = true)
                h.coordinator.persistPlaylistsMutation(serverAId) { existing ->
                    existing.copy(subscribed = persistentListOf(playlist("pl-reset")))
                }
                h.coordinator.persistSubscribedPodcastsMutation(serverAId, podcast("pod-reset"), subscribed = true)

                h.coordinator.resetSessionState()
                advanceUntilIdle()

                assertEquals(0, storage.likedSongsSaveCalls.get())
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
                assertEquals(0, storage.followedArtistsSaveCalls.get())
                assertEquals(0, storage.playlistSaveCalls.get())
                assertEquals(0, storage.subscribedPodcastsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `rapid reverse mutations cancel older delayed fallback loads so newer write always wins`() =
        runTest(StandardTestDispatcher()) {
            val likedLoadCalls = AtomicInteger(0)
            val like1Started = CompletableDeferred<Unit>()
            val like1Gate = CompletableDeferred<PluginSnapshotEntry<PluginCatalogPage<Song>>?>()

            val albumLoadCalls = AtomicInteger(0)
            val save1Started = CompletableDeferred<Unit>()
            val save1Gate = CompletableDeferred<PluginSnapshotEntry<PluginCatalogPage<Album>>?>()

            val storage = AccountScopedFakeSnapshotStorage(resolveAccountScope = { "acc-1" })
            val seededSongs = PluginCatalogPage(
                items = persistentListOf(song("s-existing")),
                page = 1,
                isEnd = true,
            )
            val seededAlbums = PluginCatalogPage(
                items = persistentListOf(album("al-existing")),
                page = 1,
                isEnd = true,
            )
            storage.seedLikedSongs(serverAId, "acc-1", seededSongs)
            storage.seedSavedAlbums(serverAId, "acc-1", seededAlbums)

            storage.onLoadLikedSongsSnapshot = {
                if (likedLoadCalls.incrementAndGet() == 1) {
                    like1Started.complete(Unit)
                    withContext(NonCancellable) { like1Gate.await() }
                } else {
                    PluginSnapshotEntry(seededSongs, 10_000L, "acc-1")
                }
            }
            storage.onLoadSavedAlbumsSnapshot = {
                if (albumLoadCalls.incrementAndGet() == 1) {
                    save1Started.complete(Unit)
                    withContext(NonCancellable) { save1Gate.await() }
                } else {
                    PluginSnapshotEntry(seededAlbums, 10_000L, "acc-1")
                }
            }

            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                snapshotStorage = storage,
            )
            try {
                // Start like(s1) and save(al1) concurrently (distinct slices must not interfere).
                h.coordinator.persistLikedSongsMutation(serverAId, song("s1"), liked = true)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al1"), saved = true)
                runCurrent()
                like1Started.await()
                save1Started.await()

                // Rapid reverse: unlike(s1) and unsave(al1) supersede the delayed older writes.
                h.coordinator.persistLikedSongsMutation(serverAId, song("s1"), liked = false)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al1"), saved = false)
                runCurrent()

                assertEquals(
                    listOf("s-existing"),
                    storage.likedSongsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )
                assertEquals(
                    listOf("al-existing"),
                    storage.savedAlbumsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )
                assertEquals(1, storage.likedSongsSaveCalls.get())
                assertEquals(1, storage.savedAlbumsSaveCalls.get())

                // Delayed older loads finish after newer writes -> stale tokens must prevent overwrite.
                like1Gate.complete(PluginSnapshotEntry(seededSongs, 10_000L, "acc-1"))
                save1Gate.complete(PluginSnapshotEntry(seededAlbums, 10_000L, "acc-1"))
                advanceUntilIdle()

                assertEquals(1, storage.likedSongsSaveCalls.get())
                assertEquals(1, storage.savedAlbumsSaveCalls.get())
                assertEquals(
                    listOf("s-existing"),
                    storage.likedSongsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )
                assertEquals(
                    listOf("al-existing"),
                    storage.savedAlbumsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `snapshot storage IOException during load or save does not throw or roll back in-memory state`() =
        runTest(StandardTestDispatcher()) {
            val storage = AccountScopedFakeSnapshotStorage(resolveAccountScope = { "acc-1" })
            storage.onLoadLikedSongsSnapshot = { throw IOException("disk read failed") }
            storage.onBeforeSaveSavedAlbums = { _, _ -> throw IOException("disk write failed") }

            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                snapshotStorage = storage,
            )
            try {
                h.coordinator.updateState {
                    it.withSongLikedOptimistic(song("s-mem"), liked = true)
                        .mergeSavedAlbumsPage(
                            PluginCatalogPage(items = persistentListOf(album("al-mem")), page = 1, isEnd = true),
                            savedAtEpochMs = 5_000L,
                        )
                }

                // Fallback load failure on liked songs and save failure on saved albums must both be swallowed.
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-mem"), liked = true)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al-mem"), saved = true)
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertTrue("s-mem" in likedSongIds)
                    assertEquals(listOf("al-mem"), savedAlbums.map { it.id })
                }
                assertEquals(0, storage.likedSongsSaveCalls.get())
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `fallback disk merge deduplicates normalizes flags skips null remove and syncPlaylistSongCount writes through`() =
        runTest(StandardTestDispatcher()) {
            val storage = AccountScopedFakeSnapshotStorage(resolveAccountScope = { "acc-1" })
            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                snapshotStorage = storage,
            )
            try {
                // 1. Unlike/unsave/unfollow/unsubscribe when disk snapshot absent -> null skip (0 saves).
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-absent"), liked = false)
                h.coordinator.persistSavedAlbumsMutation(serverAId, album("al-absent"), saved = false)
                h.coordinator.persistFollowedArtistsMutation(serverAId, artist("ar-absent"), followed = false)
                h.coordinator.persistSubscribedPodcastsMutation(serverAId, podcast("pod-absent"), subscribed = false)
                advanceUntilIdle()
                assertEquals(0, storage.likedSongsSaveCalls.get())
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
                assertEquals(0, storage.followedArtistsSaveCalls.get())
                assertEquals(0, storage.subscribedPodcastsSaveCalls.get())

                // 2. Fallback add when disk snapshot has duplicate id -> prepends deduplicated + isStarred/subscribed normalized.
                storage.seedLikedSongs(
                    serverAId,
                    "acc-1",
                    PluginCatalogPage(
                        items = persistentListOf(song("s-1").copy(isStarred = false), song("s-2")),
                        page = 1,
                        isEnd = false,
                    ),
                )
                h.coordinator.persistLikedSongsMutation(serverAId, song("s-2").copy(isStarred = false), liked = true)

                val podcastWithoutServerId = Podcast(
                    id = "pod-1",
                    serverId = null,
                    title = "Pod 1",
                    subscribed = false,
                )
                h.coordinator.persistSubscribedPodcastsMutation(serverAId, podcastWithoutServerId, subscribed = true)

                storage.seedFollowedArtists(
                    serverAId,
                    "acc-1",
                    PluginCatalogPage(
                        items = persistentListOf(artist("ar-1").copy(isStarred = false)),
                        page = 1,
                        isEnd = false,
                    ),
                )
                h.coordinator.persistFollowedArtistsMutation(serverAId, artist("ar-1").copy(isStarred = false), followed = true)
                advanceUntilIdle()

                val savedSongs = storage.likedSongsFor(serverAId, "acc-1")?.data?.items
                assertEquals(listOf("s-2", "s-1"), savedSongs?.map { it.id })
                assertTrue(savedSongs?.first()?.isStarred == true)

                val savedPodcasts = storage.subscribedPodcastsFor(serverAId, "acc-1")?.data?.items
                assertNotNull(savedPodcasts)
                assertEquals(listOf("pod-1"), savedPodcasts?.map { it.id })
                assertEquals(serverAId, savedPodcasts?.single()?.serverId)
                assertTrue(savedPodcasts?.single()?.subscribed == true)

                val savedArtists = storage.followedArtistsFor(serverAId, "acc-1")?.data?.items
                assertEquals(listOf("ar-1"), savedArtists?.map { it.id })
                assertTrue(savedArtists?.single()?.isStarred == true)

                // 3. syncPlaylistSongCount writes updated partial-page / complete songCount through to playlists snapshot.
                h.coordinator.updateState {
                    it.mergePlaylistsPage(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl-1", serverAId, songCount = 20)),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 5_000L,
                    )
                }
                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-1",
                    songCount = 12,
                    isComplete = false,
                    expectedAuthRevision = 1L,
                )
                advanceUntilIdle()
                // Partial count smaller than 20 must not shrink or trigger a write.
                assertEquals(0, storage.playlistSaveCalls.get())

                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-1",
                    songCount = 35,
                    isComplete = false,
                    expectedAuthRevision = 1L,
                )
                advanceUntilIdle()
                assertEquals(1, storage.playlistSaveCalls.get())
                assertEquals(
                    35,
                    storage.playlistsFor(serverAId, "acc-1")?.data?.created?.single()?.songCount,
                )

                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-1",
                    songCount = 28,
                    isComplete = true,
                    expectedAuthRevision = 1L,
                )
                advanceUntilIdle()
                assertEquals(2, storage.playlistSaveCalls.get())
                assertEquals(
                    28,
                    storage.playlistsFor(serverAId, "acc-1")?.data?.created?.single()?.songCount,
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `mid-flight authRevision bump between fallback load and snapshot save aborts stale write cleanly`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val loadEntered = CompletableDeferred<Unit>()
            val loadRelease = CompletableDeferred<PluginSnapshotEntry<PluginUserPlaylistsPage>?>()
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            storage.onLoadPlaylistsSnapshot = {
                loadEntered.complete(Unit)
                loadRelease.await()
            }

            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            try {
                h.coordinator.persistPlaylistsMutation(serverAId) { existing ->
                    existing.copy(
                        created = (listOf(playlist("pl-acc1")) + existing.created).toImmutableList(),
                    )
                }
                runCurrent()
                loadEntered.await()

                // Account switches mid-flight between loadUserPlaylistsSnapshot and saveUserPlaylistsSnapshot.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                loadRelease.complete(
                    PluginSnapshotEntry(
                        PluginUserPlaylistsPage(page = 1, isEnd = true),
                        10_000L,
                        "acc-1",
                    ),
                )
                advanceUntilIdle()

                assertEquals(0, storage.playlistSaveCalls.get())
                assertNull(storage.playlistsFor(serverAId, "acc-2"))
                assertNull(storage.playlistsFor(serverAId, "acc-1"))
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
