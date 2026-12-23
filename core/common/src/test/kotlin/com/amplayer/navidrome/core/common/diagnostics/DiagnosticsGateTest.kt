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
}
