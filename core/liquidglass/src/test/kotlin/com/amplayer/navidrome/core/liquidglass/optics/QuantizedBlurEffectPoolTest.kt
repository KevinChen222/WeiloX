package com.amplayer.navidrome.core.liquidglass.optics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuantizedBlurEffectPoolTest {

    @Test
    fun quantizeBlurRadiusPx_clearsBelowThresholdAndQuantizesInSteps() {
        assertEquals(0f, quantizeBlurRadiusPx(0f, 40f), 0.001f)
        assertEquals(0f, quantizeBlurRadiusPx(0.004f, 40f), 0.001f)
        assertEquals(0f, quantizeBlurRadiusPx(Float.NaN, 40f), 0.001f)
        assertEquals(0f, quantizeBlurRadiusPx(0.5f, 0f), 0.001f)

        val mid = quantizeBlurRadiusPx(0.5f, 40f, stepPx = 2f)
        assertEquals(20f, mid, 0.001f)

        val oddStep = quantizeBlurRadiusPx(0.51f, 40f, stepPx = 4f)
        assertEquals(20f, oddStep, 0.001f)

        val full = quantizeBlurRadiusPx(1.5f, 40f, stepPx = 2f)
        assertEquals(40f, full, 0.001f)
    }

    @Test
    fun pool_returnsNullBelowApi31OrAtZeroProgress() {
        val pool = QuantizedBlurEffectPool(maxEntries = 8, stepPx = 2f)
        assertNull(pool.getOrNull(fraction = 0.8f, maxBlurPx = 32f, sdkInt = 30))
        assertNull(pool.getOrNull(fraction = 0f, maxBlurPx = 32f, sdkInt = 33))
        assertNull(pool.getOrNullForRadiusPx(radiusPx = 12f, sdkInt = 30))
        assertNull(pool.getOrNullForRadiusPx(radiusPx = 0.2f, minRadiusPx = 0.5f, sdkInt = 33))
        assertNull(pool.getOrNullForRadiusPx(radiusPx = Float.NaN, sdkInt = 33))
        assertEquals(0, pool.size)
        pool.clear()
        assertTrue(pool.size == 0)
    }
}
