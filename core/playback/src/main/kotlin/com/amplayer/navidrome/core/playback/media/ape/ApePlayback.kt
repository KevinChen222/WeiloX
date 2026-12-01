package com.amplayer.navidrome.core.playback.media.ape

internal const val LOCAL_APE_MIME = "audio/ape"

internal fun isApeMime(mimeType: String?): Boolean {
    val type = mimeType?.substringBefore(';')?.trim()
    return type.equals(LOCAL_APE_MIME, ignoreCase = true) || type.equals("audio/x-ape", ignoreCase = true)
}

/** SAF document IDs can be opaque. Use the scanned suffix or an explicit APE MIME type. */
internal fun isLocalApe(scheme: String?, path: String?, mimeType: String?, suffix: String? = null): Boolean {
    val isFile = scheme.equals("file", ignoreCase = true)
    if (!isFile && !scheme.equals("content", ignoreCase = true)) return false
    if (isFile && path?.endsWith(".ape", ignoreCase = true) == true) return true
    if (!suffix.isNullOrBlank()) return suffix.trim().equals("ape", ignoreCase = true)
    return isApeMime(mimeType)
}

private const val US_PER_SECOND = 1_000_000L

/** Android can round a frame's PTS down to a whole microsecond. Recover the nearest frame. */
internal fun apeFrameAtTime(timeUs: Long, sampleRate: Int): Long =
    apeFrameAtTime(timeUs, sampleRate, US_PER_SECOND / 2)

/** First frame at or after a boundary, used for both inclusive start and exclusive end. */
internal fun apeClipFrame(timeUs: Long, sampleRate: Int): Long =
    apeFrameAtTime(timeUs, sampleRate, US_PER_SECOND - 1)

private fun apeFrameAtTime(timeUs: Long, sampleRate: Int, rounding: Long): Long =
    timeUs / US_PER_SECOND * sampleRate + (timeUs % US_PER_SECOND * sampleRate + rounding) / US_PER_SECOND

internal fun apeFrameTimeUs(frame: Long, sampleRate: Int): Long =
    frame / sampleRate * US_PER_SECOND + frame % sampleRate * US_PER_SECOND / sampleRate

/** Returns packet-relative offsets within the absolute PCM interval [startUs, endUs). */
internal fun apePcmWindow(
    firstFrame: Long,
    frameCount: Int,
    sampleRate: Int,
    startUs: Long,
    endUs: Long?,
): IntRange {
    val start = (apeClipFrame(startUs, sampleRate) - firstFrame).coerceIn(0, frameCount.toLong()).toInt()
    val end = endUs?.let {
        (apeClipFrame(it, sampleRate) - firstFrame).coerceIn(0, frameCount.toLong()).toInt()
    } ?: frameCount
    return start until end
}
