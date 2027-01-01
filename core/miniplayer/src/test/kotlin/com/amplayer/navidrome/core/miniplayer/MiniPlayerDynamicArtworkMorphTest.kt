package com.amplayer.navidrome.core.miniplayer

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTallCardMorphMath
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerDynamicArtworkMorphTest {

    private val density = 2.625f
    private val fullRect = Rect(0f, 0f, 1080f, 2400f)
    private val regularMiniContainer = Rect(42f, 2040f, 1038f, 2176f)
    private val regularMiniArtwork = Rect(68f, 2060f, 162f, 2154f)
    private val compactMiniContainer = Rect(248f, 2204f, 920f, 2320f)
    private val compactMiniArtwork = Rect(280f, 2222f, 359f, 2301f)
    private val screenCornerPx = 96f
    private val defaultStageFraction = 0.64f

    private fun mirrorRtl(rect: Rect, bounds: Rect = fullRect): Rect = Rect(
        left = bounds.right - (rect.right - bounds.left),
        top = rect.top,
        right = bounds.right - (rect.left - bounds.left),
        bottom = rect.bottom,
    )

    private fun computeDynamicEngineFrame(
        rawProgress: Float,
        direction: MiniPlayerMorphDirection,
        miniContainer: Rect = regularMiniContainer,
        miniArtwork: Rect = regularMiniArtwork,
        fullContainer: Rect = fullRect,
        stageFraction: Float = defaultStageFraction,
        d: Float = density,
        isDragging: Boolean = false,
        latched: Boolean = false,
        useFullBleedStageCurve: Boolean = true,
    ): MiniPlayerMorphFrame {
        val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullContainer, stageFraction)
        return MiniPlayerMorphEngine.computeFrame(
            rawProgress = rawProgress,
            direction = direction,
            miniContainerRect = miniContainer,
            miniArtworkRect = miniArtwork,
            fullContainerRect = fullContainer,
            targetArtworkRect = stageRect,
            miniCornerRadiusPx = miniContainer.height * 0.5f,
            screenCornerRadiusPx = screenCornerPx,
            targetArtworkScale = 1f,
            targetArtworkCornerDp = MiniPlayerDynamicMorphMath.DYNAMIC_ARTWORK_TARGET_CORNER_DP,
            densityPxPerDp = d,
            isDragging = isDragging,
            useCompactArtworkAnchor = false,
            expandedHandoffLatched = latched,
            maxArtworkCornerRatio = MiniPlayerDynamicMorphMath.MAX_DYNAMIC_ARTWORK_CORNER_RATIO,
            useFullBleedStageCurve = useFullBleedStageCurve,
        )
    }

    @Test
    fun `static-only songs and compact lyrics or queue anchors keep 100 percent static square flight untouched`() {
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = false))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = false, useCompactArtworkAnchor = true))
        assertFalse(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = true))
        assertTrue(shouldSuppressMiniPlayerHeroShadow(dynamicArtworkActive = true, useCompactArtworkAnchor = false))

        for (dir in MiniPlayerMorphDirection.entries) {
            for (step in 0..20) {
                val p = step / 20f
                assertEquals(
                    "Static track must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = false, useCompactArtworkAnchor = false),
                    1e-6f,
                )
                assertEquals(
                    "Compact anchor must stay 1f at p=$p dir=$dir",
                    1f,
                    computeMiniPlayerDynamicArtworkAlpha(p, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = true),
                    1e-6f,
                )
            }
        }

        // Static Hero artwork retains default corner interpolation & containment behavior
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)
        for (dir in MiniPlayerMorphDirection.entries) {
            val rest = MiniPlayerMorphEngine.computeFrame(
                rawProgress = 0f,
                direction = dir,
                miniContainerRect = regularMiniContainer,
                miniArtworkRect = regularMiniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = regularMiniContainer.height * 0.5f,
                screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )
            assertEquals(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, rest.artworkCornerDp, 1e-4f)
            assertEquals(regularMiniArtwork.left, rest.artworkRect.left, 1e-4f)
            assertEquals(regularMiniArtwork.top, rest.artworkRect.top, 1e-4f)
        }
    }

    @Test
    fun `dynamic expanding and collapsing contract helpers match AnimatedArtworkTallCardMorphMath`() {
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.20f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.58f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.EXPANDING, true, false), 1e-6f)

        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(1.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(0f, computeMiniPlayerDynamicArtworkAlpha(0.30f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.04f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)
        assertEquals(1f, computeMiniPlayerDynamicArtworkAlpha(0.00f, MiniPlayerMorphDirection.COLLAPSING, true, false), 1e-6f)

        for (step in 0..100) {
            val p = step / 100f
            assertEquals(
                AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(p, 1f, true, false, false),
                computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.EXPANDING, true, false),
                1e-6f,
            )
            assertEquals(
                AnimatedArtworkTallCardMorphMath.computeDynamicSharedCoverAlpha(p, 1f, false, false, true),
                computeMiniPlayerDynamicArtworkAlpha(p, MiniPlayerMorphDirection.COLLAPSING, true, false),
                1e-6f,
            )
        }
    }

    @Test
    fun `non-finite and out-of-range inputs clamp safely across unified dynamic morph math`() {
        for (dir in MiniPlayerMorphDirection.entries) {
            for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.5f, 1.5f)) {
                val alpha = computeMiniPlayerDynamicArtworkAlpha(bad, dir, dynamicArtworkActive = true, useCompactArtworkAnchor = false)
                assertTrue("Contract alpha for $bad must be finite in [0, 1]", alpha.isFinite() && alpha in 0f..1f)

                val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, bad)
                assertTrue("stageRect must be finite with positive area for $bad", stageRect.left.isFinite() && stageRect.width >= 1f && stageRect.height >= 1f)

                val stageTransform = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                    artworkRect = regularMiniArtwork,
                    stageWidthPx = if (bad.isFinite() && bad > 0f) fullRect.width else bad,
                    stageHeightPx = fullRect.height * defaultStageFraction,
                    progress = bad,
                )
                assertTrue("stageTransform must be finite for $bad",
                    stageTransform.translationX.isFinite() &&
                        stageTransform.translationY.isFinite() &&
                        stageTransform.scale.isFinite() && stageTransform.scale > 0f &&
                        stageTransform.pivotY.isFinite() && stageTransform.pivotY in 0f..1f,
                )

                val dyn = MiniPlayerDynamicMorphMath.computeFrame(rawProgress = bad, direction = dir)
                assertTrue("Dynamic frame alphas must be finite in [0, 1] for $bad ($dir)",
                    dyn.meltBackdropAlpha in 0f..1f &&
                        dyn.solidCoverAlpha in 0f..1f &&
                        dyn.launchThumbCrossfadeAlpha in 0f..1f &&
                        dyn.settledBackdropAlpha in 0f..1f &&
                        dyn.dynamicLayerHandoffAlpha in 0f..1f,
                )

                val collapseGeom = MiniPlayerDynamicMorphMath.computeDynamicCollapseGeometry(
                    u = bad,
                    targetRect = stageRect,
                    miniArtworkRect = regularMiniArtwork,
                    coverDipYPx = bad,
                )
                assertTrue(
                    "Dynamic collapse geometry must stay finite for $bad",
                    collapseGeom.containerTopT in 0f..1f &&
                        collapseGeom.containerSideT in 0f..1f &&
                        collapseGeom.sizeT in 0f..1f &&
                        collapseGeom.artworkRect.left.isFinite() &&
                        collapseGeom.artworkRect.top.isFinite() &&
                        collapseGeom.artworkRect.width >= 1f &&
                        collapseGeom.artworkRect.height >= 1f,
                )

                val engineFrame = MiniPlayerMorphEngine.computeFrame(
                    rawProgress = bad,
                    direction = dir,
                    miniContainerRect = regularMiniContainer,
                    miniArtworkRect = regularMiniArtwork,
                    fullContainerRect = fullRect,
                    targetArtworkRect = stageRect,
                    miniCornerRadiusPx = regularMiniContainer.height * 0.5f,
                    screenCornerRadiusPx = screenCornerPx,
                    targetArtworkScale = 1f,
                    targetArtworkCornerDp = MiniPlayerDynamicMorphMath.DYNAMIC_ARTWORK_TARGET_CORNER_DP,
                    densityPxPerDp = density,
                    isDragging = false,
                    maxArtworkCornerRatio = bad,
                    useFullBleedStageCurve = true,
                )
                assertTrue("Engine artworkCornerDp must be finite >= 0 for $bad", engineFrame.artworkCornerDp.isFinite() && engineFrame.artworkCornerDp >= 0f)
            }
        }
    }

    @Test
    fun `unified dynamic morph hits 0px stage alignment at p=1 and 0px miniArtwork alignment at p=0 across regular compact and RTL`() {
        val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, defaultStageFraction)
        assertEquals(fullRect.left, stageRect.left, 1e-4f)
        assertEquals(fullRect.top, stageRect.top, 1e-4f)
        assertEquals(fullRect.right, stageRect.right, 1e-4f)
        assertEquals(fullRect.height * defaultStageFraction, stageRect.bottom, 1e-4f)

        val layouts = listOf(
            Triple("regular-ltr", regularMiniContainer, regularMiniArtwork),
            Triple("compact-ltr", compactMiniContainer, compactMiniArtwork),
            Triple("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork)),
            Triple("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork)),
        )

        for ((label, miniContainer, miniArt) in layouts) {
            for (dir in MiniPlayerMorphDirection.entries) {
                // p = 1.0: 0px alignment with full-width top dynamic stage + 0px transform drift
                val expanded = computeDynamicEngineFrame(1f, dir, miniContainer, miniArt)
                assertEquals("$label p=1 containerRect ($dir)", fullRect, expanded.containerRect)
                assertEquals("$label p=1 stage left ($dir)", stageRect.left, expanded.artworkRect.left, 1e-3f)
                assertEquals("$label p=1 stage top ($dir)", stageRect.top, expanded.artworkRect.top, 1e-3f)
                assertEquals("$label p=1 stage right ($dir)", stageRect.right, expanded.artworkRect.right, 1e-3f)
                assertEquals("$label p=1 stage bottom ($dir)", stageRect.bottom, expanded.artworkRect.bottom, 1e-3f)

                val stageTransformAt1 = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                    artworkRect = expanded.artworkRect,
                    stageWidthPx = stageRect.width,
                    stageHeightPx = stageRect.height,
                    progress = 1f,
                )
                assertEquals("$label p=1 scale ($dir)", 1f, stageTransformAt1.scale, 1e-5f)
                assertEquals("$label p=1 pivotY ($dir)", 0f, stageTransformAt1.pivotY, 1e-6f)
                assertEquals("$label p=1 tx ($dir)", 0f, stageTransformAt1.translationX, 1e-3f)
                assertEquals("$label p=1 ty ($dir)", 0f, stageTransformAt1.translationY, 1e-3f)

                // p = 0.0: 0px alignment with resting MiniPlayerBar pill & 30dp thumbnail
                val rest = computeDynamicEngineFrame(0f, dir, miniContainer, miniArt)
                assertEquals("$label p=0 container left ($dir)", miniContainer.left, rest.containerRect.left, 1e-3f)
                assertEquals("$label p=0 container top ($dir)", miniContainer.top, rest.containerRect.top, 1e-3f)
                assertEquals("$label p=0 container right ($dir)", miniContainer.right, rest.containerRect.right, 1e-3f)
                assertEquals("$label p=0 container bottom ($dir)", miniContainer.bottom, rest.containerRect.bottom, 1e-3f)
                assertEquals("$label p=0 artwork left ($dir)", miniArt.left, rest.artworkRect.left, 1e-3f)
                assertEquals("$label p=0 artwork top ($dir)", miniArt.top, rest.artworkRect.top, 1e-3f)
                assertEquals("$label p=0 artwork right ($dir)", miniArt.right, rest.artworkRect.right, 1e-3f)
                assertEquals("$label p=0 artwork bottom ($dir)", miniArt.bottom, rest.artworkRect.bottom, 1e-3f)
                assertEquals("$label p=0 corner ($dir)", MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, rest.artworkCornerDp, 1e-4f)

                val stageTransformAt0 = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                    artworkRect = rest.artworkRect,
                    stageWidthPx = stageRect.width,
                    stageHeightPx = stageRect.height,
                    progress = 0f,
                )
                assertEquals("$label p=0 pivotY ($dir)", MiniPlayerDynamicMorphMath.DYNAMIC_STAGE_MINI_PIVOT_Y, stageTransformAt0.pivotY, 1e-6f)
                val renderedTop = stageTransformAt0.translationY
                val renderedBottom = renderedTop + stageRect.height * stageTransformAt0.scale
                assertTrue("$label p=0 scaled stage must cover top edge", renderedTop <= rest.artworkRect.top + 1e-3f)
                assertTrue("$label p=0 scaled stage must cover bottom edge", renderedBottom >= rest.artworkRect.bottom - 1e-3f)
            }
        }
    }

    @Test
    fun `artworkRect stays strictly inside containerRect with squircle corner cap and smooth inset transition across all layouts`() {
        val layouts = listOf(
            Triple("regular-1080x2400", regularMiniContainer, regularMiniArtwork) to (fullRect to density),
            Triple("compact-1080x2400", compactMiniContainer, compactMiniArtwork) to (fullRect to density),
            Triple("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork)) to (fullRect to density),
            Triple("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork)) to (fullRect to density),
            Triple("compact-s24plus", Rect(248f, 2140f, 920f, 2264f), Rect(282f, 2160f, 366f, 2244f)) to (Rect(0f, 0f, 1080f, 2340f) to 2.8125f),
        )

        for ((layout, screen) in layouts) {
            val (label, miniContainer, miniArt) = layout
            val (targetFull, d) = screen
            val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(targetFull, defaultStageFraction)

            for (dir in MiniPlayerMorphDirection.entries) {
                val samples = buildList {
                    if (dir == MiniPlayerMorphDirection.COLLAPSING) addAll(listOf(-0.14f, -0.05f, -0.01f))
                    for (step in 0..200) add(step / 200f)
                    if (dir == MiniPlayerMorphDirection.EXPANDING) add(1.04f)
                }

                for (rawP in samples) {
                    val frame = computeDynamicEngineFrame(
                        rawProgress = rawP,
                        direction = dir,
                        miniContainer = miniContainer,
                        miniArtwork = miniArt,
                        fullContainer = targetFull,
                        d = d,
                    )
                    // Hard geometric containment invariant: artworkRect ⊆ containerRect
                    assertTrue("$label ($dir, p=$rawP) artwork.left < container.left", frame.artworkRect.left >= frame.containerRect.left - 1e-3f)
                    assertTrue("$label ($dir, p=$rawP) artwork.top < container.top", frame.artworkRect.top >= frame.containerRect.top - 1e-3f)
                    assertTrue("$label ($dir, p=$rawP) artwork.right > container.right", frame.artworkRect.right <= frame.containerRect.right + 1e-3f)
                    assertTrue("$label ($dir, p=$rawP) artwork.bottom > container.bottom", frame.artworkRect.bottom <= frame.containerRect.bottom + 1e-3f)

                    // Hard squircle cap: never distorts into a circular 0.50 corner on small cards
                    val minDimDp = minOf(frame.artworkRect.width, frame.artworkRect.height) / d
                    val maxAllowedCornerDp = minOf(
                        maxOf(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP, minDimDp * MiniPlayerDynamicMorphMath.MAX_DYNAMIC_ARTWORK_CORNER_RATIO),
                        minDimDp * 0.5f,
                    )
                    assertTrue(
                        "$label ($dir, p=$rawP) artworkCornerDp (${frame.artworkCornerDp}) exceeded squircle cap ($maxAllowedCornerDp)",
                        frame.artworkCornerDp <= maxAllowedCornerDp + 1e-3f,
                    )

                    // Uniform stage transform covers artworkRect edge-to-edge on every frame
                    val pClamped = AmJellyPhysics.decomposeOvershoot(rawP).clamped
                    val t = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                        artworkRect = frame.artworkRect,
                        stageWidthPx = stageRect.width,
                        stageHeightPx = stageRect.height,
                        progress = pClamped,
                    )
                    val scaledW = stageRect.width * t.scale
                    val scaledH = stageRect.height * t.scale
                    val renderedTop = t.translationY
                    val renderedBottom = renderedTop + scaledH
                    assertTrue("$label ($dir, p=$rawP) scaled stage width must cover artworkRect", scaledW >= frame.artworkRect.width - 0.5f)
                    assertTrue("$label ($dir, p=$rawP) scaled stage top must cover artworkRect.top", renderedTop <= frame.artworkRect.top + 0.5f)
                    assertTrue("$label ($dir, p=$rawP) scaled stage bottom must cover artworkRect.bottom", renderedBottom >= frame.artworkRect.bottom - 0.5f)
                }

                // Mid-flight smooth top/side breathing inset grows organically from 0 at p=1 toward miniInset at p=0
                val mid = computeDynamicEngineFrame(0.50f, dir, miniContainer, miniArt, targetFull, d = d)
                assertTrue("$label ($dir) mid-flight p=0.50 must have positive breathing top inset inside container", mid.artworkRect.top > mid.containerRect.top + 2f)
            }
        }
    }

    @Test
    fun `material channels enforce monotonic solidCoverAlpha, direction-independent meltBackdropAlpha, and zero opacity vacuum`() {
        // meltBackdropAlpha matches static computeFullBackgroundAlpha exactly and is direction-independent
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(0.00f), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(0.14f), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(0.44f), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(0.74f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(1.00f), 1e-6f)

        // solidCoverAlpha: 0f at >= 0.88, 0.5f at 0.66, 1f at <= 0.44
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeSolidCoverAlpha(1.00f), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeSolidCoverAlpha(0.88f), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeSolidCoverAlpha(0.66f), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeSolidCoverAlpha(0.44f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeSolidCoverAlpha(0.00f), 1e-6f)

        // launchThumbCrossfadeAlpha: collapse [0.28, 0.04], expand [0.00, 0.22]
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.28f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.16f, MiniPlayerMorphDirection.COLLAPSING), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.04f, MiniPlayerMorphDirection.COLLAPSING), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.00f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)
        assertEquals(0.5f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.11f, MiniPlayerMorphDirection.EXPANDING), 1e-4f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeLaunchThumbCrossfadeAlpha(0.22f, MiniPlayerMorphDirection.EXPANDING), 1e-6f)

        // settledBackdropAlpha [0.94, 0.985] & dynamicLayerHandoffAlpha [0.985, 0.996]
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeSettledBackdropAlpha(0.94f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeSettledBackdropAlpha(0.985f), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.computeDynamicLayerHandoffAlpha(0.985f), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.computeDynamicLayerHandoffAlpha(0.996f), 1e-6f)

        val steps = 400
        var prevMelt = 0f
        var prevMeltStep = 0f
        var maxMeltSecondDiff = 0f
        var prevSolid = 1f
        var prevSolidStep = 0f
        var maxSolidSecondDiff = 0f

        for (i in 0..steps) {
            val p = i.toFloat() / steps.toFloat()
            val exp = MiniPlayerDynamicMorphMath.computeFrame(p, MiniPlayerMorphDirection.EXPANDING, isDragging = true)
            val col = MiniPlayerDynamicMorphMath.computeFrame(p, MiniPlayerMorphDirection.COLLAPSING, isDragging = true)
            val staticBg = MiniPlayerMorphEngine.computeFullBackgroundAlpha(p, expandedHandoffLatched = false, isDragging = true, useCompactArtworkAnchor = false)

            // Direction-independent channels
            assertEquals("meltBackdropAlpha must match static fullBackgroundAlpha at p=$p", staticBg, exp.meltBackdropAlpha, 1e-6f)
            assertEquals("meltBackdropAlpha must be direction-independent at p=$p", exp.meltBackdropAlpha, col.meltBackdropAlpha, 1e-6f)
            assertEquals("solidCoverAlpha must be direction-independent at p=$p", exp.solidCoverAlpha, col.solidCoverAlpha, 1e-6f)
            assertEquals("settledBackdropAlpha must be direction-independent at p=$p", exp.settledBackdropAlpha, col.settledBackdropAlpha, 1e-6f)
            assertEquals("dynamicLayerHandoffAlpha must be direction-independent at p=$p", exp.dynamicLayerHandoffAlpha, col.dynamicLayerHandoffAlpha, 1e-6f)

            // Monotonicity & C2 continuity
            assertTrue("meltBackdropAlpha must increase monotonically with p at p=$p", exp.meltBackdropAlpha >= prevMelt - 1e-6f)
            assertTrue("solidCoverAlpha must decrease monotonically with p at p=$p", exp.solidCoverAlpha <= prevSolid + 1e-6f)

            val meltStep = abs(exp.meltBackdropAlpha - prevMelt)
            val solidStep = abs(exp.solidCoverAlpha - prevSolid)
            if (i > 1) {
                maxMeltSecondDiff = maxOf(maxMeltSecondDiff, abs(meltStep - prevMeltStep))
                maxSolidSecondDiff = maxOf(maxSolidSecondDiff, abs(solidStep - prevSolidStep))
            }
            prevMeltStep = meltStep
            prevSolidStep = solidStep
            prevMelt = exp.meltBackdropAlpha
            prevSolid = exp.solidCoverAlpha

            // Zero opacity vacuum across entire sweep
            assertEquals("max(handoff, settled) must equal 1f at p=$p", 1f, maxOf(exp.dynamicLayerHandoffAlpha, exp.settledBackdropAlpha), 1e-6f)
        }
        assertTrue("meltBackdropAlpha must be C2 smooth (max2ndDiff=$maxMeltSecondDiff)", maxMeltSecondDiff <= 0.0005f)
        assertTrue("solidCoverAlpha must be C2 smooth (max2ndDiff=$maxSolidSecondDiff)", maxSolidSecondDiff <= 0.0008f)

        // Settled latched frame unmounts dynamic layer cleanly
        val latched = MiniPlayerDynamicMorphMath.computeFrame(0.997f, MiniPlayerMorphDirection.EXPANDING, isDragging = false, expandedHandoffLatched = true)
        assertEquals(1f, latched.settledBackdropAlpha, 1e-6f)
        assertEquals(0f, latched.dynamicLayerHandoffAlpha, 1e-6f)
        assertEquals(0f, latched.solidCoverAlpha, 1e-6f)
        assertEquals(0f, latched.launchThumbCrossfadeAlpha, 1e-6f)
    }

    @Test
    fun `unified vessel backdrop pre-mounts at p below 0_80 behind opaque meltBackdrop and edge lens stays monotonic`() {
        // Pre-mounts strictly below VESSEL_BACKDROP_ENGAGE_PROGRESS (0.80f) while meltBackdropAlpha is still 1.0f opaque!
        assertFalse(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(0.80f, isVesselVisibleOwner = true, isDragging = false, reduceMotion = false))
        assertFalse(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(0.85f, isVesselVisibleOwner = true, isDragging = false, reduceMotion = false))
        for (preMountP in listOf(0.799f, 0.78f, 0.76f, 0.74f)) {
            assertEquals("Melt backdrop must still be 100% opaque at pre-mount p=$preMountP", 1f, MiniPlayerDynamicMorphMath.computeMeltBackdropAlpha(preMountP), 1e-6f)
            assertTrue(
                "Unified vessel backdrop must pre-mount silently at p=$preMountP",
                MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(preMountP, isVesselVisibleOwner = true, isDragging = false, reduceMotion = false),
            )
        }
        assertFalse(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(0.30f, isVesselVisibleOwner = false, isDragging = false, reduceMotion = false))
        assertFalse(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(Float.NaN, isVesselVisibleOwner = true, isDragging = false, reduceMotion = false))

        // reduceMotion suppresses non-interactive mount while allowing interactive drag
        assertFalse(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(0.10f, isVesselVisibleOwner = true, isDragging = false, reduceMotion = true))
        assertTrue(MiniPlayerDynamicMorphMath.shouldMountVesselBackdrop(0.10f, isVesselVisibleOwner = true, isDragging = true, reduceMotion = true))

        // Unified edge lens refraction: collapse [0.24 -> 0], drag [0.25 -> 0], programmatic expand = 0f
        assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.24f, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-6f)
        assertEquals(0.45f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.12f, 0.9f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-4f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.0f, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(-0.04f, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-6f)

        var prevWeight = 0f
        for (step in 24 downTo 0) {
            val p = step / 100f
            val opt = MiniPlayerMorphEngine.computeVesselOpticalState(p, clipContainer = true, activeOwner = true)
            val w = MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(p, opt.lensWeight, opt.vesselLayerAlpha, MiniPlayerMorphDirection.COLLAPSING, isDragging = false)
            assertTrue("Collapse lens weight must ramp monotonically at p=$p", w >= prevWeight - 1e-6f)
            prevWeight = w
        }
        assertEquals(1f, prevWeight, 1e-6f)

        for (expandP in listOf(-0.04f, 0f, 0.12f, 0.24f)) {
            assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(expandP, 1f, 1f, MiniPlayerMorphDirection.EXPANDING, isDragging = false), 1e-6f)
        }
        for (dir in MiniPlayerMorphDirection.entries) {
            assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.25f, 0.5f, 1f, dir, isDragging = true), 1e-6f)
            assertEquals(1f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.0f, 1f, 1f, dir, isDragging = true), 1e-6f)
            assertEquals(0.45f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0.125f, 0.9f, 1f, dir, isDragging = true), 1e-4f)
        }
        assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0f, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false, reduceMotion = true), 1e-6f)
        assertEquals(1f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0f, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = true, reduceMotion = true), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(0f, 1f, 0.02f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-6f)
        assertEquals(0f, MiniPlayerDynamicMorphMath.resolveMorphVesselLensWeight(Float.NaN, 1f, 1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false), 1e-6f)
    }

    @Test
    fun `compact narrow pill and RTL chrome alignment keep zero artwork-text collision and 0px rest parity`() {
        data class ChromeFixture(
            val label: String,
            val miniContainer: Rect,
            val miniArtwork: Rect,
            val compactMode: Boolean,
            val isRtl: Boolean,
        )

        val fixtures = listOf(
            ChromeFixture("regular-ltr", regularMiniContainer, regularMiniArtwork, compactMode = false, isRtl = false),
            ChromeFixture("compact-ltr", compactMiniContainer, compactMiniArtwork, compactMode = true, isRtl = false),
            ChromeFixture("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork), compactMode = false, isRtl = true),
            ChromeFixture("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork), compactMode = true, isRtl = true),
        )

        for (fx in fixtures) {
            val gapPx = MiniPlayerChromeSpec.artworkToTextGapDp(fx.compactMode) * density
            val artLeadingSpanPx = if (fx.isRtl) {
                fx.miniContainer.right - fx.miniArtwork.left
            } else {
                fx.miniArtwork.right - fx.miniContainer.left
            }
            val chromeStartPx = (artLeadingSpanPx + gapPx).coerceIn(40f * density, 64f * density)
            val rowWidthPx = fx.miniContainer.width

            // p = 0f: exact 0px parity with resting MiniPlayerBar pill
            val restFrame = computeDynamicEngineFrame(0f, MiniPlayerMorphDirection.COLLAPSING, fx.miniContainer, fx.miniArtwork)
            val restTx = MiniPlayerDynamicMorphMath.computeMorphMiniChromeTranslationX(
                containerRect = restFrame.containerRect,
                artworkRect = restFrame.artworkRect,
                rowWidthPx = rowWidthPx,
                miniChromeStartPx = chromeStartPx,
                artworkGapPx = gapPx,
                isRtl = fx.isRtl,
            )
            assertEquals("${fx.label} p=0 translationX must match miniContainer.left", fx.miniContainer.left, restTx, 1e-3f)

            // Across chrome reveal band p in [0.00, 0.38], text start never collides with flying dynamic artwork
            for (step in 0..38) {
                val p = step / 100f
                val f = computeDynamicEngineFrame(p, MiniPlayerMorphDirection.COLLAPSING, fx.miniContainer, fx.miniArtwork)
                val tx = MiniPlayerDynamicMorphMath.computeMorphMiniChromeTranslationX(
                    containerRect = f.containerRect,
                    artworkRect = f.artworkRect,
                    rowWidthPx = rowWidthPx,
                    miniChromeStartPx = chromeStartPx,
                    artworkGapPx = gapPx,
                    isRtl = fx.isRtl,
                )
                if (fx.isRtl) {
                    val textStartX = tx + rowWidthPx - chromeStartPx
                    assertTrue(
                        "${fx.label} RTL textStartX ($textStartX) collided with artwork.left (${f.artworkRect.left}) at p=$p",
                        textStartX <= f.artworkRect.left - gapPx + 1e-3f,
                    )
                } else {
                    val textStartX = tx + chromeStartPx
                    assertTrue(
                        "${fx.label} LTR textStartX ($textStartX) collided with artwork.right (${f.artworkRect.right}) at p=$p",
                        textStartX >= f.artworkRect.right + gapPx - 1e-3f,
                    )
                }
            }
        }
    }

    @Test
    fun `mid-gesture drag reversal and predictive back cancel preserve C0 C2 continuity across geometry and materials`() {
        val manualDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = Unit
        }
        val state = MiniPlayerSheetState(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + manualDispatcher),
        )

        fun computePair(
            p: Float,
            direction: MiniPlayerMorphDirection = state.geometryDirection,
            isDragging: Boolean = state.isDragging,
            latched: Boolean = state.expandedHandoffLatched,
        ): Pair<MiniPlayerMorphFrame, MiniPlayerDynamicMorphFrame> {
            val outer = computeDynamicEngineFrame(p, direction, isDragging = isDragging, latched = latched)
            val dyn = MiniPlayerDynamicMorphMath.computeFrame(p, direction, isDragging = isDragging, expandedHandoffLatched = latched)
            return outer to dyn
        }

        // 1. Pull-down drag canceled at p = 0.90 and p = 0.45 -> < 0.01px C0 jump in container & artwork, 0 alpha jump
        for (cancelP in listOf(0.90f, 0.45f)) {
            state.beginInteractiveDrag(fromExpanded = true)
            kotlinx.coroutines.runBlocking { state.snapProgress(cancelP) }
            val (preFrame, preDyn) = computePair(cancelP)

            if (cancelP >= 0.70f) {
                state.settleInteractiveDrag(velocityYPxPerSec = 0f, velocityThresholdPxPerSec = 700f)
            } else {
                state.cancelCollapseToExpanded()
            }
            assertTrue("Expected drag cancel flag at p=$cancelP", state.lastExpandOriginWasDragCancel)
            assertEquals(MiniPlayerMorphDirection.EXPANDING, state.morphDirection)
            assertEquals(MiniPlayerMorphDirection.COLLAPSING, state.geometryDirection)
            val (postFrame, postDyn) = computePair(cancelP)

            assertEquals(preFrame.containerRect.left, postFrame.containerRect.left, 0.01f)
            assertEquals(preFrame.containerRect.top, postFrame.containerRect.top, 0.01f)
            assertEquals(preFrame.containerRect.right, postFrame.containerRect.right, 0.01f)
            assertEquals(preFrame.containerRect.bottom, postFrame.containerRect.bottom, 0.01f)
            assertEquals(preFrame.artworkRect.left, postFrame.artworkRect.left, 0.01f)
            assertEquals(preFrame.artworkRect.top, postFrame.artworkRect.top, 0.01f)
            assertEquals(preFrame.artworkRect.right, postFrame.artworkRect.right, 0.01f)
            assertEquals(preFrame.artworkRect.bottom, postFrame.artworkRect.bottom, 0.01f)
            assertEquals(preFrame.artworkCornerDp, postFrame.artworkCornerDp, 0.01f)
            assertEquals(preDyn.meltBackdropAlpha, postDyn.meltBackdropAlpha, 1e-6f)
            assertEquals(preDyn.solidCoverAlpha, postDyn.solidCoverAlpha, 1e-6f)
            assertEquals(preDyn.launchThumbCrossfadeAlpha, postDyn.launchThumbCrossfadeAlpha, 1e-6f)
            assertEquals(preDyn.settledBackdropAlpha, postDyn.settledBackdropAlpha, 1e-6f)
            assertEquals(preDyn.dynamicLayerHandoffAlpha, postDyn.dynamicLayerHandoffAlpha, 1e-6f)
        }

        // 2. Clean settle at p = 1.0 in COLLAPSING geometryDirection
        val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, defaultStageFraction)
        for (latched in listOf(false, true)) {
            val (settledFrame, settledDyn) = computePair(1f, MiniPlayerMorphDirection.COLLAPSING, isDragging = false, latched = latched)
            assertEquals(stageRect.left, settledFrame.artworkRect.left, 0.01f)
            assertEquals(stageRect.top, settledFrame.artworkRect.top, 0.01f)
            assertEquals(stageRect.right, settledFrame.artworkRect.right, 0.01f)
            assertEquals(stageRect.bottom, settledFrame.artworkRect.bottom, 0.01f)
            assertEquals(0f, settledFrame.containerCornerRadiusPx, 1e-5f)
            assertEquals(1f, settledFrame.fullContentAlpha, 1e-5f)
            assertEquals(1f, settledDyn.settledBackdropAlpha, 1e-5f)
            assertEquals(0f, settledDyn.dynamicLayerHandoffAlpha, 1e-5f)
        }
    }

    @Test
    fun `DynamicArtworkSessionCache caches snapshot once per morph session and refreshes on new session or track change`() {
        val cache = DynamicArtworkSessionCache()
        val snapA = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, isActive = true)
        val snapB = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, isActive = false)
        var currentSnap: MiniPlayerDynamicArtworkSnapshot? = snapA
        var snapshotCalls = 0
        val snapshotProvider: () -> MiniPlayerDynamicArtworkSnapshot? = {
            snapshotCalls++
            currentSnap
        }
        val activeProvider: () -> Boolean = { false }

        assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(1, snapshotCalls)
        assertTrue(cache.isDynamicActive)

        repeat(5) {
            assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        }
        assertEquals("Mid-flight frames must reuse cached snapshot without re-querying", 1, snapshotCalls)

        assertEquals(snapA, cache.resolve(isMorphActive = false, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(1, snapshotCalls)

        currentSnap = snapB
        assertEquals(snapB, cache.resolve(isMorphActive = true, trackKey = "track-1", snapshotProvider, activeProvider))
        assertEquals(2, snapshotCalls)
        assertFalse(cache.isDynamicActive)

        currentSnap = snapA
        assertEquals(snapA, cache.resolve(isMorphActive = true, trackKey = "track-2", snapshotProvider, activeProvider))
        assertEquals(3, snapshotCalls)
        assertTrue(cache.isDynamicActive)
    }

    @Test
    fun `120Hz programmatic tap expand reaches 95 percent settle time in 275 to 315ms`() {
        val profile = resolveProgrammaticSheetExpandProfile(initialVelocity = 0f)
        val traj = AmJellyPhysics.simulateSpringTrajectory(
            start = 0f,
            target = 1f,
            profile = profile,
            durationSeconds = 1.0f,
            fps = 120,
        )
        val frame95 = traj.indexOfFirst { it >= 0.95f }
        val frameLatch = traj.indexOfFirst { it >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS }
        assertTrue("Programmatic expand must reach 95% within 1.0s", frame95 > 0)
        assertTrue("Programmatic expand must reach 99.6% latch within 1.0s", frameLatch > frame95)
        val settle95Ms = frame95 * (1000f / 120f)
        val latchMs = frameLatch * (1000f / 120f)
        assertTrue("120Hz programmatic expand 95% settle must be in 275..315ms (actual=${settle95Ms}ms)", settle95Ms in 275f..315f)
        assertTrue("120Hz programmatic expand 99.6% latch must be in 365..420ms (actual=${latchMs}ms)", latchMs in 365f..420f)
    }

    @Test
    fun `resolveMiniPlayerDynamicMorphIntent and DynamicArtworkSessionCache latch intent and snapshot across drag cancel`() {
        assertEquals(
            MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = false, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = true, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.COLLAPSING, isDragging = false, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.COLLAPSING, isDragging = true, lastExpandOriginWasDragCancel = false),
        )
        assertEquals(
            MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            resolveMiniPlayerDynamicMorphIntent(MiniPlayerMorphDirection.EXPANDING, isDragging = false, lastExpandOriginWasDragCancel = true),
        )

        val cache = DynamicArtworkSessionCache()
        val firstFrameSnap = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, videoAspectRatio = 0.75f, isActive = true)
        val pausedFrameSnap = MiniPlayerDynamicArtworkSnapshot(posterBitmap = null, meltSpec = null, videoAspectRatio = 0.80f, isActive = true)
        val recordedIntents = mutableListOf<MiniPlayerDynamicMorphIntent>()
        val legacyCalls = intArrayOf(0)
        val legacyProvider: () -> MiniPlayerDynamicArtworkSnapshot? = {
            legacyCalls[0]++
            firstFrameSnap
        }
        val intentProvider: (MiniPlayerDynamicMorphIntent) -> MiniPlayerDynamicArtworkSnapshot? = { intent ->
            recordedIntents += intent
            when (intent) {
                MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI -> firstFrameSnap
                MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED -> pausedFrameSnap
            }
        }
        val activeProvider: () -> Boolean = { true }

        assertEquals(
            firstFrameSnap,
            cache.resolve(true, "track-1", legacyProvider, activeProvider, MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI, intentProvider),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI, cache.latchedIntent)
        assertEquals(listOf(MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI), recordedIntents)
        assertEquals(0, legacyCalls[0])

        assertEquals(
            firstFrameSnap,
            cache.resolve(false, "track-2", legacyProvider, activeProvider, MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, intentProvider),
        )
        assertEquals(1, recordedIntents.size)

        assertEquals(
            pausedFrameSnap,
            cache.resolve(true, "track-2", legacyProvider, activeProvider, MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, intentProvider),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, cache.latchedIntent)
        assertEquals(2, recordedIntents.size)

        assertEquals(
            pausedFrameSnap,
            cache.resolve(true, "track-2", legacyProvider, activeProvider, MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI, intentProvider),
        )
        assertEquals(MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED, cache.latchedIntent)
        assertEquals(2, recordedIntents.size)
    }

    @Test
    fun `dynamic collapse descends monotonically with straight trajectory and zero top hard-clamping across layouts and stageFractions`() {
        data class CollapseLayout(
            val label: String,
            val miniContainer: Rect,
            val miniArtwork: Rect,
            val isRtl: Boolean,
        )

        val layouts = listOf(
            CollapseLayout("regular-ltr", regularMiniContainer, regularMiniArtwork, isRtl = false),
            CollapseLayout("compact-ltr", compactMiniContainer, compactMiniArtwork, isRtl = false),
            CollapseLayout("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork), isRtl = true),
            CollapseLayout("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork), isRtl = true),
        )
        val stageFractions = listOf(0.50f, 0.58f, 0.64f, 0.68f, 0.72f)
        val steps = 200

        for (layout in layouts) {
            for (sf in stageFractions) {
                val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, sf)
                var prevTop = Float.NEGATIVE_INFINITY
                var prevBottom = Float.NEGATIVE_INFINITY
                var prevCenterY = Float.NEGATIVE_INFINITY
                var prevStMidY = Float.NEGATIVE_INFINITY
                var prevCenterX = if (layout.isRtl) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
                var prevCx = Float.NaN
                var prevCy = Float.NaN
                var minAngleDeg = Double.POSITIVE_INFINITY
                var maxAngleDeg = Double.NEGATIVE_INFINITY

                for (step in steps downTo 0) {
                    val p = step.toFloat() / steps.toFloat()
                    val u = (1f - p).coerceIn(0f, 1f)
                    val frame = computeDynamicEngineFrame(
                        rawProgress = p,
                        direction = MiniPlayerMorphDirection.COLLAPSING,
                        miniContainer = layout.miniContainer,
                        miniArtwork = layout.miniArtwork,
                        stageFraction = sf,
                    )
                    val art = frame.artworkRect
                    val stageT = MiniPlayerDynamicMorphMath.computeDynamicStageTransform(
                        artworkRect = art,
                        stageWidthPx = stageRect.width,
                        stageHeightPx = stageRect.height,
                        progress = p,
                    )
                    val stMidY = stageT.translationY + stageRect.height * stageT.scale * 0.5f

                    if (step < steps) {
                        assertTrue(
                            "${layout.label} sf=$sf p=$p artwork.top reversed ($prevTop -> ${art.top})",
                            art.top - prevTop >= -0.05f,
                        )
                        assertTrue(
                            "${layout.label} sf=$sf p=$p artwork.bottom reversed ($prevBottom -> ${art.bottom})",
                            art.bottom - prevBottom >= -0.05f,
                        )
                        assertTrue(
                            "${layout.label} sf=$sf p=$p artwork.center.y reversed ($prevCenterY -> ${art.center.y})",
                            art.center.y - prevCenterY >= -0.05f,
                        )
                        assertTrue(
                            "${layout.label} sf=$sf p=$p stMidY reversed ($prevStMidY -> $stMidY)",
                            stMidY - prevStMidY >= -0.05f,
                        )
                        if (layout.isRtl) {
                            assertTrue(
                                "${layout.label} sf=$sf p=$p RTL center.x reversed ($prevCenterX -> ${art.center.x})",
                                art.center.x - prevCenterX >= -0.05f,
                            )
                        } else {
                            assertTrue(
                                "${layout.label} sf=$sf p=$p LTR center.x reversed ($prevCenterX -> ${art.center.x})",
                                art.center.x - prevCenterX <= 0.05f,
                            )
                        }

                        val dx = (art.center.x - prevCx).toDouble()
                        val dy = (art.center.y - prevCy).toDouble()
                        if (hypot(dx, dy) > 0.1) {
                            val angleDeg = atan2(dy, dx) * (180.0 / PI)
                            minAngleDeg = minOf(minAngleDeg, angleDeg)
                            maxAngleDeg = maxOf(maxAngleDeg, angleDeg)
                        }
                    }

                    if (p in 0.05f..0.95f) {
                        assertTrue(
                            "${layout.label} sf=$sf p=$p artwork.top (${art.top}) too close to container.top (${frame.containerRect.top})",
                            art.top > frame.containerRect.top + 1f,
                        )
                        val raw = MiniPlayerDynamicMorphMath.computeDynamicCollapseGeometry(
                            u = u,
                            targetRect = stageRect,
                            miniArtworkRect = layout.miniArtwork,
                            coverDipYPx = 0f,
                        ).artworkRect
                        assertEquals("${layout.label} sf=$sf p=$p zero clamp left", raw.left, art.left, 1e-3f)
                        assertEquals("${layout.label} sf=$sf p=$p zero clamp top", raw.top, art.top, 1e-3f)
                        assertEquals("${layout.label} sf=$sf p=$p zero clamp right", raw.right, art.right, 1e-3f)
                        assertEquals("${layout.label} sf=$sf p=$p zero clamp bottom", raw.bottom, art.bottom, 1e-3f)
                    }

                    prevTop = art.top
                    prevBottom = art.bottom
                    prevCenterY = art.center.y
                    prevStMidY = stMidY
                    prevCenterX = art.center.x
                    prevCx = art.center.x
                    prevCy = art.center.y
                }

                val angleSpanDeg = maxAngleDeg - minAngleDeg
                assertTrue(
                    "${layout.label} sf=$sf trajectory angle span exceeded 2.0 deg (actual=$angleSpanDeg)",
                    angleSpanDeg <= 2.0,
                )
            }
        }
    }

    @Test
    fun `dynamic collapse landing cushion stays contained with zero clamp and rebounds cleanly to rest`() {
        val layouts = listOf(
            Triple("regular-ltr", regularMiniContainer, regularMiniArtwork),
            Triple("compact-ltr", compactMiniContainer, compactMiniArtwork),
            Triple("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork)),
            Triple("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork)),
        )
        val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, defaultStageFraction)

        for ((label, miniContainer, miniArt) in layouts) {
            var prevDipTop = miniArt.top
            for (rawP in listOf(-0.003f, -0.02f, -0.05f, -0.14f)) {
                val frame = computeDynamicEngineFrame(
                    rawProgress = rawP,
                    direction = MiniPlayerMorphDirection.COLLAPSING,
                    miniContainer = miniContainer,
                    miniArtwork = miniArt,
                )
                val lowerBreach = AmJellyPhysics.decomposeOvershoot(rawP).lowerBreach
                val rawBottomDipPx = lowerBreach * 84f * density
                val maxBottomDipPx = MiniPlayerMorphEngine.MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP * density
                val cushionScale = if (rawBottomDipPx > maxBottomDipPx && rawBottomDipPx > 0f) maxBottomDipPx / rawBottomDipPx else 1f
                val expectedDipY = lowerBreach * 80f * density * cushionScale
                val raw = MiniPlayerDynamicMorphMath.computeDynamicCollapseGeometry(
                    u = 1f,
                    targetRect = stageRect,
                    miniArtworkRect = miniArt,
                    coverDipYPx = expectedDipY,
                ).artworkRect

                assertTrue("$label rawP=$rawP artwork must dip downward cleanly", frame.artworkRect.top > prevDipTop - 1e-3f)
                assertTrue("$label rawP=$rawP artwork inside container.top", frame.artworkRect.top >= frame.containerRect.top + 1f)
                assertTrue("$label rawP=$rawP artwork inside container.bottom", frame.artworkRect.bottom <= frame.containerRect.bottom - 1f)
                assertEquals("$label rawP=$rawP zero cushion clamp left", raw.left, frame.artworkRect.left, 1e-3f)
                assertEquals("$label rawP=$rawP zero cushion clamp top", raw.top, frame.artworkRect.top, 1e-3f)
                assertEquals("$label rawP=$rawP zero cushion clamp right", raw.right, frame.artworkRect.right, 1e-3f)
                assertEquals("$label rawP=$rawP zero cushion clamp bottom", raw.bottom, frame.artworkRect.bottom, 1e-3f)
                prevDipTop = frame.artworkRect.top
            }

            val settled = computeDynamicEngineFrame(
                rawProgress = 0f,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainer = miniContainer,
                miniArtwork = miniArt,
            )
            assertEquals("$label rest rebound top", miniArt.top, settled.artworkRect.top, 1e-3f)
            assertEquals("$label rest rebound bottom", miniArt.bottom, settled.artworkRect.bottom, 1e-3f)
        }
    }

    @Test
    fun `static collapse curve and expanding geometry remain bit-for-bit unchanged and cancel rebound stays C0 continuous`() {
        val heroArtwork = Rect(84f, 300f, 996f, 1212f)
        val stageRect = MiniPlayerDynamicMorphMath.computeDynamicStageRect(fullRect, defaultStageFraction)

        // 1. Default and explicit useFullBleedStageCurve=false keep exact legacy static COLLAPSING geometry
        for (step in 0..100) {
            val p = step / 100f
            val defaultFrame = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = regularMiniContainer,
                miniArtworkRect = regularMiniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = regularMiniContainer.height * 0.5f,
                screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
            )
            val explicitFalse = MiniPlayerMorphEngine.computeFrame(
                rawProgress = p,
                direction = MiniPlayerMorphDirection.COLLAPSING,
                miniContainerRect = regularMiniContainer,
                miniArtworkRect = regularMiniArtwork,
                fullContainerRect = fullRect,
                targetArtworkRect = heroArtwork,
                miniCornerRadiusPx = regularMiniContainer.height * 0.5f,
                screenCornerRadiusPx = screenCornerPx,
                targetArtworkScale = 1f,
                targetArtworkCornerDp = 12f,
                densityPxPerDp = density,
                isDragging = false,
                useFullBleedStageCurve = false,
            )
            assertEquals("Default param must match useFullBleedStageCurve=false at p=$p", explicitFalse, defaultFrame)

            // Verify legacy static topCollapseT (c1=0.24, c2=0.86) is untouched
            val u = 1f - p
            val expectedTop = fullRect.top + (regularMiniContainer.top - fullRect.top) * AmJellyPhysics.cubicBezier1D(u, 0.24f, 0.86f)
            assertEquals("Static container top curve must stay unchanged at p=$p", expectedTop, defaultFrame.containerRect.top, 1e-3f)
        }

        // 2. EXPANDING is bit-for-bit identical regardless of useFullBleedStageCurve
        for (rawP in listOf(0f, 0.08f, 0.25f, 0.50f, 0.75f, 0.95f, 0.996f, 1f, 1.04f)) {
            val expTrue = computeDynamicEngineFrame(rawP, MiniPlayerMorphDirection.EXPANDING, useFullBleedStageCurve = true)
            val expFalse = computeDynamicEngineFrame(rawP, MiniPlayerMorphDirection.EXPANDING, useFullBleedStageCurve = false)
            assertEquals("EXPANDING must be unchanged at p=$rawP", expFalse, expTrue)
        }

        // 3. Mid-collapse drag & predictive-back cancel rebound across Regular/Compact x LTR/RTL maintains < 0.01px C0 continuity
        val manualDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) = Unit
        }
        val state = MiniPlayerSheetState(
            scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + manualDispatcher),
        )
        val layouts = listOf(
            Triple("regular-ltr", regularMiniContainer, regularMiniArtwork),
            Triple("compact-ltr", compactMiniContainer, compactMiniArtwork),
            Triple("regular-rtl", mirrorRtl(regularMiniContainer), mirrorRtl(regularMiniArtwork)),
            Triple("compact-rtl", mirrorRtl(compactMiniContainer), mirrorRtl(compactMiniArtwork)),
        )
        for ((label, miniContainer, miniArt) in layouts) {
            for (cancelP in listOf(0.96f, 0.75f, 0.55f, 0.48f, 0.25f)) {
                state.beginInteractiveDrag(fromExpanded = true)
                kotlinx.coroutines.runBlocking { state.snapProgress(cancelP) }
                val pre = computeDynamicEngineFrame(
                    rawProgress = cancelP,
                    direction = state.geometryDirection,
                    miniContainer = miniContainer,
                    miniArtwork = miniArt,
                    isDragging = state.isDragging,
                    latched = state.expandedHandoffLatched,
                )
                state.cancelCollapseToExpanded()
                val post = computeDynamicEngineFrame(
                    rawProgress = cancelP,
                    direction = state.geometryDirection,
                    miniContainer = miniContainer,
                    miniArtwork = miniArt,
                    isDragging = state.isDragging,
                    latched = state.expandedHandoffLatched,
                )
                assertEquals("$label cancel p=$cancelP container.left", pre.containerRect.left, post.containerRect.left, 0.01f)
                assertEquals("$label cancel p=$cancelP container.top", pre.containerRect.top, post.containerRect.top, 0.01f)
                assertEquals("$label cancel p=$cancelP container.right", pre.containerRect.right, post.containerRect.right, 0.01f)
                assertEquals("$label cancel p=$cancelP container.bottom", pre.containerRect.bottom, post.containerRect.bottom, 0.01f)
                assertEquals("$label cancel p=$cancelP artwork.left", pre.artworkRect.left, post.artworkRect.left, 0.01f)
                assertEquals("$label cancel p=$cancelP artwork.top", pre.artworkRect.top, post.artworkRect.top, 0.01f)
                assertEquals("$label cancel p=$cancelP artwork.right", pre.artworkRect.right, post.artworkRect.right, 0.01f)
                assertEquals("$label cancel p=$cancelP artwork.bottom", pre.artworkRect.bottom, post.artworkRect.bottom, 0.01f)
                assertEquals("$label cancel p=$cancelP artworkCornerDp", pre.artworkCornerDp, post.artworkCornerDp, 0.01f)

                val settledBack = computeDynamicEngineFrame(
                    rawProgress = 1f,
                    direction = state.geometryDirection,
                    miniContainer = miniContainer,
                    miniArtwork = miniArt,
                    isDragging = false,
                    latched = true,
                )
                assertEquals("$label cancel settle stageRect", stageRect, settledBack.artworkRect)
            }
        }
    }
}
