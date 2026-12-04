package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ChannelMappingAudioProcessor
import androidx.media3.exoplayer.audio.TrimmingAudioProcessor
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.google.common.collect.ImmutableList
import com.google.common.primitives.ImmutableIntArray
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegerPcmPipelineTest {
    @Test
    fun s24FallsBackToLosslesslyWidenedS32AcrossOddShortWrites() {
        val attempts = mutableListOf<Int>()
        val written = mutableListOf<Byte>()
        val delegate = proxy<AudioOutputProvider> { name, args ->
            check(name == "getAudioOutput")
            val encoding = (args[0] as AudioOutputProvider.OutputConfig).encoding
            attempts += encoding
            if (encoding == C.ENCODING_PCM_24BIT) throw AudioOutputProvider.InitializationException()
            proxy<AudioOutput> { method, writeArgs ->
                check(method == "write")
                val data = writeArgs[0] as ByteBuffer
                written += data.get()
                !data.hasRemaining()
            }
        }
        val chain = DspProcessorChain().apply { applySettings(DspSettings(), directBypass = true) }
        val provider = PcmOutputProvider(delegate, chain, { _, _, _ -> 256 })
        val output = provider.getAudioOutput(outputConfig(C.ENCODING_PCM_24BIT))
        val input = pcm(byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x7f, 0x80.toByte()))
        for (writtenBytes in 1..7) {
            assertFalse(output.write(input, 1, 10))
            assertEquals(writtenBytes / 4 * 3, input.position())
        }
        assertTrue(output.write(input, 1, 10))
        assertArrayEquals(byteArrayOf(0, 0x12, 0x34, 0x56, 0, 0x78, 0x7f, 0x80.toByte()), written.toByteArray())
        assertEquals(listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT), attempts)
    }

    @Test
    fun rejectedPcm16NeverReachesPlatformConfiguration() {
        val delegate = proxy<AudioOutputProvider> { _, _ -> error("Platform configuration must not be called") }
        val provider = PcmOutputProvider(delegate, DspProcessorChain(), { _, _, _ -> -2 })
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT)) {
            assertThrows(AudioOutputProvider.ConfigurationException::class.java) {
                provider.getOutputConfig(AudioOutputProvider.FormatConfig.Builder(format(encoding)).build())
            }
            assertThrows(AudioOutputProvider.InitializationException::class.java) {
                provider.getAudioOutput(outputConfig(encoding))
            }
        }
    }

    @Test
    fun runtimeDirectToggleFinishesPartialRawFrameAndUsesDspOnNextBuffer() {
        val written = mutableListOf<Byte>()
        var writeLimit = 1
        val delegate = proxy<AudioOutput> { _, args ->
            val buffer = args[0] as ByteBuffer
            repeat(minOf(buffer.remaining(), writeLimit)) { written += buffer.get() }
            !buffer.hasRemaining()
        }
        val chain = DspProcessorChain().apply {
            replayGain.setLinearGain(0.5)
            applySettings(DspSettings(), directBypass = true)
        }
        val output = PcmDspOutput(delegate, chain, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_MONO)
        val raw = pcm(byteArrayOf(1, 2, 3, 4))
        assertFalse(output.write(raw, 1, 0))
        chain.applySettings(DspSettings(), directBypass = false)
        writeLimit = Int.MAX_VALUE
        assertTrue(output.write(raw, 1, 0))
        assertTrue(output.write(pcm(byteArrayOf(0, 0, 0, 0x40)), 1, 1))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 0, 0, 0, 0x20), written.toByteArray())
    }

    @Test
    fun nativeOutputForwardsTheSameBufferAndVolumeWithUnityGainOrDirect() {
        val encodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
        for (direct in listOf(false, true)) {
            val chain = DspProcessorChain().apply {
                replayGain.setLinearGain(if (direct) 0.5 else 1.0)
                applySettings(DspSettings(mono = direct, dither = DitherMode.TPDF), directBypass = direct)
            }
            for (encoding in encodings) {
                val bytes = ByteArray(Util.getPcmFrameSize(encoding, 2)) { (it * 37 + 1).toByte() }
                val input = pcm(bytes)
                val written = mutableListOf<Byte>()
                var volume = 1f
                val delegate = proxy<AudioOutput> { method, args ->
                    when (method) {
                        "write" -> {
                            val data = args[0] as ByteBuffer
                            assertSame(input, data)
                            assertEquals(7, args[1])
                            assertEquals(89L, args[2])
                            written += data.get()
                            !data.hasRemaining()
                        }
                        "setVolume" -> Unit.also { volume = args[0] as Float }
                        else -> error("Unexpected output call $method")
                    }
                }
                val output = PcmDspOutput(delegate, chain, encoding, encoding, AudioFormat.CHANNEL_OUT_STEREO)
                output.setVolume(0.25f)
                repeat(bytes.size - 1) { assertFalse(output.write(input, 7, 89)) }
                assertTrue(output.write(input, 7, 89))
                assertArrayEquals(bytes, written.toByteArray())
                assertEquals(0.25f, volume, 0f)
            }
        }
    }

    @Test
    fun directPcm32NarrowingRoundsExactlyAndDoesNotRunGainOrDither() {
        val input = ByteBuffer.allocateDirect(6 * Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(Int.MIN_VALUE).putInt(Int.MAX_VALUE)
            putInt(0x40007fff).putInt(0x40008000)
            putInt(-0x40008001).putInt(-0x40008000)
            flip()
        }
        val written = mutableListOf<Short>()
        val delegate = proxy<AudioOutput> { _, args ->
            val data = args[0] as ByteBuffer
            written += data.short
            !data.hasRemaining()
        }
        val chain = DspProcessorChain().apply {
            replayGain.setLinearGain(0.5)
            applySettings(DspSettings(dither = DitherMode.TPDF), directBypass = true)
        }
        val output = PcmDspOutput(delegate, chain, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_MONO)
        for (samples in 1..5) {
            assertFalse(output.write(input, 1, 0))
            assertEquals(samples * Int.SIZE_BYTES, input.position())
        }
        assertTrue(output.write(input, 1, 0))
        assertEquals(listOf<Short>(Short.MIN_VALUE, Short.MAX_VALUE, 16384, 16385, -16385, -16384), written)
    }

    @Test
    fun pcm16StagesKeepHeadroomAndQuantizeOnlyOnce() {
        var sample: Short = 0
        val delegate = proxy<AudioOutput> { _, args ->
            sample = (args[0] as ByteBuffer).short
            true
        }
        val chain = DspProcessorChain().apply {
            replayGain.setLinearGain(2.0)
            applySettings(DspSettings(parametricEq = ParametricEqSettings(enabled = true, preampDb = -6.020599913)), false)
            configureStages(RATE, 1)
        }
        val output = PcmDspOutput(delegate, chain, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_MONO)
        assertTrue(output.write(pcm(byteArrayOf(0, 0x60)), 1, 0))
        assertEquals(0x6000.toShort(), sample)
    }

    @Test
    fun incompletePackedStereoFrameIsRejectedBeforePackingOrWriting() {
        val fixture = Fixture()
        fixture.sink.configure(AudioSink.AudioSinkConfig.Builder(format(C.ENCODING_PCM_24BIT, channels = 2)).build())
        for (size in listOf(3, 5, 7)) {
            val input = pcm(ByteArray(size))
            val error = assertThrows(AudioSink.WriteException::class.java) { fixture.sink.handleBuffer(input, 0, 1) }
            assertEquals(android.media.AudioTrack.ERROR_BAD_VALUE, error.errorCode)
            assertEquals(0, input.position())
            assertTrue(fixture.outputs.isEmpty())
        }
    }

    @Test
    fun packedPcm24AndPcm32KeepOriginalBufferThroughCarrierAndRestore() {
        for (encoding in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            for (map in listOf(null, ImmutableIntArray.of(0, 1))) {
                val fixture = Fixture()
                val format = format(encoding, channels = 2)
                fixture.sink.configure(AudioSink.AudioSinkConfig.Builder(format).setOutputChannelMapping(map).build())
                val bytes = ByteArray(Util.getPcmFrameSize(encoding, 2) * 2) { (it + 1).toByte() }
                val input = pcm(bytes)
                fixture.writeLimit = 1
                assertFalse(fixture.sink.handleBuffer(input, 0, 1))
                assertSame(input, fixture.backendInput)
                assertSame(input, fixture.pipelineOutput)
                assertEquals(1, input.position())
                fixture.writeLimit = Int.MAX_VALUE
                assertTrue(fixture.sink.handleBuffer(input, 0, 1))
                assertEquals(AudioProcessor.AudioFormat(RATE, 2, encoding), fixture.outputFormat)
                assertArrayEquals(bytes, fixture.outputs.single().second.toByteArray())
            }
        }
    }

    @Test
    fun packedPcm24ClipAndEncoderPaddingDiscardWholeFrames() {
        val fixture = Fixture()
        val packed = format(C.ENCODING_PCM_24BIT, channels = 2).buildUpon()
            .setEncoderDelay(1).setEncoderPadding(1).build()
        val item = MediaItem.Builder().setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setEndPositionUs(100).build(),
        ).build()
        val timeline = SinglePeriodTimeline(100, true, false, false, null, item)
        fixture.sink.configure(
            AudioSink.AudioSinkConfig.Builder(packed)
                .setTimeline(timeline)
                .setMediaPeriodId(MediaPeriodId(timeline.getUidOfPeriod(0)))
                .build(),
        )
        // At 48 kHz the clip keeps 5 of 7 frames. Its first and last frames are trimmed.
        val frameSize = Util.getPcmFrameSize(packed.pcmEncoding, packed.channelCount)
        val bytes = ByteArray(7 * frameSize) { (it + 1).toByte() }
        val input = pcm(bytes)
        assertTrue(fixture.sink.handleBuffer(input, 0, 1))
        fixture.sink.playToEndOfStream()

        assertSame(input, fixture.backendInput)
        assertEquals(bytes.size, input.position())
        assertEquals(bytes.size, input.limit())
        assertArrayEquals(bytes.copyOfRange(frameSize, 4 * frameSize), fixture.outputs.single().second.toByteArray())
    }

    @Test
    fun media3ProcessorsKeepCuePaddingMappingAndPendingFormatsInOrder() {
        val fixture = Fixture()
        val wide = format(C.ENCODING_PCM_32BIT)
        val packed = format(C.ENCODING_PCM_24BIT_BIG_ENDIAN, channels = 2).buildUpon()
            .setEncoderDelay(1).setEncoderPadding(1).build()
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, fixture.sink.getFormatSupport(wide))
        fixture.sink.configure(AudioSink.AudioSinkConfig.Builder(wide).build())
        val oldSample = byteArrayOf(0x01, 0x23, 0x45, 0x67)
        val old = pcm(oldSample)
        fixture.consumeInput = false
        assertFalse(fixture.sink.handleBuffer(old, 0, 1))

        val item = MediaItem.Builder().setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setEndPositionUs(25_000).build(),
        ).build()
        val timeline = SinglePeriodTimeline(25_000, true, false, false, null, item)
        val config = AudioSink.AudioSinkConfig.Builder(packed)
            .setOutputChannelMapping(ImmutableIntArray.of(1, 0))
            .setTimeline(timeline)
            .setMediaPeriodId(MediaPeriodId(timeline.getUidOfPeriod(0)))
            .build()
        fixture.sink.configure(config)
        fixture.consumeInput = true
        assertTrue(fixture.sink.handleBuffer(old, 0, 1))
        // Each frame is two BE samples. Delay discards the first frame, CUE discards
        // frames after 25 ms, and terminal drain discards the clipped stream's last frame.
        val frame = byteArrayOf(0x15, 0x36, 0x57, 0x21, 0x42, 0x63)
        val newInput = pcm(ByteArray((RATE / 40 + 3) * 6) { frame[it % frame.size] })
        assertTrue(fixture.sink.handleBuffer(newInput, 0, 1))
        fixture.sink.playToEndOfStream()

        assertEquals(listOf(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_24BIT), fixture.outputs.map { it.first })
        assertArrayEquals(oldSample, fixture.outputs[0].second.takeLast(4).toByteArray())
        val packedOutput = fixture.outputs[1].second
        assertEquals((RATE / 40 - 2) * 6, packedOutput.size)
        assertArrayEquals(byteArrayOf(0x63, 0x42, 0x21, 0x57, 0x36, 0x15), packedOutput.takeLast(6).toByteArray())
    }

    private class Fixture {
        val outputs = mutableListOf<Pair<Int, MutableList<Byte>>>()
        var consumeInput = true
        var writeLimit = Int.MAX_VALUE
        var backendInput: ByteBuffer? = null
        var pipelineOutput: ByteBuffer? = null
        val outputFormat: AudioProcessor.AudioFormat get() = pipeline.outputAudioFormat
        private val chain = WideIntegerPcmChain()
        private val trim = TrimmingAudioProcessor()
        private val map = ChannelMappingAudioProcessor()
        private val pipeline = AudioProcessingPipeline(ImmutableList.copyOf(listOf(trim, map) + chain.run {
            configuringEncoding = C.ENCODING_PCM_32BIT
            audioProcessors.toList()
        }))
        private var pendingEncoding = C.ENCODING_INVALID
        private var activeBytes: MutableList<Byte>? = null
        private val provider = PcmOutputProvider(proxy<AudioOutputProvider> { _, _ -> null }, DspProcessorChain(), { _, _, _ -> 256 })
        private val backend = proxy<AudioSink> { method, args ->
            when (method) {
                "configure" -> {
                    val config = args[0] as AudioSink.AudioSinkConfig
                    val format = config.format
                    trim.setTrimFrameCount(format.encoderDelay, format.encoderPadding)
                    map.setChannelMap(config.outputChannelMapping)
                    val output = pipeline.configure(AudioProcessor.AudioFormat(format))
                    if (activeBytes == null || output.encoding != outputs.last().first) pendingEncoding = output.encoding
                    null
                }
                "handleBuffer" -> {
                    if (!consumeInput) false else {
                        if (pendingEncoding != C.ENCODING_INVALID) {
                            drain()
                            val bytes = mutableListOf<Byte>()
                            outputs += pendingEncoding to bytes
                            activeBytes = bytes
                            pipeline.flush(AudioProcessor.StreamMetadata.DEFAULT)
                            pendingEncoding = C.ENCODING_INVALID
                        }
                        val input = args[0] as ByteBuffer
                        backendInput = input
                        pipeline.queueInput(input)
                        pull()
                        !input.hasRemaining()
                    }
                }
                "isEnded" -> false
                "playToEndOfStream" -> { drain(); null }
                else -> error("Unexpected sink call $method")
            }
        }
        val sink = PlaybackPcmSink(backend, provider, pcmChain = chain)

        private fun pull() {
            val output = pipeline.output
            pipelineOutput = output
            repeat(minOf(writeLimit, output.remaining())) { checkNotNull(activeBytes).add(output.get()) }
        }

        private fun drain() {
            if (activeBytes == null) return
            pipeline.queueEndOfStream()
            while (!pipeline.isEnded) pull()
        }
    }

    companion object {
        private const val RATE = 48_000

        private fun format(encoding: Int, channels: Int = 1): Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(RATE).setChannelCount(channels).setPcmEncoding(encoding).build()

        private fun outputConfig(encoding: Int, mask: Int = AudioFormat.CHANNEL_OUT_MONO): AudioOutputProvider.OutputConfig =
            AudioOutputProvider.OutputConfig.Builder().setEncoding(encoding).setSampleRate(RATE)
                .setChannelMask(mask).setBufferSize(4_096).build()

        private fun pcm(bytes: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(bytes)
            flip()
        }

        private inline fun <reified T> proxy(crossinline handler: (String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
                handler(method.name, args ?: emptyArray())
            } as T
    }
}
