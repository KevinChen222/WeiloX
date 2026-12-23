package com.amplayer.navidrome.core.liquidglass.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LiquidGlassDiagnosticsBridgeTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        LiquidGlassDiagnosticsBridge.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        LiquidGlassDiagnosticsBridge.reset()
    }

    @Test
    fun `recording is a no-op when gate is zero or unrelated bit is enabled`() {
        LiquidGlassDiagnosticsBridge.recordLayer0Draw("main-backdrop", 5L, nowMonoNanos = 100L)
        LiquidGlassDiagnosticsBridge.recordFreezeState("main-backdrop", isFrozen = true, nowMonoNanos = 200L)
        LiquidGlassDiagnosticsBridge.recordSharedBake("main-backdrop", 5L, blurRadiusPx = 24f, samplingScale = 0.5f, nowMonoNanos = 300L)
        LiquidGlassDiagnosticsBridge.recordLuminanceSample("main-backdrop", "scroll_settle", "dark_backdrop", nowMonoNanos = 400L)

        DiagnosticsGate.enable(DiagnosticsGate.BIT_RENDER_METRICS or DiagnosticsGate.BIT_ARTWORK_FLUID)
        LiquidGlassDiagnosticsBridge.recordLayer0Draw("top-bar", 9L, nowMonoNanos = 500L)

        val snap = LiquidGlassDiagnosticsBridge.snapshot()
        assertTrue(snap.backdrops.isEmpty())
        assertEquals(0L, snap.totalFreezeCount)
        assertEquals(0L, snap.updatedMonoNanos)
    }

    @Test
    fun `tracks per-backdrop epochs freeze durations blur params and luminance when enabled`() {
        DiagnosticsGate.enable(DiagnosticsGate.BIT_GLASS_BACKDROP)

        val mainId = "backdrop-main"
        val topId = "backdrop-top"

        LiquidGlassDiagnosticsBridge.recordLayer0Draw(mainId, layer0DrawEpoch = 11L, nowMonoNanos = 10_000_000L)
        LiquidGlassDiagnosticsBridge.recordSharedBake(
            backdropId = mainId,
            lastBakedDrawEpoch = 11L,
            blurRadiusPx = 28f,
            samplingScale = 1f,
            nowMonoNanos = 12_000_000L,
        )
        LiquidGlassDiagnosticsBridge.recordFreezeState(mainId, isFrozen = true, nowMonoNanos = 20_000_000L)
        LiquidGlassDiagnosticsBridge.recordFreezeState(mainId, isFrozen = true, nowMonoNanos = 25_000_000L)
        LiquidGlassDiagnosticsBridge.recordFreezeState(mainId, isFrozen = false, nowMonoNanos = 65_000_000L)
        LiquidGlassDiagnosticsBridge.recordLuminanceSample(
            backdropId = mainId,
            luminanceTrigger = "scroll_settle",
            luminanceTone = "light_backdrop",
            nowMonoNanos = 70_000_000L,
        )
        LiquidGlassDiagnosticsBridge.recordLayer0Draw(topId, layer0DrawEpoch = 3L, nowMonoNanos = 75_000_000L)

        val snap = LiquidGlassDiagnosticsBridge.snapshot()
        assertEquals(2, snap.backdrops.size)
        assertEquals(1L, snap.totalFreezeCount)
        assertEquals(75_000_000L, snap.updatedMonoNanos)

        val main = snap.backdrops[mainId]
        assertNotNull(main)
        assertEquals(11L, main!!.layer0DrawEpoch)
        assertEquals(11L, main.lastBakedDrawEpoch)
        assertFalse(main.isFrozen)
        assertEquals(1L, main.freezeCount)
        assertEquals(45L, main.lastFreezeDurationMs)
        assertEquals(28f, main.blurRadiusPx, 1e-6f)
        assertEquals(1f, main.samplingScale, 1e-6f)
        assertEquals("scroll_settle", main.luminanceTrigger)
        assertEquals("light_backdrop", main.luminanceTone)

        val top = snap.backdrops[topId]
        assertNotNull(top)
        assertEquals(3L, top!!.layer0DrawEpoch)
        assertEquals(0L, top.freezeCount)

        LiquidGlassDiagnosticsBridge.reset()
        assertTrue(LiquidGlassDiagnosticsBridge.snapshot().backdrops.isEmpty())
    }
}
