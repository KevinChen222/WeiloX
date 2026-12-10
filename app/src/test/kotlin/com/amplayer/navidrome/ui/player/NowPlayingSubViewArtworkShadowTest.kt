package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.computeAmbientShadowAlpha
import com.amplayer.navidrome.core.designsystem.components.computeArtworkDropShadowParams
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

        // Already settled at 1.0f at 0.96f, 0.99f, 0.995f (handoff), and 1.0f -> 0.0% visual pop
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.96f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.99f), 1e-6f)
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.computeShadowProgress(0.995f), 1e-6f)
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

        // Exact 1:1 parity at 0.99f, 0.995f (handoff frame), and 1.0f (resting hero)
        for (p in listOf(0.96f, 0.99f, 0.995f, 1.0f)) {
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
            coverProgress = 0.995f,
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
        assertEquals(1f, atHeroPaused.widthFractionOfHero, 1e-5f)
        assertEquals(1f, atHeroPaused.heightFractionOfHero, 1e-5f)

        // Morph boundary thresholds and coverProgress inversion
        assertEquals(1f, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(0f), 1e-6f)
        assertEquals(0f, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(1f), 1e-6f)
        assertEquals(0.995f, NowPlayingSubViewCoverShadowMath.coverProgressFromDetailProgress(0.005f), 1e-6f)
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.0049f))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.005f))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.5f))
        assertTrue(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.995f))
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(0.9951f))
        assertFalse(NowPlayingSubViewCoverShadowMath.isMorphingDetailProgress(Float.NaN))
    }
}
