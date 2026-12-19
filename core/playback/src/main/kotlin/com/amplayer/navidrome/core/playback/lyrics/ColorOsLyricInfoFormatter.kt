package com.amplayer.navidrome.core.playback.lyrics

import android.os.Build
import com.amplayer.navidrome.core.model.LyricLine
import com.amplayer.navidrome.core.model.LyricsTrack
import com.amplayer.navidrome.core.model.Song

/**
 * Detects OPlus / ColorOS 15+ (Android 15 / API 35+) platforms that natively consume
 * `MediaMetadata["lyricInfo"]` and interpolate lyric timing directly from `PlaybackState`,
 * eliminating the need for 1-second background polling or Flyme ticker notifications.
 */
object OplusNativeLyricsSupport {

    const val MIN_SDK_INT: Int = 35
    private const val PROP_OPLUS_ROM_VERSION: String = "ro.build.version.oplusrom"

    val isSupported: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
        isSupported(
            sdkInt = runCatching { Build.VERSION.SDK_INT }.getOrDefault(0),
            oplusRomVersion = readSystemProperty(PROP_OPLUS_ROM_VERSION),
        )
    }

    internal fun isSupported(sdkInt: Int, oplusRomVersion: String?): Boolean =
        sdkInt >= MIN_SDK_INT && !oplusRomVersion.isNullOrBlank()

    private fun readSystemProperty(key: String): String? = runCatching {
        val systemProperties = Class.forName("android.os.SystemProperties")
        val get = systemProperties.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}

/**
 * Serializes synced [LyricsTrack] timelines into the ColorOS 15–17 platform `MediaMetadata`
 * `"lyricInfo"` JSON schema consumed natively by `OplusMediaDataManagerExImpl` for Fluid Cloud
 * expanded cards and Lockscreen immersive live lyrics.
 */
internal object ColorOsLyricInfoFormatter {

    const val EXTRA_LYRIC_INFO_KEY: String = "lyricInfo"
    const val LYRIC_TYPE_TIMED_LRC: Int = 0
    const val MAX_PAYLOAD_UTF8_BYTES: Int = 256 * 1024

    private const val CLOSING_QUOTE_AND_BRACE_BYTES: Int = 2

    internal data class FormattedLyricInfoPair(
        val logicalJson: String,
        val revisionedJson: String?,
        val revision: Int?,
    )

    private class PreparedLyricLine(
        val line: LyricLine,
        val sanitized: String,
        val escapedLine: String,
        val lineBytes: Int,
    )

    private class EncodedOptionalField(
        val field: String,
        val utf8Bytes: Int,
    )

    /**
     * Formats [track] for [song] as a `lyricInfo` JSON string with `noLyric=false`, or returns
     * `null` if [track] has no synced non-interlude lyric lines.
     *
     * Effective timestamps apply `track.offsetMs` (which already includes any persisted user
     * timing offset from `LyricsRepository`) via `(timeMs - track.offsetMs).coerceAtLeast(0L)`.
     *
     * Budget priority within [maxPayloadUtf8Bytes]:
     * 1. `lyric` (required line-timed LRC — always prioritized)
     * 2. `translationLyric` (optional timed translation LRC when [showTranslation] && `track.hasTranslation`)
     * 3. `rawLyric` (optional word-timed `<mm:ss.xxx>` LRC ONLY when `track.isWordByWord`, dropped first under pressure)
     */
    fun format(
        song: Song,
        track: LyricsTrack?,
        showTranslation: Boolean = true,
        maxPayloadUtf8Bytes: Int = MAX_PAYLOAD_UTF8_BYTES,
        artistOverride: String? = null,
        revision: Int? = null,
    ): String? {
        if (track == null || !track.isSynced || track.lines.isEmpty()) return null
        if (maxPayloadUtf8Bytes <= 0) return null

        val prefix = buildEnvelopePrefix(
            song = song,
            noLyric = false,
            artistOverride = artistOverride,
            revision = revision,
        )
        val fixedUtf8Bytes = prefix.utf8ByteLength() + CLOSING_QUOTE_AND_BRACE_BYTES
        if (fixedUtf8Bytes >= maxPayloadUtf8Bytes) return null

        val prepared = prepareFittingLines(track, fixedUtf8Bytes, maxPayloadUtf8Bytes)
        if (prepared.isEmpty()) return null

        val lrcEscaped = StringBuilder()
        var currentUtf8Bytes = fixedUtf8Bytes
        val validLines = ArrayList<Pair<LyricLine, String>>(prepared.size)
        for (i in prepared.indices) {
            val item = prepared[i]
            lrcEscaped.append(item.escapedLine)
            currentUtf8Bytes += item.lineBytes
            validLines.add(item.line to item.sanitized)
        }

        val remainingUtf8Bytes = maxPayloadUtf8Bytes - currentUtf8Bytes
        return assemblePayload(
            prefix = prefix,
            lrcEscaped = lrcEscaped,
            remainingUtf8Bytes = remainingUtf8Bytes,
            showTranslation = showTranslation,
            track = track,
            translationSupplier = { encodeTranslationField(validLines, track.offsetMs) },
            rawLyricSupplier = { encodeWordTimedRawField(validLines, track.offsetMs) },
        )
    }

