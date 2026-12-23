package com.amplayer.navidrome.core.automation.capture

import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsErrorCodes
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32

internal sealed interface PngStreamOutcome {
    data class Valid(
        val width: Int,
        val height: Int,
        val sizeBytes: Long,
        val crc32: Long,
    ) : PngStreamOutcome

    data class Invalid(
        val errorCode: String,
        val message: String,
    ) : PngStreamOutcome
}

/**
 * Streams an incoming PNG directly to a private cache file while enforcing the 8-byte PNG
 * signature, valid 13-byte `IHDR` dimensions (`width > 0 && height > 0`), `IEND` trailer,
 * byte-size cap, and streaming `CRC32` without buffering the full image in memory.
 */
internal object StreamingPngValidator {

    private const val STREAM_BUFFER_BYTES: Int = 16 * 1024
    private const val IHDR_LENGTH: Int = 13

    private val PNG_SIGNATURE: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )
    private val TYPE_IHDR: ByteArray = byteArrayOf(
        'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
    )
    private val TYPE_IEND: ByteArray = byteArrayOf(
        'I'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'D'.code.toByte(),
    )

    fun streamAndValidate(
        input: InputStream,
        destFile: File,
        maxAllowedBytes: Long,
    ): PngStreamOutcome {
        val crc = CRC32()
        val parser = StreamingPngParser()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var totalBytes = 0L

        try {
            BufferedOutputStream(FileOutputStream(destFile), STREAM_BUFFER_BYTES).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    totalBytes += read
                    if (totalBytes > maxAllowedBytes) {
                        return PngStreamOutcome.Invalid(
                            DiagnosticsErrorCodes.SHOT_LIMIT_EXCEEDED,
                            "Screenshot payload exceeded $maxAllowedBytes byte limit",
                        )
                    }
                    val error = parser.feed(buffer, read)
                    if (error != null) {
                        return PngStreamOutcome.Invalid(DiagnosticsErrorCodes.INVALID_PNG, error)
                    }
                    crc.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
                out.flush()
            }
        } catch (err: IOException) {
            return PngStreamOutcome.Invalid(
                DiagnosticsErrorCodes.INVALID_PNG,
                err.message ?: "I/O error reading PNG",
            )
        }

        val finalError = parser.finish()
        if (finalError != null) {
            return PngStreamOutcome.Invalid(DiagnosticsErrorCodes.INVALID_PNG, finalError)
        }
        return PngStreamOutcome.Valid(
            width = parser.width,
            height = parser.height,
            sizeBytes = totalBytes,
            crc32 = crc.value,
        )
    }

    private class StreamingPngParser {
        private enum class Stage { MAGIC, CHUNK_LEN, CHUNK_TYPE, CHUNK_DATA, CHUNK_CRC, AFTER_IEND }

        private var stage = Stage.MAGIC
        private var stagePos = 0
        private var chunkIndex = 0
        private var chunkLen = 0
        private var chunkDataRemaining = 0
        private val headerBuf = ByteArray(4)
        private val ihdrBuf = ByteArray(8)
        private var currentChunkIsIhdr = false
        private var currentChunkIsIend = false
        private var seenIhdr = false
        private var seenIend = false

        var width: Int = 0
            private set
        var height: Int = 0
            private set

        fun feed(bytes: ByteArray, length: Int): String? {
            var i = 0
            while (i < length) {
                val b = bytes[i]
                when (stage) {
                    Stage.MAGIC -> {
                        if (b != PNG_SIGNATURE[stagePos]) return "Invalid PNG magic header"
                        stagePos++
                        if (stagePos == PNG_SIGNATURE.size) {
                            stage = Stage.CHUNK_LEN
                            stagePos = 0
                        }
                        i++
                    }
                    Stage.CHUNK_LEN -> {
                        headerBuf[stagePos++] = b
                        if (stagePos == 4) {
                            val parsedLen = readIntBigEndian(headerBuf, 0)
                            if (parsedLen < 0) return "Negative or oversized PNG chunk length"
                            chunkLen = parsedLen
                            stage = Stage.CHUNK_TYPE
                            stagePos = 0
                        }
                        i++
                    }
                    Stage.CHUNK_TYPE -> {
                        headerBuf[stagePos++] = b
                        if (stagePos == 4) {
                            val isIhdr = matchesChunkType(headerBuf, TYPE_IHDR)
                            val isIend = matchesChunkType(headerBuf, TYPE_IEND)
                            if (chunkIndex == 0) {
                                if (!isIhdr || chunkLen != IHDR_LENGTH) {
                                    return "First PNG chunk must be 13-byte IHDR"
                                }
                                seenIhdr = true
                            }
                            if (isIend && chunkLen != 0) return "PNG IEND chunk must have length 0"
                            currentChunkIsIhdr = isIhdr
                            currentChunkIsIend = isIend
                            chunkDataRemaining = chunkLen
                            stagePos = 0
                            stage = if (chunkLen > 0) Stage.CHUNK_DATA else Stage.CHUNK_CRC
                        }
                        i++
                    }
                    Stage.CHUNK_DATA -> {
                        if (currentChunkIsIhdr) {
                            val offset = chunkLen - chunkDataRemaining
                            if (offset < 8) ihdrBuf[offset] = b
                            chunkDataRemaining--
                            i++
                        } else {
                            val skip = minOf(chunkDataRemaining, length - i)
                            chunkDataRemaining -= skip
                            i += skip
                        }
                        if (chunkDataRemaining == 0) {
                            if (currentChunkIsIhdr) {
                                width = readIntBigEndian(ihdrBuf, 0)
                                height = readIntBigEndian(ihdrBuf, 4)
                                if (width <= 0 || height <= 0) return "PNG IHDR dimensions must be positive"
                            }
                            stage = Stage.CHUNK_CRC
                            stagePos = 0
                        }
                    }
                    Stage.CHUNK_CRC -> {
                        val take = minOf(4 - stagePos, length - i)
                        stagePos += take
                        i += take
                        if (stagePos == 4) {
                            chunkIndex++
                            stagePos = 0
                            if (currentChunkIsIend) {
                                seenIend = true
                                stage = Stage.AFTER_IEND
                            } else {
                                stage = Stage.CHUNK_LEN
                            }
                        }
                    }
                    Stage.AFTER_IEND -> return "Unexpected trailing bytes after PNG IEND chunk"
                }
            }
            return null
        }

        fun finish(): String? = when {
            !seenIhdr -> "Missing PNG IHDR header"
            !seenIend || stage != Stage.AFTER_IEND -> "Truncated PNG stream missing IEND trailer"
            width <= 0 || height <= 0 -> "Invalid PNG dimensions"
            else -> null
        }

        private fun matchesChunkType(actual: ByteArray, expected: ByteArray): Boolean =
            actual[0] == expected[0] && actual[1] == expected[1] &&
                actual[2] == expected[2] && actual[3] == expected[3]

        private fun readIntBigEndian(buf: ByteArray, offset: Int): Int =
            ((buf[offset].toInt() and 0xFF) shl 24) or
                ((buf[offset + 1].toInt() and 0xFF) shl 16) or
                ((buf[offset + 2].toInt() and 0xFF) shl 8) or
                (buf[offset + 3].toInt() and 0xFF)
    }
}
