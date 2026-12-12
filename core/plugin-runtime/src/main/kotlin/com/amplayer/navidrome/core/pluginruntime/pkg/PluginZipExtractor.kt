package com.amplayer.navidrome.core.pluginruntime.pkg

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Validated, sanitized result of extracting a WeiloX `.zip` / `.wlxplugin` multi-file modular
 * plugin package (or reading an unpacked plugin directory).
 */
data class ExtractedPluginPackage(
    val manifest: PluginPackageManifest,
    val manifestRawJson: String,
    val entryModulePath: String,
    val modules: Map<String, String>,
    val locales: Map<String, Map<String, String>>,
    val iconBytes: ByteArray?,
    val iconExtension: String?,
    val rawZipBytes: ByteArray,
    val fileCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExtractedPluginPackage) return false
        return manifest == other.manifest &&
            manifestRawJson == other.manifestRawJson &&
            entryModulePath == other.entryModulePath &&
            modules == other.modules &&
            locales == other.locales &&
            iconBytes.contentEquals(other.iconBytes) &&
            iconExtension == other.iconExtension &&
            rawZipBytes.contentEquals(other.rawZipBytes) &&
            fileCount == other.fileCount
    }

    override fun hashCode(): Int {
        var result = manifest.hashCode()
        result = 31 * result + manifestRawJson.hashCode()
        result = 31 * result + entryModulePath.hashCode()
        result = 31 * result + modules.hashCode()
        result = 31 * result + locales.hashCode()
        result = 31 * result + (iconBytes?.contentHashCode() ?: 0)
        result = 31 * result + (iconExtension?.hashCode() ?: 0)
        result = 31 * result + rawZipBytes.contentHashCode()
        result = 31 * result + fileCount
        return result
    }
}

/**
 * Security-hardened extractor and deterministic packer for WeiloX `.zip` / `.wlxplugin` modular
 * plugin packages.
 *
 * Security invariants enforced unconditionally:
 * - Auto-unwraps a single top-level wrapper directory (`my-plugin/plugin.json` -> `plugin.json`)
 *   and ignores macOS/Windows archive junk (`__MACOSX/`, `.DS_Store`, `Thumbs.db`).
 * - Blocks Zip Slip (`..`, leading `/`, `\`, drive prefixes, control characters, duplicate paths).
 * - Inspects ZIP Central Directory UNIX attributes to block symlinks and special files.
 * - Blocks executable/binary/markup extensions (`.so`, `.dex`, `.jar`, `.apk`, `.exe`, `.sh`,
 *   `.wasm`, `.svg`, `.xml`, `.html`, etc.) and binary magic headers (ELF, DEX, nested ZIP, WASM,
 *   Mach-O, GZIP, NUL bytes) inside code/JSON files.
 * - Enforces bounded streaming inflation (never trusting `ZipEntry.size`):
 *   - Total uncompressed `<= 4 MiB` ([MAX_TOTAL_UNCOMPRESSED_BYTES])
 *   - Single text/code/JSON file `<= 1 MiB` ([MAX_SINGLE_TEXT_FILE_BYTES])
 *   - Bundled icon `<= 128 KiB` ([MAX_ICON_BYTES]) with valid PNG/WebP/JPEG magic bytes only
 *   - Maximum `64` files ([MAX_ENTRIES])
 */
object PluginZipExtractor {

    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Int = 4 * 1024 * 1024
    const val MAX_RAW_ZIP_BYTES: Int = MAX_TOTAL_UNCOMPRESSED_BYTES + 256 * 1024
    const val MAX_SINGLE_TEXT_FILE_BYTES: Int = 1 * 1024 * 1024
    const val MAX_ICON_BYTES: Int = 128 * 1024
    const val MAX_BACKUP_ZIP_BYTES: Int = 2 * 1024 * 1024
    const val MAX_ENTRIES: Int = 64

    private const val MAX_RAW_ZIP_ENTRIES: Int = 256
    private const val EOCD_SIGNATURE: Int = 0x06054B50
    private const val CD_HEADER_SIGNATURE: Int = 0x02014B50
    private const val UNIX_FILE_TYPE_MASK: Int = 0xF000
    private const val UNIX_TYPE_SYMLINK: Int = 0xA000
    private const val UNIX_TYPE_REGULAR: Int = 0x8000
    private const val UNIX_TYPE_DIRECTORY: Int = 0x4000

