package com.amplayer.navidrome.core.liquidglass.optics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropLuminanceSamplerLeaseTest {

    private class FakeBitmap(val id: Int) {
        var recycleCount: Int = 0
            private set

        val isRecycled: Boolean
            get() = recycleCount > 0

        fun recycle() {
            recycleCount += 1
        }
    }

    private fun createPool(onDrained: () -> Unit = {}): Pair<PixelCopyBitmapLeasePool<FakeBitmap>, MutableList<FakeBitmap>> {
        val created = mutableListOf<FakeBitmap>()
        val pool = PixelCopyBitmapLeasePool(
            createBitmap = {
                FakeBitmap(created.size + 1).also { created += it }
            },
            isRecycled = { it.isRecycled },
            recycleBitmap = { it.recycle() },
            onAllDrainedAfterRelease = onDrained,
        )
        return pool to created
    }

    @Test
    fun `normal acquire and complete reuses the same pooled bitmap slot`() {
        val (pool, created) = createPool()

        val first = pool.acquire()
        assertNotNull(first)
        assertEquals(1, pool.activeLeaseCount())
        assertEquals(1, created.size)

        val readValue = pool.withBitmapIfValid(first!!) { it.id }
        assertEquals(1, readValue)

        first.complete()
        assertEquals(0, pool.activeLeaseCount())
        assertTrue(pool.hasIdleBitmap())
        assertFalse(first.bitmap.isRecycled)

        val second = pool.acquire()
        assertNotNull(second)
        assertSame(first.bitmap, second!!.bitmap)
        assertEquals(1, created.size)
        second.complete()
    }

    @Test
    fun `cancel and re-sample allocates distinct bitmap and late callback recycles superseded bitmap only`() {
        val (pool, created) = createPool()

        // First request starts; caller coroutine cancels before PixelCopy callback arrives.
        val first = pool.acquire()!!
        // Second request starts while first PixelCopy is still in-flight.
        val second = pool.acquire()!!

        assertEquals(2, created.size)
        assertNotSame(first.bitmap, second.bitmap)
        assertEquals(2, pool.activeLeaseCount())

        // Late callback #1 finishes while #2 is still active -> #1 is recycled, #2 untouched.
        first.complete()
        assertEquals(1, first.bitmap.recycleCount)
        assertFalse(second.bitmap.isRecycled)
        assertEquals(1, pool.activeLeaseCount())

        // Callback #2 finishes -> returned cleanly to idle slot.
        second.complete()
        assertEquals(0, second.bitmap.recycleCount)
        assertTrue(pool.hasIdleBitmap())
        assertEquals(0, pool.activeLeaseCount())
    }

    @Test
    fun `release while in-flight defers bitmap recycle and thread drain until late callback completes`() {
        var drainedCount = 0
        val (pool, _) = createPool(onDrained = { drainedCount += 1 })

        val inFlight = pool.acquire()!!
        pool.release()

        // Must NOT recycle or drain while PixelCopy callback is still in flight.
        assertFalse(inFlight.bitmap.isRecycled)
        assertEquals(0, drainedCount)
        assertNull(pool.acquire())
        assertNull(pool.withBitmapIfValid(inFlight) { it.id })

        // Late callback arrives -> recycles exactly once and notifies drain once.
        inFlight.complete()
        assertEquals(1, inFlight.bitmap.recycleCount)
        assertEquals(1, drainedCount)

        // Calling complete() or release() again must never double-recycle or double-drain.
        inFlight.complete()
        pool.release()
        assertEquals(1, inFlight.bitmap.recycleCount)
        assertEquals(1, drainedCount)
    }

    @Test
    fun `synchronous PixelCopy request failure releases occupancy immediately for reuse and clean teardown`() {
        var drainedCount = 0
        val (pool, created) = createPool(onDrained = { drainedCount += 1 })

        val failedLease = pool.acquire()!!
        // Simulate PixelCopy.request throwing synchronously before registering a callback.
        failedLease.complete()

        assertEquals(0, pool.activeLeaseCount())
        assertTrue(pool.hasIdleBitmap())
        assertFalse(failedLease.bitmap.isRecycled)

        // Subsequent acquire reuses the same bitmap without allocating a new one.
        val reused = pool.acquire()!!
        assertSame(failedLease.bitmap, reused.bitmap)
        assertEquals(1, created.size)
        reused.complete()

        // Teardown recycles idle bitmap immediately and notifies drain once.
        pool.release()
        assertEquals(1, reused.bitmap.recycleCount)
        assertEquals(1, drainedCount)
    }
}
