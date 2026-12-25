package com.amplayer.navidrome.ui.navigation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.jelly.JellyZoomPhase
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.ui.LibrarySubPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorCardTransitionMathTest {

    private val source = AnchorCardHostRect(
        left = 100f,
        top = 200f,
        right = 300f,
        bottom = 400f,
        cornerRadiusDp = 16f,
    )

    @Test
    fun anchorRevealRectLinearLerpReachesExactMidpoint() {
        val start = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 0f,
        )
        assertEquals(Rect(100f, 200f, 300f, 400f), start)

        val midpoint = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 0.5f,
        )
        // Physics spring drives pacing only: every edge is a direct linear lerp, so 0.5f is the
        // exact geometric midpoint between the source card and the full viewport on all edges.
        assertEquals(Rect(50f, 100f, 690f, 1400f), midpoint)

        val end = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = 1f,
        )
        assertEquals(Rect(0f, 0f, 1080f, 2400f), end)

        val nan = AnchorCardTransitionSpec.anchorRevealRect(
            source = source,
            fullWidth = 1080f,
            fullHeight = 2400f,
            expandFraction = Float.NaN,
        )
        assertEquals("NaN must collapse to the source card rect", start, nan)
    }

    @Test
    fun anchorRevealCornerDpRisesPeeksHoldsThenRelaxesToSquare() {
        assertEquals(16f, AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0f), 1e-4f)
        val early = AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.175f)
        assertTrue(early > 16f && early < AnchorCardTransitionSpec.PEAK_CORNER_DP)
        assertEquals(
            AnchorCardTransitionSpec.PEAK_CORNER_DP,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.35f),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.PEAK_CORNER_DP,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, AnchorCardTransitionSpec.CORNER_RELAX_START),
            1e-4f,
        )
        val relaxing = AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 0.9f)
        assertTrue(relaxing > 0f && relaxing < AnchorCardTransitionSpec.PEAK_CORNER_DP)
        assertEquals(0f, AnchorCardTransitionSpec.anchorRevealCornerDp(16f, 1f), 1e-4f)
        assertEquals(
            "NaN must read as a fully collapsed card",
            16f,
            AnchorCardTransitionSpec.anchorRevealCornerDp(16f, Float.NaN),
            1e-4f,
        )
    }

    @Test
    fun anchorCardContentAlphaUsesOverlappingRampsForOpeningAndClosing() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardContentAlpha(0f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardContentAlpha(0.12f), 1e-4f)
        assertEquals(0.5f, AnchorCardTransitionSpec.anchorCardContentAlpha(0.31f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorCardContentAlpha(0.50f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorCardContentAlpha(0.8f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardContentAlpha(Float.NaN), 1e-4f)

        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(0.26f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(0.55f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(0.84f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(1f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(Float.NaN, isClosing = true),
            1e-4f,
        )
    }

    @Test
    fun anchorCardShellAlphaAndSourceBridgeFadeCleanly() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardShellAlpha(0f), 1e-4f)
        assertEquals(0.5f, AnchorCardTransitionSpec.anchorCardShellAlpha(0.08f), 1e-4f)
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardShellAlpha(
                AnchorCardTransitionSpec.LIST_ROW_HANDOFF_OPEN_END,
            ),
            1e-4f,
        )
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorCardShellAlpha(0.14f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardShellAlpha(
                AnchorCardTransitionSpec.LIST_ROW_HANDOFF_CLOSE_END,
                isClosing = true,
            ),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorCardShellAlpha(1f), 1e-4f)
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorCardShellAlpha(0f, hasSourceBridge = true),
            1e-4f,
        )

        assertEquals(1f, AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0f), 1e-4f)
        assertEquals(0.5f, AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.275f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.55f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorSourceBridgeAlpha(1f), 1e-4f)
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(Float.NaN),
            1e-4f,
        )

        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.05f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.365f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.68f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(Float.NaN, isClosing = true),
            1e-4f,
        )
    }

    @Test
    fun listRowShellAndSourceCardAlphaHandoffKeepsSourceOpaqueForZeroFlash() {
        // Non-bridged list rows stay at alpha = 1f on every frame so neither row text nor grouped
        // card dividers ever pop or dip via SrcOver compositing: shell + (1 - shell) * 1.0 == 1.0.
        for (i in 0..100) {
            val fraction = i / 100f
            val openShell = AnchorCardTransitionSpec.anchorCardShellAlpha(
                expandFraction = fraction,
                hasSourceBridge = false,
                isClosing = false,
            )
            val openSource = AnchorCardTransitionSpec.anchorSourceCardAlpha(
                expandFraction = fraction,
                hasSourceBridge = false,
                isClosing = false,
            )
            assertEquals("List row source stays opaque on open at $fraction", 1f, openSource, 1e-4f)
            assertEquals(
                "SrcOver coverage must stay 1.0 on open at $fraction",
                1f,
                openShell + (1f - openShell) * openSource,
                1e-4f,
            )

            val closeShell = AnchorCardTransitionSpec.anchorCardShellAlpha(
                expandFraction = fraction,
                hasSourceBridge = false,
                isClosing = true,
            )
            val closeSource = AnchorCardTransitionSpec.anchorSourceCardAlpha(
                expandFraction = fraction,
                hasSourceBridge = false,
                isClosing = true,
            )
            assertEquals("List row source stays opaque on close at $fraction", 1f, closeSource, 1e-4f)
            assertEquals(
                "SrcOver coverage must stay 1.0 on close at $fraction",
                1f,
                closeShell + (1f - closeShell) * closeSource,
                1e-4f,
            )
        }
        // Closing destination content finishes fading before the list-row shell dissolves away.
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorCardContentAlpha(0.26f, isClosing = true),
            1e-4f,
        )
        assertTrue(
            AnchorCardTransitionSpec.anchorCardShellAlpha(0.26f, hasSourceBridge = false, isClosing = true) > 0.95f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorSourceCardAlpha(Float.NaN, false, false),
            1e-4f,
        )
    }

    @Test
    fun heroCardWithSourceBridgeKeepsShellOpaqueAndHidesSourceCard() {
        for (i in 0..100) {
            val fraction = i / 100f
            assertEquals(
                "Bridged hero source card must stay hidden at $fraction",
                0f,
                AnchorCardTransitionSpec.anchorSourceCardAlpha(fraction, true, false),
                1e-4f,
            )
            assertEquals(
                0f,
                AnchorCardTransitionSpec.anchorSourceCardAlpha(fraction, true, true),
                1e-4f,
            )
            assertEquals(
                "Bridged hero shell must stay opaque at $fraction",
                1f,
                AnchorCardTransitionSpec.anchorCardShellAlpha(fraction, true),
                1e-4f,
            )
        }
    }

    @Test
    fun crossDissolveNeverOpensADarkVoidOnOpenOrClose() {
        var fraction = 0f
        while (fraction <= 1.0001f) {
            val openBrightness = maxOf(
                AnchorCardTransitionSpec.anchorCardContentAlpha(fraction),
                AnchorCardTransitionSpec.anchorSourceBridgeAlpha(fraction),
            )
            val closeBrightness = maxOf(
                AnchorCardTransitionSpec.anchorCardContentAlpha(fraction, isClosing = true),
                AnchorCardTransitionSpec.anchorSourceBridgeAlpha(fraction, isClosing = true),
            )
            assertTrue(
                "Opening cross-dissolve dropped to $openBrightness at $fraction",
                openBrightness >= 0.25f,
            )
            assertTrue(
                "Closing cross-dissolve dropped to $closeBrightness at $fraction",
                closeBrightness >= 0.25f,
            )
            fraction += 0.05f
        }
        assertTrue(
            "The mid-flight 0.50f frame must stay lit",
            maxOf(
                AnchorCardTransitionSpec.anchorCardContentAlpha(0.50f),
                AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.50f),
            ) > 0.35f,
        )
        assertTrue(
            "The closing 0.50f frame must stay lit",
            maxOf(
                AnchorCardTransitionSpec.anchorCardContentAlpha(0.50f, isClosing = true),
                AnchorCardTransitionSpec.anchorSourceBridgeAlpha(0.50f, isClosing = true),
            ) > 0.35f,
        )
    }

    @Test
    fun anchorHeroEditorialAlphaFadesOutSymmetricallyByThirtySixPercent() {
        assertEquals(1f, AnchorCardTransitionSpec.anchorHeroEditorialAlpha(0f), 1e-4f)
        assertEquals(0.5f, AnchorCardTransitionSpec.anchorHeroEditorialAlpha(0.18f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorHeroEditorialAlpha(0.36f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorHeroEditorialAlpha(1f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorHeroEditorialAlpha(Float.NaN), 1e-4f)

        var fraction = 0f
        while (fraction < 0.36f) {
            val next = fraction + 0.02f
            assertTrue(
                "Editorial fade must be monotonic",
                AnchorCardTransitionSpec.anchorHeroEditorialAlpha(next) <=
                    AnchorCardTransitionSpec.anchorHeroEditorialAlpha(fraction) + 1e-4f,
            )
            assertEquals(
                "Editorial fade must be symmetric around the ramp",
                1f,
                AnchorCardTransitionSpec.anchorHeroEditorialAlpha(fraction) +
                    AnchorCardTransitionSpec.anchorHeroEditorialAlpha(0.36f - fraction),
                1e-4f,
            )
            fraction = next
        }
    }

    @Test
    fun anchorSourceTopChromeAlphaFadesOutByFortyFourPercent() {
        assertEquals(1f, AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(0f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(0.44f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(1f), 1e-4f)
        assertEquals(
            "NaN must read as a fully visible source chrome",
            1f,
            AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(Float.NaN),
            1e-4f,
        )

        var previous = AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(0f)
        for (i in 1..44) {
            val fraction = i / 100f
            val current = AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(fraction)
            assertTrue(
                "Top chrome fade must be monotonic at $fraction",
                current <= previous + 1e-4f,
            )
            previous = current
        }
    }

    @Test
    fun anchorListRowBridgeAlphaOpensAndClosesWithoutGaps() {
        // Opening: fully visible on the source row, gone by 28%.
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0f, isClosing = false),
            1e-4f,
        )
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0.14f, isClosing = false),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0.28f, isClosing = false),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(1f, isClosing = false),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(Float.NaN, isClosing = false),
            1e-4f,
        )

        // Closing: held through 4%, fully faded out by 45%.
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0.04f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0.5f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0.245f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(0.45f, isClosing = true),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorListRowBridgeAlpha(1f, isClosing = true),
            1e-4f,
        )

        var previousOpen = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
            0f,
            isClosing = false,
        )
        for (i in 1..28) {
            val fraction = i / 100f
            val current = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                fraction,
                isClosing = false,
            )
            assertTrue(
                "Opening row bridge must be monotonic at $fraction",
                current <= previousOpen + 1e-4f,
            )
            previousOpen = current
        }

        var previousClose = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
            0f,
            isClosing = true,
        )
        for (i in 1..45) {
            val fraction = i / 100f
            val current = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                fraction,
                isClosing = true,
            )
            assertTrue(
                "Closing row bridge must be monotonic at $fraction",
                current <= previousClose + 1e-4f,
            )
            previousClose = current
        }
    }

    @Test
    fun bridgedShellStaysFullyOpaqueForEveryExpandFraction() {
        for (i in 0..100) {
            val fraction = i / 100f
            assertEquals(
                "Bridged shell must stay 100% opaque at $fraction",
                1f,
                AnchorCardTransitionSpec.anchorCardShellAlpha(
                    expandFraction = fraction,
                    hasSourceBridge = true,
                ),
                1e-4f,
            )
            assertEquals(
                0f,
                AnchorCardTransitionSpec.anchorSourceCardAlpha(
                    expandFraction = fraction,
                    hasSourceBridge = true,
                    isClosing = false,
                ),
                1e-4f,
            )
            assertEquals(
                0f,
                AnchorCardTransitionSpec.anchorSourceCardAlpha(
                    expandFraction = fraction,
                    hasSourceBridge = true,
                    isClosing = true,
                ),
                1e-4f,
            )
        }
    }

    @Test
    fun anchorContentTranslationLandsAtRestAndCompensatesStatusBarMidFlight() {
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorContentTranslationY(
                revealTop = 0f,
                statusBarTopPx = 72f,
                expandFraction = 1f,
            ),
            1e-4f,
        )
        assertEquals(
            12f,
            AnchorCardTransitionSpec.anchorContentTranslationY(
                revealTop = 24f,
                statusBarTopPx = 24f,
                expandFraction = 0.5f,
            ),
            1e-4f,
        )
        assertEquals(
            -12f,
            AnchorCardTransitionSpec.anchorContentTranslationY(
                revealTop = 0f,
                statusBarTopPx = 24f,
                expandFraction = 0.5f,
            ),
            1e-4f,
        )
        assertEquals(
            -24f,
            AnchorCardTransitionSpec.anchorContentTranslationY(
                revealTop = 0f,
                statusBarTopPx = 24f,
                expandFraction = 0f,
            ),
            1e-4f,
        )
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorContentTranslationY(
                revealTop = Float.NaN,
                statusBarTopPx = Float.NaN,
                expandFraction = 1f,
            ),
            1e-4f,
        )
    }

    @Test
    fun anchorContentScaleLinearLerpsFromHeroWidthOrListRowFloor() {
        assertEquals(
            AnchorCardTransitionSpec.LIST_ROW_MIN_CONTENT_SCALE,
            AnchorCardTransitionSpec.anchorContentScale(source, fullWidth = 1080f, expandFraction = 0f),
            1e-4f,
        )
        assertEquals(
            0.96f,
            AnchorCardTransitionSpec.anchorContentScale(source, fullWidth = 1080f, expandFraction = 0.5f),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorContentScale(source, fullWidth = 1080f, expandFraction = 1f),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.LIST_ROW_MIN_CONTENT_SCALE,
            AnchorCardTransitionSpec.anchorContentScale(source, fullWidth = Float.NaN, expandFraction = 0f),
            1e-4f,
        )

        val hero = source.copy(left = 135f, right = 945f, isHeroCard = true)
        assertEquals(
            0.75f,
            AnchorCardTransitionSpec.anchorContentScale(hero, fullWidth = 1080f, expandFraction = 0f),
            1e-4f,
        )
        assertEquals(
            0.875f,
            AnchorCardTransitionSpec.anchorContentScale(hero, fullWidth = 1080f, expandFraction = 0.5f),
            1e-4f,
        )

        val wideHero = source.copy(left = 0f, right = 1080f, isHeroCard = true)
        assertEquals(
            AnchorCardTransitionSpec.HERO_CARD_MAX_START_SCALE,
            AnchorCardTransitionSpec.anchorContentScale(wideHero, fullWidth = 1080f, expandFraction = 0f),
            1e-4f,
        )

        val narrowHero = source.copy(left = 400f, right = 600f, isHeroCard = true)
        assertEquals(
            AnchorCardTransitionSpec.HERO_CARD_MIN_CONTENT_SCALE,
            AnchorCardTransitionSpec.anchorContentScale(narrowHero, fullWidth = 1080f, expandFraction = 0f),
            1e-4f,
        )
    }

    @Test
    fun anchorCardElevationAndSurfaceBlendPeakAndSettle() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardElevationDp(0f), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.CARD_MAX_ELEVATION_DP,
            AnchorCardTransitionSpec.anchorCardElevationDp(0.5f),
            1e-4f,
        )
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardElevationDp(1f), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorCardElevationDp(Float.NaN), 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorSurfaceBlendFraction(0f), 1e-4f)
        assertEquals(0.5f, AnchorCardTransitionSpec.anchorSurfaceBlendFraction(0.275f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorSurfaceBlendFraction(0.55f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorSurfaceBlendFraction(1f), 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorSurfaceBlendFraction(Float.NaN),
            1e-4f,
        )
    }

    @Test
    fun anchorContentFollowOffsetDriftsFromSourceCenterAndSettlesAtRest() {
        // Source card center at y=1000 against a 2400px viewport center (1200): -200 * 0.12 = -24.
        val nearCenter = AnchorCardHostRect(0f, 900f, 100f, 1100f, 8f)
        val offsetAtStart = AnchorCardTransitionSpec.anchorContentFollowOffsetY(
            source = nearCenter,
            fullHeight = 2400f,
            expandFraction = 0f,
        )
        assertEquals(-24f, offsetAtStart, 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorContentFollowOffsetY(nearCenter, 2400f, 1f),
            1e-4f,
        )
        // Extreme source centers are clamped to the documented ±36px drift ceiling.
        val extreme = AnchorCardHostRect(0f, 0f, 100f, 100f, 8f)
        assertEquals(
            -AnchorCardTransitionSpec.CONTENT_FOLLOW_MAX_PX,
            AnchorCardTransitionSpec.anchorContentFollowOffsetY(extreme, 2400f, 0f),
            1e-4f,
        )
    }

    @Test
    fun anchorUnderlayBlurAndScaleHonorReduceMotion() {
        assertEquals(7f, AnchorCardTransitionSpec.UNDERLAY_MAX_BLUR_DP, 1e-4f)
        assertEquals(0.955f, AnchorCardTransitionSpec.UNDERLAY_MIN_SCALE, 1e-4f)
        assertEquals(0.18f, AnchorCardTransitionSpec.UNDERLAY_MAX_SCRIM_ALPHA, 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayBlurDp(0f, reduceMotion = false), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_BLUR_DP,
            AnchorCardTransitionSpec.anchorUnderlayBlurDp(1f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_BLUR_DP * 0.5f,
            AnchorCardTransitionSpec.anchorUnderlayBlurDp(0.5f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayBlurDp(1f, reduceMotion = true), 1e-4f)

        assertEquals(1f, AnchorCardTransitionSpec.anchorUnderlayScale(0f, reduceMotion = false), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MIN_SCALE,
            AnchorCardTransitionSpec.anchorUnderlayScale(1f, reduceMotion = false),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorUnderlayScale(1f, reduceMotion = true), 1e-4f)

        assertEquals(0f, AnchorCardTransitionSpec.anchorUnderlayScrimAlpha(0f), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.UNDERLAY_MAX_SCRIM_ALPHA,
            AnchorCardTransitionSpec.anchorUnderlayScrimAlpha(1f),
            1e-4f,
        )
    }

    @Test
    fun albumZoomUnderlayBlurRampsWithProgressAndDissolve() {
        assertEquals(7f, ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP, 1e-4f)
        assertEquals(
            "An inactive album zoom must leave the browse stage sharp",
            0f,
            computeAlbumZoomUnderlayBlurDp(
                isActive = false,
                phase = JellyZoomPhase.OPENING,
                isHandingOffToNavPush = false,
                progress = 0.5f,
                dissolveAlpha = 1f,
                reduceMotion = false,
            ),
            1e-4f,
        )

        val activePhases = listOf(
            JellyZoomPhase.OPENING,
            JellyZoomPhase.DRAGGING,
            JellyZoomPhase.CANCELING,
            JellyZoomPhase.CLOSING,
        )
        for (phase in activePhases) {
            for (i in 0..10) {
                val progress = i / 10f
                for (j in 0..10) {
                    val dissolve = j / 10f
                    assertEquals(
                        "Blur must be 7.dp * progress * dissolve at $phase p=$progress d=$dissolve",
                        ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP * progress * dissolve,
                        computeAlbumZoomUnderlayBlurDp(
                            isActive = true,
                            phase = phase,
                            isHandingOffToNavPush = false,
                            progress = progress,
                            dissolveAlpha = dissolve,
                            reduceMotion = false,
                        ),
                        1e-4f,
                    )
                }
            }
        }
    }

    @Test
    fun albumZoomUnderlayBlurGuardsSettledHandoffReduceMotionAndNaN() {
        fun blur(
            phase: JellyZoomPhase = JellyZoomPhase.OPENING,
            isHandingOffToNavPush: Boolean = false,
            progress: Float = 1f,
            dissolveAlpha: Float = 1f,
            reduceMotion: Boolean = false,
        ): Float = computeAlbumZoomUnderlayBlurDp(
            isActive = true,
            phase = phase,
            isHandingOffToNavPush = isHandingOffToNavPush,
            progress = progress,
            dissolveAlpha = dissolveAlpha,
            reduceMotion = reduceMotion,
        )

        assertEquals("SETTLED must stay sharp", 0f, blur(phase = JellyZoomPhase.SETTLED), 1e-4f)
        assertEquals(
            "Nav-push handoff must stay sharp",
            0f,
            blur(isHandingOffToNavPush = true),
            1e-4f,
        )
        assertEquals("Reduce motion must stay sharp", 0f, blur(reduceMotion = true), 1e-4f)
        assertEquals("NaN progress must read as 0f", 0f, blur(progress = Float.NaN), 1e-4f)
        assertEquals(
            "NaN dissolve must read as 0f",
            0f,
            blur(dissolveAlpha = Float.NaN),
            1e-4f,
        )
        assertEquals(
            "Out-of-range inputs must clamp to the 7.dp ceiling",
            ALBUM_ZOOM_UNDERLAY_MAX_BLUR_DP,
            blur(progress = 4f, dissolveAlpha = 4f),
            1e-4f,
        )
        assertEquals(
            "Negative inputs must clamp to 0f",
            0f,
            blur(progress = -1f, dissolveAlpha = -1f),
            1e-4f,
        )
    }

    @Test
    fun anchorSpringSpecsUsePolishedDampingAndVisibilityThresholds() {
        assertEquals(0.90f, AnchorCardTransitionSpec.OPEN_DAMPING_RATIO, 1e-4f)
        assertEquals(310f, AnchorCardTransitionSpec.OPEN_STIFFNESS, 1e-4f)
        assertEquals(0.98f, AnchorCardTransitionSpec.EXIT_DAMPING_RATIO, 1e-4f)
        assertEquals(335f, AnchorCardTransitionSpec.EXIT_STIFFNESS, 1e-4f)
        assertEquals(0.004f, AnchorCardTransitionSpec.VISIBILITY_THRESHOLD, 1e-6f)
        assertEquals(0.16f, AnchorCardTransitionSpec.LIST_ROW_HANDOFF_OPEN_END, 1e-6f)
        assertEquals(0.28f, AnchorCardTransitionSpec.LIST_ROW_HANDOFF_CLOSE_END, 1e-6f)
    }

    @Test
    fun anchorRegistryTranslatesBoundsIntoHostCoordinates() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        registry.update(
            key,
            Rect(100f, 200f, 300f, 400f),
            cornerRadiusDp = 18f,
            isHeroCard = true,
        )

        val resolved = registry.resolveInHost(
            key = key,
            hostOriginInRoot = Offset(40f, 120f),
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
        )
        assertNotNull(resolved)
        val host = resolved!!
        assertEquals(60f, host.left, 1e-4f)
        assertEquals(80f, host.top, 1e-4f)
        assertEquals(260f, host.right, 1e-4f)
        assertEquals(280f, host.bottom, 1e-4f)
        assertEquals(18f, host.cornerRadiusDp, 1e-4f)
        assertEquals(key, host.anchorKey)
        assertTrue(host.isHeroCard)
        assertEquals(200f, host.width, 1e-4f)
        assertEquals(200f, host.height, 1e-4f)
    }

    @Test
    fun anchorRegistryRejectsTinyOffscreenAndUnknownCards() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")

        registry.update(key, Rect(0f, 0f, 20f, 20f), 12f)
        assertNull(registry.resolveInHost(key, Offset.Zero, 1080f, 2400f))

        registry.update(key, Rect(100f, 200f, 300f, 400f), 12f)
        // Card fully left of the host viewport.
        assertNull(registry.resolveInHost(key, Offset(400f, 0f), 1080f, 2400f))
        // Card fully above the host viewport.
        assertNull(registry.resolveInHost(key, Offset(0f, 600f), 1080f, 2400f))
        // Partially visible card is still a valid anchor.
        assertNotNull(registry.resolveInHost(key, Offset(250f, 0f), 1080f, 2400f))

        assertNull(
            registry.resolveInHost(
                key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_SONGS),
                hostOriginInRoot = Offset.Zero,
                hostWidthPx = 1080f,
                hostHeightPx = 2400f,
            ),
        )
    }

    @Test
    fun anchorRegistryIgnoresSubPixelJitterAndNonFiniteRects() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_PLAYLISTS)
        registry.update(key, Rect(100f, 200f, 300f, 400f), 12f)
        registry.update(key, Rect(100.2f, 199.8f, 300.3f, 400.2f), 12f)

        val resolved = registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)
        assertNotNull(resolved)
        assertEquals("Sub-pixel jitter must not overwrite the stored rect", 100f, resolved!!.left, 1e-4f)

        registry.update(key, Rect(Float.NaN, 0f, 300f, 400f), 12f)
        assertEquals(100f, registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!.left, 1e-4f)
    }

    @Test
    fun anchorRegistryLatchesAndResolvesHeroBridgeVisuals() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        assertNull(registry.resolveHeroBridge(key))

        val visual = AnchorHeroBridgeVisual(
            painter = null,
            editorialOverlay = null,
            bottomBlurEffect = null,
            showPlayButton = true,
        )
        registry.updateHeroBridge(key, visual)
        assertEquals(visual, registry.resolveHeroBridge(key))
        assertNull(
            "Unknown anchor keys must not leak another card's bridge",
            registry.resolveHeroBridge(AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)),
        )
        assertNull(registry.resolvePainter(key))
    }

    @Test
    fun anchorRegistryLatchesAndResolvesListRowBridgeVisuals() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        assertNull(registry.resolveListRowBridge(key))

        val icon = ImageVector.Builder(
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).build()
        val visual = AnchorListRowBridgeVisual(
            icon = icon,
            chevronIcon = icon,
            label = "Albums",
            countLabel = "42",
            containerColor = Color(0xFF202024),
        )
        registry.updateListRowBridge(key, visual)
        assertEquals(visual, registry.resolveListRowBridge(key))
        assertNull(
            "Unknown anchor keys must not leak another card's row bridge",
            registry.resolveListRowBridge(AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")),
        )
    }

    @Test
    fun anchorRegistryPropagatesTopChromeKeyIntoHostRect() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val chromeKey = AlbumZoomTopChromeKey()
        registry.update(
            key,
            Rect(100f, 200f, 300f, 400f),
            cornerRadiusDp = 18f,
            topChromeKey = chromeKey,
        )

        val resolved = registry.resolveInHost(
            key = key,
            hostOriginInRoot = Offset.Zero,
            hostWidthPx = 1080f,
            hostHeightPx = 2400f,
        )
        assertNotNull(resolved)
        assertSame(chromeKey, resolved!!.topChromeKey)

        val plainKey = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        registry.update(plainKey, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 18f)
        assertNull(
            registry.resolveInHost(plainKey, Offset.Zero, 1080f, 2400f)!!.topChromeKey,
        )
    }

    @Test
    fun anchorRegistryFlightLifecycleDrivesSourceAlpha() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val otherKey = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        var expandFraction = 0f

        // No flight latched: every card is fully visible.
        assertNull(registry.activeHiddenKey)
        assertEquals(1f, registry.readSourceAlpha(key), 1e-4f)

        // Non-bridged list rows stay visible (1f) throughout so dividers and text never flash.
        registry.beginFlight(
            key = key,
            hasSourceBridge = false,
            isClosing = false,
            readExpandFraction = { expandFraction },
        )
        assertEquals(key, registry.activeHiddenKey)
        assertEquals(1f, registry.readSourceAlpha(key), 1e-4f)

        expandFraction = 0.08f
        assertEquals(1f, registry.readSourceAlpha(key), 1e-4f)
        expandFraction = 0.50f
        assertEquals(1f, registry.readSourceAlpha(key), 1e-4f)
        assertEquals(
            "A card that is not the latched flight must stay visible",
            1f,
            registry.readSourceAlpha(otherKey),
            1e-4f,
        )

        // Bridged cover/hero flights hide the source card for the whole flight.
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 0.5f },
        )
        assertEquals(0f, registry.readSourceAlpha(key), 1e-4f)

        // A missing expand provider on a bridged flight keeps the source hidden rather than flashing.
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = null,
        )
        assertEquals(0f, registry.readSourceAlpha(key), 1e-4f)

        registry.clearFlight()
        assertNull(registry.activeHiddenKey)
        assertEquals(1f, registry.readSourceAlpha(key), 1e-4f)
    }

    @Test
    fun anchorRegistryFlightTracksTopChromeKeyLifecycle() {
        val registry = AnchorCardRegistry()
        val chromeKey = AlbumZoomTopChromeKey()
        assertNull(registry.activeTopChromeKey)

        registry.beginFlight(
            key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero"),
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 0f },
            topChromeKey = chromeKey,
        )
        assertSame(chromeKey, registry.activeTopChromeKey)

        registry.clearFlight()
        assertNull(
            "clearFlight must reset the latched top-chrome key",
            registry.activeTopChromeKey,
        )
    }

    @Test
    fun browseRouteAndCategoryMappingsMatchTheirCards() {
        assertEquals(
            AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS),
            anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.ALL_ALBUMS)),
        )
        assertEquals(
            AnchorCardKey.LibraryCategory(LibrarySubPage.CUSTOM_SECTION("recent")),
            anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.CUSTOM_SECTION("recent"))),
        )
        assertEquals(
            AnchorCardKey.Playlist(ServerId("srv-1"), "pl-42"),
            anchorCardKeyForBrowseRoute(BrowseRoute.PlaylistDetail(ServerId("srv-1"), "pl-42")),
        )
        assertNull(
            "Albums must stay exclusively on AlbumZoomController",
            anchorCardKeyForBrowseRoute(BrowseRoute.AlbumDetail(ServerId("srv-1"), "alb-9")),
        )
        assertNull(anchorCardKeyForBrowseRoute(BrowseRoute.LibrarySub(LibrarySubPage.GENRE_ALBUMS)))
        assertNull(anchorCardKeyForBrowseRoute(BrowseRoute.TabRoot))

        assertEquals(LibrarySubPage.ALL_PODCASTS, libraryCategoryKeyToSubPage(LibraryCategoryKey.PODCASTS))
        assertEquals(LibrarySubPage.MUSIC_FOLDERS, libraryCategoryKeyToSubPage(LibraryCategoryKey.MUSIC_FOLDERS))
        assertNull(libraryCategoryKeyToSubPage(LibraryCategoryKey.DOWNLOADS))
    }

    @Test
    fun liveFlightTrackingUnscalesScrolledBoundsAndDetectsOffscreenCollapse() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        registry.hostOriginInRoot = Offset(0f, 0f)
        registry.hostViewportSize = Size(1080f, 2400f)
        registry.underlayPivotInRoot = Offset(540f, 1200f)
        registry.currentUnderlayScale = 0.96f

        val initialAnchor = AnchorCardHostRect(
            left = 60f,
            top = 360f,
            right = 760f,
            bottom = 1180f,
            cornerRadiusDp = 24f,
            anchorKey = key,
            isHeroCard = true,
        )
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0.5f },
            anchorRect = initialAnchor,
        )
        assertEquals(initialAnchor, registry.resolveLiveHostRect(initialAnchor))
        assertFalse(registry.isLiveTargetOffscreen(initialAnchor))

        // Simulate user scrolling the underlying list down by +300px while underlay is scaled 0.96x.
        val restingScrolled = Rect(60f, 660f, 760f, 1480f)
        val scaledScrolled = Rect(
            left = 540f + (restingScrolled.left - 540f) * 0.96f,
            top = 1200f + (restingScrolled.top - 1200f) * 0.96f,
            right = 540f + (restingScrolled.right - 540f) * 0.96f,
            bottom = 1200f + (restingScrolled.bottom - 1200f) * 0.96f,
        )
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = scaledScrolled,
            cornerRadiusDp = 24f,
            isHeroCard = true,
        )
        val live = registry.resolveLiveHostRect(initialAnchor)
        assertEquals(restingScrolled.left, live.left, 0.5f)
        assertEquals(restingScrolled.top, live.top, 0.5f)
        assertEquals(restingScrolled.right, live.right, 0.5f)
        assertEquals(restingScrolled.bottom, live.bottom, 0.5f)
        assertFalse(registry.isLiveTargetOffscreen(initialAnchor))

        // Scroll completely off the top of the viewport -> must trigger smooth dissolve.
        val restingOffscreen = Rect(60f, -900f, 760f, -80f)
        val scaledOffscreen = Rect(
            left = 540f + (restingOffscreen.left - 540f) * 0.96f,
            top = 1200f + (restingOffscreen.top - 1200f) * 0.96f,
            right = 540f + (restingOffscreen.right - 540f) * 0.96f,
            bottom = 1200f + (restingOffscreen.bottom - 1200f) * 0.96f,
        )
        registry.updateLiveFlightBounds(
            key = key,
            rawUnclippedInRoot = scaledOffscreen,
            cornerRadiusDp = 24f,
            isHeroCard = true,
        )
        assertTrue(registry.isLiveTargetOffscreen(initialAnchor))

        registry.clearFlight()
        assertFalse(registry.isLiveTargetOffscreen(initialAnchor))
    }

    @Test
    fun albumZoomTopChromeKeyUsesStableIdValueEquality() {
        val first = AlbumZoomTopChromeKey(stableId = "home_top_chrome")
        val second = AlbumZoomTopChromeKey(stableId = "home_top_chrome")
        assertEquals("Matching stable ids must compare equal", first, second)
        assertEquals("Matching stable ids must hash equally", first.hashCode(), second.hashCode())
        assertTrue(first != AlbumZoomTopChromeKey(stableId = "library_top_chrome"))

        val identityFirst = AlbumZoomTopChromeKey()
        val identitySecond = AlbumZoomTopChromeKey()
        assertTrue("Null stable ids must stay reference-distinct", identityFirst != identitySecond)
        assertTrue("A key must equal itself", identityFirst == identityFirst)
        assertTrue(
            "Null stable ids must hash by reference identity",
            identityFirst.hashCode() == System.identityHashCode(identityFirst),
        )
    }

    @Test
    fun shouldProxyAnchorTopChromeOnlyWhenOccludedByTheTopBar() {
        assertTrue(
            "An anchor overlapping the top bar must be proxied",
            AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = 100f,
                topChromeBottomInRoot = 120f,
            ),
        )
        assertTrue(
            "An anchor just inside the 4px handoff fuzz must be proxied",
            AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = 123f,
                topChromeBottomInRoot = 120f,
            ),
        )
        assertTrue(
            "An anchor below the top bar must not be proxied",
            !AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = 200f,
                topChromeBottomInRoot = 120f,
            ),
        )
        assertTrue(
            "A non-positive top-chrome bottom must never proxy",
            !AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = 10f,
                topChromeBottomInRoot = 0f,
            ),
        )
        assertTrue(
            "Non-finite inputs must never proxy",
            !AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = Float.NaN,
                topChromeBottomInRoot = 120f,
            ),
        )
        assertTrue(
            !AnchorCardTransitionSpec.shouldProxyAnchorTopChrome(
                anchorTopInRoot = 10f,
                topChromeBottomInRoot = Float.NaN,
            ),
        )
    }

    @Test
    fun albumZoomUnderlayScalePressesDownOnlyDuringActiveFlights() {
        assertEquals(0.955f, ALBUM_ZOOM_UNDERLAY_MIN_SCALE, 1e-4f)

        val activePhases = listOf(
            JellyZoomPhase.OPENING,
            JellyZoomPhase.DRAGGING,
            JellyZoomPhase.CANCELING,
            JellyZoomPhase.CLOSING,
        )
        for (phase in activePhases) {
            assertEquals(
                "Frame 0 of $phase must stay at 1.0x",
                1f,
                computeAlbumZoomUnderlayScale(
                    isActive = true,
                    phase = phase,
                    isHandingOffToNavPush = false,
                    progress = 0f,
                    dissolveAlpha = 1f,
                    reduceMotion = false,
                ),
                1e-4f,
            )
            assertEquals(
                "Fully open $phase must press down to 0.955x",
                ALBUM_ZOOM_UNDERLAY_MIN_SCALE,
                computeAlbumZoomUnderlayScale(
                    isActive = true,
                    phase = phase,
                    isHandingOffToNavPush = false,
                    progress = 1f,
                    dissolveAlpha = 1f,
                    reduceMotion = false,
                ),
                1e-4f,
            )
            assertEquals(
                "Dissolved $phase must return to 1.0x",
                1f,
                computeAlbumZoomUnderlayScale(
                    isActive = true,
                    phase = phase,
                    isHandingOffToNavPush = false,
                    progress = 1f,
                    dissolveAlpha = 0f,
                    reduceMotion = false,
                ),
                1e-4f,
            )
        }

        assertEquals(
            "Inactive zoom must not press Layer 0 down",
            1f,
            computeAlbumZoomUnderlayScale(
                isActive = false,
                phase = JellyZoomPhase.OPENING,
                isHandingOffToNavPush = false,
                progress = 1f,
                dissolveAlpha = 1f,
                reduceMotion = false,
            ),
            1e-4f,
        )
        assertEquals(
            "SETTLED must rest at 1.0x",
            1f,
            computeAlbumZoomUnderlayScale(
                isActive = true,
                phase = JellyZoomPhase.SETTLED,
                isHandingOffToNavPush = false,
                progress = 1f,
                dissolveAlpha = 1f,
                reduceMotion = false,
            ),
            1e-4f,
        )
        assertEquals(
            "Nav-push handoff must rest at 1.0x",
            1f,
            computeAlbumZoomUnderlayScale(
                isActive = true,
                phase = JellyZoomPhase.OPENING,
                isHandingOffToNavPush = true,
                progress = 1f,
                dissolveAlpha = 1f,
                reduceMotion = false,
            ),
            1e-4f,
        )
        assertEquals(
            "Reduce motion must rest at 1.0x",
            1f,
            computeAlbumZoomUnderlayScale(
                isActive = true,
                phase = JellyZoomPhase.OPENING,
                isHandingOffToNavPush = false,
                progress = 1f,
                dissolveAlpha = 1f,
                reduceMotion = true,
            ),
            1e-4f,
        )
        assertEquals(
            "NaN progress must read as 1.0x",
            1f,
            computeAlbumZoomUnderlayScale(
                isActive = true,
                phase = JellyZoomPhase.OPENING,
                isHandingOffToNavPush = false,
                progress = Float.NaN,
                dissolveAlpha = 1f,
                reduceMotion = false,
            ),
            1e-4f,
        )
    }

    @Test
    fun unscaleRectAroundPivotRecoversTheRestingRect() {
        val pivot = Offset(540f, 1180f)
        val original = Rect(100f, 260f, 460f, 620f)
        val scale = ALBUM_ZOOM_UNDERLAY_MIN_SCALE
        val scaled = Rect(
            left = pivot.x + (original.left - pivot.x) * scale,
            top = pivot.y + (original.top - pivot.y) * scale,
            right = pivot.x + (original.right - pivot.x) * scale,
            bottom = pivot.y + (original.bottom - pivot.y) * scale,
        )
        val recovered = unscaleRectAroundPivot(rect = scaled, pivot = pivot, scale = scale)
        assertEquals(original.left, recovered.left, 1e-3f)
        assertEquals(original.top, recovered.top, 1e-3f)
        assertEquals(original.right, recovered.right, 1e-3f)
        assertEquals(original.bottom, recovered.bottom, 1e-3f)

        assertEquals(
            "A 1.0x scale must be an exact no-op",
            original,
            unscaleRectAroundPivot(rect = original, pivot = pivot, scale = 1f),
        )
        assertEquals(
            "Empty rects must pass through untouched",
            Rect.Zero,
            unscaleRectAroundPivot(rect = Rect.Zero, pivot = pivot, scale = scale),
        )
    }

    @Test
    fun unscalePointAroundPivotIsExactInverseAndTreatsInvalidInputAsIdentity() {
        val pivot = Offset(540f, 1180f)
        val point = Offset(300f, 800f)
        val scale = ALBUM_ZOOM_UNDERLAY_MIN_SCALE
        val scaled = Offset(
            x = pivot.x + (point.x - pivot.x) * scale,
            y = pivot.y + (point.y - pivot.y) * scale,
        )
        val recovered = unscalePointAroundPivot(point = scaled, pivot = pivot, scale = scale)
        assertEquals(point.x, recovered.x, 1e-3f)
        assertEquals(point.y, recovered.y, 1e-3f)

        assertEquals(
            "A 1.0x scale must be an exact no-op",
            point,
            unscalePointAroundPivot(point = point, pivot = pivot, scale = 1f),
        )
        assertEquals(
            "NaN scale must fall back to the input point",
            point,
            unscalePointAroundPivot(point = point, pivot = pivot, scale = Float.NaN),
        )
        assertEquals(
            "Zero scale must fall back to the input point",
            point,
            unscalePointAroundPivot(point = point, pivot = pivot, scale = 0f),
        )
        val nanPoint = Offset(Float.NaN, point.y)
        assertEquals(
            "Non-finite points must fall back to the input point",
            nanPoint.x,
            unscalePointAroundPivot(point = nanPoint, pivot = pivot, scale = scale).x,
            0f,
        )
    }

    @Test
    fun anchorRegistryReportsHasAnchorOnlyForMeasuredCards() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)

        assertFalse(registry.hasAnchor(key))
        registry.update(key, Rect(0f, 0f, 20f, 20f), cornerRadiusDp = 12f)
        assertFalse("Tiny cards must not register an anchor", registry.hasAnchor(key))
        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 12f)
        assertTrue(registry.hasAnchor(key))
        assertFalse(
            registry.hasAnchor(AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ARTISTS)),
        )
    }

    @Test
    fun anchorRegistryTracksTopChromeBottomAndBackdropPatchEligibility() {
        val registry = AnchorCardRegistry()
        val chromeKey = AlbumZoomTopChromeKey(stableId = "predictive_top_chrome")
        val otherKey = AlbumZoomTopChromeKey(stableId = "other_top_chrome")

        assertEquals(0f, registry.resolveTopChromeBottom(chromeKey), 1e-4f)
        registry.updateTopChromeBottom(chromeKey, 220f)
        assertEquals(220f, registry.resolveTopChromeBottom(chromeKey), 1e-4f)
        registry.updateTopChromeBottom(chromeKey, 0f)
        registry.updateTopChromeBottom(chromeKey, Float.NaN)
        assertEquals(
            "Non-finite and non-positive bottoms must be ignored",
            220f,
            registry.resolveTopChromeBottom(chromeKey),
            1e-4f,
        )

        assertEquals(0f, registry.currentTopChromeAlpha(), 1e-4f)
        assertFalse(registry.shouldPatchTopChromeBackdrop(chromeKey))
        registry.beginFlight(
            key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero"),
            hasSourceBridge = false,
            isClosing = false,
            readExpandFraction = { 0f },
            topChromeKey = chromeKey,
        )
        assertEquals(1f, registry.currentTopChromeAlpha(), 1e-4f)
        assertTrue(registry.shouldPatchTopChromeBackdrop(chromeKey))
        assertFalse(
            "A different top-chrome key must not patch this backdrop",
            registry.shouldPatchTopChromeBackdrop(otherKey),
        )

        registry.beginFlight(
            key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero"),
            hasSourceBridge = false,
            isClosing = false,
            readExpandFraction = { 1f },
            topChromeKey = chromeKey,
        )
        assertEquals(0f, registry.currentTopChromeAlpha(), 1e-4f)
        assertFalse(registry.shouldPatchTopChromeBackdrop(chromeKey))

        registry.clearFlight()
        assertEquals(0f, registry.currentTopChromeAlpha(), 1e-4f)
        assertFalse(registry.shouldPatchTopChromeBackdrop(chromeKey))
    }

    @Test
    fun predictiveFloatingCardRectStartsFullBleedAndShrinksTowardSwipeSide() {
        val atRest = AnchorCardTransitionSpec.predictiveFloatingCardRect(
            fullWidth = 1080f,
            fullHeight = 2400f,
            progress = 0f,
            swipeEdge = 0,
            dragOffsetYPx = 0f,
            densityPxPerDp = 2.75f,
        )
        assertRectEquals(Rect(0f, 0f, 1080f, 2400f), atRest)

        val leftEdge = AnchorCardTransitionSpec.predictiveFloatingCardRect(
            fullWidth = 1000f,
            fullHeight = 2000f,
            progress = 1f,
            swipeEdge = 0,
            dragOffsetYPx = 0f,
            densityPxPerDp = 2f,
        )
        assertRectEquals(Rect(126f, 140f, 986f, 1860f), leftEdge)

        val rightEdge = AnchorCardTransitionSpec.predictiveFloatingCardRect(
            fullWidth = 1000f,
            fullHeight = 2000f,
            progress = 1f,
            swipeEdge = 1,
            dragOffsetYPx = 0f,
            densityPxPerDp = 2f,
        )
        assertRectEquals(Rect(14f, 140f, 874f, 1860f), rightEdge)
        assertTrue(
            "Left-edge drags must drift right while right-edge drags drift left",
            leftEdge.left > rightEdge.left,
        )
    }

    @Test
    fun predictiveFloatingCardRectRubberBandsVerticalDragAndGuardsNaN() {
        fun rect(dragY: Float) = AnchorCardTransitionSpec.predictiveFloatingCardRect(
            fullWidth = 1000f,
            fullHeight = 2000f,
            progress = 1f,
            swipeEdge = 0,
            dragOffsetYPx = dragY,
            densityPxPerDp = 1f,
        )

        val base = rect(0f)
        val dragged = rect(1000f)
        val shift = dragged.top - base.top
        assertTrue("Vertical drift must be positive for a positive drag", shift > 0f)
        assertTrue(
            "Vertical drift must stay inside the 24dp rubber-band ceiling",
            shift < AnchorCardTransitionSpec.PREDICTIVE_MAX_SHIFT_Y_DP,
        )
        assertEquals(
            "Vertical rubber-band must be symmetric",
            -shift,
            rect(-1000f).top - base.top,
            1e-3f,
        )
        assertTrue(
            "An extreme drag must asymptotically approach, never exceed, the ceiling",
            rect(100_000f).top - base.top <
                AnchorCardTransitionSpec.PREDICTIVE_MAX_SHIFT_Y_DP,
        )

        assertEquals(
            Rect.Zero,
            AnchorCardTransitionSpec.predictiveFloatingCardRect(
                fullWidth = Float.NaN,
                fullHeight = Float.NEGATIVE_INFINITY,
                progress = Float.NaN,
                swipeEdge = 0,
                dragOffsetYPx = Float.NaN,
                densityPxPerDp = Float.NaN,
            ),
        )
        assertEquals(
            "NaN density must fall back to 1px/dp",
            rect(0f),
            AnchorCardTransitionSpec.predictiveFloatingCardRect(
                fullWidth = 1000f,
                fullHeight = 2000f,
                progress = 1f,
                swipeEdge = 0,
                dragOffsetYPx = 0f,
                densityPxPerDp = Float.NaN,
            ),
        )
    }

    @Test
    fun predictiveCornerAndUnderlayBreatheAreMonotonic() {
        assertEquals(0f, AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(0f), 1e-4f)
        assertEquals(32f, AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(1f), 1e-4f)
        assertEquals(16f, AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(0.5f), 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(Float.NaN),
            1e-4f,
        )
        var previousCorner = 0f
        for (i in 1..100) {
            val current = AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(i / 100f)
            assertTrue("Predictive corner must be monotonic at ${i / 100f}", current >= previousCorner)
            previousCorner = current
        }

        assertEquals(1f, AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(0f), 1e-4f)
        assertEquals(0.65f, AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(1f), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(Float.NaN), 1e-4f)
    }

    @Test
    fun predictiveCommitStartMathIsC0ContinuousWithFloatingCardGeometry() {
        val fullWidth = 1080f
        val fullHeight = 2400f
        val density = 2.75f
        val startRect = AnchorCardTransitionSpec.predictiveFloatingCardRect(
            fullWidth = fullWidth,
            fullHeight = fullHeight,
            progress = 1f,
            swipeEdge = 1,
            dragOffsetYPx = 0f,
            densityPxPerDp = density,
        )
        val startCorner = AnchorCardTransitionSpec.predictiveFloatingCardCornerDp(1f)
        val startUnderlay = AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(1f)
        val source = AnchorCardHostRect(
            left = 90f,
            top = 300f,
            right = 390f,
            bottom = 600f,
            cornerRadiusDp = 18f,
        )

        assertRectEquals(
            startRect,
            AnchorCardTransitionSpec.anchorRevealRectFromStart(
                source = source,
                startRect = startRect,
                expandFraction = 1f,
            ),
        )
        assertRectEquals(
            Rect(source.left, source.top, source.right, source.bottom),
            AnchorCardTransitionSpec.anchorRevealRectFromStart(
                source = source,
                startRect = startRect,
                expandFraction = 0f,
            ),
        )
        assertEquals(
            startCorner,
            AnchorCardTransitionSpec.anchorRevealCornerDpFromStart(
                sourceCornerDp = source.cornerRadiusDp,
                startCornerDp = startCorner,
                expandFraction = 1f,
            ),
            1e-4f,
        )
        assertEquals(
            source.cornerRadiusDp,
            AnchorCardTransitionSpec.anchorRevealCornerDpFromStart(
                sourceCornerDp = source.cornerRadiusDp,
                startCornerDp = startCorner,
                expandFraction = 0f,
            ),
            1e-4f,
        )

        val startScale = startRect.width / fullWidth
        assertEquals(
            startScale,
            AnchorCardTransitionSpec.anchorContentScaleFromStart(
                source = source,
                fullWidth = fullWidth,
                startScale = startScale,
                expandFraction = 1f,
            ),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.anchorContentScale(
                source = source,
                fullWidth = fullWidth,
                expandFraction = 0f,
            ),
            AnchorCardTransitionSpec.anchorContentScaleFromStart(
                source = source,
                fullWidth = fullWidth,
                startScale = startScale,
                expandFraction = 0f,
            ),
            1e-4f,
        )
        assertEquals(
            "A non-finite start scale must land at the full-page scale",
            1f,
            AnchorCardTransitionSpec.anchorContentScaleFromStart(
                source = source,
                fullWidth = fullWidth,
                startScale = Float.NaN,
                expandFraction = 1f,
            ),
            1e-4f,
        )
        assertEquals(0.65f, startUnderlay, 1e-4f)
    }

    @Test
    fun predictiveBackStateLatchesConsumesAndClearsCommitStart() {
        val state = AnchorPredictiveBackState<String>()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val otherKey = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        val start = AnchorPredictiveBackState.PredictiveCommitStart(
            key = key,
            startRect = Rect(10f, 20f, 110f, 220f),
            startCornerDp = 30f,
            startUnderlayExpand = 0.72f,
        )

        assertFalse(state.isActive)
        assertFalse(state.isDragging)
        assertNull(state.previewUnderlayState)
        assertNull(state.activeAnchorKey)

        state.latchCommitStart(start)
        assertNull(
            "A mismatched key must consume and discard the pending latch",
            state.consumeCommitStart(otherKey),
        )
        assertNull(state.consumeCommitStart(key))

        state.latchCommitStart(start)
        assertEquals(start, state.consumeCommitStart(key))
        assertNull("Commit start must be consumed exactly once", state.consumeCommitStart(key))

        val epoch = state.beginGesture(underlayState = "underlay", anchorKey = key)
        assertTrue(state.isActive)
        assertTrue(state.isDragging)
        assertEquals("underlay", state.previewUnderlayState)
        assertEquals(key, state.activeAnchorKey)
        assertEquals(0f, state.dragOffsetYPx, 1e-4f)

        state.finishCommit(epoch - 1)
        assertTrue("A stale epoch must not finish the active gesture", state.isActive)
        state.finishCommit(epoch)
        assertFalse(state.isActive)
        assertFalse(state.isDragging)
        assertNull(state.previewUnderlayState)
        assertNull(state.activeAnchorKey)

        state.latchCommitStart(start)
        state.clearImmediately()
        assertFalse(state.isActive)
        assertNull(state.consumeCommitStart(key))

        val nextEpoch = state.beginGesture(underlayState = "next", anchorKey = key)
        assertTrue("clearImmediately must invalidate older gesture epochs", nextEpoch > epoch)
    }

    @Test
    fun predictiveFloatingCardElevationScalesWithProgressAndGuardsNaN() {
        assertEquals(0f, AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(0f), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.CARD_MAX_ELEVATION_DP * 0.5f,
            AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(0.5f),
            1e-4f,
        )
        assertEquals(
            AnchorCardTransitionSpec.CARD_MAX_ELEVATION_DP,
            AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(1f),
            1e-4f,
        )
        assertEquals(0f, AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(Float.NaN), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(-0.5f), 1e-4f)
        assertEquals(
            AnchorCardTransitionSpec.CARD_MAX_ELEVATION_DP,
            AnchorCardTransitionSpec.predictiveFloatingCardElevationDp(2f),
            1e-4f,
        )
    }

    @Test
    fun predictiveBackGuardsStaleEpochAndResetsProgressOnBeginAndClear() = runBlocking {
        val state = AnchorPredictiveBackState<String>()
        val key = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        val commitStart = AnchorPredictiveBackState.PredictiveCommitStart(
            key = key,
            startRect = Rect(12f, 24f, 512f, 1024f),
            startCornerDp = 28f,
            startUnderlayExpand = 0.7f,
        )

        val epoch1 = state.beginGesture(underlayState = "home", anchorKey = key)
        state.progressAnim.snapTo(0.65f)
        assertEquals(0.65f, state.progressAnim.value, 1e-4f)

        // Rapid second gesture must reset progressAnim immediately and invalidate epoch1.
        val epoch2 = state.beginGesture(underlayState = "home", anchorKey = key)
        assertTrue(epoch2 > epoch1)
        assertEquals(0f, state.progressAnim.value, 1e-4f)
        state.progressAnim.snapTo(0.45f)

        // A stale cancelWithSpring from epoch1 must not mutate epoch2's dragging flag or progress.
        state.cancelWithSpring(epoch = epoch1, slowMotionFactor = 0.5f)
        assertTrue("Stale cancel must not clear active gesture", state.isActive)
        assertTrue("Stale cancel must not clear isDragging of newer gesture", state.isDragging)
        assertEquals(0.45f, state.progressAnim.value, 1e-4f)

        // clearImmediately must synchronously reset progressAnim to 0f and drop pending commit.
        state.latchCommitStart(commitStart)
        state.clearImmediately()
        assertFalse(state.isActive)
        assertFalse(state.isDragging)
        assertEquals(0f, state.progressAnim.value, 1e-4f)
        assertNull(state.consumeCommitStart(key))

        // clearPendingCommitStart drops fallback POP stale rects without touching gesture state.
        state.latchCommitStart(commitStart)
        state.clearPendingCommitStart()
        assertNull(state.consumeCommitStart(key))
    }

    @Test
    fun anchorRegistryUsesStructuralTopChromeKeyEqualityAndClearsDetachedBoundsAndNullPainter() {
        val registry = AnchorCardRegistry()
        val key = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)
        val firstChrome = AlbumZoomTopChromeKey(stableId = "library_root")
        val equalChrome = AlbumZoomTopChromeKey(stableId = "library_root")
        val differentChrome = AlbumZoomTopChromeKey(stableId = "listen_now_root")

        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 16f, topChromeKey = firstChrome)
        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 16f, topChromeKey = equalChrome)
        assertSame(
            "Structurally equal topChromeKey with unchanged bounds must avoid churn",
            firstChrome,
            registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!.topChromeKey,
        )

        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 16f, topChromeKey = differentChrome)
        assertSame(
            differentChrome,
            registry.resolveInHost(key, Offset.Zero, 1080f, 2400f)!!.topChromeKey,
        )

        // Detaching a card at rest cleans up its stored bounds.
        val source = AnchorCardRegistry.LiveAnchorSource(cornerRadiusDp = 16f)
        registry.registerLiveSource(key, source)
        registry.unregisterLiveSource(key, source)
        assertFalse(registry.hasAnchor(key))
        assertNull(registry.resolveInHost(key, Offset.Zero, 1080f, 2400f))

        // Opening flight preserves latched bounds across source unmount for predictive back/collapse.
        registry.update(key, Rect(100f, 200f, 300f, 400f), cornerRadiusDp = 16f)
        registry.registerLiveSource(key, source)
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = false,
            readExpandFraction = { 1f },
        )
        registry.clearFlight()
        registry.unregisterLiveSource(key, source)
        assertTrue(
            "Opened route must retain latched bounds after source tab unmounts",
            registry.hasAnchor(key),
        )

        // Closing flight settles, re-attaches, and then detaching on scroll cleans up bounds.
        registry.beginFlight(
            key = key,
            hasSourceBridge = true,
            isClosing = true,
            readExpandFraction = { 0f },
        )
        registry.registerLiveSource(key, source)
        registry.clearFlight()
        registry.unregisterLiveSource(key, source)
        assertFalse(
            "Detaching after closing flight settles must clean up bounds",
            registry.hasAnchor(key),
        )

        // Updating painter with null must clear stale painter.
        val heroKey = AnchorCardKey.Playlist(com.amplayer.navidrome.core.model.ServerId("srv-hero"), "pl-hero")
        val painter = ColorPainter(Color.Red)
        registry.updatePainter(heroKey, painter)
        assertSame(painter, registry.resolvePainter(heroKey))
        registry.updatePainter(heroKey, null)
        assertNull(registry.resolvePainter(heroKey))
    }

    @Test
    fun mismatchedBridgeAndContentAlphaMaintainFullSrcOverCoverageWithoutBgCanvasBleed() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorMismatchedContentAlpha(Float.NaN), 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorMismatchedContentAlpha(Float.NaN, isClosing = true),
            1e-4f,
        )
        assertEquals(1f, AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(Float.NaN), 1e-4f)
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(Float.NaN, isClosing = true),
            1e-4f,
        )
        // Unrelated source cover must disappear before the card fills the viewport.
        assertEquals(0f, AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(0.32f, isClosing = false), 1e-4f)
        assertEquals(0f, AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(0.40f, isClosing = true), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(0.04f, isClosing = false), 1e-4f)
        assertEquals(1f, AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(0.08f, isClosing = true), 1e-4f)

        // Verify SrcOver total coverage stays >= 0.96 across [0, 1] on BOTH open and close
        // (no 52.5% bgCanvas bleed trough).
        for (i in 0..100) {
            val f = i / 100f
            val openBridge = AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(f, isClosing = false)
            val openContent = AnchorCardTransitionSpec.anchorMismatchedContentAlpha(f, isClosing = false)
            val openCoverage = openBridge + (1f - openBridge) * openContent
            assertTrue(
                "Open SrcOver coverage dipped to $openCoverage at expand=$f",
                openCoverage >= 0.96f,
            )

            val closeBridge = AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(f, isClosing = true)
            val closeContent = AnchorCardTransitionSpec.anchorMismatchedContentAlpha(f, isClosing = true)
            val closeCoverage = closeBridge + (1f - closeBridge) * closeContent
            assertTrue(
                "Close SrcOver coverage dipped to $closeCoverage at expand=$f",
                closeCoverage >= 0.96f,
            )
        }
    }

    @Test
    fun listRowBridgeAndContentAlphaMaintainFullCoverageWithoutBlankWhiteSlab() {
        assertEquals(0f, AnchorCardTransitionSpec.anchorListRowContentAlpha(Float.NaN), 1e-4f)
        assertEquals(
            0f,
            AnchorCardTransitionSpec.anchorListRowContentAlpha(Float.NaN, isClosing = true),
            1e-4f,
        )
        assertEquals(
            1f,
            AnchorCardTransitionSpec.anchorListRowContentAlpha(0.26f, isClosing = true),
            1e-4f,
        )

        for (i in 0..100) {
            val f = i / 100f
            val openBridge = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(f, isClosing = false)
            val openContent = AnchorCardTransitionSpec.anchorListRowContentAlpha(f, isClosing = false)
            val openCoverage = openBridge + (1f - openBridge) * openContent
            assertTrue(
                "List-row open coverage dipped to $openCoverage at expand=$f",
                openCoverage >= 0.90f,
            )

            val closeBridge = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(f, isClosing = true)
            val closeContent = AnchorCardTransitionSpec.anchorListRowContentAlpha(f, isClosing = true)
            val closeCoverage = closeBridge + (1f - closeBridge) * closeContent
            assertTrue(
                "List-row close coverage dipped to $closeCoverage at expand=$f",
                closeCoverage >= 0.99f,
            )
        }
    }

    private fun assertRectEquals(expected: Rect, actual: Rect, delta: Float = 1e-4f) {
        assertEquals("left", expected.left, actual.left, delta)
        assertEquals("top", expected.top, actual.top, delta)
        assertEquals("right", expected.right, actual.right, delta)
        assertEquals("bottom", expected.bottom, actual.bottom, delta)
    }
}
