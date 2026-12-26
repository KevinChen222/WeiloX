package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphDirection
import com.amplayer.navidrome.core.designsystem.components.computeAmbientShadowAlpha
import com.amplayer.navidrome.core.designsystem.components.computeArtworkDropShadowParams
import com.amplayer.navidrome.ui.artwork.computeControlsDynamicChromeAlpha
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingSubViewArtworkShadowTest {

    @Test
    fun `computeShadowProgress follows smoothstep curve with zero pop before hero handoff`() {
        // Flat compact thumbnail zone [0.00f, 0.08f] -> 0f
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(-0.2f), 1e-6f)
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0f), 1e-6f)
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.08f), 1e-6f)

        // Exact smoothstep midpoint at (0.08 + 0.96) / 2 = 0.52f -> 0.5f
        assertEquals(0.5f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.52f), 1e-5f)

        // Strictly monotonic non-decreasing across 0..1 with C1 smoothstep progression
        var prev = 0f
        for (step in 0..100) {
            val p = step / 100f
            val cur = NowPlayingSubViewCoverShadowMath.computeShadowProgress(p)
            assertTrue("shadowT must stay within [0, 1] at p=$p (got $cur)", cur in 0f..1f)
            assertTrue("shadowT must be non-decreasing at p=$p ($cur < $prev)", cur >= prev - 1e-6f)
            prev = cur
        }

        // Already settled at 1.0f at 0.96f, 0.99f, 0.9995f (handoff), and 1.0f -> 0.0% visual pop
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.96f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.99f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.9995f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(1.0f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(1.25f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(Float.NaN), 1e-6f)
    }

    @Test
    fun `computeShadowFrame playing state interpolates smoothly and matches resting hero shadow 1 to 1`() {
        val restingDrop = computeArtworkDropShadowParams(
            breathFraction = 1f,
            expandProgress = 1f,
            shadowStrength = 1f,
        )
        val restingAmbientAlpha = computeAmbientShadowAlpha(
            breathFraction = 1f,
            expandProgress = 1f,
        )

        val atCompact = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
            coverProgress = 0f,
            isPlaying = true,
        )
        assertEquals(0f, atCompact.shadowT, 1e-6f)
        assertEquals(0f, atCompact.dropAlpha, 1e-6f)
        assertEquals(0f, atCompact.dropSpreadDp, 1e-6f)
        assertEquals(0f, atCompact.dropOffsetYDp, 1e-6f)
        assertEquals(0f, atCompact.ambientAlpha, 1e-6f)
        assertEquals(0f, atCompact.ambientOffsetYDp, 1e-6f)

        // Mid-flight at coverProgress = 0.52f -> exactly half resting shadow
        val atMid = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
            coverProgress = 0.52f,
            isPlaying = true,
        )
        assertEquals(restingDrop.alpha * 0.5f, atMid.dropAlpha, 1e-5f)
        assertEquals(restingDrop.spreadDp * 0.5f, atMid.dropSpreadDp, 1e-4f)
        assertEquals(restingDrop.offsetYDp * 0.5f, atMid.dropOffsetYDp, 1e-4f)
        assertEquals(restingAmbientAlpha * 0.5f, atMid.ambientAlpha, 1e-5f)
        assertEquals(NowPlayingSubViewCoverShadowMath.AMBIENT_PLAYING_OFFSET_Y_DP * 0.5f, atMid.ambientOffsetYDp, 1e-4f)

        // Monotonic growth across full cover expansion 0f -> 1f
        var prev = atCompact
        for (step in 1..100) {
            val p = step / 100f
            val cur = NowPlayingSubViewCoverShadowMath.computeShadowFrame(coverProgress = p, isPlaying = true)
            assertTrue("dropAlpha non-decreasing at p=$p", cur.dropAlpha >= prev.dropAlpha - 1e-6f)
            assertTrue("dropSpreadDp non-decreasing at p=$p", cur.dropSpreadDp >= prev.dropSpreadDp - 1e-5f)
            assertTrue("dropOffsetYDp non-decreasing at p=$p", cur.dropOffsetYDp >= prev.dropOffsetYDp - 1e-5f)
            assertTrue("ambientAlpha non-decreasing at p=$p", cur.ambientAlpha >= prev.ambientAlpha - 1e-6f)
            assertTrue("ambientOffsetYDp non-decreasing at p=$p", cur.ambientOffsetYDp >= prev.ambientOffsetYDp - 1e-5f)
            prev = cur
        }

        // Exact 1:1 parity at 0.96f, 0.99f, 0.9995f (handoff frame), and 1.0f (resting hero)
        for (p in listOf(0.96f, 0.99f, 0.9995f, 1.0f)) {
            val frame = NowPlayingSubViewCoverShadowMath.computeShadowFrame(coverProgress = p, isPlaying = true)
            assertEquals("dropAlpha exact parity at p=$p", restingDrop.alpha, frame.dropAlpha, 1e-6f)
            assertEquals("dropSpreadDp exact parity at p=$p", restingDrop.spreadDp, frame.dropSpreadDp, 1e-5f)
            assertEquals("dropOffsetYDp exact parity at p=$p", restingDrop.offsetYDp, frame.dropOffsetYDp, 1e-5f)
            assertEquals("ambientAlpha exact parity at p=$p", restingAmbientAlpha, frame.ambientAlpha, 1e-6f)
            assertEquals(
                "ambientOffsetYDp exact parity at p=$p",
                NowPlayingSubViewCoverShadowMath.AMBIENT_PLAYING_OFFSET_Y_DP,
                frame.ambientOffsetYDp,
                1e-5f,
            )
            assertEquals(NowPlayingSubViewCoverShadowMath.AMBIENT_PLAYING_SCALE, frame.ambientScaleX, 1e-5f)
            assertEquals(
                NowPlayingSubViewCoverShadowMath.AMBIENT_PLAYING_SCALE *
                    NowPlayingSubViewCoverShadowMath.AMBIENT_ASPECT_Y_FACTOR,
                frame.ambientScaleY,
                1e-5f,
            )
        }
    }

    @Test
    fun `computeShadowFrame paused state matches breath-scaled resting hero shadow 1 to 1`() {
        val pausedScale = NowPlayingSubViewCoverShadowMath.HERO_PAUSED_SCALE
        val restingPausedDrop = computeArtworkDropShadowParams(
            breathFraction = 0f,
            expandProgress = 1f,
            shadowStrength = 1f,
        )
        val restingPausedAmbient = computeAmbientShadowAlpha(
            breathFraction = 0f,
            expandProgress = 1f,
        )

        val atHandoff = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
            coverProgress = 1f - NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON,
            isPlaying = false,
        )
        val atRest = NowPlayingSubViewCoverShadowMath.computeShadowFrame(
            coverProgress = 1.0f,
            isPlaying = false,
        )

        assertEquals(atRest, atHandoff)
        assertEquals(restingPausedDrop.alpha, atRest.dropAlpha, 1e-6f)
        // AmNowPlayingArtwork scales its drop-shadow Box by breathScale (0.78f when paused)
        assertEquals(restingPausedDrop.spreadDp * pausedScale, atRest.dropSpreadDp, 1e-4f)
        assertEquals(restingPausedDrop.offsetYDp * pausedScale, atRest.dropOffsetYDp, 1e-4f)
        assertEquals(restingPausedAmbient, atRest.ambientAlpha, 1e-6f)
        assertEquals(NowPlayingSubViewCoverShadowMath.AMBIENT_PAUSED_OFFSET_Y_DP, atRest.ambientOffsetYDp, 1e-5f)
        assertEquals(NowPlayingSubViewCoverShadowMath.AMBIENT_PAUSED_SCALE, atRest.ambientScaleX, 1e-5f)
        assertEquals(
            NowPlayingSubViewCoverShadowMath.AMBIENT_PAUSED_SCALE *
                NowPlayingSubViewCoverShadowMath.AMBIENT_ASPECT_Y_FACTOR,
            atRest.ambientScaleY,
            1e-5f,
        )
    }

    @Test
    fun `computeCoverGeometry and morph boundaries connect compact thumbnail and scaled hero cover cleanly`() {
        val heroRect = Rect(left = 100f, top = 200f, right = 500f, bottom = 500f) // 400x300 non-square cover
        val compactRect = Rect(left = 40f, top = 80f, right = 156f, bottom = 196f) // 116x116 compact cover
        val stageOrigin = Offset(0f, 60f)

        val atCompact = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
            coverProgress = 0f,
            heroRect = heroRect,
            compactRect = compactRect,
            stageOriginInRoot = stageOrigin,
            isPlaying = true,
        )
        assertEquals(compactRect.left, atCompact.rect.left, 1e-4f)
        assertEquals(compactRect.top - stageOrigin.y, atCompact.rect.top, 1e-4f)
        assertEquals(compactRect.width, atCompact.rect.width, 1e-4f)
        assertEquals(compactRect.height, atCompact.rect.height, 1e-4f)
        assertEquals(NowPlayingSubViewCoverShadowMath.COMPACT_CORNER_DP, atCompact.cornerDp, 1e-4f)
        assertEquals(NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_ALPHA, atCompact.borderAlpha, 1e-5f)
        assertEquals(NowPlayingSubViewCoverShadowMath.COMPACT_BORDER_WIDTH_DP, atCompact.borderWidthDp, 1e-5f)

        val atHeroPlaying = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
            coverProgress = 1f,
            heroRect = heroRect,
            compactRect = compactRect,
            stageOriginInRoot = stageOrigin,
            isPlaying = true,
        )
        assertEquals(heroRect.left, atHeroPlaying.rect.left, 1e-4f)
        assertEquals(heroRect.top - stageOrigin.y, atHeroPlaying.rect.top, 1e-4f)
        assertEquals(heroRect.width, atHeroPlaying.rect.width, 1e-4f)
        assertEquals(heroRect.height, atHeroPlaying.rect.height, 1e-4f)
        assertEquals(1f, atHeroPlaying.widthFractionOfHero, 1e-5f)
        assertEquals(1f, atHeroPlaying.heightFractionOfHero, 1e-5f)
        assertEquals(NowPlayingSubViewCoverShadowMath.HERO_CORNER_DP, atHeroPlaying.cornerDp, 1e-4f)
        assertEquals(NowPlayingSubViewCoverShadowMath.HERO_BORDER_ALPHA, atHeroPlaying.borderAlpha, 1e-5f)
        assertEquals(NowPlayingSubViewCoverShadowMath.HERO_BORDER_WIDTH_DP, atHeroPlaying.borderWidthDp, 1e-5f)

        val atHeroPaused = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
            coverProgress = 1f,
            heroRect = heroRect,
            compactRect = compactRect,
            stageOriginInRoot = stageOrigin,
            isPlaying = false,
        )
        assertEquals(heroRect.width * 0.78f, atHeroPaused.rect.width, 1e-3f)
        assertEquals(heroRect.height * 0.78f, atHeroPaused.rect.height, 1e-3f)
        assertEquals(heroRect.center.x, atHeroPaused.rect.center.x, 1e-3f)
        assertEquals(heroRect.center.y - stageOrigin.y, atHeroPaused.rect.center.y, 1e-3f)
        assertEquals(12f * 0.78f, atHeroPaused.cornerDp, 1e-4f)
        assertEquals(1f * 0.78f, atHeroPaused.borderWidthDp, 1e-4f)
        assertEquals(1f, atHeroPaused.widthFractionOfHero, 1e-5f)
        assertEquals(1f, atHeroPaused.heightFractionOfHero, 1e-5f)

        // Sub-tenth-pixel morph boundary thresholds and coverProgress inversion
        val eps = NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON
        assertTrue("MORPH_HANDOFF_EPSILON must stay <= 0.00005f for sub-0.1px 1440p handoff", eps <= 0.00005f)
        assertTrue(
            "visibilityThreshold must stay strictly below MORPH_MOUNT_EPSILON < MORPH_HANDOFF_EPSILON",
            NowPlayingSubViewCoverShadowMath.SUBVIEW_TRANSITION_VISIBILITY_THRESHOLD <
                NowPlayingSubViewCoverShadowMath.MORPH_MOUNT_EPSILON &&
                NowPlayingSubViewCoverShadowMath.MORPH_MOUNT_EPSILON < eps,
        )
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(0f), 1e-6f)
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(1f), 1e-6f)
        assertEquals(1f - eps, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(eps), 1e-6f)
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(eps - 0.00001f))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(eps))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.5f))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(1f - eps))
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(1f - eps + 0.00001f))
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(Float.NaN))
    }

    @Test
    fun `1440p hero handoff frame has sub-0_1px residual delta and solid controls chrome alpha`() {
        // Samsung S24+ 1440p portrait bounds: playing 1275x1275 hero vs 218x218 compact thumbnail
        val heroRect1440p = Rect(left = 82.5f, top = 280f, right = 1357.5f, bottom = 1555f)
        val compactRect1440p = Rect(left = 105f, top = 180f, right = 323f, bottom = 398f)
        val stageOrigin = Offset(0f, 120f)
        val handoffCoverProgress = 1f - NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON

        for (isPlaying in listOf(true, false)) {
            val atHandoff = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                coverProgress = handoffCoverProgress,
                heroRect = heroRect1440p,
                compactRect = compactRect1440p,
                stageOriginInRoot = stageOrigin,
                isPlaying = isPlaying,
            )
            val atRest = NowPlayingSubViewCoverShadowMath.computeCoverGeometry(
                coverProgress = 1f,
                heroRect = heroRect1440p,
                compactRect = compactRect1440p,
                stageOriginInRoot = stageOrigin,
                isPlaying = isPlaying,
            )
            assertTrue(
                "left delta must be < 0.07px on 1440p (playing=$isPlaying)",
                kotlin.math.abs(atRest.rect.left - atHandoff.rect.left) < 0.07f,
            )
            assertTrue(
                "top delta must be < 0.07px on 1440p (playing=$isPlaying)",
                kotlin.math.abs(atRest.rect.top - atHandoff.rect.top) < 0.07f,
            )
            assertTrue(
                "width delta must be < 0.07px on 1440p (playing=$isPlaying)",
                kotlin.math.abs(atRest.rect.width - atHandoff.rect.width) < 0.07f,
            )
            assertTrue(
                "height delta must be < 0.07px on 1440p (playing=$isPlaying)",
                kotlin.math.abs(atRest.rect.height - atHandoff.rect.height) < 0.07f,
            )
            assertTrue(
                "cornerDp delta must be < 0.001dp (playing=$isPlaying)",
                kotlin.math.abs(atRest.cornerDp - atHandoff.cornerDp) < 0.001f,
            )
            assertTrue(
                "borderWidthDp delta must be < 0.001dp (playing=$isPlaying)",
                kotlin.math.abs(atRest.borderWidthDp - atHandoff.borderWidthDp) < 0.001f,
            )
        }

        // Controls layer reaches solid alpha = 1f well ahead of handoff so HWUI drops any offscreen FBO early
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(0f), 1e-6f)
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(0.06f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(0.92f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(handoffCoverProgress), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeControlsChromeAlpha(1f), 1e-6f)

        // Mount envelope stays active across the handoff frame and underdamped tail while spring is running
        val justAfterHeroHandoff = NowPlayingSubViewCoverShadowMath.MORPH_HANDOFF_EPSILON - 0.00001f
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(justAfterHeroHandoff))
        assertTrue(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = justAfterHeroHandoff,
                isTargetControls = true,
                isAnimating = true,
            ),
        )
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(-0.000174f))
        assertTrue(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = -0.000174f,
                isTargetControls = true,
                isAnimating = true,
            ),
        )
        // Unmounts cleanly once fully settled at Controls or Detail with animation stopped
        assertFalse(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = 0f,
                isTargetControls = true,
                isAnimating = false,
            ),
        )
        assertFalse(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = 1f,
                isTargetControls = false,
                isAnimating = false,
            ),
        )
        // Pre-mounts warm on frame 0 when closing Detail -> Controls or opening Controls -> Detail
        assertTrue(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = 1f,
                isTargetControls = true,
                isAnimating = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewCoverShadowMath.shouldMountMorphLayers(
                detailProgress = 0f,
                isTargetControls = false,
                isAnimating = false,
            ),
        )
    }

    @Test
    fun `computeControlsDynamicChromeAlpha matches AnimatedArtworkTallCardMorphMath fullBleedChromeAlpha exactly`() {
        val full = Rect(0f, 0f, 1080f, 2400f)
        val compact = Rect(84f, 160f, 258f, 334f)
        for (step in 0..100) {
            val dp = step / 100f
            val openExpected = AnimatedArtworkTallCardMorphMath.evaluate(
                collapseProgress = dp, direction = TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect = full, endRect = compact,
            ).fullBleedChromeAlpha
            val closeExpected = AnimatedArtworkTallCardMorphMath.evaluate(
                collapseProgress = dp, direction = TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect = full, endRect = compact,
            ).fullBleedChromeAlpha
            assertEquals("Open chrome alpha mismatch at dp=$dp", openExpected, computeControlsDynamicChromeAlpha(dp, false), 1e-6f)
            assertEquals("Close chrome alpha mismatch at dp=$dp", closeExpected, computeControlsDynamicChromeAlpha(dp, true), 1e-6f)
        }
        // Key boundary checks: open clears by 0.28f; close stays hidden until 0.35f and finishes solid at 0.05f
        assertEquals(1f, computeControlsDynamicChromeAlpha(0f, false), 1e-6f)
        assertEquals(0f, computeControlsDynamicChromeAlpha(0.28f, false), 1e-6f)
        assertEquals(0f, computeControlsDynamicChromeAlpha(0.35f, true), 1e-6f)
        assertEquals(1f, computeControlsDynamicChromeAlpha(0.05f, true), 1e-6f)
        assertEquals(1f, computeControlsDynamicChromeAlpha(Float.NaN, false), 1e-6f)
        assertEquals(1f, computeControlsDynamicChromeAlpha(Float.NaN, true), 1e-6f)
    }
}
