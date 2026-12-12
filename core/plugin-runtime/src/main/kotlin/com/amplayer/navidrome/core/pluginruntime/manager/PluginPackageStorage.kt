package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class PersistedPackageIndexDto(
    val entryModulePath: String,
    val modulePaths: List<String> = emptyList(),
    val localeLangs: List<String> = emptyList(),
    val iconFileName: String? = null,
    val iconRelativePath: String? = null,
    val fileCount: Int = 1,
)

internal data class HydratedPackageMetadata(
    val iconFilePath: String?,
    val packageFileCount: Int,
    val contentSha256: String,
)

internal data class InstalledPackageMetadata(
    val iconFileName: String?,
    val iconFilePath: String?,
    val effectiveFileCount: Int,
    val resolvedUrlCachePolicy: StreamCachePolicy,
)

/**
 * Manages `.js` script and `.zip` modular package persistence on [PluginEncryptedFileStore],
 * deterministic Backup v5 archive repacking, and lazy disk loading with an evictable bounded LRU
 * [PluginCodeBundle] cache so inactive plugin source strings do not stay pinned on the main-process heap.
 */
internal class PluginPackageStorage(
    private val fileStore: PluginEncryptedFileStore,
    private val json: Json,
    private val maxCachedBundles: Int = DEFAULT_MAX_CACHED_BUNDLES,
) {
    private val packageFormatById = ConcurrentHashMap<String, PluginPackageFormat>()
    private val contentSha256ById = ConcurrentHashMap<String, String>()
    private val iconFileNameById = ConcurrentHashMap<String, String>()
    private val entryModulePathById = ConcurrentHashMap<String, String>()
    private val packageIndexById = ConcurrentHashMap<String, PersistedPackageIndexDto>()

    private val bundleCacheLock = Any()
    private val cachedBundles = object : LinkedHashMap<String, PluginCodeBundle>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, PluginCodeBundle>?,
        ): Boolean = size > maxCachedBundles
    }

    val cachedBundleCount: Int
        get() = synchronized(bundleCacheLock) { cachedBundles.size }

    fun isBundleCached(pluginId: String): Boolean =
        synchronized(bundleCacheLock) { cachedBundles.containsKey(pluginId) }

    fun contentSha256(pluginId: String): String? = contentSha256ById[pluginId]

    fun iconFileName(pluginId: String): String? = iconFileNameById[pluginId]

    fun entryModulePath(pluginId: String): String? = entryModulePathById[pluginId]

    fun clearAll() {
        packageFormatById.clear()
        contentSha256ById.clear()
        iconFileNameById.clear()
        entryModulePathById.clear()
        packageIndexById.clear()
        synchronized(bundleCacheLock) {
            cachedBundles.clear()
        }
    }

    fun trimMemory(keepPluginIds: Set<String> = emptySet()): Int =
        synchronized(bundleCacheLock) {
            var evicted = 0
            val iter = cachedBundles.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key !in keepPluginIds) {
                    iter.remove()
                    evicted++
                }
            }
            evicted
        }

    /**
     * Validates on-disk package/script existence during startup without pinning raw JS or module
     * strings in [cachedBundles].
     */
    fun hydrateOnBoot(
        pluginId: String,
        packageFormat: PluginPackageFormat,
        dtoPackageFileCount: Int,
        dtoIconFileName: String?,
        dtoContentSha256: String?,
    ): HydratedPackageMetadata? {
        if (packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
            val indexRaw = fileStore.readPlainText(packageIndexRelativePath(pluginId)) ?: return null
            val index = runCatching {
                json.decodeFromString(PersistedPackageIndexDto.serializer(), indexRaw)
            }.getOrNull() ?: return null
            if (index.entryModulePath !in index.modulePaths) return null
            for (relPath in index.modulePaths) {
                val file = fileStore.resolvePlainFile(packageFileRelativePath(pluginId, relPath))
                if (!file.isFile) return null
            }
            val entryFile = fileStore.resolvePlainFile(packageFileRelativePath(pluginId, index.entryModulePath))
            if (!entryFile.isFile || entryFile.length() == 0L) return null

            val resolvedSha = dtoContentSha256?.takeIf { it.isNotBlank() } ?: run {
                val entryText = fileStore.readPlainText(
                    packageFileRelativePath(pluginId, index.entryModulePath),
                )?.takeIf { it.isNotBlank() } ?: return null
                MusicFreePluginAdapter.sha256Hex(entryText.trim())
            }
            val resolvedIconName = index.iconFileName ?: dtoIconFileName
            val iconFilePath = resolvedIconName?.let { fname ->
                fileStore.resolvePlainFile(packageFileRelativePath(pluginId, fname))
                    .takeIf { it.isFile }
                    ?.absolutePath
            }
            val resolvedFileCount = maxOf(dtoPackageFileCount, index.fileCount, 1)

            packageFormatById[pluginId] = PluginPackageFormat.ZIP_PACKAGE
            packageIndexById[pluginId] = index
            entryModulePathById[pluginId] = index.entryModulePath
            contentSha256ById[pluginId] = resolvedSha
            if (resolvedIconName != null) {
                iconFileNameById[pluginId] = resolvedIconName
            } else {
                iconFileNameById.remove(pluginId)
            }
            return HydratedPackageMetadata(
                iconFilePath = iconFilePath,
                packageFileCount = resolvedFileCount,
                contentSha256 = resolvedSha,
            )
        } else {
            val scriptFile = fileStore.resolvePlainFile(scriptRelativePath(pluginId))
            if (!scriptFile.isFile) return null
            val resolvedSha = dtoContentSha256?.takeIf { it.isNotBlank() } ?: run {
                val code = fileStore.readPlainText(scriptRelativePath(pluginId)) ?: return null
                MusicFreePluginAdapter.sha256Hex(code.trim())
            }
            packageFormatById[pluginId] = PluginPackageFormat.SINGLE_JS
            packageIndexById.remove(pluginId)
            entryModulePathById.remove(pluginId)
            iconFileNameById.remove(pluginId)
            contentSha256ById[pluginId] = resolvedSha
            return HydratedPackageMetadata(
                iconFilePath = null,
                packageFileCount = 1,
                contentSha256 = resolvedSha,
            )
        }
    }

    fun persistInstalled(preview: PluginPreviewInfo): InstalledPackageMetadata {
        val iconFileName: String?
        val iconFilePath: String?
        val effectiveFileCount: Int
        val codeBundle: PluginCodeBundle
        var manifestCacheControl: String? = null

        if (preview.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
            val rawZipB64 = preview.packageBytesBase64?.takeIf { it.isNotBlank() }
                ?: error("Missing modular package archive bytes in preview")
            val rawZipBytes = Base64.getDecoder().decode(rawZipB64)
            val extracted = PluginZipExtractor.extractFromZipBytes(rawZipBytes)
            manifestCacheControl = extracted.manifest.cacheControl
            val persisted = persistExtractedPackage(preview.pluginId, extracted)
            // Clean obsolete single-file script on in-place upgrade without touching secrets/cookies/storage.
            fileStore.deletePlainFile(scriptRelativePath(preview.pluginId))

            iconFileName = persisted.iconFileName
            iconFilePath = persisted.iconFileName?.let { fname ->
                fileStore.resolvePlainFile(packageFileRelativePath(preview.pluginId, fname)).absolutePath
            }
            effectiveFileCount = extracted.fileCount
            codeBundle = PluginCodeBundle(
                entryCode = extracted.modules.getValue(extracted.entryModulePath),
                entryModulePath = extracted.entryModulePath,
                packageModules = extracted.modules,
                packageLocalesJson = MusicFreePluginAdapter.encodeLocalesJson(extracted.locales),
            )
            packageFormatById[preview.pluginId] = PluginPackageFormat.ZIP_PACKAGE
            packageIndexById[preview.pluginId] = persisted
            entryModulePathById[preview.pluginId] = extracted.entryModulePath
            if (iconFileName != null) {
                iconFileNameById[preview.pluginId] = iconFileName
            } else {
                iconFileNameById.remove(preview.pluginId)
            }
        } else {
            fileStore.deletePlainDirectory(packageDirRelativePath(preview.pluginId))
            packageFormatById[preview.pluginId] = PluginPackageFormat.SINGLE_JS
            packageIndexById.remove(preview.pluginId)
            entryModulePathById.remove(preview.pluginId)
            iconFileNameById.remove(preview.pluginId)
            fileStore.writePlainText(scriptRelativePath(preview.pluginId), preview.sourceCode)

            iconFileName = null
            iconFilePath = null
            effectiveFileCount = 1
            codeBundle = PluginCodeBundle(entryCode = preview.sourceCode)
        }

        val resolvedUrlCachePolicy = when {
            preview.defaultUrlCachePolicy != StreamCachePolicy.NO_STORE -> preview.defaultUrlCachePolicy
            manifestCacheControl != null ->
                StreamCachePolicy.fromWireKey(manifestCacheControl) ?: StreamCachePolicy.NO_STORE
            else -> inferTopLevelJsUrlCachePolicy(codeBundle.entryCode)
        }

        contentSha256ById[preview.pluginId] = preview.sha256Digest
        putCachedBundle(preview.pluginId, codeBundle)

        return InstalledPackageMetadata(
            iconFileName = iconFileName,
            iconFilePath = iconFilePath,
            effectiveFileCount = effectiveFileCount,
            resolvedUrlCachePolicy = resolvedUrlCachePolicy,
        )
    }

    fun loadBundle(pluginId: String): PluginCodeBundle? {
        synchronized(bundleCacheLock) {
            cachedBundles[pluginId]?.let { return it }
        }
        val format = packageFormatById[pluginId] ?: return null
        val loaded = when (format) {
            PluginPackageFormat.SINGLE_JS -> {
                val code = fileStore.readPlainText(scriptRelativePath(pluginId)) ?: return null
                PluginCodeBundle(entryCode = code)
            }
            PluginPackageFormat.ZIP_PACKAGE -> loadPackageBundleFromDisk(pluginId) ?: return null
        }
        putCachedBundle(pluginId, loaded)
        return loaded
    }

    fun requireBundle(pluginId: String): PluginCodeBundle =
        loadBundle(pluginId) ?: error("Plugin script for '$pluginId' is missing")

    fun readSingleJsFromDisk(pluginId: String): String? =
        fileStore.readPlainText(scriptRelativePath(pluginId))

    fun loadManifestAndLocales(
        pluginId: String,
    ): Pair<PluginPackageManifest, Map<String, Map<String, String>>>? {
        val index = packageIndexById[pluginId] ?: readPackageIndexFromDisk(pluginId) ?: return null
        val manifestRaw = fileStore.readPlainText(
            packageFileRelativePath(pluginId, PluginPackageManifest.MANIFEST_FILE_NAME),
        ) ?: return null
        val manifest = runCatching { PluginPackageManifest.parseAndValidate(manifestRaw) }.getOrNull() ?: return null
        val locales = LinkedHashMap<String, Map<String, String>>(index.localeLangs.size)
        for (lang in index.localeLangs) {
            val rawLocale = fileStore.readPlainText(
                packageFileRelativePath(pluginId, "locales/$lang.json"),
            ) ?: continue
            val obj = runCatching { json.parseToJsonElement(rawLocale).jsonObject }.getOrNull() ?: continue
            val dict = LinkedHashMap<String, String>(obj.size)
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive
                if (prim != null && prim.isString) {
                    dict[k] = prim.content
                }
            }
            if (dict.isNotEmpty()) {
                locales[lang] = dict
            }
        }
        return manifest to locales
    }

    fun exportLocalScriptSource(pluginId: String): String? {
        val cached = synchronized(bundleCacheLock) { cachedBundles[pluginId]?.entryCode }
        return cached?.takeIf { it.isNotBlank() }
            ?: fileStore.readPlainText(scriptRelativePath(pluginId))?.takeIf { it.isNotBlank() }
    }

    fun exportLocalPackageBase64(pluginId: String): String? =
        repackPackageZipBytes(pluginId)
            ?.takeIf { it.size <= PluginZipExtractor.MAX_BACKUP_ZIP_BYTES }
            ?.let { Base64.getEncoder().encodeToString(it) }

    fun repackPackageZipBytes(pluginId: String): ByteArray? {
        val index = packageIndexById[pluginId] ?: readPackageIndexFromDisk(pluginId) ?: return null
        val modules = synchronized(bundleCacheLock) { cachedBundles[pluginId]?.packageModules }
            ?.takeIf { it.isNotEmpty() }
            ?: readPackageModulesFromDisk(pluginId, index)
            ?: return null
        val manifestRaw = modules[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: fileStore.readPlainText(packageFileRelativePath(pluginId, PluginPackageManifest.MANIFEST_FILE_NAME))
            ?: return null
        val iconBytes = index.iconFileName?.let { fname ->
            fileStore.readPlainBytes(packageFileRelativePath(pluginId, fname))
        }
        val iconRelPath = index.iconRelativePath ?: index.iconFileName
        return runCatching {
            PluginZipExtractor.packPackageFilesToZipBytes(
                manifestRawJson = manifestRaw,
                modules = modules,
                locales = emptyMap(),
                iconRelativePath = iconRelPath,
                iconBytes = iconBytes,
            )
        }.getOrNull()
    }

    fun deletePluginFiles(pluginId: String) {
        synchronized(bundleCacheLock) {
            cachedBundles.remove(pluginId)
        }
        packageFormatById.remove(pluginId)
        contentSha256ById.remove(pluginId)
        iconFileNameById.remove(pluginId)
        entryModulePathById.remove(pluginId)
        packageIndexById.remove(pluginId)
        fileStore.deletePlainFile(scriptRelativePath(pluginId))
        fileStore.deletePlainDirectory(packageDirRelativePath(pluginId))
    }

    private fun putCachedBundle(pluginId: String, bundle: PluginCodeBundle) {
        if (maxCachedBundles <= 0) return
        synchronized(bundleCacheLock) {
            cachedBundles[pluginId] = bundle
        }
    }

    private fun readPackageIndexFromDisk(pluginId: String): PersistedPackageIndexDto? {
        val indexRaw = fileStore.readPlainText(packageIndexRelativePath(pluginId)) ?: return null
        return runCatching {
            json.decodeFromString(PersistedPackageIndexDto.serializer(), indexRaw)
        }.getOrNull()?.also { packageIndexById[pluginId] = it }
    }

    private fun readPackageModulesFromDisk(
        pluginId: String,
        index: PersistedPackageIndexDto,
    ): LinkedHashMap<String, String>? {
        val modules = LinkedHashMap<String, String>(index.modulePaths.size)
        for (relPath in index.modulePaths) {
            val content = fileStore.readPlainText(packageFileRelativePath(pluginId, relPath)) ?: return null
            modules[relPath] = content
        }
        return modules
    }

    private fun loadPackageBundleFromDisk(pluginId: String): PluginCodeBundle? {
        val index = packageIndexById[pluginId] ?: readPackageIndexFromDisk(pluginId) ?: return null
        val modules = readPackageModulesFromDisk(pluginId, index) ?: return null
        val entryCode = modules[index.entryModulePath]?.takeIf { it.isNotBlank() } ?: return null

        val locales = LinkedHashMap<String, Map<String, String>>(index.localeLangs.size)
        for (lang in index.localeLangs) {
            val rawLocale = modules["locales/$lang.json"] ?: continue
            val obj = runCatching { json.parseToJsonElement(rawLocale).jsonObject }.getOrNull() ?: continue
            val dict = LinkedHashMap<String, String>(obj.size)
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive
                if (prim != null && prim.isString) {
                    dict[k] = prim.content
                }
            }
            if (dict.isNotEmpty()) {
                locales[lang] = dict
            }
        }
        return PluginCodeBundle(
            entryCode = entryCode,
            entryModulePath = index.entryModulePath,
            packageModules = modules,
            packageLocalesJson = MusicFreePluginAdapter.encodeLocalesJson(locales),
        )
    }

    private fun persistExtractedPackage(
        pluginId: String,
        extracted: ExtractedPluginPackage,
    ): PersistedPackageIndexDto {
        fileStore.deletePlainDirectory(packageDirRelativePath(pluginId))
        for ((relPath, content) in extracted.modules) {
            fileStore.writePlainText(packageFileRelativePath(pluginId, relPath), content)
        }
        val iconFileName = if (extracted.iconBytes != null && !extracted.iconExtension.isNullOrBlank()) {
            "icon.${extracted.iconExtension}".also { fname ->
                fileStore.writePlainBytes(packageFileRelativePath(pluginId, fname), extracted.iconBytes)
            }
        } else {
            null
        }
        val iconRelativePath = extracted.manifest.icon?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            runCatching { PluginZipExtractor.normalizeAndValidateEntryPath(raw) }.getOrNull()
        }
        val index = PersistedPackageIndexDto(
            entryModulePath = extracted.entryModulePath,
            modulePaths = extracted.modules.keys.sorted(),
            localeLangs = extracted.locales.keys.sorted(),
            iconFileName = iconFileName,
            iconRelativePath = iconRelativePath,
            fileCount = extracted.fileCount,
        )
        fileStore.writePlainText(
            packageIndexRelativePath(pluginId),
            json.encodeToString(PersistedPackageIndexDto.serializer(), index),
        )
        return index
    }

    companion object {
        const val DEFAULT_MAX_CACHED_BUNDLES: Int = 4
        private const val PACKAGE_INDEX_FILE_NAME = "package_index.json"
        private val TOP_LEVEL_JS_CACHE_CONTROL_REGEX =
            Regex("""(?:^|[,{\s])cacheControl\s*:\s*["']([^"']+)["']""")

        fun inferTopLevelJsUrlCachePolicy(sourceCode: String): StreamCachePolicy {
            val raw = TOP_LEVEL_JS_CACHE_CONTROL_REGEX.find(sourceCode)
                ?.groupValues
                ?.getOrNull(1)
            return StreamCachePolicy.fromWireKey(raw) ?: StreamCachePolicy.NO_STORE
        }

        fun scriptRelativePath(pluginId: String): String = "scripts/$pluginId.js"
        fun packageDirRelativePath(pluginId: String): String = "packages/$pluginId"
        fun packageIndexRelativePath(pluginId: String): String = "packages/$pluginId/$PACKAGE_INDEX_FILE_NAME"
        fun packageFileRelativePath(pluginId: String, relativePath: String): String =
            "packages/$pluginId/$relativePath"
    }
}
