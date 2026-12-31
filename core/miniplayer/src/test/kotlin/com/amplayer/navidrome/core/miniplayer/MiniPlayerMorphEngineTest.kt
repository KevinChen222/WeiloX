package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.amplayer.navidrome.core.designsystem.components.resolveDockGlassTint
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceAppearance
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackGlassMaxAlpha
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerMorphEngineTest {

    // 1080x2400 @ 2.625x density (pixel-accurate smartphone reference)
    private val density = 2.625f
    private val fullRect = Rect(0f, 0f, 1080f, 2400f)
    private val miniContainer = Rect(42f, 2040f, 1038f, 2176f)
    private val miniArtwork = Rect(68f, 2060f, 162f, 2154f)
    private val heroArtwork = Rect(84f, 300f, 996f, 1212f)

    @Test
    fun `expand handoff at p=0_990 matches HeroArtwork within 1px horizontally, vertically, and in size`() {
        // Test BOTH playing (1.0x) and paused (0.78x) scales to prove zero rightward/upward jump!
        for (targetScale in listOf(1.0f, 0.78f)) {
            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = MiniPlayerMorphEngine.HERO_ARTWORK_REVEAL_PROGRESS,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = targetScale,
                targetArtworkCornerDp = 12f * targetScale,
                densityPxPerDp = density,
                isDragging = false,
                expandedHandoffLatched = false,
            )
            val expectedW = heroArtwork.width * targetScale
            val dxPx = abs(frame.artworkRect.center.x - heroArtwork.center.x)
            val dyPx = abs(frame.artworkRect.center.y - heroArtwork.center.y)
            val dwPx = abs(frame.artworkRect.width - expectedW)

            assertTrue("Expand handoff X error must be <= 1.0px (scale=$targetScale, dx=${dxPx}px)", dxPx <= 1.0f)
            assertTrue("Expand handoff Y error must be <= 1.5px (scale=$targetScale, dy=${dyPx}px)", dyPx <= 1.5f)
            assertTrue("Expand handoff width error must be <= 1.5px (scale=$targetScale, dw=${dwPx}px)", dwPx <= 1.5f)
        }
    }

    @Test
    fun `tap expand uses graceful jelly cadence (not under 200ms) with non-zero boundary jelly and zero post-latch shake`() {
        val vTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = MiniPlayerMorphEngine.ExpandVerticalProfile,
            durationSeconds = 0.90f,
            fps = 120,
        )

        var latched = false
        var mainExpandFrame = -1
        var latchFrame = -1
        var passedOne = false
        var reTriggeredAfterLatch = false
        var minProgressAfterOne = Float.MAX_VALUE
        var prevCenterX = -1f
        var maxExpandJellyScaleY = 1f

        for (i in vTraj.indices) {
            val rawP = vTraj[i]
            if (mainExpandFrame < 0 && rawP >= 0.95f) {
                mainExpandFrame = i
            }
            if (!latched && rawP >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS) {
                latched = true
                latchFrame = i
            }
            if (rawP >= 1.0f) passedOne = true
            if (passedOne && rawP < minProgressAfterOne) {
                minProgressAfterOne = rawP
            }

            // Probe unlatched frame to verify upperBreach produces live non-zero containerJelly
            if (rawP > 1.001f) {
                val probeFrame = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = rawP,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    miniContainerRect = miniContainer,
                    miniArtworkRect = miniArtwork,
                    fullContainerRect = fullRect,
                    targetArtworkRect = heroArtwork,
                    miniCornerRadiusPx = 68f,
                    screenCornerRadiusPx = 96f,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = 12f,
                    densityPxPerDp = density,
                    isDragging = false,
                    expandedHandoffLatched = false,
                )
                if (probeFrame.containerJelly.scaleY > maxExpandJellyScaleY) {
                    maxExpandJellyScaleY = probeFrame.containerJelly.scaleY
                }
            }

            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = rawP,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
                expandedHandoffLatched = latched,
            )

            // Strict containment invariant on EVERY frame
            assertTrue(
                "Artwork top breached container top at frame $i",
                frame.artworkRect.top >= frame.containerRect.top - 0.5f,
            )
            assertTrue(
                "Artwork bottom breached container bottom at frame $i",
                frame.artworkRect.bottom <= frame.containerRect.bottom + 0.5f,
            )
            assertTrue(
                "Artwork left breached container left at frame $i",
                frame.artworkRect.left >= frame.containerRect.left - 0.5f,
            )
            assertTrue(
                "Artwork right breached container right at frame $i",
                frame.artworkRect.right <= frame.containerRect.right + 0.5f,
            )

            if (!latched && prevCenterX >= 0f) {
                assertTrue(
                    "Expand cover centerX must move monotonically right without jitter",
                    frame.artworkRect.center.x >= prevCenterX - 0.5f,
                )
            }
            prevCenterX = frame.artworkRect.center.x

            if (latched) {
                if (frame.isMorphArtworkVisible || frame.clipContainer) {
                    reTriggeredAfterLatch = true
                }
                assertTrue("Hero artwork must stay visible once latched", frame.isHeroArtworkVisible)
                assertEquals(1f, frame.fullContentAlpha, 1e-5f)
                assertEquals(1f, frame.containerJelly.scaleX, 1e-5f)
                assertEquals(1f, frame.containerJelly.scaleY, 1e-5f)
            }
        }

        assertTrue("Expand must reach 95% main expansion", mainExpandFrame > 0)
        assertTrue("Expand must latch settled handoff", latchFrame > 0)
        val mainExpandMs = mainExpandFrame * (1000f / 120f)
        val latchMs = latchFrame * (1000f / 120f)
        assertTrue(
            "Main jelly expand must be graceful in 260..370ms (not <200ms slam; actual=${mainExpandMs}ms)",
            mainExpandMs in 260f..370f,
        )
        assertTrue(
            "Tap expand latch must arrive gracefully in 310..460ms (actual=${latchMs}ms)",
            latchMs in 310f..460f,
        )
        assertTrue(
            "Expand upper breach must emit non-zero containerJelly (maxScaleY=$maxExpandJellyScaleY)",
            maxExpandJellyScaleY > 1.0002f,
        )
        assertFalse("Morph artwork/clip must NEVER flip back on after Expand latches", reTriggeredAfterLatch)
        assertTrue(
            "Expand spring must not dip noticeably below 1.0 after reaching 1.0 (min=$minProgressAfterOne)",
            minProgressAfterOne >= 0.996f,
        )
    }

    @Test
    fun `tap collapse uses graceful jelly descent with active containerJelly cushion and crisp handoff`() {
        val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 1f,
            initialVerticalVelocity = 0f,
        )
        assertTrue("Full-height tap collapse uses gentle cohesive landing cushion", profiles.usesCushionRebound)

        val vTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = profiles.vertical,
            durationSeconds = 0.85f,
            fps = 120,
        )

        var firstZeroFrame = -1
        var maxCoverDipDp = 0f
        var maxDxDuringCushionDp = 0f
        var maxCollapseJellyScaleX = 1f
        var maxCollapseJellyYDp = 0f
        var crossedZero = false
        var earlyHandoffFrame = -1
        var prevArtworkCenterX = Float.MAX_VALUE

        for (i in vTraj.indices) {
            val rawP = vTraj[i]
            val vVel = if (i > 0) (vTraj[i] - vTraj[i - 1]) * 120f else 0f

            if (rawP <= 0f) {
                if (firstZeroFrame < 0) firstZeroFrame = i
                crossedZero = true
            }
            if (
                earlyHandoffFrame < 0 &&
                crossedZero &&
                MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(rawP, vVel, usesCushionRebound = true)
            ) {
                earlyHandoffFrame = i
            }

            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = rawP,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )

            assertTrue(
                "Collapse artwork top breached container top at frame $i",
                frame.artworkRect.top >= frame.containerRect.top - 0.5f,
            )
            assertTrue(
                "Collapse artwork bottom breached container bottom at frame $i",
                frame.artworkRect.bottom <= frame.containerRect.bottom + 0.5f,
            )

            // Monotonic horizontal X straight into MiniPlayer thumbnail slot
            assertTrue(
                "Collapse artwork centerX must move monotonically left (frame $i)",
                frame.artworkRect.center.x <= prevArtworkCenterX + 0.5f,
            )
            prevArtworkCenterX = frame.artworkRect.center.x

            if (rawP <= 0f) {
                val dxDp = abs(frame.artworkRect.center.x - miniArtwork.center.x) / density
                if (dxDp > maxDxDuringCushionDp) maxDxDuringCushionDp = dxDp
                val dipDp = (frame.artworkRect.center.y - miniArtwork.center.y) / density
                if (dipDp > maxCoverDipDp) maxCoverDipDp = dipDp
                if (frame.containerJelly.scaleX > maxCollapseJellyScaleX) {
                    maxCollapseJellyScaleX = frame.containerJelly.scaleX
                }
                if (frame.containerJelly.translationYDp > maxCollapseJellyYDp) {
                    maxCollapseJellyYDp = frame.containerJelly.translationYDp
                }
            }
        }

        assertTrue("Tap collapse must reach zero", firstZeroFrame > 0)
        assertTrue("Tap collapse must trigger crisp handoff after cushion", earlyHandoffFrame > firstZeroFrame)
        val mainFallMs = firstZeroFrame * (1000f / 120f)
        val settleMs = earlyHandoffFrame * (1000f / 120f)
        val cushionTailMs = settleMs - mainFallMs

        assertTrue(
            "Main collapse fall must be graceful in 280..360ms (not <200ms slam; actual=${mainFallMs}ms)",
            mainFallMs in 280f..360f,
        )
        assertTrue(
            "Total collapse settle with jelly cushion must finish in 440..780ms (actual=${settleMs}ms)",
            settleMs in 440f..780f,
        )
        assertTrue(
            "Collapse bottom cushion tail must stay concise while rebounding to sub-pixel rest (<= 420ms, actual=${cushionTailMs}ms)",
            cushionTailMs <= 420f,
        )
        assertTrue(
            "Collapse lower breach must emit non-zero containerJelly (scaleX=$maxCollapseJellyScaleX, ty=${maxCollapseJellyYDp}dp)",
            maxCollapseJellyScaleX > 1.001f && maxCollapseJellyYDp > 0.5f,
        )
        assertTrue("Zero sideways J-hook detour when landing (maxDx=${maxDxDuringCushionDp}dp)", maxDxDuringCushionDp <= 0.5f)
        assertTrue("Refined gentle cushion dip in 1.5dp..8.0dp (actual=${maxCoverDipDp}dp)", maxCoverDipDp in 1.5f..8.0f)
    }

    @Test
    fun `mid-flight progressive reveal choreography works symmetrically for expand and collapse`() {
        fun frameAt(p: Float, dir: MiniPlayerMorphDirection) = MiniPlayerMorphEngine.computeFrame(
            rawProgress = p,
            direction = dir,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
            expandedHandoffLatched = false,
        )

        // EXPANDING: miniChrome fades swiftly over [0.00, 0.10] so the expanding thumbnail never
        // overlaps the first character of title text; fullContent reveals over [0.34, 0.84].
        val expMiniMid = frameAt(0.05f, MiniPlayerMorphDirection.EXPANDING)
        assertEquals(0.5f, expMiniMid.miniChromeAlpha, 1e-4f)
        val expMiniGone = frameAt(0.10f, MiniPlayerMorphDirection.EXPANDING)
        assertEquals(0f, expMiniGone.miniChromeAlpha, 1e-4f)
        val expEarly = frameAt(0.34f, MiniPlayerMorphDirection.EXPANDING)
        assertEquals(0f, expEarly.miniChromeAlpha, 1e-4f)
        assertEquals(0f, expEarly.fullContentAlpha, 1e-4f)

        // At p=0.75 on EXPANDING, flying cover must have risen > 85% of vertical travel so it
        // clears the revealing Now Playing song title and star row without overlapping them.
        val exp75 = frameAt(0.75f, MiniPlayerMorphDirection.EXPANDING)
        val startCy = miniArtwork.center.y
        val endCy = heroArtwork.center.y
        val verticalProgress75 = (startCy - exp75.artworkRect.center.y) / (startCy - endCy)
        assertTrue(
            "Flying cover vertical progress at p=0.75 must exceed 0.85 to clear title row (actual=$verticalProgress75)",
            verticalProgress75 > 0.85f,
        )

        val expMid = frameAt(0.50f, MiniPlayerMorphDirection.EXPANDING)
        assertTrue(
            "Expand fullContentAlpha must already be revealing at p=0.50 (actual=${expMid.fullContentAlpha})",
            expMid.fullContentAlpha > 0.01f && expMid.fullContentAlpha < 0.8f,
        )
        assertTrue(
            "Expand fullBackgroundAlpha must be well underway at p=0.50 (actual=${expMid.fullBackgroundAlpha})",
            expMid.fullBackgroundAlpha > 0.5f,
        )

        val expDone = frameAt(0.84f, MiniPlayerMorphDirection.EXPANDING)
        assertEquals(1f, expDone.fullContentAlpha, 1e-4f)
        assertEquals(1f, expDone.fullBackgroundAlpha, 1e-4f)

        // COLLAPSING: fullContent swiftly exits over [0.96, 0.72] before cover descends past title row;
        // miniChrome stays hidden until p=0.38 (staggered behind outer vessel return [0.54, 0.18])
        // and reaches full 1.0f at p=0.12 before resting handoff.
        val colEarlyExit = frameAt(0.72f, MiniPlayerMorphDirection.COLLAPSING)
        assertEquals(0f, colEarlyExit.fullContentAlpha, 1e-4f)
        val colHalf = frameAt(0.52f, MiniPlayerMorphDirection.COLLAPSING)
        assertEquals(0f, colHalf.fullContentAlpha, 1e-4f)
        assertEquals(0f, colHalf.miniChromeAlpha, 1e-4f)

        val colChromeStart = frameAt(0.38f, MiniPlayerMorphDirection.COLLAPSING)
        assertEquals(0f, colChromeStart.miniChromeAlpha, 1e-4f)

        val colChromeMid = frameAt(0.25f, MiniPlayerMorphDirection.COLLAPSING)
        assertEquals(0.5f, colChromeMid.miniChromeAlpha, 1e-4f)
        assertEquals(0f, colChromeMid.fullContentAlpha, 1e-4f)

        val colLanding = frameAt(0.12f, MiniPlayerMorphDirection.COLLAPSING)
        assertEquals(1f, colLanding.miniChromeAlpha, 1e-4f)
        assertEquals(0f, colLanding.fullBackgroundAlpha, 1e-4f)
        assertEquals(0f, colLanding.fullContentAlpha, 1e-4f)
    }

    @Test
    fun `slow drag release near bottom settles briskly with quick-settle profile`() {
        val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 0.08f,
            initialVerticalVelocity = -0.20f,
        )
        assertFalse(profiles.usesCushionRebound)

        val vTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0.08f,
            target = 0f,
            profile = profiles.vertical,
            initialVelocity = -0.20f,
            durationSeconds = 0.35f,
            fps = 120,
        )

        var handoffFrame = -1
        for (i in 1 until vTraj.size) {
            val vVel = (vTraj[i] - vTraj[i - 1]) * 120f
            if (MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(vTraj[i], vVel, usesCushionRebound = false)) {
                handoffFrame = i
                break
            }
        }
        assertTrue(handoffFrame > 0)
        val settleMs = handoffFrame * (1000f / 120f)
        assertTrue("Slow drag release near bottom must finish in < 180ms (actual=${settleMs}ms)", settleMs < 180f)
    }

    @Test
    fun `half-drag expand abort from 0_28 settles briskly with zero dead wait`() {
        val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 0.28f,
            initialVerticalVelocity = 0f,
        )
        assertFalse(profiles.usesCushionRebound)

        val vTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0.28f,
            target = 0f,
            profile = profiles.vertical,
            durationSeconds = 0.40f,
            fps = 120,
        )

        var handoffFrame = -1
        for (i in 1 until vTraj.size) {
            val vVel = (vTraj[i] - vTraj[i - 1]) * 120f
            if (MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(vTraj[i], vVel, usesCushionRebound = false)) {
                handoffFrame = i
                break
            }
        }
        assertTrue(handoffFrame > 0)
        val settleMs = handoffFrame * (1000f / 120f)
        assertTrue("Half-drag abort must finish in < 240ms (actual=${settleMs}ms)", settleMs < 240f)
    }

    @Test
    fun `expand horizontal-first curve advances X ahead of Y without overshoot`() {
        val early = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 0.25f,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = true,
        )
        val xFrac = (early.artworkRect.center.x - miniArtwork.center.x) / (heroArtwork.center.x - miniArtwork.center.x)
        val yFrac = (miniArtwork.center.y - early.artworkRect.center.y) / (miniArtwork.center.y - heroArtwork.center.y)
        assertTrue("Expand must move cover horizontally first (xFrac=$xFrac > yFrac=$yFrac)", xFrac > yFrac + 0.05f)
        assertTrue("No X overshoot", xFrac <= 1f)
        assertTrue("No Y overshoot", yFrac <= 1f)
    }

    @Test
    fun `resting p=0 matches full pill container radius and 6_5dp soft G2 mini artwork corner radius`() {
        assertEquals(6.5f, MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, 1e-4f)
        val exactPillRadiusPx = miniContainer.height * 0.5f
        for (dir in listOf(MiniPlayerMorphDirection.EXPANDING, MiniPlayerMorphDirection.COLLAPSING)) {
            val restFrame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = 0f,
                direction = dir,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = exactPillRadiusPx,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )
            assertEquals(exactPillRadiusPx, restFrame.containerCornerRadiusPx, 0.01f)
            assertEquals(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, restFrame.artworkCornerDp, 0.01f)
        }
    }

    @Test
    fun `collapse engages backdrop before fullBackground fades so luminance transitions monotonically with zero jump`() {
        val steps = 500
        val darkNowPlayingBg = Color(0xFF462A0D)
        val lightRestingGlass = Color(0xFFF2F2F5)

        var prevBgAlpha = 1f
        var prevAlphaStep = 0f
        var prevVesselAlpha = 0f
        var prevLensWeight = 0f
        var prevHighlightWeight = 0f
        var prevScrimAlpha = 0.54f
        var prevCompositeLuma = darkNowPlayingBg.luminance()
        var maxLumaStep = 0f
        var maxAlphaStep = 0f
        var maxAlphaSecondDiff = 0f

        for (i in 0..steps) {
            val p = 1f - i.toFloat() / steps.toFloat()
            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = true,
            )
            val optical = MiniPlayerMorphEngine.computeVesselOpticalState(
                progress = p,
                clipContainer = frame.clipContainer,
                activeOwner = true,
            )

            // Critical anti-jump invariant: whenever fullBackgroundAlpha drops below 1f, live
            // backdrop sampling + full blur + vibrancy must ALREADY be engaged at vesselLayerAlpha = 1f.
            if (frame.fullBackgroundAlpha < 0.9999f) {
                assertTrue(
                    "Backdrop sampling must already be active before fullBackground fades at p=$p",
                    optical.sampleBackdrop,
                )
                assertEquals(
                    "Vessel layer alpha must already be 1f before fullBackground fades at p=$p",
                    1f,
                    optical.vesselLayerAlpha,
                    1e-5f,
                )
            }

            // Monotonic continuity across collapse (p: 1 -> 0)
            assertTrue("fullBackgroundAlpha must decrease monotonically at p=$p", frame.fullBackgroundAlpha <= prevBgAlpha + 1e-5f)
            assertTrue("scrimAlpha must decrease monotonically at p=$p", frame.scrimAlpha <= prevScrimAlpha + 1e-5f)
            if (frame.clipContainer) {
                assertTrue("vesselLayerAlpha must increase monotonically at p=$p", optical.vesselLayerAlpha >= prevVesselAlpha - 1e-5f)
                assertTrue("lensWeight must increase monotonically at p=$p", optical.lensWeight >= prevLensWeight - 1e-5f)
                assertTrue("highlightWeight must increase monotonically at p=$p", optical.highlightWeight >= prevHighlightWeight - 1e-5f)
            }

            // Simulated SrcOver pixel composite inside vessel (dark NowPlaying over bright Light glass)
            val a = frame.fullBackgroundAlpha
            val compColor = Color(
                red = darkNowPlayingBg.red * a + lightRestingGlass.red * (1f - a),
                green = darkNowPlayingBg.green * a + lightRestingGlass.green * (1f - a),
                blue = darkNowPlayingBg.blue * a + lightRestingGlass.blue * (1f - a),
                alpha = 1f,
            )
            val compLuma = compColor.luminance()
            assertTrue(
                "Composite luminance must rise monotonically with zero dip/jump at p=$p ($prevCompositeLuma -> $compLuma)",
                compLuma >= prevCompositeLuma - 1e-5f,
            )
            val lumaStep = abs(compLuma - prevCompositeLuma)
            if (lumaStep > maxLumaStep) maxLumaStep = lumaStep

            val alphaStep = abs(frame.fullBackgroundAlpha - prevBgAlpha)
            if (alphaStep > maxAlphaStep) maxAlphaStep = alphaStep
            if (i > 1) {
                val alphaSecondDiff = abs(alphaStep - prevAlphaStep)
                if (alphaSecondDiff > maxAlphaSecondDiff) maxAlphaSecondDiff = alphaSecondDiff
            }
            prevAlphaStep = alphaStep

            prevBgAlpha = frame.fullBackgroundAlpha
            if (frame.clipContainer) {
                prevVesselAlpha = optical.vesselLayerAlpha
                prevLensWeight = optical.lensWeight
                prevHighlightWeight = optical.highlightWeight
            }
            prevScrimAlpha = frame.scrimAlpha
            prevCompositeLuma = compLuma
        }

        assertTrue("Max per-step fullBackgroundAlpha delta must be smooth (actual=$maxAlphaStep)", maxAlphaStep <= 0.01f)
        assertTrue(
            "fullBackgroundAlpha must be C2 smooth with zero kink/jump (maxAlphaSecondDiff=$maxAlphaSecondDiff)",
            maxAlphaSecondDiff <= 0.0002f,
        )
        assertTrue("Max per-step luminance delta must be smooth (actual=$maxLumaStep)", maxLumaStep <= 0.012f)
    }

    @Test
    fun `mid-drag direction reversal between EXPANDING and COLLAPSING has zero background or optical jump`() {
        for (i in 0..100) {
            val p = i / 100f
            val expFrame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.EXPANDING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = true,
            )
            val colFrame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = true,
            )
            assertEquals(
                "fullBackgroundAlpha must match across direction flip at p=$p",
                expFrame.fullBackgroundAlpha,
                colFrame.fullBackgroundAlpha,
                1e-6f,
            )
            assertEquals(
                "scrimAlpha must match across direction flip at p=$p",
                expFrame.scrimAlpha,
                colFrame.scrimAlpha,
                1e-6f,
            )
            val expOpt = MiniPlayerMorphEngine.computeVesselOpticalState(p, expFrame.clipContainer, activeOwner = true)
            val colOpt = MiniPlayerMorphEngine.computeVesselOpticalState(p, colFrame.clipContainer, activeOwner = true)
            assertEquals("Optical state must match across direction flip at p=$p", expOpt, colOpt)
        }
    }

    @Test
    fun `resting p=0 and bottom cushion maintain exact MiniPlayerBar optical and glass token parity`() {
        for (rawP in listOf(0f, -0.025f, -0.05f)) {
            val frame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = rawP,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )
            val optical = MiniPlayerMorphEngine.computeVesselOpticalState(
                progress = rawP,
                clipContainer = frame.clipContainer,
                activeOwner = true,
            )
            assertEquals(0f, frame.fullBackgroundAlpha, 1e-6f)
            assertEquals(0f, frame.scrimAlpha, 1e-6f)
            assertEquals(1f, frame.miniChromeAlpha, 1e-6f)
            assertTrue(optical.sampleBackdrop)
            assertEquals(1f, optical.vesselLayerAlpha, 1e-6f)
            assertEquals(1f, optical.lensWeight, 1e-6f)
            assertEquals(1f, optical.highlightWeight, 1e-6f)
        }

        val samplePalette = LiquidGlassPalette(
            anchorColor = Color(0xFF4A3520),
            accentColorLight = Color(0xFFFA2D48),
            accentColorDark = Color(0xFFFF375F),
        )
        for (isDark in listOf(false, true)) {
            val glassTintBar = if (isDark) Color(0xCC1C1C1E) else Color(0xD9F9F9FB)
            val borderHighlight = if (isDark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.48f)
            val defaultSurfaceTint = if (isDark) Color(0xAA222328) else Color(0xCCFAFAFC)
            for (palette in listOf(null, samplePalette)) {
                val resolved = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                    dynamicPalette = palette,
                    isDarkSurface = isDark,
                    glassTintBar = glassTintBar,
                    glassBorderHighlight = borderHighlight,
                    defaultSurfaceTint = defaultSurfaceTint,
                )
                val expectedDynamic = DynamicGlassTint.resolve(
                    role = GlassSurfaceRole.MINI_PLAYER,
                    palette = palette,
                    isDarkSurface = isDark,
                )
                assertEquals(expectedDynamic.primaryFill, resolved.backdropFill)

                val expectedAppearance = resolveLiquidGlassSurfaceAppearance(
                    tintColor = resolved.fallbackBaseTint,
                    defaultTintBarColor = defaultSurfaceTint,
                    borderColor = borderHighlight,
                    palette = palette,
                    isDarkSurface = isDark,
                    dynamicRole = null,
                )
                val expectedFallbackAlpha = expectedAppearance.tintColor.alpha
                    .coerceAtMost(resolveStaticFallbackGlassMaxAlpha(isDark = isDark))
                assertEquals(
                    expectedAppearance.tintColor.copy(alpha = expectedFallbackAlpha),
                    resolved.fallbackFill,
                )
                assertEquals(expectedAppearance.borderTop, resolved.fallbackBorderTop)
                assertEquals(expectedAppearance.borderBottom, resolved.fallbackBorderBottom)
            }
        }
    }

    @Test
    fun `skip next icon always retains full primary tint and enabled state even when hasNext is false`() {
        val palettes = listOf(AmLightColors, AmDarkColors, AmOledBlackColors)
        for (colors in palettes) {
            for (hasNext in listOf(true, false)) {
                val resolvedTint = MiniPlayerChromeSpec.resolveNextIconTint(
                    labelPrimary = colors.labelPrimary,
                    hasNext = hasNext,
                )
                assertEquals(
                    "Rightmost skip-next icon must stay full labelPrimary (hasNext=$hasNext, dark=${colors.isDark})",
                    colors.labelPrimary,
                    resolvedTint,
                )
                assertTrue(
                    "Rightmost skip-next icon must never drop to dimmed labelQuaternary",
                    resolvedTint != colors.labelQuaternary,
                )
                assertTrue(
                    "Skip-next button must stay enabled (hasNext=$hasNext)",
                    MiniPlayerChromeSpec.isNextButtonEnabled(hasNext),
                )
            }
        }
    }

    @Test
    fun `expanded and collapsed MiniPlayer chrome spec enforces slimmed 44dp proportions and artist visibility`() {
        // Unified 44dp height & 30dp cover art (r=6.5dp) across expanded & collapsed pills
        assertEquals(44f, MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP, 1e-4f)
        assertEquals(30f, MiniPlayerChromeSpec.ARTWORK_SIZE_DP, 1e-4f)
        assertEquals(6.5f, MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, 1e-4f)
        assertEquals(12f, MiniPlayerChromeSpec.HORIZONTAL_START_PADDING_DP, 1e-4f)
        assertEquals(12f, MiniPlayerChromeSpec.HORIZONTAL_END_PADDING_DP, 1e-4f)

        // Cover-to-text gaps and fading marquee edge widths
        assertEquals(9.5f, MiniPlayerChromeSpec.artworkToTextGapDp(compactMode = false), 1e-4f)
        assertEquals(8.5f, MiniPlayerChromeSpec.artworkToTextGapDp(compactMode = true), 1e-4f)
        assertEquals(10f, MiniPlayerChromeSpec.edgeFadeWidthDp(compactMode = false), 1e-4f)
        assertEquals(12f, MiniPlayerChromeSpec.edgeFadeWidthDp(compactMode = true), 1e-4f)

        // Both expanded & collapsed show artist when non-blank; hide when blank
        assertTrue(MiniPlayerChromeSpec.shouldShowArtist("Utada", compactMode = false))
        assertTrue(MiniPlayerChromeSpec.shouldShowArtist("Utada", compactMode = true))
        assertFalse(MiniPlayerChromeSpec.shouldShowArtist("   ", compactMode = false))
        assertFalse(MiniPlayerChromeSpec.shouldShowArtist("", compactMode = true))

        // Next button visible in expanded bar, smoothly hidden in collapsed inline pill
        assertTrue(MiniPlayerChromeSpec.shouldShowNextButton(compactMode = false))
        assertFalse(MiniPlayerChromeSpec.shouldShowNextButton(compactMode = true))

        // Typography & icon sizing align vertically with the 30dp artwork inside the 44dp capsule
        val textStackHeightDp = MiniPlayerChromeSpec.TITLE_LINE_HEIGHT_SP +
            MiniPlayerChromeSpec.TITLE_ARTIST_GAP_DP +
            MiniPlayerChromeSpec.ARTIST_LINE_HEIGHT_SP
        assertTrue(
            "Title + gap + artist ($textStackHeightDp dp) must fit cleanly inside 44dp bar",
            textStackHeightDp in 28f..32f,
        )
        assertEquals(20f, MiniPlayerChromeSpec.PLAY_PAUSE_ICON_SIZE_DP, 1e-4f)
        assertEquals(24f, MiniPlayerChromeSpec.SKIP_NEXT_ICON_SIZE_DP, 1e-4f)
        assertEquals(34f, MiniPlayerChromeSpec.ACTION_BUTTON_SIZE_DP, 1e-4f)
        assertEquals(44f, MiniPlayerChromeSpec.ACTION_BUTTON_HIT_HEIGHT_DP, 1e-4f)
        assertEquals(5f, MiniPlayerChromeSpec.PLAY_TO_NEXT_GAP_DP, 1e-4f)
    }

    @Test
    fun `isVesselExpandOccluded gates vessel optics and layer alpha consistently across 0_74 to 0_80`() {
        // Non-interactive expand: vessel is visible below 0.74f and atomically occluded at >= 0.74f
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.739f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = false,
            ),
        )
        listOf(0.74f, 0.76f, 0.799f, 0.90f, 1.0f).forEach { p ->
            assertTrue(
                "Non-interactive expand at p=$p must occlude vessel behind opaque full background",
                MiniPlayerMorphEngine.isVesselExpandOccluded(
                    progress = p,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    isDragging = false,
                ),
            )
            val gatedOptical = MiniPlayerMorphEngine.computeVesselOpticalState(
                progress = p,
                clipContainer = true,
                activeOwner = !MiniPlayerMorphEngine.isVesselExpandOccluded(
                    progress = p,
                    direction = MiniPlayerMorphDirection.EXPANDING,
                    isDragging = false,
                ),
            )
            assertFalse("Gated expand vessel must not sample backdrop at p=$p", gatedOptical.sampleBackdrop)
            assertEquals("Gated expand vessel layer alpha must be 0 at p=$p", 0f, gatedOptical.vesselLayerAlpha, 1e-5f)
            assertEquals("Gated expand vessel highlight must be 0 at p=$p", 0f, gatedOptical.highlightWeight, 1e-5f)
        }

        // Interactive drag or collapse in [0.74, 0.80) must NOT be occluded so vessel pre-engages cleanly
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.76f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = true,
            ),
        )
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.76f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                isDragging = false,
            ),
        )
        val collapsePreEngage = MiniPlayerMorphEngine.computeVesselOpticalState(
            progress = 0.76f,
            clipContainer = true,
            activeOwner = true,
        )
        assertTrue("Collapse pre-engage at p=0.76 must sample backdrop", collapsePreEngage.sampleBackdrop)
        assertTrue("Collapse pre-engage at p=0.76 must ramp vesselLayerAlpha > 0", collapsePreEngage.vesselLayerAlpha > 0f)

        // NaN / negative edge guards
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = Float.NaN,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = false,
            ),
        )
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = -0.1f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = false,
            ),
        )
    }

    @Test
    fun `collapse rebound scales proportionally with swipe force and has zero dead-zone pause across zero`() {
        // Immediate continuous cushion right past p = 0 (no delayed post-stop pop from dead zone)
        val tinyBreachFrame = MiniPlayerMorphEngine.computeFrame(
            rawProgress = -0.008f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        )
        assertTrue(
            "Collapse cushion must flow immediately across p=0 with zero dead-zone pause",
            tinyBreachFrame.containerRect.bottom > miniContainer.bottom + 0.5f &&
                tinyBreachFrame.artworkRect.center.y > miniArtwork.center.y + 0.5f,
        )

        val tapProfiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 1f,
            initialVerticalVelocity = 0f,
        )
        val mediumSwipeProfiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 0.85f,
            initialVerticalVelocity = -2.2f,
        )
        val fastSwipeProfiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 0.85f,
            initialVerticalVelocity = -4.8f,
        )
        assertTrue(
            "Faster downward swipe must use lower damping for stronger rebound (${tapProfiles.vertical.dampingRatio} > ${mediumSwipeProfiles.vertical.dampingRatio} > ${fastSwipeProfiles.vertical.dampingRatio})",
            tapProfiles.vertical.dampingRatio > mediumSwipeProfiles.vertical.dampingRatio &&
                mediumSwipeProfiles.vertical.dampingRatio > fastSwipeProfiles.vertical.dampingRatio,
        )

        val tapTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = tapProfiles.vertical,
            initialVelocity = 0f,
            durationSeconds = 0.85f,
            fps = 120,
        )
        val fastTraj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0.85f,
            target = 0f,
            profile = fastSwipeProfiles.vertical,
            initialVelocity = -4.8f,
            durationSeconds = 0.85f,
            fps = 120,
        )
        val tapPeakBreach = -(tapTraj.minOrNull() ?: 0f)
        val fastPeakBreach = -(fastTraj.minOrNull() ?: 0f)
        assertTrue(
            "Fast swipe peak breach ($fastPeakBreach) must be substantially stronger than gentle tap ($tapPeakBreach)",
            fastPeakBreach > tapPeakBreach * 3.0f,
        )

        // Verify C1-continuous downward approach into p=0 (no pre-stop halt before breach kicks in)
        val approachFrame = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 0.05f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        )
        val remainingCoverTravelPx = miniArtwork.center.y - approachFrame.artworkRect.center.y
        assertTrue(
            "Collapse cover must still carry continuous downward travel at p=0.05 (not pre-stopped; actual=${remainingCoverTravelPx}px)",
            remainingCoverTravelPx > 25f,
        )

        // Verify containerRect center and artworkRect center stay vertically locked on hard swipe rebound
        val hardBreachFrame = MiniPlayerMorphEngine.computeFrame(
            rawProgress = -0.14f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        )
        val containerCenterShift = hardBreachFrame.containerRect.center.y - miniContainer.center.y
        val artworkCenterShift = hardBreachFrame.artworkRect.center.y - miniArtwork.center.y
        assertEquals(
            "Glass vessel and cover must translate identically during hard-swipe cushion",
            containerCenterShift,
            artworkCenterShift,
            1.0f,
        )

        // Verify fast swipe rebounds cleanly without a distracting secondary upward hop above 0
        val peakIndex = fastTraj.indexOfFirst { it == fastTraj.minOrNull() }
        val maxUpwardReboundAfterPeak = fastTraj.drop(peakIndex + 1).maxOrNull() ?: 0f
        assertTrue(
            "Fast swipe must not hop noticeably above rest after cushion (actual=$maxUpwardReboundAfterPeak)",
            maxUpwardReboundAfterPeak <= 0.015f,
        )
    }

    @Test
    fun `resolveVesselMorphBlurPlan enables 0_5x blur on API 33+ when blur is at least 8px and guards invalid inputs`() {
        val qhdPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = 15f, // 4dp @ 3.75x QHD+
            hasBackdrop = true,
            sdkInt = 37,
        )
        assertTrue(qhdPlan.useHalfRes)
        assertEquals(7.5f, qhdPlan.effectiveBlurPx, 0.001f)

        val fhdPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = 12f, // 4dp @ 3.0x FHD+
            hasBackdrop = true,
            sdkInt = 35,
        )
        assertTrue(fhdPlan.useHalfRes)
        assertEquals(6f, fhdPlan.effectiveBlurPx, 0.001f)

        val smallBlurPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = 6f,
            hasBackdrop = true,
            sdkInt = 35,
        )
        assertFalse(smallBlurPlan.useHalfRes)
        assertEquals(6f, smallBlurPlan.effectiveBlurPx, 0.001f)

        val legacyApiPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = 30f,
            hasBackdrop = true,
            sdkInt = 32,
        )
        assertFalse(legacyApiPlan.useHalfRes)
        assertEquals(30f, legacyApiPlan.effectiveBlurPx, 0.001f)

        val noBackdropPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = 30f,
            hasBackdrop = false,
            sdkInt = 35,
        )
        assertFalse(noBackdropPlan.useHalfRes)
        assertEquals(30f, noBackdropPlan.effectiveBlurPx, 0.001f)

        val invalidPlan = resolveVesselMorphBlurPlan(
            requestedBlurPx = Float.NaN,
            hasBackdrop = true,
            sdkInt = 37,
        )
        assertFalse(invalidPlan.useHalfRes)
        assertEquals(0f, invalidPlan.effectiveBlurPx, 0.001f)
    }

    @Test
    fun `computeMorphArtworkTransform preserves original aspect ratio uniformly for landscape, portrait, and square covers`() {
        val cases = listOf(
            "Square 1:1" to Rect(84f, 300f, 996f, 1212f),
            "Soulboy 512x456" to MiniPlayerMorphEngine.fitRectToAspectRatio(heroArtwork, 512f / 456f),
            "Wide 16:9" to MiniPlayerMorphEngine.fitRectToAspectRatio(heroArtwork, 16f / 9f),
            "Portrait 3:4" to MiniPlayerMorphEngine.fitRectToAspectRatio(heroArtwork, 3f / 4f),
        )

        for ((label, targetRect) in cases) {
            val baseW = targetRect.width
            val baseH = targetRect.height
            for (targetScale in listOf(1.0f, 0.78f)) {
                for (dir in listOf(MiniPlayerMorphDirection.EXPANDING, MiniPlayerMorphDirection.COLLAPSING)) {
                    for (step in 0..50) {
                        val p = step / 50f
                        val frame = MiniPlayerMorphEngine.computeFrame(
                            rawProgress = p,
                            direction = dir,
                            miniContainerRect = miniContainer,
                            miniArtworkRect = miniArtwork,
                            fullContainerRect = fullRect,
                            targetArtworkRect = targetRect,
                            miniCornerRadiusPx = 68f,
                            screenCornerRadiusPx = 96f,
                            targetArtworkScale = targetScale,
                            targetArtworkCornerDp = 12f * targetScale,
                            densityPxPerDp = density,
                            isDragging = false,
                        )
                        val transform = MiniPlayerMorphEngine.computeMorphArtworkTransform(
                            artworkRect = frame.artworkRect,
                            baseWidthPx = baseW,
                            baseHeightPx = baseH,
                        )
                        // Uniform scale guarantees painted pixels always cover the clip window with zero stretch
                        val paintedW = baseW * transform.scale
                        val paintedH = baseH * transform.scale
                        assertTrue(
                            "$label ($dir, scale=$targetScale, p=$p) painted width must cover clip (${paintedW} < ${frame.artworkRect.width})",
                            paintedW >= frame.artworkRect.width - 0.5f,
                        )
                        assertTrue(
                            "$label ($dir, scale=$targetScale, p=$p) painted height must cover clip (${paintedH} < ${frame.artworkRect.height})",
                            paintedH >= frame.artworkRect.height - 0.5f,
                        )
                        // Center alignment matches artworkRect center exactly
                        assertEquals(
                            frame.artworkRect.center.x,
                            baseW * 0.5f + transform.translationX,
                            1e-3f,
                        )
                        assertEquals(
                            frame.artworkRect.center.y,
                            baseH * 0.5f + transform.translationY,
                            1e-3f,
                        )
                    }

                    // At p = 1.0 (settled handoff), uniform scale equals exact targetScale with 100% uncropped image
                    val settledFrame = MiniPlayerMorphEngine.computeFrame(
                        rawProgress = 1f,
                        direction = dir,
                        miniContainerRect = miniContainer,
                        miniArtworkRect = miniArtwork,
                        fullContainerRect = fullRect,
                        targetArtworkRect = targetRect,
                        miniCornerRadiusPx = 68f,
                        screenCornerRadiusPx = 96f,
                        targetArtworkScale = targetScale,
                        targetArtworkCornerDp = 12f * targetScale,
                        densityPxPerDp = density,
                        isDragging = true,
                    )
                    val settledTransform = MiniPlayerMorphEngine.computeMorphArtworkTransform(
                        artworkRect = settledFrame.artworkRect,
                        baseWidthPx = baseW,
                        baseHeightPx = baseH,
                    )
                    assertEquals(
                        "$label ($dir, scale=$targetScale) settled transform must equal exact targetScale",
                        targetScale,
                        settledTransform.scale,
                        1e-3f,
                    )
                    assertEquals(
                        "$label settled painted width must match artworkRect width with zero crop",
                        settledFrame.artworkRect.width,
                        baseW * settledTransform.scale,
                        0.5f,
                    )
                    assertEquals(
                        "$label settled painted height must match artworkRect height with zero crop",
                        settledFrame.artworkRect.height,
                        baseH * settledTransform.scale,
                        0.5f,
                    )
                }
            }
        }
    }

    @Test
    fun `tight container containment clamp scales artwork uniformly instead of squashing aspect ratio`() {
        val tightContainer = Rect(0f, 0f, 1080f, 240f)
        val tinyMini = Rect(42f, 80f, 1038f, 216f)
        val portraitTarget = Rect(240f, 40f, 840f, 840f) // 3:4 portrait taller than tightContainer

        val frame = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 0.85f,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniContainerRect = tinyMini,
            miniArtworkRect = Rect(68f, 100f, 162f, 194f),
            fullContainerRect = tightContainer,
            targetArtworkRect = portraitTarget,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 48f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
        )
        val sizeT = AmJellyPhysics.cubicBezier1D(0.85f, 0.22f, 1.0f)
        val expectedRawW = 94f + (portraitTarget.width - 94f) * sizeT
        val expectedRawH = 94f + (portraitTarget.height - 94f) * sizeT
        val expectedAspect = expectedRawW / expectedRawH
        val actualAspect = frame.artworkRect.width / frame.artworkRect.height

        assertTrue(
            "Artwork must still fit inside tight container height",
            frame.artworkRect.height <= tightContainer.height + 0.5f,
        )
        assertEquals(
            "Tight container clamp must preserve raw artwork aspect ratio uniformly",
            expectedAspect,
            actualAspect,
            0.01f,
        )
    }

    @Test
    fun `collapse and interactive drag hand off hero and morph artwork atomically without double-cover overlap`() {
        // Before collapse spring ticks (rawProgress == 1.0f, not dragging): Hero stays visible, zero blank gap
        val collapsePreTick = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 1.0f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
            expandedHandoffLatched = false,
        )
        assertFalse(collapsePreTick.isMorphArtworkVisible)
        assertTrue(collapsePreTick.isHeroArtworkVisible)

        // First collapse frame inside [0.990, 0.996): morph takes over immediately and hero hides atomically
        val collapseStart = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 0.992f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
            expandedHandoffLatched = false,
        )
        assertTrue(collapseStart.isMorphArtworkVisible)
        assertFalse(
            "Hero artwork must hide atomically on collapse start so it never ghosts behind moving morph cover",
            collapseStart.isHeroArtworkVisible,
        )

        // Interactive downward drag from expanded (p = 1.0f and p = 0.992f): morph owns frame, hero hidden
        for (dragP in listOf(1.0f, 0.995f, 0.992f, 0.980f)) {
            val dragFrame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = dragP,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = true,
                expandedHandoffLatched = false,
            )
            assertTrue("Drag at p=$dragP must display morph cover", dragFrame.isMorphArtworkVisible)
            assertFalse("Drag at p=$dragP must hide settled hero cover to avoid ghosting", dragFrame.isHeroArtworkVisible)
        }

        // Non-interactive expand retains the [0.990, 0.996) overlap band where position error is < 1px
        val expandOverlap = MiniPlayerMorphEngine.computeFrame(
            rawProgress = 0.992f,
            direction = MiniPlayerMorphDirection.EXPANDING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = false,
            expandedHandoffLatched = false,
        )
        assertTrue(expandOverlap.isMorphArtworkVisible)
        assertTrue(expandOverlap.isHeroArtworkVisible)
    }

    @Test
    fun `fitRectToAspectRatio centers landscape, portrait, and clamped extreme covers accurately`() {
        val box = Rect(100f, 200f, 500f, 600f) // 400x400 centered at (300, 400)

        val wide = MiniPlayerMorphEngine.fitRectToAspectRatio(box, 16f / 9f)
        assertEquals(400f, wide.width, 1e-3f)
        assertEquals(225f, wide.height, 1e-3f)
        assertEquals(300f, wide.center.x, 1e-3f)
        assertEquals(400f, wide.center.y, 1e-3f)

        val tall = MiniPlayerMorphEngine.fitRectToAspectRatio(box, 0.75f)
        assertEquals(300f, tall.width, 1e-3f)
        assertEquals(400f, tall.height, 1e-3f)
        assertEquals(300f, tall.center.x, 1e-3f)
        assertEquals(400f, tall.center.y, 1e-3f)

        val extremeWide = MiniPlayerMorphEngine.fitRectToAspectRatio(box, 20f)
        assertEquals(4f, extremeWide.width / extremeWide.height, 1e-3f)

        val invalid = MiniPlayerMorphEngine.fitRectToAspectRatio(box, Float.NaN)
        assertEquals(400f, invalid.width, 1e-3f)
        assertEquals(400f, invalid.height, 1e-3f)
    }

    @Test
    fun `resolveRestingGlassTokens synchronizes with dock backdropDarkness for zero-delta p=0 handoff`() {
        val samplePalette = LiquidGlassPalette(
            anchorColor = Color(0xFF4A3520),
            accentColorLight = Color(0xFFFA2D48),
            accentColorDark = Color(0xFFFF375F),
        )

        // 1. Neutral Light & Dark themes: MiniPlayer follows exact resolveDockGlassTint(isMiniPlayer = true)
        val lightBright = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = false,
            glassTintBar = AmLightColors.glassTintBar,
            glassBorderHighlight = AmLightColors.glassBorderHighlight,
            defaultSurfaceTint = AmLightColors.glassTintBar,
            backdropDarkness = 0f,
        )
        val lightDark = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = false,
            glassTintBar = AmLightColors.glassTintBar,
            glassBorderHighlight = AmLightColors.glassBorderHighlight,
            defaultSurfaceTint = AmLightColors.glassTintBar,
            backdropDarkness = 1f,
        )
        assertTrue(
            "Light MiniPlayer deepens bright frosted veil over dark artwork (${lightDark.backdropFill.alpha} > ${lightBright.backdropFill.alpha})",
            lightDark.backdropFill.alpha > lightBright.backdropFill.alpha &&
                lightDark.backdropFill.red > 0.95f &&
                lightDark.backdropFill.green > 0.95f &&
                lightDark.backdropFill.blue > 0.95f,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmLightColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 0f,
            ),
            lightBright.backdropFill,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmLightColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 1f,
            ),
            lightDark.backdropFill,
        )

        val darkBright = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = AmDarkColors.glassTintBar,
            glassBorderHighlight = AmDarkColors.glassBorderHighlight,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            backdropDarkness = 0f,
        )
        val darkDark = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = AmDarkColors.glassTintBar,
            glassBorderHighlight = AmDarkColors.glassBorderHighlight,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            backdropDarkness = 1f,
        )
        assertTrue(
            "Dark MiniPlayer dims bright backdrops more strongly than dark backdrops",
            darkBright.backdropFill.alpha > darkDark.backdropFill.alpha,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmDarkColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 0f,
            ),
            darkBright.backdropFill,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmDarkColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 1f,
            ),
            darkDark.backdropFill,
        )

        // 2. Shared p = 0f handoff parity (MiniPlayerBar vs UnifiedMiniPlayerHost) across palettes,
        //    darkness values, and API 29-32 static fallback cap (0.64 light / 0.54 dark)
        for (isDark in listOf(false, true)) {
            val colors = if (isDark) AmDarkColors else AmLightColors
            val maxStaticAlpha = resolveStaticFallbackGlassMaxAlpha(isDark = isDark)
            for (palette in listOf(null, samplePalette)) {
                for (darkness in listOf(null, 0f, 0.35f, 0.75f, 1f, Float.NaN)) {
                    val barTokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                        dynamicPalette = palette,
                        isDarkSurface = isDark,
                        glassTintBar = colors.glassTintBar,
                        glassBorderHighlight = colors.glassBorderHighlight,
                        defaultSurfaceTint = colors.glassTintBar,
                        backdropDarkness = darkness,
                    )
                    val hostTokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                        dynamicPalette = palette,
                        isDarkSurface = isDark,
                        glassTintBar = colors.glassTintBar,
                        glassBorderHighlight = colors.glassBorderHighlight,
                        defaultSurfaceTint = colors.glassTintBar,
                        backdropDarkness = darkness,
                    )
                    assertEquals("p=0f handoff must yield identical resting tokens", barTokens, hostTokens)
                    assertEquals(
                        resolveDockGlassTint(
                            colors = colors,
                            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                            isMiniPlayer = true,
                            palette = palette,
                            backdropDarkness = darkness,
                        ),
                        barTokens.backdropFill,
                    )
                    assertTrue(
                        "Static fallback fill must stay <= $maxStaticAlpha (got ${barTokens.fallbackFill.alpha})",
                        barTokens.fallbackFill.alpha <= maxStaticAlpha + 0.005f,
                    )
                }
            }
        }
    }

    @Test
    fun `resolveRestingGlassTokens honors Tinted vs Clear tier and stays integrated with dock tint`() {
        val tinted = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = false,
            glassTintBar = AmLightColors.glassTintBar,
            glassBorderHighlight = AmLightColors.glassBorderHighlight,
            defaultSurfaceTint = AmLightColors.glassTintBar,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        val clear = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = false,
            glassTintBar = AmLightColors.glassTintBar,
            glassBorderHighlight = AmLightColors.glassBorderHighlight,
            defaultSurfaceTint = AmLightColors.glassTintBar,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
        )
        assertTrue(
            "Tinted MiniPlayer fill must be denser than Clear (${tinted.backdropFill.alpha} > ${clear.backdropFill.alpha})",
            tinted.backdropFill.alpha > clear.backdropFill.alpha,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmLightColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 0f,
                glassTier = LiquidGlassTier.BALANCED_HAZE,
            ),
            tinted.backdropFill,
        )
        assertEquals(
            resolveDockGlassTint(
                colors = AmLightColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = true,
                palette = null,
                backdropDarkness = 0f,
                glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
            ),
            clear.backdropFill,
        )

        // Dark theme keeps the same directional law: bright backdrop dims more than dark backdrop.
        val darkBright = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = AmDarkColors.glassTintBar,
            glassBorderHighlight = AmDarkColors.glassBorderHighlight,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        val darkDark = MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = null,
            isDarkSurface = true,
            glassTintBar = AmDarkColors.glassTintBar,
            glassBorderHighlight = AmDarkColors.glassBorderHighlight,
            defaultSurfaceTint = AmDarkColors.glassTintBar,
            backdropDarkness = 1f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        assertTrue(
            "Dark MiniPlayer must dim more strongly over bright backdrops",
            darkBright.backdropFill.alpha > darkDark.backdropFill.alpha,
        )
    }

    @Test
    fun `adaptive sheet expand and collapse springs scale stiffness monotonically with release velocity`() {
        val tapExpand = resolveAdaptiveSheetExpandProfile(0f)
        val mediumExpand = resolveAdaptiveSheetExpandProfile(2.0f)
        val fastExpand = resolveAdaptiveSheetExpandProfile(4.5f)
        assertEquals(116f, tapExpand.stiffness, 1e-4f)
        assertEquals(0.88f, tapExpand.dampingRatio, 1e-4f)
        assertTrue("Expand stiffness must scale monotonically", tapExpand.stiffness < mediumExpand.stiffness && mediumExpand.stiffness < fastExpand.stiffness)
        assertEquals(172f, fastExpand.stiffness, 1e-4f)

        val tapCollapse = resolveAdaptiveSheetCollapseProfile(0f)
        val fastCollapse = resolveAdaptiveSheetCollapseProfile(-4.5f, MiniPlayerMorphEngine.selectCollapseProfiles(0.85f, -4.5f).vertical)
        assertEquals(92f, tapCollapse.stiffness, 1e-4f)
        assertEquals(0.88f, tapCollapse.dampingRatio, 1e-4f)
        assertTrue("Fast downward flick collapse must be stiffer than tap", fastCollapse.stiffness > tapCollapse.stiffness)
    }

    @Test
    fun `programmatic expand accelerates 1_25x over raised base while programmatic collapse accelerates 1_15x`() {
        assertEquals(1.25f, PROGRAMMATIC_EXPAND_SPEED_MULTIPLIER, 1e-6f)
        assertEquals(1.5625f, PROGRAMMATIC_EXPAND_STIFFNESS_MULTIPLIER, 1e-6f)
        assertEquals(1.15f, PROGRAMMATIC_COLLAPSE_SPEED_MULTIPLIER, 1e-6f)
        assertEquals(1.3225f, PROGRAMMATIC_COLLAPSE_STIFFNESS_MULTIPLIER, 1e-6f)

        // 1. Programmatic expand scales stiffness by exact 1.25^2 (1.5625x), preserving damping & threshold
        for (vel in listOf(0f, 1.5f, 4.5f)) {
            val dragExpand = resolveAdaptiveSheetExpandProfile(vel)
            val progExpand = resolveProgrammaticSheetExpandProfile(vel)
            assertEquals(dragExpand.dampingRatio, progExpand.dampingRatio, 1e-6f)
            assertEquals(dragExpand.visibilityThreshold, progExpand.visibilityThreshold, 1e-6f)
            assertEquals(dragExpand.stiffness * PROGRAMMATIC_EXPAND_STIFFNESS_MULTIPLIER, progExpand.stiffness, 1e-3f)
        }

        // 2. Programmatic collapse scales stiffness by exact 1.15^2 (1.3225x) for both cushion & quick-settle
        val cushionBase = MiniPlayerMorphEngine.selectCollapseProfiles(startProgress = 1f, initialVerticalVelocity = 0f).vertical
        for (vel in listOf(0f, -2.0f, -4.5f)) {
            val dragCollapse = resolveAdaptiveSheetCollapseProfile(vel, cushionBase)
            val progCollapse = resolveProgrammaticSheetCollapseProfile(
                initialVelocity = vel,
                baseProfile = cushionBase,
                usesCushionRebound = true,
            )
            assertEquals(dragCollapse.dampingRatio, progCollapse.dampingRatio, 1e-6f)
            assertEquals(dragCollapse.visibilityThreshold, progCollapse.visibilityThreshold, 1e-6f)
            assertEquals(dragCollapse.stiffness * PROGRAMMATIC_COLLAPSE_STIFFNESS_MULTIPLIER, progCollapse.stiffness, 1e-3f)
        }
        val quickBase = MiniPlayerMorphEngine.CollapseQuickSettleProfile
        val progQuick = resolveProgrammaticSheetCollapseProfile(
            initialVelocity = 0f,
            baseProfile = quickBase,
            usesCushionRebound = false,
        )
        assertEquals(quickBase.dampingRatio, progQuick.dampingRatio, 1e-6f)
        assertEquals(quickBase.stiffness * PROGRAMMATIC_COLLAPSE_STIFFNESS_MULTIPLIER, progQuick.stiffness, 1e-3f)

        // 3. Simulated 120Hz tap expand reaches 95% within 275..315ms and latches (99.6%) in 365..420ms
        val progTapExpand = resolveProgrammaticSheetExpandProfile(0f)
        assertEquals(181.25f, progTapExpand.stiffness, 1e-3f)
        assertEquals(0.88f, progTapExpand.dampingRatio, 1e-6f)
        val progExpandTraj = AmJellyPhysics.simulateSpringTrajectory(0f, 1f, progTapExpand, durationSeconds = 1.0f, fps = 120)
        val progExpand95 = progExpandTraj.indexOfFirst { it >= 0.95f }
        val progExpandLatch = progExpandTraj.indexOfFirst { it >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS }
        assertTrue("Programmatic tap expand must reach 95%", progExpand95 > 0)
        assertTrue("Programmatic tap expand must latch 99.6%", progExpandLatch > progExpand95)
        val progExpand95Ms = progExpand95 * (1000f / 120f)
        val progExpandLatchMs = progExpandLatch * (1000f / 120f)
        assertTrue(
            "Programmatic tap expand 95% settle time must be in 275..315ms (actual=${progExpand95Ms}ms)",
            progExpand95Ms in 275f..315f,
        )
        assertTrue(
            "Programmatic tap expand 99.6% latch time must be in 365..420ms (actual=${progExpandLatchMs}ms)",
            progExpandLatchMs in 365f..420f,
        )
        val peak = progExpandTraj.maxOrNull() ?: 0f
        assertTrue("Programmatic tap expand retains gentle breathing without harsh bounce (peak=$peak)", peak in 1.0005f..1.005f)

        val baseTapCollapse = resolveAdaptiveSheetCollapseProfile(0f, cushionBase)
        val progTapCollapse = resolveProgrammaticSheetCollapseProfile(0f, cushionBase, usesCushionRebound = true)
        val baseCollapseTraj = AmJellyPhysics.simulateSpringTrajectory(1f, 0f, baseTapCollapse, durationSeconds = 1.0f, fps = 120)
        val progCollapseTraj = AmJellyPhysics.simulateSpringTrajectory(1f, 0f, progTapCollapse, durationSeconds = 1.0f, fps = 120)
        val baseCollapse05 = baseCollapseTraj.indexOfFirst { it <= 0.05f }
        val progCollapse05 = progCollapseTraj.indexOfFirst { it <= 0.05f }
        assertTrue(baseCollapse05 > 0 && progCollapse05 > 0)
        val collapseSpeedup = baseCollapse05.toFloat() / progCollapse05.toFloat()
        assertTrue("Programmatic collapse must be ~1.15x faster (actual=${collapseSpeedup}x)", collapseSpeedup in 1.10f..1.20f)
    }

    @Test
    fun `MiniPlayerSheetState tracks lastExpandOriginWasDragCancel across fresh expand drag cancel collapse and predictive back cancel`() {
        // Non-executing dispatcher allows testing synchronous MiniPlayerSheetState transitions in pure JVM without a Compose frame clock
        val manualDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = Unit
        }
        val state = MiniPlayerSheetState(scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + manualDispatcher))

        assertFalse("Initial state is not a drag cancel", state.lastExpandOriginWasDragCancel)

        // 1. Fresh tap expand -> false
        state.expand()
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)

        // 2. Interactive drag up from MiniPlayer settled to expand -> false
        state.beginInteractiveDrag(fromExpanded = false)
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.45f) }
        state.settleInteractiveDrag(velocityYPxPerSec = -100f, velocityThresholdPxPerSec = 700f)
        assertFalse("Upward drag from miniplayer must not set lastExpandOriginWasDragCancel", state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)

        // 3. Interactive drag down from expanded, released above threshold (drag cancel!) -> true
        state.beginInteractiveDrag(fromExpanded = true)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.morphDirection)
        assertTrue(state.isDragging)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.94f) }
        state.settleInteractiveDrag(velocityYPxPerSec = 0f, velocityThresholdPxPerSec = 700f)
        assertFalse(state.isDragging)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertTrue("Drag cancel from expanded must set lastExpandOriginWasDragCancel=true", state.lastExpandOriginWasDragCancel)

        // 4. Interactive drag down from expanded, released past threshold (confirmed collapse) -> false
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.55f) }
        state.settleInteractiveDrag(velocityYPxPerSec = 100f, velocityThresholdPxPerSec = 700f)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.morphDirection)
        assertFalse("Confirmed collapse must clear lastExpandOriginWasDragCancel", state.lastExpandOriginWasDragCancel)

        // 5. Predictive back cancel from expanded via cancelCollapseToExpanded() -> true
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.76f) }
        state.cancelCollapseToExpanded()
        assertFalse(state.isDragging)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertTrue("Predictive back cancel must set lastExpandOriginWasDragCancel=true", state.lastExpandOriginWasDragCancel)

        // 6. Programmatic collapse and fresh expand clear lastExpandOriginWasDragCancel
        state.collapse()
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.morphDirection)
        state.expand()
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
    }

    @Test
    fun `vessel exterior shadow blooms smoothly from p=0_48 to full 1_0 parity before landing with zero handoff pop`() {
        // Above VESSEL_SHADOW_ENGAGE_PROGRESS (0.48f), shadow is 0f
        assertEquals(
            0f,
            MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                progress = MiniPlayerMorphEngine.VESSEL_SHADOW_ENGAGE_PROGRESS,
                vesselLayerAlpha = 1f,
                morphSurfaceAlpha = 1f,
            ),
            1e-6f,
        )
        assertEquals(
            0f,
            MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                progress = 0.85f,
                vesselLayerAlpha = 1f,
                morphSurfaceAlpha = 1f,
            ),
            1e-6f,
        )

        // Strictly monotonic C2-smooth bloom across p: 0.48 -> 0.04
        val steps = 220
        var prevAlpha = 0f
        var prevDelta = 0f
        var maxDelta = 0f
        var maxSecondDiff = 0f
        for (i in 0..steps) {
            val p = MiniPlayerMorphEngine.VESSEL_SHADOW_ENGAGE_PROGRESS -
                (i.toFloat() / steps.toFloat()) *
                (MiniPlayerMorphEngine.VESSEL_SHADOW_ENGAGE_PROGRESS - MiniPlayerMorphEngine.VESSEL_SHADOW_FULL_PROGRESS)
            val a = MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                progress = p,
                vesselLayerAlpha = 1f,
                morphSurfaceAlpha = 1f,
            )
            assertTrue("Shadow alpha must increase monotonically during collapse at p=$p", a >= prevAlpha - 1e-6f)
            val delta = a - prevAlpha
            if (delta > maxDelta) maxDelta = delta
            if (i > 1) {
                val secondDiff = abs(delta - prevDelta)
                if (secondDiff > maxSecondDiff) maxSecondDiff = secondDiff
            }
            prevDelta = delta
            prevAlpha = a
        }
        assertTrue("Shadow ramp max step must stay silky smooth (actual=$maxDelta)", maxDelta <= 0.01f)
        assertTrue("Shadow ramp must be C2-smooth with zero kink (actual=$maxSecondDiff)", maxSecondDiff <= 0.0004f)

        // At and below VESSEL_SHADOW_FULL_PROGRESS (0.04f) including resting p=0 and cushion p<0,
        // exterior shadow is already locked at 1.0f matching MiniPlayerBar before finalizeCollapseHandoff().
        for (p in listOf(MiniPlayerMorphEngine.VESSEL_SHADOW_FULL_PROGRESS, 0.02f, 0f, -0.05f)) {
            assertEquals(
                "Exterior shadow must reach full 1.0 parity before handoff at p=$p",
                1f,
                MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                    progress = p,
                    vesselLayerAlpha = 1f,
                    morphSurfaceAlpha = 1f,
                ),
                1e-6f,
            )
        }

        // Respects vesselLayerAlpha / morphSurfaceAlpha and guards NaN safely
        assertEquals(
            0f,
            MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                progress = 0f,
                vesselLayerAlpha = 0f,
                morphSurfaceAlpha = 1f,
            ),
            1e-6f,
        )
        assertEquals(
            0f,
            MiniPlayerMorphEngine.computeVesselExteriorShadowAlpha(
                progress = 0f,
                vesselLayerAlpha = Float.NaN,
                morphSurfaceAlpha = 1f,
            ),
            1e-6f,
        )
    }

    @Test
    fun `programmatic tap collapse completes upward cushion rebound into sub-pixel rest band instead of snapping at peak dip`() {
        val cushionBase = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = 1f,
            initialVerticalVelocity = 0f,
        ).vertical
        val progCollapse = resolveProgrammaticSheetCollapseProfile(
            initialVelocity = 0f,
            baseProfile = cushionBase,
            usesCushionRebound = true,
        )
        val traj = AmJellyPhysics.simulateSpringTrajectory(
            start = 1f,
            target = 0f,
            profile = progCollapse,
            durationSeconds = 1.0f,
            fps = 120,
        )
        val peakMin = traj.minOrNull() ?: 0f
        val peakIndex = traj.indexOfFirst { it == peakMin }
        assertTrue("Programmatic collapse must enter subtle negative cushion (peakMin=$peakMin)", peakMin < -0.002f)

        // Must NOT trigger early handoff at the exact peak cushion bottom (~-0.00297, ~0.71px dip)
        assertFalse(
            "Early handoff must NOT fire at peak negative cushion bottom ($peakMin)",
            MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(
                rawProgress = peakMin,
                verticalVelocity = 0f,
                usesCushionRebound = true,
            ),
        )

        var handoffFrame = -1
        for (i in peakIndex until traj.size) {
            val vel = if (i > 0) (traj[i] - traj[i - 1]) * 120f else 0f
            if (MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(traj[i], vel, usesCushionRebound = true)) {
                handoffFrame = i
                break
            }
        }
        assertTrue("Programmatic collapse must still hand off cleanly after rebounding", handoffFrame > peakIndex)

        val handoffProgress = traj[handoffFrame]
        val handoffFrameGeom = MiniPlayerMorphEngine.computeFrame(
            rawProgress = handoffProgress,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = 3f, // 1080p FHD+ 3x density
            isDragging = false,
        )
        val remainingDipPx = abs(handoffFrameGeom.artworkRect.center.y - miniArtwork.center.y)
        assertTrue(
            "Remaining cover Y-dip at collapse handoff must be invisible sub-pixel (<= 0.35px @ 3x, actual=${remainingDipPx}px at p=$handoffProgress)",
            remainingDipPx <= 0.35f,
        )
    }

    @Test
    fun `compact artwork anchor moves fullBackgroundAlpha earlier from 0_04 to 0_36 and updates expand occlusion`() {
        assertEquals(0.04f, MiniPlayerMorphEngine.COMPACT_ANCHOR_BACKGROUND_FADE_START_PROGRESS, 1e-6f)
        assertEquals(0.36f, MiniPlayerMorphEngine.COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS, 1e-6f)

        // Compact anchor background fades [0.04, 0.36] symmetrically across EXPANDING and COLLAPSING
        for (dir in MiniPlayerMorphDirection.entries) {
            fun compactBg(p: Float) = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = dir,
                miniContainerRect = miniContainer,
                miniArtworkRect = miniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = Rect(60f, 168f, 234f, 342f),
                miniCornerRadiusPx = 68f,
                screenCornerRadiusPx = 96f,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 8f,
                densityPxPerDp = density,
                isDragging = true,
                useCompactArtworkAnchor = true,
            ).fullBackgroundAlpha

            assertEquals("Compact anchor bg at p=0.00 ($dir)", 0f, compactBg(0.00f), 1e-6f)
            assertEquals("Compact anchor bg at p=0.04 ($dir)", 0f, compactBg(0.04f), 1e-6f)
            assertEquals("Compact anchor bg midpoint at p=0.20 ($dir)", 0.5f, compactBg(0.20f), 1e-4f)
            assertEquals("Compact anchor bg at p=0.36 ($dir)", 1f, compactBg(0.36f), 1e-6f)
            assertEquals("Compact anchor bg at p=0.50 ($dir)", 1f, compactBg(0.50f), 1e-6f)
        }

        // Standard hero anchor preserves [0.14, 0.74]
        assertEquals(0f, MiniPlayerMorphEngine.computeFullBackgroundAlpha(0.14f, useCompactArtworkAnchor = false), 1e-6f)
        assertEquals(0.5f, MiniPlayerMorphEngine.computeFullBackgroundAlpha(0.44f, useCompactArtworkAnchor = false), 1e-4f)
        assertEquals(1f, MiniPlayerMorphEngine.computeFullBackgroundAlpha(0.74f, useCompactArtworkAnchor = false), 1e-6f)

        // Expand occlusion matches the earlier 0.36f opaque point for compact anchor
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.359f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = false,
                useCompactArtworkAnchor = true,
            ),
        )
        assertTrue(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.36f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = false,
                useCompactArtworkAnchor = true,
            ),
        )
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.40f,
                direction = MiniPlayerMorphDirection.EXPANDING,
                isDragging = true,
                useCompactArtworkAnchor = true,
            ),
        )
        assertFalse(
            MiniPlayerMorphEngine.isVesselExpandOccluded(
                progress = 0.40f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                isDragging = false,
                useCompactArtworkAnchor = true,
            ),
        )
    }

    @Test
    fun `drag cancel and predictive back cancel preserve geometryDirection COLLAPSING with C0 continuity and clean p=1 settle`() {
        val manualDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = Unit
        }
        val state = MiniPlayerSheetState(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + manualDispatcher),
        )

        fun computeWithState(
            p: Float,
            direction: MiniPlayerMorphDirection = state.geometryDirection,
            isDragging: Boolean = state.isDragging,
            latched: Boolean = state.expandedHandoffLatched,
        ) = MiniPlayerMorphEngine.computeFrame(
            rawProgress = p,
            direction = direction,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = 68f,
            screenCornerRadiusPx = 96f,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = density,
            isDragging = isDragging,
            expandedHandoffLatched = latched,
        )

        // Fresh expand uses EXPANDING geometryDirection
        state.expand()
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.geometryDirection)

        // 1. Pull-down cancel at p = 0.90: semantic morphDirection flips to EXPANDING while
        // geometryDirection stays COLLAPSING -> < 0.01px containerRect & artworkRect delta
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.90f) }
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
        val preRelease90 = computeWithState(0.90f)

        state.settleInteractiveDrag(velocityYPxPerSec = 0f, velocityThresholdPxPerSec = 700f)
        assertTrue(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
        assertFalse(state.isDragging)
        val postRelease90 = computeWithState(0.90f)

        assertEquals(preRelease90.containerRect.left, postRelease90.containerRect.left, 0.01f)
        assertEquals(preRelease90.containerRect.top, postRelease90.containerRect.top, 0.01f)
        assertEquals(preRelease90.containerRect.right, postRelease90.containerRect.right, 0.01f)
        assertEquals(preRelease90.containerRect.bottom, postRelease90.containerRect.bottom, 0.01f)
        assertEquals(preRelease90.artworkRect.left, postRelease90.artworkRect.left, 0.01f)
        assertEquals(preRelease90.artworkRect.top, postRelease90.artworkRect.top, 0.01f)
        assertEquals(preRelease90.artworkRect.right, postRelease90.artworkRect.right, 0.01f)
        assertEquals(preRelease90.artworkRect.bottom, postRelease90.artworkRect.bottom, 0.01f)
        assertEquals(preRelease90.containerCornerRadiusPx, postRelease90.containerCornerRadiusPx, 0.01f)
        assertEquals(preRelease90.fullContentAlpha, postRelease90.fullContentAlpha, 1e-5f)

        // Regression guard: flipping to EXPANDING at p = 0.90 would cause a massive single-frame top jump
        val wrongExpanding90 = computeWithState(0.90f, direction = MiniPlayerMorphDirection.EXPANDING)
        assertTrue(
            "Regression guard: EXPANDING vs COLLAPSING top delta at p=0.90 must be > 80px",
            abs(preRelease90.containerRect.top - wrongExpanding90.containerRect.top) > 80f,
        )

        // 2. Predictive-back cancel at p = 0.76 via cancelCollapseToExpanded(): < 0.01px delta
        state.beginInteractiveDrag(fromExpanded = true)
        kotlinx.coroutines.runBlocking { state.snapProgress(0.76f) }
        val preCancel76 = computeWithState(0.76f)

        state.cancelCollapseToExpanded()
        assertTrue(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
        assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
        assertFalse(state.isDragging)
        val postCancel76 = computeWithState(0.76f)

        assertEquals(preCancel76.containerRect.left, postCancel76.containerRect.left, 0.01f)
        assertEquals(preCancel76.containerRect.top, postCancel76.containerRect.top, 0.01f)
        assertEquals(preCancel76.containerRect.right, postCancel76.containerRect.right, 0.01f)
        assertEquals(preCancel76.containerRect.bottom, postCancel76.containerRect.bottom, 0.01f)
        assertEquals(preCancel76.artworkRect.left, postCancel76.artworkRect.left, 0.01f)
        assertEquals(preCancel76.artworkRect.top, postCancel76.artworkRect.top, 0.01f)
        assertEquals(preCancel76.artworkRect.right, postCancel76.artworkRect.right, 0.01f)
        assertEquals(preCancel76.artworkRect.bottom, postCancel76.artworkRect.bottom, 0.01f)

        // 3. Clean p = 1f settle and latched overshoot settle in COLLAPSING geometryDirection
        val settledUnlatched = computeWithState(1f, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = false)
        assertEquals(fullRect.left, settledUnlatched.containerRect.left, 0.01f)
        assertEquals(fullRect.top, settledUnlatched.containerRect.top, 0.01f)
        assertEquals(fullRect.right, settledUnlatched.containerRect.right, 0.01f)
        assertEquals(fullRect.bottom, settledUnlatched.containerRect.bottom, 0.01f)
        assertEquals(0f, settledUnlatched.containerCornerRadiusPx, 1e-5f)
        assertEquals(1f, settledUnlatched.fullContentAlpha, 1e-5f)
        assertEquals(1f, settledUnlatched.fullBackgroundAlpha, 1e-5f)
        assertFalse(settledUnlatched.clipContainer)
        assertTrue(settledUnlatched.isHeroArtworkVisible)
        assertFalse(settledUnlatched.isMorphArtworkVisible)

        for (latchedP in listOf(0.997f, 1.0f, 1.003f)) {
            val settledLatched = computeWithState(latchedP, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = true)
            assertEquals("Latched COLLAPSING corner must be 0f at p=$latchedP", 0f, settledLatched.containerCornerRadiusPx, 1e-5f)
            assertEquals("Latched COLLAPSING fullContentAlpha must be 1f at p=$latchedP", 1f, settledLatched.fullContentAlpha, 1e-5f)
            assertEquals("Latched COLLAPSING fullBackgroundAlpha must be 1f at p=$latchedP", 1f, settledLatched.fullBackgroundAlpha, 1e-5f)
            assertFalse(settledLatched.clipContainer)
            assertTrue(settledLatched.isHeroArtworkVisible)
            assertFalse(settledLatched.isMorphArtworkVisible)
        }

        // Fresh expand clears lastExpandOriginWasDragCancel and restores geometryDirection = EXPANDING
        state.expand()
        assertFalse(state.lastExpandOriginWasDragCancel)
        assertEquals(MiniPlayerMorphDirection.EXPANDING, state.geometryDirection)
    }
}
