package com.amplayer.navidrome.core.designsystem.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmDynamicVolumeIconTest {

    private val mutedProbeVolumes: List<Float> = listOf(
        0f,
        0.0005f,
        -0.5f,
        Float.NaN,
        Float.NEGATIVE_INFINITY,
        Float.POSITIVE_INFINITY,
    )

    private val activeProbeVolumes: List<Float> = listOf(
        0.15f,
        0.50f,
        0.85f,
        1f,
        1.5f,
    )

    @Test
    fun `muted volumes zero every wave and fully draw the strike`() {
        mutedProbeVolumes.forEach { volume ->
            val state = resolveAmVolumeWaveState(volume)
            assertEquals("lowWaveAlpha @ $volume", 0f, state.lowWaveAlpha, 1e-6f)
            assertEquals("midWaveAlpha @ $volume", 0f, state.midWaveAlpha, 1e-6f)
            assertEquals("highWaveAlpha @ $volume", 0f, state.highWaveAlpha, 1e-6f)
            assertEquals("muteStrikeProgress @ $volume", 1f, state.muteStrikeProgress, 1e-6f)
        }
    }

    @Test
    fun `mute strike flips exactly at the 0_001 threshold`() {
        assertEquals(1f, resolveAmVolumeWaveState(0.001f).muteStrikeProgress, 1e-6f)
        assertEquals(1f, resolveAmVolumeWaveState(0.0009f).muteStrikeProgress, 1e-6f)
        assertEquals(0f, resolveAmVolumeWaveState(0.0011f).muteStrikeProgress, 1e-6f)
        assertEquals(0f, resolveAmVolumeWaveState(0.002f).muteStrikeProgress, 1e-6f)
        assertEquals(0f, resolveAmVolumeWaveState(1f).muteStrikeProgress, 1e-6f)
    }

    @Test
    fun `waves activate progressively along the Volume_ca ramps`() {
        val at15 = resolveAmVolumeWaveState(0.15f)
        assertEquals((0.15f - 0.01f) / (0.25f - 0.01f), at15.lowWaveAlpha, 1e-5f)
        assertEquals(0f, at15.midWaveAlpha, 1e-6f)
        assertEquals(0f, at15.highWaveAlpha, 1e-6f)

        val at50 = resolveAmVolumeWaveState(0.50f)
        assertEquals(1f, at50.lowWaveAlpha, 1e-6f)
        assertEquals((0.50f - 0.25f) / (0.60f - 0.25f), at50.midWaveAlpha, 1e-5f)
        assertEquals(0f, at50.highWaveAlpha, 1e-6f)

        val at85 = resolveAmVolumeWaveState(0.85f)
        assertEquals(1f, at85.lowWaveAlpha, 1e-6f)
        assertEquals(1f, at85.midWaveAlpha, 1e-6f)
        assertEquals((0.85f - 0.60f) / (0.92f - 0.60f), at85.highWaveAlpha, 1e-5f)

        val atFull = resolveAmVolumeWaveState(1f)
        assertEquals(1f, atFull.lowWaveAlpha, 1e-6f)
        assertEquals(1f, atFull.midWaveAlpha, 1e-6f)
        assertEquals(1f, atFull.highWaveAlpha, 1e-6f)
    }

    @Test
    fun `wave activation is monotonic and staged across the full range`() {
        var previousLow = 0f
        var previousMid = 0f
        var previousHigh = 0f
        var volume = 0f
        while (volume <= 1f) {
            val state = resolveAmVolumeWaveState(volume)
            assertTrue("low must be monotonic @ $volume", state.lowWaveAlpha >= previousLow)
            assertTrue("mid must be monotonic @ $volume", state.midWaveAlpha >= previousMid)
            assertTrue("high must be monotonic @ $volume", state.highWaveAlpha >= previousHigh)
            if (volume < AM_VOLUME_MID_WAVE_START) {
                assertEquals("mid gates before ${AM_VOLUME_MID_WAVE_START} @ $volume", 0f, state.midWaveAlpha, 1e-6f)
                assertEquals("high gates early @ $volume", 0f, state.highWaveAlpha, 1e-6f)
            }
            if (volume < AM_VOLUME_HIGH_WAVE_START) {
                assertEquals("high gates before ${AM_VOLUME_HIGH_WAVE_START} @ $volume", 0f, state.highWaveAlpha, 1e-6f)
            }
            previousLow = state.lowWaveAlpha
            previousMid = state.midWaveAlpha
            previousHigh = state.highWaveAlpha
            volume += 0.01f
        }
        assertTrue(previousLow >= 1f)
        assertTrue(previousMid >= 1f)
        assertTrue(previousHigh >= 1f)
    }

    @Test
    fun `clamped overshoot matches full volume`() {
        val overdrive = resolveAmVolumeWaveState(1.5f)
        val full = resolveAmVolumeWaveState(1f)
        assertEquals(full, overdrive)
    }

    @Test
    fun `all resolved outputs are finite and normalized`() {
        (mutedProbeVolumes + activeProbeVolumes).forEach { volume ->
            val state = resolveAmVolumeWaveState(volume)
            listOf(state.lowWaveAlpha, state.midWaveAlpha, state.highWaveAlpha, state.muteStrikeProgress)
                .forEach { value ->
                    assertTrue("output must be finite @ $volume", value.isFinite())
                    assertTrue("output must be >= 0 @ $volume", value >= 0f)
                    assertTrue("output must be <= 1 @ $volume", value <= 1f)
                }
        }
    }

    @Test
    fun `low and high volume speakers share identical physical scale and clean bounds`() {
        // Density-scaled equivalents of 14.dp x 18.dp (low) and 24.dp x 18.dp (high) at 3x density
        val lowTransform = computeAmVolumeGlyphTransform(
            canvasWidth = 42f,
            canvasHeight = 54f,
            viewportWidth = AM_VOLUME_LOW_VIEWPORT_WIDTH,
        )
        val highTransform = computeAmVolumeGlyphTransform(
            canvasWidth = 72f,
            canvasHeight = 54f,
            viewportWidth = AM_VOLUME_HIGH_VIEWPORT_WIDTH,
        )
        assertEquals(lowTransform.scale, highTransform.scale, 1e-5f)
        assertEquals(0f, lowTransform.offsetX, 1e-5f)
        assertEquals(0f, lowTransform.offsetY, 1e-5f)
        assertEquals(0f, highTransform.offsetX, 1e-5f)
        assertEquals(0f, highTransform.offsetY, 1e-5f)

        // Low speaker cone must be optically centered inside the 14-unit viewport
        val lowSpeakerCenterX = AM_VOLUME_LOW_SPEAKER_ORIGIN_X + AM_VOLUME_SPEAKER_WIDTH * 0.5f
        assertEquals(AM_VOLUME_LOW_VIEWPORT_WIDTH * 0.5f, lowSpeakerCenterX, 1e-4f)

        // High speaker cone + 3 sound waves + half stroke must fit inside 24x18 without clipping
        val outermostWaveRight = AM_VOLUME_WAVE_CENTER_X + AM_VOLUME_WAVE_RADII.last() + AM_VOLUME_WAVE_STROKE_WIDTH * 0.5f
        assertTrue("outer wave must not clip right edge: $outermostWaveRight", outermostWaveRight < AM_VOLUME_HIGH_VIEWPORT_WIDTH)
        assertTrue("speaker top must stay inside viewport", AM_VOLUME_SPEAKER_TOP_Y > 0f)
        assertTrue("speaker bottom must stay inside viewport", AM_VOLUME_SPEAKER_BOTTOM_Y < AM_VOLUME_VIEWPORT_HEIGHT)
        assertTrue("wave alpha floor keeps high icon unmistakably distinct", AM_VOLUME_WAVE_ALPHA_FLOOR >= 0.30f)
    }
}