    /**
     * Produces the logical (`revision = null`) payload and, only when it differs from
     * [previousLogicalJson], produces the revisioned (`revision = nextRevisionProvider()`) payload
     * while pre-escaping lyric lines once and evaluating both prefix UTF-8 byte budgets independently.
     */
    fun formatWithConditionalRevision(
        song: Song,
        track: LyricsTrack?,
        previousLogicalJson: String?,
        nextRevisionProvider: () -> Int,
        showTranslation: Boolean = true,
        maxPayloadUtf8Bytes: Int = MAX_PAYLOAD_UTF8_BYTES,
        artistOverride: String? = null,
    ): FormattedLyricInfoPair? {
        if (track == null || !track.isSynced || track.lines.isEmpty()) return null
        if (maxPayloadUtf8Bytes <= 0) return null

        val prefixNoRev = buildEnvelopePrefix(
            song = song,
            noLyric = false,
            artistOverride = artistOverride,
            revision = null,
        )
        val fixedBytesNoRev = prefixNoRev.utf8ByteLength() + CLOSING_QUOTE_AND_BRACE_BYTES
        if (fixedBytesNoRev >= maxPayloadUtf8Bytes) return null

        val prepared = prepareFittingLines(track, fixedBytesNoRev, maxPayloadUtf8Bytes)
        if (prepared.isEmpty()) return null

        val lrcEscapedNoRev = StringBuilder()
        var lineBytesNoRev = 0
        val validLinesNoRev = ArrayList<Pair<LyricLine, String>>(prepared.size)
        for (i in prepared.indices) {
            val item = prepared[i]
            lrcEscapedNoRev.append(item.escapedLine)
            lineBytesNoRev += item.lineBytes
            validLinesNoRev.add(item.line to item.sanitized)
        }

        var cachedTranslation: EncodedOptionalField? = null
        var translationComputed = false
        fun sharedTranslation(): EncodedOptionalField? {
            if (!translationComputed) {
                cachedTranslation = encodeTranslationField(validLinesNoRev, track.offsetMs)
                translationComputed = true
            }
            return cachedTranslation
        }

        var cachedRawLyric: EncodedOptionalField? = null
        var rawLyricComputed = false
        fun sharedRawLyric(): EncodedOptionalField? {
            if (!rawLyricComputed) {
                cachedRawLyric = encodeWordTimedRawField(validLinesNoRev, track.offsetMs)
                rawLyricComputed = true
            }
            return cachedRawLyric
        }

        val remainingNoRev = maxPayloadUtf8Bytes - (fixedBytesNoRev + lineBytesNoRev)
        val logicalJson = assemblePayload(
            prefix = prefixNoRev,
            lrcEscaped = lrcEscapedNoRev,
            remainingUtf8Bytes = remainingNoRev,
            showTranslation = showTranslation,
            track = track,
            translationSupplier = ::sharedTranslation,
            rawLyricSupplier = ::sharedRawLyric,
        )
        if (logicalJson == previousLogicalJson) {
            return FormattedLyricInfoPair(
                logicalJson = logicalJson,
                revisionedJson = null,
                revision = null,
            )
        }

        val revision = nextRevisionProvider()
        val prefixWithRev = buildEnvelopePrefix(
            song = song,
            noLyric = false,
            artistOverride = artistOverride,
            revision = revision,
        )
        val fixedBytesWithRev = prefixWithRev.utf8ByteLength() + CLOSING_QUOTE_AND_BRACE_BYTES
        if (fixedBytesWithRev >= maxPayloadUtf8Bytes) {
            return FormattedLyricInfoPair(
                logicalJson = logicalJson,
                revisionedJson = null,
                revision = revision,
            )
        }

        val revisionedJson = if (
            fixedBytesWithRev >= fixedBytesNoRev &&
            fixedBytesWithRev + lineBytesNoRev <= maxPayloadUtf8Bytes
        ) {
            val remainingWithRev = maxPayloadUtf8Bytes - (fixedBytesWithRev + lineBytesNoRev)
            assemblePayload(
                prefix = prefixWithRev,
                lrcEscaped = lrcEscapedNoRev,
                remainingUtf8Bytes = remainingWithRev,
                showTranslation = showTranslation,
                track = track,
                translationSupplier = ::sharedTranslation,
                rawLyricSupplier = ::sharedRawLyric,
            )
        } else if (fixedBytesWithRev >= fixedBytesNoRev) {
            val lrcEscapedWithRev = StringBuilder()
            var currentBytesWithRev = fixedBytesWithRev
            var countWithRev = 0
            for (i in prepared.indices) {
                val item = prepared[i]
                if (currentBytesWithRev + item.lineBytes > maxPayloadUtf8Bytes) break
                lrcEscapedWithRev.append(item.escapedLine)
                currentBytesWithRev += item.lineBytes
                countWithRev += 1
            }
            if (countWithRev == 0) {
                null
            } else {
                val subLines = validLinesNoRev.subList(0, countWithRev)
                val remainingWithRev = maxPayloadUtf8Bytes - currentBytesWithRev
                assemblePayload(
                    prefix = prefixWithRev,
                    lrcEscaped = lrcEscapedWithRev,
                    remainingUtf8Bytes = remainingWithRev,
                    showTranslation = showTranslation,
                    track = track,
                    translationSupplier = { encodeTranslationField(subLines, track.offsetMs) },
                    rawLyricSupplier = { encodeWordTimedRawField(subLines, track.offsetMs) },
                )
            }
        } else {
            format(
                song = song,
                track = track,
                showTranslation = showTranslation,
                maxPayloadUtf8Bytes = maxPayloadUtf8Bytes,
                artistOverride = artistOverride,
                revision = revision,
            )
        }

        return FormattedLyricInfoPair(
            logicalJson = logicalJson,
            revisionedJson = revisionedJson,
            revision = revision,
        )
    }

