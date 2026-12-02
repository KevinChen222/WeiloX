package com.amplayer.navidrome.core.database.search

import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SearchCoordinatorTest {

    private val serverId = ServerId("srv-1")

    private fun song(id: String, title: String) = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Test Artist",
    )

    @Test
    fun `debounces rapid typing within 300ms and only executes final query`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 300L)
        val queries = MutableSharedFlow<String>(extraBufferCapacity = 10)
        val onlineCalls = mutableListOf<String>()
        val emitted = mutableListOf<SearchUiResult>()

        val job = launch {
            coordinator.search(
                queryFlow = queries,
                offlineOnly = false,
                onlineSearch = { query ->
                    onlineCalls += query
                    SearchResults(songs = persistentListOf(song("s1", "Result for $query")))
                },
                offlineSearch = { SearchResults() },
            ).collect { emitted += it }
        }

        queries.tryEmit("p")
        advanceTimeBy(100)
        queries.tryEmit("pi")
        advanceTimeBy(100)
        queries.tryEmit("pink")
        advanceTimeBy(299)
        assertTrue("No search should fire before 300ms debounce", onlineCalls.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("pink"), onlineCalls)
        assertEquals(SearchSource.ONLINE_SUBSONIC, emitted.last().source)
        assertFalse(emitted.last().isLoading)
        assertEquals("Result for pink", emitted.last().results.songs.single().title)

        job.cancel()
    }

    @Test
    fun `flatMapLatest cancels slow stale online request so newer result is never overwritten`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 300L)
        val queries = MutableSharedFlow<String>(extraBufferCapacity = 10)
        val emitted = mutableListOf<SearchUiResult>()
        var staleCompleted = false

        val job = launch {
            coordinator.search(
                queryFlow = queries,
                offlineOnly = false,
                onlineSearch = { query ->
                    if (query == "slow") {
                        delay(2_000)
                        staleCompleted = true
                        SearchResults(songs = persistentListOf(song("old", "Stale Slow Result")))
                    } else {
                        delay(50)
                        SearchResults(songs = persistentListOf(song("new", "Fresh Fast Result")))
                    }
                },
                offlineSearch = { SearchResults() },
            ).collect { emitted += it }
        }

        queries.tryEmit("slow")
        advanceTimeBy(350) // debounce elapsed, "slow" is now in-flight
        queries.tryEmit("fast")
        advanceTimeBy(300) // debounce elapsed for "fast", "slow" gets cancelled
        advanceUntilIdle()

        assertFalse("Stale request should have been cancelled", staleCompleted)
        val finalResult = emitted.last()
        assertEquals("fast", finalResult.query)
        assertEquals("Fresh Fast Result", finalResult.results.songs.single().title)
        assertEquals(SearchSource.ONLINE_SUBSONIC, finalResult.source)
        assertFalse(finalResult.isLoading)

        job.cancel()
    }

    @Test
    fun `falls back seamlessly to offline FTS when online search throws network error`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 300L)
        val queries = MutableStateFlow("宇多田")
        val emitted = mutableListOf<SearchUiResult>()

        val job = launch {
            coordinator.search(
                queryFlow = queries,
                offlineOnly = false,
                onlineSearch = { throw IOException("Unable to resolve host") },
                offlineSearch = { q ->
                    SearchResults(songs = persistentListOf(song("fts-1", "Offline $q")))
                },
            ).collect { emitted += it }
        }

        advanceUntilIdle()

        val finalResult = emitted.last()
        assertEquals("宇多田", finalResult.query)
        assertEquals(SearchSource.OFFLINE_FTS, finalResult.source)
        assertFalse(finalResult.isLoading)
        assertNotNull(finalResult.errorMessage)
        assertEquals("Offline 宇多田", finalResult.results.songs.single().title)

        job.cancel()
    }

    @Test
    fun `falls back seamlessly to offline FTS when online search times out`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 300L, onlineTimeoutMs = 500L)
        val queries = MutableStateFlow("timeout-query")
        val emitted = mutableListOf<SearchUiResult>()

        val job = launch {
            coordinator.search(
                queryFlow = queries,
                offlineOnly = false,
                onlineSearch = {
                    delay(5_000)
                    SearchResults(songs = persistentListOf(song("late", "Too Late")))
                },
                offlineSearch = {
                    SearchResults(songs = persistentListOf(song("local", "Local Fallback")))
                },
            ).collect { emitted += it }
        }

        advanceUntilIdle()

        val finalResult = emitted.last()
        assertEquals(SearchSource.OFFLINE_FTS, finalResult.source)
        assertFalse(finalResult.isLoading)
        assertEquals("Local Fallback", finalResult.results.songs.single().title)

        job.cancel()
    }

    @Test
    fun `normalized query reuses a successful empty response within server and folder only`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 0, ttlMs = 100, clockMs = { testScheduler.currentTime })
        var requests = 0
        var persisted = 0
        suspend fun search(server: ServerId, folder: String, query: String) = coordinator.search(
            queryFlow = flowOf(query),
            offlineOnly = false,
            onlineSearch = { requests++; SearchResults() },
            offlineSearch = { error("Unexpected offline search") },
            onOnlineResultsPersisted = { persisted++ },
            scope = SearchCoordinator.Scope(server, folder),
        ).first { !it.isLoading }

        search(serverId, "folder-a", "   pink ")
        assertEquals("pink", search(serverId, "folder-a", "pink").query)
        assertEquals(1, requests)
        search(serverId, "folder-b", "pink")
        search(ServerId("other"), "folder-a", "pink")
        assertEquals(3, requests)
        testScheduler.advanceTimeBy(100)
        search(serverId, "folder-a", "pink")
        coordinator.invalidate(serverId)
        search(serverId, "folder-a", "pink")
        assertEquals(5, requests)
        assertEquals(requests, persisted)
    }

    @Test
    fun `offline fallback and failed persistence are retried on reentry`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 0)
        var requests = 0
        var persistenceAttempts = 0
        suspend fun search() = coordinator.search(
            queryFlow = flowOf("pink"),
            offlineOnly = false,
            onlineSearch = {
                if (++requests == 1) throw IOException("network unavailable")
                SearchResults()
            },
            offlineSearch = { SearchResults() },
            onOnlineResultsPersisted = {
                if (++persistenceAttempts == 1) throw IOException("storage unavailable")
            },
        ).first { !it.isLoading }

        assertEquals(SearchSource.OFFLINE_FTS, search().source)
        assertEquals(SearchSource.ONLINE_SUBSONIC, search().source)
        assertEquals(SearchSource.ONLINE_SUBSONIC, search().source)
        assertEquals(SearchSource.ONLINE_SUBSONIC, search().source)
        assertEquals(3, requests)
        assertEquals(2, persistenceAttempts)
    }

    @Test
    fun `offlineOnly bypasses online search completely`() = runTest {
        val coordinator = SearchCoordinator(debounceMs = 300L)
        val queries = MutableStateFlow("offline")
        var onlineInvoked = false
        val emitted = mutableListOf<SearchUiResult>()

        val job = launch {
            coordinator.search(
                queryFlow = queries,
                offlineOnly = true,
                onlineSearch = {
                    onlineInvoked = true
                    SearchResults()
                },
                offlineSearch = {
                    SearchResults(songs = persistentListOf(song("off-1", "Cached Track")))
                },
            ).collect { emitted += it }
        }

        advanceUntilIdle()

        assertFalse(onlineInvoked)
        val finalResult = emitted.last()
        assertEquals(SearchSource.OFFLINE_FTS, finalResult.source)
        assertNull(finalResult.errorMessage)
        assertEquals("Cached Track", finalResult.results.songs.single().title)

        job.cancel()
    }
}
