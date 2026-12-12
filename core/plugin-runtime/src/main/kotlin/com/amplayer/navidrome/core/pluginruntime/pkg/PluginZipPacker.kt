package com.amplayer.navidrome.core.pluginruntime.pkg

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Deterministic ZIP archive packer (`time = 0L`, lexicographically sorted POSIX entry paths) used
 * for directory packaging and Backup v5 `localPackageBase64` archive reconstruction.
 */
internal object PluginZipPacker {

    fun packToZipBytes(files: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.setLevel(Deflater.DEFAULT_COMPRESSION)
            for (path in files.keys.sorted()) {
                val normalized = ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(
                    rawPath = path,
                    allowEmptyForRootDir = false,
                )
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
                out[localePath] = PluginPackageAssembler.strictJson
                    .encodeToString(JsonObject.serializer(), obj)
                    .toByteArray(Charsets.UTF_8)
            }
        }
        if (iconRelativePath != null && iconBytes != null && iconBytes.isNotEmpty()) {
            val normalizedIcon = ZipArchiveSecurityScanner.normalizeAndValidateEntryPath(
                rawPath = iconRelativePath,
                allowEmptyForRootDir = false,
            )
            out[normalizedIcon] = iconBytes
        }
        return packToZipBytes(out)
    }
}
