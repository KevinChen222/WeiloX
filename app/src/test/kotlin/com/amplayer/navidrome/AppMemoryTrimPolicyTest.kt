package com.amplayer.navidrome

import android.content.ComponentCallbacks2
import coil3.memory.MemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMemoryTrimPolicyTest {

    @Suppress("DEPRECATION")
    @Test
    fun `planForTrimLevel applies tiered policy across every ComponentCallbacks2 level`() {
        val runningModerate = AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertFalse(runningModerate.shouldHandle)
        assertEquals(CoilMemoryCacheTrimAction.NONE, runningModerate.coilCacheAction)

        val uiHidden = AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(uiHidden.shouldHandle)
        assertEquals(CoilMemoryCacheTrimAction.NONE, uiHidden.coilCacheAction)
        assertTrue(uiHidden.trimArtworkCaches)
        assertTrue(uiHidden.clearAdaptivePrefetch)
        assertTrue(uiHidden.aggressiveDiagnosticsTrim)
        assertFalse(uiHidden.keepActivePlugin)

        val runningLow = AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertTrue(runningLow.shouldHandle)
        assertEquals(CoilMemoryCacheTrimAction.TRIM_TO_HALF, runningLow.coilCacheAction)
        assertTrue(runningLow.trimArtworkCaches)
        assertTrue(runningLow.clearAdaptivePrefetch)
        assertFalse(runningLow.aggressiveDiagnosticsTrim)
        assertTrue(runningLow.keepActivePlugin)

        val background = AppMemoryTrimPolicy.planForTrimLevel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertTrue(background.shouldHandle)
        assertEquals(CoilMemoryCacheTrimAction.TRIM_TO_HALF, background.coilCacheAction)
        assertTrue(background.trimArtworkCaches)
        assertTrue(background.clearAdaptivePrefetch)
        assertTrue(background.aggressiveDiagnosticsTrim)
        assertFalse(background.keepActivePlugin)

        for (criticalLevel in listOf(
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        )) {
            val plan = AppMemoryTrimPolicy.planForTrimLevel(criticalLevel)
            assertTrue("Level $criticalLevel must be handled", plan.shouldHandle)
            assertEquals("Level $criticalLevel must clear Coil cache", CoilMemoryCacheTrimAction.CLEAR, plan.coilCacheAction)
            assertTrue(plan.trimArtworkCaches)
            assertTrue(plan.clearAdaptivePrefetch)
            assertTrue(plan.aggressiveDiagnosticsTrim)
            assertFalse(plan.keepActivePlugin)
        }

        val lowMemory = AppMemoryTrimPolicy.planForLowMemory()
        assertTrue(lowMemory.shouldHandle)
        assertEquals(CoilMemoryCacheTrimAction.CLEAR, lowMemory.coilCacheAction)
        assertTrue(lowMemory.trimArtworkCaches)
        assertTrue(lowMemory.clearAdaptivePrefetch)
        assertTrue(lowMemory.aggressiveDiagnosticsTrim)
        assertFalse(lowMemory.keepActivePlugin)
    }

    @Test
    fun `applyToCoilMemoryCache executes NONE, TRIM_TO_HALF, and CLEAR accurately`() {
        val fakeCache = FakeMemoryCache(initialSize = 10_000L, initialMaxSize = 20_000L)

        AppMemoryTrimPolicy.applyToCoilMemoryCache(fakeCache, CoilMemoryCacheTrimAction.NONE)
        assertNull(fakeCache.lastTrimTarget)
        assertEquals(0, fakeCache.clearCalls)
        assertEquals(10_000L, fakeCache.size)

        AppMemoryTrimPolicy.applyToCoilMemoryCache(fakeCache, CoilMemoryCacheTrimAction.TRIM_TO_HALF)
        assertEquals(5_000L, fakeCache.lastTrimTarget)
        assertEquals(0, fakeCache.clearCalls)
        assertEquals(5_000L, fakeCache.size)

        AppMemoryTrimPolicy.applyToCoilMemoryCache(fakeCache, CoilMemoryCacheTrimAction.CLEAR)
        assertEquals(1, fakeCache.clearCalls)
        assertEquals(0L, fakeCache.size)
    }

    private class FakeMemoryCache(
        initialSize: Long,
        override val initialMaxSize: Long,
    ) : MemoryCache {
        override var size: Long = initialSize
            private set
        override var maxSize: Long = initialMaxSize
        override val keys: Set<MemoryCache.Key> = emptySet()

        var lastTrimTarget: Long? = null
            private set
        var clearCalls: Int = 0
            private set

        override fun get(key: MemoryCache.Key): MemoryCache.Value? = null
        override fun set(key: MemoryCache.Key, value: MemoryCache.Value) = Unit
        override fun remove(key: MemoryCache.Key): Boolean = false

        override fun trimToSize(size: Long) {
            lastTrimTarget = size
            this.size = this.size.coerceAtMost(size)
        }

        override fun clear() {
            clearCalls += 1
            size = 0L
        }
    }
}
