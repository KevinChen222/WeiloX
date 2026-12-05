package com.amplayer.navidrome.core.playback.lyrics

import com.amplayer.navidrome.core.model.LyricsTrack
import kotlin.math.ceil

/**
 * Resolved lockscreen subtitle frame and wall-clock delay until the next lyric boundary.
 *
 * When [displayText] is `null`, the caller should restore the real track artist.
 * When [nextTransitionDelayMs] is `null`, no further transitions remain on this track.
 */
data class LockscreenLyricFrame(
    val displayText: String?,
    val nextTransitionDelayMs: Long?,
)

private data class ValidLockscreenLine(
    val startTimeMs: Long,
    val endTimeMs: Long?,
    val text: String,
)

private const val MIN_PLAYBACK_SPEED: Float = 0.25f
private const val MAX_PLAYBACK_SPEED: Float = 4.0f

/**
 * Pure event-driven resolver for lockscreen media-subtitle lyrics.
 *
 * Uses `effectivePosMs = positionMs + track.offsetMs` (matching `LyricsTrack.activeLineIndexAt`
 * and `ColorOsLyricInfoFormatter`) and scales the media-time delta by [playbackSpeed] so callers
 * can suspend directly until the next lyric boundary with zero periodic polling.
 */
fun resolveLockscreenLyricFrame(
    track: LyricsTrack,
    positionMs: Long,
    playbackSpeed: Float,
    minDelayMs: Long = 200L,
): LockscreenLyricFrame {
    if (!track.isSynced || track.lines.isEmpty()) {
        return LockscreenLyricFrame(displayText = null, nextTransitionDelayMs = null)
    }

    val validLines = ArrayList<ValidLockscreenLine>(track.lines.size)
    for (line in track.lines) {
        if (line.isInterlude) continue
        val sanitized = sanitizeLockscreenLine(line.text)
        if (sanitized.isEmpty()) continue
        val validEnd = line.endTimeMs?.takeIf { it > line.startTimeMs }
        validLines.add(
            ValidLockscreenLine(
                startTimeMs = line.startTimeMs,
                endTimeMs = validEnd,
                text = sanitized,
            ),
        )
    }
    if (validLines.isEmpty()) {
        return LockscreenLyricFrame(displayText = null, nextTransitionDelayMs = null)
    }

    val effectivePosMs = positionMs + track.offsetMs
    val activeIdx = validLines.indexOfLast { it.startTimeMs <= effectivePosMs }

    if (activeIdx < 0) {
        val first = validLines[0]
        val deltaMs = (first.startTimeMs - effectivePosMs).coerceAtLeast(1L)
        return LockscreenLyricFrame(
            displayText = null,
            nextTransitionDelayMs = scaleDelayMs(deltaMs, playbackSpeed, minDelayMs),
        )
    }

    val active = validLines[activeIdx]
    val next = validLines.getOrNull(activeIdx + 1)
    val endMs = active.endTimeMs

    if (endMs != null && effectivePosMs >= endMs) {
        val nextDelay = next?.let {
            scaleDelayMs((it.startTimeMs - effectivePosMs).coerceAtLeast(1L), playbackSpeed, minDelayMs)
        }
        return LockscreenLyricFrame(displayText = null, nextTransitionDelayMs = nextDelay)
    }

    val nextBoundaryMs: Long? = when {
        endMs != null && endMs > effectivePosMs && (next == null || endMs < next.startTimeMs) -> endMs
        next != null -> next.startTimeMs
        else -> null
    }
    val nextDelay = nextBoundaryMs?.let {
        scaleDelayMs((it - effectivePosMs).coerceAtLeast(1L), playbackSpeed, minDelayMs)
    }
    return LockscreenLyricFrame(
        displayText = active.text,
        nextTransitionDelayMs = nextDelay,
    )
}

private fun scaleDelayMs(
    mediaDeltaMs: Long,
    playbackSpeed: Float,
    minDelayMs: Long,
): Long {
    val safeSpeed = if (playbackSpeed.isFinite()) {
        playbackSpeed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
    } else {
        1f
    }
    val wallMs = ceil(mediaDeltaMs.toDouble() / safeSpeed.toDouble()).toLong()
    return wallMs.coerceAtLeast(minDelayMs.coerceAtLeast(1L))
}

private fun sanitizeLockscreenLine(raw: String): String {
    if (raw.isBlank()) return ""
    val sb = StringBuilder(raw.length)
    var lastWasSpace = true
    for (ch in raw) {
        val normalized = when (ch) {
            '\r', '\n', '\t' -> ' '
            else -> ch
        }
        if (normalized == ' ') {
            if (!lastWasSpace) {
                sb.append(' ')
                lastWasSpace = true
            }
        } else {
            sb.append(normalized)
            lastWasSpace = false
        }
    }
    val end = if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.length - 1 else sb.length
    return sb.substring(0, end)
}
