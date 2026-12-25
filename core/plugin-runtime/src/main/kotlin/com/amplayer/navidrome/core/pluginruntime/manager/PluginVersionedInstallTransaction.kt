package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json

internal data class ActiveRevisionEntry(
    val packageFormat: PluginPackageFormat,
    val activeRevision: String?,
)

internal data class StagedPluginRevision(
    val pluginId: String,
    val revision: String,
    val packageFormat: PluginPackageFormat,
    val contentSha256: String,
    val codeBundle: PluginCodeBundle,
    val packageIndex: PersistedPackageIndexDto?,
    val iconFileName: String?,
    val iconFilePath: String?,
    val effectiveFileCount: Int,
    val resolvedUrlCachePolicy: StreamCachePolicy,
)

internal data class BootSweepReport(
    val sweptRevisions: List<String> = emptyList(),
    val sweptLegacyPaths: List<String> = emptyList(),
)

/**
 * Coordinates crash-safe versioned plugin staging, post-write hash verification, post-commit
 * cleanup, and boot-time orphan sweeping without ever deleting live plugin files before
 * `registry.json` commits atomically.
 */
internal class PluginVersionedInstallTransaction(
    private val fileStore: PluginEncryptedFileStore,
    private val json: Json,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val revisionTokenProvider: () -> String = {
        "rev-${clockMs()}-${UUID.randomUUID().toString().replace("-", "").take(12)}"
    },
) {
    fun stageAndValidate(preview: PluginPreviewInfo): StagedPluginRevision {
        val revision = revisionTokenProvider()
        require(isValidRevisionToken(revision)) { "Invalid plugin revision token '$revision'" }
        return when (preview.packageFormat) {
            PluginPackageFormat.ZIP_PACKAGE -> stageZipPackage(preview, revision)
            PluginPackageFormat.SINGLE_JS -> stageSingleJs(preview, revision)
        }
    }

    fun deleteStagedRevision(staged: StagedPluginRevision) {
        when (staged.packageFormat) {
            PluginPackageFormat.ZIP_PACKAGE -> {
                runCatching {
                    fileStore.deletePlainDirectory(packageDirRelativePath(staged.pluginId, staged.revision))
                }
                deleteDirectoryIfEmpty(fileStore.resolvePlainFile(packageDirRelativePath(staged.pluginId, null)))
            }
            PluginPackageFormat.SINGLE_JS -> {
                runCatching {
                    fileStore.deletePlainFile(scriptRelativePath(staged.pluginId, staged.revision))
                }
                deleteDirectoryIfEmpty(fileStore.resolvePlainFile(versionedScriptDirRelativePath(staged.pluginId)))
            }
        }
    }

    fun sweepSupersededAfterCommit(
        pluginId: String,
        activeFormat: PluginPackageFormat,
        activeRevision: String,
    ) {
        require(isValidRevisionToken(activeRevision)) { "Invalid active revision '$activeRevision'" }
        when (activeFormat) {
            PluginPackageFormat.ZIP_PACKAGE -> {
                val pkgRoot = fileStore.resolvePlainFile(packageDirRelativePath(pluginId, null))
                if (pkgRoot.isDirectory) {
                    pkgRoot.listFiles().orEmpty().forEach { child ->
                        if (child.name != activeRevision) {
                            child.deleteRecursively()
                        }
                    }
                }
                fileStore.deletePlainFile(scriptRelativePath(pluginId, null))
                val scriptDir = fileStore.resolvePlainFile(versionedScriptDirRelativePath(pluginId))
                if (scriptDir.exists()) scriptDir.deleteRecursively()
            }
            PluginPackageFormat.SINGLE_JS -> {
                val expectedFileName = "$activeRevision.js"
                val scriptDir = fileStore.resolvePlainFile(versionedScriptDirRelativePath(pluginId))
                if (scriptDir.isDirectory) {
                    scriptDir.listFiles().orEmpty().forEach { child ->
                        if (child.name != expectedFileName) {
                            child.deleteRecursively()
                        }
                    }
                }
                fileStore.deletePlainFile(scriptRelativePath(pluginId, null))
                val pkgRoot = fileStore.resolvePlainFile(packageDirRelativePath(pluginId, null))
                if (pkgRoot.exists()) pkgRoot.deleteRecursively()
            }
        }
    }

    /**
     * Sweeps uncommitted `rev-*` leftovers and superseded legacy paths on startup so a process
     * kill at any point during install leaves only the committed active revision on disk.
     */
    fun recoverAndSweepOnBoot(activeRevisions: Map<String, ActiveRevisionEntry>): BootSweepReport {
        val sweptRevisions = ArrayList<String>()
        val sweptLegacyPaths = ArrayList<String>()

        val packagesRoot = fileStore.resolvePlainFile("packages")
        if (packagesRoot.isDirectory) {
            for (pluginDir in packagesRoot.listFiles().orEmpty()) {
                if (!pluginDir.isDirectory) continue
                val pluginId = pluginDir.name
                val active = activeRevisions[pluginId]
                when {
                    active == null -> {
                        sweepRevisionChildren(pluginDir, keepName = null, sweptRevisions, "packages/$pluginId")
                        deleteDirectoryIfEmpty(pluginDir)
                    }
                    active.packageFormat == PluginPackageFormat.SINGLE_JS -> {
                        if (active.activeRevision != null) {
                            if (pluginDir.deleteRecursively()) {
                                sweptLegacyPaths.add("packages/$pluginId")
                            }
                        } else {
                            sweepRevisionChildren(pluginDir, keepName = null, sweptRevisions, "packages/$pluginId")
                            deleteDirectoryIfEmpty(pluginDir)
                        }
                    }
                    active.activeRevision != null -> {
                        for (child in pluginDir.listFiles().orEmpty()) {
                            if (child.name == active.activeRevision) continue
                            val rel = "packages/$pluginId/${child.name}"
                            if (child.deleteRecursively()) {
                                if (child.name.startsWith(REVISION_PREFIX)) {
                                    sweptRevisions.add(rel)
                                } else {
                                    sweptLegacyPaths.add(rel)
                                }
                            }
                        }
                    }
                    else -> {
                        sweepRevisionChildren(pluginDir, keepName = null, sweptRevisions, "packages/$pluginId")
                    }
                }
            }
        }

        val scriptsRoot = fileStore.resolvePlainFile("scripts")
        if (scriptsRoot.isDirectory) {
            for (entry in scriptsRoot.listFiles().orEmpty()) {
                if (entry.isDirectory) {
                    val pluginId = entry.name
                    val active = activeRevisions[pluginId]
                    when {
                        active != null &&
                            active.packageFormat == PluginPackageFormat.SINGLE_JS &&
                            active.activeRevision != null -> {
                            val expectedFileName = "${active.activeRevision}.js"
                            for (child in entry.listFiles().orEmpty()) {
                                if (child.name == expectedFileName) continue
                                val rel = "scripts/$pluginId/${child.name}"
                                if (child.deleteRecursively()) {
                                    sweptRevisions.add(rel)
                                }
                            }
                        }
                        active != null &&
                            active.packageFormat == PluginPackageFormat.ZIP_PACKAGE &&
                            active.activeRevision != null -> {
                            for (child in entry.listFiles().orEmpty()) {
                                val rel = "scripts/$pluginId/${child.name}"
                                if (child.deleteRecursively()) {
                                    sweptRevisions.add(rel)
                                }
                            }
                            deleteDirectoryIfEmpty(entry)
                        }
                        else -> {
                            sweepRevisionChildren(entry, keepName = null, sweptRevisions, "scripts/$pluginId")
                            deleteDirectoryIfEmpty(entry)
                        }
                    }
                } else if (entry.isFile && entry.name.endsWith(".js")) {
                    val pluginId = entry.name.removeSuffix(".js")
                    val active = activeRevisions[pluginId]
                    if (active != null && active.activeRevision != null) {
                        if (entry.delete()) {
                            sweptLegacyPaths.add("scripts/${entry.name}")
                        }
                    }
                }
            }
        }

        return BootSweepReport(
            sweptRevisions = sweptRevisions.sorted(),
            sweptLegacyPaths = sweptLegacyPaths.sorted(),
        )
    }

    /**
     * Discovers the newest valid versioned revision for [pluginId] when a legacy-schema registry
     * record omits `activeRevision` and no legacy unversioned file exists on disk.
     */
    fun discoverFallbackRevision(
        pluginId: String,
        format: PluginPackageFormat,
    ): String? = when (format) {
        PluginPackageFormat.SINGLE_JS -> {
            val dir = fileStore.resolvePlainFile(versionedScriptDirRelativePath(pluginId))
            if (!dir.isDirectory) {
                null
            } else {
                dir.listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".js") }
                    .mapNotNull { file ->
                        val rev = file.name.removeSuffix(".js")
                        if (isValidRevisionToken(rev) && file.length() > 0L) file to rev else null
                    }
                    .sortedWith(compareByDescending<Pair<File, String>> { it.first.lastModified() }.thenByDescending { it.second })
                    .firstOrNull()
                    ?.second
            }
        }
        PluginPackageFormat.ZIP_PACKAGE -> {
            val dir = fileStore.resolvePlainFile(packageDirRelativePath(pluginId, null))
            if (!dir.isDirectory) {
                null
            } else {
                dir.listFiles().orEmpty()
                    .filter { it.isDirectory && isValidRevisionToken(it.name) }
                    .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
                    .firstOrNull { candidate ->
                        fileStore.resolvePlainFile(packageIndexRelativePath(pluginId, candidate.name)).isFile
                    }
                    ?.name
            }
        }
    }

    private fun stageSingleJs(
        preview: PluginPreviewInfo,
        revision: String,
    ): StagedPluginRevision {
        val packageId = normalizePackageId(preview.pluginId)
        val targetPath = scriptRelativePath(packageId, revision)
        val expectedTrimmedSha = MusicFreePluginAdapter.sha256Hex(preview.sourceCode.trim())
        try {
            fileStore.writePlainText(targetPath, preview.sourceCode)
            val writtenText = fileStore.readPlainText(targetPath)
                ?.takeIf { it.isNotBlank() }
                ?: error("Staged plugin script missing after write: $targetPath")
            val writtenSha = MusicFreePluginAdapter.sha256Hex(writtenText.trim())
            check(writtenSha == expectedTrimmedSha && writtenText == preview.sourceCode) {
                "Staged plugin script hash verification failed for '$packageId'"
            }
            if (preview.sha256Digest.isNotBlank()) {
                check(writtenSha.equals(preview.sha256Digest.trim(), ignoreCase = true)) {
                    "Staged plugin script digest mismatch for '$packageId'"
                }
            }
        } catch (t: Throwable) {
            runCatching { fileStore.deletePlainFile(targetPath) }
            deleteDirectoryIfEmpty(fileStore.resolvePlainFile(versionedScriptDirRelativePath(packageId)))
            throw t
        }

        val resolvedUrlCachePolicy = when {
            preview.defaultUrlCachePolicy != StreamCachePolicy.NO_STORE -> preview.defaultUrlCachePolicy
            else -> PluginPackageStorage.inferTopLevelJsUrlCachePolicy(preview.sourceCode)
        }
        return StagedPluginRevision(
            pluginId = packageId,
            revision = revision,
            packageFormat = PluginPackageFormat.SINGLE_JS,
            contentSha256 = preview.sha256Digest.ifBlank { expectedTrimmedSha },
            codeBundle = PluginCodeBundle(entryCode = preview.sourceCode),
            packageIndex = null,
            iconFileName = null,
            iconFilePath = null,
            effectiveFileCount = 1,
            resolvedUrlCachePolicy = resolvedUrlCachePolicy,
        )
    }

    private fun stageZipPackage(
        preview: PluginPreviewInfo,
        revision: String,
    ): StagedPluginRevision {
        val packageId = normalizePackageId(preview.pluginId)
        val rawZipB64 = preview.packageBytesBase64?.takeIf { it.isNotBlank() }
            ?: error("Missing modular package archive bytes in preview")
        val rawZipBytes = Base64.getDecoder().decode(rawZipB64)
        val rawZipSha = MusicFreePluginAdapter.sha256BytesHex(rawZipBytes)
        if (preview.sha256Digest.isNotBlank()) {
            check(rawZipSha.equals(preview.sha256Digest.trim(), ignoreCase = true)) {
                "Staged plugin archive digest mismatch for '$packageId'"
            }
        }
        val extracted = PluginZipExtractor.extractFromZipBytes(rawZipBytes)
        val persistedIndex = try {
            writeAndVerifyExtractedPackage(packageId, revision, extracted)
        } catch (t: Throwable) {
            runCatching {
                fileStore.deletePlainDirectory(packageDirRelativePath(packageId, revision))
            }
            deleteDirectoryIfEmpty(fileStore.resolvePlainFile(packageDirRelativePath(packageId, null)))
            throw t
        }

        val iconFilePath = persistedIndex.iconFileName?.let { fname ->
            fileStore.resolvePlainFile(packageFileRelativePath(packageId, fname, revision)).absolutePath
        }
        val entryCode = extracted.modules.getValue(extracted.entryModulePath)
        val codeBundle = PluginCodeBundle(
            entryCode = entryCode,
            entryModulePath = extracted.entryModulePath,
            packageModules = extracted.modules,
            packageLocalesJson = MusicFreePluginAdapter.encodeLocalesJson(extracted.locales),
        )
        val resolvedUrlCachePolicy = when {
            preview.defaultUrlCachePolicy != StreamCachePolicy.NO_STORE -> preview.defaultUrlCachePolicy
            extracted.manifest.cacheControl != null ->
                StreamCachePolicy.fromWireKey(extracted.manifest.cacheControl) ?: StreamCachePolicy.NO_STORE
            else -> PluginPackageStorage.inferTopLevelJsUrlCachePolicy(entryCode)
        }
        return StagedPluginRevision(
            pluginId = packageId,
            revision = revision,
            packageFormat = PluginPackageFormat.ZIP_PACKAGE,
            contentSha256 = preview.sha256Digest.ifBlank { rawZipSha },
            codeBundle = codeBundle,
            packageIndex = persistedIndex,
            iconFileName = persistedIndex.iconFileName,
            iconFilePath = iconFilePath,
            effectiveFileCount = extracted.fileCount,
            resolvedUrlCachePolicy = resolvedUrlCachePolicy,
        )
    }

    private fun writeAndVerifyExtractedPackage(
        pluginId: String,
        revision: String,
        extracted: ExtractedPluginPackage,
    ): PersistedPackageIndexDto {
        val expectedModuleHashes = LinkedHashMap<String, String>(extracted.modules.size)
        for ((relPath, content) in extracted.modules) {
            val targetRelPath = packageFileRelativePath(pluginId, relPath, revision)
            fileStore.writePlainText(targetRelPath, content)
            expectedModuleHashes[relPath] = MusicFreePluginAdapter.sha256Hex(content)
        }
        val iconFileName = if (extracted.iconBytes != null && !extracted.iconExtension.isNullOrBlank()) {
            "icon.${extracted.iconExtension}".also { fname ->
                fileStore.writePlainBytes(packageFileRelativePath(pluginId, fname, revision), extracted.iconBytes)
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
        val indexRelPath = packageIndexRelativePath(pluginId, revision)
        fileStore.writePlainText(
            indexRelPath,
            json.encodeToString(PersistedPackageIndexDto.serializer(), index),
        )

        val verifiedIndexRaw = fileStore.readPlainText(indexRelPath)
            ?: error("Staged package index missing after write: $indexRelPath")
        val decodedIndex = json.decodeFromString(PersistedPackageIndexDto.serializer(), verifiedIndexRaw)
        check(decodedIndex.entryModulePath in decodedIndex.modulePaths) {
            "Staged package index missing entry module '${decodedIndex.entryModulePath}'"
        }
        for ((relPath, expectedHash) in expectedModuleHashes) {
            val actualContent = fileStore.readPlainText(packageFileRelativePath(pluginId, relPath, revision))
                ?: error("Staged package module missing after write: $relPath")
            val actualHash = MusicFreePluginAdapter.sha256Hex(actualContent)
            check(actualHash == expectedHash) {
                "Staged package module hash verification failed for '$relPath'"
            }
        }
        val entryContent = fileStore.readPlainText(
            packageFileRelativePath(pluginId, decodedIndex.entryModulePath, revision),
        )
        check(!entryContent.isNullOrBlank()) {
            "Staged package entry module is blank: '${decodedIndex.entryModulePath}'"
        }
        if (iconFileName != null && extracted.iconBytes != null) {
            val expectedIconHash = MusicFreePluginAdapter.sha256BytesHex(extracted.iconBytes)
            val actualIconBytes = fileStore.readPlainBytes(packageFileRelativePath(pluginId, iconFileName, revision))
                ?: error("Staged package icon missing after write: $iconFileName")
            check(MusicFreePluginAdapter.sha256BytesHex(actualIconBytes) == expectedIconHash) {
                "Staged package icon hash verification failed for '$iconFileName'"
            }
        }
        return decodedIndex
    }

    private fun sweepRevisionChildren(
        parentDir: File,
        keepName: String?,
        sweptRevisions: MutableList<String>,
        relativePrefix: String,
    ) {
        for (child in parentDir.listFiles().orEmpty()) {
            if (child.name == keepName) continue
            if (child.name.startsWith(REVISION_PREFIX) || ".tmp." in child.name) {
                if (child.deleteRecursively()) {
                    sweptRevisions.add("$relativePrefix/${child.name}")
                }
            }
        }
    }

    private fun deleteDirectoryIfEmpty(dir: File) {
        if (dir.isDirectory && dir.listFiles().isNullOrEmpty()) {
            dir.delete()
        }
    }

    companion object {
        const val REVISION_PREFIX: String = "rev-"
        private const val PACKAGE_INDEX_FILE_NAME = "package_index.json"
        private val REVISION_TOKEN_REGEX = Regex("^rev-[A-Za-z0-9_-]{1,64}$")

        fun isValidRevisionToken(token: String?): Boolean =
            token != null && REVISION_TOKEN_REGEX.matches(token)

        private fun normalizePackageId(rawId: String): String =
            rawId.substringBefore(ServerId.INSTANCE_SEPARATOR)

        fun versionedScriptDirRelativePath(pluginId: String): String = "scripts/${normalizePackageId(pluginId)}"

        fun scriptRelativePath(pluginId: String, revision: String?): String {
            val pkgId = normalizePackageId(pluginId)
            return if (revision != null) "scripts/$pkgId/$revision.js" else "scripts/$pkgId.js"
        }

        fun packageDirRelativePath(pluginId: String, revision: String?): String {
            val pkgId = normalizePackageId(pluginId)
            return if (revision != null) "packages/$pkgId/$revision" else "packages/$pkgId"
        }

        fun packageIndexRelativePath(pluginId: String, revision: String?): String =
            "${packageDirRelativePath(pluginId, revision)}/$PACKAGE_INDEX_FILE_NAME"

        fun packageFileRelativePath(pluginId: String, relativePath: String, revision: String?): String =
            "${packageDirRelativePath(pluginId, revision)}/$relativePath"
    }
}
