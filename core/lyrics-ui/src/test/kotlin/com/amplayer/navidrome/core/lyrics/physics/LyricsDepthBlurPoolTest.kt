package com.amplayer.navidrome.core.lyrics.physics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsDepthBlurPoolTest {

    @Test
    fun api31PlusPoolQuantizesHalfPixelStepsAcross96SlotsAndCachesInstances() {
        val pool = LyricsDepthBlurPool(sdkInt = 31)
        assertTrue(pool.supportsHardwareBlur)
        assertEquals(96, pool.cachedBlurSlotCount)

        assertNull(pool.blurEffectForRadiusPx(0f))
        assertNull(pool.blurEffectForRadiusPx(0.1f))
        assertNull(pool.blurEffectForDistance(0))
        assertNull(pool.blurEffectForDistance(2, isManualScrolling = true))
        assertNull(pool.blurEffectForSignedDistance(0, density = 3f))
        assertNull(pool.blurEffectForSignedDistance(3, density = 3f, isManualScrolling = true))

        val r3a = pool.blurEffectForRadiusPx(2.8f)
        val r3b = pool.blurEffectForRadiusPx(3.2f)
        val r3Exact = pool.blurEffectForDistance(1)
        val r35 = pool.blurEffectForRadiusPx(3.5f)
        assertNotNull(r3a)
        assertSame(r3a, r3b)
        assertSame(r3a, r3Exact)
        assertNotSame(r3a, r35)

        // Verify 10dp on 4x screen (40px) hits the expanded 96-slot cache cleanly
        val deep4xFirst = pool.blurEffectForSignedDistance(signedDistance = 5, density = 4f)
        val deep4xSecond = pool.blurEffectForRadiusPx(40.0f)
        assertNotNull(deep4xFirst)
        assertSame(deep4xFirst, deep4xSecond)

        val d5 = pool.blurEffectForDistance(5)
        val d9 = pool.blurEffectForDistance(9)
        assertNotNull(d5)
        assertSame(d5, d9)
    }

    @Test
    fun blurPoolPopulatesLazilyAndReleasesOnClearWithSmoothRepopulation() {
        val pool = LyricsDepthBlurPool(sdkInt = 34)
        assertEquals(0, pool.populatedBlurSlotCount)

        val first = pool.blurEffectForSignedDistance(signedDistance = 2, density = 3f)
        assertNotNull(first)
        assertEquals(1, pool.populatedBlurSlotCount)
        assertSame(first, pool.blurEffectForSignedDistance(signedDistance = 2, density = 3f))

        pool.clear()
        assertEquals(0, pool.populatedBlurSlotCount)

        val repopulated = pool.blurEffectForSignedDistance(signedDistance = 2, density = 3f)
        assertNotNull(repopulated)
        assertEquals(1, pool.populatedBlurSlotCount)
        assertNotSame(first, repopulated)
        assertSame(repopulated, pool.blurEffectForSignedDistance(signedDistance = 2, density = 3f))
    }

    @Test
    fun preApi31PoolDisablesHardwareBlurCleanly() {
        val pool = LyricsDepthBlurPool(sdkInt = 30)
        assertFalse(pool.supportsHardwareBlur)
        assertNull(pool.blurEffectForRadiusPx(6f))
        assertNull(pool.blurEffectForDistance(3))
        assertNull(pool.blurEffectForSignedDistance(3, density = 3f))
    }

    @Test
    fun luminanceColorFilterCacheReturnsNullAtFullBrightnessAndReusesSteppedFilters() {
        val pool = LyricsDepthBlurPool(sdkInt = 34)
        assertEquals(0, pool.populatedLuminanceFilterCount)
        assertNull(pool.colorFilterForLuminance(1.0f))
        assertEquals(0, pool.populatedLuminanceFilterCount)

        val idleA = pool.colorFilterForLuminance(LyricsPhysicsMath.IDLE_INACTIVE_LINE_LUMINANCE)
        val idleB = pool.colorFilterForLuminance(0.20f)
        val browse = pool.colorFilterForLuminance(LyricsPhysicsMath.BROWSING_INACTIVE_LINE_LUMINANCE)

        assertNotNull(idleA)
        assertSame(idleA, idleB)
        assertNotNull(browse)
        assertNotSame(idleA, browse)
        assertEquals(2, pool.populatedLuminanceFilterCount)

        pool.clear()
        assertEquals(0, pool.populatedLuminanceFilterCount)
        assertEquals(0, pool.populatedBlurSlotCount)
    }

    @Test
    fun renderBlurPoolCapsAt18PxIn15PxStepsAndSharesCache() {
        val pool = LyricsDepthBlurPool(sdkInt = 34)
        assertNull(pool.blurEffectForRenderRadiusPx(0f))
        assertNull(pool.blurEffectForRenderRadiusPx(0.5f))

        val s15a = pool.blurEffectForRenderRadiusPx(1.4f)
        val s15b = pool.blurEffectForRenderRadiusPx(1.8f)
        val s30 = pool.blurEffectForRenderRadiusPx(3.0f)
        assertNotNull(s15a)
        assertSame(s15a, s15b)
        assertNotSame(s15a, s30)

        // Radii above MAX_RENDER_BLUR_PX (18px) map to the identical capped 18px cached instance
        val cap18 = pool.blurEffectForRenderRadiusPx(18.0f)
        val overCap = pool.blurEffectForRenderRadiusPx(32.0f)
        assertNotNull(cap18)
        assertSame(cap18, overCap)
        assertSame(cap18, pool.blurEffectForRadiusPx(18.0f))
    }
}
