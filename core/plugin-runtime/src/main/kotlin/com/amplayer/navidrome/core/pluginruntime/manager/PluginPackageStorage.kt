package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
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
    val activeRevision: String?,
)

internal data class StorageMetadataSnapshot(
    val packageFormat: PluginPackageFormat?,
    val activeRevision: String?,
    val contentSha256: String?,
    val iconFileName: String?,
    val entryModulePath: String?,
    val packageIndex: PersistedPackageIndexDto?,
    val cachedBundle: PluginCodeBundle?,
)

/**
 * Manages `.js` script and `.zip` modular package persistence on [PluginEncryptedFileStore],
 * versioned revision resolution with legacy unversioned compatibility, deterministic Backup v5
 * archive repacking, and lazy disk loading with an evictable bounded LRU [PluginCodeBundle] cache.
 */
internal class PluginPackageStorage(
    private val fileStore: PluginEncryptedFileStore,
    private val json: Json,
    private val maxCachedBundles: Int = DEFAULT_MAX_CACHED_BUNDLES,
    clockMs: () -> Long = System::currentTimeMillis,
) {
    private val installTransaction = PluginVersionedInstallTransaction(
        fileStore = fileStore,
        json = json,
        clockMs = clockMs,
    )

    private val packageFormatById = ConcurrentHashMap<String, PluginPackageFormat>()
    private val activeRevisionById = ConcurrentHashMap<String, String>()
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
        synchronized(bundleCacheLock) { cachedBundles.containsKey(normalizePackageId(pluginId)) }

    fun activeRevision(pluginId: String): String? = activeRevisionById[normalizePackageId(pluginId)]

    fun contentSha256(pluginId: String): String? = contentSha256ById[normalizePackageId(pluginId)]

    fun iconFileName(pluginId: String): String? = iconFileNameById[normalizePackageId(pluginId)]

    fun entryModulePath(pluginId: String): String? = entryModulePathById[normalizePackageId(pluginId)]

    fun clearAll() {
        packageFormatById.clear()
        activeRevisionById.clear()
        contentSha256ById.clear()
        iconFileNameById.clear()
        entryModulePathById.clear()
        packageIndexById.clear()
        synchronized(bundleCacheLock) {
            cachedBundles.clear()
        }
    }

    fun trimMemory(keepPluginIds: Set<String> = emptySet()): Int {
        val keepPackages = keepPluginIds.mapTo(HashSet(keepPluginIds.size), ::normalizePackageId)
        return synchronized(bundleCacheLock) {
            var evicted = 0
            val iter = cachedBundles.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().key !in keepPackages) {
                    iter.remove()
                    evicted++
                }
            }
            evicted
        }
    }

    fun stageRevision(preview: PluginPreviewInfo): StagedPluginRevision =
        installTransaction.stageAndValidate(preview)

    fun deleteStagedRevision(staged: StagedPluginRevision) {
        installTransaction.deleteStagedRevision(staged)
    }

    fun sweepSupersededAfterCommit(staged: StagedPluginRevision) {
        installTransaction.sweepSupersededAfterCommit(
            pluginId = staged.pluginId,
            activeFormat = staged.packageFormat,
            activeRevision = staged.revision,
        )
    }

    fun recoverAndSweepOnBoot(activeRevisions: Map<String, ActiveRevisionEntry>): BootSweepReport =
        installTransaction.recoverAndSweepOnBoot(activeRevisions)

    fun snapshotMetadata(pluginId: String): StorageMetadataSnapshot {
        val pkgId = normalizePackageId(pluginId)
        return StorageMetadataSnapshot(
            packageFormat = packageFormatById[pkgId],
            activeRevision = activeRevisionById[pkgId],
            contentSha256 = contentSha256ById[pkgId],
            iconFileName = iconFileNameById[pkgId],
            entryModulePath = entryModulePathById[pkgId],
            packageIndex = packageIndexById[pkgId],
            cachedBundle = synchronized(bundleCacheLock) { cachedBundles[pkgId] },
        )
    }

    fun applyStagedInMemory(staged: StagedPluginRevision) {
        val pluginId = normalizePackageId(staged.pluginId)
        packageFormatById[pluginId] = staged.packageFormat
        activeRevisionById[pluginId] = staged.revision
        contentSha256ById[pluginId] = staged.contentSha256
        if (staged.packageIndex != null) {
            packageIndexById[pluginId] = staged.packageIndex
            entryModulePathById[pluginId] = staged.packageIndex.entryModulePath
        } else {
            packageIndexById.remove(pluginId)
            entryModulePathById.remove(pluginId)
        }
        if (staged.iconFileName != null) {
            iconFileNameById[pluginId] = staged.iconFileName
        } else {
            iconFileNameById.remove(pluginId)
        }
        putCachedBundle(pluginId, staged.codeBundle)
    }

    fun restoreMetadata(pluginId: String, snapshot: StorageMetadataSnapshot) {
        val pkgId = normalizePackageId(pluginId)
        if (snapshot.packageFormat != null) packageFormatById[pkgId] = snapshot.packageFormat else packageFormatById.remove(pkgId)
        if (snapshot.activeRevision != null) activeRevisionById[pkgId] = snapshot.activeRevision else activeRevisionById.remove(pkgId)
        if (snapshot.contentSha256 != null) contentSha256ById[pkgId] = snapshot.contentSha256 else contentSha256ById.remove(pkgId)
        if (snapshot.iconFileName != null) iconFileNameById[pkgId] = snapshot.iconFileName else iconFileNameById.remove(pkgId)
        if (snapshot.entryModulePath != null) entryModulePathById[pkgId] = snapshot.entryModulePath else entryModulePathById.remove(pkgId)
        if (snapshot.packageIndex != null) packageIndexById[pkgId] = snapshot.packageIndex else packageIndexById.remove(pkgId)
        synchronized(bundleCacheLock) {
            if (snapshot.cachedBundle != null) cachedBundles[pkgId] = snapshot.cachedBundle else cachedBundles.remove(pkgId)
        }
    }

    /**
     * Validates on-disk package/script existence during startup without pinning raw JS or module
     * strings in [cachedBundles], supporting both versioned revisions and legacy unversioned paths.
     */
    fun hydrateOnBoot(
        pluginId: String,
        packageFormat: PluginPackageFormat,
        dtoPackageFileCount: Int,
        dtoIconFileName: String?,
        dtoContentSha256: String?,
        dtoActiveRevision: String? = null,
    ): HydratedPackageMetadata? {
        val pkgId = normalizePackageId(pluginId)
        if (dtoActiveRevision != null && !PluginVersionedInstallTransaction.isValidRevisionToken(dtoActiveRevision)) return null
        return if (packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
            hydrateZipOnBoot(pkgId, dtoPackageFileCount, dtoIconFileName, dtoContentSha256, dtoActiveRevision)
        } else {
            hydrateSingleJsOnBoot(pkgId, dtoContentSha256, dtoActiveRevision)
        }
    }

    fun loadBundle(pluginId: String): PluginCodeBundle? {
        val pkgId = normalizePackageId(pluginId)
        synchronized(bundleCacheLock) {
            cachedBundles[pkgId]?.let { return it }
        }
        val format = packageFormatById[pkgId] ?: return null
        val revision = activeRevisionById[pkgId]
        val loaded = when (format) {
            PluginPackageFormat.SINGLE_JS -> {
                val code = fileStore.readPlainText(scriptRelativePath(pkgId, revision)) ?: return null
                PluginCodeBundle(entryCode = code)
            }
            PluginPackageFormat.ZIP_PACKAGE -> loadPackageBundleFromDisk(pkgId, revision) ?: return null
        }
        putCachedBundle(pkgId, loaded)
        return loaded
    }

    fun requireBundle(pluginId: String): PluginCodeBundle =
        loadBundle(pluginId) ?: error("Plugin script for '${normalizePackageId(pluginId)}' is missing")

    fun readSingleJsFromDisk(pluginId: String): String? {
        val pkgId = normalizePackageId(pluginId)
        return fileStore.readPlainText(scriptRelativePath(pkgId, activeRevisionById[pkgId]))
    }

    fun loadManifestAndLocales(
        pluginId: String,
    ): Pair<PluginPackageManifest, Map<String, Map<String, String>>>? {
        val pkgId = normalizePackageId(pluginId)
        val revision = activeRevisionById[pkgId]
        val index = packageIndexById[pkgId] ?: readPackageIndexFromDisk(pkgId, revision) ?: return null
        val manifestRaw = fileStore.readPlainText(
            packageFileRelativePath(pkgId, PluginPackageManifest.MANIFEST_FILE_NAME, revision),
        ) ?: return null
        val manifest = runCatching { PluginPackageManifest.parseAndValidate(manifestRaw) }.getOrNull() ?: return null
        val locales = LinkedHashMap<String, Map<String, String>>(index.localeLangs.size)
        for (lang in index.localeLangs) {
            val rawLocale = fileStore.readPlainText(packageFileRelativePath(pkgId, "locales/$lang.json", revision)) ?: continue
            parseLocaleDictionary(rawLocale)?.let { locales[lang] = it }
        }
        return manifest to locales
    }

    fun exportLocalScriptSource(pluginId: String): String? {
        val pkgId = normalizePackageId(pluginId)
        val cached = synchronized(bundleCacheLock) { cachedBundles[pkgId]?.entryCode }
        return cached?.takeIf { it.isNotBlank() }
            ?: fileStore.readPlainText(scriptRelativePath(pkgId, activeRevisionById[pkgId]))?.takeIf { it.isNotBlank() }
    }

    fun exportLocalPackageBase64(pluginId: String): String? =
        repackPackageZipBytes(normalizePackageId(pluginId))
            ?.takeIf { it.size <= PluginZipExtractor.MAX_BACKUP_ZIP_BYTES }
            ?.let { Base64.getEncoder().encodeToString(it) }

    fun repackPackageZipBytes(pluginId: String): ByteArray? {
        val pkgId = normalizePackageId(pluginId)
        val revision = activeRevisionById[pkgId]
        val index = packageIndexById[pkgId] ?: readPackageIndexFromDisk(pkgId, revision) ?: return null
        val modules = synchronized(bundleCacheLock) { cachedBundles[pkgId]?.packageModules }
            ?.takeIf { it.isNotEmpty() }
            ?: readPackageModulesFromDisk(pkgId, index, revision)
            ?: return null
        val manifestRaw = modules[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: fileStore.readPlainText(packageFileRelativePath(pkgId, PluginPackageManifest.MANIFEST_FILE_NAME, revision))
            ?: return null
        val iconBytes = index.iconFileName?.let { fname ->
            fileStore.readPlainBytes(packageFileRelativePath(pkgId, fname, revision))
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
        val pkgId = normalizePackageId(pluginId)
        synchronized(bundleCacheLock) {
            cachedBundles.remove(pkgId)
        }
        packageFormatById.remove(pkgId)
        activeRevisionById.remove(pkgId)
        contentSha256ById.remove(pkgId)
        iconFileNameById.remove(pkgId)
        entryModulePathById.remove(pkgId)
        packageIndexById.remove(pkgId)
        fileStore.deletePlainFile(scriptRelativePath(pkgId, null))
        fileStore.deletePlainDirectory(PluginVersionedInstallTransaction.versionedScriptDirRelativePath(pkgId))
        fileStore.deletePlainDirectory(packageDirRelativePath(pkgId, null))
    }

    private fun hydrateZipOnBoot(
        pluginId: String,
        dtoPackageFileCount: Int,
        dtoIconFileName: String?,
        dtoContentSha256: String?,
        dtoActiveRevision: String?,
    ): HydratedPackageMetadata? {
        val resolvedRevision = resolveBootRevision(
            pluginId = pluginId,
            format = PluginPackageFormat.ZIP_PACKAGE,
            dtoActiveRevision = dtoActiveRevision,
            legacyExists = fileStore.resolvePlainFile(packageIndexRelativePath(pluginId, null)).isFile,
        )
        val indexRaw = fileStore.readPlainText(packageIndexRelativePath(pluginId, resolvedRevision)) ?: return null
        val index = runCatching {
            json.decodeFromString(PersistedPackageIndexDto.serializer(), indexRaw)
        }.getOrNull() ?: return null
        if (index.entryModulePath !in index.modulePaths) return null
        for (relPath in index.modulePaths) {
            val file = fileStore.resolvePlainFile(packageFileRelativePath(pluginId, relPath, resolvedRevision))
            if (!file.isFile) return null
        }
        val entryFile = fileStore.resolvePlainFile(packageFileRelativePath(pluginId, index.entryModulePath, resolvedRevision))
        if (!entryFile.isFile || entryFile.length() == 0L) return null

        val resolvedSha = dtoContentSha256?.takeIf { it.isNotBlank() } ?: run {
            val entryText = fileStore.readPlainText(
                packageFileRelativePath(pluginId, index.entryModulePath, resolvedRevision),
            )?.takeIf { it.isNotBlank() } ?: return null
            MusicFreePluginAdapter.sha256Hex(entryText.trim())
        }
        val resolvedIconName = index.iconFileName ?: dtoIconFileName
        val iconFilePath = resolvedIconName?.let { fname ->
            fileStore.resolvePlainFile(packageFileRelativePath(pluginId, fname, resolvedRevision))
                .takeIf { it.isFile }
                ?.absolutePath
        }
        val resolvedFileCount = maxOf(dtoPackageFileCount, index.fileCount, 1)

        packageFormatById[pluginId] = PluginPackageFormat.ZIP_PACKAGE
        if (resolvedRevision != null) activeRevisionById[pluginId] = resolvedRevision else activeRevisionById.remove(pluginId)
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
            activeRevision = resolvedRevision,
        )
    }

    private fun hydrateSingleJsOnBoot(
        pluginId: String,
        dtoContentSha256: String?,
        dtoActiveRevision: String?,
    ): HydratedPackageMetadata? {
        val resolvedRevision = resolveBootRevision(
            pluginId = pluginId,
            format = PluginPackageFormat.SINGLE_JS,
            dtoActiveRevision = dtoActiveRevision,
            legacyExists = fileStore.resolvePlainFile(scriptRelativePath(pluginId, null)).isFile,
        )
        val scriptPath = scriptRelativePath(pluginId, resolvedRevision)
        val scriptFile = fileStore.resolvePlainFile(scriptPath)
        if (!scriptFile.isFile) return null
        val resolvedSha = dtoContentSha256?.takeIf { it.isNotBlank() } ?: run {
            val code = fileStore.readPlainText(scriptPath) ?: return null
            MusicFreePluginAdapter.sha256Hex(code.trim())
        }
        packageFormatById[pluginId] = PluginPackageFormat.SINGLE_JS
        if (resolvedRevision != null) activeRevisionById[pluginId] = resolvedRevision else activeRevisionById.remove(pluginId)
        packageIndexById.remove(pluginId)
        entryModulePathById.remove(pluginId)
        iconFileNameById.remove(pluginId)
        contentSha256ById[pluginId] = resolvedSha
        return HydratedPackageMetadata(
            iconFilePath = null,
            packageFileCount = 1,
            contentSha256 = resolvedSha,
            activeRevision = resolvedRevision,
        )
    }

    private fun resolveBootRevision(
        pluginId: String,
        format: PluginPackageFormat,
        dtoActiveRevision: String?,
        legacyExists: Boolean,
    ): String? {
        if (dtoActiveRevision != null) return dtoActiveRevision
        if (legacyExists) return null
        return installTransaction.discoverFallbackRevision(pluginId, format)
    }

    private fun putCachedBundle(pluginId: String, bundle: PluginCodeBundle) {
        if (maxCachedBundles <= 0) return
        synchronized(bundleCacheLock) {
            cachedBundles[pluginId] = bundle
        }
    }

    private fun readPackageIndexFromDisk(
        pluginId: String,
        revision: String?,
    ): PersistedPackageIndexDto? {
        val indexRaw = fileStore.readPlainText(packageIndexRelativePath(pluginId, revision)) ?: return null
        return runCatching {
            json.decodeFromString(PersistedPackageIndexDto.serializer(), indexRaw)
        }.getOrNull()?.also { packageIndexById[pluginId] = it }
    }

    private fun readPackageModulesFromDisk(
        pluginId: String,
        index: PersistedPackageIndexDto,
        revision: String?,
    ): LinkedHashMap<String, String>? {
        val modules = LinkedHashMap<String, String>(index.modulePaths.size)
        for (relPath in index.modulePaths) {
            val content = fileStore.readPlainText(packageFileRelativePath(pluginId, relPath, revision)) ?: return null
            modules[relPath] = content
        }
        return modules
    }

    private fun loadPackageBundleFromDisk(
        pluginId: String,
        revision: String?,
    ): PluginCodeBundle? {
        val index = packageIndexById[pluginId] ?: readPackageIndexFromDisk(pluginId, revision) ?: return null
        val modules = readPackageModulesFromDisk(pluginId, index, revision) ?: return null
        val entryCode = modules[index.entryModulePath]?.takeIf { it.isNotBlank() } ?: return null

        val locales = LinkedHashMap<String, Map<String, String>>(index.localeLangs.size)
        for (lang in index.localeLangs) {
            val rawLocale = modules["locales/$lang.json"] ?: continue
            parseLocaleDictionary(rawLocale)?.let { locales[lang] = it }
        }
        return PluginCodeBundle(
            entryCode = entryCode,
            entryModulePath = index.entryModulePath,
            packageModules = modules,
            packageLocalesJson = MusicFreePluginAdapter.encodeLocalesJson(locales),
        )
    }

    private fun parseLocaleDictionary(rawLocale: String): Map<String, String>? {
        val obj = runCatching { json.parseToJsonElement(rawLocale).jsonObject }.getOrNull() ?: return null
        val dict = LinkedHashMap<String, String>(obj.size)
        for ((k, v) in obj) {
            val prim = v as? JsonPrimitive
            if (prim != null && prim.isString) dict[k] = prim.content
        }
        return dict.takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DEFAULT_MAX_CACHED_BUNDLES: Int = 4
        private val TOP_LEVEL_JS_CACHE_CONTROL_REGEX =
            Regex("""(?:^|[,{\s])cacheControl\s*:\s*["']([^"']+)["']""")

        internal fun normalizePackageId(rawId: String): String =
            rawId.substringBefore(ServerId.INSTANCE_SEPARATOR)

        fun inferTopLevelJsUrlCachePolicy(sourceCode: String): StreamCachePolicy {
            val raw = TOP_LEVEL_JS_CACHE_CONTROL_REGEX.find(sourceCode)
                ?.groupValues
                ?.getOrNull(1)
            return StreamCachePolicy.fromWireKey(raw) ?: StreamCachePolicy.NO_STORE
        }

        fun scriptRelativePath(pluginId: String, revision: String? = null): String =
            PluginVersionedInstallTransaction.scriptRelativePath(pluginId, revision)

        fun packageDirRelativePath(pluginId: String, revision: String? = null): String =
            PluginVersionedInstallTransaction.packageDirRelativePath(pluginId, revision)

        fun packageIndexRelativePath(pluginId: String, revision: String? = null): String =
            PluginVersionedInstallTransaction.packageIndexRelativePath(pluginId, revision)

        fun packageFileRelativePath(pluginId: String, relativePath: String, revision: String? = null): String =
            PluginVersionedInstallTransaction.packageFileRelativePath(pluginId, relativePath, revision)
    }
}
