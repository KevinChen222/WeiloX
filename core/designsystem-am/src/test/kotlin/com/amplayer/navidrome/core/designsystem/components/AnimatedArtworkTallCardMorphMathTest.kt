package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkTallCardMorphMathTest {

    private val startRect = Rect(0f, 0f, 1080f, 2400f)
    private val endRect = Rect(60f, 180f, 234f, 354f) // 174x174 compact 1:1 square

    @Test
    fun `collapse morph keeps resting flush 0dp detaches to 44dp and crossfades anchored square over 0_70-0_98`() {
        val rest = AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = 0f,
            direction = TallCardMorphDirection.COLLAPSE_TO_SQUARE,
            startRect = startRect,
            endRect = endRect,
        )
        assertEquals(0f, rest.cornerRadiusDp, 1e-4f)
        assertEquals(startRect, rest.cardRect)
        assertEquals(1f, rest.tallCardAlpha, 1e-4f)
        assertEquals(0f, rest.squareArtworkAlpha, 1e-4f)
        assertEquals(1f, rest.fullBleedChromeAlpha, 1e-4f)
        assertEquals(1f, rest.tallCardContentScale, 1e-4f)
        assertEquals(0f, rest.borderAlpha, 1e-4f)

        assertEquals(0.18f, AnimatedArtworkTallCardMorphMath.CORNER_DETACH_RAMP_SPAN, 1e-5f)

        // Within the widened [0.001, 0.181] detach ramp, corners ease smoothly out of flush 0dp
        val earlyDetach = AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = 0.05f,
            direction = TallCardMorphDirection.COLLAPSE_TO_SQUARE,
            startRect = startRect,
            endRect = endRect,
        )
        assertTrue(
            "Early detach corner (${earlyDetach.cornerRadiusDp}) should ramp gently from 0dp without snapping",
            earlyDetach.cornerRadiusDp in 5f..12f,
        )
        assertEquals(1f, earlyDetach.tallCardAlpha, 1e-4f)
        assertEquals(0f, earlyDetach.squareArtworkAlpha, 1e-4f)

        val midDetach = AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = 0.10f,
            direction = TallCardMorphDirection.COLLAPSE_TO_SQUARE,
            startRect = startRect,
            endRect = endRect,
        )
        assertTrue(
            "Mid detach corner (${midDetach.cornerRadiusDp}) should increase monotonically over earlyDetach (${earlyDetach.cornerRadiusDp})",
            midDetach.cornerRadiusDp > earlyDetach.cornerRadiusDp && midDetach.cornerRadiusDp in 18f..28f,
        )

        val detached = AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = 0.20f,
            direction = TallCardMorphDirection.COLLAPSE_TO_SQUARE,
            startRect = startRect,
            endRect = endRect,
        )
        assertEquals(36.8f, detached.cornerRadiusDp, 0.5f)
        assertEquals(1f, detached.tallCardAlpha, 1e-4f)
        assertEquals(0f, detached.squareArtworkAlpha, 1e-4f)

        // Mid-flight: tall card stays opaque, square stays hidden until 0.70
        val mid = AnimatedArtworkTallCardMorphMath.evaluate(0.50f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertEquals(26f, mid.cornerRadiusDp, 0.5f)
        assertEquals(1f, mid.tallCardAlpha, 1e-4f)
        assertEquals(0f, mid.squareArtworkAlpha, 1e-4f)
        assertEquals(0f, mid.fullBleedChromeAlpha, 1e-4f)
        // Square anchored strictly to (cardRect.left, cardRect.top, cardRect.width)
        assertEquals(mid.cardRect.left, mid.squareRect.left, 1e-4f)
        assertEquals(mid.cardRect.top, mid.squareRect.top, 1e-4f)
        assertEquals(mid.cardRect.width, mid.squareRect.width, 1e-4f)
        assertEquals(mid.cardRect.width, mid.squareRect.height, 1e-4f)
        assertEquals(mid.cardRect.width / startRect.width, mid.tallCardContentScale, 1e-4f)

        // Crossfade overlap window [0.70, 0.98]: square fades in [0.70, 0.96], tall fades out [0.74, 0.98]
        val at70 = AnimatedArtworkTallCardMorphMath.evaluate(0.70f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertEquals(0f, at70.squareArtworkAlpha, 1e-4f)
        assertEquals(1f, at70.tallCardAlpha, 1e-4f)

        val at84 = AnimatedArtworkTallCardMorphMath.evaluate(0.84f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertTrue("Square should be mid fade-in at 0.84 (${at84.squareArtworkAlpha})", at84.squareArtworkAlpha in 0.45f..0.65f)
        assertTrue("Tall card should still be strongly visible at 0.84 (${at84.tallCardAlpha})", at84.tallCardAlpha in 0.55f..0.80f)

        val at96 = AnimatedArtworkTallCardMorphMath.evaluate(0.96f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertEquals(1f, at96.squareArtworkAlpha, 1e-4f)
        assertTrue("Tall card finishes fading out at 0.98", at96.tallCardAlpha in 0f..0.10f)

        val landed = AnimatedArtworkTallCardMorphMath.evaluate(1f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertEquals(endRect, landed.cardRect)
        assertEquals(endRect, landed.squareRect)
        assertEquals(8f, landed.cornerRadiusDp, 1e-4f)
        assertEquals(0f, landed.tallCardAlpha, 1e-4f)
        assertEquals(1f, landed.squareArtworkAlpha, 1e-4f)
        assertEquals(AnimatedArtworkTallCardMorphMath.DEFAULT_END_BORDER_ALPHA, landed.borderAlpha, 1e-4f)
    }

    @Test
    fun `expand morph fades tall card in across 0_85-0_45 fades square out across 0_80-0_42 and reveals chrome near landing`() {
        val startCompact = AnimatedArtworkTallCardMorphMath.evaluate(
            collapseProgress = 1f,
            direction = TallCardMorphDirection.EXPAND_TO_FULL_BLEED,
            startRect = startRect,
            endRect = endRect,
        )
        assertEquals(0f, startCompact.tallCardAlpha, 1e-4f)
        assertEquals(1f, startCompact.squareArtworkAlpha, 1e-4f)
        assertEquals(0f, startCompact.fullBleedChromeAlpha, 1e-4f)

        // Tall card begins fade-in at 0.85, midpoint at 0.65, full by 0.45
        val at85 = AnimatedArtworkTallCardMorphMath.evaluate(0.85f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(0f, at85.tallCardAlpha, 1e-4f)
        assertEquals(1f, at85.squareArtworkAlpha, 1e-4f)

        val at65 = AnimatedArtworkTallCardMorphMath.evaluate(0.65f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(0.5f, at65.tallCardAlpha, 1e-3f)
        assertTrue("Square should still be visible mid-crossfade (${at65.squareArtworkAlpha})", at65.squareArtworkAlpha in 0.50f..0.75f)
        assertEquals(0f, at65.fullBleedChromeAlpha, 1e-4f)

        val at45 = AnimatedArtworkTallCardMorphMath.evaluate(0.45f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(1f, at45.tallCardAlpha, 1e-4f)
        assertTrue("Square almost gone at 0.45 (${at45.squareArtworkAlpha})", at45.squareArtworkAlpha in 0f..0.05f)

        val at42 = AnimatedArtworkTallCardMorphMath.evaluate(0.42f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(0f, at42.squareArtworkAlpha, 1e-4f)
        assertEquals(0f, at42.fullBleedChromeAlpha, 1e-4f)

        // Chrome reveals near landing across [0.35, 0.05]
        val at20 = AnimatedArtworkTallCardMorphMath.evaluate(0.20f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(0.5f, at20.fullBleedChromeAlpha, 1e-3f)
        val at05 = AnimatedArtworkTallCardMorphMath.evaluate(0.05f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect)
        assertEquals(1f, at05.fullBleedChromeAlpha, 1e-4f)

        // Open-progress wrapper maps openProgress = 0.35 identically to collapseProgress = 0.65
        val openFrame = AnimatedArtworkTallCardMorphMath.evaluateFromOpenProgress(
            openProgress = 0.35f,
            isOpening = true,
            startRect = startRect,
            endRect = endRect,
        )
        assertEquals(at65.tallCardAlpha, openFrame.tallCardAlpha, 1e-4f)
        assertEquals(at65.squareArtworkAlpha, openFrame.squareArtworkAlpha, 1e-4f)
    }

    @Test
    fun `dynamic shared cover and tall card helpers cover cached opening dragging closing and static no-op`() {
        // Static album/song (dynamicBlend = 0f) keeps shared cover at 1f and tall card at 0f
        for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(p, 0f, true, false, false), 1e-5f)
            assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(p, 0f, false, true, false), 1e-5f)
            assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(p, 0f, false, false, true), 1e-5f)
            assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(p, 0f, true, false, false), 1e-5f)
        }

        // Cached OPENING (openProgress: 0 -> 1): tall card IN [0.15, 0.55], 1:1 square OUT [0.20, 0.58]
        assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(0.10f, 1f, true, false, false), 1e-4f)
        assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.10f, 1f, true, false, false), 1e-4f)
        assertTrue(AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.35f, 1f, true, false, false) in 0.45f..0.55f)
        assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(0.60f, 1f, true, false, false), 1e-4f)
        assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.60f, 1f, true, false, false), 1e-4f)

        // DRAGGING: static square suppressed (0f), tall card fully visible (1f)
        assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(0.82f, 1f, false, true, false), 1e-4f)
        assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.82f, 1f, false, true, false), 1e-4f)

        // CLOSING (openProgress: 1 -> 0): square stays 0f down to 0.30, fades in [0.30, 0.04]; tall fades out [0.26, 0.02]
        assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(0.35f, 1f, false, false, true), 1e-4f)
        assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.35f, 1f, false, false, true), 1e-4f)
        assertEquals(1f, AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(0.03f, 1f, false, false, true), 1e-4f)
        assertEquals(0f, AnimatedArtworkTallCardMorphMath.computeDynamicTallCardAlpha(0.01f, 1f, false, false, true), 1e-4f)

        // NaN safety
        val nanFrame = AnimatedArtworkTallCardMorphMath.evaluate(Float.NaN, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertEquals(0f, nanFrame.collapseProgress, 1e-5f)
        assertEquals(0f, nanFrame.cornerRadiusDp, 1e-5f)
    }

    @Test
    fun `no transparency dip occurs across full 100-step sweep in either direction`() {
        for (dir in TallCardMorphDirection.entries) {
            for (step in 0..100) {
                val p = step / 100f
                val f = AnimatedArtworkTallCardMorphMath.evaluate(p, dir, startRect, endRect)
                assertTrue("max(tall=${f.tallCardAlpha}, square=${f.squareArtworkAlpha}) must stay >= 0.55 at p=$p ($dir)", maxOf(f.tallCardAlpha, f.squareArtworkAlpha) >= 0.55f)
                assertTrue(f.tallCardAlpha in 0f..1f && f.squareArtworkAlpha in 0f..1f && f.fullBleedChromeAlpha in 0f..1f)
                assertEquals(1f, f.meltTailAlpha, 1e-5f)
            }
        }
    }

    @Test
    fun `NowPlayingSubView collapse accelerates bottom contraction fades meltTail early and completes handoff cleanly`() {
        val profile = TallCardMorphProfile.NowPlayingSubView

        val at0 = AnimatedArtworkTallCardMorphMath.evaluate(0f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(startRect, at0.cardRect)
        assertEquals(1f, at0.meltTailAlpha, 1e-5f)

        val at12 = AnimatedArtworkTallCardMorphMath.evaluate(0.12f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(1f, at12.meltTailAlpha, 1e-5f)

        // At p = 0.50, bottomP = 1 - 0.25 = 0.75 (>75% bottom contraction) and meltTail is almost gone
        val at50 = AnimatedArtworkTallCardMorphMath.evaluate(0.50f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        val defaultAt50 = AnimatedArtworkTallCardMorphMath.evaluate(0.50f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect)
        assertTrue(
            "NowPlayingSubView bottom (${at50.cardRect.bottom}) must contract far ahead of linear (${defaultAt50.cardRect.bottom})",
            at50.cardRect.bottom < defaultAt50.cardRect.bottom - 400f,
        )
        assertTrue("Bottom must remain >= top + width", at50.cardRect.bottom >= at50.cardRect.top + at50.cardRect.width - 1e-3f)
        assertTrue("meltTailAlpha at 0.50 should be nearly faded (${at50.meltTailAlpha})", at50.meltTailAlpha in 0f..0.05f)

        // By p = 0.54 meltTail is completely faded; by p = 0.62 (lyrics reveal start) card is nearly 1:1 square
        val at54 = AnimatedArtworkTallCardMorphMath.evaluate(0.54f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(0f, at54.meltTailAlpha, 1e-5f)

        val at62 = AnimatedArtworkTallCardMorphMath.evaluate(0.62f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        val aspectAt62 = at62.cardRect.height / at62.cardRect.width
        assertTrue("Card should be nearly square by p=0.62 before lyrics fade in (aspect=$aspectAt62)", aspectAt62 <= 1.08f)
        assertEquals(0f, at62.meltTailAlpha, 1e-5f)

        // Shifted handoff windows: square in [0.48, 0.78], tall out [0.56, 0.84]
        val at48 = AnimatedArtworkTallCardMorphMath.evaluate(0.48f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(0f, at48.squareArtworkAlpha, 1e-5f)
        assertEquals(1f, at48.tallCardAlpha, 1e-5f)

        val at78 = AnimatedArtworkTallCardMorphMath.evaluate(0.78f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(1f, at78.squareArtworkAlpha, 1e-5f)

        val at84 = AnimatedArtworkTallCardMorphMath.evaluate(0.84f, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
        assertEquals(0f, at84.tallCardAlpha, 1e-5f)
        assertEquals(1f, at84.squareArtworkAlpha, 1e-5f)

        // Full sweep invariants: bottom >= top + width and zero transparency dip
        for (step in 0..100) {
            val p = step / 100f
            val f = AnimatedArtworkTallCardMorphMath.evaluate(p, TallCardMorphDirection.COLLAPSE_TO_SQUARE, startRect, endRect, profile = profile)
            assertTrue("bottom >= top + width at p=$p", f.cardRect.bottom >= f.cardRect.top + f.cardRect.width - 1e-3f)
            assertTrue("max alpha >= 0.55 at p=$p", maxOf(f.tallCardAlpha, f.squareArtworkAlpha) >= 0.55f)
        }
    }

    @Test
    fun `NowPlayingSubView expand keeps opaque square base fades meltTail smoothly over 0_90-0_50 and eliminates ghosting below 0_74`() {
        val profile = TallCardMorphProfile.NowPlayingSubView

        // Frame 1 (p in [0.90, 1.00]): meltTailAlpha stays 0f so no dark bottom block attaches to the compact card
        val at100 = AnimatedArtworkTallCardMorphMath.evaluate(1.00f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(0f, at100.tallCardAlpha, 1e-5f)
        assertEquals(1f, at100.squareArtworkAlpha, 1e-5f)
        assertEquals(0f, at100.meltTailAlpha, 1e-5f)

        val at98 = AnimatedArtworkTallCardMorphMath.evaluate(0.98f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(0f, at98.tallCardAlpha, 1e-5f)
        assertEquals(1f, at98.squareArtworkAlpha, 1e-5f)
        assertEquals(0f, at98.meltTailAlpha, 1e-5f)

        // Mid tall-card fade-in (p = 0.90): underlying 1:1 square remains 100% opaque while meltTail has not yet darkened
        val at90 = AnimatedArtworkTallCardMorphMath.evaluate(0.90f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertTrue("tallCardAlpha should be mid fade-in at 0.90 (${at90.tallCardAlpha})", at90.tallCardAlpha in 0.45f..0.70f)
        assertEquals("Underlying 1:1 square must stay 100% opaque during tall fade-in", 1f, at90.squareArtworkAlpha, 1e-5f)
        assertEquals("meltTailAlpha must still be 0f at 0.90", 0f, at90.meltTailAlpha, 1e-5f)

        // At p = 0.84: tall card reaches 1f BEFORE square starts fading out -> zero translucent cutout
        val at84 = AnimatedArtworkTallCardMorphMath.evaluate(0.84f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(1f, at84.tallCardAlpha, 1e-5f)
        assertEquals(1f, at84.squareArtworkAlpha, 1e-5f)
        assertTrue("meltTailAlpha should begin gentle ramp by 0.84 (${at84.meltTailAlpha})", at84.meltTailAlpha in 0.02f..0.12f)

        val at79 = AnimatedArtworkTallCardMorphMath.evaluate(0.79f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(1f, at79.tallCardAlpha, 1e-5f)
        assertEquals(0.5f, at79.squareArtworkAlpha, 1e-3f)

        val at74 = AnimatedArtworkTallCardMorphMath.evaluate(0.74f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(1f, at74.tallCardAlpha, 1e-5f)
        assertEquals(0f, at74.squareArtworkAlpha, 1e-5f)

        // meltTailAlpha midpoint at p = 0.70 and full 1f at p <= 0.50
        val at70 = AnimatedArtworkTallCardMorphMath.evaluate(0.70f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(0.5f, at70.meltTailAlpha, 1e-3f)
        val at50 = AnimatedArtworkTallCardMorphMath.evaluate(0.50f, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
        assertEquals(1f, at50.meltTailAlpha, 1e-5f)

        // Strictly zero dual-layer ghosting across [0.00, 0.74] and full meltTail across [0.00, 0.50]
        for (step in 0..74) {
            val p = step / 100f
            val f = AnimatedArtworkTallCardMorphMath.evaluate(p, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
            assertEquals("tallCardAlpha must stay 1f for p=$p", 1f, f.tallCardAlpha, 1e-5f)
            assertEquals("squareArtworkAlpha must be 0f for p=$p", 0f, f.squareArtworkAlpha, 1e-5f)
            if (step <= 50) {
                assertEquals("meltTailAlpha must be 1f for p=$p", 1f, f.meltTailAlpha, 1e-5f)
            }
        }

        // Full [0, 1] sweep: 100% opaque composite (zero cutout) and monotonic meltTail fade-in as p: 1 -> 0
        var prevMelt = 0f
        for (step in 100 downTo 0) {
            val p = step / 100f
            val f = AnimatedArtworkTallCardMorphMath.evaluate(p, TallCardMorphDirection.EXPAND_TO_FULL_BLEED, startRect, endRect, profile = profile)
            val combinedAlpha = 1f - (1f - f.tallCardAlpha) * (1f - f.squareArtworkAlpha)
            assertEquals("max(tall, square) must stay strictly 1.0f at p=$p", 1f, maxOf(f.tallCardAlpha, f.squareArtworkAlpha), 1e-5f)
            assertEquals("SrcOver combined opacity must stay strictly 1.0f at p=$p", 1f, combinedAlpha, 1e-5f)
            assertTrue("meltTailAlpha must rise monotonically as p -> 0 at p=$p ($prevMelt -> ${f.meltTailAlpha})", f.meltTailAlpha >= prevMelt - 1e-5f)
            prevMelt = f.meltTailAlpha
        }
    }
}
