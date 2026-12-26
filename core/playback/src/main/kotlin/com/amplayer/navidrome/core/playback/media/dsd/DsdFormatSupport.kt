package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.amplayer.navidrome.core.mediacontainer.DstDecodeException
import com.amplayer.navidrome.core.mediacontainer.SacdEncryptedIsoException
import com.amplayer.navidrome.core.model.DsdDeliveryMode

/**
 * Typed cause attached to Media3 [ParserException] when encountering unsupported DST variants.
 */
internal class DsdDstUnsupportedException(
    message: String = "DST-compressed DSDIFF (.dff) playback is not supported",
) : IllegalStateException(message)

/**
 * Typed cause attached to Media3 [ParserException] when a DSF, DFF, DST, or SACD container is
 * corrupted or truncated before valid stream headers or frames can be decoded.
 */
internal class DsdMalformedContainerException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

internal object DsdErrorClassifier {
    const val ERROR_CODE_DSD_DST_UNSUPPORTED: String = "ERROR_CODE_DSD_DST_UNSUPPORTED"
    const val ERROR_CODE_DSD_MALFORMED: String = "ERROR_CODE_DSD_MALFORMED"
    const val ERROR_CODE_SACD_ENCRYPTED: String = "ERROR_CODE_SACD_ENCRYPTED"

    fun classifyCauseChain(chain: List<Throwable>): String? = when {
        chain.any { it is SacdEncryptedIsoException } -> ERROR_CODE_SACD_ENCRYPTED
        chain.any { it is DsdDstUnsupportedException } -> ERROR_CODE_DSD_DST_UNSUPPORTED
        chain.any { it is DsdMalformedContainerException || it is DstDecodeException } -> ERROR_CODE_DSD_MALFORMED
        else -> null
    }
}

@UnstableApi
internal object DsdFormatSupport {
    const val REASON_MULTICHANNEL_DOWNMIX: String = "multichannel_downmix_to_stereo"

    /**
     * Maps exact 44.1 kHz and 48 kHz DSD family sampling rates (DSD64/128/256/512/1024) to an
     * exact power-of-two decimated PCM Float rate (`>= 32x`), preserving 44.1k vs 48k families
     * without cross-family resampling.
     */
    fun resolveTargetPcmRate(
        dsdSampleRateHz: Int,
        supportedSampleRatesHz: List<Int> = emptyList(),
        maxDecimationBytes: Int = 32,
    ): Pair<Int, Int> {
        val cappedMaxDec = maxDecimationBytes.coerceIn(4, 32)
        val validSupported = supportedSampleRatesHz.filter { it in 1..384_000 }.toSet()
        if (validSupported.isNotEmpty()) {
            var decBytes = 4
            while (decBytes <= cappedMaxDec) {
                val ratio = decBytes * 8
                if (dsdSampleRateHz % ratio == 0) {
                    val pcmRate = dsdSampleRateHz / ratio
                    if (pcmRate in validSupported) {
                        return pcmRate to decBytes
                    }
                }
                decBytes *= 2
            }
            val maxRate = validSupported.max().coerceIn(44_100, 384_000)
            var dec = 4
            while (dsdSampleRateHz > maxRate * (dec * 8) && dec < cappedMaxDec) dec *= 2
            val ratio = dec * 8
            val pcmRate = dsdSampleRateHz / ratio
            if (pcmRate in 1..384_000 && dsdSampleRateHz % ratio == 0) {
                return pcmRate to dec
            }
        }
        var decBytes = 4
        while (dsdSampleRateHz > 192_000 * (decBytes * 8) && decBytes < cappedMaxDec) decBytes *= 2
        val ratio = decBytes * 8
        val pcmRate = dsdSampleRateHz / ratio
        if (pcmRate !in 1..192_000 || dsdSampleRateHz % ratio != 0) {
            throw ParserException.createForUnsupportedContainerFeature("Unsupported DSD rate $dsdSampleRateHz Hz")
        }
        return pcmRate to decBytes
    }

    fun DsdExtractor.DsdHeaderInfo.durationUs(): Long = frameTimeUs(totalPcmFrames)

    fun DsdExtractor.DsdHeaderInfo.frameTimeUs(frame: Long): Long {
        val seconds = frame / pcmSampleRateHz
        val micros = frame % pcmSampleRateHz * C.MICROS_PER_SECOND / pcmSampleRateHz
        if (seconds > (Long.MAX_VALUE - micros) / C.MICROS_PER_SECOND) return Long.MAX_VALUE
        return seconds * C.MICROS_PER_SECOND + micros
    }

    fun DsdExtractor.DsdHeaderInfo.seekFrame(timeUs: Long): Long {
        val clamped = timeUs.coerceIn(0L, durationUs())
        // Floor against the same whole-microsecond timestamps emitted by the extractor.
        val target = clamped / C.MICROS_PER_SECOND * pcmSampleRateHz +
            ((clamped % C.MICROS_PER_SECOND + 1) * pcmSampleRateHz - 1) / C.MICROS_PER_SECOND
        val frame = minOf(target, totalPcmFrames)
        if (kind != DsdExtractor.ContainerKind.DSF) return frame
        val framesPerBlock = blockSizePerChannel / decimationBytesPerSample
        return frame / framesPerBlock * framesPerBlock
    }

    fun DsdExtractor.DsdHeaderInfo.bytePosition(frame: Long): Long =
        dataStart + frame * (decimationBytesPerSample.toLong() * sourceChannels)

    class DsdSeekMap(private val info: DsdExtractor.DsdHeaderInfo) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = info.durationUs()
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val frame = info.seekFrame(timeUs)
            return SeekMap.SeekPoints(SeekPoint(info.frameTimeUs(frame), info.bytePosition(frame)))
        }
    }

    fun isStereoDopCompatible(sourceChannels: Int): Boolean = sourceChannels == 2

    fun shouldDownmixToStereo(
        sourceChannels: Int,
        deliveryMode: DsdDeliveryMode,
        downmixEnabled: Boolean,
    ): Boolean = downmixEnabled && deliveryMode == DsdDeliveryMode.DSD_TO_PCM && sourceChannels > 2
}
