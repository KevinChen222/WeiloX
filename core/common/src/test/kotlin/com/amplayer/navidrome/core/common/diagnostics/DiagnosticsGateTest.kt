package com.amplayer.navidrome.core.common.diagnostics

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DiagnosticsGateTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `default gate mask is zero and inactive`() {
        assertEquals(0L, DiagnosticsGate.activeMask)
        assertFalse(DiagnosticsGate.isAnyActive())
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_UI_STATE))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_NONE))
    }

    @Test
    fun `enable disable setMask and reset update bitmask cleanly`() {
        val afterEnable = DiagnosticsGate.enable(DiagnosticsGate.BIT_UI_STATE or DiagnosticsGate.BIT_PLAYBACK)
        assertEquals(DiagnosticsGate.BIT_UI_STATE or DiagnosticsGate.BIT_PLAYBACK, afterEnable)
        assertTrue(DiagnosticsGate.isAnyActive())
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_UI_STATE))
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK))
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_UI_STATE or DiagnosticsGate.BIT_PLAYBACK))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_NETWORK))

        DiagnosticsGate.disable(DiagnosticsGate.BIT_UI_STATE)
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_UI_STATE))
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK))

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_ALL)
        assertEquals(DiagnosticsGate.BIT_ALL, DiagnosticsGate.activeMask)
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_AUTOMATION_IPC))

        DiagnosticsGate.reset()
        assertEquals(0L, DiagnosticsGate.activeMask)
        assertFalse(DiagnosticsGate.isAnyActive())
    }

    @Test
    fun `diagnostics source reflects gate bit state`() {
        val source = object : DiagnosticsSource {
            override val descriptor = DiagnosticsSourceDescriptor(
                id = "playback.state",
                domain = "playback",
                gateBit = DiagnosticsGate.BIT_PLAYBACK,
                summary = "Playback diagnostics",
            )

            override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String = "{}"
        }

        assertFalse(source.isActive())
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        assertTrue(source.isActive())
        DiagnosticsGate.disable(DiagnosticsGate.BIT_PLAYBACK)
        assertFalse(source.isActive())
    }

    @Test
    fun `correlation context propagates through coroutines`() = runTest {
        assertNull(coroutineContext.diagnosticsCorrelation())
        val expected = DiagnosticsCorrelationContext(requestId = "req-42", correlationId = "corr-42")
        withContext(expected) {
            assertEquals(expected, coroutineContext.diagnosticsCorrelation())
        }
        assertNull(coroutineContext.diagnosticsCorrelation())
    }

    @Test
    fun `selective high bits are single-bit non-overlapping and isolated`() {
        val allBits = listOf(
            DiagnosticsGate.BIT_UI_STATE,
            DiagnosticsGate.BIT_NAVIGATION,
            DiagnosticsGate.BIT_VISUAL_CAPTURE,
            DiagnosticsGate.BIT_PLAYBACK,
            DiagnosticsGate.BIT_NETWORK,
            DiagnosticsGate.BIT_PLUGIN_SANDBOX,
            DiagnosticsGate.BIT_RENDER_METRICS,
            DiagnosticsGate.BIT_AUTOMATION_IPC,
            DiagnosticsGate.BIT_ARTWORK_COVER,
            DiagnosticsGate.BIT_ARTWORK_FLUID,
            DiagnosticsGate.BIT_GLASS_BACKDROP,
            DiagnosticsGate.BIT_GESTURE_NAV,
            DiagnosticsGate.BIT_PERF_RUNTIME,
        )

        var union = 0L
        for (bit in allBits) {
            assertEquals("Expected single bit for $bit", 1, java.lang.Long.bitCount(bit))
            assertEquals("Expected disjoint bit for $bit", 0L, union and bit)
            union = union or bit
        }
        assertEquals(DiagnosticsGate.BIT_ALL, union)

        DiagnosticsGate.enable(DiagnosticsGate.BIT_ARTWORK_COVER)
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GESTURE_NAV))
        assertFalse(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PERF_RUNTIME))

        DiagnosticsGate.setMask(DiagnosticsGate.BIT_ALL)
        for (bit in allBits) {
            assertTrue("Expected BIT_ALL to include $bit", DiagnosticsGate.isEnabled(bit))
        }
    }
}
