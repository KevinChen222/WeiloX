package com.amplayer.navidrome.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalScanCacheTest {
    @Test
    fun `worker count stays bounded even while reads suspend and results keep input order`() = runTest {
        val workers = LocalScanWorkers(StandardTestDispatcher(testScheduler))
        val cache = LocalScanCache<Int, Int>()
        var active = 0
        var peak = 0
        val finished = mutableListOf<Int>()
        val batch = cache.refresh((0..19).map { input(it.toString(), it) }, workers) { index ->
            active++
            peak = maxOf(peak, active)
            delay(if (index == 0) 100 else 1)
            active--
            finished += index
            index * 2
        }

        assertEquals(LOCAL_SCAN_PARALLELISM, peak)
        assertEquals(0, active)
        assertEquals((0..19).map { it * 2 }, batch.values)
        assertTrue(finished.first() != 0)
        assertTrue(batch.reusable)
    }

    @Test
    fun `changed stamps reload and entries removed from a scan are evicted`() = runTest {
        val workers = LocalScanWorkers(StandardTestDispatcher(testScheduler))
        val cache = LocalScanCache<Int, String>()
        cache.refresh(listOf(input("a", 1), input("b", 1), input("c", 1)), workers) { "original $it" }
        val updated = cache.refresh(listOf(input("c", 1), input("b", 2)), workers) {
            assertEquals(1, it)
            "updated"
        }
        assertEquals(listOf("original 2", "updated"), updated.values)
        val restored = cache.refresh(listOf(input("a", 1), input("b", 2)), workers) {
            assertEquals(0, it)
            "restored"
        }
        assertEquals(listOf("restored", "updated"), restored.values)
    }

    @Test
    fun `unknown stamps and unreadable files are retried`() = runTest {
        val workers = LocalScanWorkers(StandardTestDispatcher(testScheduler))
        val cache = LocalScanCache<Int, String>()
        val inputs = listOf(input("unknown", null), input("unreadable", 1), input("good", 1))
        val first = cache.refresh(inputs, workers) { if (it == 1) null else "original $it" }
        assertFalse(first.reusable)
        val next = cache.refresh(inputs, workers) {
            assertTrue(it < 2)
            "fresh $it"
        }
        assertEquals(listOf("fresh 0", "fresh 1", "original 2"), next.values)
        assertFalse(next.reusable)
    }

    @Test
    fun `cancelled worker cancels siblings and preserves previous cache`() = runTest {
        val workers = LocalScanWorkers(StandardTestDispatcher(testScheduler))
        val cache = LocalScanCache<Int, Int>()
        val original = (0..5).map { input(it.toString(), 1) }
        cache.refresh(original, workers) { it }
        var siblingsCancelled = 0
        val failure = runCatching {
            cache.refresh(original.map { it.copy(stamp = 2) }, workers) { index ->
                when (index) {
                    0 -> index
                    1 -> {
                        delay(1)
                        throw CancellationException("cancelled read")
                    }
                    else -> try {
                        awaitCancellation()
                    } finally {
                        siblingsCancelled++
                    }
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(LOCAL_SCAN_PARALLELISM - 1, siblingsCancelled)
        assertEquals((0..5).toList(), cache.refresh(original, workers) { error("cache replaced") }.values)
    }

    private fun input(key: String, stamp: Int?) = LocalScanCache.Input(key, stamp)
}
