package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopProgressiveScrimTest {

    @Test
    fun `resolveTopProgressiveScrimTopAlpha lowers mist alpha when live blur is active`() {
        val blurredAlpha = resolveTopProgressiveScrimTopAlpha(isBlurActive = true)
        val fallbackAlpha = resolveTopProgressiveScrimTopAlpha(isBlurActive = false)

        assertEquals(TOP_PROGRESSIVE_SCRIM_BLURRED_TOP_ALPHA, blurredAlpha, 1e-5f)
        assertEquals(TOP_PROGRESSIVE_SCRIM_FALLBACK_TOP_ALPHA, fallbackAlpha, 1e-5f)
        assertTrue(
            "Blurred top scrim ($blurredAlpha) must be more translucent than static fallback ($fallbackAlpha)",
            blurredAlpha < fallbackAlpha,
        )
        assertTrue(blurredAlpha in 0.65f..0.85f)
        assertTrue(fallbackAlpha in 0.90f..0.98f)
    }

    @Test
    fun `buildTopProgressiveScrimBrush creates brushes for both blurred and fallback alphas`() {
        assertNotNull(buildTopProgressiveScrimBrush(baseColor = Color.White, startY = 0f, endY = 240f))
        assertNotNull(
            buildTopProgressiveScrimBrush(
                baseColor = Color.Black,
                startY = 0f,
                endY = 240f,
                topAlpha = TOP_PROGRESSIVE_SCRIM_BLURRED_TOP_ALPHA,
            ),
        )
    }

    @Test
    fun `progressiveScrimHeight covers top controls and feathers cleanly below them`() {
        for (statusBarTop in listOf(24.dp, 32.dp, 36.dp, 44.dp)) {
            val controlBottom = statusBarTop + AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight
            val scrimHeight = AmTopChromeMetrics.progressiveScrimHeight(statusBarTop)

            assertEquals(controlBottom + AmTopChromeMetrics.ProgressiveScrimOverhang, scrimHeight)
            assertTrue(
                "Progressive scrim overhang (${AmTopChromeMetrics.ProgressiveScrimOverhang}) should exceed legacy 18.dp",
                AmTopChromeMetrics.ProgressiveScrimOverhang > 18.dp,
            )
            // Keep the bottom edge of the left/right control row inside the active blur band
            // (<= 0.75 of total scrim height) so the gradient never fades out prematurely across controls.
            val controlBottomFraction = controlBottom.value / scrimHeight.value
            assertTrue(
                "Control bottom fraction ($controlBottomFraction) for statusBar=$statusBarTop should be <= 0.75f",
                controlBottomFraction <= 0.75f,
            )
        }
    }

    @Test
    fun `backdropMaxRecordContentHeight leaves ample apron headroom below progressive scrim`() {
        val scrimContentHeight =
            AmTopChromeMetrics.TopOffset + AmTopChromeMetrics.ControlRowHeight + AmTopChromeMetrics.ProgressiveScrimOverhang
        val recordContentHeight = AmTopChromeMetrics.backdropMaxRecordContentHeight()
        val headroomDp = recordContentHeight - scrimContentHeight

        // ProgressiveTopBlurNode extends the sampled backdrop downward by ~1.6 * sigma (~12-16dp for 12dp blur).
        // Require at least 32dp of headroom so the recorded backdrop never clips with a hard horizontal seam.
        assertTrue(
            "Backdrop record height ($recordContentHeight) must exceed scrim height ($scrimContentHeight) by >= 32.dp (actual: $headroomDp)",
            headroomDp >= 32.dp,
        )
    }

    @Test
    fun `resolveTopProgressiveScrimOverlayAlpha decouples mist alpha from blur alpha when overridden`() {
        assertEquals(0.75f, resolveTopProgressiveScrimOverlayAlpha(blurAlpha = 0.75f, overlayAlphaOverride = null), 1e-5f)
        assertEquals(0f, resolveTopProgressiveScrimOverlayAlpha(blurAlpha = 1f, overlayAlphaOverride = 0f), 1e-5f)
        assertEquals(0.42f, resolveTopProgressiveScrimOverlayAlpha(blurAlpha = 1f, overlayAlphaOverride = 0.42f), 1e-5f)
        assertEquals(1f, resolveTopProgressiveScrimOverlayAlpha(blurAlpha = 0f, overlayAlphaOverride = 1.5f), 1e-5f)
        assertEquals(0f, resolveTopProgressiveScrimOverlayAlpha(blurAlpha = Float.NaN, overlayAlphaOverride = null), 1e-5f)
    }
}
