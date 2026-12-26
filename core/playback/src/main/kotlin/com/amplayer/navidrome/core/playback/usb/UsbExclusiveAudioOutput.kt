package com.amplayer.navidrome.core.playback.usb

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.min

data class UsbExclusiveStreamTelemetry(
    val deviceKey: String,
    val deviceName: String,
    val connectionState: UsbExclusiveConnectionState,
    val routeKind: UsbNegotiatedRouteKind,
    val dsdDeliveryMode: DsdDeliveryMode,
    val wireSampleRateHz: Int,
    val wireBitDepth: Int,
    val wireChannels: Int,
    val isBitPerfect: Boolean,
    val dacLockStatusKnown: Boolean,
    val xRunCount: Int = 0,
    val fallbackReason: UsbFallbackReason = UsbFallbackReason.NONE,
    val fallbackDetail: String? = null,
) {
    val backendKind: OutputBackendKind get() = OutputBackendKind.USB_EXCLUSIVE
}

/**
 * Media3 [AudioOutput] streaming PCM, DoP v1.1, or bit-exact Native DSD (`U32_BE`/`U32_LE`)
 * directly over Linux `usbdevfs` isochronous URBs.
 *
 * Safety guarantees:
 * - Active Native DSD and DoP ignore software volume mutations (fail-closed unity gain).
 * - [flush] resets any pending DoP->Native DSD frame carry and discards/reaps all in-flight URBs
 *   so residual DSD/DoP bytes are never played as PCM after seek or track switch.
 * - Disconnect errors immediately pause playback via [sessionManager] without blasting phone speakers.
 */
