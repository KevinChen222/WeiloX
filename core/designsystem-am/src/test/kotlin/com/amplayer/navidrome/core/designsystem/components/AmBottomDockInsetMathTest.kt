package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmBottomDockInsetMathTest {

    @Test
    fun `resolveEffectiveDockNavigationBarBottom raises hidden pill to 16dp and preserves 16dp or larger untouched`() {
        assertEquals(16f, HIDDEN_PILL_MIN_BOTTOM_INSET_DP, 1e-4f)

        // Hidden pill (0dp) and shallow insets lift to 16dp -> 16dp + 4dp = 20dp floating clearance
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom(0.dp))
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom(8.dp))
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom(15.5.dp))

        // Standard gesture pill (16dp / 24dp) and 3-button nav bar (48dp) remain untouched
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom(16.dp))
        assertEquals(24.dp, resolveEffectiveDockNavigationBarBottom(24.dp))
        assertEquals(48.dp, resolveEffectiveDockNavigationBarBottom(48.dp))

        // Defensive guards against negative / non-finite values
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom((-10).dp))
        assertEquals(16.dp, resolveEffectiveDockNavigationBarBottom(Float.NaN.dp))
    }

    @Test
    fun `resolveEffectiveDockNavigationBarBottomPx matches Dp resolution across common densities`() {
        val densities = floatArrayOf(2.0f, 2.625f, 3.0f, 3.5f)
        for (density in densities) {
            val expectedMinFloat = 16f * density
            val expectedMinInt = (16f * density).toInt() // exact for 2.0, 2.625 (42), 3.0 (48), 3.5 (56)

            // Hidden pill: 0px -> 16dp in px
            assertEquals(expectedMinFloat, resolveEffectiveDockNavigationBarBottomPx(0f, density), 1e-3f)
            assertEquals(expectedMinInt, resolveEffectiveDockNavigationBarBottomPx(0, density))

            // Standard gesture pill (24dp): untouched
            val pill24Float = 24f * density
            val pill24Int = (24f * density).toInt()
            assertEquals(pill24Float, resolveEffectiveDockNavigationBarBottomPx(pill24Float, density), 1e-3f)
            assertEquals(pill24Int, resolveEffectiveDockNavigationBarBottomPx(pill24Int, density))

            // 3-button nav bar (48dp): untouched
            val nav48Float = 48f * density
            val nav48Int = (48f * density).toInt()
            assertEquals(nav48Float, resolveEffectiveDockNavigationBarBottomPx(nav48Float, density), 1e-3f)
            assertEquals(nav48Int, resolveEffectiveDockNavigationBarBottomPx(nav48Int, density))
        }

        // Non-finite or negative px inputs safely clamp to minInset
        assertEquals(48f, resolveEffectiveDockNavigationBarBottomPx(Float.NaN, 3f), 1e-3f)
        assertEquals(48f, resolveEffectiveDockNavigationBarBottomPx(-12f, 3f), 1e-3f)
        assertEquals(48, resolveEffectiveDockNavigationBarBottomPx(-12, 3f))
    }

    @Test
    fun `amBottomChromeHeight stays synchronized with effective nav bar bottom for browse list clearance`() {
        val hiddenEffective = resolveEffectiveDockNavigationBarBottom(0.dp)
        val gesture16Effective = resolveEffectiveDockNavigationBarBottom(16.dp)
        val threeButtonEffective = resolveEffectiveDockNavigationBarBottom(48.dp)

        val hiddenClearance = amBottomChromeHeight(
            showMiniPlayer = true,
            navigationBarBottom = hiddenEffective,
            tabBarHeight = 54.dp,
            miniPlayerHeight = 44.dp,
            gap = 7.dp,
            bottomMargin = 4.dp,
        )
        val gesture16Clearance = amBottomChromeHeight(
            showMiniPlayer = true,
            navigationBarBottom = gesture16Effective,
            tabBarHeight = 54.dp,
            miniPlayerHeight = 44.dp,
            gap = 7.dp,
            bottomMargin = 4.dp,
        )
        val threeButtonClearance = amBottomChromeHeight(
            showMiniPlayer = true,
            navigationBarBottom = threeButtonEffective,
            tabBarHeight = 54.dp,
            miniPlayerHeight = 44.dp,
            gap = 7.dp,
            bottomMargin = 4.dp,
        )

        assertEquals(gesture16Clearance, hiddenClearance)
        assertEquals(hiddenClearance + 32.dp, threeButtonClearance)
    }

    @Test
    fun `computeBottomDockEdgeScrimBounds with effective navBarBottomPx reaches physical screen bottom when pill is hidden`() {
        val density = 3f
        val containerHeightPx = 105f * density
        val barRowHeightPx = 54f * density
        val extraBottomBleedPx = 16f * density
        val dockBottomMarginPx = 4f * density

        val effectiveNavHiddenPx = resolveEffectiveDockNavigationBarBottomPx(0f, density)
        val physicalScreenBottomLocalY = containerHeightPx + effectiveNavHiddenPx + dockBottomMarginPx

        val boundsDark = computeBottomDockEdgeScrimBounds(
            containerHeightPx = containerHeightPx,
            barRowHeightPx = barRowHeightPx,
            navBarBottomPx = effectiveNavHiddenPx,
            extraBottomBleedPx = extraBottomBleedPx,
            isDark = true,
        )
        val boundsLight = computeBottomDockEdgeScrimBounds(
            containerHeightPx = containerHeightPx,
            barRowHeightPx = barRowHeightPx,
            navBarBottomPx = effectiveNavHiddenPx,
            extraBottomBleedPx = extraBottomBleedPx,
            isDark = false,
        )

        assertTrue(
            "Dark scrim bottomY (${boundsDark.bottomY}) must reach past physical screen bottom ($physicalScreenBottomLocalY)",
            boundsDark.bottomY >= physicalScreenBottomLocalY,
        )
        assertTrue(
            "Light scrim bottomY (${boundsLight.bottomY}) must reach past physical screen bottom ($physicalScreenBottomLocalY)",
            boundsLight.bottomY >= physicalScreenBottomLocalY,
        )
        assertEquals(containerHeightPx + 48f + 48f, boundsDark.bottomY, 1e-3f)
    }

    @Test
    fun `computeDockSearchImeLiftPx with effective navBarBottomPx prevents double-lift on hidden pill devices`() {
        val density = 3f
        val imeBottomPx = 900
        val extraGapPx = 18 // 6dp @ 3x
        val dockBottomMarginPx = 12 // 4dp @ 3x

        val effectiveHiddenPx = resolveEffectiveDockNavigationBarBottomPx(0, density)
        val effectivePill16Px = resolveEffectiveDockNavigationBarBottomPx(48, density)
        val effectiveThreeButtonPx = resolveEffectiveDockNavigationBarBottomPx(144, density)

        val liftHidden = computeDockSearchImeLiftPx(imeBottomPx, effectiveHiddenPx, extraGapPx)
        val liftPill16 = computeDockSearchImeLiftPx(imeBottomPx, effectivePill16Px, extraGapPx)
        val liftThreeButton = computeDockSearchImeLiftPx(imeBottomPx, effectiveThreeButtonPx, extraGapPx)

        // Hidden pill and 16dp gesture pill sit at identical resting height (20dp) and identical lifted height above IME
        assertEquals(liftPill16, liftHidden)

        // Total resting bottom + IME lift lands identically above the IME on every navigation mode (zero double-lift)
        val finalBottomHidden = effectiveHiddenPx + dockBottomMarginPx + liftHidden
        val finalBottomPill16 = effectivePill16Px + dockBottomMarginPx + liftPill16
        val finalBottomThreeButton = effectiveThreeButtonPx + dockBottomMarginPx + liftThreeButton
        assertEquals(finalBottomPill16, finalBottomHidden)
        assertTrue(
            "3-button and hidden-pill final lifted Y should match within 1px smooth-gap rounding",
            kotlin.math.abs(finalBottomThreeButton - finalBottomHidden) <= 1,
        )
    }
}
