package com.amplayer.navidrome.core.pluginruntime.pkg

import java.io.File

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
 * Public facade for extracting, validating, and deterministically packing WeiloX `.zip` /
 * `.wlxplugin` modular plugin packages (`schemaVersion = 1`).
 *
 * Delegates archive inspection/inflation to [ZipArchiveSecurityScanner], manifest and module
 * assembly to [PluginPackageAssembler], and deterministic ZIP serialization to [PluginZipPacker].
 */
object PluginZipExtractor {

    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Int = 4 * 1024 * 1024
    const val MAX_RAW_ZIP_BYTES: Int = MAX_TOTAL_UNCOMPRESSED_BYTES + 256 * 1024
    const val MAX_SINGLE_TEXT_FILE_BYTES: Int = 1 * 1024 * 1024
    const val MAX_ICON_BYTES: Int = 128 * 1024
    const val MAX_BACKUP_ZIP_BYTES: Int = 2 * 1024 * 1024
    const val MAX_ENTRIES: Int = 64

    fun isZipBytes(bytes: ByteArray): Boolean =
        ZipArchiveSecurityScanner.isZipBytes(bytes)

    fun extractFromZipBytes(rawZipBytes: ByteArray): ExtractedPluginPackage {
        val rawFiles = ZipArchiveSecurityScanner.inflateValidatedZipEntries(rawZipBytes)
        return PluginPackageAssembler.assemble(rawFiles = rawFiles, rawZipBytes = rawZipBytes)
    }

    fun extractFromDirectory(rootDir: File): ExtractedPluginPackage {
        val unwrapped = PluginPackageAssembler.readValidatedDirectoryFiles(rootDir)
        val cleanZipBytes = PluginZipPacker.packToZipBytes(unwrapped)
        return PluginPackageAssembler.assemble(rawFiles = unwrapped, rawZipBytes = cleanZipBytes)
    }

    fun packToZipBytes(files: Map<String, ByteArray>): ByteArray =
        PluginZipPacker.packToZipBytes(files)

    fun packPackageFilesToZipBytes(
        manifestRawJson: String,
        modules: Map<String, String>,
        locales: Map<String, Map<String, String>>,
        iconRelativePath: String? = null,
        iconBytes: ByteArray? = null,
    ): ByteArray = PluginZipPacker.packPackageFilesToZipBytes(
        manifestRawJson = manifestRawJson,
        modules = modules,
        locales = locales,
        iconRelativePath = iconRelativePath,
        iconBytes = iconBytes,
    )

    fun detectSafeRasterIconExtension(bytes: ByteArray): String? =
        ZipArchiveSecurityScanner.detectSafeRasterIconExtension(bytes)

    internal fun normalizeAndValidateEntryPath(
        rawPath: String,
        allowEmptyForRootDir: Boolean = false,
    ): String = ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(
        rawPath = rawPath,
        allowEmptyForRootDir = allowEmptyForRootDir,
    )
}
