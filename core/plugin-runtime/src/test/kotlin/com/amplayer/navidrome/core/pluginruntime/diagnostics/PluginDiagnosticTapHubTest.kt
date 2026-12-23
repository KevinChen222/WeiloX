package com.amplayer.navidrome.core.pluginruntime.diagnostics

import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticCorrelationScope
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticTap
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDiagnosticTapHubTest {

    @Test
    fun `store stamps strictly monotonic seq and monotonicNanos on recorded entries`() {
        val epochClock = AtomicLong(1_700_000_000_000L)
        val monoClock = AtomicLong(10_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = null,
            maxEntries = 10,
            clockMs = { epochClock.getAndAdd(100L) },
            asyncPersistence = false,
            monotonicClockNanos = { monoClock.getAndAdd(500L) },
        )

        store.log(PluginLogLevel.INFO, PluginLogCategory.LIFECYCLE, "p1", "e1", "m1")
        store.log(PluginLogLevel.DEBUG, PluginLogCategory.HTTP, "p1", "e2", "m2")
        store.log(PluginLogLevel.WARN, PluginLogCategory.STREAM, "p2", "e3", "m3")

        val entries = store.snapshot()
        assertEquals(listOf(1L, 2L, 3L), entries.map { it.seq })
        assertEquals(listOf(10_000L, 10_500L, 11_000L), entries.map { it.monotonicNanos })
        assertTrue(entries.all { it.requestId == null && it.stepId == null })
    }

    @Test
    fun `evictedCount tracks ring buffer overflow accurately`() {
        val monoClock = AtomicLong(1_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = null,
            maxEntries = 3,
            asyncPersistence = false,
            monotonicClockNanos = { monoClock.getAndAdd(100L) },
        )

        repeat(7) { index ->
            store.log(
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "p1",
                event = "evt_$index",
                message = "msg_$index",
            )
        }

        val window = store.snapshotWindow(sinceMonoNanos = 0L)
        assertEquals(4L, window.evictedCount)
        assertEquals(listOf("evt_4", "evt_5", "evt_6"), window.entries.map { it.event })
        assertEquals(listOf(5L, 6L, 7L), window.entries.map { it.seq })

        val hub = PluginDiagnosticTapHub()
        assertEquals(1L, hub.nextSeq)
        assertEquals(1L, hub.allocateSeq())
        assertEquals(2L, hub.nextSeq)
        assertEquals(0L, hub.recordEvictions(0L))
        assertEquals(0L, hub.recordEvictions(-5L))
        assertEquals(3L, hub.recordEvictions(3L))
        assertEquals(5L, hub.recordEvictions(2L))
        assertEquals(5L, hub.evictedCount)
    }

    @Test
    fun `snapshotWindow filters inclusive monotonic range without losing early logs`() {
        val monoClock = AtomicLong(1_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = null,
            maxEntries = 20,
            asyncPersistence = false,
            monotonicClockNanos = { monoClock.getAndAdd(100L) },
        )

        // Timestamps: 1000, 1100, 1200, 1300, 1400, 1500
        repeat(6) { idx ->
            store.log(PluginLogLevel.INFO, PluginLogCategory.STREAM, "p1", "evt_$idx", "m_$idx")
        }

        // Inclusive bounds [1100, 1400] include both boundary entries.
        val bounded = store.snapshotWindow(sinceMonoNanos = 1_100L, untilMonoNanos = 1_400L, limit = 10)
        assertEquals(listOf("evt_1", "evt_2", "evt_3", "evt_4"), bounded.entries.map { it.event })
        assertEquals(1_100L, bounded.fromMonoNanos)
        assertEquals(1_400L, bounded.toMonoNanos)
        assertEquals(0L, bounded.evictedCount)

        // Limit keeps earliest matching logs starting at sinceMonoNanos so early logs are not lost.
        val capped = store.snapshotWindow(sinceMonoNanos = 1_100L, untilMonoNanos = null, limit = 2)
        assertEquals(listOf("evt_1", "evt_2"), capped.entries.map { it.event })
        assertEquals(1_100L, capped.fromMonoNanos)
        assertEquals(1_200L, capped.toMonoNanos)

        // Empty and inverted windows return empty entries while preserving window bounds.
        val emptyOpen = store.snapshotWindow(sinceMonoNanos = 9_999L, untilMonoNanos = null)
        assertTrue(emptyOpen.entries.isEmpty())
        assertEquals(9_999L, emptyOpen.fromMonoNanos)
        assertNull(emptyOpen.toMonoNanos)

        val inverted = store.snapshotWindow(sinceMonoNanos = 1_400L, untilMonoNanos = 1_100L)
        assertTrue(inverted.entries.isEmpty())
        assertEquals(1_400L, inverted.fromMonoNanos)
        assertEquals(1_100L, inverted.toMonoNanos)

        // Legacy entries without monotonicNanos are skipped safely.
        val hub = PluginDiagnosticTapHub()
        val mixed = listOf(
            PluginDiagnosticLogEntry(1L, PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "legacy", "m", monotonicNanos = null),
            PluginDiagnosticLogEntry(2L, PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "fresh", "m", monotonicNanos = 2_000L, seq = 1L),
        )
        val filtered = hub.snapshotWindow(mixed, sinceMonoNanos = 0L, untilMonoNanos = 3_000L, limit = 10)
        assertEquals(listOf("fresh"), filtered.entries.map { it.event })
    }

    @Test
    fun `live tap delivers entries isolates throwing tap and unsubscribes via handle close`() {
        val monoClock = AtomicLong(5_000L)
        val store = PluginDiagnosticLogStore(
            storageFile = null,
            maxEntries = 10,
            asyncPersistence = false,
            monotonicClockNanos = { monoClock.getAndAdd(10L) },
        )

        val receivedA = CopyOnWriteArrayList<String>()
        val receivedB = CopyOnWriteArrayList<String>()

        val failingHandle = store.registerTap {
            throw IllegalStateException("tap failure must not break logging")
        }
        val handleA = store.registerTap { entry -> receivedA.add("${entry.seq}:${entry.event}") }
        val sharedTap = PluginDiagnosticTap { entry -> receivedB.add(entry.event) }
        val dupHandle1 = store.registerTap(sharedTap)
        val dupHandle2 = store.registerTap(sharedTap)

        store.log(PluginLogLevel.INFO, PluginLogCategory.PLAYBACK, "p1", "e1", "m1")
        assertEquals(listOf("1:e1"), receivedA)
        assertEquals(listOf("e1", "e1"), receivedB)

        // Closing handleA twice is idempotent and stops further delivery to A.
        handleA.close()
        handleA.close()
        // Closing one duplicate handle leaves the second registration active.
        dupHandle1.close()

        store.log(PluginLogLevel.WARN, PluginLogCategory.DRM, "p1", "e2", "m2")
        assertEquals(listOf("1:e1"), receivedA)
        assertEquals(listOf("e1", "e1", "e2"), receivedB)
        assertEquals(listOf("e1", "e2"), store.snapshot().map { it.event })

        dupHandle2.close()
        failingHandle.close()

        store.log(PluginLogLevel.ERROR, PluginLogCategory.SANDBOX, "p1", "e3", "m3")
        assertEquals(listOf("e1", "e1", "e2"), receivedB)
        assertEquals(3, store.entryCount())
    }

    @Test
    fun `correlation scope tags requestId and stepId across nested blocks and coroutines`() = runBlocking {
        val store = PluginDiagnosticLogStore(
            storageFile = null,
            maxEntries = 10,
            asyncPersistence = false,
        )

        PluginDiagnosticCorrelationScope.withCorrelation(
            requestId = "req-1",
            stepId = "step-outer",
        ) {
            store.log(PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "outer_before", "m")
            PluginDiagnosticCorrelationScope.withCorrelation(
                requestId = "req-1",
                stepId = "step-inner",
            ) {
                store.log(PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "inner", "m")
            }
            store.log(PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "outer_after", "m")
        }
        store.log(PluginLogLevel.INFO, PluginLogCategory.HTTP, "p1", "unscoped", "m")

        withContext(
            Dispatchers.Default + PluginDiagnosticCorrelationScope.asContextElement(
                requestId = "req-coro Bearer secretTok999",
                stepId = "step-coro",
            ),
        ) {
            store.log(PluginLogLevel.INFO, PluginLogCategory.STREAM, "p1", "coro_evt", "m")
        }

        val entries = store.snapshot()
        assertEquals("req-1", entries[0].requestId)
        assertEquals("step-outer", entries[0].stepId)
        assertEquals("req-1", entries[1].requestId)
        assertEquals("step-inner", entries[1].stepId)
        assertEquals("req-1", entries[2].requestId)
        assertEquals("step-outer", entries[2].stepId)
        assertNull(entries[3].requestId)
        assertNull(entries[3].stepId)
        assertEquals("step-coro", entries[4].stepId)
        assertFalse(entries[4].requestId.orEmpty().contains("secretTok999"))
        assertNull(PluginDiagnosticCorrelationScope.current())
    }

    @Test
    fun `noop logger default tap and window methods are safe no-ops`() {
        val handle = NoOpPluginDiagnosticLogger.registerTap { }
        handle.close()
        val window = NoOpPluginDiagnosticLogger.snapshotWindow(sinceMonoNanos = 123L, untilMonoNanos = 456L)
        assertTrue(window.entries.isEmpty())
        assertEquals(0L, window.evictedCount)
        assertEquals(123L, window.fromMonoNanos)
        assertEquals(456L, window.toMonoNanos)
    }
}