    private fun prepareFittingLines(
        track: LyricsTrack,
        fixedUtf8Bytes: Int,
        maxPayloadUtf8Bytes: Int,
    ): List<PreparedLyricLine> {
        var currentUtf8Bytes = fixedUtf8Bytes
        val prepared = ArrayList<PreparedLyricLine>(track.lines.size)
        for (line in track.lines) {
            if (line.isInterlude) continue
            val sanitized = sanitizeLineText(line.text)
            if (sanitized.isEmpty()) continue

            val effectiveMs = (line.startTimeMs - track.offsetMs).coerceAtLeast(0L)
            val rawLine = buildString(sanitized.length + 13) {
                appendLrcTimestamp(effectiveMs)
                append(sanitized)
                append('\n')
            }
            val escapedLine = escapeJsonContent(rawLine)
            val lineBytes = escapedLine.utf8ByteLength()
            if (currentUtf8Bytes + lineBytes > maxPayloadUtf8Bytes) break

            currentUtf8Bytes += lineBytes
            prepared.add(
                PreparedLyricLine(
                    line = line,
                    sanitized = sanitized,
                    escapedLine = escapedLine,
                    lineBytes = lineBytes,
                ),
            )
        }
        return prepared
    }

    private fun encodeTranslationField(
        validLines: List<Pair<LyricLine, String>>,
        offsetMs: Long,
    ): EncodedOptionalField? =
        buildTranslationLrc(validLines, offsetMs)?.let { translationLrc ->
            val field = buildOptionalJsonField("translationLyric", translationLrc)
            EncodedOptionalField(field = field, utf8Bytes = field.utf8ByteLength())
        }

