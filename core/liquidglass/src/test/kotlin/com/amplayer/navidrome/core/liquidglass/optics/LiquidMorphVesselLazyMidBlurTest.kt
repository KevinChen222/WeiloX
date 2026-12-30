package com.amplayer.navidrome.core.liquidglass.optics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMorphVesselLazyMidBlurTest {

    @Test
    fun `shouldBakeMorphVesselMidBlur skips mid-blur on mount when lens is inactive and bakes lazily once when active`() {
        // Initial mount with lens inactive (fast morph / dynamic tall-card) -> 0 mid-blur bakes
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = false, hasBakedMidBlur = false))

        // No blur configured -> never bakes mid-blur even when lens is active
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = false, lensActive = true, hasBakedMidBlur = false))

        // First active lens frame -> bakes mid-blur on demand
        assertTrue(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = false))

        // Subsequent active lens frames -> already baked, 0 rebakes
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = true))
    }

    @Test
    fun `lazy mid-blur lifecycle only bakes once per epoch when lens actually activates`() {
        var hasBakedMidBlur = false
        var midBakeCount = 0

        // 1. Mount + 10 fast morph frames with lens inactive: 0 mid-bakes
        repeat(10) {
            if (shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = false, hasBakedMidBlur = hasBakedMidBlur)) {
                midBakeCount++
                hasBakedMidBlur = true
            }
        }
        assertEquals(0, midBakeCount)

        // 2. Drag activates lens for 10 frames: exactly 1 lazy mid-bake
        repeat(10) {
            if (shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = hasBakedMidBlur)) {
                midBakeCount++
                hasBakedMidBlur = true
            }
        }
        assertEquals(1, midBakeCount)

        // 3. Release and re-grab within same Layer-0 epoch: still 1 mid-bake (cached)
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = false, hasBakedMidBlur = hasBakedMidBlur))
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = hasBakedMidBlur))
        assertEquals(1, midBakeCount)

        // 4. Layer-0 epoch bump resets hasBakedMidBlur = false; stays 0 while lens inactive, bakes once when lens activates
        hasBakedMidBlur = false
        assertFalse(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = false, hasBakedMidBlur = hasBakedMidBlur))
        assertTrue(shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = hasBakedMidBlur))
    }

    @Test
    fun `lazy layer allocation reserves only 4 base layers for dynamic tall-card mode and allocates 4 lens layers on demand`() {
        assertEquals(4, MORPH_VESSEL_BASE_LAYER_COUNT)
        assertEquals(4, MORPH_VESSEL_LENS_LAYER_COUNT)

        // Dynamic tall-card mode or inactive lens: only the 4 base layers are allocated
        assertFalse(shouldAllocateMorphVesselLensLayers(lensActive = false, hasLensFrame = false))
        assertFalse(shouldAllocateMorphVesselLensLayers(lensActive = false, hasLensFrame = true))
        assertFalse(shouldAllocateMorphVesselLensLayers(lensActive = true, hasLensFrame = false))
        assertEquals(4, resolveMorphVesselRequiredLayerCount(lensActive = false, hasLensFrame = false))
        assertEquals(4, resolveMorphVesselRequiredLayerCount(lensActive = false, hasLensFrame = true))
        assertEquals(4, resolveMorphVesselRequiredLayerCount(lensActive = true, hasLensFrame = false))

        // Active refraction lens with valid lens frame: lazily creates the remaining 4 layers (8 total)
        assertTrue(shouldAllocateMorphVesselLensLayers(lensActive = true, hasLensFrame = true))
        assertEquals(8, resolveMorphVesselRequiredLayerCount(lensActive = true, hasLensFrame = true))
    }
}
