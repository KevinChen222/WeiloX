package com.amplayer.navidrome.core.pluginruntime.pkg

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Validates extracted package file trees against `plugin.json` (`schemaVersion = 1`),
 * allowed file extensions, JSON syntax, `locales/<lang>.json` catalogs, and raster icon bounds.
 *
 * Preserves `.json` files (including `plugin.json` and `locales/<lang>.json`) inside
 * [ExtractedPluginPackage.modules] so CommonJS relative `require('../plugin.json')` and
 * Backup v5 repacking remain 100% compatible.
 */
internal object PluginPackageAssembler {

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

    internal val strictJson = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun readValidatedDirectoryFiles(rootDir: File): Map<String, ByteArray> {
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
                if (ZipArchiveSecurityScanner.isArchiveJunkPath(relPath) || child.name == ".git") {
                    continue
                }
                if (child.isDirectory) {
                    walkDir(child)
                } else if (child.isFile) {
                    val normalized = ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(
                        rawPath = relPath,
                        allowEmptyForRootDir = false,
                    )
                    if (rawFiles.size >= PluginZipExtractor.MAX_ENTRIES) {
                        throw IllegalArgumentException(
                            "Plugin directory exceeds maximum file count (${PluginZipExtractor.MAX_ENTRIES} files)",
                        )
                    }
                    val len = child.length()
                    if (len > PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES) {
                        throw IllegalArgumentException(
                            "File '$normalized' (${len / 1024} KiB) exceeds ${PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit",
                        )
                    }
                    if (totalUncompressed + len > PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw IllegalArgumentException(
                            "Plugin directory uncompressed size exceeds ${PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
                        )
                    }
                    val bytes = child.readBytes()
                    totalUncompressed += bytes.size
                    if (totalUncompressed > PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES) {
                        throw IllegalArgumentException(
                            "Plugin directory uncompressed size exceeds ${PluginZipExtractor.MAX_TOTAL_UNCOMPRESSED_BYTES / (1024 * 1024)} MiB limit",
                        )
                    }
                    rawFiles[normalized] = bytes
                }
            }
        }

        walkDir(canonicalRoot)
        return unwrapSingleRootDir(rawFiles)
    }

    fun assemble(
        rawFiles: Map<String, ByteArray>,
        rawZipBytes: ByteArray,
    ): ExtractedPluginPackage {
        require(rawFiles.isNotEmpty()) { "Plugin package contains no files" }
        val files = unwrapSingleRootDir(rawFiles)
        require(files.size <= PluginZipExtractor.MAX_ENTRIES) {
            "Plugin package exceeds maximum file count (${PluginZipExtractor.MAX_ENTRIES} files)"
        }

        val manifestBytes = files[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: throw IllegalArgumentException(
                "Missing '${PluginPackageManifest.MANIFEST_FILE_NAME}' at package root",
            )
        require(manifestBytes.size <= PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES) {
            "plugin.json exceeds single-file size limit"
        }
        val manifestText = ZipArchiveSecurityScanner.decodeAndValidateTextFile(
            path = PluginPackageManifest.MANIFEST_FILE_NAME,
            bytes = manifestBytes,
        )
        val manifest = PluginPackageManifest.parseAndValidate(manifestText)

        val entryModulePath = ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(
            rawPath = manifest.main,
            allowEmptyForRootDir = false,
        )
        val entryExt = ZipArchiveSecurityScanner.fileExtensionLower(entryModulePath)
        require(entryExt == "js" || entryExt == "cjs") {
            "plugin.json 'main' ('$entryModulePath') must reference a .js or .cjs file"
        }

        val declaredIconPath = manifest.icon?.trim()?.takeIf { it.isNotEmpty() }?.let { rawIcon ->
            ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(rawIcon, allowEmptyForRootDir = false)
        }

        val modules = LinkedHashMap<String, String>()
        val locales = LinkedHashMap<String, Map<String, String>>()
        var iconBytes: ByteArray? = null
        var iconExtension: String? = null

        for ((path, bytes) in files) {
            val ext = ZipArchiveSecurityScanner.fileExtensionLower(path)
            if (ext in FORBIDDEN_EXTENSIONS) {
                throw SecurityException(
                    "Blocked forbidden binary/executable/markup file in plugin package: '$path'",
                )
            }

            if (declaredIconPath != null && path == declaredIconPath) {
                require(bytes.isNotEmpty() && bytes.size <= PluginZipExtractor.MAX_ICON_BYTES) {
                    "Plugin icon '$path' (${bytes.size / 1024} KiB) exceeds ${PluginZipExtractor.MAX_ICON_BYTES / 1024} KiB limit or is empty"
                }
                val detected = ZipArchiveSecurityScanner.detectSafeRasterIconExtension(bytes)
                    ?: throw SecurityException(
                        "Invalid plugin icon '$path': only valid PNG, WebP, or JPEG raster images are allowed (SVG/XML rejected)",
                    )
                iconBytes = bytes
                iconExtension = detected
                continue
            }

            when {
                ext in CODE_AND_DATA_EXTENSIONS -> {
                    require(bytes.size <= PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES) {
                        "File '$path' exceeds ${PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit"
                    }
                    val text = ZipArchiveSecurityScanner.decodeAndValidateTextFile(path, bytes)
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
                    require(bytes.size in 1..PluginZipExtractor.MAX_ICON_BYTES) {
                        "Image asset '$path' exceeds ${PluginZipExtractor.MAX_ICON_BYTES / 1024} KiB limit or is empty"
                    }
                    if (ZipArchiveSecurityScanner.detectSafeRasterIconExtension(bytes) == null) {
                        throw SecurityException("Invalid raster image magic bytes in '$path'")
                    }
                }

                ext in DOC_TEXT_EXTENSIONS || path.substringAfterLast('/').uppercase(Locale.ROOT) in DOC_BASENAMES -> {
                    require(bytes.size <= PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES) {
                        "Text file '$path' exceeds ${PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES / 1024} KiB single-file limit"
                    }
                    ZipArchiveSecurityScanner.decodeAndValidateTextFile(path, bytes)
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

    fun unwrapSingleRootDir(rawFiles: Map<String, ByteArray>): Map<String, ByteArray> {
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
}
