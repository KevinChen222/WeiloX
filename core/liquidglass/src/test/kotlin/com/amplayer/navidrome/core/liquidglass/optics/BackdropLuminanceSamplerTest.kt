package com.amplayer.navidrome.core.liquidglass.optics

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
    fun `analyzeBackdropPixels distinguishes pure white, text-on-white, mixed dark thumbnails, vivid art, and OLED black`() {
        assertNull(analyzeBackdropPixels(IntArray(0)))
        assertNull(analyzeBackdropPixels(IntArray(16) { argb(255, 255, 255, a = 0) }))

        val pureWhite = analyzeBackdropPixels(IntArray(96) { argb(255, 255, 255) })
        assertNotNull(pureWhite)
        assertTrue("Pure white must score near 1.0", pureWhite!!.effectiveBrightness > 0.96f)
        assertEquals(0f, pureWhite.meanSaturation, 1e-4f)

        // White page with ~15% black section header text ("音乐视频 >")
        val whiteWithTextPixels = IntArray(96) { idx ->
            if (idx % 7 == 0) argb(18, 18, 22) else argb(255, 255, 255)
        }
        val whiteWithText = analyzeBackdropPixels(whiteWithTextPixels)!!
        assertTrue(
            "White page with dark text stays brightly classified (> 0.72), got ${whiteWithText.effectiveBrightness}",
            whiteWithText.effectiveBrightness > 0.72f,
        )

        // Mixed dark MV thumbnails with white card gutters (matches shadow_ref frames)
        val mixedThumbPixels = IntArray(96) { idx ->
            when {
                idx < 58 -> argb(46, 46, 50) // dark MV card
                idx < 74 -> argb(150, 150, 155) // mid-gray card edge
                else -> argb(255, 255, 255) // white page gutter
            }
        }
        val mixedThumb = analyzeBackdropPixels(mixedThumbPixels)!!
        assertTrue(
            "Mixed dark thumbnails + white gutters must fall below enterDarkThreshold (0.50), got ${mixedThumb.effectiveBrightness}",
            mixedThumb.effectiveBrightness <= BackdropLuminanceConfig.DEFAULT_ENTER_DARK_THRESHOLD,
        )

        // Vivid saturated cover vs neutral gray of similar luminance
        val vividTeal = analyzeBackdropPixels(IntArray(96) { argb(24, 210, 200) })!!
        val neutralSameLuma = analyzeBackdropPixels(IntArray(96) { argb(170, 170, 170) })!!
        assertTrue("Vivid teal has high saturation", vividTeal.meanSaturation > 0.65f)
        assertTrue(
            "Saturation darkness penalty must score vivid artwork deeper than neutral gray",
            vividTeal.effectiveBrightness < neutralSameLuma.effectiveBrightness - 0.12f,
        )

        val oledBlack = analyzeBackdropPixels(IntArray(96) { argb(6, 6, 8) })!!
        assertTrue("OLED black scores near 0.0", oledBlack.effectiveBrightness < 0.04f)
    }

    @Test
    fun `classifyBackdropTone enforces Schmitt-trigger hysteresis deadband without flicker`() {
        val cfg = BackdropLuminanceConfig.Default
        assertEquals(0.50f, cfg.enterDarkThreshold, 1e-4f)
        assertEquals(0.64f, cfg.enterLightThreshold, 1e-4f)

        // Starting LIGHT_BACKDROP: stays LIGHT throughout deadband (0.51..0.63), flips at <= 0.50
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.90f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.60f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.51f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.50f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.20f, AdaptiveBackdropTone.LIGHT_BACKDROP, cfg))

        // Starting DARK_BACKDROP: stays DARK throughout deadband (0.50..0.63), flips at >= 0.64
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.15f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.52f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, classifyBackdropTone(0.63f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
        assertEquals(AdaptiveBackdropTone.LIGHT_BACKDROP, classifyBackdropTone(0.64f, AdaptiveBackdropTone.DARK_BACKDROP, cfg))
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

        // Oscillating inside deadband [0.51, 0.63] never flickers
        val deadbandSamples = listOf(0.54f, 0.62f, 0.52f, 0.63f, 0.56f, 0.61f)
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

        // Settled mid-gray inside Schmitt deadband stays locked in DARK_BACKDROP
        assertEquals(AdaptiveBackdropTone.DARK_BACKDROP, tracker.updateSettledBrightness(0.58f))
        assertEquals(0.58f, tracker.smoothedBrightness, 1e-4f)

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

        // Bug 0B: discrete route switch uses fast settle & transition while scroll settle stays 760ms
        val cfg = BackdropLuminanceConfig.Default
        assertTrue("Discrete settle delay (${cfg.discreteTriggerSettleDelayMs}ms) must be <= 40ms", cfg.discreteTriggerSettleDelayMs <= 40L)
        assertTrue("Discrete transition (${cfg.discreteTransitionDurationMs}ms) must be in 140..200ms", cfg.discreteTransitionDurationMs in 140..200)

        // Adaptive progressive top scrim smoothly shifts light mist <-> dark mist
        val lightBase = androidx.compose.ui.graphics.Color(0xFFFFFFFF)
        val topLight = resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = 0f)
        val topDark = resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = 1f)
        assertTrue("Top scrim over bright content must stay bright", topLight.red > 0.90f && topLight.green > 0.90f)
        assertTrue("Top scrim over dark content must shift dark", topDark.red < 0.30f && topDark.green < 0.30f)
        assertEquals(lightBase, resolveAdaptiveProgressiveTopScrimColor(lightBase, topBackdropDarkness = null))
    }
}
