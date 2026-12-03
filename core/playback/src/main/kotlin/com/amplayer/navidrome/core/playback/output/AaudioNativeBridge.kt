package com.amplayer.navidrome.core.playback.output

import androidx.media3.common.C
import com.amplayer.navidrome.core.model.OutputBackendKind
import java.nio.ByteBuffer

internal data class AaudioStreamInfo(
    val sampleRate: Int,
    val channelCount: Int,
    val pcmEncoding: Int,
    val sharingMode: Int,
    val performanceMode: Int,
    val framesPerBurst: Int,
    val bufferCapacityFrames: Int,
    val bufferSizeFrames: Int,
    val xRunCount: Int,
    val isMmapUsed: Boolean,
    val sessionId: Int,
    val deviceId: Int,
    val hardwareSampleRate: Int,
    val hardwarePcmEncoding: Int,
    val isDisconnected: Boolean,
) {
    val backendKind: OutputBackendKind
        get() = when {
            isMmapUsed && sharingMode == AaudioNativeBridge.SHARING_MODE_EXCLUSIVE ->
                OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE
            isMmapUsed ->
                OutputBackendKind.AAUDIO_MMAP_SHARED
            else ->
                OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY
        }
}

internal interface AaudioNativeBackend {
    fun isAvailable(): Boolean

    fun openStream(
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
        preferExclusive: Boolean,
        lowLatency: Boolean,
        deviceId: Int,
        sessionId: Int,
        bufferCapacityFrames: Int,
    ): Long

    fun write(handle: Long, directBuffer: ByteBuffer?, byteArray: ByteArray?, offsetBytes: Int, sizeBytes: Int): Int
    fun play(handle: Long): Int
    fun pause(handle: Long): Int
    fun flush(handle: Long): Int
    fun stop(handle: Long): Int
    fun close(handle: Long)
    fun setVolume(handle: Long, volume: Float)
    fun getPositionUs(handle: Long): Long
    fun isStalled(handle: Long): Boolean
    fun getStreamInfo(handle: Long): AaudioStreamInfo?
}

internal object AaudioNativeBridge : AaudioNativeBackend {
    const val SHARING_MODE_EXCLUSIVE = 0
    const val SHARING_MODE_SHARED = 1

    const val PERFORMANCE_MODE_NONE = 10
    const val PERFORMANCE_MODE_LOW_LATENCY = 12

    const val AAUDIO_FORMAT_PCM_I16 = 1
    const val AAUDIO_FORMAT_PCM_FLOAT = 2
    const val AAUDIO_FORMAT_PCM_I24_PACKED = 3
    const val AAUDIO_FORMAT_PCM_I32 = 4

    const val AAUDIO_OK = 0
    const val WRITE_ERROR_DISCONNECTED = -2

    @Volatile
    private var loaded: Boolean? = null

