package com.amplayer.navidrome.core.liquidglass.tokens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassTierTest {

    @Test
    fun `default tier is Clear Ultra Liquid Glass while Balanced Haze and legacy Feather Static stay tinted`() {
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.Default)

        assertEquals(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.BALANCED_HAZE.normalizedMode())
        assertEquals(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.FEATHER_STATIC.normalizedMode())
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.ULTRA_LIQUID_GLASS.normalizedMode())

        assertTrue(LiquidGlassTier.BALANCED_HAZE.isTintedStyle())
        assertTrue(LiquidGlassTier.FEATHER_STATIC.isTintedStyle())
        assertFalse(LiquidGlassTier.ULTRA_LIQUID_GLASS.isTintedStyle())
    }

    @Test
    fun `fromPersistedName maps known, legacy, and unknown persisted names safely`() {
        assertEquals(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.fromPersistedName("BALANCED_HAZE"))
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.fromPersistedName("ULTRA_LIQUID_GLASS"))
        assertEquals(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.fromPersistedName("FEATHER_STATIC"))
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.fromPersistedName("LEGACY_FROSTED"))
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.fromPersistedName(""))
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.fromPersistedName(null))
    }

    @Test
    fun `LiquidGlassTier preserves serialized enum names for settings and backup compatibility`() {
        assertEquals(LiquidGlassTier.BALANCED_HAZE, LiquidGlassTier.valueOf("BALANCED_HAZE"))
        assertEquals(LiquidGlassTier.ULTRA_LIQUID_GLASS, LiquidGlassTier.valueOf("ULTRA_LIQUID_GLASS"))
        assertEquals(LiquidGlassTier.FEATHER_STATIC, LiquidGlassTier.valueOf("FEATHER_STATIC"))
    }

    @Test
    fun `resolveGlassEngine activates live backdrop on API 33+ with backdrop and blur enabled`() {
        assertEquals(
            ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            resolveGlassEngine(
                tier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
                sdkInt = 35,
                blurEnabled = true,
                hasBackdrop = true,
            ),
        )
        assertEquals(
            ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            resolveGlassEngine(
                tier = LiquidGlassTier.BALANCED_HAZE,
                sdkInt = 33,
                blurEnabled = true,
                hasBackdrop = true,
            ),
        )
        assertEquals(
            ResolvedGlassEngine.FEATHER_STATIC,
            resolveGlassEngine(
                tier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
                sdkInt = 32,
                blurEnabled = true,
                hasBackdrop = true,
            ),
        )
        assertEquals(
            ResolvedGlassEngine.FEATHER_STATIC,
            resolveGlassEngine(
                tier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
                sdkInt = 35,
                blurEnabled = true,
                hasBackdrop = false,
            ),
        )
        assertEquals(
            ResolvedGlassEngine.FEATHER_STATIC,
            resolveGlassEngine(
                tier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
                sdkInt = 35,
                blurEnabled = false,
                hasBackdrop = true,
            ),
        )
    }

    @Test
    fun `effectiveLiquidStiffness scales quadratically with motionTimeScale and guards invalid inputs`() {
        assertEquals(300f, effectiveLiquidStiffness(300f, motionTimeScale = 1.0f), 1e-4f)
        assertEquals(75f, effectiveLiquidStiffness(300f, motionTimeScale = 0.5f), 1e-4f)
        assertEquals(18.75f, effectiveLiquidStiffness(300f, motionTimeScale = 0.25f), 1e-4f)

        assertTrue(effectiveLiquidStiffness(Float.NaN, Float.NaN) >= 0.5f)
        assertTrue(effectiveLiquidStiffness(-50f, 0f) >= 0.5f)
        assertEquals(
            LiquidGlassEnvironment(motionTimeScale = 0.5f).effectiveStiffness(880f),
            220f,
            1e-4f,
        )
    }
}
