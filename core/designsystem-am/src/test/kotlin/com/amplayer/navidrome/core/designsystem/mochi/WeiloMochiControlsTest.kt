package com.amplayer.navidrome.core.designsystem.mochi

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.components.RubberBandMath
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChipColors
import ui.feice.mochi.basic.MochiProgressDefaults
import ui.feice.mochi.basic.MochiSegmentedColors
import ui.feice.mochi.basic.MochiSliderColors
import ui.feice.mochi.basic.MochiStepSliderColors
import ui.feice.mochi.basic.MochiSwitchColors
import ui.feice.mochi.basic.MochiTextFieldColors
import ui.feice.mochi.basic.resolveMochiSegmentedSlotBounds
import ui.feice.mochi.basic.resolveMochiSegmentedThumbRect
import ui.feice.mochi.effect.elastic.rubberBand

class WeiloMochiControlsTest {

    @Test
    fun rubberBandMath_matchesMochiRubberBandSymmetryClampingAndGuards() {
        val trackWidth = 640f
        val maxStretch = 36f

        // In-bounds and invalid inputs always return zero deformation
        for (raw in listOf(0f, 0.25f, 0.5f, 1f, Float.NaN)) {
            val d = RubberBandMath.computeOverscroll(raw, trackWidth, maxStretch)
            assertEquals(0f, d.stretchPx, 1e-5f)
            assertEquals(1f, d.heightScale, 1e-5f)
            assertEquals(0, d.edgeDirection)
        }
        assertEquals(0f, RubberBandMath.computeOverscroll(-0.2f, 0f, maxStretch).stretchPx, 1e-5f)
        assertEquals(0f, RubberBandMath.computeOverscroll(1.2f, trackWidth, 0f).stretchPx, 1e-5f)

        // Exact alignment with Mochi rubberBand(overshoot, dimension, max)
        val overshoots = listOf(0.05f, 0.15f, 0.40f, 1.5f, 12.0f)
        var prevStretch = 0f
        var prevHeightScale = 1f
        for (over in overshoots) {
            val left = RubberBandMath.computeOverscroll(-over, trackWidth, maxStretch)
            val right = RubberBandMath.computeOverscroll(1f + over, trackWidth, maxStretch)
            val expectedStretch = abs(rubberBand(over * trackWidth, trackWidth, maxStretch))

            assertEquals(-1, left.edgeDirection)
            assertEquals(1, right.edgeDirection)
            assertEquals(expectedStretch, left.stretchPx, 1e-3f)
            assertEquals(expectedStretch, right.stretchPx, 1e-3f)
            assertEquals(left.stretchPx, right.stretchPx, 1e-3f)
            assertEquals(left.heightScale, right.heightScale, 1e-3f)

            assertTrue("Stretch must increase monotonically", left.stretchPx > prevStretch)
            assertTrue("Stretch must stay strictly below soft max ceiling", left.stretchPx < maxStretch)
            assertTrue("Height scale must thin monotonically", left.heightScale < prevHeightScale)
            assertTrue(
                "Poisson thinning stays >= 1 - POISSON_THINNING_RATIO",
                left.heightScale >= 1f - RubberBandMath.POISSON_THINNING_RATIO,
            )

            prevStretch = left.stretchPx
            prevHeightScale = left.heightScale
        }
    }

