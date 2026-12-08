package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.playback.BitPerfectPcmFormat
import com.amplayer.navidrome.core.playback.DsdDeliveryObservation
import com.amplayer.navidrome.core.playback.FFMPEG_AUDIO_RENDERER
import com.amplayer.navidrome.core.playback.MEDIA_CODEC_AUDIO_RENDERER
import com.amplayer.navidrome.core.playback.PlaybackOutputDeviceCapabilities
import com.amplayer.navidrome.core.playback.directLosslessCapabilities
import com.amplayer.navidrome.core.playback.media.dsd.DsdExtractor
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class UsbDacDecodingAndOutputTest {

    @Test
    fun usbDacContainerPromotionMatchesBitPerfectIntegerEncodings() {
        val bp32Only = PlaybackOutputDeviceCapabilities(
            deviceId = 42,
            category = AudioDeviceCategory.USB_DAC,
            supportedSampleRatesHz = listOf(44_100, 48_000, 96_000, 192_000),
            supportedPcmEncodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_32BIT),
            supportedBitDepths = listOf(16, 32),
            supportsBitPerfectMixer = true,
            bitPerfectFormats = listOf(
                BitPerfectPcmFormat(96_000, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO),
            ),
        )
        assertEquals(
            listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_16BIT),
            PcmOutputProvider.selectOutputEncodings(
                C.ENCODING_PCM_16BIT, 96_000, AudioFormat.CHANNEL_OUT_STEREO, bp32Only,
            ).toList(),
        )
        assertEquals(
            listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT),
            PcmOutputProvider.selectOutputEncodings(
                C.ENCODING_PCM_24BIT, 96_000, AudioFormat.CHANNEL_OUT_STEREO, bp32Only,
            ).toList(),
        )
        assertEquals(
            listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT),
            PcmOutputProvider.selectOutputEncodings(
                C.ENCODING_PCM_FLOAT, 96_000, AudioFormat.CHANNEL_OUT_STEREO, bp32Only,
            ).toList(),
        )
        assertTrue(shouldPreferPcm32ForUsbDac(bp32Only))

        // Speaker / non-USB never alters encoding order.
        val speaker = bp32Only.copy(category = AudioDeviceCategory.SPEAKER)
        assertEquals(
            listOf(C.ENCODING_PCM_16BIT),
            PcmOutputProvider.selectOutputEncodings(
                C.ENCODING_PCM_16BIT, 96_000, AudioFormat.CHANNEL_OUT_STEREO, speaker,
            ).toList(),
        )
        assertFalse(shouldPreferPcm32ForUsbDac(speaker))
    }

    @Test
    fun pcm16BitExactWideningTo24And32BitPreservesExactValues() {
        val input16 = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x1234.toShort())
            putShort((-0x1000).toShort())
            flip()
        }
        val written32 = mutableListOf<Int>()
        val delegate32 = proxy<AudioOutput> { _, args ->
            val buf = args[0] as ByteBuffer
            while (buf.remaining() >= 4) written32 += buf.int
            true
        }
        val chain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) }
        val out32 = PcmDspOutput(delegate32, chain, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_MONO)
        assertTrue(out32.write(input16, 1, 0L))
        assertEquals(listOf(0x12340000, -0x10000000), written32)

        input16.rewind()
        val written24 = mutableListOf<Byte>()
        val delegate24 = proxy<AudioOutput> { _, args ->
            val buf = args[0] as ByteBuffer
            while (buf.hasRemaining()) written24 += buf.get()
            true
        }
        val out24 = PcmDspOutput(delegate24, chain, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, AudioFormat.CHANNEL_OUT_MONO)
        assertTrue(out24.write(input16, 1, 0L))
        // LE 24-bit: [0x00, lowByte, highByte]
        assertArrayEquals(
            byteArrayOf(0x00, 0x34, 0x12, 0x00, 0x00, 0xF0.toByte()),
            written24.toByteArray(),
        )
    }

    @Test
    fun fallbackSampleRateSelectionHandlesHiResAndSimgotDew0Profiles() {
        val simgotDew0 = listOf(44_100, 48_000, 96_000, 192_000)
        // 384 kHz -> exact 2x divisor 192 kHz first
        assertEquals(192_000, PcmResampler.selectFallbackSampleRates(384_000, simgotDew0).first())
        // 352.8 kHz on SIMGOT DEW0 -> preserves hi-res 192 kHz before 96/44.1 kHz
        val dxdOnDew0 = PcmResampler.selectFallbackSampleRates(352_800, simgotDew0)
        assertEquals(192_000, dxdOnDew0[0])
        assertEquals(96_000, dxdOnDew0[1])
        assertEquals(44_100, dxdOnDew0[2])
        // 352.8 kHz on full UAC2 DAC -> exact 2x divisor 176.4 kHz first
        val fullUac2 = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
        assertEquals(176_400, PcmResampler.selectFallbackSampleRates(352_800, fullUac2).first())
        // 8 kHz on 44.1/48 kHz DAC -> exact integer multiple 48 kHz first
        assertEquals(48_000, PcmResampler.selectFallbackSampleRates(8_000, listOf(44_100, 48_000)).first())
    }

    @Test
    fun pcmResamplerPreservesDcAndSineWaveAcrossDecimationAndRationalRatios() {
        for ((inRate, outRate) in listOf(384_000 to 192_000, 352_800 to 192_000)) {
            val resampler = PcmResampler(inRate, outRate, channelCount = 2)
            val inFrames = 512
            val dcInput = FloatArray(inFrames * 2) { if (it % 2 == 0) 0.5f else -0.25f }
            val dcOutput = FloatArray(resampler.maxOutputFrames(inFrames) * 2)
            val produced = resampler.process(dcInput, inFrames, dcOutput)
            assertTrue("Expected output frames for $inRate->$outRate", produced > 100)
            // After initial filter settling (first 24 frames), DC must match within 1e-4
            for (f in 24 until produced - 4) {
                assertEquals(0.5f, dcOutput[f * 2], 1e-4f)
                assertEquals(-0.25f, dcOutput[f * 2 + 1], 1e-4f)
            }

            resampler.reset()
            val sineIn = FloatArray(inFrames * 2) { idx ->
                val frame = idx / 2
                (0.75 * sin(2.0 * PI * 1_000.0 * frame / inRate)).toFloat()
            }
            val sineOut = FloatArray(resampler.maxOutputFrames(inFrames) * 2)
            val sineFrames = resampler.process(sineIn, inFrames, sineOut)
            var peak = 0f
            for (f in 24 until sineFrames) {
                peak = maxOf(peak, abs(sineOut[f * 2]))
            }
            assertEquals(0.75f, peak, 0.02f)
        }
    }

    @Test
    fun pcmOutputProviderFallsBackToResampledOutputWhenSinkRejects384kHz() {
        val simgotCaps = PlaybackOutputDeviceCapabilities(
            deviceId = 3201,
            category = AudioDeviceCategory.USB_DAC,
            supportedSampleRatesHz = listOf(44_100, 48_000, 96_000, 192_000),
            supportedPcmEncodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT),
        )
        val openedRates = mutableListOf<Int>()
        var totalWrittenBytes = 0
        val delegate = proxy<AudioOutputProvider> { method, args ->
            when (method) {
                "getFormatSupport" -> {
                    val cfg = args[0] as AudioOutputProvider.FormatConfig
                    val level = if (cfg.format.sampleRate <= 192_000) {
                        AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY
                    } else {
                        AudioOutputProvider.FORMAT_UNSUPPORTED
                    }
                    AudioOutputProvider.FormatSupport.Builder().setFormatSupportLevel(level).build()
                }
                "getOutputConfig" -> {
                    val cfg = args[0] as AudioOutputProvider.FormatConfig
                    if (cfg.format.sampleRate > 192_000) throw AudioOutputProvider.ConfigurationException("unsupported rate")
                    AudioOutputProvider.OutputConfig.Builder()
                        .setEncoding(cfg.format.pcmEncoding)
                        .setSampleRate(cfg.format.sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setBufferSize(8192)
                        .build()
                }
                "getAudioOutput" -> {
                    val cfg = args[0] as AudioOutputProvider.OutputConfig
                    openedRates += cfg.sampleRate
                    if (cfg.sampleRate > 192_000) throw AudioOutputProvider.InitializationException()
                    proxy<AudioOutput> { m, a ->
                        if (m == "write") {
                            val b = a[0] as ByteBuffer
                            totalWrittenBytes += b.remaining()
                            b.position(b.limit())
                            true
                        } else {
                            null
                        }
                    }
                }
                else -> null
            }
        }
        val minBuf: (Int, Int, Int) -> Int = { rate, _, _ -> if (rate <= 192_000) 4096 else -2 }
        val provider = PcmOutputProvider(
            delegate = delegate,
            dspChain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) },
            minBufferSize = minBuf,
            capabilitiesProvider = { simgotCaps },
        )
        val format384 = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(384_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build()
        assertTrue(provider.supportsNativeInteger(format384))
        val formatSupport = provider.getFormatSupport(AudioOutputProvider.FormatConfig.Builder(format384).build())
        assertEquals(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY, formatSupport.supportLevel)

        val outCfg = provider.getOutputConfig(AudioOutputProvider.FormatConfig.Builder(format384).build())
        assertEquals(384_000, outCfg.sampleRate)
        assertEquals(C.ENCODING_PCM_24BIT, outCfg.encoding)

        val audioOutput = provider.getAudioOutput(outCfg)
        assertEquals(listOf(192_000), openedRates)
        val actualTrack = provider.actualTrackConfig(
            AudioTrackConfig(C.ENCODING_PCM_24BIT, 384_000, AudioFormat.CHANNEL_OUT_STEREO, false, false, outCfg.bufferSize),
        )
        assertEquals(192_000, actualTrack.sampleRate)

        // Feed 256 stereo 24-bit frames at 384 kHz -> expect ~128 stereo frames at 192 kHz (128 * 6 = 768 bytes)
        val pcmIn = ByteBuffer.allocateDirect(256 * 6).order(ByteOrder.LITTLE_ENDIAN)
        repeat(256 * 6) { pcmIn.put(0x20) }
        pcmIn.flip()
        assertTrue(audioOutput.write(pcmIn, 1, 0L))
        assertEquals(0, pcmIn.remaining())
        assertTrue("Expected resampled bytes written, got $totalWrittenBytes", totalWrittenBytes in 600..900)
    }

    @Test
    fun dopSinkWriteGuardForwardsUntouchedWhenSafeAndMutesImmediatelyOnInvalidation() {
        var dopAllowed = true
        var invalidations = 0
        val written = mutableListOf<Byte>()
        val delegate = proxy<AudioOutput> { method, args ->
            check(method == "write")
            val b = args[0] as ByteBuffer
            while (b.hasRemaining()) written += b.get()
            true
        }
        val chain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) }
        val output = PcmDspOutput(
            delegate = delegate,
            dspChain = chain,
            inputEncoding = C.ENCODING_PCM_24BIT,
            outputEncoding = C.ENCODING_PCM_24BIT,
            channelMask = AudioFormat.CHANNEL_OUT_STEREO,
            inputSampleRateHz = 176_400,
            outputSampleRateHz = 176_400,
            isDopStream = true,
            dopWriteAllowed = { dopAllowed },
            onDopSinkInvalidated = { invalidations++ },
        )

        val dopFrame = byteArrayOf(0x48, 0x01, 0x05, 0x12, 0x80.toByte(), 0x05)
        val first = ByteBuffer.allocateDirect(dopFrame.size).apply { put(dopFrame); flip() }
        assertTrue(output.write(first, 1, 0L))
        assertArrayEquals(dopFrame, written.toByteArray())
        assertEquals(0, invalidations)

        // Trip gate mid-stream (simulating buffered SampleQueue DoP packets after unplug / Direct-off)
        dopAllowed = false
        written.clear()
        val second = ByteBuffer.allocateDirect(dopFrame.size).apply { put(dopFrame); flip() }
        assertTrue(output.write(second, 1, 10L))
        assertArrayEquals(ByteArray(dopFrame.size) { 0 }, written.toByteArray())
        assertEquals(1, invalidations)

        // Remains latched muted on subsequent writes without firing callback again.
        dopAllowed = true
        written.clear()
        val third = ByteBuffer.allocateDirect(dopFrame.size).apply { put(dopFrame); flip() }
        assertTrue(output.write(third, 1, 20L))
        assertArrayEquals(ByteArray(dopFrame.size) { 0 }, written.toByteArray())
        assertEquals(1, invalidations)
    }

    @Test
    fun silentTruncationGuardAndDirectLosslessFfmpegPriorityWorkCorrectly() {
        val handled = RendererCapabilities.create(C.FORMAT_HANDLED)
        assertTrue(
            shouldRejectTruncatedPlatformOutput(
                sourceBitDepth = 24,
                outputPcmEncoding = C.ENCODING_PCM_16BIT,
                cryptoType = C.CRYPTO_TYPE_NONE,
                drmInitDataPresent = false,
                supportsHighPrecisionSink = { true },
                ffmpegSupport = { handled },
            ),
        )
        assertFalse(
            shouldRejectTruncatedPlatformOutput(
                sourceBitDepth = 16,
                outputPcmEncoding = C.ENCODING_PCM_16BIT,
                cryptoType = C.CRYPTO_TYPE_NONE,
                drmInitDataPresent = false,
                supportsHighPrecisionSink = { true },
                ffmpegSupport = { handled },
            ),
        )
        assertFalse(
            shouldRejectTruncatedPlatformOutput(
                sourceBitDepth = 24,
                outputPcmEncoding = C.ENCODING_PCM_FLOAT,
                cryptoType = C.CRYPTO_TYPE_NONE,
                drmInitDataPresent = false,
                supportsHighPrecisionSink = { true },
                ffmpegSupport = { handled },
            ),
        )

        var detectedBits = 0
        val noopSink = proxy<AudioSink> { _, _ -> null }
        val pcm24Sink = CodecPcm24AudioSink(noopSink) { detectedBits = it }.apply { sourceBitDepth = 24 }
        val truncated16 = AudioSinkConfig.Builder(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(96_000)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_16BIT)
                .build(),
        ).build()
        pcm24Sink.configure(truncated16)
        assertTrue(pcm24Sink.wasSilentlyTruncated)
        assertEquals(24, detectedBits)

        // Direct/USB DAC mode routes 16/24/32-bit lossless integer formats with headers to FFmpeg.
        val flac24Info = ByteBuffer.allocate(34).putInt(10, (96_000 shl 12) or (1 shl 9) or (23 shl 4)).array()
        val flac24 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setInitializationData(listOf(flac24Info)).build()
        val flac16Info = ByteBuffer.allocate(34).putInt(10, (44_100 shl 12) or (1 shl 9) or (15 shl 4)).array()
        val flac16 = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setInitializationData(listOf(flac16Info)).build()
        val caps = arrayOf(
            rendererCaps(MEDIA_CODEC_AUDIO_RENDERER, C.FORMAT_HANDLED),
            rendererCaps(FFMPEG_AUDIO_RENDERER, C.FORMAT_HANDLED),
        )
        val masked = directLosslessCapabilities(caps)
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, RendererCapabilities.getFormatSupport(masked[0].supportsFormat(flac24)))
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, RendererCapabilities.getFormatSupport(masked[0].supportsFormat(flac16)))
    }

    @Test
    fun dsdTargetPcmRateAdaptsToConnectedUsbDacSupportedRates() {
        val simgotDew0 = listOf(44_100, 48_000, 96_000, 192_000)
        // DSD64 (2.8224 MHz) -> 44.1 kHz (64x exact) since SIMGOT DEW0 lacks 88.2 kHz
        assertEquals(44_100 to 8, DsdExtractor.resolveTargetPcmRate(2_822_400, simgotDew0))
        // DSD128 (5.6448 MHz) -> 44.1 kHz (128x exact) since SIMGOT DEW0 lacks 176.4/88.2 kHz
        assertEquals(44_100 to 16, DsdExtractor.resolveTargetPcmRate(5_644_800, simgotDew0))
        // DSD64 48k family (3.072 MHz) -> 96 kHz (32x exact)
        assertEquals(96_000 to 4, DsdExtractor.resolveTargetPcmRate(3_072_000, simgotDew0))
        // DSD128 on UAC1 96 kHz DAC -> 88.2 kHz (64x exact) instead of unsupported 176.4 kHz
        val uac1 = listOf(44_100, 48_000, 88_200, 96_000)
        assertEquals(88_200 to 8, DsdExtractor.resolveTargetPcmRate(5_644_800, uac1))
        // DSD256 on 384 kHz UAC2 DAC -> 352.8 kHz (32x exact)
        val uac2HiRes = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000)
        assertEquals(352_800 to 4, DsdExtractor.resolveTargetPcmRate(11_289_600, uac2HiRes))
    }

    @Test
    fun resampledPcmDspOutputReportsInputSampleRateScaledBufferAndDrainsCleanlyAtEos() {
        var delegateAcceptedBytes = 0L
        var delegatePositionUs = 0L
        var stopCalled = false
        val delegate = proxy<AudioOutput> { method, args ->
            when (method) {
                "write" -> {
                    val b = args[0] as ByteBuffer
                    delegateAcceptedBytes += b.remaining()
                    b.position(b.limit())
                    true
                }
                "getSampleRate" -> 192_000
                "getBufferSizeInFrames" -> 2048L
                "getPositionUs" -> delegatePositionUs
                "stop" -> {
                    stopCalled = true
                    null
                }
                "flush" -> null
                else -> null
            }
        }
        val chain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) }
        val output = PcmDspOutput(
            delegate = delegate,
            dspChain = chain,
            inputEncoding = C.ENCODING_PCM_24BIT,
            outputEncoding = C.ENCODING_PCM_24BIT,
            channelMask = AudioFormat.CHANNEL_OUT_STEREO,
            inputSampleRateHz = 384_000,
            outputSampleRateHz = 192_000,
        )
        assertEquals(384_000, output.sampleRate)
        assertEquals(4096L, output.bufferSizeInFrames)

        // Write 513 stereo 24-bit frames at 384 kHz (odd count exercises microsecond rounding at EOS).
        val writtenInputFrames = 513L
        val pcmIn = ByteBuffer.allocateDirect((writtenInputFrames * 6).toInt()).order(ByteOrder.LITTLE_ENDIAN)
        repeat((writtenInputFrames * 6).toInt()) { pcmIn.put(0x10) }
        pcmIn.flip()
        assertTrue(output.write(pcmIn, 1, 0L))
        val bytesBeforeStop = delegateAcceptedBytes

        output.stop()
        assertTrue(stopCalled)
        assertTrue("Expected resampler tail frames flushed on stop()", delegateAcceptedBytes > bytesBeforeStop)

        val acceptedOutFrames = delegateAcceptedBytes / 6L
        // Before delegate finishes draining, position stays below input duration.
        delegatePositionUs = Util.sampleCountToDurationUs(acceptedOutFrames / 2, 192_000)
        assertTrue(Util.durationUsToSampleCount(output.positionUs, output.sampleRate) < writtenInputFrames)

        // Once delegate plays out all accepted output frames, Media3 sees all writtenInputFrames played.
        delegatePositionUs = Util.sampleCountToDurationUs(acceptedOutFrames, 192_000)
        val reportedPlayedFrames = Util.durationUsToSampleCount(output.positionUs, output.sampleRate)
        assertTrue(
            "Expected playedFrames ($reportedPlayedFrames) >= writtenInputFrames ($writtenInputFrames)",
            reportedPlayedFrames >= writtenInputFrames,
        )

        // Flush resets EOS tracking cleanly.
        output.flush()
        delegatePositionUs = 100L
        assertEquals(100L, output.positionUs)
    }

    @Test
    fun pcmDspOutputRejectsUnsafeDopAndResampledReuse() {
        val delegate = proxy<AudioOutput> { method, _ ->
            if (method == "canReuseAudioOutput") true else null
        }
        val chain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) }
        val cfg = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_24BIT)
            .setSampleRate(176_400)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(8192)
            .build()
        val normalFormatCfg = AudioOutputProvider.FormatConfig.Builder(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(176_400)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_24BIT)
                .build(),
        ).build()
        val dopFormatCfg = AudioOutputProvider.FormatConfig.Builder(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setSampleRate(176_400)
                .setChannelCount(2)
                .setPcmEncoding(C.ENCODING_PCM_24BIT)
                .setCustomData(DsdDeliveryObservation(DsdDeliveryMode.DOP, 2_822_400))
                .build(),
        ).build()

        var nextIsDopFlag = false
        val normalOut = PcmDspOutput(
            delegate = delegate,
            dspChain = chain,
            inputEncoding = C.ENCODING_PCM_24BIT,
            outputEncoding = C.ENCODING_PCM_24BIT,
            channelMask = AudioFormat.CHANNEL_OUT_STEREO,
            inputSampleRateHz = 176_400,
            outputSampleRateHz = 176_400,
            isDopStream = false,
            isNextStreamDop = { nextIsDopFlag },
        )
        assertTrue(normalOut.canReuseAudioOutput(cfg, normalFormatCfg, cfg))
        assertFalse(normalOut.canReuseAudioOutput(cfg, dopFormatCfg, cfg))
        nextIsDopFlag = true
        assertFalse(normalOut.canReuseAudioOutput(cfg, normalFormatCfg, cfg))

        val dopOut = PcmDspOutput(
            delegate = delegate,
            dspChain = chain,
            inputEncoding = C.ENCODING_PCM_24BIT,
            outputEncoding = C.ENCODING_PCM_24BIT,
            channelMask = AudioFormat.CHANNEL_OUT_STEREO,
            inputSampleRateHz = 176_400,
            outputSampleRateHz = 176_400,
            isDopStream = true,
        )
        assertFalse(dopOut.canReuseAudioOutput(cfg, normalFormatCfg, cfg))
        assertFalse(dopOut.canReuseAudioOutput(cfg, dopFormatCfg, cfg))

        val resampledOut = PcmDspOutput(
            delegate = delegate,
            dspChain = chain,
            inputEncoding = C.ENCODING_PCM_24BIT,
            outputEncoding = C.ENCODING_PCM_24BIT,
            channelMask = AudioFormat.CHANNEL_OUT_STEREO,
            inputSampleRateHz = 384_000,
            outputSampleRateHz = 192_000,
        )
        assertFalse(resampledOut.canReuseAudioOutput(cfg, normalFormatCfg, cfg))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pcmResamplerRejectsUndersizedOutputBuffer() {
        val resampler = PcmResampler(384_000, 192_000, channelCount = 2)
        resampler.process(FloatArray(128 * 2), 128, FloatArray(4))
    }

    private fun rendererCaps(name: String, support: Int): RendererCapabilities = object : RendererCapabilities {
        override fun getName(): String = name
        override fun getTrackType(): Int = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(support)
        override fun supportsMixedMimeTypeAdaptation(): Int = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }

    private inline fun <reified T> proxy(crossinline handler: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            handler(method.name, args ?: emptyArray())
        } as T
}
