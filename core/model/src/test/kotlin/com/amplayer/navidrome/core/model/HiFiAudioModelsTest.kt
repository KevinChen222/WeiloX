package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HiFiAudioModelsTest {

    @Test
    fun autoEqParserParsesEqualizerApoAndTwoColumnFormatsCorrectly() {
        val eqText = """
            # Sample AutoEQ profile
            Preamp: -6.2 dB
            Filter 1: ON PK Fc 105 Hz Gain 3.4 dB Q 0.71
            Filter 2: ON LSC Fc 80 Hz Gain -2.1 dB Q 0.70
            Filter 3: ON HSC Fc 8000 Hz Gain 4.0 dB Q 1.10
            Filter 4: OFF PK Fc 500 Hz Gain 6.0 dB Q 1.00
            bad line without numbers
        """.trimIndent()

        val result = AutoEqParser.parse(eqText)
        assertEquals(3, result.settings.bands.size)
        assertTrue(result.settings.enabled)
        assertEquals(-6.2, result.recommendedPreampDb, 1e-6)
        assertEquals(-6.2, result.settings.preampDb, 1e-6)
        assertEquals(1, result.ignoredLines)

        assertEquals(PeqFilterType.PEAK, result.settings.bands[0].type)
        assertEquals(105.0, result.settings.bands[0].frequencyHz, 1e-6)
        assertEquals(3.4, result.settings.bands[0].gainDb, 1e-6)
        assertEquals(0.71, result.settings.bands[0].q, 1e-6)

        assertEquals(PeqFilterType.LOW_SHELF, result.settings.bands[1].type)
        assertEquals(PeqFilterType.HIGH_SHELF, result.settings.bands[2].type)

        val twoCol = AutoEqParser.parse(
            """
            100 3.5
            1000 -2.0
            4000 1.5
            """.trimIndent(),
        )
        assertEquals(3, twoCol.settings.bands.size)
        assertEquals(-5.0, twoCol.recommendedPreampDb, 1e-6)
        assertEquals(0, twoCol.ignoredLines)
    }

    @Test
    fun autoEqParserCapsAt32BandsAndRejectsInvalidRanges() {
        val lines = (1..40).joinToString("\n") { idx ->
            "Filter $idx: ON PK Fc ${50 + idx * 20} Hz Gain 1.0 dB Q 1.0"
        }
        val result = AutoEqParser.parse(lines)
        assertEquals(ParametricEqSettings.MAX_BANDS, result.settings.bands.size)
        assertEquals(-24.0, result.recommendedPreampDb, 1e-6)

        assertThrows(IllegalArgumentException::class.java) {
            PeqBand(frequencyHz = 10.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeqBand(q = 0.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PeqBand(gainDb = 25.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            LimiterSettings(thresholdDb = 1.0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PerDeviceAudioProfile(category = AudioDeviceCategory.USB_DAC, safeVolumeRestorePercent = 101)
        }
    }

    @Test
    fun bufferProfilesAndDspSettingsHelpersMatchExpectedDefaults() {
        assertEquals(12 * 1024 * 1024, AudioBufferProfile.STANDARD.targetBufferBytes)
        assertEquals(32 * 1024 * 1024, AudioBufferProfile.HIRES_RESILIENT.targetBufferBytes)
        assertEquals(15_000, AudioBufferProfile.STANDARD.minBufferMs)
        assertEquals(60_000, AudioBufferProfile.STANDARD.maxBufferMs)
        assertEquals(900, AudioBufferProfile.STANDARD.bufferForPlaybackMs)
        assertEquals(3_000, AudioBufferProfile.STANDARD.bufferForPlaybackAfterRebufferMs)
        assertEquals(30_000, AudioBufferProfile.HIRES_RESILIENT.minBufferMs)
        assertEquals(120_000, AudioBufferProfile.HIRES_RESILIENT.maxBufferMs)
        assertEquals(2_500, AudioBufferProfile.HIRES_RESILIENT.bufferForPlaybackMs)
        assertEquals(5_000, AudioBufferProfile.HIRES_RESILIENT.bufferForPlaybackAfterRebufferMs)

        val defaultDsp = DspSettings()
        assertFalse(defaultDsp.hasActiveProcessing)
        assertTrue(defaultDsp.copy(crossfeed = 0.3f).hasActiveProcessing)
        assertEquals(0f, DspSettings.sanitizeBalance(Float.NaN), 0f)
        assertEquals(-1f, DspSettings.sanitizeBalance(-2.5f), 0f)
        assertEquals(1f, DspSettings.sanitizeCrossfeed(2.0f), 0f)
    }
}