    @Test
    fun switchColors_enforcesIos26SystemGreenAndDarkGlassContrast() {
        val base = MochiSwitchColors(
            checkedTrack = Color.Blue,
            uncheckedTrack = Color.Gray,
            thumb = Color(0xFFEEEEEE),
            thumbShadow = Color.Black.copy(alpha = 0.22f),
        )

        val light = resolveWeiloMochiSwitchColors(base, AmLightColors)
        assertEquals(Color(0xFF34C759), light.checkedTrack)
        assertEquals(base.uncheckedTrack, light.uncheckedTrack)

        val dark = resolveWeiloMochiSwitchColors(base, AmDarkColors)
        assertEquals(Color(0xFF30D158), dark.checkedTrack)

        val oled = resolveWeiloMochiSwitchColors(base, AmOledBlackColors)
        assertEquals(Color(0xFF30D158), oled.checkedTrack)

        // Even under Light theme, onDarkGlass sheets must use Dark system green + crisp translucent white track
        val lightOnDarkGlass = resolveWeiloMochiSwitchColors(base, AmLightColors, onDarkGlass = true)
        assertEquals(Color(0xFF30D158), lightOnDarkGlass.checkedTrack)
        assertEquals(Color.White.copy(alpha = 0.26f), lightOnDarkGlass.uncheckedTrack)
        assertEquals(Color.White, lightOnDarkGlass.thumb)

        // Optional brand red accent override
        val brandLight = resolveWeiloMochiSwitchColors(base, AmLightColors, useBrandAccent = true)
        assertEquals(AmLightColors.brandPrimary, brandLight.checkedTrack)

        val brandOnDarkGlass = resolveWeiloMochiSwitchColors(
            base,
            AmLightColors,
            onDarkGlass = true,
            useBrandAccent = true,
        )
        assertEquals(AmDarkColors.brandPrimary, brandOnDarkGlass.checkedTrack)
    }

    @Test
    fun sliderAndStepSliderColors_applyBrandAccentOledDepthAndDarkGlassContrast() {
        val baseSlider = MochiSliderColors(
            activeTrack = Color.Blue,
            inactiveTrack = Color.Gray,
            thumb = Color(0xFFF5F5F5),
            thumbShadow = Color.Black.copy(alpha = 0.22f),
            tick = Color.DarkGray,
        )

        val lightSlider = resolveWeiloMochiSliderColors(baseSlider, AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightSlider.activeTrack)
        assertEquals(baseSlider.inactiveTrack, lightSlider.inactiveTrack)

        val glassSlider = resolveWeiloMochiSliderColors(baseSlider, AmLightColors, onDarkGlass = true)
        assertEquals(AmDarkColors.brandPrimary, glassSlider.activeTrack)
        assertEquals(Color.White.copy(alpha = 0.24f), glassSlider.inactiveTrack)
        assertEquals(Color.White.copy(alpha = 0.48f), glassSlider.tick)
        assertEquals(Color.White, glassSlider.thumb)

        val baseStep = MochiStepSliderColors(
            container = Color.White,
            fill = Color.Blue,
            thumb = Color.White,
            tick = Color.Gray,
            tickOnFill = Color.White.copy(alpha = 0.28f),
        )
        val oledStep = resolveWeiloMochiStepSliderColors(baseStep, AmOledBlackColors)
        assertEquals(WeiloOledCardSurfaceColor, oledStep.container)
        assertEquals(AmOledBlackColors.brandPrimary, oledStep.fill)

        val glassStep = resolveWeiloMochiStepSliderColors(baseStep, AmLightColors, onDarkGlass = true)
        assertEquals(Color.White.copy(alpha = 0.14f), glassStep.container)
        assertEquals(AmDarkColors.brandPrimary, glassStep.fill)
    }

    @Test
    fun textFieldColorsAndMutations_preserveBrandTokensDarkGlassAndMaxLength() {
        val baseField = MochiTextFieldColors(
            container = Color(0xFFE5E5EA),
            content = Color.Black,
            placeholder = Color.Gray,
            cursor = Color.Blue,
            icon = Color.DarkGray,
            error = Color.Red,
            errorContainer = Color.Red.copy(alpha = 0.12f),
            supporting = Color.DarkGray,
        )

        val lightField = resolveWeiloMochiTextFieldColors(baseField, AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightField.cursor)
        assertEquals(AmLightColors.destructive, lightField.error)
        assertEquals(baseField.container, lightField.container)

        val oledDialogField = resolveWeiloMochiTextFieldColors(
            baseField,
            AmOledBlackColors,
            isDialogSurface = true,
        )
        assertEquals(Color(0xFF1E1E22), oledDialogField.container)
        assertEquals(AmOledBlackColors.brandPrimary, oledDialogField.cursor)

        val glassField = resolveWeiloMochiTextFieldColors(baseField, AmLightColors, onDarkGlass = true)
        assertEquals(Color.White, glassField.content)
        assertEquals(Color.White.copy(alpha = 0.12f), glassField.container)
        assertEquals(AmDarkColors.brandPrimary, glassField.cursor)
        assertEquals(AmDarkColors.destructive, glassField.error)

        // Text mutation helpers used by testTag semantics
        assertEquals("hello world", applyWeiloTextInputMutation("hello ", "world", maxLength = null))
        assertEquals("hello", applyWeiloTextInputMutation("hel", "lo world", maxLength = 5))
        assertEquals("", applyWeiloTextInputMutation("abc", "def", maxLength = 0))
        assertEquals("abc", clampWeiloTextReplacement("abcdef", maxLength = 3))
        assertEquals("abcdef", clampWeiloTextReplacement("abcdef", maxLength = null))
    }