    private fun encodeWordTimedRawField(
        validLines: List<Pair<LyricLine, String>>,
        offsetMs: Long,
    ): EncodedOptionalField? =
        buildWordTimedRawLrc(validLines, offsetMs)?.let { rawLrc ->
            val field = buildOptionalJsonField("rawLyric", rawLrc)
            EncodedOptionalField(field = field, utf8Bytes = field.utf8ByteLength())
        }

    private fun assemblePayload(
        prefix: CharSequence,
        lrcEscaped: CharSequence,
        remainingUtf8Bytes: Int,
        showTranslation: Boolean,
        track: LyricsTrack,
        translationSupplier: () -> EncodedOptionalField?,
        rawLyricSupplier: () -> EncodedOptionalField?,
    ): String {
        var remaining = remainingUtf8Bytes

        // Priority 2: optional translationLyric (included all-or-nothing only if full field fits).
        val translationField = if (showTranslation && track.hasTranslation && remaining > 24) {
            translationSupplier()?.takeIf { encoded ->
                if (encoded.utf8Bytes <= remaining) {
                    remaining -= encoded.utf8Bytes
                    true
                } else {
                    false
                }
            }?.field
        } else {
            null
        }

        // Priority 3: optional rawLyric with genuine word timestamps (never fabricated; dropped first under budget pressure).
        val rawLyricField = if (track.isWordByWord && remaining > 16) {
            rawLyricSupplier()?.takeIf { encoded ->
                if (encoded.utf8Bytes <= remaining) {
                    remaining -= encoded.utf8Bytes
                    true
                } else {
                    false
                }
            }?.field
        } else {
            null
        }

        val totalChars = prefix.length + lrcEscaped.length + 2 +
            (translationField?.length ?: 0) + (rawLyricField?.length ?: 0)
        return buildString(totalChars) {
            append(prefix)
            append(lrcEscaped)
            append('"')
            if (translationField != null) append(translationField)
            if (rawLyricField != null) append(rawLyricField)
            append('}')
        }
    }

    /** Formats an explicit `noLyric=true` payload for [song]. */
    fun formatNoLyric(
        song: Song,
        artistOverride: String? = null,
        revision: Int? = null,
    ): String = buildString {
        append(
            buildEnvelopePrefix(
                song = song,
                noLyric = true,
                artistOverride = artistOverride,
                revision = revision,
            ),
        )
        append("\"}")
    }

    fun buildSongId(song: Song, revision: Int? = null): String =
        if (revision != null) "${song.serverId.value}:${song.id}#$revision" else "${song.serverId.value}:${song.id}"

    private fun buildTranslationLrc(
        validLines: List<Pair<LyricLine, String>>,
        offsetMs: Long,
    ): String? {
        val sb = StringBuilder()
        var count = 0
        for ((line, _) in validLines) {
            val translated = line.translation?.let(::sanitizeLineText).orEmpty()
            if (translated.isEmpty()) continue
            val effectiveMs = (line.startTimeMs - offsetMs).coerceAtLeast(0L)
            sb.appendLrcTimestamp(effectiveMs)
            sb.append(translated)
            sb.append('\n')
            count++
        }
        return if (count > 0) sb.toString() else null
    }

