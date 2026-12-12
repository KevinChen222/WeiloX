package com.amplayer.navidrome.core.pluginruntime.pkg

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Low-level archive security scanner and bounded stream-inflator for `.zip` / `.wlxplugin` packages.
 *
 * Inspects Central Directory UNIX permissions before decompression (blocking symlinks, special files,
 * encrypted entries, and Zip Slip traversal), enforces bounded byte counters during inflation, and
 * validates UTF-8 text files against binary magic headers and NUL bytes.
 */
internal object ZipArchiveSecurityScanner {

    private const val MAX_RAW_ZIP_ENTRIES: Int = 256
    private const val EOCD_SIGNATURE: Int = 0x06054B50
    private const val CD_HEADER_SIGNATURE: Int = 0x02014B50
    private const val UNIX_FILE_TYPE_MASK: Int = 0xF000
    private const val UNIX_TYPE_SYMLINK: Int = 0xA000
    private const val UNIX_TYPE_REGULAR: Int = 0x8000
    private const val UNIX_TYPE_DIRECTORY: Int = 0x4000

    fun isZipBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    fun inflateValidatedZipEntries(rawZipBytes: ByteArray): LinkedHashMap<String, ByteArray> {
        require(rawZipBytes.isNotEmpty()) { "Plugin ZIP package is empty" }
        require(isZipBytes(rawZipBytes)) {
            "Invalid plugin archive: missing ZIP magic header (PK\\x03\\x04)"
        }
        require(rawZipBytes.size <= PluginZipExtractor.MAX_RAW_ZIP_BYTES) {
            "Plugin ZIP archive (${rawZipBytes.size / 1024} KiB) exceeds ${PluginZipExtractor.MAX_RAW_ZIP_BYTES / 1024} KiB limit"
        }

        inspectCentralDirectory(rawZipBytes)

        val rawFiles = LinkedHashMap<String, ByteArray>()
        var rawEntryCount = 0
        var totalUncompressed = 0

        ZipInputStream(ByteArrayInputStream(rawZipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                rawEntryCount++
                if (rawEntryCount > MAX_RAW_ZIP_ENTRIES) {
                    throw SecurityException("Plugin ZIP exceeds maximum raw archive entry count ($MAX_RAW_ZIP_ENTRIES)")
                }

                val rawName = entry.name.orEmpty()
                if (isArchiveJunkPath(rawName)) {
                    drainEntryBounded(zis, PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES)
                    zis.closeEntry()
                    continue
                }

                val isDir = entry.isDirectory || rawName.endsWith("/")
                val normalizedPath = normalizeAndValidateEntryPath(
                    rawPath = if (isDir) rawName.trimEnd('/') else rawName,
                    allowEmptyForRootDir = isDir,
                )
                if (isDir) {
                    zis.closeEntry()
                    continue
                }

                if (rawFiles.size >= PluginZipExtractor.MAX_ENTRIES) {
                    throw IllegalArgumentException(
                        "Plugin package exceeds maximum file count (${PluginZipExtractor.MAX_ENTRIES} files)",
                    )
                }
                if (normalizedPath in rawFiles) {
                    throw SecurityException("Duplicate file entry in plugin ZIP: '$normalizedPath'")
                }

                val remainingTotal = PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES - totalUncompressed
                val singleFileCap = minOf(PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES, remainingTotal)
                val fileBytes = readEntryBounded(
                    zis = zis,
                    entryPath = normalizedPath,
                    maxSingleBytes = PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES,
                    remainingTotalBytes = remainingTotal,
                    effectiveCap = singleFileCap,
                )
                totalUncompressed += fileBytes.size
                rawFiles[normalizedPath] = fileBytes
                zis.closeEntry()
            }
        }
        return rawFiles
    }

    fun detectSafeRasterIconExtension(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        if (bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() &&
            bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0x0A.toByte()
        ) {
            return "png"
        }
        if (bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "jpg"
        }
        if (bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "webp"
        }
        return null
    }

    fun decodeAndValidateTextFile(path: String, bytes: ByteArray): String {
        assertNoBinaryMagicOrNul(path, bytes)
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (t: Throwable) {
            throw SecurityException("File '$path' is not valid UTF-8 text", t)
        }
    }

