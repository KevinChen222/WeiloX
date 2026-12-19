package com.amplayer.navidrome.core.database.paging

import androidx.paging.ExperimentalPagingApi
import androidx.paging.LoadType
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.RemoteMediator
import com.amplayer.navidrome.core.database.dao.AlbumCopyrightRow
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.RemoteKeyDao
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.RemoteKeyEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import java.io.IOException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalPagingApi::class, ExperimentalCoroutinesApi::class)
class AlbumPagingMediatorTtlTest {

    private val serverA = ServerId("srv-a")
    private val serverB = ServerId("srv-b")
    private val filterKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = null)

    @Test
    fun `pagingTtlMode and cacheResourceKind classify every AlbumListType explicitly`() {
        assertEquals(CacheResourceKind.HOME_DYNAMIC_FEED, AlbumListType.NEWEST.cacheResourceKind())
        assertEquals(CacheResourceKind.HOME_DYNAMIC_FEED, AlbumListType.RECENT.cacheResourceKind())
        assertEquals(CacheResourceKind.HOME_DYNAMIC_FEED, AlbumListType.FREQUENT.cacheResourceKind())
        assertEquals(CacheResourceKind.FAVORITES_AND_PLAYLISTS, AlbumListType.STARRED.cacheResourceKind())
        assertEquals(CacheResourceKind.CATALOG_PAGED_LIST, AlbumListType.ALPHABETICAL_BY_NAME.cacheResourceKind())
        assertEquals(CacheResourceKind.CATALOG_PAGED_LIST, AlbumListType.BY_GENRE.cacheResourceKind())
        assertEquals(CacheResourceKind.CATALOG_PAGED_LIST, AlbumListType.RANDOM.cacheResourceKind())

        for (type in AlbumListType.entries) {
            assertEquals(PagingTtlMode.HEAD_REFRESH, type.pagingTtlMode())
        }
        assertEquals(7, AlbumListType.entries.size)
    }

    @Test
    fun `mediators read dynamic tiered TTL from CacheRuntimePolicy and react immediately to preset changes`() = runTest {
        val originalPreset = CacheRuntimePolicy.refreshPreset
        try {
            var nowMs = 1_000L
            val albumDao = InMemoryAlbumDao()
            val remoteKeyDao = InMemoryRemoteKeyDao()
            val api = FakeSubsonicApiClient().apply {
                catalog = makeAlbums(serverA, count = 10, prefix = "policy")
            }
            val mediator = AlbumRemoteMediator(
                serverId = serverA,
                listType = AlbumListType.NEWEST,
                genre = null,
                musicFolderId = null,
                albumDao = albumDao,
                remoteKeyDao = remoteKeyDao,
                runInTransaction = { it() },
                apiClient = api,
                pageSize = 2,
                clockMs = { nowMs },
            )
            val state = emptyPagingState(pageSize = 2)
            assertTrue(mediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)

            // 20 minutes after refresh: fresh under STANDARD (30m) and DATA_SAVER (2h), stale under FAST (15m).
            nowMs = 1_000L + 20 * 60_000L
            CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
            assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, mediator.initialize())

            CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.FAST
            assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, mediator.initialize())

            CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.DATA_SAVER
            assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, mediator.initialize())
        } finally {
            CacheRuntimePolicy.refreshPreset = originalPreset
        }
    }

    @Test
    fun `head refresh lists preserve page zero timestamp on append and expire after 5 minutes`() = runTest {
        val headRefreshTypes = listOf(
            AlbumListType.NEWEST,
            AlbumListType.RECENT,
            AlbumListType.FREQUENT,
        )

        for (listType in headRefreshTypes) {
            var nowMs = 0L
            val albumDao = InMemoryAlbumDao()
            val remoteKeyDao = InMemoryRemoteKeyDao()
            val api = FakeSubsonicApiClient().apply {
                catalog = makeAlbums(serverA, count = 6, prefix = "${listType.apiValue}-v1")
            }
            val mediator = AlbumRemoteMediator(
                serverId = serverA,
                listType = listType,
                genre = null,
                musicFolderId = null,
                albumDao = albumDao,
                remoteKeyDao = remoteKeyDao,
                runInTransaction = { it() },
                apiClient = api,
                pageSize = 2,
                cacheTimeoutMs = FIVE_MINUTES_MS,
                clockMs = { nowMs },
            )
            val state = emptyPagingState(pageSize = 2)

            val refreshResult = mediator.load(LoadType.REFRESH, state)
            assertTrue(refreshResult is RemoteMediator.MediatorResult.Success)
            assertFalse((refreshResult as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
            val keyAfterRefresh = requireNotNull(remoteKeyDao.getKey(serverA.value, listType.name, filterKey))
            assertEquals(0L, keyAfterRefresh.lastUpdatedEpochMs)
            assertEquals(2, keyAfterRefresh.nextOffset)

            nowMs = FOUR_MINUTES_MS
            val appendResult = mediator.load(LoadType.APPEND, state)
            assertTrue(appendResult is RemoteMediator.MediatorResult.Success)
            assertFalse((appendResult as RemoteMediator.MediatorResult.Success).endOfPaginationReached)
            val keyAfterAppend = requireNotNull(remoteKeyDao.getKey(serverA.value, listType.name, filterKey))
            assertEquals(
                "APPEND must preserve head REFRESH timestamp for $listType",
                0L,
                keyAfterAppend.lastUpdatedEpochMs,
            )
            assertEquals(4, keyAfterAppend.nextOffset)
            assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, mediator.initialize())

            nowMs = FIVE_MINUTES_MS + 1L
            assertEquals(
                "Expired head REFRESH must require initial refresh for $listType",
                RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH,
                mediator.initialize(),
            )

            api.catalog = makeAlbums(serverA, count = 6, prefix = "${listType.apiValue}-v2")
            val reRefreshResult = mediator.load(LoadType.REFRESH, state)
            assertTrue(reRefreshResult is RemoteMediator.MediatorResult.Success)
            val keyAfterReRefresh = requireNotNull(remoteKeyDao.getKey(serverA.value, listType.name, filterKey))
            assertEquals(FIVE_MINUTES_MS + 1L, keyAfterReRefresh.lastUpdatedEpochMs)
            assertEquals(2, keyAfterReRefresh.nextOffset)
            val entries = albumDao.entriesFor(serverA.value, listType.name, filterKey)
            assertEquals(listOf("${listType.apiValue}-v2-1", "${listType.apiValue}-v2-2"), entries.map { it.albumId })
        }
    }

    @Test
    fun `alphabetical list preserves page zero validation timestamp on append instead of sliding indefinitely`() = runTest {
        var nowMs = 0L
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val api = FakeSubsonicApiClient().apply {
            catalog = makeAlbums(serverA, count = 10, prefix = "alpha")
        }
        val mediator = AlbumRemoteMediator(
            serverId = serverA,
            listType = AlbumListType.ALPHABETICAL_BY_NAME,
            genre = null,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 3,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val state = emptyPagingState(pageSize = 3)

        assertTrue(mediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        val keyAfterRefresh = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumListType.ALPHABETICAL_BY_NAME.name, filterKey),
        )
        assertEquals(0L, keyAfterRefresh.lastUpdatedEpochMs)
        assertEquals(3, keyAfterRefresh.nextOffset)

        nowMs = FOUR_MINUTES_MS
        assertTrue(mediator.load(LoadType.APPEND, state) is RemoteMediator.MediatorResult.Success)
        val keyAfterAppend = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumListType.ALPHABETICAL_BY_NAME.name, filterKey),
        )
        assertEquals(0L, keyAfterAppend.lastUpdatedEpochMs)
        assertEquals(6, keyAfterAppend.nextOffset)
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, mediator.initialize())

        // Past page-0 TTL, even after deep APPENDs, reopening must launch initial refresh.
        nowMs = FIVE_MINUTES_MS + 1L
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, mediator.initialize())
    }

    @Test
    fun `release year mediator preserves page zero validation timestamp on append and honors clearGeneration`() = runTest {
        var nowMs = 0L
        var generation = 0L
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val api = FakeSubsonicApiClient().apply {
            catalog = makeAlbums(serverA, count = 150, prefix = "year")
        }
        val mediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 60,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
            currentGeneration = { generation },
        )
        val state = emptyPagingState(pageSize = 50)

        assertTrue(mediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        val keyAfterRefresh = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
        assertEquals(0L, keyAfterRefresh.lastUpdatedEpochMs)
        assertEquals(50, keyAfterRefresh.nextOffset)

        nowMs = FOUR_MINUTES_MS
        assertTrue(mediator.load(LoadType.APPEND, state) is RemoteMediator.MediatorResult.Success)
        val keyAfterAppend = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
        assertEquals(0L, keyAfterAppend.lastUpdatedEpochMs)
        assertEquals(110, keyAfterAppend.nextOffset)
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, mediator.initialize())

        nowMs = FIVE_MINUTES_MS + 1L
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, mediator.initialize())

        // If clearGeneration advances while fetch is in flight, stale page must not commit to Room.
        val blockedApi = FakeSubsonicApiClient(
            onGetAlbumList2 = { _, _, _, _ ->
                generation++
                makeAlbums(serverA, count = 2, prefix = "stale-year").toImmutableList()
            },
        )
        albumDao.deleteByServer(serverA.value)
        remoteKeyDao.deleteByServer(serverA.value)
        val guardedMediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = blockedApi,
            pageSize = 2,
            clockMs = { nowMs },
            currentGeneration = { generation },
        )
        assertTrue(guardedMediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        assertEquals(0, albumDao.countByServer(serverA.value))
        assertEquals(null, remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey))
    }

    @Test
    fun `offline refresh failure preserves cached list entries and remote keys in both mediators`() = runTest {
        var nowMs = 0L
        var albumTxCount = 0
        var yearTxCount = 0
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val api = FakeSubsonicApiClient().apply {
            catalog = makeAlbums(serverA, count = 10, prefix = "cached")
        }
        val albumMediator = AlbumRemoteMediator(
            serverId = serverA,
            listType = AlbumListType.NEWEST,
            genre = null,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = {
                albumTxCount++
                it()
            },
            apiClient = api,
            pageSize = 3,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val yearMediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = {
                yearTxCount++
                it()
            },
            apiClient = api,
            pageSize = 3,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val state = emptyPagingState(pageSize = 3)

        assertTrue(albumMediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        assertTrue(yearMediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        val entriesBeforeFailure = albumDao.entriesFor(serverA.value, AlbumListType.NEWEST.name, filterKey)
        val albumKeyBeforeFailure = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumListType.NEWEST.name, filterKey),
        )
        val yearKeyBeforeFailure = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
        val albumsBeforeFailure = albumDao.getAllByServer(serverA.value)
        assertEquals(3, entriesBeforeFailure.size)
        assertEquals(1, albumTxCount)
        assertEquals(1, yearTxCount)

        nowMs = FIVE_MINUTES_MS + 1L
        api.failure = IOException("network offline")

        val albumFailure = albumMediator.load(LoadType.REFRESH, state)
        assertTrue(albumFailure is RemoteMediator.MediatorResult.Error)
        assertTrue((albumFailure as RemoteMediator.MediatorResult.Error).throwable is IOException)

        val yearFailure = yearMediator.load(LoadType.REFRESH, state)
        assertTrue(yearFailure is RemoteMediator.MediatorResult.Error)
        assertTrue((yearFailure as RemoteMediator.MediatorResult.Error).throwable is IOException)

        assertEquals(1, albumTxCount)
        assertEquals(1, yearTxCount)
        assertEquals(entriesBeforeFailure, albumDao.entriesFor(serverA.value, AlbumListType.NEWEST.name, filterKey))
        assertEquals(albumKeyBeforeFailure, remoteKeyDao.getKey(serverA.value, AlbumListType.NEWEST.name, filterKey))
        assertEquals(
            yearKeyBeforeFailure,
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
        assertEquals(albumsBeforeFailure, albumDao.getAllByServer(serverA.value))
    }

    @Test
    fun `clock rollback triggers initial refresh in both mediators`() = runTest {
        var nowMs = 10_000L
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val api = FakeSubsonicApiClient().apply {
            catalog = makeAlbums(serverA, count = 4, prefix = "clock")
        }
        val albumMediator = AlbumRemoteMediator(
            serverId = serverA,
            listType = AlbumListType.NEWEST,
            genre = null,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 2,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val yearMediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 2,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val state = emptyPagingState(pageSize = 2)

        assertTrue(albumMediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        assertTrue(yearMediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, albumMediator.initialize())
        assertEquals(RemoteMediator.InitializeAction.SKIP_INITIAL_REFRESH, yearMediator.initialize())

        nowMs = 9_999L
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, albumMediator.initialize())
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, yearMediator.initialize())

        nowMs = 0L
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, albumMediator.initialize())
        assertEquals(RemoteMediator.InitializeAction.LAUNCH_INITIAL_REFRESH, yearMediator.initialize())
    }

    @Test
    fun `release year mediator rejects cross-server contamination before writing database`() = runTest {
        var nowMs = 0L
        var txCount = 0
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val api = FakeSubsonicApiClient().apply {
            catalog = makeAlbums(serverA, count = 2, prefix = "valid")
        }
        val mediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = {
                txCount++
                it()
            },
            apiClient = api,
            pageSize = 2,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val state = emptyPagingState(pageSize = 2)

        assertTrue(mediator.load(LoadType.REFRESH, state) is RemoteMediator.MediatorResult.Success)
        val initialAlbums = albumDao.getAllByServer(serverA.value)
        val initialKey = requireNotNull(
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
        assertEquals(1, txCount)

        nowMs = 1_000L
        api.catalog = listOf(
            makeAlbum(serverA, "mixed-1"),
            makeAlbum(serverB, "foreign-2"),
        )
        val result = mediator.load(LoadType.REFRESH, state)
        assertTrue(result is RemoteMediator.MediatorResult.Error)
        assertTrue((result as RemoteMediator.MediatorResult.Error).throwable is IllegalStateException)

        assertEquals(1, txCount)
        assertEquals(initialAlbums, albumDao.getAllByServer(serverA.value))
        assertTrue(albumDao.getAllByServer(serverB.value).isEmpty())
        assertEquals(
            initialKey,
            remoteKeyDao.getKey(serverA.value, AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY, filterKey),
        )
    }

    @Test
    fun `release year mediator serializes overlapping load calls with loadLock`() = runTest {
        var nowMs = 0L
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val firstCallEntered = CompletableDeferred<Unit>()
        val releaseFirstCall = CompletableDeferred<Unit>()
        var activeCalls = 0
        var maxConcurrentCalls = 0
        val recordedOffsets = mutableListOf<Int>()
        val catalog = makeAlbums(serverA, count = 10, prefix = "serial")

        val api = FakeSubsonicApiClient(
            onGetAlbumList2 = { _, _, size, offset ->
                activeCalls++
                maxConcurrentCalls = maxOf(maxConcurrentCalls, activeCalls)
                recordedOffsets += offset
                try {
                    if (offset == 0) {
                        firstCallEntered.complete(Unit)
                        releaseFirstCall.await()
                    }
                    val end = minOf(offset + size, catalog.size)
                    if (offset >= catalog.size) persistentListOf() else catalog.subList(offset, end).toImmutableList()
                } finally {
                    activeCalls--
                }
            },
        )
        val mediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 4,
            cacheTimeoutMs = FIVE_MINUTES_MS,
            clockMs = { nowMs },
        )
        val state = emptyPagingState(pageSize = 4)

        val refreshJob = async { mediator.load(LoadType.REFRESH, state) }
        firstCallEntered.await()

        nowMs = 1_000L
        val appendJob = async { mediator.load(LoadType.APPEND, state) }
        runCurrent()

        assertEquals(1, activeCalls)
        assertEquals(listOf(0), recordedOffsets)
        assertFalse(appendJob.isCompleted)

        releaseFirstCall.complete(Unit)
        val refreshResult = refreshJob.await()
        val appendResult = appendJob.await()

        assertTrue(refreshResult is RemoteMediator.MediatorResult.Success)
        assertTrue(appendResult is RemoteMediator.MediatorResult.Success)
        assertEquals(1, maxConcurrentCalls)
        assertEquals(listOf(0, 4), recordedOffsets)
        val finalKey = remoteKeyDao.getKey(
            serverA.value,
            AlbumReleaseYearRemoteMediator.RELEASE_YEAR_SYNC_KEY,
            filterKey,
        )
        assertNotNull(finalKey)
        assertEquals(8, finalKey?.nextOffset)
        assertEquals(8, albumDao.countByServer(serverA.value))
    }

    @Test
    fun `release year mediator propagates cancellation instead of swallowing as error`() = runTest {
        val albumDao = InMemoryAlbumDao()
        val remoteKeyDao = InMemoryRemoteKeyDao()
        val entered = CompletableDeferred<Unit>()
        var capturedCancellation: CancellationException? = null
        var returnedResult: RemoteMediator.MediatorResult? = null
        val api = FakeSubsonicApiClient(
            onGetAlbumList2 = { _, _, _, _ ->
                entered.complete(Unit)
                awaitCancellation()
            },
        )
        val mediator = AlbumReleaseYearRemoteMediator(
            serverId = serverA,
            musicFolderId = null,
            albumDao = albumDao,
            remoteKeyDao = remoteKeyDao,
            runInTransaction = { it() },
            apiClient = api,
            pageSize = 4,
        )

        val job = launch {
            try {
                returnedResult = mediator.load(LoadType.REFRESH, emptyPagingState(pageSize = 4))
            } catch (ce: CancellationException) {
                capturedCancellation = ce
                throw ce
            }
        }
        entered.await()
        job.cancel()
        job.join()

        assertNotNull(capturedCancellation)
        assertEquals(null, returnedResult)
        assertEquals(0, albumDao.countByServer(serverA.value))
    }

    private fun emptyPagingState(pageSize: Int): PagingState<Int, AlbumWithRelations> = PagingState(
        pages = emptyList(),
        anchorPosition = null,
        config = PagingConfig(pageSize = pageSize),
        leadingPlaceholderCount = 0,
    )

    private fun makeAlbums(serverId: ServerId, count: Int, prefix: String): List<Album> =
        (1..count).map { idx -> makeAlbum(serverId, "$prefix-$idx", year = 2000 + (idx % 25)) }

    private fun makeAlbum(serverId: ServerId, id: String, year: Int = 2024): Album = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist $id",
        artistId = "art-$id",
        albumArtists = persistentListOf(ArtistRef("art-$id", "Artist $id")),
        year = year,
        songCount = 10,
    )

    private class InMemoryRemoteKeyDao : RemoteKeyDao {
        private data class KeyId(val serverId: String, val listType: String, val filterKey: String)

        private val keys = LinkedHashMap<KeyId, RemoteKeyEntity>()

        override suspend fun upsert(key: RemoteKeyEntity) {
            keys[KeyId(key.serverId, key.listType, key.filterKey)] = key
        }

        override suspend fun getKey(serverId: String, listType: String, filterKey: String): RemoteKeyEntity? =
            keys[KeyId(serverId, listType, filterKey)]

        override fun observeKey(serverId: String, listType: String, filterKey: String): Flow<RemoteKeyEntity?> =
            flowOf(keys[KeyId(serverId, listType, filterKey)])

        override suspend fun deleteKey(serverId: String, listType: String, filterKey: String) {
            keys.remove(KeyId(serverId, listType, filterKey))
        }

        override suspend fun deleteByServer(serverId: String) {
            keys.keys.removeAll { it.serverId == serverId }
        }
    }

    private class InMemoryAlbumDao : AlbumDao {
        private data class AlbumKey(val serverId: String, val id: String)
        private data class EntryKey(
            val serverId: String,
            val listType: String,
            val filterKey: String,
            val albumId: String,
        )

        private val albums = LinkedHashMap<AlbumKey, AlbumEntity>()
        private val artistRefs = mutableListOf<AlbumArtistCrossRef>()
        private val listEntries = LinkedHashMap<EntryKey, AlbumListEntryEntity>()

        fun entriesFor(serverId: String, listType: String, filterKey: String): List<AlbumListEntryEntity> =
            listEntries.values
                .filter { it.serverId == serverId && it.listType == listType && it.filterKey == filterKey }
                .sortedBy { it.sortOrder }

        override suspend fun upsertAlbums(albums: List<AlbumEntity>) {
            albums.forEach { this.albums[AlbumKey(it.serverId, it.id)] = it }
        }

        override suspend fun upsertAlbum(album: AlbumEntity) {
            albums[AlbumKey(album.serverId, album.id)] = album
        }

        override suspend fun getCopyrightByIds(serverId: String, albumIds: List<String>): List<AlbumCopyrightRow> {
            val idSet = albumIds.toSet()
            return albums.values
                .filter { it.serverId == serverId && it.id in idSet && it.copyright != null }
                .map { AlbumCopyrightRow(id = it.id, copyright = it.copyright) }
        }

        override suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity> {
            val idSet = albumIds.toSet()
            return albums.values.filter { it.serverId == serverId && it.id in idSet }
        }

        override suspend fun getExistingListEntryAlbumIds(
            serverId: String,
            listType: String,
            filterKey: String,
            albumIds: List<String>,
        ): List<String> {
            val idSet = albumIds.toSet()
            return listEntries.values
                .filter {
                    it.serverId == serverId &&
                        it.listType == listType &&
                        it.filterKey == filterKey &&
                        it.albumId in idSet
                }
                .map { it.albumId }
        }

        override suspend fun deleteArtistCrossRefsForAlbums(serverId: String, albumIds: List<String>) {
            val idSet = albumIds.toSet()
            artistRefs.removeAll { it.serverId == serverId && it.albumId in idSet }
        }

        override suspend fun upsertArtistCrossRefs(refs: List<AlbumArtistCrossRef>) {
            refs.forEach { ref ->
                artistRefs.removeAll {
                    it.serverId == ref.serverId &&
                        it.albumId == ref.albumId &&
                        it.artistId == ref.artistId &&
                        it.role == ref.role
                }
                artistRefs += ref
            }
        }

        override suspend fun upsertListEntries(entries: List<AlbumListEntryEntity>) {
            entries.forEach { entry ->
                listEntries[EntryKey(entry.serverId, entry.listType, entry.filterKey, entry.albumId)] = entry
            }
        }

        override suspend fun clearListEntries(serverId: String, listType: String, filterKey: String) {
            listEntries.keys.removeAll {
                it.serverId == serverId && it.listType == listType && it.filterKey == filterKey
            }
        }

        override suspend fun deleteAllListEntriesByServer(serverId: String) {
            listEntries.keys.removeAll { it.serverId == serverId }
        }

        override fun pagingSourceForList(
            serverId: String,
            listType: String,
            filterKey: String,
        ): PagingSource<Int, AlbumWithRelations> = throw UnsupportedOperationException()

        override fun pagingSourceByReleaseYearDesc(
            serverId: String,
            musicFolderId: String?,
        ): PagingSource<Int, AlbumWithRelations> = throw UnsupportedOperationException()

        override fun pagingSourceByReleaseYearAsc(
            serverId: String,
            musicFolderId: String?,
        ): PagingSource<Int, AlbumWithRelations> = throw UnsupportedOperationException()

        override suspend fun getAlbumsForList(
            serverId: String,
            listType: String,
            filterKey: String,
            limit: Int,
        ): List<AlbumWithRelations> = entriesFor(serverId, listType, filterKey)
            .take(limit)
            .mapNotNull { entry ->
                albums[AlbumKey(serverId, entry.albumId)]?.let { album ->
                    AlbumWithRelations(
                        album = album,
                        artistRefs = artistRefs.filter { it.serverId == serverId && it.albumId == album.id },
                    )
                }
            }

        override fun observeAlbum(serverId: String, albumId: String): Flow<AlbumWithRelations?> =
            throw UnsupportedOperationException()

        override suspend fun getAlbum(serverId: String, albumId: String): AlbumWithRelations? =
            albums[AlbumKey(serverId, albumId)]?.let { album ->
                AlbumWithRelations(
                    album = album,
                    artistRefs = artistRefs.filter { it.serverId == serverId && it.albumId == album.id },
                )
            }

        override fun observeAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> =
            throw UnsupportedOperationException()

        override fun observeAppearsOnAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>> =
            throw UnsupportedOperationException()

        override suspend fun getAlbumsByArtist(serverId: String, artistId: String): List<AlbumWithRelations> =
            emptyList()

        override suspend fun getAlbumGenreCoverSamples(
            serverId: String,
            musicFolderId: String?,
            limit: Int,
        ): List<com.amplayer.navidrome.core.database.dao.AlbumGenreCoverRow> = emptyList()

        override suspend fun getByGenreListCoverSamples(
            serverId: String,
            listType: String,
        ): List<com.amplayer.navidrome.core.database.dao.ByGenreListCoverRow> = emptyList()

        override suspend fun getAllByServer(serverId: String): List<AlbumEntity> =
            albums.values.filter { it.serverId == serverId }

        override fun observeStarredAlbums(serverId: String): Flow<List<AlbumWithRelations>> =
            throw UnsupportedOperationException()

        override suspend fun setAlbumStarred(
            serverId: String,
            albumId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) {
            val key = AlbumKey(serverId, albumId)
            albums[key]?.let { albums[key] = it.copy(isStarred = isStarred, starredAtEpochMs = starredAtEpochMs) }
        }

        override suspend fun clearStarredFlags(serverId: String) {
            albums.entries.forEach { (key, entity) ->
                if (key.serverId == serverId && entity.isStarred) {
                    albums[key] = entity.copy(isStarred = false, starredAtEpochMs = null)
                }
            }
        }

        override suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String) {
            albums.entries.forEach { (key, entity) ->
                if (key.serverId == serverId && entity.isStarred && entity.musicFolderId == musicFolderId) {
                    albums[key] = entity.copy(isStarred = false, starredAtEpochMs = null)
                }
            }
        }

        override fun observeStarredCountByServer(serverId: String): Flow<Int> =
            flowOf(albums.values.count { it.serverId == serverId && it.isStarred })

        override fun observeCountByServer(serverId: String, musicFolderId: String?): Flow<Int> =
            flowOf(
                albums.values.count {
                    it.serverId == serverId && (musicFolderId == null || it.musicFolderId == musicFolderId)
                },
            )

        override suspend fun countByServer(serverId: String): Int =
            albums.values.count { it.serverId == serverId }

        override suspend fun deleteByServer(serverId: String) {
            albums.keys.removeAll { it.serverId == serverId }
            artistRefs.removeAll { it.serverId == serverId }
            listEntries.keys.removeAll { it.serverId == serverId }
        }
    }

    private class FakeSubsonicApiClient(
        private val onGetAlbumList2: (
            suspend (ServerId, AlbumListType, Int, Int) -> ImmutableList<Album>
        )? = null,
    ) : SubsonicApiClient {
        var catalog: List<Album> = emptyList()
        var failure: Exception? = null

        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ): OpenSubsonicCapabilities = OpenSubsonicCapabilities()

        override suspend fun ping(server: ServerConfig, secret: String): PingResult = PingResult()

        override suspend fun ping(serverId: ServerId): PingResult = PingResult()

        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> {
            failure?.let { throw it }
            onGetAlbumList2?.let { return it(serverId, type, size, offset) }
            if (offset >= catalog.size) return persistentListOf()
            val end = minOf(offset + size, catalog.size)
            return catalog.subList(offset, end).toImmutableList()
        }

        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs =
            throw UnsupportedOperationException()

        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> =
            persistentListOf()

        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums =
            throw UnsupportedOperationException()

        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> =
            persistentListOf()

        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs =
            throw UnsupportedOperationException()

        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()

        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()

        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()

        override suspend fun getIndexes(
            serverId: ServerId,
            musicFolderId: String?,
            ifModifiedSince: Long?,
        ): IndexesResult = IndexesResult()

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

        override suspend fun getSimilarSongs2(
            serverId: ServerId,
            songId: String,
            count: Int,
        ): ImmutableList<Song> = persistentListOf()

        override suspend fun getRandomSongs(
            serverId: ServerId,
            size: Int,
            genre: String?,
            musicFolderId: String?,
        ): ImmutableList<Song> = persistentListOf()

        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit

        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private companion object {
        const val FOUR_MINUTES_MS: Long = 4 * 60 * 1_000L
        const val FIVE_MINUTES_MS: Long = AlbumRemoteMediator.DEFAULT_CACHE_TIMEOUT_MS
    }
}
