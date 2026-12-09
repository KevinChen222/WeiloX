package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.Color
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
}