    private val FORBIDDEN_EXTENSIONS: Set<String> = setOf(
        "so", "dex", "odex", "vdex", "jar", "apk", "aab",
        "exe", "dll", "dylib", "sh", "bash", "zsh", "bat", "cmd", "ps1",
        "wasm", "class", "elf", "bin", "msi", "dmg", "app",
        "svg", "xml", "html", "htm", "xhtml",
        "zip", "wlxplugin", "gz", "tgz", "tar", "rar", "7z", "bz2", "xz",
        "py", "pyc", "rb", "pl", "php",
    )

    private val CODE_AND_DATA_EXTENSIONS: Set<String> = setOf("js", "cjs", "json")
    private val ICON_EXTENSIONS: Set<String> = setOf("png", "webp", "jpg", "jpeg")
    private val DOC_TEXT_EXTENSIONS: Set<String> = setOf("md", "txt")
    private val DOC_BASENAMES: Set<String> = setOf("LICENSE", "README", "NOTICE", "CHANGELOG")

    private val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    /**
     * Returns `true` when [bytes] starts with the standard ZIP local file header magic `PK\x03\x04`.
     */
    fun isZipBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()

    /**
     * Extracts, validates, and sanitizes a `.zip` / `.wlxplugin` plugin package from raw bytes.
     */
    fun extractFromZipBytes(rawZipBytes: ByteArray): ExtractedPluginPackage {
        require(rawZipBytes.isNotEmpty()) { "Plugin ZIP package is empty" }
        require(isZipBytes(rawZipBytes)) {
            "Invalid plugin archive: missing ZIP magic header (PK\\x03\\x04)"
        }
        require(rawZipBytes.size <= MAX_RAW_ZIP_BYTES) {
            "Plugin ZIP archive (${rawZipBytes.size / 1024} KiB) exceeds ${MAX_RAW_ZIP_BYTES / 1024} KiB limit"
        }

        // 1. Inspect Central Directory headers for UNIX symlinks, special files, encryption, and Zip Slip.
        inspectCentralDirectory(rawZipBytes)

        // 2. Stream-inflate with hard byte counters (never trusting ZipEntry.size).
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
                    drainEntryBounded(zis, MAX_SINGLE_TEXT_FILE_BYTES)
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

                if (rawFiles.size >= MAX_ENTRIES) {
                    throw IllegalArgumentException(
                        "Plugin package exceeds maximum file count ($MAX_ENTRIES files)",
                    )
                }
                if (normalizedPath in rawFiles) {
                    throw SecurityException("Duplicate file entry in plugin ZIP: '$normalizedPath'")
                }

                val remainingTotal = MAX_TOTAL_UNCOMPRESSED_BYTES - totalUncompressed
                val singleFileCap = minOf(MAX_SINGLE_TEXT_FILE_BYTES, remainingTotal)
                val fileBytes = readEntryBounded(
                    zis = zis,
                    entryPath = normalizedPath,
                    maxSingleBytes = MAX_SINGLE_TEXT_FILE_BYTES,
                    remainingTotalBytes = remainingTotal,
                    effectiveCap = singleFileCap,
                )
                totalUncompressed += fileBytes.size
                rawFiles[normalizedPath] = fileBytes
                zis.closeEntry()
            }
        }

        return buildExtractedPackage(
            rawFiles = rawFiles,
            rawZipBytes = rawZipBytes,
        )
    }

    /**
     * Reads, validates, and deterministically packs an unpacked plugin directory into an
     * [ExtractedPluginPackage] applying the exact same security rules as [extractFromZipBytes].
     */
    fun extractFromDirectory(rootDir: File): ExtractedPluginPackage {
        require(rootDir.isDirectory) { "Plugin directory does not exist: ${rootDir.absolutePath}" }
        val canonicalRoot = rootDir.canonicalFile
        val rootPath = canonicalRoot.toPath()

        val rawFiles = LinkedHashMap<String, ByteArray>()
        var totalUncompressed = 0

        fun walkDir(dir: File) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) {
                    throw SecurityException("Blocked symlink inside plugin directory: '${child.name}'")
                }
                val relPath = rootPath.relativize(childPath).toString().replace('\\', '/')
                if (isArchiveJunkPath(relPath) || child.name == ".git") {
                    continue
                }
                if (child.isDirectory) {
                    walkDir(child)
                } else if (child.isFile) {
                    val normalized = normalizeAndValidateEntryPath(relPath, allowEmptyForRootDir = false)
                    if (rawFiles.size >= MAX_ENTRIES) {
                        throw IllegalArgumentException(
                            "Plugin directory exceeds maximum file count ($MAX_ENTRIES files)",
                        )
                    }
                    val len = child.length()
                    if (len > MAX_SINGLE_TEXT_FILE_BYTES) {
                        throw IllegalArgumentException(
                            "File '$normalized' (${len / 1024} KiB) exceeds ${MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit",
                        )
                    }
                    if (totalUncompressed + len > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw IllegalArgumentException(
                            "Plugin directory uncompressed size exceeds ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
                        )
                    }
                    val bytes = child.readBytes()
                    totalUncompressed += bytes.size
                    if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw IllegalArgumentException(
                            "Plugin directory uncompressed size exceeds ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
                        )
                    }
                    rawFiles[normalized] = bytes
                }
            }
        }

        walkDir(canonicalRoot)
        val unwrapped = unwrapSingleRootDir(rawFiles)
        val cleanZipBytes = packToZipBytes(unwrapped)
        return buildExtractedPackage(
            rawFiles = unwrapped,
            rawZipBytes = cleanZipBytes,
        )
    }

    /**
     * Packs sanitized POSIX relative path -> bytes entries into a clean, deterministic ZIP archive.
     */
    fun packToZipBytes(files: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.setLevel(Deflater.DEFAULT_COMPRESSION)
            for (path in files.keys.sorted()) {
                val normalized = normalizeAndValidateEntryPath(path, allowEmptyForRootDir = false)
                val entry = ZipEntry(normalized).apply {
                    time = 0L
                }
                zos.putNextEntry(entry)
                zos.write(files.getValue(path))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Packs an installed plugin's sanitized package files (manifest, modules, locales, optional icon)
     * into a clean `.zip` archive (used for Backup v5 `localPackageBase64` export).
     */
    fun packPackageFilesToZipBytes(
        manifestRawJson: String,
        modules: Map<String, String>,
        locales: Map<String, Map<String, String>>,
        iconRelativePath: String? = null,
        iconBytes: ByteArray? = null,
    ): ByteArray {
        val out = LinkedHashMap<String, ByteArray>()
        out[PluginPackageManifest.MANIFEST_FILE_NAME] = manifestRawJson.toByteArray(Charsets.UTF_8)
        for ((path, content) in modules) {
            if (path == PluginPackageManifest.MANIFEST_FILE_NAME) continue
            out[path] = content.toByteArray(Charsets.UTF_8)
        }
        for ((lang, dict) in locales) {
            val localePath = "locales/$lang.json"
            if (localePath !in out) {
                val obj = JsonObject(dict.mapValues { (_, v) -> JsonPrimitive(v) })
                out[localePath] = strictJson.encodeToString(JsonObject.serializer(), obj)
                    .toByteArray(Charsets.UTF_8)
            }
        }
        if (iconRelativePath != null && iconBytes != null && iconBytes.isNotEmpty()) {
            val normalizedIcon = normalizeAndValidateEntryPath(iconRelativePath, allowEmptyForRootDir = false)
            out[normalizedIcon] = iconBytes
        }
        return packToZipBytes(out)
    }

    /**
     * Validates raster image magic bytes and returns canonical extension (`png`, `webp`, or `jpg`),
     * or `null` for SVG, XML, HTML, or unsupported/corrupt payloads.
     */
    fun detectSafeRasterIconExtension(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        // PNG: 89 50 4E 47 0D 0A 1A 0A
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
        // JPEG: FF D8 FF
        if (bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "jpg"
        }
        // WebP: RIFF <4 bytes size> WEBP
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

    private fun buildExtractedPackage(
        rawFiles: Map<String, ByteArray>,
        rawZipBytes: ByteArray,
    ): ExtractedPluginPackage {
        require(rawFiles.isNotEmpty()) { "Plugin package contains no files" }
        val files = unwrapSingleRootDir(rawFiles)
        require(files.size <= MAX_ENTRIES) {
            "Plugin package exceeds maximum file count ($MAX_ENTRIES files)"
        }

        val manifestBytes = files[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: throw IllegalArgumentException(
                "Missing '${PluginPackageManifest.MANIFEST_FILE_NAME}' at package root",
            )
        require(manifestBytes.size <= MAX_SINGLE_TEXT_FILE_BYTES) {
            "plugin.json exceeds single-file size limit"
        }
        val manifestText = decodeAndValidateTextFile(PluginPackageManifest.MANIFEST_FILE_NAME, manifestBytes)
        val manifest = PluginPackageManifest.parseAndValidate(manifestText)

        val entryModulePath = normalizeAndValidateEntryPath(manifest.main, allowEmptyForRootDir = false)
        val entryExt = fileExtensionLower(entryModulePath)
        require(entryExt == "js" || entryExt == "cjs") {
            "plugin.json 'main' ('$entryModulePath') must reference a .js or .cjs file"
        }

        val declaredIconPath = manifest.icon?.trim()?.takeIf { it.isNotEmpty() }?.let { rawIcon ->
            normalizeAndValidateEntryPath(rawIcon, allowEmptyForRootDir = false)
        }

        val modules = LinkedHashMap<String, String>()
        val locales = LinkedHashMap<String, Map<String, String>>()
        var iconBytes: ByteArray? = null
        var iconExtension: String? = null

        for ((path, bytes) in files) {
            val ext = fileExtensionLower(path)
            if (ext in FORBIDDEN_EXTENSIONS) {
                throw SecurityException(
                    "Blocked forbidden binary/executable/markup file in plugin package: '$path'",
                )
            }

            if (declaredIconPath != null && path == declaredIconPath) {
                require(bytes.isNotEmpty() && bytes.size <= MAX_ICON_BYTES) {
                    "Plugin icon '$path' (${bytes.size / 1024} KiB) exceeds ${MAX_ICON_BYTES / 1024} KiB limit or is empty"
                }
                val detected = detectSafeRasterIconExtension(bytes)
                    ?: throw SecurityException(
                        "Invalid plugin icon '$path': only valid PNG, WebP, or JPEG raster images are allowed (SVG/XML rejected)",
                    )
                iconBytes = bytes
                iconExtension = detected
                continue
            }

            when {
                ext in CODE_AND_DATA_EXTENSIONS -> {
                    require(bytes.size <= MAX_SINGLE_TEXT_FILE_BYTES) {
                        "File '$path' exceeds ${MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit"
                    }
                    val text = decodeAndValidateTextFile(path, bytes)
                    if (ext == "json") {
                        val parsedElem = try {
                            strictJson.parseToJsonElement(text.removePrefix("\uFEFF"))
                        } catch (t: Throwable) {
                            throw IllegalArgumentException(
                                "Invalid JSON in '$path': ${t.message ?: t::class.java.simpleName}",
                                t,
                            )
                        }
                        if (path.startsWith("locales/") && path.count { it == '/' } == 1) {
                            val langTag = path.removePrefix("locales/").removeSuffix(".json").trim()
                            require(langTag.isNotEmpty()) { "Invalid locale filename: '$path'" }
                            val obj = parsedElem as? JsonObject
                                ?: throw IllegalArgumentException("Locale file '$path' must be a JSON object")
                            val dict = LinkedHashMap<String, String>(obj.size)
                            for ((k, v) in obj) {
                                val prim = v as? JsonPrimitive
                                    ?: throw IllegalArgumentException(
                                        "Locale file '$path' entry '$k' must be a JSON string",
                                    )
                                require(prim.isString) {
                                    "Locale file '$path' entry '$k' must be a JSON string"
                                }
                                dict[k] = prim.content
                            }
                            locales[langTag] = dict
                        }
                    }
                    modules[path] = text
                }

                ext in ICON_EXTENSIONS -> {
                    require(bytes.size in 1..MAX_ICON_BYTES) {
                        "Image asset '$path' exceeds ${MAX_ICON_BYTES / 1024} KiB limit or is empty"
                    }
                    if (detectSafeRasterIconExtension(bytes) == null) {
                        throw SecurityException("Invalid raster image magic bytes in '$path'")
                    }
                }

                ext in DOC_TEXT_EXTENSIONS || path.substringAfterLast('/').uppercase(Locale.ROOT) in DOC_BASENAMES -> {
                    require(bytes.size <= MAX_SINGLE_TEXT_FILE_BYTES) {
                        "Text file '$path' exceeds ${MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit"
                    }
                    decodeAndValidateTextFile(path, bytes)
                }

                else -> {
                    throw SecurityException(
                        "Unsupported file type in plugin package: '$path' (only .js, .cjs, .json, PNG/WebP/JPEG icons, and .md/.txt docs are permitted)",
                    )
                }
            }
        }

        if (declaredIconPath != null && iconBytes == null) {
            throw IllegalArgumentException(
                "plugin.json icon '$declaredIconPath' was not found in the package",
            )
        }

        val entryCode = modules[entryModulePath]?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException(
                "plugin.json main entry '$entryModulePath' was not found or is empty",
            )
        require(entryCode.isNotBlank())

        return ExtractedPluginPackage(
            manifest = manifest,
            manifestRawJson = manifestText,
            entryModulePath = entryModulePath,
            modules = modules,
            locales = locales,
            iconBytes = iconBytes,
            iconExtension = iconExtension,
            rawZipBytes = rawZipBytes,
            fileCount = files.size,
        )
    }

    private fun unwrapSingleRootDir(rawFiles: Map<String, ByteArray>): Map<String, ByteArray> {
        if (PluginPackageManifest.MANIFEST_FILE_NAME in rawFiles) {
            return rawFiles
        }
        val paths = rawFiles.keys
        if (paths.isEmpty() || paths.any { !it.contains('/') }) {
            return rawFiles
        }
        val firstTopDir = paths.first().substringBefore('/')
        if (firstTopDir.isEmpty() || paths.any { it.substringBefore('/') != firstTopDir }) {
            return rawFiles
        }
        val candidateManifest = "$firstTopDir/${PluginPackageManifest.MANIFEST_FILE_NAME}"
        if (candidateManifest !in rawFiles) {
            return rawFiles
        }
        val prefix = "$firstTopDir/"
        val unwrapped = LinkedHashMap<String, ByteArray>(rawFiles.size)
        for ((path, bytes) in rawFiles) {
            val stripped = path.removePrefix(prefix)
            if (stripped in unwrapped) {
                throw SecurityException("Duplicate file path after unwrapping root folder: '$stripped'")
            }
            unwrapped[stripped] = bytes
        }
        return unwrapped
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
            val sig = buf.getInt(pos)
            if (sig != CD_HEADER_SIGNATURE) {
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
                    "Plugin package total uncompressed size exceeds ${MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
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

    private fun decodeAndValidateTextFile(path: String, bytes: ByteArray): String {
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

    internal fun normalizeAndValidateEntryPath(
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

    private fun isArchiveJunkPath(rawPath: String): Boolean {
        if (rawPath.startsWith("/") || rawPath.contains('\\') || rawPath.contains("..")) return false
        if (rawPath.any { ch -> ch.code < 0x20 || ch.code == 0x7F }) return false
        val cleaned = rawPath.trimStart('/')
        if (cleaned == "__MACOSX" || cleaned.startsWith("__MACOSX/")) return true
        val base = cleaned.trimEnd('/').substringAfterLast('/')
        return base == ".DS_Store" || base == "Thumbs.db" || base.startsWith("._")
    }

    private fun fileExtensionLower(path: String): String {
        val fileName = path.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.lastIndex) return ""
        return fileName.substring(dot + 1).lowercase(Locale.ROOT)
    }
}