@UnstableApi
internal class UsbExclusiveAudioOutput(
    private val backend: UsbAudioNativeBackend,
    private val streamHandle: Long,
    private val sessionManager: UsbExclusiveSessionManager,
    private val sessionGeneration: Long,
    internal val outputConfig: AudioOutputProvider.OutputConfig,
    internal val negotiation: UsbNegotiationResult,
    private val deviceKey: String,
    private val deviceName: String,
    private val onTelemetryUpdated: (UsbExclusiveStreamTelemetry) -> Unit,
    private val onReleased: () -> Unit,
    private val onRerouteRequested: () -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) : AudioOutput {

    private val listeners = CopyOnWriteArraySet<AudioOutput.Listener>()
    private val inputChannels = Integer.bitCount(outputConfig.channelMask).coerceAtLeast(1)
    private val inputFrameBytes = Util.getPcmFrameSize(outputConfig.encoding, inputChannels).coerceAtLeast(1)
    private val wireBytesPerSample = negotiation.altSetting?.subframeSizeBytes ?: 4
    private val wireChannels = negotiation.wireChannels.coerceAtLeast(inputChannels)
    private val wireFrameBytes = wireChannels * wireBytesPerSample
    private val isNativeDsdRepack = negotiation.routeKind == UsbNegotiatedRouteKind.USB_NATIVE_DSD
    private val isDirectDsdOrDop = negotiation.isDirectDsdOrDop
    private val nativePacker = UsbNativeDsdPacker(
        bigEndian = negotiation.altSetting?.formatKind != UsbAudioFormatKind.NATIVE_DSD_LE,
    )

    private var scratchIn = ByteArray(16 * 1024)
    private var scratchOut = ByteArray(32 * 1024)
    private var lastTelemetryNanos = nanoTime()
    private var lastObservedXruns = 0

    @Volatile private var released = false
    @Volatile private var disconnected = false
    @Volatile private var isPlaying = false
    @Volatile private var playbackParameters = PlaybackParameters.DEFAULT

    @Volatile
    private var latestTelemetry: UsbExclusiveStreamTelemetry = buildTelemetry(
        state = UsbExclusiveConnectionState.CONNECTED,
        xruns = 0,
    ).also(onTelemetryUpdated)

    val currentTelemetry: UsbExclusiveStreamTelemetry get() = latestTelemetry

    override fun play() {
        if (released || disconnected) return
        val res = backend.play(streamHandle)
        if (res != UsbAudioNativeBridge.RESULT_OK) {
            handleDisconnect()
            return
        }
        isPlaying = true
        sessionManager.markPlayingState(true, sessionGeneration)
        publishTelemetry(UsbExclusiveConnectionState.PLAYING)
    }

    override fun pause() {
        if (released) return
        isPlaying = false
        backend.pause(streamHandle)
        sessionManager.markPlayingState(false, sessionGeneration)
        publishTelemetry(UsbExclusiveConnectionState.CONNECTED)
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        if (released) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
        }
        if (disconnected || backend.isDisconnected(streamHandle)) {
            handleDisconnect()
            throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
        }
        val remaining = buffer.remaining()
        if (remaining == 0) return true
        if (remaining % inputFrameBytes != 0) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_BAD_VALUE, false)
        }

        val writtenInputBytes = if (isNativeDsdRepack) {
            writeRepackedNativeDsd(buffer, remaining)
        } else if (needsPcmSampleConversion()) {
            writeConvertedPcm(buffer, remaining)
        } else {
            writeDirectBuffer(buffer, remaining)
        }

        if (writtenInputBytes == UsbAudioNativeBridge.RESULT_ERR_DISCONNECTED) {
            handleDisconnect()
            throw AudioOutput.WriteException(AudioTrack.ERROR_DEAD_OBJECT, true)
        }
        if (writtenInputBytes < 0) {
            throw AudioOutput.WriteException(AudioTrack.ERROR_INVALID_OPERATION, false)
        }
        if (writtenInputBytes > 0) {
            buffer.position(buffer.position() + writtenInputBytes)
            val now = nanoTime()
            if (now - lastTelemetryNanos >= TELEMETRY_INTERVAL_NANOS) {
                sampleNativeStats(now)
            }
        }
        return !buffer.hasRemaining()
    }

    override fun flush() {
        if (released) return
        isPlaying = false
        // Reset packer carry & discard all in-flight URBs before any new format/seek data enters.
        nativePacker.reset()
        val res = backend.flush(streamHandle)
        if (res == UsbAudioNativeBridge.RESULT_ERR_DISCONNECTED) {
            handleDisconnect()
            return
        }
        sessionManager.markPlayingState(false, sessionGeneration)
        publishTelemetry(UsbExclusiveConnectionState.CONNECTED)
    }

    override fun stop() {
        if (released) return
        isPlaying = false
        backend.stop(streamHandle)
        sessionManager.markPlayingState(false, sessionGeneration)
        publishTelemetry(UsbExclusiveConnectionState.CONNECTED)
    }

    override fun release() {
        if (released) return
        released = true
        isPlaying = false
        nativePacker.reset()
        backend.close(streamHandle)
        sessionManager.markPlayingState(false, sessionGeneration)
        sessionManager.resetStreamingAltToZero(sessionGeneration)
        onReleased()
        listeners.forEach { it.onReleased() }
        listeners.clear()
    }

    override fun setVolume(volume: Float) {
        // Fail-closed: Native DSD and DoP must NEVER suffer software volume scaling on the wire.
        if (isDirectDsdOrDop) return
    }

    override fun isOffloadedPlayback(): Boolean = false
    override fun getAudioSessionId(): Int = outputConfig.audioSessionId.takeIf { it > 0 } ?: C.AUDIO_SESSION_ID_UNSET
    override fun getSampleRate(): Int = outputConfig.sampleRate
    override fun getBufferSizeInFrames(): Long = (outputConfig.bufferSize / inputFrameBytes).toLong().coerceAtLeast(1L)

    override fun getPositionUs(): Long {
        if (released) return 0L
        return backend.getPositionUs(streamHandle).coerceAtLeast(0L)
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun isStalled(): Boolean = !released && (disconnected || backend.isDisconnected(streamHandle))

    override fun addListener(listener: AudioOutput.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: AudioOutput.Listener) {
        listeners.remove(listener)
    }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
        if (playbackParameters != PlaybackParameters.DEFAULT) {
            onRerouteRequested()
        }
    }

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
    override fun setOffloadEndOfStream() = Unit
    override fun attachAuxEffect(effectId: Int) = Unit
    override fun setAuxEffectSendLevel(level: Float) = Unit
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit

    override fun canReuseAudioOutput(
        previousOutputConfig: AudioOutputProvider.OutputConfig,
        nextFormatConfig: AudioOutputProvider.FormatConfig,
        nextOutputConfig: AudioOutputProvider.OutputConfig,
    ): Boolean = !released &&
        !disconnected &&
        sessionManager.currentGeneration == sessionGeneration &&
        previousOutputConfig == nextOutputConfig

    private fun writeDirectBuffer(buffer: ByteBuffer, remaining: Int): Int = when {
        buffer.isDirect -> backend.write(
            handle = streamHandle,
            directBuffer = buffer,
            byteArray = null,
            offsetBytes = buffer.position(),
            sizeBytes = remaining,
        )
        buffer.hasArray() -> backend.write(
            handle = streamHandle,
            directBuffer = null,
            byteArray = buffer.array(),
            offsetBytes = buffer.arrayOffset() + buffer.position(),
            sizeBytes = remaining,
        )
        else -> {
            val chunk = min(remaining, scratchIn.size - (scratchIn.size % inputFrameBytes))
            if (chunk <= 0) 0 else {
                val saved = buffer.position()
                buffer.get(scratchIn, 0, chunk)
                buffer.position(saved)
                backend.write(streamHandle, null, scratchIn, 0, chunk)
            }
        }
    }

    private fun writeRepackedNativeDsd(buffer: ByteBuffer, remaining: Int): Int {
        val dopSampleBytes = inputFrameBytes / inputChannels
        if (dopSampleBytes != 3 && dopSampleBytes != 4) return UsbAudioNativeBridge.RESULT_ERR_INVALID
        // Process even multiples of DoP frames so 2 DoP frames -> 1 Native DSD U32 frame cleanly.
        val pairBytes = inputFrameBytes * 2
        val chunkBytes = if (remaining >= pairBytes) {
            min(remaining - (remaining % pairBytes), scratchIn.size - (scratchIn.size % pairBytes))
        } else {
            remaining
        }
        if (chunkBytes <= 0) return 0

        val saved = buffer.position()
        ensureScratchIn(chunkBytes)
        buffer.get(scratchIn, 0, chunkBytes)
        buffer.position(saved)

        val maxOutBytes = ((chunkBytes / inputFrameBytes + 1) / 2) * wireFrameBytes + wireFrameBytes
        ensureScratchOut(maxOutBytes)
        val produced = nativePacker.repackDopToNative32(
            dopBytes = scratchIn,
            offset = 0,
            length = chunkBytes,
            channels = inputChannels,
            bytesPerDopSample = dopSampleBytes,
            outBytes = scratchOut,
            outOffset = 0,
        )
        if (produced < 0) {
            // Corrupted DoP marker: fail closed immediately so noise is never emitted to the DAC.
            handleDisconnect()
            return UsbAudioNativeBridge.RESULT_ERR_DISCONNECTED
        }
        if (produced == 0) {
            // Single odd DoP frame buffered in carry; consume it from Media3.
            return chunkBytes
        }
        val writtenOut = backend.write(streamHandle, null, scratchOut, 0, produced)
        if (writtenOut < 0) return writtenOut
        if (writtenOut == 0) return 0
        // If native ring buffer accepted all produced bytes, consume the whole input chunk.
        return if (writtenOut >= produced) chunkBytes else (writtenOut / wireFrameBytes) * pairBytes
    }

    private fun needsPcmSampleConversion(): Boolean {
        if (isDirectDsdOrDop) return false
        val inBps = inputFrameBytes / inputChannels
        return outputConfig.encoding == C.ENCODING_PCM_FLOAT || inBps != wireBytesPerSample
    }

    private fun writeConvertedPcm(buffer: ByteBuffer, remaining: Int): Int {
        val frames = min(remaining / inputFrameBytes, 1024)
        if (frames <= 0) return 0
        val inBytes = frames * inputFrameBytes
        val outBytes = frames * wireFrameBytes
        ensureScratchIn(inBytes)
        ensureScratchOut(outBytes)

        val saved = buffer.position()
        buffer.get(scratchIn, 0, inBytes)
        buffer.position(saved)

        val inBuf = ByteBuffer.wrap(scratchIn, 0, inBytes).order(ByteOrder.LITTLE_ENDIAN)
        var outPos = 0
        for (f in 0 until frames) {
            for (ch in 0 until wireChannels) {
                val sampleInt32 = if (ch < inputChannels) readNormalizedInt32(inBuf, outputConfig.encoding) else 0
                writeWireIntPcm(scratchOut, outPos, sampleInt32, wireBytesPerSample)
                outPos += wireBytesPerSample
            }
        }

        val writtenOut = backend.write(streamHandle, null, scratchOut, 0, outBytes)
        if (writtenOut < 0) return writtenOut
        return (writtenOut / wireFrameBytes) * inputFrameBytes
    }

    private fun readNormalizedInt32(buf: ByteBuffer, encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_16BIT -> buf.short.toInt() shl 16
        C.ENCODING_PCM_24BIT -> {
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt()
            ((b2 shl 24) or (b1 shl 16) or (b0 shl 8))
        }
        C.ENCODING_PCM_32BIT -> buf.int
        C.ENCODING_PCM_FLOAT -> {
            val clamped = buf.float.coerceIn(-1.0f, 1.0f)
            (clamped * 2147483647.0f).toInt()
        }
        else -> 0
    }

    private fun writeWireIntPcm(dst: ByteArray, pos: Int, sample32: Int, wireBps: Int) {
        when (wireBps) {
            2 -> {
                val s16 = sample32 shr 16
                dst[pos] = (s16 and 0xFF).toByte()
                dst[pos + 1] = ((s16 ushr 8) and 0xFF).toByte()
            }
            3 -> {
                val s24 = sample32 shr 8
                dst[pos] = (s24 and 0xFF).toByte()
                dst[pos + 1] = ((s24 ushr 8) and 0xFF).toByte()
                dst[pos + 2] = ((s24 ushr 16) and 0xFF).toByte()
            }
            else -> {
                dst[pos] = (sample32 and 0xFF).toByte()
                dst[pos + 1] = ((sample32 ushr 8) and 0xFF).toByte()
                dst[pos + 2] = ((sample32 ushr 16) and 0xFF).toByte()
                dst[pos + 3] = ((sample32 ushr 24) and 0xFF).toByte()
            }
        }
    }

    private fun sampleNativeStats(now: Long) {
        lastTelemetryNanos = now
        val stats = backend.getStats(streamHandle)
        if (stats.disconnected) {
            handleDisconnect()
            return
        }
        if (stats.xrunCount > lastObservedXruns) {
            lastObservedXruns = stats.xrunCount
            UsbAudioDiagnosticsBridge.recordXruns(stats.xrunCount, deviceKey)
            listeners.forEach { it.onUnderrun() }
        }
        publishTelemetry(
            if (isPlaying && stats.streamActive) UsbExclusiveConnectionState.PLAYING else UsbExclusiveConnectionState.CONNECTED,
            xruns = stats.xrunCount,
        )
    }

    private fun handleDisconnect() {
        if (disconnected) return
        disconnected = true
        isPlaying = false
        sessionManager.onStreamDisconnectedError(sessionGeneration)
        publishTelemetry(UsbExclusiveConnectionState.ERROR, xruns = lastObservedXruns)
        onRerouteRequested()
    }

    private fun publishTelemetry(state: UsbExclusiveConnectionState, xruns: Int = lastObservedXruns) {
        val next = buildTelemetry(state = state, xruns = xruns)
        if (next != latestTelemetry) {
            latestTelemetry = next
            onTelemetryUpdated(next)
        }
    }

    private fun buildTelemetry(state: UsbExclusiveConnectionState, xruns: Int) = UsbExclusiveStreamTelemetry(
        deviceKey = deviceKey,
        deviceName = deviceName,
        connectionState = state,
        routeKind = negotiation.routeKind,
        dsdDeliveryMode = negotiation.dsdDeliveryMode,
        wireSampleRateHz = negotiation.wireSampleRateHz,
        wireBitDepth = negotiation.wireBitDepth,
        wireChannels = wireChannels,
        isBitPerfect = negotiation.isBitPerfect,
        dacLockStatusKnown = negotiation.dacLockStatusKnown,
        xRunCount = xruns,
        fallbackReason = negotiation.fallbackReason,
        fallbackDetail = negotiation.fallbackDetail,
    )

    private fun ensureScratchIn(size: Int) {
        if (scratchIn.size < size) scratchIn = ByteArray(size)
    }

    private fun ensureScratchOut(size: Int) {
        if (scratchOut.size < size) scratchOut = ByteArray(size)
    }

    private companion object {
        const val TELEMETRY_INTERVAL_NANOS = 1_000_000_000L
    }
}
