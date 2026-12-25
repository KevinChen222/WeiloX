package com.amplayer.navidrome.core.mediacontainer

/**
 * Pure-JVM magic-byte signature validator for embedded cover artwork payloads.
 * Accepts JPEG, PNG, WebP, and GIF streams while rejecting corrupted or non-image bytes.
 */
object EmbeddedImageSignatureValidator {

    private const val MIN_IMAGE_BYTES: Int = 8

    fun isValidImagePayload(
        bytes: ByteArray,
        offset: Int = 0,
        length: Int = bytes.size - offset,
    ): Boolean {
        if (offset < 0 || length < MIN_IMAGE_BYTES || offset > bytes.size - length) return false
        return isJpeg(bytes, offset, length) ||
            isPng(bytes, offset, length) ||
            isWebp(bytes, offset, length) ||
            isGif(bytes, offset, length)
    }

    private fun isJpeg(b: ByteArray, o: Int, len: Int): Boolean =
        len >= 8 &&
            (b[o].toInt() and 0xFF) == 0xFF &&
            (b[o + 1].toInt() and 0xFF) == 0xD8 &&
            (b[o + 2].toInt() and 0xFF) == 0xFF

    private fun isPng(b: ByteArray, o: Int, len: Int): Boolean =
        len >= 8 &&
            (b[o].toInt() and 0xFF) == 0x89 &&
            b[o + 1] == 'P'.code.toByte() &&
            b[o + 2] == 'N'.code.toByte() &&
            b[o + 3] == 'G'.code.toByte() &&
            b[o + 4] == 0x0D.toByte() &&
            b[o + 5] == 0x0A.toByte() &&
            b[o + 6] == 0x1A.toByte() &&
            b[o + 7] == 0x0A.toByte()

    private fun isWebp(b: ByteArray, o: Int, len: Int): Boolean =
        len >= 12 &&
            b[o] == 'R'.code.toByte() &&
            b[o + 1] == 'I'.code.toByte() &&
            b[o + 2] == 'F'.code.toByte() &&
            b[o + 3] == 'F'.code.toByte() &&
            b[o + 8] == 'W'.code.toByte() &&
            b[o + 9] == 'E'.code.toByte() &&
            b[o + 10] == 'B'.code.toByte() &&
            b[o + 11] == 'P'.code.toByte()

    private fun isGif(b: ByteArray, o: Int, len: Int): Boolean =
        len >= 10 &&
            b[o] == 'G'.code.toByte() &&
            b[o + 1] == 'I'.code.toByte() &&
            b[o + 2] == 'F'.code.toByte() &&
            b[o + 3] == '8'.code.toByte() &&
            (b[o + 4] == '7'.code.toByte() || b[o + 4] == '9'.code.toByte()) &&
            b[o + 5] == 'a'.code.toByte()
}
