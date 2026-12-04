package com.amplayer.navidrome.core.playback.output

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class AaudioAudioOutputDrainTest {
    @Test
    fun malformedFramesAreRejectedWithoutMovingBufferOrWritingPcm() {
        val backend = Backend()
        val output = createOutput(backend)
        for (buffer in listOf(ByteBuffer.allocate(7), ByteBuffer.allocateDirect(10))) {
            buffer.position(1)
            val error = assertThrows(AudioOutput.WriteException::class.java) {
                output.write(buffer, 1, 0L)
            }
            assertEquals(AudioTrack.ERROR_BAD_VALUE, error.errorCode)
            assertFalse(error.isRecoverable)
            assertEquals(1, buffer.position())
        }
        assertEquals(0, backend.writeCalls)
    }

    @Test
    fun completeFramesKeepPartialWriteAndBufferOffsetSemantics() {
        val backend = Backend(writeResult = 8)
        val output = createOutput(backend)
        val heap = ByteBuffer.allocate(40).apply { position(11) }.slice().apply { position(5); limit(21) }
        val direct = ByteBuffer.allocateDirect(21).apply { position(5) }
        val readOnly = ByteBuffer.allocate(21).asReadOnlyBuffer().apply { position(5) }
        for ((buffer, offset) in listOf(heap to 16, direct to 5, readOnly to 0)) {
            assertFalse(output.write(buffer, 1, 0L))
            assertEquals(13, buffer.position())
            assertEquals(offset, backend.lastOffset)
            assertEquals(16, backend.lastSize)
            assertTrue(output.write(buffer, 1, 0L))
            assertEquals(21, buffer.position())
            assertEquals(8, backend.lastSize)
        }
    }

    @Test
    fun eosAndFlushUseTheNativePlaybackHead() {
        val backend = Backend(writeResult = 16)
        val output = createOutput(backend)
        assertTrue(output.write(ByteBuffer.allocateDirect(16), 1, 0L))
        output.stop()
        assertEquals(1, backend.stopCalls)
        assertFalse(output.isStalled())
        assertEquals(0L, output.getPositionUs())
        backend.positionUs = 41L
        assertEquals(41L, output.getPositionUs())
        output.flush()
        assertEquals(0L, output.getPositionUs())
        assertTrue(output.write(ByteBuffer.allocateDirect(16), 1, 0L))
    }

    @Test
    fun disconnectRemainsARecoverableWriteFailure() {
        val backend = Backend(writeResult = AaudioNativeBridge.WRITE_ERROR_DISCONNECTED)
        var reroutes = 0
        val output = createOutput(backend) { reroutes++ }
        val buffer = ByteBuffer.allocateDirect(8)
        val error = assertThrows(AudioOutput.WriteException::class.java) {
            output.write(buffer, 1, 0L)
        }
        assertEquals(AudioTrack.ERROR_DEAD_OBJECT, error.errorCode)
        assertTrue(error.isRecoverable)
        assertTrue(output.isStalled())
        assertEquals(1, reroutes)
        assertEquals(0, buffer.position())
    }

    @Test
    fun telemetrySamplesOnlyAcceptedWritesAndPublishesOnlyChanges() {
        val initialInfo = AaudioStreamInfo(
            sampleRate = 48_000,
            channelCount = 2,
            pcmEncoding = C.ENCODING_PCM_FLOAT,
            sharingMode = AaudioNativeBridge.SHARING_MODE_SHARED,
            performanceMode = AaudioNativeBridge.PERFORMANCE_MODE_LOW_LATENCY,
            framesPerBurst = 96,
            bufferCapacityFrames = 4096,
            bufferSizeFrames = 192,
            xRunCount = 0,
            isMmapUsed = true,
            sessionId = 0,
            deviceId = 5,
            hardwareSampleRate = 48_000,
            hardwarePcmEncoding = C.ENCODING_PCM_FLOAT,
            isDisconnected = false,
        )
        val backend = Backend().apply { streamInfo = initialInfo }
        val updates = mutableListOf<AaudioStreamInfo>()
        var now = 0L
        var underruns = 0
        val output = createOutput(backend, nanoTime = { now }, onInfoUpdated = { updates += it })
        output.addListener(object : AudioOutput.Listener {
            override fun onPositionAdvancing(playoutStartSystemTimeMs: Long) = Unit
            override fun onOffloadDataRequest() = Unit
            override fun onOffloadPresentationEnded() = Unit
            override fun onUnderrun() { underruns++ }
            override fun onReleased() = Unit
        })
        val pcm = ByteBuffer.allocateDirect(8)
        fun write(): Boolean {
            pcm.rewind()
            return output.write(pcm, 1, 0L)
        }

        val afterUnderrun = initialInfo.copy(xRunCount = 1)
        backend.streamInfo = afterUnderrun
        now = 1_000_000_000L
        repeat(96) { assertFalse(write()) }
        assertEquals(1, backend.infoReads)
        assertEquals(listOf(initialInfo), updates)
        assertEquals(0, underruns)

        backend.writeResult = 8
        repeat(96) { assertTrue(write()) }
        now += 999_999_999L
        assertTrue(write())
        assertEquals(2, backend.infoReads)
        assertEquals(listOf(initialInfo, afterUnderrun), updates)
        assertEquals(1, underruns)

        now++
        backend.streamInfo = afterUnderrun.copy()
        assertTrue(write())
        assertEquals(3, backend.infoReads)
        assertEquals(2, updates.size)
        assertEquals(1, underruns)

        val disconnected = afterUnderrun.copy(isDisconnected = true)
        backend.streamInfo = disconnected
        backend.writeResult = AaudioNativeBridge.WRITE_ERROR_DISCONNECTED
        val error = assertThrows(AudioOutput.WriteException::class.java) { write() }
        assertTrue(error.isRecoverable)
        assertEquals(4, backend.infoReads)
        assertEquals(disconnected, updates.last())
    }

    private fun createOutput(
        backend: Backend,
        nanoTime: () -> Long = System::nanoTime,
        onInfoUpdated: (AaudioStreamInfo) -> Unit = {},
        onReroute: () -> Unit = {},
    ) = AaudioAudioOutput(
        backend = backend,
        streamHandle = 1L,
        outputConfig = AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(48_000)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(4096)
            .build(),
        routingSnapshot = AaudioRoutingKey(AudioOutputBackendPreference.AUTO, false, false),
        initialDeviceId = 0,
        onInfoUpdated = onInfoUpdated,
        onReleased = {},
        onRerouteRequested = onReroute,
        nanoTime = nanoTime,
    )

    private class Backend(var writeResult: Int = 0) : AaudioNativeBackend by AaudioNativeBridge {
        var writeCalls = 0
        var infoReads = 0
        var streamInfo: AaudioStreamInfo? = null
        var stopCalls = 0
        var lastOffset = -1
        var lastSize = -1
        var positionUs = 0L

        override fun write(
            handle: Long,
            directBuffer: ByteBuffer?,
            byteArray: ByteArray?,
            offsetBytes: Int,
            sizeBytes: Int,
        ): Int {
            ++writeCalls
            lastOffset = offsetBytes
            lastSize = sizeBytes
            return writeResult
        }

        override fun getStreamInfo(handle: Long): AaudioStreamInfo? {
            ++infoReads
            return streamInfo
        }
        override fun isStalled(handle: Long) = false
        override fun getPositionUs(handle: Long) = positionUs
        override fun stop(handle: Long): Int {
            ++stopCalls
            return AaudioNativeBridge.AAUDIO_OK
        }

        override fun flush(handle: Long): Int {
            positionUs = 0L
            return AaudioNativeBridge.AAUDIO_OK
        }
    }
}