    override fun isAvailable(): Boolean {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: runCatching {
                System.loadLibrary("weilox_aaudio")
                true
            }.getOrDefault(false).also { loaded = it }
        }
    }

    override fun openStream(
        sampleRate: Int,
        channelCount: Int,
        pcmEncoding: Int,
        preferExclusive: Boolean,
        lowLatency: Boolean,
        deviceId: Int,
        sessionId: Int,
        bufferCapacityFrames: Int,
    ): Long {
        if (!isAvailable()) return 0L
        val aaudioFmt = toAaudioFormat(pcmEncoding) ?: return 0L
        return nativeOpenStream(
            sampleRate = sampleRate,
            channelCount = channelCount,
            aaudioFormat = aaudioFmt,
            preferExclusive = preferExclusive,
            lowLatency = lowLatency,
            deviceId = deviceId,
            sessionId = sessionId,
            bufferCapacityFrames = bufferCapacityFrames,
        )
    }

    override fun write(
        handle: Long,
        directBuffer: ByteBuffer?,
        byteArray: ByteArray?,
        offsetBytes: Int,
        sizeBytes: Int,
    ): Int = nativeWrite(handle, directBuffer, byteArray, offsetBytes, sizeBytes)

    override fun play(handle: Long): Int = nativePlay(handle)

    override fun pause(handle: Long): Int = nativePause(handle)

    override fun flush(handle: Long): Int = nativeFlush(handle)

    override fun stop(handle: Long): Int = nativeStop(handle)

    override fun close(handle: Long) = nativeClose(handle)

    override fun setVolume(handle: Long, volume: Float) = nativeSetVolume(handle, volume)

    override fun getPositionUs(handle: Long): Long = nativeGetPositionUs(handle)

    override fun isStalled(handle: Long): Boolean = nativeIsStalled(handle)

    override fun getStreamInfo(handle: Long): AaudioStreamInfo? {
        val stats = IntArray(15)
        if (!nativeGetStreamInfo(handle, stats)) return null
        return AaudioStreamInfo(
            sampleRate = stats[0],
            channelCount = stats[1],
            pcmEncoding = fromAaudioFormat(stats[2]),
            sharingMode = stats[3],
            performanceMode = stats[4],
            framesPerBurst = stats[5],
            bufferCapacityFrames = stats[6],
            bufferSizeFrames = stats[7],
            xRunCount = stats[8],
            isMmapUsed = stats[9] != 0,
            sessionId = stats[10],
            deviceId = stats[11],
            hardwareSampleRate = stats[12],
            hardwarePcmEncoding = fromAaudioFormat(stats[13]),
            isDisconnected = stats[14] != 0,
        )
    }

    fun toAaudioFormat(pcmEncoding: Int): Int? = when (pcmEncoding) {
        C.ENCODING_PCM_16BIT -> AAUDIO_FORMAT_PCM_I16
        C.ENCODING_PCM_FLOAT -> AAUDIO_FORMAT_PCM_FLOAT
        C.ENCODING_PCM_24BIT -> AAUDIO_FORMAT_PCM_I24_PACKED
        C.ENCODING_PCM_32BIT -> AAUDIO_FORMAT_PCM_I32
        else -> null
    }

    fun fromAaudioFormat(aaudioFormat: Int): Int = when (aaudioFormat) {
        AAUDIO_FORMAT_PCM_I16 -> C.ENCODING_PCM_16BIT
        AAUDIO_FORMAT_PCM_FLOAT -> C.ENCODING_PCM_FLOAT
        AAUDIO_FORMAT_PCM_I24_PACKED -> C.ENCODING_PCM_24BIT
        AAUDIO_FORMAT_PCM_I32 -> C.ENCODING_PCM_32BIT
        else -> C.ENCODING_INVALID
    }

    @JvmStatic
    private external fun nativeOpenStream(
        sampleRate: Int,
        channelCount: Int,
        aaudioFormat: Int,
        preferExclusive: Boolean,
        lowLatency: Boolean,
        deviceId: Int,
        sessionId: Int,
        bufferCapacityFrames: Int,
    ): Long

    @JvmStatic
    private external fun nativeWrite(
        handle: Long,
        directBuffer: ByteBuffer?,
        byteArray: ByteArray?,
        offsetBytes: Int,
        sizeBytes: Int,
    ): Int

    @JvmStatic
    private external fun nativePlay(handle: Long): Int

    @JvmStatic
    private external fun nativePause(handle: Long): Int

    @JvmStatic
    private external fun nativeFlush(handle: Long): Int

    @JvmStatic
    private external fun nativeStop(handle: Long): Int

    @JvmStatic
    private external fun nativeClose(handle: Long)

    @JvmStatic
    private external fun nativeSetVolume(handle: Long, volume: Float)

    @JvmStatic
    private external fun nativeGetPositionUs(handle: Long): Long

    @JvmStatic
    private external fun nativeIsStalled(handle: Long): Boolean

    @JvmStatic
    private external fun nativeGetStreamInfo(handle: Long, outStats: IntArray): Boolean
}
