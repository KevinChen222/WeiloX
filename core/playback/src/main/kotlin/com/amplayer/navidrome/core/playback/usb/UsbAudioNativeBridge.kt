package com.amplayer.navidrome.core.playback.usb

import java.nio.ByteBuffer

data class UsbStreamNativeStats(
    val streamActive: Boolean = false,
    val xrunCount: Int = 0,
    val feedbackFramesPerPacketQ16: Int = 0,
    val disconnected: Boolean = false,
    val inFlightUrbs: Int = 0,
    val queuedFrames: Int = 0,
)

interface UsbAudioNativeBackend {
    fun isAvailable(): Boolean
    fun openStream(
        fd: Int,
        outEndpoint: Int,
        maxPacketSize: Int,
        packetIntervalUframes: Int,
        sampleRateHz: Int,
        channelCount: Int,
        bytesPerSample: Int,
        wireMode: Int,
        feedbackEndpoint: Int,
        feedbackMaxPacket: Int,
        isUac2: Boolean,
    ): Long

    fun write(handle: Long, directBuffer: ByteBuffer?, byteArray: ByteArray?, offsetBytes: Int, sizeBytes: Int): Int
    fun play(handle: Long): Int
    fun pause(handle: Long): Int
    fun flush(handle: Long): Int
    fun stop(handle: Long): Int
    fun close(handle: Long)
    fun getPositionUs(handle: Long): Long
    fun isDisconnected(handle: Long): Boolean
    fun getStats(handle: Long): UsbStreamNativeStats
}

/**
 * JNI bridge to `libweilox_usbaudio.so` implementing Linux `usbdevfs` isochronous audio streaming.
 * Method names and signatures must stay synchronized with `core/playback/src/main/cpp/usbaudio/weilox_usbaudio_jni.cpp`
 * and `core/playback/consumer-rules.pro`.
 */
object UsbAudioNativeBridge : UsbAudioNativeBackend {
    const val WIRE_MODE_PCM: Int = 0
    const val WIRE_MODE_DOP_24: Int = 1
    const val WIRE_MODE_DOP_32: Int = 2
    const val WIRE_MODE_NATIVE_DSD: Int = 3

    const val RESULT_OK: Int = 0
    const val RESULT_ERR_INVALID: Int = -1
    const val RESULT_ERR_DISCONNECTED: Int = -2

    private val loaded: Boolean = try {
        System.loadLibrary("weilox_usbaudio")
        nativeGetNativeVersion() >= 1
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun isAvailable(): Boolean = loaded

    override fun openStream(
        fd: Int,
        outEndpoint: Int,
        maxPacketSize: Int,
        packetIntervalUframes: Int,
        sampleRateHz: Int,
        channelCount: Int,
        bytesPerSample: Int,
        wireMode: Int,
        feedbackEndpoint: Int,
        feedbackMaxPacket: Int,
        isUac2: Boolean,
    ): Long {
        if (!loaded) return 0L
        return nativeOpenStream(
            fd = fd,
            outEndpoint = outEndpoint,
            maxPacketSize = maxPacketSize,
            packetIntervalUframes = packetIntervalUframes,
            sampleRateHz = sampleRateHz,
            channelCount = channelCount,
            bytesPerSample = bytesPerSample,
            wireMode = wireMode,
            feedbackEndpoint = feedbackEndpoint,
            feedbackMaxPacket = feedbackMaxPacket,
            isUac2 = isUac2,
        )
    }

    override fun write(
        handle: Long,
        directBuffer: ByteBuffer?,
        byteArray: ByteArray?,
        offsetBytes: Int,
        sizeBytes: Int,
    ): Int = if (loaded && handle != 0L) nativeWrite(handle, directBuffer, byteArray, offsetBytes, sizeBytes) else RESULT_ERR_INVALID

    override fun play(handle: Long): Int = if (loaded && handle != 0L) nativePlay(handle) else RESULT_ERR_INVALID

    override fun pause(handle: Long): Int = if (loaded && handle != 0L) nativePause(handle) else RESULT_ERR_INVALID

    override fun flush(handle: Long): Int = if (loaded && handle != 0L) nativeFlush(handle) else RESULT_ERR_INVALID

    override fun stop(handle: Long): Int = if (loaded && handle != 0L) nativeStop(handle) else RESULT_ERR_INVALID

    override fun close(handle: Long) {
        if (loaded && handle != 0L) nativeClose(handle)
    }

    override fun getPositionUs(handle: Long): Long = if (loaded && handle != 0L) nativeGetPositionUs(handle) else 0L

    override fun isDisconnected(handle: Long): Boolean = if (loaded && handle != 0L) nativeIsDisconnected(handle) else true

    override fun getStats(handle: Long): UsbStreamNativeStats {
        if (!loaded || handle == 0L) return UsbStreamNativeStats(disconnected = true)
        val raw = IntArray(6)
        if (!nativeGetStats(handle, raw)) return UsbStreamNativeStats(disconnected = true)
        return UsbStreamNativeStats(
            streamActive = raw[0] != 0,
            xrunCount = raw[1],
            feedbackFramesPerPacketQ16 = raw[2],
            disconnected = raw[3] != 0,
            inFlightUrbs = raw[4],
            queuedFrames = raw[5],
        )
    }

    @JvmStatic private external fun nativeGetNativeVersion(): Int
    @JvmStatic private external fun nativeOpenStream(
        fd: Int,
        outEndpoint: Int,
        maxPacketSize: Int,
        packetIntervalUframes: Int,
        sampleRateHz: Int,
        channelCount: Int,
        bytesPerSample: Int,
        wireMode: Int,
        feedbackEndpoint: Int,
        feedbackMaxPacket: Int,
        isUac2: Boolean,
    ): Long

    @JvmStatic private external fun nativeWrite(
        handle: Long,
        directBuffer: ByteBuffer?,
        byteArray: ByteArray?,
        offsetBytes: Int,
        sizeBytes: Int,
    ): Int

    @JvmStatic private external fun nativePlay(handle: Long): Int
    @JvmStatic private external fun nativePause(handle: Long): Int
    @JvmStatic private external fun nativeFlush(handle: Long): Int
    @JvmStatic private external fun nativeStop(handle: Long): Int
    @JvmStatic private external fun nativeClose(handle: Long)
    @JvmStatic private external fun nativeGetPositionUs(handle: Long): Long
    @JvmStatic private external fun nativeIsDisconnected(handle: Long): Boolean
    @JvmStatic private external fun nativeGetStats(handle: Long, outStats: IntArray): Boolean
}
