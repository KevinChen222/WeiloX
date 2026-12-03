package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmOutputProviderTest {
    @Test
    fun publishesActualDelegateForIntegerFloatAndFallback() {
        val attempts = mutableListOf<Int>()
        val created = mutableListOf<AudioOutput>()
        val observed = mutableListOf<AudioOutput>()
        var rejectFloat = false
        val backend = proxy<AudioOutputProvider> { name, args ->
            check(name == "getAudioOutput")
            val encoding = (args[0] as AudioOutputProvider.OutputConfig).encoding
            attempts += encoding
            if (encoding == C.ENCODING_PCM_FLOAT && rejectFloat) throw AudioOutputProvider.InitializationException()
            proxy<AudioOutput> { _, _ -> error("Unexpected output call") }.also(created::add)
        }
        val provider = PcmOutputProvider(backend, ReplayGainAudioProcessor(), { _, _, _ -> 1_024 }, observed::add)
        val pcm16 = config(C.ENCODING_PCM_16BIT)
        val float = config(C.ENCODING_PCM_FLOAT)
        assertSame(provider.getAudioOutput(pcm16), observed.single())
        assertTrue(provider.getAudioOutput(float) is FloatPcmOutput)
        rejectFloat = true
        assertTrue(provider.getAudioOutput(float) is FloatPcmOutput)
        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT), attempts)
        assertEquals(3, observed.size)
        created.indices.forEach { index -> assertSame(created[index], observed[index]) }
        val requested = AudioTrackConfig(float.encoding, float.sampleRate, float.channelMask, false, false, float.bufferSize)
        val actual = provider.actualTrackConfig(requested)
        assertEquals(C.ENCODING_PCM_16BIT, actual.encoding)
        assertEquals(48_000, actual.sampleRate)
        assertEquals(2_048, actual.bufferSize)
    }

    @Test
    fun floatFallbackWritesPartialBuffersInOrderWithDspAndDirect() {
        val written = mutableListOf<Short>()
        val delegate = proxy<AudioOutput> { name, args ->
            check(name == "write")
            val data = args[0] as ByteBuffer
            written += data.short
            !data.hasRemaining()
        }
        val gain = ReplayGainAudioProcessor().apply { setLinearGain(0.5) }
        val writer = FloatPcmOutput(delegate, gain, outputPcm16 = true, AudioFormat.CHANNEL_OUT_MONO)
        val samples = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        samples.putFloat(0.25f).putFloat(-0.5f).flip()
        assertFalse(writer.write(samples, 1, 0))
        assertEquals(4, samples.position())
        assertTrue(writer.write(samples, 1, 0))
        assertEquals(listOf<Short>(4096, -8192), written)
        assertEquals(0.25f, samples.getFloat(0), 0f)

        gain.directBypass = true
        samples.clear()
        samples.putFloat(0.25f).flip()
        assertTrue(writer.write(samples, 1, 1))
        assertEquals(8192.toShort(), written.last())
    }

    private fun config(encoding: Int): AudioOutputProvider.OutputConfig = AudioOutputProvider.OutputConfig.Builder()
        .setEncoding(encoding)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setSampleRate(48_000)
        .setBufferSize(4096)
        .build()

    private inline fun <reified T> proxy(crossinline handler: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            handler(method.name, args ?: emptyArray())
        } as T
}