    private fun buildWordTimedRawLrc(
        validLines: List<Pair<LyricLine, String>>,
        offsetMs: Long,
    ): String? {
        val sb = StringBuilder()
        var hasWordLines = false
        for ((line, sanitizedText) in validLines) {
            val lineMs = (line.startTimeMs - offsetMs).coerceAtLeast(0L)
            sb.appendLrcTimestamp(lineMs)
            if (line.words.isNotEmpty()) {
                hasWordLines = true
                var lastWordEndMs = lineMs
                for (word in line.words) {
                    val wordStartMs = (word.startTimeMs - offsetMs).coerceAtLeast(0L)
                    val wordEndMs = (word.endTimeMs - offsetMs).coerceAtLeast(wordStartMs)
                    val cleanWord = sanitizeWordText(word.text)
                    sb.appendWordTimestamp(wordStartMs)
                    sb.append(cleanWord)
                    if (word.isTrailingSpace && !cleanWord.endsWith(' ')) {
                        sb.append(' ')
                    }
                    lastWordEndMs = wordEndMs
                }
                sb.appendWordTimestamp(lastWordEndMs)
            } else {
                sb.appendWordTimestamp(lineMs)
                sb.append(sanitizedText)
            }
            sb.append('\n')
        }
        return if (hasWordLines) sb.toString() else null
    }

    private fun buildOptionalJsonField(name: String, rawValue: String): String =
        buildString(name.length + rawValue.length + 16) {
            append(",\"")
            append(name)
            append("\":\"")
            appendJsonEscaped(rawValue)
            append('"')
        }

    private fun buildEnvelopePrefix(
        song: Song,
        noLyric: Boolean,
        artistOverride: String? = null,
        revision: Int? = null,
    ): String {
        val songName = song.title.trim().ifEmpty { "Unknown Track" }
        val artist = artistOverride?.trim()?.ifEmpty { null }
            ?: song.displayArtist.trim().ifEmpty { "Unknown Artist" }
        val songId = buildSongId(song, revision = revision)
        return buildString(128) {
            append("{\"songName\":\"")
            appendJsonEscaped(songName)
            append("\",\"artist\":\"")
            appendJsonEscaped(artist)
            append("\",\"songId\":\"")
            appendJsonEscaped(songId)
            append("\",\"lyricType\":")
            append(LYRIC_TYPE_TIMED_LRC)
            append(",\"noLyric\":")
            append(noLyric)
            append(",\"lyric\":\"")
        }
    }

    private fun sanitizeLineText(raw: String): String {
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

    private fun sanitizeWordText(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\r', '\n', '\t' -> append(' ')
                else -> append(ch)
            }
        }
    }

    internal fun StringBuilder.appendLrcTimestamp(timeMs: Long) {
        append('[')
        appendFormattedTimestampBody(timeMs)
        append(']')
    }

    private fun StringBuilder.appendWordTimestamp(timeMs: Long) {
        append('<')
        appendFormattedTimestampBody(timeMs)
        append('>')
    }

    private fun StringBuilder.appendFormattedTimestampBody(timeMs: Long) {
        val clamped = timeMs.coerceAtLeast(0L)
        val totalSeconds = clamped / 1_000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val millis = clamped % 1_000L
        if (minutes < 10L) append('0')
        append(minutes)
        append(':')
        if (seconds < 10L) append('0')
        append(seconds)
        append('.')
        if (millis < 100L) append('0')
        if (millis < 10L) append('0')
        append(millis)
    }

    private fun escapeJsonContent(value: String): String = buildString(value.length + 8) {
        appendJsonEscaped(value)
    }

    private fun StringBuilder.appendJsonEscaped(value: String) {
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    val hex = ch.code.toString(16).padStart(4, '0')
                    append(hex)
                } else {
                    append(ch)
                }
            }
        }
    }

    private fun String.utf8ByteLength(): Int {
        var bytes = 0
        var i = 0
        while (i < length) {
            val c = this[i]
            when {
                c.code < 0x80 -> bytes += 1
                c.code < 0x800 -> bytes += 2
                Character.isHighSurrogate(c) && i + 1 < length && Character.isLowSurrogate(this[i + 1]) -> {
                    bytes += 4
                    i++
                }
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }
}
