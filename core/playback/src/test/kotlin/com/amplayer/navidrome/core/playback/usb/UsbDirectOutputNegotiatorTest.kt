package com.amplayer.navidrome.core.playback.usb

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.crossfade.AutomixPolicy
import com.amplayer.navidrome.core.playback.crossfade.AutomixPolicyInput
import com.amplayer.navidrome.core.playback.crossfade.AutomixTransitionDecision
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.PlayPauseFadeBypassPolicy
import com.amplayer.navidrome.core.playback.dsp.PlayerGainCompositor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class UsbDirectOutputNegotiatorTest {

    @After
    fun tearDown() {
        UsbExclusiveOutputBridge.unbind()
    }

    private fun parsedCapabilities(
        vendorId: Int,
        productId: Int,
        nativeDsd: Boolean,
        rates: List<Int>,
    ): UsbDacCapabilities = requireNotNull(
        UsbAudioDescriptorParser.parse(
            rawDescriptors = if (nativeDsd) {
                UsbAudioDescriptorParserTest.buildUac2DescriptorWithPcmAndNativeDsd()
            } else {
                UsbAudioDescriptorParserTest.buildUac2DescriptorPcmOnly()
            },
            vendorId = vendorId,
            productId = productId,
            displayName = "Test USB DAC",
            uac2ClockRatesByClockId = mapOf(41 to rates),
        ),
    )

    @Test
    fun unknownDacWith352_8kPcmDefaultsToSafePcmInAutoAndFailsClosedInPreferDop() {
        val unverifiedCaps = parsedCapabilities(
            vendorId = 0x9999,
            productId = 0x1111,
            nativeDsd = false,
            rates = listOf(44_100, 48_000, 88_200, 176_400, 352_800),
        )
        assertFalse(unverifiedCaps.supportsVerifiedDop)

        // AUTO -> safe PCM on same USB DAC (never DoP!)
        val autoRes = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = true,
                sourceSampleRateHz = 2_822_400,
                sourceChannelCount = 2,
                sourceBitDepth = 1,
                capabilities = unverifiedCaps,
                connectionState = UsbExclusiveConnectionState.CONNECTED,
                dsdOutputMode = DsdOutputMode.AUTO,
            ),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, autoRes.routeKind)
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, autoRes.dsdDeliveryMode)
        assertEquals(UsbFallbackReason.DAC_UNVERIFIED_FOR_DOP, autoRes.fallbackReason)
        assertFalse(autoRes.isBitPerfect)

        // PREFER_DOP + pauseOnDirectOutputFailure=true -> pauses instead of degrading silently
        val pauseRes = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = true,
                sourceSampleRateHz = 2_822_400,
                sourceChannelCount = 2,
                sourceBitDepth = 1,
                capabilities = unverifiedCaps,
                connectionState = UsbExclusiveConnectionState.CONNECTED,
                dsdOutputMode = DsdOutputMode.PREFER_DOP,
                pauseOnDirectOutputFailure = true,
            ),
        )
        assertEquals(UsbNegotiatedRouteKind.PAUSE_ON_DIRECT_FAILURE, pauseRes.routeKind)
        assertEquals(UsbFallbackReason.DAC_UNVERIFIED_FOR_DOP, pauseRes.fallbackReason)
    }

    @Test
    fun verifiedDacSelectsNativeDsdDopAndAlwaysPcmAcrossMixedQueue() {
        val verifiedCaps = parsedCapabilities(
            vendorId = 0x20B1,
            productId = 0x3008,
            nativeDsd = true,
            rates = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000),
        )

        // Mixed queue: 44.1k PCM -> 96k PCM -> DSD64 -> DSD128 -> 44.1k PCM
        val pcm44 = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(false, 44_100, 2, 16, verifiedCaps, UsbExclusiveConnectionState.CONNECTED),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, pcm44.routeKind)
        assertEquals(44_100, pcm44.wireSampleRateHz)
        assertTrue(pcm44.isBitPerfect)

        val pcm96 = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(false, 96_000, 2, 24, verifiedCaps, UsbExclusiveConnectionState.CONNECTED),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, pcm96.routeKind)
        assertEquals(96_000, pcm96.wireSampleRateHz)
        assertTrue(pcm96.isBitPerfect)

        // DSD64 AUTO -> Native DSD (88.2 kHz U32 wire clock)
        val dsd64Native = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(true, 2_822_400, 2, 1, verifiedCaps, UsbExclusiveConnectionState.CONNECTED, DsdOutputMode.AUTO),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_NATIVE_DSD, dsd64Native.routeKind)
        assertEquals(DsdDeliveryMode.NATIVE_DSD, dsd64Native.dsdDeliveryMode)
        assertEquals(88_200, dsd64Native.wireSampleRateHz)
        assertTrue(dsd64Native.requiresDspAndGainBypass)
        assertTrue(dsd64Native.isBitPerfect)

        // DSD128 PREFER_DOP -> DoP (352.8 kHz carrier, lock status unknown)
        val dsd128Dop = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(true, 5_644_800, 2, 1, verifiedCaps, UsbExclusiveConnectionState.CONNECTED, DsdOutputMode.PREFER_DOP),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_DOP, dsd128Dop.routeKind)
        assertEquals(DsdDeliveryMode.DOP, dsd128Dop.dsdDeliveryMode)
        assertEquals(352_800, dsd128Dop.wireSampleRateHz)
        assertTrue(dsd128Dop.requiresDspAndGainBypass)
        assertFalse(dsd128Dop.dacLockStatusKnown)

        // ALWAYS_PCM converts DSD to PCM cleanly
        val alwaysPcm = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(true, 2_822_400, 2, 1, verifiedCaps, UsbExclusiveConnectionState.CONNECTED, DsdOutputMode.ALWAYS_PCM),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, alwaysPcm.routeKind)
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, alwaysPcm.dsdDeliveryMode)
        assertEquals(UsbFallbackReason.USER_SELECTED_ALWAYS_PCM, alwaysPcm.fallbackReason)
    }

    @Test
    fun enforcesPluginBitPerfectCapabilityEqFallbackAndRateLimits() {
        val verified176Only = parsedCapabilities(
            vendorId = 0x20B1,
            productId = 0x3008,
            nativeDsd = false,
            rates = listOf(44_100, 88_200, 176_400),
        )

        // DSD128 requires 352.8 kHz carrier -> fails closed with exact missing rate
        val missing352 = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(true, 5_644_800, 2, 1, verified176Only, UsbExclusiveConnectionState.CONNECTED, DsdOutputMode.PREFER_DOP),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, missing352.routeKind)
        assertEquals(UsbFallbackReason.UNSUPPORTED_SAMPLE_RATE, missing352.fallbackReason)
        assertTrue(missing352.fallbackDetail?.contains("352.8 kHz") == true)

        // DRM / plugin sourceSupportsBitPerfect=false degrades gracefully
        val drmSource = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = true,
                sourceSampleRateHz = 2_822_400,
                sourceChannelCount = 2,
                sourceBitDepth = 1,
                capabilities = verified176Only,
                connectionState = UsbExclusiveConnectionState.CONNECTED,
                dsdOutputMode = DsdOutputMode.PREFER_DOP,
                sourceSupportsBitPerfect = false,
            ),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, drmSource.routeKind)
        assertEquals(UsbFallbackReason.SOURCE_NOT_BIT_PERFECT, drmSource.fallbackReason)

        // Active EQ on USB Exclusive PCM keeps USB Exclusive active while honestly marking bitPerfect=false
        val eqPcm = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = false,
                sourceSampleRateHz = 44_100,
                sourceChannelCount = 2,
                sourceBitDepth = 16,
                capabilities = verified176Only,
                connectionState = UsbExclusiveConnectionState.CONNECTED,
                hasActiveDspOrEq = true,
            ),
        )
        assertTrue(eqPcm.isUsbExclusiveActive)
        assertFalse(eqPcm.isBitPerfect)
        assertEquals(UsbFallbackReason.EQ_OR_DSP_ENABLED, eqPcm.fallbackReason)

        // Active EQ on DSD falls back to PCM with EQ_OR_DSP_ENABLED
        val eqDsd = UsbDirectOutputNegotiator.negotiate(
            UsbNegotiationRequest(
                isDsdSource = true,
                sourceSampleRateHz = 2_822_400,
                sourceChannelCount = 2,
                sourceBitDepth = 1,
                capabilities = verified176Only,
                connectionState = UsbExclusiveConnectionState.CONNECTED,
                dsdOutputMode = DsdOutputMode.PREFER_DOP,
                hasActiveDspOrEq = true,
            ),
        )
        assertEquals(UsbNegotiatedRouteKind.USB_PCM, eqDsd.routeKind)
        assertEquals(UsbFallbackReason.EQ_OR_DSP_ENABLED, eqDsd.fallbackReason)
    }

    @Test
    fun activeDirectDsdOrDopEnforcesFailClosedDspFadeGainAndAutomixBypass() {
        UsbExclusiveOutputBridge.onUsbStreamTelemetry(
            UsbExclusiveStreamTelemetry(
                deviceKey = "usb:20b1:3008:uac2",
                deviceName = "Reference DAC",
                connectionState = UsbExclusiveConnectionState.PLAYING,
                routeKind = UsbNegotiatedRouteKind.USB_NATIVE_DSD,
                dsdDeliveryMode = DsdDeliveryMode.NATIVE_DSD,
                wireSampleRateHz = 88_200,
                wireBitDepth = 32,
                wireChannels = 2,
                isBitPerfect = true,
                dacLockStatusKnown = true,
            ),
        )
        assertTrue(UsbExclusiveOutputBridge.isDirectDsdOrDopActive)

        // 1. 32-band PEQ / DSP chain is strictly bypassed
        val dspChain = DspProcessorChain()
        dspChain.applySettings(
            DspSettings(
                parametricEq = ParametricEqSettings(
                    enabled = true,
                    bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 6.0)),
                ),
            ),
            directBypass = false,
        )
        assertTrue(dspChain.isDirectBypassed)
        assertFalse(dspChain.hasActiveStage)

        // 2. Play/Pause fade policy is strictly bypassed
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = PlaybackSettings(playPauseFadeEnabled = true, directBypass = false),
                sourceCapabilities = null,
                activeDsdDeliveryMode = DsdDeliveryMode.NATIVE_DSD,
                isDopAllowedNow = false,
                activeMixerStatus = null,
            ),
        )

        // 3. PlayerGainCompositor forces unity gain (1.0f) so sleep timer/fade cannot attenuate wire data
        var appliedVol = -1f
        val compositor = PlayerGainCompositor(onVolumeApplied = { appliedVol = it })
        assertEquals(1f, compositor.setSleepTimerGain(null, 0.25f), 0f)
        assertEquals(1f, appliedVol, 0f)

        // 4. Crossfade / Automix is strictly bypassed
        val song = Song(id = "s1", serverId = ServerId("local:music"), title = "A", displayArtist = "X")
        val nextSong = Song(id = "s2", serverId = ServerId("local:music"), title = "B", displayArtist = "Y")
        val automix = AutomixPolicy.evaluate(
            AutomixPolicyInput(
                mode = CrossfadeMode.AUTOMIX,
                fixedCrossfadeDurationSec = 6,
                currentSong = song,
                nextSong = nextSong,
                isShuffleEnabled = true,
            ),
        )
        assertTrue(automix is AutomixTransitionDecision.NativeGapless)
        assertNotNull(automix)
    }
}
