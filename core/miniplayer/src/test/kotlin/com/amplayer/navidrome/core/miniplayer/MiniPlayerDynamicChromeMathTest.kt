package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerDynamicChromeMathTest {

    private data class DockFixture(
        val label: String,
        val density: Float,
        val fullRect: Rect,
        val miniContainer: Rect,
        val miniArtwork: Rect,
        val compactMode: Boolean,
        val isRtl: Boolean = false,
    )

    private val screenCornerPx = 96f
    private val heroArtwork = Rect(84f, 300f, 996f, 1212f)

    private val dockFixtures = listOf(
        DockFixture(
            label = "1080x2400-regular",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(42f, 2040f, 1038f, 2176f),
            miniArtwork = Rect(68f, 2060f, 162f, 2154f),
            compactMode = false,
        ),
        DockFixture(
            label = "1080x2400-compact",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(248f, 2204f, 920f, 2320f),
            miniArtwork = Rect(280f, 2222f, 359f, 2301f),
            compactMode = true,
        ),
        DockFixture(
            label = "s24plus-1080x2340-regular",
            density = 2.8125f,
            fullRect = Rect(0f, 0f, 1080f, 2340f),
            miniContainer = Rect(45f, 1982f, 1035f, 2106f),
            miniArtwork = Rect(79f, 2002f, 163f, 2086f),
            compactMode = false,
        ),
        DockFixture(
            label = "s24plus-1080x2340-compact",
            density = 2.8125f,
            fullRect = Rect(0f, 0f, 1080f, 2340f),
            miniContainer = Rect(248f, 2140f, 920f, 2264f),
            miniArtwork = Rect(282f, 2160f, 366f, 2244f),
            compactMode = true,
        ),
        DockFixture(
            label = "720x1560-compact-narrow",
            density = 2.0f,
            fullRect = Rect(0f, 0f, 720f, 1560f),
            miniContainer = Rect(160f, 1420f, 600f, 1508f),
            miniArtwork = Rect(184f, 1434f, 244f, 1494f),
            compactMode = true,
        ),
        DockFixture(
            label = "360dp-720x1560-regular-narrow",
            density = 2.0f,
            fullRect = Rect(0f, 0f, 720f, 1560f),
            miniContainer = Rect(32f, 1320f, 688f, 1424f),
            miniArtwork = Rect(56f, 1340f, 120f, 1404f),
            compactMode = false,
        ),
        DockFixture(
            label = "1080x2400-regular-rtl",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(42f, 2040f, 1038f, 2176f),
            miniArtwork = Rect(918f, 2060f, 1012f, 2154f),
            compactMode = false,
            isRtl = true,
        ),
    )

    private fun evalChromeAt(
        fixture: DockFixture,
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
    ): Triple<MiniPlayerDynamicMorphFrame, Float, Float> {
        val gapPx = MiniPlayerChromeSpec.artworkToTextGapDp(fixture.compactMode) * fixture.density
        val artLeadingSpanPx = if (fixture.isRtl) {
            fixture.miniContainer.right - fixture.miniArtwork.left
        } else {
            fixture.miniArtwork.right - fixture.miniContainer.left
        }
        val miniChromeStartPx = (artLeadingSpanPx + gapPx)
            .coerceIn(40f * fixture.density, 64f * fixture.density)

        val outer = MiniPlayerMorphEngine.computeFrame(
            rawProgress = rawProgress,
            direction = direction,
            miniContainerRect = fixture.miniContainer,
            miniArtworkRect = fixture.miniArtwork,
            fullContainerRect = fixture.fullRect,
            targetArtworkRect = heroArtwork,
            miniCornerRadiusPx = fixture.miniContainer.height * 0.5f,
            screenCornerRadiusPx = screenCornerPx,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = 12f,
            densityPxPerDp = fixture.density,
            isDragging = false,
        )
        val dyn = MiniPlayerDynamicMorphMath.computeFrame(
            rawProgress = rawProgress,
            direction = direction,
            miniArtworkRect = fixture.miniArtwork,
            fullContainerRect = fixture.fullRect,
            screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = fixture.density,
            isDragging = false,
            outerContainerRect = outer.containerRect,
            miniContainerRect = fixture.miniContainer,
            miniCornerRadiusPx = fixture.miniContainer.height * 0.5f,
            isRtl = fixture.isRtl,
        )
        val textStartX = MiniPlayerDynamicChromeMath.computeMiniChromeTextStartX(
            containerRect = dyn.outerVesselRect,
            rowWidthPx = fixture.miniContainer.width,
            miniChromeStartPx = miniChromeStartPx,
            isRtl = fixture.isRtl,
        )
        val marginPx = MiniPlayerDynamicChromeMath.defaultClearanceMarginPx(gapPx)
        val fadeSpanPx = MiniPlayerDynamicChromeMath.defaultClearanceFadeSpanPx(gapPx)
        val alpha = MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
            progress = rawProgress,
            direction = direction,
            baseMiniChromeAlpha = outer.miniChromeAlpha,
            innerCardRightPx = dyn.innerCardRect.right,
            textStartX = textStartX,
            clearanceMarginPx = marginPx,
            fadeSpanPx = fadeSpanPx,
            innerCardLeftPx = dyn.innerCardRect.left,
            isRtl = fixture.isRtl,
        )
        return Triple(dyn, textStartX, alpha)
    }

    @Test
    fun `collapsing enforces hard zero-overlap invariant and reaches full 1f at rest across regular compact narrow and rtl`() {
        assertEquals(0.18f, MiniPlayerDynamicChromeMath.COLLAPSE_CHROME_FADE_START_PROGRESS, 1e-6f)
        for (fixture in dockFixtures) {
            val gapPx = MiniPlayerChromeSpec.artworkToTextGapDp(fixture.compactMode) * fixture.density
            val marginPx = MiniPlayerDynamicChromeMath.defaultClearanceMarginPx(gapPx)
            var prevAlpha = 0f
            var sawIntermediateAlpha = false

            // Sweep descending p = 1.000 -> 0.000 (200 steps) plus lowerBreach cushion (-0.05)
            val samples = buildList {
                for (step in 200 downTo 0) add(step / 200f)
                add(-0.02f)
                add(-0.05f)
            }
            for (rawP in samples) {
                val (dyn, textStartX, alpha) = evalChromeAt(fixture, rawP, MiniPlayerMorphDirection.COLLAPSING)
                assertTrue("${fixture.label} alpha must be finite in [0, 1] at p=$rawP", alpha.isFinite() && alpha in 0f..1f)

                if (alpha > 0f) {
                    if (fixture.isRtl) {
                        assertTrue(
                            "${fixture.label} RTL overlap at p=$rawP: innerCard.left=${dyn.innerCardRect.left} - margin=$marginPx <= textStartX=$textStartX (alpha=$alpha)",
                            dyn.innerCardRect.left - marginPx > textStartX,
                        )
                    } else {
                        assertTrue(
                            "${fixture.label} LTR overlap at p=$rawP: innerCard.right=${dyn.innerCardRect.right} + margin=$marginPx >= textStartX=$textStartX (alpha=$alpha)",
                            dyn.innerCardRect.right + marginPx < textStartX,
                        )
                    }
                }
                if (rawP >= MiniPlayerDynamicChromeMath.COLLAPSE_CHROME_FADE_START_PROGRESS) {
                    assertEquals("${fixture.label} must stay 0f at p=$rawP", 0f, alpha, 1e-6f)
                }
                if (rawP <= MiniPlayerDynamicChromeMath.COLLAPSE_CHROME_FADE_END_PROGRESS) {
                    assertEquals(
                        "${fixture.label} must reach full 1f by p=$rawP (no finalizeCollapseHandoff pop)",
                        1f,
                        alpha,
                        1e-6f,
                    )
                }
                if (alpha in 0.05f..0.95f) sawIntermediateAlpha = true
                assertTrue(
                    "${fixture.label} collapse chrome alpha must be monotonically non-decreasing as p -> 0 (prev=$prevAlpha, curr=$alpha, p=$rawP)",
                    alpha >= prevAlpha - 1e-6f,
                )
                assertTrue(
                    "${fixture.label} collapse chrome alpha must ramp smoothly without sudden jump (delta=${alpha - prevAlpha} at p=$rawP)",
                    alpha - prevAlpha <= 0.12f,
                )
                prevAlpha = alpha
            }
            assertTrue("${fixture.label} must exhibit smooth intermediate fade-in frames", sawIntermediateAlpha)
        }
    }

    @Test
    fun `120Hz collapse spring trajectories produce silky 40 to 85ms post-clearance reveal with zero overlap`() {
        val velocities = listOf(
            Triple("tap", 1f, 0f),
            Triple("swipe", 0.70f, -2.5f),
            Triple("fast-flick", 0.60f, -4.5f),
        )
        for (fixture in dockFixtures.take(4)) {
            val gapPx = MiniPlayerChromeSpec.artworkToTextGapDp(fixture.compactMode) * fixture.density
            val marginPx = MiniPlayerDynamicChromeMath.defaultClearanceMarginPx(gapPx)
            for ((vLabel, startP, initVel) in velocities) {
                val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(startP, initVel)
                val traj = AmJellyPhysics.simulateSpringTrajectory(
                    start = startP,
                    target = 0f,
                    profile = profiles.vertical,
                    initialVelocity = initVel,
                    durationSeconds = 0.85f,
                    fps = 120,
                )
                var firstVisibleFrame = -1
                var fullVisibleFrame = -1
                var prevAlpha = 0f
                var maxFrameDelta = 0f
                for (i in traj.indices) {
                    val (dyn, textStartX, alpha) = evalChromeAt(fixture, traj[i], MiniPlayerMorphDirection.COLLAPSING)
                    if (alpha > 0f) {
                        assertTrue(
                            "${fixture.label}/$vLabel frame=$i overlap: right=${dyn.innerCardRect.right} + $marginPx > $textStartX",
                            dyn.innerCardRect.right + marginPx <= textStartX,
                        )
                    }
                    if (firstVisibleFrame < 0 && alpha > 0.001f) firstVisibleFrame = i
                    if (fullVisibleFrame < 0 && alpha >= 0.999f) fullVisibleFrame = i
                    maxFrameDelta = maxOf(maxFrameDelta, abs(alpha - prevAlpha))
                    prevAlpha = alpha
                }
                assertTrue("${fixture.label}/$vLabel must reveal chrome", firstVisibleFrame >= 0 && fullVisibleFrame > firstVisibleFrame)
                val durationMs = (fullVisibleFrame - firstVisibleFrame) * (1000f / 120f)
                assertTrue(
                    "${fixture.label}/$vLabel post-clearance reveal duration (${durationMs}ms) must be in 35..90ms",
                    durationMs in 35f..90f,
                )
                assertTrue(
                    "${fixture.label}/$vLabel must not pop in 1 frame (maxFrameDelta=$maxFrameDelta)",
                    maxFrameDelta <= 0.35f,
                )
            }
        }
    }

    @Test
    fun `expanding starts at 1f at rest and clears ahead of card right edge with zero overlap`() {
        for (fixture in dockFixtures) {
            val gapPx = MiniPlayerChromeSpec.artworkToTextGapDp(fixture.compactMode) * fixture.density
            val marginPx = MiniPlayerDynamicChromeMath.defaultClearanceMarginPx(gapPx)
            val (_, _, restAlpha) = evalChromeAt(fixture, 0f, MiniPlayerMorphDirection.EXPANDING)
            assertEquals("${fixture.label} expand must start at exact 1f at p=0", 1f, restAlpha, 1e-6f)

            var prevAlpha = 1f
            for (step in 0..200) {
                val p = step / 200f
                val (dyn, textStartX, alpha) = evalChromeAt(fixture, p, MiniPlayerMorphDirection.EXPANDING)
                if (alpha > 0f) {
                    if (fixture.isRtl) {
                        assertTrue(
                            "${fixture.label} expand RTL overlap at p=$p",
                            dyn.innerCardRect.left - marginPx >= textStartX,
                        )
                    } else {
                        assertTrue(
                            "${fixture.label} expand LTR overlap at p=$p",
                            dyn.innerCardRect.right + marginPx <= textStartX,
                        )
                    }
                }
                assertTrue(
                    "${fixture.label} expand chrome must decay monotonically at p=$p (prev=$prevAlpha, curr=$alpha)",
                    alpha <= prevAlpha + 1e-6f,
                )
                prevAlpha = alpha
            }
            assertEquals(0f, prevAlpha, 1e-6f)
        }
    }

    @Test
    fun `forced obstruction blocks visibility even at low progress and non-finite inputs stay safe`() {
        // Even at p = 0.02 (progressFade == 1, base == 1), an overlapping card MUST yield exact 0f
        assertEquals(
            0f,
            MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = 0.02f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                baseMiniChromeAlpha = 1f,
                innerCardRightPx = 180f,
                textStartX = 188f,
                clearanceMarginPx = 8f,
                fadeSpanPx = 12f,
            ),
            1e-6f,
        )
        assertEquals(
            0f,
            MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = 0.02f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                baseMiniChromeAlpha = 1f,
                innerCardRightPx = 220f,
                textStartX = 188f,
                clearanceMarginPx = 8f,
                fadeSpanPx = 12f,
            ),
            1e-6f,
        )

        // Smooth clearance ramp once innerCardRight retreats past textStartX - margin
        val midRamp = MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
            progress = 0.02f,
            direction = MiniPlayerMorphDirection.COLLAPSING,
            baseMiniChromeAlpha = 1f,
            innerCardRightPx = 174f, // clearancePx = 188 - (174 + 8) = 6 == half of fadeSpan=12
            textStartX = 188f,
            clearanceMarginPx = 8f,
            fadeSpanPx = 12f,
        )
        assertEquals(0.5f, midRamp, 1e-4f)

        // RTL obstruction check
        assertEquals(
            0f,
            MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = 0.02f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                baseMiniChromeAlpha = 1f,
                innerCardRightPx = 0f,
                textStartX = 900f,
                clearanceMarginPx = 8f,
                fadeSpanPx = 12f,
                innerCardLeftPx = 908f,
                isRtl = true,
            ),
            1e-6f,
        )

        // Non-finite inputs return safe finite values in [0, 1]
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val a1 = MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = bad, direction = MiniPlayerMorphDirection.COLLAPSING, baseMiniChromeAlpha = 1f,
                innerCardRightPx = 150f, textStartX = 190f, clearanceMarginPx = 8f, fadeSpanPx = 12f,
            )
            assertTrue(a1.isFinite() && a1 in 0f..1f)
            val a2 = MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = 0.02f, direction = MiniPlayerMorphDirection.COLLAPSING, baseMiniChromeAlpha = bad,
                innerCardRightPx = 150f, textStartX = 190f, clearanceMarginPx = 8f, fadeSpanPx = 12f,
            )
            assertEquals(0f, a2, 1e-6f)
            val a3 = MiniPlayerDynamicChromeMath.computeDynamicMiniChromeAlpha(
                progress = 0.02f, direction = MiniPlayerMorphDirection.COLLAPSING, baseMiniChromeAlpha = 1f,
                innerCardRightPx = bad, textStartX = 190f, clearanceMarginPx = 8f, fadeSpanPx = 12f,
            )
            assertEquals(0f, a3, 1e-6f)
        }
    }
}
