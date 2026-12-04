package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import com.google.common.primitives.ImmutableIntArray
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class SourceDepthMediaCodecAudioRendererTest {
    @Test
    fun configuresPlatformForKnownIntegerSourceDepth() {
        fun encoding(format: Format, codec: String = "c2.vendor.flac.decoder", sdkInt: Int = 31) =
            preferredCodecPcmEncoding(format, codec, sdkInt, pcmSupport = { AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY })

        assertEquals(C.ENCODING_PCM_16BIT, encoding(flac(16)))
        assertEquals(C.ENCODING_PCM_24BIT, encoding(flac(24)))
        assertEquals(C.ENCODING_PCM_FLOAT, encoding(flac(24), "c2.android.flac.decoder"))
        assertEquals(C.ENCODING_PCM_FLOAT, encoding(flac(24), sdkInt = 30))
        assertEquals(C.ENCODING_PCM_32BIT, encoding(flac(32)))
        assertNull(encoding(flac(32), "c2.android.flac.decoder"))
        assertNull(encoding(flac(24).buildUpon().setSampleMimeType(MimeTypes.AUDIO_AAC).build()))
        assertNull(encoding(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build()))
    }

    @Test
    fun ffmpegTakesOnlyFullWidthSourcesWhenItCanDeliverPcm32() {
        val handled = RendererCapabilities.create(C.FORMAT_HANDLED)
        fun platformSupport(bits: Int, pcm32: Boolean, ffmpeg: Int?) =
            RendererCapabilities.getFormatSupport(preferFullWidthFfmpeg(flac(bits), handled, { pcm32 }, { ffmpeg }))

        assertEquals(C.FORMAT_HANDLED, platformSupport(16, true, handled))
        assertEquals(C.FORMAT_HANDLED, platformSupport(24, true, handled))
        assertEquals(C.FORMAT_EXCEEDS_CAPABILITIES, platformSupport(32, true, handled))
        assertEquals(C.FORMAT_HANDLED, platformSupport(32, false, handled))
        assertEquals(C.FORMAT_HANDLED, platformSupport(32, true, null))
        assertEquals(C.FORMAT_HANDLED, platformSupport(32, true, RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)))
    }

    @Test
    fun floatFromKnown24BitSourcePreservesLowBitsAndPartialWrites() {
        val backend = Backend()
        val sink = CodecPcm24AudioSink(backend.delegate).apply { sourceBitDepth = 24 }
        val config = floatConfig()
        sink.configure(config)
        assertEquals(
            config.format.buildUpon().setPcmEncoding(C.ENCODING_PCM_24BIT).setCustomData(CodecFloatRepackedTo24).build(),
            backend.config.format,
        )
        assertSame(CodecFloatRepackedTo24, backend.config.format.customData)
        assertSame(config.outputChannelMapping, backend.config.outputChannelMapping)
        val input = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        intArrayOf(-8_388_608, -8_388_607, -1, 1, 8_388_606, 8_388_607).forEach { input.putFloat(it / 8_388_608f) }
        input.flip()

        backend.acceptAll = false
        assertFalse(sink.handleBuffer(input, 42, 1))
        assertEquals(0, input.position())
        backend.acceptAll = true
        assertTrue(sink.handleBuffer(input, 42, 1))
        assertEquals(input.limit(), input.position())
        assertArrayEquals(
            byteArrayOf(0, 0, -128, 1, 0, -128, -1, -1, -1, 1, 0, 0, -2, -1, 127, -1, -1, 127),
            backend.bytes.toByteArray(),
        )
    }

    @Test
    fun unknownDepthAndFullWidthSourcesKeepTheActualCodecOutput() {
        for (depth in listOf(Format.NO_VALUE, 32)) {
            val backend = Backend()
            val sink = CodecPcm24AudioSink(backend.delegate).apply { sourceBitDepth = depth }
            val config = floatConfig()
            sink.configure(config)
            assertSame(config, backend.config)
            val input = ByteBuffer.allocate(8)
            assertTrue(sink.handleBuffer(input, 42, 1))
            assertSame(input, backend.lastBuffer)
        }
    }

    private fun floatConfig() = AudioSinkConfig.Builder(
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000).setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT).setEncoderDelay(17).setEncoderPadding(23).build(),
    ).setOutputChannelMapping(ImmutableIntArray.of(1, 0)).build()

    private fun flac(bits: Int): Format {
        val info = ByteBuffer.allocate(34).putInt(10, (48_000 shl 12) or (1 shl 9) or ((bits - 1) shl 4))
        return Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setInitializationData(listOf(info.array())).build()
    }

    private class Backend {
        lateinit var config: AudioSinkConfig
        var acceptAll = true
        var lastBuffer: ByteBuffer? = null
        val bytes = mutableListOf<Byte>()
        val delegate = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "supportsFormat" -> true
                "configure" -> {
                    config = args.single() as AudioSinkConfig
                    null
                }
                "handleBuffer" -> {
                    val buffer = args[0] as ByteBuffer
                    lastBuffer = buffer
                    val count = if (acceptAll) buffer.remaining() else 6
                    repeat(count) { bytes += buffer.get() }
                    acceptAll
                }
                else -> error("Unexpected call to ${method.name}")
            }
        } as AudioSink
    }
}