    @Test
    fun progressAndRadioColors_resolveConsistentlyAcrossThemesAndDarkGlass() {
        val lightProgress = resolveWeiloMochiProgressColors(AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightProgress.color)
        assertEquals(
            AmLightColors.brandPrimary.copy(alpha = MochiProgressDefaults.TrackAlpha),
            lightProgress.trackColor,
        )

        val glassProgress = resolveWeiloMochiProgressColors(AmLightColors, onDarkGlass = true)
        assertEquals(AmDarkColors.brandPrimary, glassProgress.color)
        assertEquals(Color.White.copy(alpha = 0.22f), glassProgress.trackColor)

        val lightRadio = resolveWeiloMochiRadioColors(AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightRadio.checkbox.checked)
        assertEquals(AmLightColors.onBrandPrimary, lightRadio.checkbox.checkmark)
        assertEquals(AmLightColors.labelPrimary, lightRadio.title)
        assertEquals(AmLightColors.labelSecondary, lightRadio.subtitle)

        val glassRadio = resolveWeiloMochiRadioColors(AmLightColors, onDarkGlass = true)
        assertEquals(AmDarkColors.brandPrimary, glassRadio.checkbox.checked)
        assertEquals(Color.White, glassRadio.checkbox.checkmark)
        assertEquals(Color.White, glassRadio.title)
        assertEquals(Color.White.copy(alpha = 0.68f), glassRadio.subtitle)
    }

    @Test
    fun buttonSegmentedAndChipColors_enforceBrandRedOledDepthAndDarkGlassContrast() {
        val baseButton = MochiButtonColors(
            container = Color.Blue,
            content = Color.White,
            outline = Color.Gray,
            pressedContainer = Color.LightGray,
            glow = Color.White,
            disabledContainer = Color.DarkGray,
            disabledContent = Color.Gray,
        )

        val filledLight = resolveWeiloMochiButtonColors(baseButton, AmLightColors, style = MochiButtonStyle.Filled)
        assertEquals(AmLightColors.brandPrimary, filledLight.container)
        assertEquals(AmLightColors.onBrandPrimary, filledLight.content)

        val outlinedLight = resolveWeiloMochiButtonColors(baseButton, AmLightColors, style = MochiButtonStyle.Outlined)
        assertEquals(AmLightColors.brandText, outlinedLight.content)

        val destructiveFilled = resolveWeiloMochiButtonColors(
            baseButton,
            AmLightColors,
            style = MochiButtonStyle.Filled,
            destructive = true,
        )
        assertEquals(AmLightColors.destructive, destructiveFilled.container)

        val darkGlassTonal = resolveWeiloMochiButtonColors(
            baseButton,
            AmLightColors,
            style = MochiButtonStyle.Tonal,
            onDarkGlass = true,
        )
        assertEquals(Color.White, darkGlassTonal.content)
        assertEquals(Color.White.copy(alpha = 0.14f), darkGlassTonal.container)

        val baseSeg = MochiSegmentedColors(
            track = Color.LightGray,
            thumb = Color.White,
            selectedContent = Color.Black,
            content = Color.DarkGray,
            shadow = Color.Black,
        )
        val oledSeg = resolveWeiloMochiSegmentedColors(baseSeg, AmOledBlackColors)
        assertEquals(Color(0xFF1A1A1E), oledSeg.track)
        assertEquals(Color(0xFF2C2C32), oledSeg.thumb)
        assertEquals(AmOledBlackColors.labelPrimary, oledSeg.selectedContent)

        val glassSeg = resolveWeiloMochiSegmentedColors(baseSeg, AmLightColors, onDarkGlass = true)
        assertEquals(Color.White, glassSeg.selectedContent)
        assertEquals(Color.White.copy(alpha = 0.14f), glassSeg.track)

        val baseChip = MochiChipColors(
            container = Color.LightGray,
            content = Color.Black,
            selectedContainer = Color.Blue,
            selectedContent = Color.White,
            disabledContainer = Color.Gray,
            disabledContent = Color.DarkGray,
        )
        val lightChip = resolveWeiloMochiChipColors(baseChip, AmLightColors)
        assertEquals(AmLightColors.brandPrimary, lightChip.selectedContainer)
        assertEquals(AmLightColors.onBrandPrimary, lightChip.selectedContent)

        val glassChip = resolveWeiloMochiChipColors(baseChip, AmLightColors, onDarkGlass = true)
        assertEquals(AmDarkColors.brandPrimary, glassChip.selectedContainer)
        assertEquals(Color.White, glassChip.selectedContent)
        assertEquals(Color.White.copy(alpha = 0.13f), glassChip.container)
    }

