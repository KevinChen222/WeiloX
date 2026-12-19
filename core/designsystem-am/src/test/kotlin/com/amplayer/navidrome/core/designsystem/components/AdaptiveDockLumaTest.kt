package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmSpacing
import com.amplayer.navidrome.core.liquidglass.optics.BackdropSampleRegion
import com.amplayer.navidrome.core.liquidglass.optics.analyzeBackdropPixels
import com.amplayer.navidrome.core.liquidglass.optics.analyzeSolidBackdropColor
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensActiveWeight
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensBackdropAlpha
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveDockLumaTest {

    @Test
    fun `AmIcons ListenNow renders solid filled Apple Music house logo geometry`() {
        val icon = AmIcons.ListenNow
        assertEquals("AmListenNow", icon.name)
        assertEquals(24f, icon.viewportWidth, 1e-4f)
        assertEquals(24f, icon.viewportHeight, 1e-4f)
        val paths = collectPaths(icon.root)
        assertEquals("House logo should be a single continuous filled silhouette", 1, paths.size)
        val house = paths.single()
        assertNotNull("House silhouette must be solid-filled", house.fill)
        assertNull("House silhouette should not use outline stroke", house.stroke)
        assertTrue("House path should contain roof, walls, and doorway segments", house.pathData.size >= 16)
    }

    @Test
    fun `resolveBottomDockEdgeScrimTokens adapts dynamically between bright white mist and dark shadow`() {
        // Light theme + bright/white background behind dock -> pure canvas-matched white mist (zero gray/dark seam)
        val lightOnBright = resolveBottomDockEdgeScrimTokens(
            isDark = false,
            canvasColor = Color.White,
            backdropDarkness = 0f,
        )
        assertEquals(0f, lightOnBright.stop0Color.alpha, 1e-4f)
        assertTrue("Light-on-bright matches pure white canvas", lightOnBright.stop3Color.luminance() > 0.98f)
        assertTrue("Light-on-bright veil stays restrained (< 0.65)", lightOnBright.stop3Color.alpha in 0.50f..0.64f)
        assertTrue(lightOnBright.stop1Color.alpha < lightOnBright.stop2Color.alpha)
        assertTrue(lightOnBright.stop2Color.alpha < lightOnBright.stop3Color.alpha)

        // Light theme + dark/colorful imagery behind dock -> soft restrained ~20% grounding shadow
        val lightOnDark = resolveBottomDockEdgeScrimTokens(
            isDark = false,
            canvasColor = Color.White,
            backdropDarkness = 1f,
        )
        assertEquals(0f, lightOnDark.stop0Color.alpha, 1e-4f)
        assertTrue("Light-on-dark switches to dark shadow pigment", lightOnDark.stop3Color.luminance() < 0.05f)
        assertTrue("Light-on-dark peak alpha stays softly restrained (0.16..0.24)", lightOnDark.stop3Color.alpha in 0.16f..0.24f)
        assertTrue(lightOnDark.stop1Color.alpha < lightOnDark.stop2Color.alpha)
        assertTrue(lightOnDark.stop2Color.alpha < lightOnDark.stop3Color.alpha)

        // Smooth midpoint interpolation
        val lightMid = resolveBottomDockEdgeScrimTokens(
            isDark = false,
            canvasColor = Color.White,
            backdropDarkness = 0.5f,
        )
        assertTrue(lightMid.stop3Color.luminance() in lightOnDark.stop3Color.luminance()..lightOnBright.stop3Color.luminance())
        assertTrue(lightMid.stop3Color.alpha in lightOnDark.stop3Color.alpha..lightOnBright.stop3Color.alpha)

        // Dark theme matches the same directional tone law: deeper black vignette over dark content,
        // softening cleanly over bright covers (and relaxing gently on pitch-black canvas).
        val darkOnDark = resolveBottomDockEdgeScrimTokens(
            isDark = true,
            backdropDarkness = 1f,
            contentBrightness = 0.25f,
        )
        val darkOnPitchBlack = resolveBottomDockEdgeScrimTokens(
            isDark = true,
            backdropDarkness = 1f,
            contentBrightness = 0.0f,
        )
        val darkOnBright = resolveBottomDockEdgeScrimTokens(
            isDark = true,
            backdropDarkness = 0f,
            contentBrightness = 0.90f,
        )
        assertTrue("Bright cover behind dark dock softens scrim vs dark content", darkOnBright.stop3Color.alpha < darkOnDark.stop3Color.alpha)
        assertTrue("Pitch-black canvas gently relaxes dark shadow", darkOnPitchBlack.stop3Color.alpha < darkOnDark.stop3Color.alpha)
    }

    @Test
    fun `computeBottomDockEdgeScrimBounds starts softly above the dock row for seamless falloff`() {
        val compact = computeBottomDockEdgeScrimBounds(
            containerHeightPx = 138f, // 46dp @ 3x
            barRowHeightPx = 138f,
            navBarBottomPx = 72f,
            extraBottomBleedPx = 48f,
        )
        assertTrue("Compact mode gradient bleeds smoothly above dock top", compact.topY < 0f)
        assertEquals(138f + 72f + 48f, compact.bottomY, 1e-3f)

        val expanded = computeBottomDockEdgeScrimBounds(
            containerHeightPx = 378f, // 126dp @ 3x
            barRowHeightPx = 180f, // 60dp @ 3x
            navBarBottomPx = 72f,
            extraBottomBleedPx = 48f,
            isDark = true,
        )
        assertTrue("Expanded mode gradient starts softly above the 60dp TabBar row", expanded.topY < 378f - 180f)
        assertTrue(expanded.bottomY > expanded.topY)

        // Light mode presses the vertical veil lower than dark mode while still feathering above dock top
        val lightCompact = computeBottomDockEdgeScrimBounds(
            containerHeightPx = 138f,
            barRowHeightPx = 138f,
            navBarBottomPx = 72f,
            extraBottomBleedPx = 48f,
            isDark = false,
        )
        val lightExpanded = computeBottomDockEdgeScrimBounds(
            containerHeightPx = 378f,
            barRowHeightPx = 180f,
            navBarBottomPx = 72f,
            extraBottomBleedPx = 48f,
            isDark = false,
        )
        assertTrue("Light compact veil still feathers smoothly above dock top", lightCompact.topY < 0f)
        assertTrue("Light compact topY sits strictly lower than dark mode", lightCompact.topY > compact.topY)
        assertTrue("Light expanded veil stays gently above TabBar row", lightExpanded.topY < 378f - 180f)
        assertTrue("Light expanded topY sits strictly lower than dark mode", lightExpanded.topY > expanded.topY)
    }

    @Test
    fun `resolveTabLensSurfaceTokens keeps theme-consistent resting mask without dark-glass white inversion in light mode`() {
        // Light theme stays on a dark-neutral resting pill over both white pages and dark covers
        val lightOnBright = resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 0f, backdropDarkness = 0f)
        val lightOnDark = resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 0f, backdropDarkness = 1f)
        assertTrue("Light theme over white uses dark-tone resting mask", lightOnBright.fillColor.luminance() < 0.08f)
        assertTrue("Light theme over dark art keeps dark-tone resting mask (no white-slab flip)", lightOnDark.fillColor.luminance() < 0.08f)
        assertEquals("Light theme over white uses zero dark border hairline", 0f, lightOnBright.restingBorderColor.alpha, 1e-5f)
        assertTrue("Light theme over dark art deepens fill gently", lightOnDark.liveFillAlpha > lightOnBright.liveFillAlpha)
        assertTrue("Light theme over dark art adds subtle bright white catchlight", lightOnDark.restingBorderColor.alpha > 0.10f && lightOnDark.restingBorderColor.luminance() > 0.90f)

        // Dark theme enforces DARK_THEME_MIN_DARK_FRACTION = 1f so bright covers never flip
        // dark/OLED chrome into a light-mode mask.
        val darkOnDark = resolveTabLensSurfaceTokens(isDark = true, liquidIntensity = 0f, backdropDarkness = 1f)
        val darkOnBright = resolveTabLensSurfaceTokens(isDark = true, liquidIntensity = 0f, backdropDarkness = 0f)
        assertTrue("Dark theme over dark content uses lifted light mask", darkOnDark.fillColor.luminance() > 0.70f)
        assertEquals("Dark theme clamps bright-backdrop lens mask to dark polarity", darkOnDark, darkOnBright)

        // Smooth interpolation midpoint stays valid and finite
        val mid = resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 0f, backdropDarkness = 0.5f)
        assertTrue(mid.fillColor.luminance() < 0.08f)
        assertTrue(mid.liveFillAlpha in lightOnBright.liveFillAlpha..lightOnDark.liveFillAlpha)
    }

    @Test
    fun `resolveDockGlassTint stays bright frosted in light mode over dark covers and preserves dark mode dimming`() {
        val lightOverWhite = resolveDockGlassTint(
            colors = AmLightColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
        )
        val lightOverDarkArt = resolveDockGlassTint(
            colors = AmLightColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 1f,
            glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
        )
        assertTrue(
            "Light dock stays pure bright frosted pigment over dark covers (never black #1A1A1E)",
            lightOverDarkArt.luminance() > 0.90f && lightOverWhite.luminance() > 0.95f,
        )
        assertTrue(
            "Light dock deepens bright white frost opacity over dark artwork (${lightOverDarkArt.alpha} > ${lightOverWhite.alpha})",
            lightOverDarkArt.alpha > lightOverWhite.alpha,
        )

        val tintedLightOverDark = resolveDockGlassTint(
            colors = AmLightColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 1f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        assertTrue("Tinted light dock over dark stays bright frosted pigment", tintedLightOverDark.luminance() > 0.85f)
        assertTrue(
            "Tinted light dock has denser frost than Clear (${tintedLightOverDark.alpha} > ${lightOverDarkArt.alpha})",
            tintedLightOverDark.alpha > lightOverDarkArt.alpha,
        )

        val darkOverDark = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 1f,
        )
        val darkOverBrightCover = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
        )
        assertTrue(
            "Dark dock dims more strongly over bright backdrops (${darkOverBrightCover.alpha}) than over dark backdrops (${darkOverDark.alpha})",
            darkOverBrightCover.alpha > darkOverDark.alpha,
        )

        // Tinted (Balanced Haze) glass has denser pigment than Clear at every backdrop darkness.
        val tintedDarkOverBright = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        val clearDarkOverBright = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
        )
        assertTrue(
            "Tinted dark dock must dim more strongly than Clear (${tintedDarkOverBright.alpha} > ${clearDarkOverBright.alpha})",
            tintedDarkOverBright.alpha > clearDarkOverBright.alpha,
        )
    }

    @Test
    fun `AmDockBackdropScrollSignal tracks overlapping scroll sources and discrete settle epochs`() {
        val signal = AmDockBackdropScrollSignal()
        assertFalse(signal.isScrolling)
        assertEquals(0, signal.sampleTriggerEpoch)

        val listSource = "list"
        val nestedSource = "nested"

        signal.setSourceScrolling(listSource, true)
        assertTrue(signal.isScrolling)

        signal.setSourceScrolling(nestedSource, true)
        assertTrue(signal.isScrolling)

        // Ending one source keeps scrolling active until every source settles
        signal.setSourceScrolling(nestedSource, false)
        assertTrue(signal.isScrolling)

        signal.setSourceScrolling(listSource, false)
        assertFalse(signal.isScrolling)

        // Disposing an active source mid-fling never leaves isScrolling stuck true
        signal.setSourceScrolling(listSource, true)
        assertTrue(signal.isScrolling)
        signal.clearSource(listSource)
        assertFalse(signal.isScrolling)

        // Discrete triggers bump sampleTriggerEpoch monotonically
        signal.requestSettledSample()
        signal.requestSettledSample()
        assertEquals(2, signal.sampleTriggerEpoch)
    }

    @Test
    fun `dock press-release spring is critically damped and velocity tail never re-triggers optical lens`() {
        assertTrue(
            "Press release damping must be >= 0.95 (critically damped) so pressProgress decays monotonically without negative undershoot or delayed positive rebound",
            DOCK_PRESS_RELEASE_DAMPING >= 0.95f,
        )
        assertEquals(1.0f, DOCK_PRESS_RELEASE_DAMPING, 1e-4f)
        assertEquals(220f, DOCK_PRESS_RELEASE_STIFFNESS, 1e-4f)
        assertEquals(1.045f, DOCK_CONTAINER_PRESS_SCALE, 1e-4f)

        // While dragging actively, velocity contributes directly to optical intensity
        val activeDrag = computeDockLensOpticalIntensity(
            pressProgress = 0.2f,
            velocityTabsPerSec = 4.0f,
            distanceToTarget = 0.01f,
            isPointerActive = true,
        )
        assertTrue("Active drag velocity engages optical lens", activeDrag > 0.5f)

        // After finger release near destination tab, tiny spring tail oscillation velocity must NOT
        // re-ignite the optical glass lens once pressProgress has settled to 0.
        val settledTail = computeDockLensOpticalIntensity(
            pressProgress = 0f,
            velocityTabsPerSec = 0.30f,
            distanceToTarget = 0.02f,
            isPointerActive = false,
        )
        assertEquals(0f, settledTail, 1e-5f)

        // Even higher residual spring overshoot right at target (dist = 0) stays quiet
        val atTargetOvershoot = computeDockLensOpticalIntensity(
            pressProgress = 0f,
            velocityTabsPerSec = 2.0f,
            distanceToTarget = 0f,
            isPointerActive = false,
        )
        assertEquals(0f, atTargetOvershoot, 1e-5f)

        // Programmatic cross-tab glide far from target still engages optical lens smoothly
        val midCrossTabGlide = computeDockLensOpticalIntensity(
            pressProgress = 0f,
            velocityTabsPerSec = 3.5f,
            distanceToTarget = 0.5f,
            isPointerActive = false,
        )
        assertTrue("Mid-flight tab glide engages optical lens cleanly", midCrossTabGlide > 0.35f)
    }

    @Test
    fun `dock expanded and collapsed proportions match calibrated slimmed reference tokens`() {
        // Shared spacing tokens (instantiate AmSpacing directly to avoid Kyant Capsule Java-21 class init in JVM 17 unit tests)
        val spacing = AmSpacing()
        assertEquals(44.dp, spacing.miniPlayerHeight)
        assertEquals(54.dp, spacing.tabBarHeight)
        assertEquals(7.dp, spacing.bottomChromeGap)

        // Expanded & collapsed row height / uniform 7dp horizontal gap
        assertEquals(44f, DOCK_COMPACT_ROW_HEIGHT_DP, 1e-4f)
        assertEquals(spacing.miniPlayerHeight.value, DOCK_COMPACT_ROW_HEIGHT_DP, 1e-4f)
        assertEquals(7f, DOCK_HORIZONTAL_GAP_DP, 1e-4f)
        assertEquals(3f, DOCK_STACKED_EXTRA_HORIZONTAL_INSET_DP, 1e-4f)
        assertEquals(8f, DOCK_COMPACT_EXTRA_HORIZONTAL_INSET_DP, 1e-4f)

        // Expanded active pill inset (3.5dp H / 3.5dp V -> 47dp pill inside 54dp capsule)
        assertEquals(3.5f, DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP, 1e-4f)
        assertEquals(3.5f, DOCK_ACTIVE_PILL_VERTICAL_INSET_DP, 1e-4f)

        // Expanded tab icon + compact crisp Chinese label + proportionally balanced Search icon
        assertEquals(22f, DOCK_TAB_ICON_SIZE_DP, 1e-4f)
        assertEquals(2f, DOCK_TAB_ICON_LABEL_GAP_DP, 1e-4f)
        assertEquals(9f, DOCK_TAB_LABEL_FONT_SIZE_SP, 1e-4f)
        assertEquals(10.5f, DOCK_TAB_LABEL_LINE_HEIGHT_SP, 1e-4f)
        assertTrue("Chinese tab label must stay compact below 10sp", DOCK_TAB_LABEL_FONT_SIZE_SP < 10f)

        // Collapsed active icon & Search icon sizes
        assertEquals(21.5f, DOCK_COLLAPSED_ACTIVE_ICON_SIZE_DP, 1e-4f)
        assertEquals(21f, DOCK_SEARCH_ICON_EXPANDED_SIZE_DP, 1e-4f)
        assertEquals(20f, DOCK_SEARCH_ICON_COLLAPSED_SIZE_DP, 1e-4f)
    }

    @Test
    fun `dock capsule tint, resting mask, edge gradient scrim, and theme-locked foreground morph smoothly`() {
        val samples = listOf(0f, 0.25f, 0.50f, 0.75f, 1.0f)
        val capsuleTints = samples.map { d ->
            resolveDockGlassTint(
                colors = AmLightColors,
                engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
                isMiniPlayer = false,
                palette = null,
                backdropDarkness = d,
            )
        }
        val maskAlphas = samples.map { d ->
            resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 0f, backdropDarkness = d)
                .liveFillAlpha
        }
        val scrimLumas = samples.map { d ->
            resolveBottomDockEdgeScrimTokens(isDark = false, canvasColor = Color.White, backdropDarkness = d)
                .stop3Color.luminance()
        }
        for (i in 0 until samples.lastIndex) {
            assertTrue("Light capsule frost alpha increases monotonically over darker covers", capsuleTints[i + 1].alpha >= capsuleTints[i].alpha)
            assertTrue("Light capsule stays bright white pigment across every step", capsuleTints[i].luminance() > 0.90f)
            assertTrue("Resting mask alpha deepens monotonically in lockstep", maskAlphas[i + 1] >= maskAlphas[i])
            assertTrue("Edge scrim luminance transitions monotonically in lockstep", scrimLumas[i + 1] <= scrimLumas[i])
        }

        // Light mode foreground ink NEVER inverts to white over dark covers: primary stays #000000,
        // while secondary subtitle gently deepens from #6C6C6C (white) toward #3A3533 (dark cover).
        val fgBright = resolveDockAdaptiveForegroundTokens(
            isDarkTheme = false,
            defaultPrimary = Color(0xFF000000),
            defaultSecondary = Color(0xFF3C3C43),
            backdropDarkness = 0f,
        )
        val fgDark = resolveDockAdaptiveForegroundTokens(
            isDarkTheme = false,
            defaultPrimary = Color(0xFF000000),
            defaultSecondary = Color(0xFF3C3C43),
            backdropDarkness = 1f,
        )
        assertEquals("Light mode primary ink stays pure black over white", Color(0xFF000000), fgBright.primaryInk)
        assertEquals("Light mode primary ink never inverts to white over dark covers", Color(0xFF000000), fgDark.primaryInk)
        assertEquals("Light mode secondary ink matches #6C6C6C over white", Color(0xFF6C6C6C), fgBright.secondaryInk)
        assertTrue(
            "Light mode secondary ink deepens (stays dark, never white) over dark covers",
            fgDark.secondaryInk.luminance() < fgBright.secondaryInk.luminance() && fgDark.secondaryInk.luminance() < 0.08f,
        )
        assertTrue(
            "Light mode placeholder ink deepens over dark covers without inverting",
            fgDark.placeholderInk.luminance() < fgBright.placeholderInk.luminance(),
        )

        // Unselected tab item (selectionWeight = 0f) must match MiniPlayer & Search button ink
        // identically at every intermediate backdropDarkness step (0f..1f), with zero lag.
        val brandRed = Color(0xFFFA243C)
        for (d in samples) {
            val fg = resolveDockAdaptiveForegroundTokens(
                isDarkTheme = false,
                defaultPrimary = Color(0xFF000000),
                defaultSecondary = Color(0xFF3C3C43),
                backdropDarkness = d,
            )
            val unselectedTabInk = resolveTabItemForegroundColor(
                unselectedInk = fg.primaryInk,
                selectedInk = brandRed,
                selectionWeight = 0f,
            )
            val selectedTabInk = resolveTabItemForegroundColor(
                unselectedInk = fg.primaryInk,
                selectedInk = brandRed,
                selectionWeight = 1f,
            )
            assertEquals("Unselected tab ink must match MiniPlayer/Search ink at darkness=$d", fg.primaryInk, unselectedTabInk)
            assertEquals("Selected tab ink must stay brand red at darkness=$d", brandRed, selectedTabInk)
        }

        // Dark/OLED theme over bright backdrop (0f) must keep bright white ink identically.
        val darkThemeOverBright = resolveDockAdaptiveForegroundTokens(
            isDarkTheme = true,
            defaultPrimary = Color(0xFFF7F7FA),
            defaultSecondary = Color(0xFFEBEBF5),
            backdropDarkness = 0f,
        )
        val darkThemeOverDark = resolveDockAdaptiveForegroundTokens(
            isDarkTheme = true,
            defaultPrimary = Color(0xFFF7F7FA),
            defaultSecondary = Color(0xFFEBEBF5),
            backdropDarkness = 1f,
        )
        assertEquals(darkThemeOverDark, darkThemeOverBright)
        assertTrue("Dark theme over bright backdrop keeps bright white ink", darkThemeOverBright.primaryInk.luminance() > 0.85f)
    }

    @Test
    fun `resolveDockTextProbeRegions focuses on adaptive bottom-bar text and excludes rims, gaps, and artwork`() {
        fun weightAt(regions: List<BackdropSampleRegion>, u: Float, v: Float): Float =
            regions.filter { it.contains(u, v) }.sumOf { it.weight.toDouble() }.toFloat()

        // 1. Expanded Home: unselected Library label (u=0.61, v=0.72) outweighs selected red Home (u=0.22, v=0.72);
        //    top/bottom rims and 7dp inter-capsule gap (u=0.83) have zero weight.
        val homeExpanded = resolveDockTextProbeRegions(selectedTab = AmTabDestination.LISTEN_NOW)
        assertEquals(0f, weightAt(homeExpanded, u = 0.61f, v = 0.05f), 1e-5f)
        assertEquals(0f, weightAt(homeExpanded, u = 0.61f, v = 0.95f), 1e-5f)
        assertEquals(0f, weightAt(homeExpanded, u = 0.83f, v = 0.50f), 1e-5f)
        assertTrue(
            "Unselected Library label must carry strictly higher weight than selected red Home tab",
            weightAt(homeExpanded, u = 0.61f, v = 0.72f) > weightAt(homeExpanded, u = 0.22f, v = 0.72f) * 5f,
        )
        assertTrue(
            "Unselected label band must outweigh icon-only band",
            weightAt(homeExpanded, u = 0.61f, v = 0.72f) > weightAt(homeExpanded, u = 0.61f, v = 0.35f),
        )
        assertTrue("Search icon center carries positive weight", weightAt(homeExpanded, u = 0.91f, v = 0.50f) > 0.5f)

        // 2. Expanded Library: symmetric — unselected Home label outweighs selected red Library tab
        val libraryExpanded = resolveDockTextProbeRegions(selectedTab = AmTabDestination.LIBRARY)
        assertTrue(
            "Unselected Home label must outweigh selected red Library tab",
            weightAt(libraryExpanded, u = 0.22f, v = 0.72f) > weightAt(libraryExpanded, u = 0.61f, v = 0.72f) * 5f,
        )

        // 3. Compact inline mode: prioritizes MiniPlayer title/artist text [0.30..0.58], excludes opaque
        //    artwork thumbnail (u=0.22), left red circle (u=0.08), and gaps (u=0.16, 0.84).
        val compact = resolveDockTextProbeRegions(
            selectedTab = AmTabDestination.LISTEN_NOW,
            isCompactInline = true,
        )
        assertEquals(0f, weightAt(compact, u = 0.08f, v = 0.50f), 1e-5f)
        assertEquals(0f, weightAt(compact, u = 0.22f, v = 0.50f), 1e-5f)
        assertEquals(0f, weightAt(compact, u = 0.84f, v = 0.50f), 1e-5f)
        assertTrue(
            "MiniPlayer primary text strip must outweigh trailing play and search zones",
            weightAt(compact, u = 0.44f, v = 0.50f) > weightAt(compact, u = 0.70f, v = 0.50f),
        )
        assertTrue(
            "MiniPlayer primary text strip must outweigh search circle",
            weightAt(compact, u = 0.44f, v = 0.50f) > weightAt(compact, u = 0.91f, v = 0.50f),
        )

        // 4. Search modes (Browse, Active, IME open)
        val searchBrowse = resolveDockTextProbeRegions(
            selectedTab = AmTabDestination.SEARCH,
            isSearchMode = true,
            isSearchActive = false,
            isSearchImeOpen = false,
        )
        assertTrue(weightAt(searchBrowse, u = 0.50f, v = 0.50f) >= 3.0f)
        assertTrue(weightAt(searchBrowse, u = 0.09f, v = 0.50f) > 0f)

        val searchIme = resolveDockTextProbeRegions(
            selectedTab = AmTabDestination.SEARCH,
            isSearchMode = true,
            isSearchActive = true,
            isSearchImeOpen = true,
        )
        assertTrue(weightAt(searchIme, u = 0.40f, v = 0.50f) >= 3.0f)
        assertTrue(weightAt(searchIme, u = 0.91f, v = 0.50f) > 0f)
    }

    @Test
    fun `resolveDockProbeSurfaceVeil calibrates Light and Dark optical veils for real-world legibility`() {
        val lightVeil = resolveDockProbeSurfaceVeil(isDarkSurface = false)
        val darkVeil = resolveDockProbeSurfaceVeil(isDarkSurface = true)

        assertTrue("Light veil uses bright pigment", lightVeil.overBright.luminance() > 0.80f)
        assertTrue("Dark veil uses dark pigment", darkVeil.overBright.luminance() < 0.05f)
        assertTrue("Dark veil alpha stays strictly stronger than Light optical wash", darkVeil.overBright.alpha > lightVeil.overBright.alpha)

        // End-to-end check: crimson red album backdrop flips to DARK (white ink) in Light mode,
        // while pure white and vivid teal stay LIGHT (dark ink) in both Light & Dark modes.
        val crimson = Color(180, 71, 59)
        assertTrue(
            "Crimson album backdrop must flip to white ink under Light dock veil",
            analyzeSolidBackdropColor(crimson, surfaceVeil = lightVeil)!!.effectiveBrightness <= 0.46f,
        )
        assertTrue(
            "Pure white backdrop must flip to dark ink under Dark dock veil",
            analyzeSolidBackdropColor(Color.White, surfaceVeil = darkVeil)!!.effectiveBrightness >= 0.55f,
        )

        // End-to-end compact dock check: white strip behind MiniPlayer text wins over dark sides
        val w = 24
        val h = 8
        val pixels = IntArray(w * h) { idx ->
            val u = (idx % w + 0.5f) / w
            if (u in 0.30f..0.58f) 0xFFF6F6F6.toInt() else 0xFF18181C.toInt()
        }
        val compactRegions = resolveDockTextProbeRegions(
            selectedTab = AmTabDestination.LISTEN_NOW,
            isCompactInline = true,
        )
        val sample = analyzeBackdropPixels(pixels, w, h, compactRegions, lightVeil)!!
        assertTrue(
            "Compact dock must prioritize bright pixels behind MiniPlayer text (${sample.effectiveBrightness})",
            sample.effectiveBrightness >= 0.55f,
        )
    }

    @Test
    fun `dock press and click glass lens activation state machine engages on down, pulses brief taps, and keeps rest at zero`() {
        // Expanded dock engages refractive lens immediately on finger down; collapsed circles do not
        assertTrue(
            shouldEngageDockLensOnPointerDown(
                startedMinimized = false,
                startedSearchCollapsed = false,
            ),
        )
        assertFalse(
            shouldEngageDockLensOnPointerDown(
                startedMinimized = true,
                startedSearchCollapsed = false,
            ),
        )
        assertFalse(
            shouldEngageDockLensOnPointerDown(
                startedMinimized = false,
                startedSearchCollapsed = true,
            ),
        )

        // Short clean taps on expanded dock pulse up to full crystal-glass engagement before release
        assertTrue(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = 0.05f,
            ),
        )
        assertTrue(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = 0.50f,
            ),
        )
        assertTrue(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = Float.NaN,
            ),
        )

        // Already-engaged long press, horizontal drag, cancelled gesture, or collapsed states skip pulse
        assertFalse(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = DOCK_TAP_LENS_PULSE_THRESHOLD,
            ),
        )
        assertFalse(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = true,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = 0.20f,
            ),
        )
        assertFalse(
            shouldPulseDockTapLens(
                releasedCleanly = false,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = false,
                currentEngageProgress = 0.10f,
            ),
        )
        assertFalse(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = true,
                startedSearchCollapsed = false,
                currentEngageProgress = 0f,
            ),
        )
        assertFalse(
            shouldPulseDockTapLens(
                releasedCleanly = true,
                hasDragged = false,
                startedMinimized = false,
                startedSearchCollapsed = true,
                currentEngageProgress = 0f,
            ),
        )

        // Short-tap peak intensity reaches full 1.0 active optical lens weight & backdrop alpha
        val peakIntensity = computeDockLensOpticalIntensity(
            pressProgress = DOCK_TAP_LENS_PULSE_PEAK,
            velocityTabsPerSec = 0f,
            distanceToTarget = 0f,
            isPointerActive = false,
        )
        val peakWeight = computeSlidingLensActiveWeight(
            liquidIntensity = peakIntensity,
            gateRestingLens = true,
        )
        assertEquals(1f, peakWeight, 1e-5f)
        assertEquals(1f, computeSlidingLensBackdropAlpha(peakWeight), 1e-5f)

        // Slow-motion scaling for short-tap pulse duration stays bounded and monotonic
        val normalMs = computeDockTapPulseDurationMs(slowMotionFactor = 1.0f)
        val halfSpeedMs = computeDockTapPulseDurationMs(slowMotionFactor = 0.5f)
        val quarterSpeedMs = computeDockTapPulseDurationMs(slowMotionFactor = 0.25f)
        assertEquals(DOCK_TAP_LENS_PULSE_DURATION_MS, normalMs)
        assertEquals(DOCK_TAP_LENS_PULSE_DURATION_MS * 2, halfSpeedMs)
        assertEquals(DOCK_TAP_LENS_PULSE_DURATION_MS * 4, quarterSpeedMs)
        assertEquals(DOCK_TAP_LENS_PULSE_DURATION_MS, computeDockTapPulseDurationMs(Float.NaN))
        assertTrue(computeDockTapPulseDurationMs(0.01f) in 25..450)
    }

    @Test
    fun `shouldDispatchPrimaryTabSelection always fires on expanded active taps and avoids double-firing on minimized expand`() {
        // Expanded dock: ALWAYS fires onSelectTab for both switching and re-tapping active tab
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LISTEN_NOW,
                selectedTab = AmTabDestination.LISTEN_NOW,
                startedMinimized = false,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LIBRARY,
                selectedTab = AmTabDestination.LIBRARY,
                startedMinimized = false,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LIBRARY,
                selectedTab = AmTabDestination.LISTEN_NOW,
                startedMinimized = false,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )

        // Minimized dock with expand callback: 1st tap / same-tab scrub release expands ONLY
        assertFalse(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LISTEN_NOW,
                selectedTab = AmTabDestination.LISTEN_NOW,
                startedMinimized = true,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )
        assertFalse(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LIBRARY,
                selectedTab = AmTabDestination.LIBRARY,
                startedMinimized = true,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )
        // Minimized dock scrubbed to a different tab DOES dispatch onSelectTab
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LIBRARY,
                selectedTab = AmTabDestination.LISTEN_NOW,
                startedMinimized = true,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = true,
            ),
        )
        // Minimized dock without expand callback preserves fallback dispatch
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LISTEN_NOW,
                selectedTab = AmTabDestination.LISTEN_NOW,
                startedMinimized = true,
                startedSearchCollapsed = false,
                hasExpandFromMinimizedCallback = false,
            ),
        )

        // Search-collapsed return circle always dispatches
        assertTrue(
            shouldDispatchPrimaryTabSelection(
                targetTab = AmTabDestination.LISTEN_NOW,
                selectedTab = AmTabDestination.SEARCH,
                startedMinimized = false,
                startedSearchCollapsed = true,
                hasExpandFromMinimizedCallback = true,
            ),
        )
    }

    @Test
    fun `AmDockBackdropScrollSignal exposes zero-GPU-readback transition preview delegates`() {
        val signal = AmDockBackdropScrollSignal()
        signal.snapshotParentBackdrop()
        signal.previewSolidBackdropColor(Color(180, 71, 59))
        signal.restoreParentBackdropPreview()
        signal.clearParentBackdropSnapshot()
        // Transition preview commands never mutate scroll state or force extra sampleTriggerEpoch bumps
        assertFalse(signal.isScrolling)
        assertEquals(0, signal.sampleTriggerEpoch)
    }

    private fun collectPaths(group: VectorGroup): List<VectorPath> {
        val result = mutableListOf<VectorPath>()
        for (i in 0 until group.size) {
            when (val node = group[i]) {
                is VectorPath -> result += node
                is VectorGroup -> result += collectPaths(node)
            }
        }
        return result
    }
}