    fun normalizeAndValidateEntryPath(
        rawPath: String,
        allowEmptyForRootDir: Boolean = false,
    ): String {
        if (rawPath.any { ch -> ch.code < 0x20 || ch.code == 0x7F }) {
            throw SecurityException("Blocked control character in archive entry path")
        }
        if (rawPath.contains('\\')) {
            throw SecurityException("Blocked backslash in archive entry path: '$rawPath'")
        }
        if (rawPath.startsWith("/")) {
            throw SecurityException("Blocked absolute path in archive entry: '$rawPath'")
        }
        val stripped = if (rawPath.startsWith("./")) rawPath.removePrefix("./") else rawPath
        if (stripped.isEmpty()) {
            if (allowEmptyForRootDir) return ""
            throw SecurityException("Archive entry path is empty")
        }
        val segments = stripped.split('/')
        if (segments.first().contains(':')) {
            throw SecurityException("Blocked drive-prefixed path in archive entry: '$rawPath'")
        }
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw SecurityException("Blocked unsafe path segment in archive entry: '$rawPath'")
            }
        }
        return segments.joinToString("/")
    }

    fun isArchiveJunkPath(rawPath: String): Boolean {
        if (rawPath.startsWith("/") || rawPath.contains('\\') || rawPath.contains("..")) return false
        if (rawPath.any { ch -> ch.code < 0x20 || ch.code == 0x7F }) return false
        val cleaned = rawPath.trimStart('/')
        if (cleaned == "__MACOSX" || cleaned.startsWith("__MACOSX/")) return true
        val base = cleaned.trimEnd('/').substringAfterLast('/')
        return base == ".DS_Store" || base == "Thumbs.db" || base.startsWith("._")
    }

    fun fileExtensionLower(path: String): String {
        val fileName = path.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.lastIndex) return ""
        return fileName.substring(dot + 1).lowercase(Locale.ROOT)
    }

    private fun inspectCentralDirectory(zipBytes: ByteArray) {
        val eocdOffset = findEocdOffset(zipBytes)
            ?: throw IllegalArgumentException("Invalid ZIP archive: missing End of Central Directory record")
        val buf = ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN)
        val cdEntries = buf.getShort(eocdOffset + 10).toInt() and 0xFFFF
        val cdSize = buf.getInt(eocdOffset + 12).toLong() and 0xFFFFFFFFL
        val cdOffset = buf.getInt(eocdOffset + 16).toLong() and 0xFFFFFFFFL

        if (cdOffset + cdSize > eocdOffset.toLong()) {
            throw SecurityException("Corrupt ZIP Central Directory bounds")
        }
        if (cdEntries > MAX_RAW_ZIP_ENTRIES) {
            throw SecurityException("Plugin ZIP exceeds maximum raw archive entry count ($MAX_RAW_ZIP_ENTRIES)")
        }

        var pos = cdOffset.toInt()
        val end = (cdOffset + cdSize).toInt()
        var parsed = 0
        while (pos < end) {
            if (pos + 46 > end) {
                throw SecurityException("Truncated ZIP Central Directory header")
            }
            if (buf.getInt(pos) != CD_HEADER_SIGNATURE) {
                throw SecurityException("Invalid ZIP Central Directory header signature")
            }
            val versionMadeBy = buf.getShort(pos + 4).toInt() and 0xFFFF
            val hostOs = (versionMadeBy ushr 8) and 0xFF
            val flags = buf.getShort(pos + 8).toInt() and 0xFFFF
            val nameLen = buf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = buf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = buf.getShort(pos + 32).toInt() and 0xFFFF
            val externalAttrs = buf.getInt(pos + 38)

            val nextPos = pos + 46 + nameLen + extraLen + commentLen
            if (nextPos > end) {
                throw SecurityException("Corrupt ZIP Central Directory entry length")
            }
            val entryName = String(zipBytes, pos + 46, nameLen, Charsets.UTF_8)

            if ((flags and 0x0001) != 0) {
                throw IllegalArgumentException("Encrypted ZIP entries are not supported: '$entryName'")
            }

            val unixMode = (externalAttrs ushr 16) and 0xFFFF
            val unixFileType = unixMode and UNIX_FILE_TYPE_MASK
            if (hostOs == 3 || hostOs == 19 || unixFileType != 0) {
                if (unixFileType == UNIX_TYPE_SYMLINK) {
                    throw SecurityException("Blocked symlink entry in plugin ZIP: '$entryName'")
                }
                if (unixFileType != 0 &&
                    unixFileType != UNIX_TYPE_REGULAR &&
                    unixFileType != UNIX_TYPE_DIRECTORY
                ) {
                    throw SecurityException("Blocked special file entry in plugin ZIP: '$entryName'")
                }
            }

            if (!isArchiveJunkPath(entryName)) {
                val isDir = entryName.endsWith("/") || unixFileType == UNIX_TYPE_DIRECTORY
                normalizeAndValidateEntryPath(
                    rawPath = if (isDir) entryName.trimEnd('/') else entryName,
                    allowEmptyForRootDir = isDir,
                )
            }

            parsed++
            if (parsed > MAX_RAW_ZIP_ENTRIES) {
                throw SecurityException("Plugin ZIP exceeds maximum raw archive entry count ($MAX_RAW_ZIP_ENTRIES)")
            }
            pos = nextPos
        }
    }

    private fun findEocdOffset(zipBytes: ByteArray): Int? {
        if (zipBytes.size < 22) return null
        val minOffset = maxOf(0, zipBytes.size - 65_557)
        val buf = ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in (zipBytes.size - 22) downTo minOffset) {
            if (buf.getInt(i) == EOCD_SIGNATURE) {
                val commentLen = buf.getShort(i + 20).toInt() and 0xFFFF
                if (i + 22 + commentLen == zipBytes.size) {
                    return i
                }
            }
        }
        return null
    }

    private fun readEntryBounded(
        zis: ZipInputStream,
        entryPath: String,
        maxSingleBytes: Int,
        remainingTotalBytes: Int,
        effectiveCap: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var written = 0
        while (true) {
            val read = zis.read(buf)
            if (read == -1) break
            written += read
            if (written > maxSingleBytes) {
                throw IllegalArgumentException(
                    "File '$entryPath' exceeds ${maxSingleBytes / 1024} KiB single-file limit",
                )
            }
            if (written > remainingTotalBytes || written > effectiveCap) {
                throw IllegalArgumentException(
                    "Plugin package total uncompressed size exceeds ${PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun drainEntryBounded(zis: ZipInputStream, maxBytes: Int) {
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = zis.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("Archive metadata entry exceeds safe size limit")
            }
        }
    }

    private fun assertNoBinaryMagicOrNul(path: String, bytes: ByteArray) {
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isElf = b0 == 0x7F && b1 == 0x45 && b2 == 0x4C && b3 == 0x46
            val isDex = b0 == 0x64 && b1 == 0x65 && b2 == 0x78 && b3 == 0x0A
            val isNestedZip = b0 == 0x50 && b1 == 0x4B && ((b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06))
            val isWasm = b0 == 0x00 && b1 == 0x61 && b2 == 0x73 && b3 == 0x6D
            val isMachO = (b0 == 0xFE && b1 == 0xED && b2 == 0xFA && (b3 == 0xCE || b3 == 0xCF)) ||
                ((b0 == 0xCE || b0 == 0xCF) && b1 == 0xFA && b2 == 0xED && b3 == 0xFE) ||
                (b0 == 0xCA && b1 == 0xFE && b2 == 0xBA && b3 == 0xBE)
            if (isElf || isDex || isNestedZip || isWasm || isMachO) {
                throw SecurityException("Blocked binary magic header inside text/code file '$path'")
            }
        }
        if (bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0x1F &&
            (bytes[1].toInt() and 0xFF) == 0x8B
        ) {
            throw SecurityException("Blocked compressed binary stream inside text/code file '$path'")
        }
        for (b in bytes) {
            if (b == 0.toByte()) {
                throw SecurityException("Blocked binary NUL byte inside text/code file '$path'")
            }
        }
    }
}
