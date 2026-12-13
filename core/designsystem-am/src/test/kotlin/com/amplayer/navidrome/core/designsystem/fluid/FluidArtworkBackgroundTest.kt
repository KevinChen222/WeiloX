package com.amplayer.navidrome.core.designsystem.fluid

import android.content.ComponentCallbacks2
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.components.computeAmbientShadowAlpha
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FluidArtworkBackgroundTest {

    @Test
    fun `FluidTextureLruCache enforces maxEntries and access-order eviction`() {
        assertEquals(16, FluidArtworkProcessor.MAX_TEXTURE_CACHE_ENTRIES)

        val cache = FluidTextureLruCache<String>(maxEntries = 3)
        cache.put("k1", "v1")
        cache.put("k2", "v2")
        cache.put("k3", "v3")
        // Touch k1 so k2 becomes least-recently used
        assertEquals("v1", cache.get("k1"))
        cache.put("k4", "v4")

        assertEquals(3, cache.size())
        assertNull("Least-recently-used k2 must be evicted", cache.get("k2"))
        assertEquals("v1", cache.get("k1"))
        assertEquals("v3", cache.get("k3"))
        assertEquals("v4", cache.get("k4"))

        // putIfAbsent preserves existing entry without overwriting
        assertEquals("v1", cache.putIfAbsent("k1", "v1-new"))
        assertEquals("v1", cache.get("k1"))
        cache.remove("k1")
        assertNull(cache.get("k1"))
        cache.clear()
        assertEquals(0, cache.size())
    }

    @Test
    fun `buildTextureCacheKey uniquely distinguishes coverArtId, light-dark-oled tier, and palette`() {
        val palA = ArtworkPalette.DefaultStandard.copy(coverArtId = "srv:cov-1")
        val palB = ArtworkPalette.DefaultStandard.copy(coverArtId = "srv:cov-2")
        val palSameIdDiffColors = palA.copy(
            fluidAnchors = persistentListOf(
                Color(0xFF401020),
                Color(0xFF203040),
                Color(0xFF102030),
                Color(0xFF301030),
            ),
        )

        val keyDarkA = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = true,
            isOledMode = false,
        )
        val keyLightA = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = false,
            isOledMode = false,
        )
        val keyOledA = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = true,
            isOledMode = true,
        )
        val keyDarkB = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palB,
            isDarkTheme = true,
            isOledMode = false,
        )
        val keyDiffColors = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palSameIdDiffColors,
            isDarkTheme = true,
            isOledMode = false,
        )
        val keyBitmapBacked = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = true,
            isOledMode = false,
            hasArtworkBitmap = true,
        )
        val keyBitmapInstance1 = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = true,
            isOledMode = false,
            hasArtworkBitmap = true,
            bitmapIdentity = 101,
        )
        val keyBitmapInstance2 = FluidArtworkProcessor.buildTextureCacheKey(
            palette = palA,
            isDarkTheme = true,
            isOledMode = false,
            hasArtworkBitmap = true,
            bitmapIdentity = 202,
        )

        assertNotEquals(keyDarkA, keyLightA)
        assertNotEquals(keyDarkA, keyOledA)
        assertNotEquals(keyLightA, keyOledA)
        assertNotEquals(keyDarkA, keyDarkB)
        assertNotEquals(keyDarkA, keyDiffColors)
        assertNotEquals("Bitmap-backed and palette-fallback keys must never collide", keyDarkA, keyBitmapBacked)
        assertNotEquals(
            "Replacing bitmap under identical coverArtId + palette must produce a distinct texture cache key",
            keyBitmapInstance1,
            keyBitmapInstance2,
        )
        assertNotEquals(keyBitmapBacked, keyBitmapInstance1)
        assertNull(FluidArtworkProcessor.bitmapIdentity(null))
    }

    @Test
    fun `computeEffectiveDarken keeps Light luminous and Dark Lyrics chromatic without double-darkening`() {
        val lightBase = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = false, isOledMode = false)
        val darkBase = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = false)
        val oledBase = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = true)

        assertEquals(0.04f, lightBase, 1e-4f)
        assertEquals(0.10f, darkBase, 1e-4f)
        assertEquals(0.34f, oledBase, 1e-4f)
        assertTrue(lightBase < darkBase && darkBase < oledBase)

        // Lyrics darkenBoost (0.25f) increases smoothly without crushing Dark into muddy darkness
        val lightLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = false, isOledMode = false, darkenBoost = 0.25f)
        val darkLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = false, darkenBoost = 0.25f)
        val oledLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = true, darkenBoost = 0.25f)
        assertEquals(0.19f, lightLyrics, 1e-4f)
        assertEquals(0.21f, darkLyrics, 1e-4f)
        assertEquals(0.44f, oledLyrics, 1e-4f)
        assertTrue(lightLyrics > lightBase && darkLyrics > darkBase && oledLyrics > oledBase)
        assertTrue("Dark lyrics darken ($darkLyrics) must avoid harsh double-darkening (< 0.30)", darkLyrics < 0.30f)

        // Guards NaN and negative boosts
        assertEquals(lightBase, FluidArtworkProcessor.computeEffectiveDarken(false, false, Float.NaN), 1e-4f)
        assertEquals(darkBase, FluidArtworkProcessor.computeEffectiveDarken(true, false, -0.5f), 1e-4f)
    }

    @Test
    fun `fluid clock runs at smooth 60fps on active player and lyrics while preserving zero-idle gating`() {
        assertEquals(16_666_667L, FluidArtworkProcessor.FRAME_INTERVAL_60FPS_NANOS)
        assertEquals(FluidArtworkProcessor.FRAME_INTERVAL_60FPS_NANOS, FluidArtworkProcessor.computeFrameIntervalNanos(0f))
        assertEquals(FluidArtworkProcessor.FRAME_INTERVAL_60FPS_NANOS, FluidArtworkProcessor.computeFrameIntervalNanos(0.25f))

        // 120Hz single vsync (~8.33ms) waits for next tick to lock at 60fps; 60Hz jitter (~15.8ms) steps cleanly
        assertFalse(FluidArtworkProcessor.shouldStepFluidFrame(8_333_333L))
        assertFalse(FluidArtworkProcessor.shouldStepFluidFrame(12_000_000L))
        assertTrue(FluidArtworkProcessor.shouldStepFluidFrame(15_800_000L))
        assertTrue(FluidArtworkProcessor.shouldStepFluidFrame(16_666_667L))

        // Zero-idle gating remains strictly enforced across all 7 conditions
        assertTrue(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 1f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(false, true, true, 1f, 1f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, false, true, 1f, 1f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, false, 1f, 1f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 0f, 1f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 0f, false, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 1f, true, false))
        assertFalse(FluidArtworkProcessor.shouldRunFluidClock(true, true, true, 1f, 1f, false, true))
    }

    @Test
    fun `readability ceiling and bottom vertical vignette match lyrics contrast and 45pct bottom taper`() {
        val darkLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = false, darkenBoost = 0.25f)
        val lightLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = false, isOledMode = false, darkenBoost = 0.25f)
        val oledLyrics = FluidArtworkProcessor.computeEffectiveDarken(isDarkTheme = true, isOledMode = true, darkenBoost = 0.25f)

        // Typical Dark anchor range (0.19..0.38 raw sRGB luma) maps into comfortable ~21..43% readable band
        val p10 = FluidArtworkProcessor.computeReadabilityGuardedLuma(0.19f, darkLyrics)
        val p50 = FluidArtworkProcessor.computeReadabilityGuardedLuma(0.28f, darkLyrics)
        val p90 = FluidArtworkProcessor.computeReadabilityGuardedLuma(0.40f, darkLyrics)
        val extreme = FluidArtworkProcessor.computeReadabilityGuardedLuma(0.95f, lightLyrics)
        assertTrue("Expected p10 ($p10) in [0.20, 0.25]", p10 in 0.20f..0.25f)
        assertTrue("Expected p50 ($p50) in [0.30, 0.35]", p50 in 0.30f..0.35f)
        assertTrue("Expected p90 ($p90) in [0.38, 0.43]", p90 in 0.38f..0.43f)
        assertTrue("Extreme bright input ($extreme) must stay strictly below 0.44 ceiling", extreme < 0.44f)

        // OLED stays deep atmospheric
        val oledMid = FluidArtworkProcessor.computeReadabilityGuardedLuma(0.14f, oledLyrics)
        assertTrue("Expected OLED mid ($oledMid) <= 0.18", oledMid <= 0.18f)

        // Bottom vertical vignette: 1.0 in upper/mid screen, monotonic taper to ~0.55 (~45% attenuation) at y=0.95
        assertEquals(1.0f, FluidArtworkProcessor.computeVerticalVignetteFactor(0.20f, darkLyrics), 1e-4f)
        assertEquals(1.0f, FluidArtworkProcessor.computeVerticalVignetteFactor(0.48f, darkLyrics), 1e-4f)
        var prev = 1.0f
        for (step in 48..98) {
            val y = step / 100f
            val factor = FluidArtworkProcessor.computeVerticalVignetteFactor(y, darkLyrics)
            assertTrue("Vertical vignette must decrease monotonically at y=$y", factor <= prev + 1e-6f)
            prev = factor
        }
        val at95 = FluidArtworkProcessor.computeVerticalVignetteFactor(0.95f, darkLyrics)
        assertTrue("Expected ~45% bottom attenuation (factor ~0.54..0.58) at y=0.95, got $at95", at95 in 0.52f..0.58f)
    }

    @Test
    fun `interpolatePaletteAnchors smoothly crossfades anchors and weights for stutter-free track skips`() {
        val from = ArtworkPalette.DefaultStandard.copy(
            coverArtId = "track-a",
            fluidAnchors = persistentListOf(
                Color(0xFF102030),
                Color(0xFF203040),
                Color(0xFF304050),
                Color(0xFF405060),
            ),
            fluidWeights = persistentListOf(0.50f, 0.25f, 0.15f, 0.10f),
        )
        val to = ArtworkPalette.DefaultStandard.copy(
            coverArtId = "track-b",
            fluidAnchors = persistentListOf(
                Color(0xFF504030),
                Color(0xFF605040),
                Color(0xFF706050),
                Color(0xFF807060),
            ),
            fluidWeights = persistentListOf(0.30f, 0.30f, 0.20f, 0.20f),
        )

        val atStart = FluidArtworkProcessor.interpolatePaletteAnchors(from, to, 0f)
        val atMid = FluidArtworkProcessor.interpolatePaletteAnchors(from, to, 0.5f)
        val atEnd = FluidArtworkProcessor.interpolatePaletteAnchors(from, to, 1f)
        val onNaN = FluidArtworkProcessor.interpolatePaletteAnchors(from, to, Float.NaN)

        assertEquals(from.fluidAnchors, atStart.fluidAnchors)
        assertEquals(to.fluidAnchors, atEnd.fluidAnchors)
        assertEquals(to.fluidAnchors, onNaN.fluidAnchors)
        assertEquals(0.40f, atMid.fluidWeights[0], 1e-4f)
        assertEquals(0.275f, atMid.fluidWeights[1], 1e-4f)
        assertEquals(1.0f, atMid.fluidWeights.sum(), 1e-4f)

        // Complementary hues must blend through a bright, chromatic Oklab midpoint instead of
        // collapsing to muddy linear-sRGB grey (0.5, 0.5, 0.5).
        val blueYellowFrom = ArtworkPalette.DefaultStandard.copy(
            fluidAnchors = persistentListOf(
                Color(0xFF0000FF),
                Color(0xFF0000FF),
                Color(0xFF0000FF),
                Color(0xFF0000FF),
            ),
        )
        val blueYellowTo = ArtworkPalette.DefaultStandard.copy(
            fluidAnchors = persistentListOf(
                Color(0xFFFFFF00),
                Color(0xFFFFFF00),
                Color(0xFFFFFF00),
                Color(0xFFFFFF00),
            ),
        )
        val perceptualMid = FluidArtworkProcessor
            .interpolatePaletteAnchors(blueYellowFrom, blueYellowTo, 0.5f)
            .fluidAnchors[0]
        val midLuma = 0.2126f * perceptualMid.red +
            0.7152f * perceptualMid.green +
            0.0722f * perceptualMid.blue
        val midChroma = maxOf(perceptualMid.red, perceptualMid.green, perceptualMid.blue) -
            minOf(perceptualMid.red, perceptualMid.green, perceptualMid.blue)
        assertTrue(
            "Oklab blue/yellow midpoint (luma=$midLuma, $perceptualMid) must stay brighter than muddy sRGB grey",
            midLuma > 0.55f,
        )
        assertTrue(
            "Oklab blue/yellow midpoint (chroma=$midChroma) must stay chromatic rather than neutral grey",
            midChroma > 0.20f,
        )
    }

    @Test
    fun `OklabColorMath roundtrips sRGB through perceptual Oklab within 1e-3`() {
        val samples = listOf(
            Color.White,
            Color.Black,
            Color.Red,
            Color.Green,
            Color.Blue,
            Color(0xFF808080),
            Color(0xFF336699),
            Color(0xFFCC8844),
        )
        for (c in samples) {
            val lab = OklabColorMath.srgbToOklab(c.red, c.green, c.blue)
            val rgb = OklabColorMath.oklabToSrgb(lab[0], lab[1], lab[2])
            assertTrue(
                "Oklab roundtrip for $c must stay within 1e-3 (r=${rgb[0]}, g=${rgb[1]}, b=${rgb[2]})",
                kotlin.math.abs(c.red - rgb[0]) < 1e-3f &&
                    kotlin.math.abs(c.green - rgb[1]) < 1e-3f &&
                    kotlin.math.abs(c.blue - rgb[2]) < 1e-3f,
            )
        }

        // Linear-sRGB transfer functions invert each other exactly at reference points
        assertEquals(0f, OklabColorMath.srgbToLinear(0f), 1e-6f)
        assertEquals(1f, OklabColorMath.srgbToLinear(1f), 1e-6f)
        assertEquals(0f, OklabColorMath.linearToSrgb(0f), 1e-6f)
        assertEquals(1f, OklabColorMath.linearToSrgb(1f), 1e-6f)
        assertEquals(0.5f, OklabColorMath.linearToSrgb(OklabColorMath.srgbToLinear(0.5f)), 1e-5f)
    }

    @Test
    fun `Oklab lerp keeps exact endpoints and interpolates alpha linearly`() {
        val a = Color(0xFF102030)
        val b = Color(0xFF504030)
        assertEquals(a, OklabColorMath.lerpSrgbViaOklab(a, b, 0f))
        assertEquals(a, OklabColorMath.lerpSrgbViaOklab(a, b, -0.25f))
        assertEquals(b, OklabColorMath.lerpSrgbViaOklab(a, b, 1f))
        assertEquals(b, OklabColorMath.lerpSrgbViaOklab(a, b, 1.5f))
        assertEquals(b, OklabColorMath.lerpSrgbViaOklab(a, b, Float.NaN))

        val translucentA = a.copy(alpha = 0.2f)
        val translucentB = b.copy(alpha = 0.8f)
        val mid = OklabColorMath.lerpSrgbViaOklab(translucentA, translucentB, 0.5f)
        assertEquals(0.5f, mid.alpha, 0.005f)
    }

    @Test
    fun `AGSL orbital multi-lobe shader uses hoisted uniforms, fp16 math, single-eval cover mesh, exp2 lobes, and dual-axis TPDF dither`() {
        val src = AGSL_FLUID_SHADER_SRC
        assertTrue(src.contains("uniform float2 uInvResolution;"))
        assertTrue(src.contains("uniform float uCrossfade;"))
        assertTrue(src.contains("uniform float4 uCoverXform;"))
        assertTrue(src.contains("uniform float4 uWarp1Phases;"))
        assertTrue(src.contains("uniform float4 uWarp2Phases;"))
        assertTrue(src.contains("uniform float2 uRibbonPhase;"))
        assertTrue(src.contains("uniform float4 uPos01;"))
        assertTrue(src.contains("uniform float4 uPos23;"))
        assertTrue(src.contains("uniform float4 uPosHiLo;"))
        assertTrue(src.contains("uniform float4 uLobeWeights;"))
        assertTrue(src.contains("uniform float4 uLobeDecays;"))
        assertTrue(src.contains("uniform float4 uHiLoParams;"))
        assertTrue(src.contains("uniform float3 uColor0;"))
        assertTrue(src.contains("uniform float3 uColor1;"))
        assertTrue(src.contains("uniform float3 uColor2;"))
        assertTrue(src.contains("uniform float3 uColor3;"))
        assertTrue(src.contains("uniform float3 uColorHi;"))
        assertTrue(src.contains("uniform float3 uColorLo;"))
        assertTrue(src.contains("uniform float4 uToneParams;"))
        assertTrue(src.contains("uniform float2 uVignetteParams;"))
        assertTrue(src.contains("uniform shader uOldTex;"))
        assertTrue(src.contains("uniform shader uNewTex;"))
        assertTrue("Shader must define fast perceptual Oklab forward conversion", src.contains("half3 srgbToOklab("))
        assertTrue(
            "Shader must clamp LMS floor above fp16 min normal before pow() to avoid Adreno/Mali NaN on black pixels",
            src.contains("pow(max(half3(l, m, s), half3(0.0001)), half3(0.33333334))"),
        )
        assertTrue("Shader must define fast perceptual Oklab inverse conversion", src.contains("half3 oklabToSrgb("))
        assertTrue("Shader must mix crossfade/composite colors in Oklab", src.contains("half3 mixOklab("))
        assertTrue(src.contains("mixOklab(lobeColor, coverFluid, half(0.62))"))
        assertTrue(src.contains("mixOklab(half3(uOldTex.eval(coordA).rgb)"))
        assertTrue("Clean chroma lift must use half(1.18) to avoid Oklab clipping", src.contains("half(1.18)"))
        assertTrue(src.contains("half fastLobe("))
        assertTrue(src.contains("exp2("))
        assertTrue(src.contains("half2 w1 ="))
        assertTrue(src.contains("half2 w2 ="))
        assertTrue(src.contains("half3 layerA ="))
        assertFalse("Steady state must avoid extra cover layer evals", src.contains("layerB ="))
        assertFalse("Steady state must avoid 3rd cover layer eval", src.contains("layerC ="))
        assertTrue(src.contains("ribbonGlow"))
        assertTrue(src.contains("smoothstep(half(0.48), half(0.98), half(uv.y))"))
        assertTrue(src.contains("ignA"))
        assertTrue(src.contains("ignB"))
        assertTrue(src.contains("triDither"))
        assertFalse("Must not collapse horizontal lobe space via p.x *= aspect", src.contains("p.x *= aspect"))
    }

    @Test
    fun `createCoverFluidPixels preserves multi-color artwork pockets, melts sharp edges, and tone-guards extremes`() {
        val vividPalette = ArtworkPalette.DefaultStandard.copy(
            coverArtId = "srv:vivid-4quad",
            isAchromatic = false,
            isDarkTheme = true,
            isOledMode = false,
            fluidAnchors = persistentListOf(
                Color(0xFF1F6396),
                Color(0xFF7D7B48),
                Color(0xFF6B2D6C),
                Color(0xFF152946),
            ),
        )

        // 1. 64x64 four-quadrant cover with bright cyan, magenta, warm gold, and deep navy + sharp text-like stripe
        val srcW = 64
        val srcH = 64
        val quadPixels = IntArray(srcW * srcH) { idx ->
            val x = idx % srcW
            val y = idx / srcW
            when {
                // Thin 1px white text-like horizontal hairline across top-left to verify blur removes text bleed
                y == 10 && x in 6..24 -> 0xFFFFFFFF.toInt()
                x < 32 && y < 32 -> 0xFF0A9AD8.toInt() // Cyan-cobalt
                x >= 32 && y < 32 -> 0xFFD830A8.toInt() // Magenta
                x < 32 && y >= 32 -> 0xFFD8B838.toInt() // Warm gold
                else -> 0xFF102244.toInt() // Deep navy
            }
        }

        val tex = FluidArtworkProcessor.createCoverFluidPixels(
            sourcePixels = quadPixels,
            sourceWidth = srcW,
            sourceHeight = srcH,
            palette = vividPalette,
            size = 48,
        )
        assertEquals(48 * 48, tex.size)

        fun pixelRgb(px: IntArray, x: Int, y: Int): Triple<Float, Float, Float> {
            val c = px[y * 48 + x]
            return Triple(
                ((c ushr 16) and 0xFF) / 255f,
                ((c ushr 8) and 0xFF) / 255f,
                (c and 0xFF) / 255f,
            )
        }

        // Distinct multi-color quadrants preserved (blue > red in TL, red/blue > green in TR, red+green > blue in BL)
        val tl = pixelRgb(tex, 8, 8)
        val tr = pixelRgb(tex, 40, 8)
        val bl = pixelRgb(tex, 8, 40)
        val br = pixelRgb(tex, 40, 40)
        assertTrue("Top-left cyan pocket must stay blue-dominant: $tl", tl.third > tl.first + 0.12f)
        assertTrue("Top-right magenta pocket must stay red/blue-dominant over green: $tr", tr.first > tr.second + 0.12f)
        assertTrue("Bottom-left gold pocket must stay warm (R,G > B): $bl", bl.first > bl.third + 0.12f && bl.second > bl.third + 0.10f)

        // Dynamic luminance contrast between warm gold highlight and deep navy trough
        val blLuma = 0.2126f * bl.first + 0.7152f * bl.second + 0.0722f * bl.third
        val brLuma = 0.2126f * br.first + 0.7152f * br.second + 0.0722f * br.third
        assertTrue("Gold highlight ($blLuma) must strongly contrast deep navy trough ($brLuma)", blLuma - brLuma > 0.16f)

        // Verify 3-pass blur eliminated the 1px white hairline (max adjacent pixel step stays silky smooth)
        var maxAdjacentDelta = 0f
        for (y in 1 until 47) {
            for (x in 1 until 47) {
                val a = pixelRgb(tex, x, y)
                val b = pixelRgb(tex, x, y + 1)
                val delta = kotlin.math.abs(a.first - b.first) + kotlin.math.abs(a.second - b.second) + kotlin.math.abs(a.third - b.third)
                if (delta > maxAdjacentDelta) maxAdjacentDelta = delta
            }
        }
        assertTrue("Blurred cover fluid must have silky gradients (max step=$maxAdjacentDelta < 0.20)", maxAdjacentDelta < 0.20f)

        // 2. Pure white cover stays tone-guarded in Dark mode (no blinding white washout)
        val whitePixels = IntArray(32 * 32) { 0xFFFFFFFF.toInt() }
        val guardedWhite = FluidArtworkProcessor.createCoverFluidPixels(
            sourcePixels = whitePixels,
            sourceWidth = 32,
            sourceHeight = 32,
            palette = vividPalette,
            size = 48,
        )
        val centerWhite = pixelRgb(guardedWhite, 24, 24)
        val whiteLuma = 0.2126f * centerWhite.first + 0.7152f * centerWhite.second + 0.0722f * centerWhite.third
        assertTrue("White cover in Dark mode must be tone-guarded (luma=$whiteLuma <= 0.56)", whiteLuma <= 0.56f)

        // 3. Invalid source dimensions fall back safely to proportional fluid texture
        val fallback = FluidArtworkProcessor.createCoverFluidPixels(
            sourcePixels = IntArray(0),
            sourceWidth = 0,
            sourceHeight = 0,
            palette = vividPalette,
            size = 48,
        )
        assertEquals(48 * 48, fallback.size)
    }

    @Test
    fun `evaluateFluidLobeSample produces non-uniform spatial contrast across viewport and visible drift within 1_5s`() {
        val palette = ArtworkPalette.DefaultStandard.copy(
            coverArtId = "srv:contrast-check",
            isAchromatic = false,
            isDarkTheme = true,
            isOledMode = false,
            fluidAnchors = persistentListOf(
                Color(0xFF1F6FA8),
                Color(0xFF8C8644),
                Color(0xFF7B3278),
                Color(0xFF14243D),
            ),
            fluidWeights = persistentListOf(0.42f, 0.26f, 0.18f, 0.14f),
        )

        val samplePoints = listOf(
            0.15f to 0.15f,
            0.85f to 0.15f,
            0.15f to 0.50f,
            0.85f to 0.50f,
            0.15f to 0.85f,
            0.85f to 0.85f,
            0.50f to 0.50f,
        )

        // Verify strong spatial separation at t = 0s (no horizontal/vertical lobe collapse)
        val atT0 = samplePoints.map { (u, v) ->
            FluidArtworkProcessor.evaluateFluidLobeSample(u, v, timeSeconds = 0f, palette = palette)
        }
        var maxSpatialDist = 0f
        for (i in atT0.indices) {
            for (j in i + 1 until atT0.size) {
                val a = atT0[i]
                val b = atT0[j]
                val dist = kotlin.math.abs(a.red - b.red) +
                    kotlin.math.abs(a.green - b.green) +
                    kotlin.math.abs(a.blue - b.blue)
                if (dist > maxSpatialDist) maxSpatialDist = dist
            }
        }
        assertTrue(
            "Viewport must exhibit strong non-uniform spatial contrast (maxDist=$maxSpatialDist > 0.30)",
            maxSpatialDist > 0.30f,
        )

        // Verify unmistakable live color drift within 1.5s of playback
        val atT15 = samplePoints.map { (u, v) ->
            FluidArtworkProcessor.evaluateFluidLobeSample(u, v, timeSeconds = 1.5f, palette = palette)
        }
        val maxTemporalShift = atT0.indices.maxOf { idx ->
            val a = atT0[idx]
            val b = atT15[idx]
            kotlin.math.abs(a.red - b.red) +
                kotlin.math.abs(a.green - b.green) +
                kotlin.math.abs(a.blue - b.blue)
        }
        assertTrue(
            "Fluid light must visibly drift within 1.5s (maxTemporalShift=$maxTemporalShift > 0.08)",
            maxTemporalShift > 0.08f,
        )
    }

    @Test
    fun `computeAmbientShadowAlpha ramps smoothly across expand and settles before hero handoff`() {
        // Completely invisible while sheet is below 45% expand
        assertEquals(0f, computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0f), 1e-5f)
        assertEquals(0f, computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.45f), 1e-5f)

        // Monotonic smoothstep ramp across [0.45f, 0.95f]
        var prev = -1f
        for (step in 45..95) {
            val expand = step / 100f
            val alpha = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = expand)
            assertTrue("Alpha ($alpha) must be in [0, 0.22] at expand=$expand", alpha in 0f..0.2201f)
            assertTrue("Alpha must be non-decreasing at expand=$expand", alpha >= prev - 1e-6f)
            prev = alpha
        }

        // Midpoint at expand = 0.70f -> t = 0.5 -> smoothstep = 0.5 -> alpha = 0.11f
        assertEquals(0.11f, computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.70f), 1e-4f)

        // Fully settled at expand = 0.95f with ZERO jump across hero reveal handoff [0.990f..1.0f]
        val at95 = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.95f)
        val at990 = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.990f)
        val at996 = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 0.996f)
        val at100 = computeAmbientShadowAlpha(breathFraction = 1f, expandProgress = 1.0f)
        assertEquals(0.22f, at95, 1e-5f)
        assertEquals(at95, at990, 1e-5f)
        assertEquals(at95, at996, 1e-5f)
        assertEquals(at95, at100, 1e-5f)

        // Paused shadow softens gracefully to 0.08f max
        assertEquals(0.08f, computeAmbientShadowAlpha(breathFraction = 0f, expandProgress = 1.0f), 1e-5f)
    }

    @Test
    fun `float-precision fluid generators preserve sub-8bit gradients and select RGBA_F16 on API 29+`() {
        assertTrue(FluidArtworkProcessor.supportsFloat16Textures(sdkInt = 29))
        assertTrue(FluidArtworkProcessor.supportsFloat16Textures(sdkInt = 35))
        assertFalse(FluidArtworkProcessor.supportsFloat16Textures(sdkInt = 28))

        val darkOled = ArtworkPalette.DefaultStandard.copy(
            coverArtId = "srv:oled-smooth",
            isDarkTheme = true,
            isOledMode = true,
            fluidAnchors = persistentListOf(
                Color(0xFF141820),
                Color(0xFF1C222B),
                Color(0xFF0E1218),
                Color(0xFF12161E),
            ),
        )
        val floats = FluidArtworkProcessor.createProportionalFluidFloats(darkOled, size = 48)
        assertEquals(48 * 48 * 4, floats.size)
        // Verify unquantized sub-1/255 float steps exist between adjacent texels on a narrow OLED gradient
        var hasSub8BitDelta = false
        for (i in 0 until 48 * 47) {
            val delta = kotlin.math.abs(floats[i * 4] - floats[(i + 1) * 4])
            if (delta > 1e-6f && delta < (1f / 255f)) {
                hasSub8BitDelta = true
                break
            }
        }
        assertTrue("Float texel field must retain sub-1/255 precision without 8-bit plateaus", hasSub8BitDelta)

        val a = floatArrayOf(0.10f, 0.20f, 0.30f, 1f)
        val b = floatArrayOf(0.30f, 0.40f, 0.50f, 1f)
        val mid = FluidArtworkProcessor.blendFloatsRgba(a, b, 0.5f)
        assertEquals(0.20f, mid[0], 1e-5f)
        assertEquals(0.30f, mid[1], 1e-5f)
        assertEquals(0.40f, mid[2], 1e-5f)
        assertEquals(1.0f, mid[3], 1e-5f)
    }

    @Suppress("DEPRECATION")
    @Test
    fun `Stage 3 trimMemory halves FluidTextureLruCache on RUNNING_LOW and clears on UI_HIDDEN or RUNNING_CRITICAL`() {
        val cache = FluidTextureLruCache<String>(maxEntries = 16)
        for (i in 1..14) {
            cache.put("tex-$i", "val-$i")
        }
        // Touch tex-1 so it becomes MRU
        assertEquals("val-1", cache.get("tex-1"))

        FluidArtworkProcessor.trimCacheByLevel(cache, ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, maxEntries = 16)
        assertEquals(14, cache.size())

        FluidArtworkProcessor.trimCacheByLevel(cache, ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, maxEntries = 16)
        assertEquals(8, cache.size())
        assertEquals("val-1", cache.get("tex-1"))
        assertNull("LRU tex-2 must be evicted on RUNNING_LOW", cache.get("tex-2"))

        FluidArtworkProcessor.trimCacheByLevel(cache, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, maxEntries = 16)
        assertEquals(0, cache.size())

        cache.put("tex-a", "val-a")
        FluidArtworkProcessor.trimCacheByLevel(cache, ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, maxEntries = 16)
        assertEquals(0, cache.size())
    }

    @Test
    fun `Stage 3 computePostStepSleepMillis returns 0ms on 60Hz and 8ms on 120Hz`() {
        assertEquals(0L, FluidArtworkProcessor.computePostStepSleepMillis(60f))
        assertEquals(0L, FluidArtworkProcessor.computePostStepSleepMillis(Float.NaN))
        assertEquals(8L, FluidArtworkProcessor.computePostStepSleepMillis(90f))
        assertEquals(8L, FluidArtworkProcessor.computePostStepSleepMillis(120f))
    }
}
