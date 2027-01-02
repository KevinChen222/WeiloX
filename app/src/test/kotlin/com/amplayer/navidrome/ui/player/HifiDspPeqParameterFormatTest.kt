package com.amplayer.navidrome.ui.player

import com.amplayer.navidrome.core.automation.navigation.UiNavActions
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.ui.settings.HifiDspAutomationContributor
import com.amplayer.navidrome.ui.settings.HifiDspAutomationTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HifiDspPeqParameterFormatTest {

    @Test
    fun `formatFrequency preserves exact 1 Hz precision above and below 1000 Hz`() {
        assertEquals("20 Hz", HifiDspPeqParameterFormat.formatFrequency(20.0))
        assertEquals("60 Hz", HifiDspPeqParameterFormat.formatFrequency(60.0))
        assertEquals("999 Hz", HifiDspPeqParameterFormat.formatFrequency(999.0))
        assertEquals("1000 Hz", HifiDspPeqParameterFormat.formatFrequency(1_000.0))
        assertEquals("1001 Hz", HifiDspPeqParameterFormat.formatFrequency(1_001.0))
        assertEquals("1234 Hz", HifiDspPeqParameterFormat.formatFrequency(1_234.0))
        assertEquals("19999 Hz", HifiDspPeqParameterFormat.formatFrequency(19_999.0))
        assertEquals("20000 Hz", HifiDspPeqParameterFormat.formatFrequency(20_000.0))

        // HifiDspUiReducer delegates without %.2fkHz truncation
        assertEquals("1001 Hz", HifiDspUiReducer.formatFrequency(1_001.0))
        assertEquals("1234 Hz", HifiDspUiReducer.formatFrequency(1_234.0))
    }

    @Test
    fun `formatDb preserves 0_01 dB precision when non-zero and 0_1 dB cleanly`() {
        assertEquals("0.0 dB", HifiDspPeqParameterFormat.formatDb(0.0))
        assertEquals("0.0 dB", HifiDspPeqParameterFormat.formatDb(-0.0))
        assertEquals("0.0 dB", HifiDspPeqParameterFormat.formatDb(0.004))
        assertEquals("0.0 dB", HifiDspPeqParameterFormat.formatDb(-0.004))
        assertEquals("+0.01 dB", HifiDspPeqParameterFormat.formatDb(0.006))
        assertEquals("-0.01 dB", HifiDspPeqParameterFormat.formatDb(-0.006))
        assertEquals("+1.2 dB", HifiDspPeqParameterFormat.formatDb(1.2))
        assertEquals("-3.0 dB", HifiDspPeqParameterFormat.formatDb(-3.0))
        assertEquals("+1.25 dB", HifiDspPeqParameterFormat.formatDb(1.25))
        assertEquals("-0.05 dB", HifiDspPeqParameterFormat.formatDb(-0.05))
        assertEquals("+24.0 dB", HifiDspPeqParameterFormat.formatDb(24.0))
        assertEquals("-23.99 dB", HifiDspPeqParameterFormat.formatDb(-23.99))
    }

    @Test
    fun `snapSliderDb uses 0_1 dB step and snapManualDb preserves 0_01 dB`() {
        assertEquals(0.1, HifiDspPeqParameterFormat.snapSliderDb(0.12), 1e-9)
        assertEquals(-0.1, HifiDspPeqParameterFormat.snapSliderDb(-0.14), 1e-9)
        assertEquals(0.0, HifiDspPeqParameterFormat.snapSliderDb(-0.01), 1e-9)
        assertEquals(24.0, HifiDspPeqParameterFormat.snapSliderDb(30.0), 1e-9)
        assertEquals(-24.0, HifiDspPeqParameterFormat.snapSliderDb(-30.0), 1e-9)

        assertEquals(1.25, HifiDspPeqParameterFormat.snapManualDb(1.254), 1e-9)
        assertEquals(-0.05, HifiDspPeqParameterFormat.snapManualDb(-0.049), 1e-9)
        assertEquals(0.0, HifiDspPeqParameterFormat.snapManualDb(-0.001), 1e-9)
    }

    @Test
    fun `logarithmic Q mapping covers 0_10 to 16_00 with 0_01 step round-trip`() {
        assertEquals(0f, HifiDspPeqParameterFormat.normalizedLogQ(0.10), 1e-5f)
        assertEquals(1f, HifiDspPeqParameterFormat.normalizedLogQ(16.00), 1e-5f)
        assertEquals(0.10, HifiDspPeqParameterFormat.qFromNormalizedLog(0f), 1e-9)
        assertEquals(16.00, HifiDspPeqParameterFormat.qFromNormalizedLog(1f), 1e-9)

        val samples = listOf(0.10, 0.25, 0.50, 0.71, 1.00, 1.41, 2.50, 4.00, 8.00, 10.00, 12.50, 16.00)
        var prevT = -1f
        for (q in samples) {
            val t = HifiDspPeqParameterFormat.normalizedLogQ(q)
            assertTrue("Expected monotonic log Q mapping at $q", t > prevT)
            prevT = t
            assertEquals(q, HifiDspPeqParameterFormat.qFromNormalizedLog(t), 0.01)
        }

        assertEquals("0.10", HifiDspPeqParameterFormat.formatQ(0.1))
        assertEquals("0.71", HifiDspPeqParameterFormat.formatQ(0.707))
        assertEquals("1.00", HifiDspPeqParameterFormat.formatQ(1.0))
        assertEquals("16.00", HifiDspPeqParameterFormat.formatQ(16.0))
        assertEquals("Q 1.41", HifiDspPeqParameterFormat.formatQLabel(1.414))
    }

    @Test
    fun `parseNumericInput normalizes fullwidth symbols commas leading plus and whitespace`() {
        assertEquals(
            PeqNumericParseResult.Valid(-1.25),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, "  －1．25  "),
        )
        assertEquals(
            PeqNumericParseResult.Valid(-3.5),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.PREAMP_DB, "−3,5"),
        )
        assertEquals(
            PeqNumericParseResult.Valid(-0.75),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, "—0.75"),
        )
        assertEquals(
            PeqNumericParseResult.Valid(2.4),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, "+2.4"),
        )
        assertEquals(
            PeqNumericParseResult.Valid(1_234.0),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.FREQUENCY_HZ, "１２３４"),
        )
        assertEquals(
            PeqNumericParseResult.Valid(1.41),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.Q_FACTOR, "1,414"),
        )
        assertEquals(
            PeqNumericParseResult.Valid(0.5),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.Q_FACTOR, ".5"),
        )
    }

    @Test
    fun `parseNumericInput returns typed errors for blank malformed and out-of-range inputs`() {
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.Blank),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, "   "),
        )
        for (bad in listOf("abc", "1.2.3", "--1", "1e3", "NaN", "1 2", "+")) {
            assertEquals(
                "Expected Malformed for '$bad'",
                PeqNumericParseResult.Invalid(PeqNumericValidationError.Malformed),
                HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, bad),
            )
        }

        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(20.0, 20_000.0)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.FREQUENCY_HZ, "19"),
        )
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(20.0, 20_000.0)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.FREQUENCY_HZ, "20001"),
        )
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(-24.0, 24.0)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.GAIN_DB, "-24.01"),
        )
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(-24.0, 24.0)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.PREAMP_DB, "24.01"),
        )
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(0.10, 16.00)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.Q_FACTOR, "0.09"),
        )
        assertEquals(
            PeqNumericParseResult.Invalid(PeqNumericValidationError.OutOfRange(0.10, 16.00)),
            HifiDspPeqParameterFormat.parseNumericInput(PeqNumericField.Q_FACTOR, "16.01"),
        )
    }

    @Test
    fun `toggleNumericSign flips sign across empty ascii and fullwidth inputs`() {
        assertEquals("-", HifiDspPeqParameterFormat.toggleNumericSign(""))
        assertEquals("-", HifiDspPeqParameterFormat.toggleNumericSign("   "))
        assertEquals("", HifiDspPeqParameterFormat.toggleNumericSign("-"))
        assertEquals("-", HifiDspPeqParameterFormat.toggleNumericSign("+"))
        assertEquals("-1.25", HifiDspPeqParameterFormat.toggleNumericSign("1.25"))
        assertEquals("-1.25", HifiDspPeqParameterFormat.toggleNumericSign("+1.25"))
        assertEquals("1.25", HifiDspPeqParameterFormat.toggleNumericSign("-1.25"))
        assertEquals("1.25", HifiDspPeqParameterFormat.toggleNumericSign("－1．25"))
        assertEquals("3.5", HifiDspPeqParameterFormat.toggleNumericSign("−3,5"))
        assertEquals("-2.5", HifiDspPeqParameterFormat.toggleNumericSign("  2.5  "))
    }

    @Test
    fun `defaultResetValue and formatInputInitialText cover all PEQ fields`() {
        assertEquals(0.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.PREAMP_DB), 1e-9)
        assertEquals(0.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.GAIN_DB), 1e-9)
        assertEquals(1.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.Q_FACTOR), 1e-9)
        assertEquals(60.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.FREQUENCY_HZ, 0), 1e-9)
        assertEquals(250.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.FREQUENCY_HZ, 1), 1e-9)
        assertEquals(1_000.0, HifiDspPeqParameterFormat.defaultResetValue(PeqNumericField.FREQUENCY_HZ, null), 1e-9)

        assertTrue(HifiDspPeqParameterFormat.allowsNegative(PeqNumericField.PREAMP_DB))
        assertTrue(HifiDspPeqParameterFormat.allowsNegative(PeqNumericField.GAIN_DB))
        assertFalse(HifiDspPeqParameterFormat.allowsNegative(PeqNumericField.FREQUENCY_HZ))
        assertFalse(HifiDspPeqParameterFormat.allowsNegative(PeqNumericField.Q_FACTOR))

        assertEquals("1001", HifiDspPeqParameterFormat.formatInputInitialText(PeqNumericField.FREQUENCY_HZ, 1_001.0))
        assertEquals("0.71", HifiDspPeqParameterFormat.formatInputInitialText(PeqNumericField.Q_FACTOR, 0.707))
        assertEquals("0.0", HifiDspPeqParameterFormat.formatInputInitialText(PeqNumericField.GAIN_DB, 0.0))
        assertEquals("-1.25", HifiDspPeqParameterFormat.formatInputInitialText(PeqNumericField.GAIN_DB, -1.25))
        assertEquals("3.5", HifiDspPeqParameterFormat.formatInputInitialText(PeqNumericField.PREAMP_DB, 3.5))
    }

    @Test
    fun `applyNumericInput updates preamp and band parameters with exact precision and clamping`() {
        val initial = ParametricEqSettings(
            enabled = true,
            preampDb = 0.0,
            bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 0.0)),
        )
        val withPreamp = HifiDspPeqParameterFormat.applyNumericInput(initial, PeqNumericField.PREAMP_DB, null, -2.35)
        assertEquals(-2.35, withPreamp.preampDb, 1e-9)

        val withFreq = HifiDspPeqParameterFormat.applyNumericInput(withPreamp, PeqNumericField.FREQUENCY_HZ, 0, 1_234.0)
        assertEquals(1_234.0, withFreq.bands[0].frequencyHz, 1e-9)

        val withGain = HifiDspPeqParameterFormat.applyNumericInput(withFreq, PeqNumericField.GAIN_DB, 0, 1.25)
        assertEquals(1.25, withGain.bands[0].gainDb, 1e-9)

        val withQ = HifiDspPeqParameterFormat.applyNumericInput(withGain, PeqNumericField.Q_FACTOR, 0, 15.75)
        assertEquals(15.75, withQ.bands[0].q, 1e-9)
    }

    @Test
    fun `HifiDspAutomationContributor registers PEQ controls and numeric input dialog targets`() {
        val contributor = HifiDspAutomationContributor()
        val targetsById = contributor.targets().associateBy { it.id }
        val edgesByNode = contributor.edges().associateBy { it.nodeId }

        val requiredDialogIds = listOf(
            HifiDspAutomationTargets.PEQ_INPUT_DIALOG,
            HifiDspAutomationTargets.PEQ_INPUT_FIELD,
            HifiDspAutomationTargets.PEQ_INPUT_TOGGLE_SIGN,
            HifiDspAutomationTargets.PEQ_INPUT_RESET,
            HifiDspAutomationTargets.PEQ_INPUT_CONFIRM,
            HifiDspAutomationTargets.PEQ_INPUT_CANCEL,
        )
        for (id in requiredDialogIds) {
            assertNotNull("Expected dialog target '$id'", targetsById[id])
        }
        assertEquals(AutomationTargetType.DIALOG.wireName, targetsById[HifiDspAutomationTargets.PEQ_INPUT_DIALOG]?.type)
        assertEquals(AutomationTargetType.TEXT_FIELD.wireName, targetsById[HifiDspAutomationTargets.PEQ_INPUT_FIELD]?.type)
        assertTrue(UiNavActions.INPUT_TEXT in targetsById[HifiDspAutomationTargets.PEQ_INPUT_FIELD]!!.supportedActions)

        val requiredPeqControlIds = listOf(
            HifiDspAutomationTargets.PEQ_ADD_BAND,
            HifiDspAutomationTargets.PEQ_PREAMP_SLIDER,
            HifiDspAutomationTargets.PEQ_PREAMP_VALUE,
            HifiDspAutomationTargets.PEQ_BAND_FREQ_SLIDER,
            HifiDspAutomationTargets.PEQ_BAND_FREQ_VALUE,
            HifiDspAutomationTargets.PEQ_BAND_GAIN_SLIDER,
            HifiDspAutomationTargets.PEQ_BAND_GAIN_VALUE,
            HifiDspAutomationTargets.PEQ_BAND_Q_SLIDER,
            HifiDspAutomationTargets.PEQ_BAND_Q_VALUE,
        )
        for (id in requiredPeqControlIds) {
            assertNotNull("Expected PEQ target '$id'", targetsById[id])
            assertEquals("settings.hifi_dsp", edgesByNode[id]?.parentId)
        }
    }
}