    @Test
    fun segmentedControlGeometry_alignsEverySlotWithThumbCenterAcrossLtrRtlAndTransitions() {
        val widths = listOf(300, 998, 1080, 1296)
        val heightPx = 114
        val padPx = 6

        for (trackW in widths) {
            for (count in listOf(2, 3, 4)) {
                for (isRtl in listOf(false, true)) {
                    val slots = resolveMochiSegmentedSlotBounds(
                        trackWidthPx = trackW,
                        trackHeightPx = heightPx,
                        padPx = padPx,
                        count = count,
                        isRtl = isRtl,
                    )
                    assertEquals(count, slots.size)

                    // Slots must tile [padPx .. trackW - padPx] with zero gaps, zero overlap,
                    // and non-zero left offsets for non-leading segments (never stranded at x = 0).
                    val ordered = if (isRtl) slots.reversed() else slots
                    assertEquals(padPx, ordered.first().leftPx)
                    assertEquals(trackW - padPx, ordered.last().rightPx)
                    for (i in 1 until ordered.size) {
                        assertEquals(
                            "Adjacent segment boundaries must meet cleanly without gaps/overlap",
                            ordered[i - 1].rightPx,
                            ordered[i].leftPx,
                        )
                    }

                    // Every segment slot center must match the resting thumb capsule center within 1px.
                    for (i in 0 until count) {
                        val slot = slots[i]
                        assertEquals(heightPx, slot.heightPx)
                        assertTrue("Slot width must be positive", slot.widthPx > 0)
                        if (!isRtl && i > 0) {
                            assertTrue(
                                "Non-first LTR segment $i must never collapse to x=0",
                                slot.leftPx > padPx,
                            )
                        }
                        val thumb = resolveMochiSegmentedThumbRect(
                            pos = i.toFloat(),
                            trackWidthPx = trackW.toFloat(),
                            trackHeightPx = heightPx.toFloat(),
                            padPx = padPx.toFloat(),
                            count = count,
                            isRtl = isRtl,
                        )
                        assertEquals(
                            "Segment $i label slot center must align with thumb capsule center",
                            thumb.center.x,
                            slot.centerXPx,
                            1.0f,
                        )
                        assertEquals(padPx.toFloat(), thumb.top, 1e-4f)
                        assertEquals((heightPx - padPx).toFloat(), thumb.bottom, 1e-4f)
                    }

                    // Mid-transition thumb rect stays strictly inside track horizontal bounds
                    val midThumb = resolveMochiSegmentedThumbRect(
                        pos = (count - 1) * 0.5f,
                        trackWidthPx = trackW.toFloat(),
                        trackHeightPx = heightPx.toFloat(),
                        padPx = padPx.toFloat(),
                        count = count,
                        isRtl = isRtl,
                    )
                    assertTrue(midThumb.left >= padPx - 0.5f)
                    assertTrue(midThumb.right <= trackW - padPx + 0.5f)
                }
            }
        }

        // Empty count guard
        assertTrue(resolveMochiSegmentedSlotBounds(300, 100, 4, 0, false).isEmpty())
    }
}
