package com.amplayer.navidrome.core.database.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FreshRequestCacheTest {
    @Test
    fun `refreshes once per key until the successful completion expires`() = runTest {
        val cache = FreshRequestCache<String, Int>(ttlMs = 100, clockMs = { testScheduler.currentTime })
        val release = CompletableDeferred<Unit>()
        var requests = 0
        val first = async { cache.load("server-a/folder-a") { release.await(); ++requests } }
        val second = async { cache.load("server-a/folder-a") { ++requests } }
        runCurrent()
        assertFalse(second.isCompleted)
        release.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(1, second.await())
        assertEquals(2, cache.load("server-a/folder-b") { ++requests })
        testScheduler.advanceTimeBy(99)
        assertEquals(1, cache.load("server-a/folder-a") { ++requests })
        testScheduler.advanceTimeBy(1)
        assertEquals(3, cache.load("server-a/folder-a") { ++requests })
    }

    @Test
    fun `cancelled load releases its key only after cleanup and earns no freshness`() = runTest {
        val cache = FreshRequestCache<String, Int>(ttlMs = 100)
        val allowCleanup = CompletableDeferred<Unit>()
        val owner = launch {
            cache.load("same") {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { allowCleanup.await() }
                }
            }
        }
        runCurrent()
        owner.cancel()
        val next = async { cache.load("same") { 2 } }
        runCurrent()
        assertFalse(next.isCompleted)
        allowCleanup.complete(Unit)
        assertEquals(2, next.await())
        assertEquals(2, cache.load("same") { error("fresh success expected") })
    }

    @Test
    fun `queue drain rejects older snapshot and concurrent reconciliation shares replacement`() = runTest {
        val cache = FreshRequestCache<String, Int>(ttlMs = 100)
        val releaseSnapshot = CompletableDeferred<Unit>()
        var committedSnapshot = 0
        val home = async {
            cache.loadChecked("server/folder") { isCurrent ->
                releaseSnapshot.await()
                if (isCurrent()) committedSnapshot = 1
                1
            }
        }
        runCurrent()
        cache.invalidateInFlight("server/folder")
        val queue = async {
            cache.load("server/folder") { 2.also { committedSnapshot = it } }
        }
        runCurrent()
        assertFalse(queue.isCompleted)
        assertEquals(0, committedSnapshot)
        releaseSnapshot.complete(Unit)
        assertEquals(1, home.await())
        assertEquals(2, queue.await())
        assertEquals(2, cache.load("server/folder") { error("home should reuse the reconciled snapshot") })
        assertEquals(2, committedSnapshot)
    }

    @Test
    fun `validation failure and an invalidated in flight result earn no freshness`() = runTest {
        val cache = FreshRequestCache<String, Int>(ttlMs = 100)
        assertTrue(runCatching { cache.load("same") { check(false); 1 } }.isFailure)
        val allowCommit = CompletableDeferred<Unit>()
        val first = async { cache.load("same") { allowCommit.await(); 2 } }
        runCurrent()
        cache.invalidate { it == "same" }
        allowCommit.complete(Unit)
        assertEquals(2, first.await())
        assertEquals(3, cache.load("same") { 3 })
    }
}
