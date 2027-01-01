package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerDynamicVesselMathTest {

    private data class VesselFixture(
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

    private val fixtures = listOf(
        VesselFixture(
            label = "1080x2400-regular",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(42f, 2040f, 1038f, 2176f),
            miniArtwork = Rect(68f, 2060f, 162f, 2154f),
            compactMode = false,
        ),
        VesselFixture(
            label = "1080x2400-compact",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(248f, 2204f, 920f, 2320f),
            miniArtwork = Rect(280f, 2222f, 359f, 2301f),
            compactMode = true,
        ),
        VesselFixture(
            label = "s24plus-1080x2340-450dpi-regular",
            density = 2.8125f,
            fullRect = Rect(0f, 0f, 1080f, 2340f),
            miniContainer = Rect(45f, 1982f, 1035f, 2106f),
            miniArtwork = Rect(79f, 2002f, 163f, 2086f),
            compactMode = false,
        ),
        VesselFixture(
            label = "s24plus-1080x2340-450dpi-compact",
            density = 2.8125f,
            fullRect = Rect(0f, 0f, 1080f, 2340f),
            miniContainer = Rect(248f, 2140f, 920f, 2264f),
            miniArtwork = Rect(282f, 2160f, 366f, 2244f),
            compactMode = true,
        ),
        VesselFixture(
            label = "narrow-360dp-regular",
            density = 2.0f,
            fullRect = Rect(0f, 0f, 720f, 1560f),
            miniContainer = Rect(32f, 1320f, 688f, 1424f),
            miniArtwork = Rect(56f, 1340f, 120f, 1404f),
            compactMode = false,
        ),
        VesselFixture(
            label = "narrow-360dp-compact",
            density = 2.0f,
            fullRect = Rect(0f, 0f, 720f, 1560f),
            miniContainer = Rect(160f, 1420f, 600f, 1508f),
            miniArtwork = Rect(184f, 1434f, 244f, 1494f),
            compactMode = true,
        ),
        VesselFixture(
            label = "1080x2400-regular-rtl",
            density = 2.625f,
            fullRect = Rect(0f, 0f, 1080f, 2400f),
            miniContainer = Rect(42f, 2040f, 1038f, 2176f),
            miniArtwork = Rect(918f, 2060f, 1012f, 2154f),
            compactMode = false,
            isRtl = true,
        ),
    )

    @Test
    fun `visible outer vessel never inflates into giant frosted brick across all docks directions and drag`() {
        assertEquals(0.26f, MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_START_PROGRESS, 1e-6f)
        assertEquals(0.08f, MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_END_PROGRESS, 1e-6f)
        assertEquals(0.34f, MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_PREMOUNT_PROGRESS, 1e-6f)
        assertEquals(0.24f, MiniPlayerDynamicVesselMath.MAX_DYNAMIC_CARD_CORNER_RATIO, 1e-6f)
        assertEquals(1.18f, MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_MAX_HEIGHT_MULTIPLIER, 1e-6f)

        for (fixture in fixtures) {
            val miniCornerPx = fixture.miniContainer.height * 0.5f
            for (dir in MiniPlayerMorphDirection.entries) {
                for (isDragging in listOf(false, true)) {
                    val samples = buildList {
                        if (dir == MiniPlayerMorphDirection.COLLAPSING) {
                            addAll(listOf(-0.20f, -0.14f, -0.05f, -0.01f))
                        }
                        for (step in 0..200) add(step / 200f)
                        if (dir == MiniPlayerMorphDirection.EXPANDING) add(1.05f)
                    }
                    for (rawP in samples) {
                        val outer = MiniPlayerMorphEngine.computeFrame(
                            rawProgress = rawP,
                            direction = dir,
                            miniContainerRect = fixture.miniContainer,
                            miniArtworkRect = fixture.miniArtwork,
                            fullContainerRect = fixture.fullRect,
                            targetArtworkRect = heroArtwork,
                            miniCornerRadiusPx = miniCornerPx,
                            screenCornerRadiusPx = screenCornerPx,
                            targetArtworkScale = 1f,
                            targetArtworkCornerDp = 12f,
                            densityPxPerDp = fixture.density,
                            isDragging = isDragging,
                        )
                        val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                            rawProgress = rawP,
                            direction = dir,
                            miniArtworkRect = fixture.miniArtwork,
                            fullContainerRect = fixture.fullRect,
                            screenCornerRadiusPx = screenCornerPx,
                            densityPxPerDp = fixture.density,
                            isDragging = isDragging,
                            outerContainerRect = outer.containerRect,
                            miniContainerRect = fixture.miniContainer,
                            miniCornerRadiusPx = miniCornerPx,
                            isRtl = fixture.isRtl,
                        )

                        // 1. No visible frosted brick: whenever outerVesselAlpha > 0.01f, vessel height <= 1.22x resting pill
                        if (dyn.outerVesselAlpha > 0.01f) {
                            val maxAllowedH = fixture.miniContainer.height * 1.22f
                            assertTrue(
                                "${fixture.label} ($dir drag=$isDragging p=$rawP) giant vessel detected: " +
                                    "h=${dyn.outerVesselRect.height} > $maxAllowedH (alpha=${dyn.outerVesselAlpha})",
                                dyn.outerVesselRect.height <= maxAllowedH + 1e-3f,
                            )
                        }
                        if (dir == MiniPlayerMorphDirection.COLLAPSING) {
                            if (rawP > MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_START_PROGRESS + 1e-5f) {
                                assertEquals(
                                    "${fixture.label} collapse outerVesselAlpha must stay 0f above 0.26 (p=$rawP)",
                                    0f,
                                    dyn.outerVesselAlpha,
                                    1e-6f,
                                )
                            }
                            if (rawP in 0f..MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_START_PROGRESS) {
                                val hardCollapseCap = fixture.miniContainer.height *
                                    MiniPlayerDynamicVesselMath.DYNAMIC_COLLAPSE_VESSEL_MAX_HEIGHT_MULTIPLIER
                                assertTrue(
                                    "${fixture.label} collapse vessel height (${dyn.outerVesselRect.height}) > 1.18x cap ($hardCollapseCap) at p=$rawP",
                                    dyn.outerVesselRect.height <= hardCollapseCap + 1e-3f,
                                )
                            }
                        } else if (rawP in 0f..MiniPlayerDynamicMorphMath.OUTER_VESSEL_EXPAND_END) {
                            val expandCap = fixture.miniContainer.height * 1.25f
                            assertTrue(
                                "${fixture.label} expand vessel height (${dyn.outerVesselRect.height}) > 1.25x ($expandCap) at p=$rawP",
                                dyn.outerVesselRect.height <= expandCap + 1e-3f,
                            )
                        }

                        // 2. Vessel bottom never pierces fullContainerRect.bottom (even under peak landing cushion)
                        assertTrue(
                            "${fixture.label} ($dir p=$rawP) vessel bottom (${dyn.outerVesselRect.bottom}) > full bottom (${fixture.fullRect.bottom})",
                            dyn.outerVesselRect.bottom <= fixture.fullRect.bottom + 1e-3f,
                        )
                        // 3. Vessel pill corner always valid (<= half of min dimension)
                        val maxPillCorner = minOf(dyn.outerVesselRect.width, dyn.outerVesselRect.height) * 0.5f
                        assertTrue(
                            "${fixture.label} ($dir p=$rawP) vessel corner (${dyn.outerVesselCornerPx}) > $maxPillCorner",
                            dyn.outerVesselCornerPx in 0f..(maxPillCorner + 1e-3f),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `size-coupled cardCornerPx eliminates circular thumbnail distortion across entire progress sweep`() {
        for (fixture in fixtures) {
            val miniCornerPx = MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP * fixture.density
            val miniContainerCornerPx = fixture.miniContainer.height * 0.5f
            for (dir in MiniPlayerMorphDirection.entries) {
                for (isDragging in listOf(false, true)) {
                    for (screenCorner in listOf(40f, 96f, 150f)) {
                        for (step in 0..200) {
                            val p = step / 200f
                            val outer = MiniPlayerMorphEngine.computeFrame(
                                rawProgress = p,
                                direction = dir,
                                miniContainerRect = fixture.miniContainer,
                                miniArtworkRect = fixture.miniArtwork,
                                fullContainerRect = fixture.fullRect,
                                targetArtworkRect = heroArtwork,
                                miniCornerRadiusPx = miniContainerCornerPx,
                                screenCornerRadiusPx = screenCorner,
                                targetArtworkScale = 1f,
                                targetArtworkCornerDp = 12f,
                                densityPxPerDp = fixture.density,
                                isDragging = isDragging,
                            )
                            val dyn = MiniPlayerDynamicMorphMath.computeFrame(
                                rawProgress = p,
                                direction = dir,
                                miniArtworkRect = fixture.miniArtwork,
                                fullContainerRect = fixture.fullRect,
                                screenCornerRadiusPx = screenCorner,
                                densityPxPerDp = fixture.density,
                                isDragging = isDragging,
                                outerContainerRect = outer.containerRect,
                                miniContainerRect = fixture.miniContainer,
                                miniCornerRadiusPx = miniContainerCornerPx,
                                isRtl = fixture.isRtl,
                            )
                            val minDim = minOf(dyn.innerCardRect.width, dyn.innerCardRect.height)
                            val maxAllowedCorner = maxOf(miniCornerPx, minDim * 0.25f)
                            assertTrue(
                                "${fixture.label} ($dir drag=$isDragging sc=$screenCorner p=$p) circular distortion: " +
                                    "corner=${dyn.cardCornerPx} > $maxAllowedCorner (minDim=$minDim)",
                                dyn.cardCornerPx <= maxAllowedCorner + 1e-3f,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `collapse outer vessel unfurls symmetrically for LTR and RTL and lands at exact 0px rest parity`() {
        val ltr = fixtures.first { it.label == "1080x2400-regular" }
        val rtl = fixtures.first { it.label == "1080x2400-regular-rtl" }
        val miniCornerPx = ltr.miniContainer.height * 0.5f

        var prevLtrRight = -1f
        var prevRtlLeft = Float.MAX_VALUE
        for (step in 28 downTo 0) {
            val p = step / 100f
            val ltrOuter = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p, direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = ltr.miniContainer, miniArtworkRect = ltr.miniArtwork,
                fullContainerRect = ltr.fullRect, targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = miniCornerPx, screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f, targetArtworkCornerDp = 12f, densityPxPerDp = ltr.density, isDragging = false,
            )
            val rtlOuter = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p, direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = rtl.miniContainer, miniArtworkRect = rtl.miniArtwork,
                fullContainerRect = rtl.fullRect, targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = miniCornerPx, screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f, targetArtworkCornerDp = 12f, densityPxPerDp = rtl.density, isDragging = false,
            )
            val ltrDyn = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = p, direction = MiniPlayerMorphDirection.COLLAPSING,
                miniArtworkRect = ltr.miniArtwork, fullContainerRect = ltr.fullRect,
                screenCornerRadiusPx = screenCornerPx, densityPxPerDp = ltr.density,
                outerContainerRect = ltrOuter.containerRect, miniContainerRect = ltr.miniContainer,
                miniCornerRadiusPx = miniCornerPx, isRtl = false,
            )
            val rtlDyn = MiniPlayerDynamicMorphMath.computeFrame(
                rawProgress = p, direction = MiniPlayerMorphDirection.COLLAPSING,
                miniArtworkRect = rtl.miniArtwork, fullContainerRect = rtl.fullRect,
                screenCornerRadiusPx = screenCornerPx, densityPxPerDp = rtl.density,
                outerContainerRect = rtlOuter.containerRect, miniContainerRect = rtl.miniContainer,
                miniCornerRadiusPx = miniCornerPx, isRtl = true,
            )

            // LTR anchored left, RTL anchored right
            assertEquals("LTR vessel left anchored at p=$p", ltr.miniContainer.left, ltrDyn.outerVesselRect.left, 1e-3f)
            assertEquals("RTL vessel right anchored at p=$p", rtl.miniContainer.right, rtlDyn.outerVesselRect.right, 1e-3f)
            // Exact mirror widths & heights
            assertEquals("Mirror width parity at p=$p", ltrDyn.outerVesselRect.width, rtlDyn.outerVesselRect.width, 0.5f)
            assertEquals("Mirror height parity at p=$p", ltrDyn.outerVesselRect.height, rtlDyn.outerVesselRect.height, 1e-3f)
            // Monotonic outward unfurl as p -> 0
            assertTrue("LTR right must unfurl rightward at p=$p", ltrDyn.outerVesselRect.right >= prevLtrRight - 1e-3f)
            assertTrue("RTL left must unfurl leftward at p=$p", rtlDyn.outerVesselRect.left <= prevRtlLeft + 1e-3f)
            prevLtrRight = ltrDyn.outerVesselRect.right
            prevRtlLeft = rtlDyn.outerVesselRect.left

            // At p <= 0.18 when thumbnail arrives, vessel frames the arriving thumbnail horizontally
            if (p <= 0.18f) {
                assertTrue("LTR vessel frames innerCard at p=$p", ltrDyn.outerVesselRect.right >= ltrDyn.innerCardRect.right)
                assertTrue("RTL vessel frames innerCard at p=$p", rtlDyn.outerVesselRect.left <= rtlDyn.innerCardRect.left)
            }
        }

        // Exact 0px parity at rest (p = 0f) for both COLLAPSING and EXPANDING
        for (fixture in fixtures) {
            val cPx = fixture.miniContainer.height * 0.5f
            for (dir in MiniPlayerMorphDirection.entries) {
                val rest = MiniPlayerDynamicMorphMath.computeFrame(
                    rawProgress = 0f,
                    direction = dir,
                    miniArtworkRect = fixture.miniArtwork,
                    fullContainerRect = fixture.fullRect,
                    screenCornerRadiusPx = screenCornerPx,
                    densityPxPerDp = fixture.density,
                    miniContainerRect = fixture.miniContainer,
                    miniCornerRadiusPx = cPx,
                    isRtl = fixture.isRtl,
                )
                assertEquals("${fixture.label} ($dir) rest vessel left", fixture.miniContainer.left, rest.outerVesselRect.left, 1e-3f)
                assertEquals("${fixture.label} ($dir) rest vessel top", fixture.miniContainer.top, rest.outerVesselRect.top, 1e-3f)
                assertEquals("${fixture.label} ($dir) rest vessel right", fixture.miniContainer.right, rest.outerVesselRect.right, 1e-3f)
                assertEquals("${fixture.label} ($dir) rest vessel bottom", fixture.miniContainer.bottom, rest.outerVesselRect.bottom, 1e-3f)
                assertEquals("${fixture.label} ($dir) rest vessel corner", cPx, rest.outerVesselCornerPx, 1e-3f)
            }
        }
    }

    @Test
    fun `DynamicMorphFrameMemo caches identical inputs and invalidates on miniContainerRect corner or isRtl change`() {
        val memo = DynamicMorphFrameMemo()
        val f = fixtures.first()
        val miniCorner = f.miniContainer.height * 0.5f

        val a = memo.getOrCompute(
            rawProgress = 0.16f, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = false,
            miniArtRect = f.miniArtwork, fullRect = f.fullRect, screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = f.density, outerContainerRect = null, miniContainerRect = f.miniContainer,
            miniCornerRadiusPx = miniCorner, isRtl = false,
        )
        val aRepeat = memo.getOrCompute(
            rawProgress = 0.16f, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = false,
            miniArtRect = f.miniArtwork, fullRect = f.fullRect, screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = f.density, outerContainerRect = null, miniContainerRect = f.miniContainer,
            miniCornerRadiusPx = miniCorner, isRtl = false,
        )
        assertSame("Identical inputs must hit zero-allocation memo cache", a, aRepeat)

        val diffRtl = memo.getOrCompute(
            rawProgress = 0.16f, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = false,
            miniArtRect = f.miniArtwork, fullRect = f.fullRect, screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = f.density, outerContainerRect = null, miniContainerRect = f.miniContainer,
            miniCornerRadiusPx = miniCorner, isRtl = true,
        )
        assertNotSame("Changing isRtl must invalidate memo cache", a, diffRtl)

        val diffCorner = memo.getOrCompute(
            rawProgress = 0.16f, direction = MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = false,
            miniArtRect = f.miniArtwork, fullRect = f.fullRect, screenCornerRadiusPx = screenCornerPx,
            densityPxPerDp = f.density, outerContainerRect = null, miniContainerRect = f.miniContainer,
            miniCornerRadiusPx = miniCorner * 0.5f, isRtl = true,
        )
        assertNotSame("Changing miniCornerRadiusPx must invalidate memo cache", diffRtl, diffCorner)
        assertTrue(abs(diffCorner.outerVesselCornerPx - miniCorner * 0.5f) < 1e-3f)
    }

    @Test
    fun `non-finite inputs stay finite and safe in outer vessel and size-coupled corner math`() {
        val f = fixtures.first()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val vessel = MiniPlayerDynamicVesselMath.computeDynamicOuterVesselGeometry(
                rawProgress = bad,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = f.miniContainer,
                miniArtworkRect = f.miniArtwork,
                innerCardRect = f.miniArtwork,
                miniCornerRadiusPx = bad,
                coverDipYPx = bad,
                isRtl = false,
                fullContainerRect = f.fullRect,
            )
            assertTrue(vessel.rect.left.isFinite() && vessel.rect.width >= 1f && vessel.rect.height >= 1f)
            assertTrue(vessel.cornerPx.isFinite() && vessel.cornerPx >= 0f)

            val corner = MiniPlayerDynamicVesselMath.computeSizeCoupledDynamicCardCornerPx(
                progress = bad,
                innerCardRect = f.miniArtwork,
                miniArtworkRect = f.miniArtwork,
                fullContainerRect = f.fullRect,
                screenCornerRadiusPx = bad,
                densityPxPerDp = bad,
                upperBreach = bad,
            )
            assertTrue(corner.isFinite() && corner >= 0f)
        }
    }
}
