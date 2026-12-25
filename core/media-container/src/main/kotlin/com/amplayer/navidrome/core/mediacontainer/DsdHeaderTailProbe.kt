package com.amplayer.navidrome.core.mediacontainer

/**
 * Bounded O(1)-memory trailing ID3v2 probe helpers for DSF files whose tagger left `id3Pointer == 0`
 * (or stale `totalFileSize`) and DFF files whose tagger appended ID3 blocks after `FRM8`.
 */
internal object DsdHeaderTailProbe {

    const val MAX_TRAILING_ID3_PROBE_BYTES: Long = 256L * 1024L
    private const val MAX_POST_FORM_CHUNKS: Int = 16
    private const val MAX_TRAILING_END_SLOP_BYTES: Long = 64L
    private const val MAX_TRAILING_FOOTER_BYTES: Long = 256L

    fun isValidId3v2Header(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || bytes.size - offset < 10) return false
        if (bytes[offset] != 'I'.code.toByte() ||
            bytes[offset + 1] != 'D'.code.toByte() ||
            bytes[offset + 2] != '3'.code.toByte()
        ) {
            return false
        }
        val major = bytes[offset + 3].toInt() and 0xFF
        val minor = bytes[offset + 4].toInt() and 0xFF
        if (major !in 2..4 || minor == 0xFF) return false
        val flags = bytes[offset + 5].toInt() and 0xFF
        val reservedMask = when (major) {
            2 -> 0x3F
            3 -> 0x1F
            else -> 0x0F
        }
        if ((flags and reservedMask) != 0) return false
        for (i in 6..9) {
            if ((bytes[offset + i].toInt() and 0x80) != 0) return false
        }
        return readSynchsafe32(bytes, offset + 6) > 0L
    }

    fun hasId3v2At(
        source: DsdAudioHeaderReader.ByteSource,
        offset: Long,
        actualLength: Long,
    ): Boolean {
        if (offset < 0L || offset > actualLength - 10L) return false
        if (!source.seekTo(offset)) return false
        val hdr = ByteArray(10)
        return source.readExact(hdr) && isValidId3v2Header(hdr)
    }

    fun probeDsfTrailingId3(
        source: DsdAudioHeaderReader.ByteSource,
        actualLength: Long,
        dataEnd: Long?,
        declaredTotalFileSize: Long,
    ): Pair<Long, Long>? {
        if (!source.canSeek || actualLength < 102L) return null

        val directCandidates = buildList {
            if (dataEnd != null && dataEnd in 92L..(actualLength - 10L)) {
                add(dataEnd)
                if ((dataEnd and 1L) == 1L && dataEnd + 1L <= actualLength - 10L) {
                    add(dataEnd + 1L)
                }
            }
            if (declaredTotalFileSize in 92L..(actualLength - 10L) && declaredTotalFileSize !in this) {
                add(declaredTotalFileSize)
            }
        }
        for (offset in directCandidates) {
            if (hasId3v2At(source, offset, actualLength)) {
                return offset to (actualLength - offset)
            }
        }

        val minStart = maxOf(92L, dataEnd ?: 92L)
        if (minStart > actualLength - 10L) return null
        val windowStart = maxOf(minStart, actualLength - MAX_TRAILING_ID3_PROBE_BYTES)
        val windowLen = (actualLength - windowStart).toInt()
        if (windowLen < 10 || !source.seekTo(windowStart)) return null

        val window = ByteArray(windowLen)
        if (!source.readExact(window)) return null

        var i = 0
        val lastCandidate = window.size - 10
        while (i <= lastCandidate) {
            if (window[i] == 'I'.code.toByte() &&
                window[i + 1] == 'D'.code.toByte() &&
                window[i + 2] == '3'.code.toByte() &&
                isValidId3v2Header(window, i)
            ) {
                val declaredBody = readSynchsafe32(window, i + 6)
                val absOffset = windowStart + i.toLong()
                val expectedEnd = absOffset + 10L + declaredBody
                val endNearEof = expectedEnd in (actualLength - MAX_TRAILING_FOOTER_BYTES)..(actualLength + MAX_TRAILING_END_SLOP_BYTES)
                val major = window[i + 3].toInt() and 0xFF
                val flags = window[i + 5].toInt() and 0xFF
                val hasValidFirstFrame = (flags and 0xC0) == 0 && hasValidFrameIdAt(window, i + 10, major)
                if (endNearEof || hasValidFirstFrame) {
                    return absOffset to (actualLength - absOffset)
                }
            }
            i++
        }
        return null
    }

    fun probeDffPostFormId3(
        source: DsdAudioHeaderReader.ByteSource,
        formEnd: Long,
        actualLength: Long,
    ): Pair<Long, Long>? {
        if (!source.canSeek || actualLength <= formEnd) return null
        val startCandidates = buildList {
            add(formEnd)
            if (formEnd + 1L < actualLength) add(formEnd + 1L)
        }
        val hdr12 = ByteArray(12)
        for (start in startCandidates) {
            val remaining = actualLength - start
            if (remaining < 10L || !source.seekTo(start)) continue
            if (start != formEnd) {
                if (!source.seekTo(formEnd)) continue
                val padCheck = ByteArray(1)
                if (!source.readExact(padCheck) || padCheck[0] != 0.toByte()) continue
            }

            // Case 1: raw ID3v2 header appended directly after FRM8 without a DFF chunk wrapper.
            val peekLen = minOf(12L, remaining).toInt()
            val peek = ByteArray(peekLen)
            if (!source.readExact(peek)) continue
            if (isValidId3v2Header(peek, 0)) {
                return start to (actualLength - start)
            }

            // Case 2: one or more post-FRM8 DFF chunks (e.g., "ID3 " or "id3 ").
            if (peekLen < 12) continue
            if (!source.seekTo(start)) continue
            var chunks = 0
            while (chunks < MAX_POST_FORM_CHUNKS && source.position + 12L <= actualLength && source.readExact(hdr12)) {
                chunks++
                val chunkId = String(hdr12, 0, 4, Charsets.ISO_8859_1)
                val chunkSize = readInt64BE(hdr12, 4)
                if (chunkSize < 0L) break
                val payloadStart = source.position
                val available = actualLength - payloadStart
                if (chunkId.equals("ID3 ", ignoreCase = true) && chunkSize >= 10L && available >= 10L) {
                    val id3Size = minOf(chunkSize, available)
                    if (hasId3v2At(source, payloadStart, actualLength)) {
                        return payloadStart to id3Size
                    }
                    break
                }
                val pad = chunkSize and 1L
                val nextPos = payloadStart + chunkSize + pad
                if (nextPos <= payloadStart || nextPos > actualLength || !source.seekTo(nextPos)) break
            }
        }
        return null
    }

    private fun hasValidFrameIdAt(bytes: ByteArray, offset: Int, major: Int): Boolean {
        val idLen = if (major == 2) 3 else 4
        if (offset + idLen > bytes.size) return false
        for (i in 0 until idLen) {
            val c = bytes[offset + i].toInt() and 0xFF
            if (c !in 'A'.code..'Z'.code && c !in '0'.code..'9'.code) return false
        }
        return true
    }

    private fun readSynchsafe32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0x7FL) shl 21) or
            ((bytes[offset + 1].toLong() and 0x7FL) shl 14) or
            ((bytes[offset + 2].toLong() and 0x7FL) shl 7) or
            (bytes[offset + 3].toLong() and 0x7FL)

    private fun readUInt32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        (readUInt32BE(b, o) shl 32) or readUInt32BE(b, o + 4)
}
