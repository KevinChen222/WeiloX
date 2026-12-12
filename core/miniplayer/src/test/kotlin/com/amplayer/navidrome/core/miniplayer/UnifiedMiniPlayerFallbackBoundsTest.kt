package com.amplayer.navidrome.core.miniplayer

import com.amplayer.navidrome.core.designsystem.components.resolveEffectiveDockNavigationBarBottomPx
import org.junit.Assert.assertEquals
import org.junit.Test

class UnifiedMiniPlayerFallbackBoundsTest {

    @Test
    fun `computeDefaultMiniPlayerBottomMarginPx matches dock measured bottom across hidden pill and visible nav bars`() {
        val density = 3f
        val tabBarHeightPx = 54f * density
        val gapPx = 7f * density
        val dockBottomMarginPx = 4f * density

        // Hidden pill (0px) -> effective 16dp (48px) + 4dp (12px) = 60px
        val hiddenCompact = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = 0f,
            density = density,
            compactMode = true,
            tabBarHeightPx = tabBarHeightPx,
            bottomChromeGapPx = gapPx,
            dockBottomMarginPx = dockBottomMarginPx,
        )
        val hiddenStacked = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = 0f,
            density = density,
            compactMode = false,
            tabBarHeightPx = tabBarHeightPx,
            bottomChromeGapPx = gapPx,
            dockBottomMarginPx = dockBottomMarginPx,
        )
        assertEquals(20f * density, hiddenCompact, 1e-3f)
        assertEquals((54f + 7f + 20f) * density, hiddenStacked, 1e-3f)

        // 16dp pill -> exact 0.0px parity with hidden pill
        val pill16Compact = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = 16f * density,
            density = density,
            compactMode = true,
            tabBarHeightPx = tabBarHeightPx,
            bottomChromeGapPx = gapPx,
            dockBottomMarginPx = dockBottomMarginPx,
        )
        assertEquals(hiddenCompact, pill16Compact, 1e-3f)

        // 24dp pill -> untouched (24dp + 4dp = 28dp)
        val pill24Stacked = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = 24f * density,
            density = density,
            compactMode = false,
            tabBarHeightPx = tabBarHeightPx,
            bottomChromeGapPx = gapPx,
            dockBottomMarginPx = dockBottomMarginPx,
        )
        assertEquals((54f + 7f + 24f + 4f) * density, pill24Stacked, 1e-3f)

        // 48dp 3-button nav bar -> untouched (48dp + 4dp = 52dp)
        val threeBtnCompact = computeDefaultMiniPlayerBottomMarginPx(
            rawNavigationBarBottomPx = 48f * density,
            density = density,
            compactMode = true,
            tabBarHeightPx = tabBarHeightPx,
            bottomChromeGapPx = gapPx,
            dockBottomMarginPx = dockBottomMarginPx,
        )
        assertEquals(
            resolveEffectiveDockNavigationBarBottomPx(48f * density, density) + dockBottomMarginPx,
            threeBtnCompact,
            1e-3f,
        )
        assertEquals(52f * density, threeBtnCompact, 1e-3f)
    }
}
