package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import com.google.common.primitives.ImmutableIntArray
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPaddingAudioSinkTest {
    @Test
    fun stagesOneConfigAtTerminalDrainWithPaddingAndConsumedDelayCleared() {
        val backend = Backend()
        val sink = TerminalPaddingAudioSink(backend.delegate)
        val config = config(padding = 97)
        sink.configure(config)
        val buffer = ByteBuffer.allocate(64)
        backend.acceptBuffer = false
        assertFalse(sink.handleBuffer(buffer, 0, 1))
        backend.acceptBuffer = true
        assertTrue(sink.handleBuffer(buffer, 0, 1))
        sink.playToEndOfStream()
        sink.playToEndOfStream()

        assertEquals(listOf("configure", "handleBuffer", "handleBuffer", "configure", "drain", "drain"), backend.calls)
        assertSame(config, backend.configs[0])
        val staged = backend.configs[1]
        assertEquals(config.format.buildUpon().setEncoderDelay(0).build(), staged.format)
        assertSame(config.outputChannelMapping, staged.outputChannelMapping)
    }

    @Test
    fun flushAndRealConfigurationClearThePreviousDrainState() {
        val backend = Backend()
        val sink = TerminalPaddingAudioSink(backend.delegate)
        val first = config(padding = 7)
        val next = config(padding = 0)
        sink.configure(first)
        sink.handleBuffer(ByteBuffer.allocate(64), 0, 1)
        sink.flush()
        sink.playToEndOfStream()
        sink.handleBuffer(ByteBuffer.allocate(64), 0, 1)
        sink.configure(next)
        sink.handleBuffer(ByteBuffer.allocate(64), 100, 1)
        sink.playToEndOfStream()

        assertEquals(listOf(first, next), backend.configs)
    }

    private fun config(padding: Int): AudioSinkConfig = AudioSinkConfig.Builder(
        Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000)
            .setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_FLOAT).setEncoderDelay(29).setEncoderPadding(padding).build(),
    ).setOutputChannelMapping(ImmutableIntArray.of(1, 0)).build()

    private class Backend {
        var acceptBuffer = true
        val configs = mutableListOf<AudioSinkConfig>()
        val calls = mutableListOf<String>()
        val delegate = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> { calls += "configure"; configs += args.single() as AudioSinkConfig; null }
                "handleBuffer" -> {
                    calls += "handleBuffer"
                    val buffer = args[0] as ByteBuffer
                    buffer.position(if (acceptBuffer) buffer.limit() else buffer.position() + 4)
                    acceptBuffer
                }
                "playToEndOfStream" -> { calls += "drain"; null }
                "flush" -> { calls += "flush"; null }
                "isEnded" -> false
                else -> error("Unexpected call to ${method.name}")
            }
        } as AudioSink
    }
}
