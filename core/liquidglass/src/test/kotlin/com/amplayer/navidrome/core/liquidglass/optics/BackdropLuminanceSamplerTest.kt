package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropLuminanceSamplerTest {

    private fun argb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun `analyzeBackdropPixels distinguishes pure white, text-on-white, mixed dark thumbnails, bright saturated art, and OLED black`() {
        assertNull(analyzeBackdropPixels(IntArray(0)))
        assertNull(analyzeBackdropPixels(IntArray(16) { argb(255, 255, 255, a = 0) }))

        val pureWhite = analyzeBackdropPixels(IntArray(96) { argb(255, 255, 255) })
        assertNotNull(pureWhite)
        assertTrue("Pure white must score near 0.95", pureWhite!!.effectiveBrightness > 0.93f)
        assertEquals(0f, pureWhite.meanSaturation, 1e-4f)

        // White page with ~15% black section header text ("音乐视频 >")
        val whiteWithTextPixels = IntArray(96) { idx ->
            if (idx % 7 == 0) argb(18, 18, 22) else argb(255, 255, 255)
        }
        val whiteWithText = analyzeBackdropPixels(whiteWithTextPixels)!!
        assertTrue(
            "White page with dark text stays brightly classified (> 0.85), got ${whiteWithText.effectiveBrightness}",
            whiteWithText.effectiveBrightness > 0.85f,
        )

        // Mixed dark MV thumbnails with white card gutters
        val mixedThumbPixels = IntArray(96) { idx ->
            when {
                idx < 58 -> argb(46, 46, 50) // dark MV card
                idx < 74 -> argb(150, 150, 155) // mid-gray card edge
                else -> argb(255, 255, 255) // white page gutter
            }
        }
        val mixedThumb = analyzeBackdropPixels(mixedThumbPixels)!!
        assertTrue(
            "Mixed dark thumbnails must fall below enterDarkThreshold (0.46), got ${mixedThumb.effectiveBrightness}",
            mixedThumb.effectiveBrightness <= BackdropLuminanceConfig.DEFAULT_ENTER_DARK_THRESHOLD,
        )

        // Inverse: mostly white page with a dark corner (23% dark) must remain clearly LIGHT
        val mostlyWhitePixels = IntArray(96) { idx ->
            when {
                idx < 58 -> argb(255, 255, 255)
                idx < 74 -> argb(150, 150, 155)
                else -> argb(46, 46, 50)
            }
        }
        val mostlyWhite = analyzeBackdropPixels(mostlyWhitePixels)!!
        assertTrue(
            "Mostly white background with 23% dark edge must stay above enterLightThreshold (0.55), got ${mostlyWhite.effectiveBrightness}",
            mostlyWhite.effectiveBrightness >= BackdropLuminanceConfig.DEFAULT_ENTER_LIGHT_THRESHOLD,
        )

        // Bright vivid saturated covers (cyan/teal, bright orange) have far higher WCAG contrast
        // with dark ink than white ink and must NOT be penalized into DARK_BACKDROP.
        val vividTeal = analyzeBackdropPixels(IntArray(96) { argb(24, 210, 200) })!!
        val brightOrange = analyzeBackdropPixels(IntArray(96) { argb(235, 150, 50) })!!
        assertTrue("Vivid teal has high saturation", vividTeal.meanSaturation > 0.65f)
        assertTrue(
            "Vivid teal must prefer dark ink (>= 0.70), got ${vividTeal.effectiveBrightness}",
            vividTeal.effectiveBrightness >= 0.70f,
        )
        assertTrue(
            "Bright orange must prefer dark ink (>= 0.68), got ${brightOrange.effectiveBrightness}",
            brightOrange.effectiveBrightness >= 0.68f,
        )

        val oledBlack = analyzeBackdropPixels(IntArray(96) { argb(6, 6, 8) })!!
        assertTrue("OLED black scores near 0.05", oledBlack.effectiveBrightness < 0.08f)
    }

    @Test
    fun `classifyBackdropTone enforces symmetric Schmitt-trigger hysteresis deadband without flicker`() {
        val cfg = BackdropLuminanceConfig.Default
        assertEquals(0.46f, cfg.enterDarkThreshold, 1e-4f)
        assertEquals(0.55f, cfg.enterLightThreshold, 1e-4f)

        // Starting LIGHT_BACKDROP: stays LIGHT throughout deadband (0.47..0.54), flips at <= 0.46
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.90f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.54f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.47f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.46f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.20f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))

        // Starting DARK_BACKDROP: stays DARK throughout deadband (0.46..0.54), flips at >= 0.55
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.15f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.47f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.54f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.55f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.95f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))

        // Non-finite brightness guards preserve current tone
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(Float.NaN, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(Float.POSITIVE_INFINITY, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
    }

    @Test
    fun `BackdropLuminanceHysteresis filters single-frame spikes and prevents boundary oscillation`() {
        val tracker = BackdropLuminanceHysteresis(
            initialTone = AdaptiveBackdropTone.LIGHT_BACKDROP,
            initialBrightness = 0.94f,
        )

        // Single-frame dark glitch while scrolling fast over thin divider does not flip tone
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.updateBrightness(0.35f))
        assertTrue("EMA retains smoothed brightness above dark threshold after 1 spike", tracker.smoothedBrightness > 0.60f)

        // Sustained dark thumbnails flip cleanly to DARK_BACKDROP
        repeat(4) { tracker.updateBrightness(0.28f) }
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.tone)

        // Oscillating inside deadband [0.47, 0.54] never flickers
        val deadbandSamples = listOf(0.47f, 0.54f, 0.48f, 0.53f, 0.49f, 0.52f)
        deadbandSamples.forEach { b ->
            assertEquals(
                "Deadband oscillation must stay locked in DARK_BACKDROP at $b",
                AdaptiveBackdropTone.DARK_BACKDROP,
                tracker.updateBrightness(b),
            )
        }

        // Sustained scroll back to white canvas flips cleanly to LIGHT_BACKDROP
        repeat(5) { tracker.updateBrightness(0.92f) }
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.tone)
        assertTrue(tracker.smoothedBrightness > 0.80f)
    }

    @Test
    fun `BackdropLuminanceHysteresis updateSettled responds accurately on a single settled sample while keeping hysteresis`() {
        val tracker = BackdropLuminanceHysteresis(
            initialTone = AdaptiveBackdropTone.LIGHT_BACKDROP,
            initialBrightness = 0.94f,
        )

        // Single settled sample after scrolling onto dark artwork flips immediately without needing polling
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.updateSettledBrightness(0.26f))
        assertEquals(0.26f, tracker.smoothedBrightness, 1e-4f)

        // Settled mid-gray inside Schmitt deadband [0.46, 0.55] stays locked in DARK_BACKDROP
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.updateSettledBrightness(0.51f))
        assertEquals(0.51f, tracker.smoothedBrightness, 1e-4f)

        // Single settled sample after scrolling back to bright white canvas flips immediately to LIGHT_BACKDROP
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.updateSettledBrightness(0.91f))
        assertEquals(0.91f, tracker.smoothedBrightness, 1e-4f)

        // Non-finite settled brightness is ignored
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.updateSettledBrightness(Float.NaN))
        assertEquals(0.91f, tracker.smoothedBrightness, 1e-4f)
    }

    @Test
    fun `BackdropSamplingGate never samples while scrolling or sitting static and takes one sample after scroll settles`() {
        val gate = BackdropSamplingGate()
        val cfg = BackdropLuminanceConfig.Default

        // Before layout bounds are valid, stays Idle without wasting work
        val beforeBounds = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = "home",
            hasValidBounds = false,
            hasOverride = false,
            config = cfg,
        )
        assertFalse(beforeBounds.shouldSample)

        // Once valid bounds arrive, schedules one INITIAL_SETTLE sample
        val initial = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = "home",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(initial.shouldSample)
        assertEquals(BackdropSampleTriggerReason.INITIAL_SETTLE, initial.reason)
        assertEquals(cfg.scrollSettleDelayMs, initial.settleDelayMs)
        gate.onSampleCompleted()

        // Sitting completely static triggers ZERO samples
        repeat(5) {
            val idle = gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0f,
                isDarkTheme = false,
                sampleTriggerKey = "home",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            )
            assertFalse("Static screen must not re-sample", idle.shouldSample)
        }

        // Active scrolling triggers ZERO samples across any number of scroll frames
        repeat(10) {
            val whileScrolling = gate.evaluate(
                isScrolling = true,
                sheetExpandProgress = 0f,
                isDarkTheme = false,
                sampleTriggerKey = "home",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            )
            assertFalse("Must never sample while scrolling", whileScrolling.shouldSample)
        }

        // Scroll stops -> schedules ONE SCROLL_SETTLE sample
        val afterScroll = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = "home",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(afterScroll.shouldSample)
        assertEquals(BackdropSampleTriggerReason.SCROLL_SETTLE, afterScroll.reason)
        assertEquals(cfg.scrollSettleDelayMs, afterScroll.settleDelayMs)

        // If user starts scrolling again before that settle delay finishes (no onSampleCompleted),
        // sampling is suppressed again and re-armed when scrolling stops.
        assertFalse(
            gate.evaluate(
                isScrolling = true,
                sheetExpandProgress = 0f,
                isDarkTheme = false,
                sampleTriggerKey = "home",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            ).shouldSample,
        )
        val afterSecondScroll = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = "home",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(afterSecondScroll.shouldSample)
        assertEquals(BackdropSampleTriggerReason.SCROLL_SETTLE, afterSecondScroll.reason)
        gate.onSampleCompleted()

        // After completion, remains strictly idle again
        assertFalse(
            gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0f,
                isDarkTheme = false,
                sampleTriggerKey = "home",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            ).shouldSample,
        )
    }

    @Test
    fun `zoom and late artwork events coalesce into one stationary sample after handoff`() {
        val gate = BackdropSamplingGate()
        fun evaluate(inFlight: Boolean, epoch: Int) = gate.evaluate(
            isScrolling = inFlight,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = epoch,
            hasValidBounds = true,
            hasOverride = false,
        )

        assertTrue(evaluate(false, 0).shouldSample)
        gate.onSampleCompleted()
        assertFalse(evaluate(true, 1).shouldSample)
        assertFalse(evaluate(true, 2).shouldSample)
        assertEquals(BackdropSampleTriggerReason.DISCRETE_CHANGE, evaluate(false, 2).reason)
        gate.onSampleCompleted()
        assertFalse(evaluate(false, 2).shouldSample)

        // The artwork may also arrive after the album has settled, without any user scroll.
        assertEquals(BackdropSampleTriggerReason.DISCRETE_CHANGE, evaluate(false, 3).reason)
    }

    @Test
    fun `BackdropSamplingGate handles discrete route, theme, sheet close, and override triggers cleanly`() {
        val gate = BackdropSamplingGate()
        val cfg = BackdropLuminanceConfig.Default

        // Complete initial sample
        assertTrue(
            gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0f,
                isDarkTheme = false,
                sampleTriggerKey = "tab_home",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            ).shouldSample,
        )
        gate.onSampleCompleted()

        // Discrete route/tab change triggers ONE DISCRETE_CHANGE sample with transition settle delay
        val routeChange = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = false,
            sampleTriggerKey = "tab_library",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(routeChange.shouldSample)
        assertEquals(BackdropSampleTriggerReason.DISCRETE_CHANGE, routeChange.reason)
        assertEquals(cfg.discreteTriggerSettleDelayMs, routeChange.settleDelayMs)
        gate.onSampleCompleted()

        // Theme switch triggers ONE DISCRETE_CHANGE sample
        val themeChange = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = true,
            sampleTriggerKey = "tab_library",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(themeChange.shouldSample)
        assertEquals(BackdropSampleTriggerReason.DISCRETE_CHANGE, themeChange.reason)
        gate.onSampleCompleted()

        // Opening player sheet suppresses sampling; partial closing (0.15f) keeps waiting until settled closed
        assertFalse(
            gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0.85f,
                isDarkTheme = true,
                sampleTriggerKey = "tab_library",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            ).shouldSample,
        )
        assertFalse(
            gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0.15f,
                isDarkTheme = true,
                sampleTriggerKey = "tab_library",
                hasValidBounds = true,
                hasOverride = false,
                config = cfg,
            ).shouldSample,
        )

        // Sheet settles closed (<= 0.02f) -> ONE SHEET_CLOSED sample
        val sheetClosed = gate.evaluate(
            isScrolling = false,
            sheetExpandProgress = 0f,
            isDarkTheme = true,
            sampleTriggerKey = "tab_library",
            hasValidBounds = true,
            hasOverride = false,
            config = cfg,
        )
        assertTrue(sheetClosed.shouldSample)
        assertEquals(BackdropSampleTriggerReason.SHEET_CLOSED, sheetClosed.reason)
        gate.onSampleCompleted()

        // Override suppresses all sampling even when discrete key changes
        assertFalse(
            gate.evaluate(
                isScrolling = false,
                sheetExpandProgress = 0f,
                isDarkTheme = true,
                sampleTriggerKey = "tab_search",
                hasValidBounds = true,
                hasOverride = true,
                config = cfg,
            ).shouldSample,
        )
    }

    @Test
    fun `unified backdrop transition duration and cubic easing are smooth, monotonic, and unhurried`() {
        val cfg = BackdropLuminanceConfig.Default
        assertTrue(
            "Transition duration should be natural and unhurried (650..850ms), got ${cfg.transitionDurationMs}",
            cfg.transitionDurationMs in 650..850,
        )

        assertEquals(0f, AdaptiveBackdropTransitionEasing.transform(0f), 1e-4f)
        assertEquals(1f, AdaptiveBackdropTransitionEasing.transform(1f), 1e-4f)

        // Gentle initial ease-in (no abrupt jump in the first 20% of the transition)
        val earlyProgress = AdaptiveBackdropTransitionEasing.transform(0.20f)
        assertTrue("Early progress must start gently (< 0.25), got $earlyProgress", earlyProgress in 0.05f..0.25f)

        // Monotonic progression across the entire curve
        var prev = -0.01f
        for (i in 0..20) {
            val t = i / 20f
            val y = AdaptiveBackdropTransitionEasing.transform(t)
            assertTrue("Easing must be monotonically non-decreasing at t=$t: $y < $prev", y >= prev - 1e-5f)
            prev = y
        }
    }

    @Test
    fun `computePixelCopyProbeRect clears stacked MiniPlayer using outer dock top instead of self-sampling`() {
        val barRowWindowRect = androidx.compose.ui.geometry.Rect(
            left = 0f,
            top = 2100f,
            right = 1080f,
            bottom = 2262f,
        )
        // Expanded dock with stacked MiniPlayer starts at y=1947px (153px above TabBar row)
        val expandedProbe = computePixelCopyProbeRect(
            windowRect = barRowWindowRect,
            outerWindowTopPx = 1947f,
            probeBandHeightPx = 42f,
        )
        assertNotNull(expandedProbe)
        assertEquals(1945f, expandedProbe!!.bottom, 0.5f)
        assertEquals(1903f, expandedProbe.top, 0.5f)

        // Compact dock without stacked MiniPlayer (outerWindowTopPx == NaN) probes directly above bar row
        val compactProbe = computePixelCopyProbeRect(
            windowRect = barRowWindowRect,
            outerWindowTopPx = Float.NaN,
            probeBandHeightPx = 42f,
        )
        assertNotNull(compactProbe)
        assertEquals(2098f, compactProbe!!.bottom, 0.5f)
        assertEquals(2056f, compactProbe.top, 0.5f)
    }

    @Test
    fun `contentRichness distinguishes flat solid canvases from rich artwork and sanitizeProgressiveAlpha clamps safely`() {
        val flatWhite = analyzeBackdropPixels(IntArray(64) { 0xFFFFFFFF.toInt() })!!
        val flatBlack = analyzeBackdropPixels(IntArray(64) { 0xFF0A0A0E.toInt() })!!
        val richCover = analyzeBackdropPixels(
            IntArray(64) { idx ->
                if (idx % 2 == 0) 0xFF281850.toInt() else 0xFFE86A42.toInt()
            },
        )!!
        assertEquals(0f, flatWhite.contentRichness, 1e-4f)
        assertTrue("Flat dark canvas has near-zero richness", flatBlack.contentRichness <= 0.05f)
        assertTrue(
            "High-contrast colorful artwork must produce high contentRichness (${richCover.contentRichness})",
            richCover.contentRichness >= 0.65f,
        )

        assertEquals(0f, sanitizeProgressiveAlpha(Float.NaN), 1e-5f)
        assertEquals(0f, sanitizeProgressiveAlpha(-0.4f), 1e-5f)
        assertEquals(0.5f, sanitizeProgressiveAlpha(0.5f), 1e-5f)
        assertEquals(1f, sanitizeProgressiveAlpha(1.8f), 1e-5f)

        // Unified transition duration: DISCRETE_CHANGE, SHEET_CLOSED, SCROLL_SETTLE, and transition
        // previews all share the smooth 760ms glide; only INITIAL_SETTLE uses the fast 160ms settle.
        val cfg = BackdropLuminanceConfig.Default
        assertTrue("Discrete settle delay (${cfg.discreteTriggerSettleDelayMs}ms) must be <= 40ms", cfg.discreteTriggerSettleDelayMs <= 40L)
        assertEquals(cfg.transitionDurationMs, resolveBackdropTransitionDurationMs(BackdropSampleTriggerReason.SCROLL_SETTLE, cfg))
        assertEquals(cfg.transitionDurationMs, resolveBackdropTransitionDurationMs(BackdropSampleTriggerReason.DISCRETE_CHANGE, cfg))
        assertEquals(cfg.transitionDurationMs, resolveBackdropTransitionDurationMs(BackdropSampleTriggerReason.SHEET_CLOSED, cfg))
        assertEquals(cfg.transitionDurationMs, resolveBackdropTransitionDurationMs(null, cfg))
        assertEquals(cfg.discreteTransitionDurationMs, resolveBackdropTransitionDurationMs(BackdropSampleTriggerReason.INITIAL_SETTLE, cfg))

        // Adaptive progressive top scrim smoothly shifts light mist <-> dark mist
        val lightBase = androidx.compose.ui.graphics.Color(0xFFFFFFFF)
        val topLight = resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = 0f)
        val topDark = resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = 1f)
        assertTrue("Top scrim over bright content must stay bright", topLight.red > 0.90f && topLight.green > 0.90f)
        assertTrue("Top scrim over dark content must shift dark", topDark.red < 0.30f && topDark.green < 0.30f)
        assertEquals(lightBase, resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = null))
    }

    @Test
    fun `2D ROI sampling prioritizes bottom-bar text regions over dark rims, bright gaps, and non-inverting sides`() {
        val w = 24
        val h = 8
        val textCenterRoi = listOf(
            BackdropSampleRegion(left = 0.30f, top = 0.18f, right = 0.58f, bottom = 0.82f, weight = 4.0f),
            BackdropSampleRegion(left = 0.58f, top = 0.20f, right = 0.81f, bottom = 0.80f, weight = 1.5f),
            BackdropSampleRegion(left = 0.87f, top = 0.26f, right = 0.96f, bottom = 0.74f, weight = 0.8f),
        )

        // Scenario A (mirrors Samsung P1 white-text-on-light-gap):
        // Dark outer sides & top/bottom rims, bright white behind MiniPlayer text [0.30..0.58].
        val whiteBehindText = IntArray(w * h) { idx ->
            val u = (idx % w + 0.5f) / w
            val v = (idx / w + 0.5f) / h
            if (u in 0.30f..0.60f && v in 0.15f..0.85f) argb(245, 245, 245) else argb(24, 24, 28)
        }
        val sampleA = analyzeBackdropPixels(whiteBehindText, w, h, textCenterRoi)!!
        assertTrue(
            "Bright pixels behind text must classify LIGHT (>= 0.55) despite dark outer sides, got ${sampleA.effectiveBrightness}",
            sampleA.effectiveBrightness >= BackdropLuminanceConfig.DEFAULT_ENTER_LIGHT_THRESHOLD,
        )

        // Scenario B (mirrors Samsung P1 dark-text-on-dark-cover):
        // Dark cover directly behind MiniPlayer text [0.30..0.70], bright white on right & outer rims.
        val darkBehindText = IntArray(w * h) { idx ->
            val u = (idx % w + 0.5f) / w
            val v = (idx / w + 0.5f) / h
            if (u in 0.28f..0.72f && v in 0.15f..0.85f) argb(90, 90, 88) else argb(252, 252, 252)
        }
        val sampleB = analyzeBackdropPixels(darkBehindText, w, h, textCenterRoi)!!
        assertTrue(
            "Dark cover behind text must classify DARK (<= 0.46) despite white right edge, got ${sampleB.effectiveBrightness}",
            sampleB.effectiveBrightness <= BackdropLuminanceConfig.DEFAULT_ENTER_DARK_THRESHOLD,
        )

        // Empty/out-of-bounds region cleanly falls back to uniform sampling rather than returning null
        val outOfBoundsRoi = listOf(BackdropSampleRegion(1.5f, 1.5f, 2.0f, 2.0f, 1.0f))
        assertNotNull(analyzeBackdropPixels(whiteBehindText, w, h, outOfBoundsRoi))
    }

    @Test
    fun `veil-composited WCAG analysis accounts for Dark and Light glass tint veils and matches analyzeSolidBackdropColor`() {
        val lightVeil = BackdropSurfaceVeil(
            overBright = Color(0xFFF3F3F7).copy(alpha = 0.05f),
            overDark = Color(0xFFEAEAF0).copy(alpha = 0.03f),
        )
        val darkVeil = BackdropSurfaceVeil(
            overBright = Color(0xFF121216).copy(alpha = 0.24f),
            overDark = Color(0xFF1A1A1E).copy(alpha = 0.16f),
        )

        // Deep crimson red (ONIMUSHA album backdrop) stays DARK in both Light and Dark themes
        val crimsonRed = Color(180, 71, 59)
        val redLight = analyzeSolidBackdropColor(crimsonRed, surfaceVeil = lightVeil)!!
        val redDark = analyzeSolidBackdropColor(crimsonRed, surfaceVeil = darkVeil)!!
        assertTrue("Crimson album backdrop must flip to white ink in Light mode (${redLight.effectiveBrightness})", redLight.effectiveBrightness <= 0.46f)
        assertTrue("Crimson album backdrop must stay white ink in Dark mode (${redDark.effectiveBrightness})", redDark.effectiveBrightness <= 0.46f)

        // Mid-gray (#78787C): Dark glass keeps it dark enough that white ink beats dark ink;
        // Light glass lifts it slightly so dark ink wins cleanly.
        val midGray = Color(120, 120, 124)
        val midOnDark = analyzeSolidBackdropColor(midGray, surfaceVeil = darkVeil)!!
        val midOnLight = analyzeSolidBackdropColor(midGray, surfaceVeil = lightVeil)!!
        assertTrue("Mid-gray under dark glass must keep white ink (${midOnDark.effectiveBrightness})", midOnDark.effectiveBrightness <= 0.46f)
        assertTrue("Mid-gray under light glass must prefer dark ink (${midOnLight.effectiveBrightness})", midOnLight.effectiveBrightness >= 0.55f)

        // Pure white flips to dark ink even under dark glass
        val whiteOnDark = analyzeSolidBackdropColor(Color.White, surfaceVeil = darkVeil)!!
        assertTrue("Pure white under dark glass must flip to dark ink (${whiteOnDark.effectiveBrightness})", whiteOnDark.effectiveBrightness >= 0.55f)

        // Exact 100% parity between analyzeSolidBackdropColor and 24x8 uniform analyzeBackdropPixels
        val solidGrid = IntArray(24 * 8) { argb(180, 71, 59) }
        val fromGrid = analyzeBackdropPixels(solidGrid, 24, 8, emptyList(), lightVeil)!!
        assertEquals(fromGrid.effectiveBrightness, redLight.effectiveBrightness, 1e-4f)
        assertEquals(fromGrid.meanLuma, redLight.meanLuma, 1e-4f)

        // Exact 0-ULP bit parity between scalar analyzeSolidBackdropColor and 1x1 analyzeBackdropPixels
        // across low-alpha rejection, piecewise-linear darks (<= 0.04045), midtones, and vivid highlights
        assertNull(analyzeSolidBackdropColor(Color(1f, 1f, 1f, 0f)))
        assertNull(analyzeSolidBackdropColor(Color(1f, 1f, 1f, 15f / 255f), surfaceVeil = darkVeil))
        val customConfig = BackdropLuminanceConfig(lowerQuartileWeight = 0.25f, saturationDarknessPenalty = 0.12f)
        val probeColors = listOf(
            Color(0, 0, 0, 255),
            Color(4, 8, 11, 255), // strictly inside <= 0.04045 piecewise linear segment
            Color(10, 11, 12, 16), // exact alpha == 16 threshold boundary
            Color(120, 120, 124, 255),
            Color(180, 71, 59, 255),
            Color(24, 210, 200, 255),
            Color(255, 255, 255, 255),
        )
        for (veil in listOf(BackdropSurfaceVeil.None, lightVeil, darkVeil)) {
            for (cfg in listOf(BackdropLuminanceConfig.Default, customConfig)) {
                for (c in probeColors) {
                    val solid = analyzeSolidBackdropColor(c, surfaceVeil = veil, config = cfg)
                    val pixel1x1 = analyzeBackdropPixels(
                        argbPixels = IntArray(1) { argb((c.red * 255f + 0.5f).toInt(), (c.green * 255f + 0.5f).toInt(), (c.blue * 255f + 0.5f).toInt(), (c.alpha * 255f + 0.5f).toInt()) },
                        width = 1,
                        height = 1,
                        sampleRegions = emptyList(),
                        surfaceVeil = veil,
                        config = cfg,
                    )
                    assertEquals("0-ULP parity failed for $c under $veil / $cfg", pixel1x1, solid)
                }
            }
        }
    }

    @Test
    fun `BackdropTransitionPreviewSession preserves parent snapshot across zoom enter, exit, reversal, and scroll settle`() {
        val session = BackdropTransitionPreviewSession()
        val tracker = BackdropLuminanceHysteresis(initialTone = AdaptiveBackdropTone.LIGHT_BACKDROP)
        val homeWhite = analyzeSolidBackdropColor(Color.White)!!
        val albumDark = analyzeSolidBackdropColor(Color(30, 30, 36))!!

        // 1. Settled Home sample recorded
        session.onRealSample(homeWhite, BackdropSampleTriggerReason.INITIAL_SETTLE)
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.updateSettled(homeWhite))

        // 2. Enter Album A: snapshot parent -> preview dark album color -> immediate DARK tone
        assertEquals(homeWhite, session.snapshotParent())
        val enterPreview = session.previewSolidColor(Color(30, 30, 36))!!
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.updateSettled(enterPreview))

        // 3. Album settles with real GPU readback -> parent snapshot stays intact for exit
        session.onRealSample(albumDark, BackdropSampleTriggerReason.DISCRETE_CHANGE)
        assertEquals(homeWhite, session.savedParentSample)

        // 4. Begin closing Album A -> restoreParent immediately returns Home white
        val exitPreview = session.restoreParent()!!
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, tracker.updateSettled(exitPreview))

        // 5. Rapid reversal (user cancels close or opens Album B mid-close): snapshotParent keeps
        //    original Home snapshot instead of overwriting with stale album sample!
        assertEquals(homeWhite, session.snapshotParent())
        val reopenPreview = session.previewSolidColor(Color(180, 71, 59))!!
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.updateSettled(reopenPreview))

        // 6. Scrolling the tracklist inside AlbumDetail fires SCROLL_SETTLE, which must NOT wipe
        //    the saved parent snapshot before exit. Only explicit clearParentSnapshot() (after exit
        //    settle / handoff / tab switch) or reset() (theme switch) clears it.
        val scrolledAlbumSample = analyzeSolidBackdropColor(Color(20, 20, 24))!!
        session.onRealSample(scrolledAlbumSample, BackdropSampleTriggerReason.SCROLL_SETTLE)
        assertEquals(homeWhite, session.savedParentSample)
        assertEquals(homeWhite, session.restoreParent())

        // 7. Explicit clearParentSnapshot() clears it so the next open snapshots fresh parent content
        session.clearParentSnapshot()
        assertNull(session.savedParentSample)
        val scrolledHomeDark = analyzeSolidBackdropColor(Color(20, 20, 24))!!
        session.onRealSample(scrolledHomeDark, BackdropSampleTriggerReason.SCROLL_SETTLE)
        assertEquals(scrolledHomeDark, session.snapshotParent())

        // 8. Theme switch reset clears both snapshots
        session.reset()
        assertNull(session.savedParentSample)
        assertNull(session.lastSettledSample)
    }

    @Test
    fun `BackdropTransitionPreviewState drains rapid same-frame commands in strict FIFO order`() {
        val state = BackdropTransitionPreviewState()
        assertEquals(0, state.commandVersion)

        state.snapshotParentBackdrop()
        state.previewSolidBackdropColor(Color(180, 71, 59))
        state.restoreParentBackdropPreview()
        state.clearParentBackdropSnapshot()
        assertEquals(4, state.commandVersion)

        val drained = state.drainCommands()
        assertEquals(4, drained.size)
        assertTrue(drained[0] is BackdropTransitionPreviewState.Command.SnapshotParent)
        assertTrue(drained[1] is BackdropTransitionPreviewState.Command.PreviewSolidColor)
        assertTrue(drained[2] is BackdropTransitionPreviewState.Command.RestoreParent)
        assertTrue(drained[3] is BackdropTransitionPreviewState.Command.ClearParentSnapshot)
        assertTrue("Second drain must be empty", state.drainCommands().isEmpty())
    }

    @Test
    fun `resolveEffectiveGpuSampleDelayMs enforces post-transition settle debounce while keeping idle discrete changes fast`() {
        val cfg = BackdropLuminanceConfig.Default

        // SCROLL_SETTLE always enforces at least SCROLL_SETTLE_GPU_DEBOUNCE_MS (320ms)
        assertEquals(
            SCROLL_SETTLE_GPU_DEBOUNCE_MS,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.SCROLL_SETTLE,
                baseSettleDelayMs = cfg.scrollSettleDelayMs,
                nowUptimeMs = 5_000L,
                lastMotionEndUptimeMs = 5_000L,
            ),
        )

        // DISCRETE_CHANGE right when a transition/scroll releases waits >= 180ms (POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS)
        assertTrue(POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS >= 180L)
        assertEquals(
            POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.DISCRETE_CHANGE,
                baseSettleDelayMs = cfg.discreteTriggerSettleDelayMs,
                nowUptimeMs = 10_000L,
                lastMotionEndUptimeMs = 10_000L,
            ),
        )

        // Secondary DISCRETE_CHANGE 50ms after transition end still waits the remaining post-transition window
        assertEquals(
            POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS - 50L,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.DISCRETE_CHANGE,
                baseSettleDelayMs = cfg.discreteTriggerSettleDelayMs,
                nowUptimeMs = 10_050L,
                lastMotionEndUptimeMs = 10_000L,
            ),
        )

        // Idle DISCRETE_CHANGE (no recent scroll/transition, or long after motion ended) keeps snappy 32ms delay
        assertEquals(
            cfg.discreteTriggerSettleDelayMs,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.DISCRETE_CHANGE,
                baseSettleDelayMs = cfg.discreteTriggerSettleDelayMs,
                nowUptimeMs = 10_000L,
                lastMotionEndUptimeMs = 0L,
            ),
        )
        assertEquals(
            cfg.discreteTriggerSettleDelayMs,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.DISCRETE_CHANGE,
                baseSettleDelayMs = cfg.discreteTriggerSettleDelayMs,
                nowUptimeMs = 10_500L,
                lastMotionEndUptimeMs = 10_000L,
            ),
        )

        // SHEET_CLOSED waits at least POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS
        assertEquals(
            POST_TRANSITION_DISCRETE_SETTLE_GPU_DEBOUNCE_MS,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.SHEET_CLOSED,
                baseSettleDelayMs = cfg.scrollSettleDelayMs,
                nowUptimeMs = 10_000L,
                lastMotionEndUptimeMs = 0L,
            ),
        )

        // INITIAL_SETTLE preserves base settle delay unchanged
        assertEquals(
            cfg.scrollSettleDelayMs,
            resolveEffectiveGpuSampleDelayMs(
                reason = BackdropSampleTriggerReason.INITIAL_SETTLE,
                baseSettleDelayMs = cfg.scrollSettleDelayMs,
                nowUptimeMs = 1_000L,
                lastMotionEndUptimeMs = 0L,
            ),
        )
    }
}
