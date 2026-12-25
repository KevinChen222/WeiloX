package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbSessionSnapshot
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPackageFormat
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.Base64
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Validated raw artifact bytes for a single installed plugin package (`.wlxplugin`/`.zip` or `.js`).
 * Never includes runtime cookies, tokens, `userVariables`, or `env.storage`.
 */
data class ExportedPluginArtifact(
    val packageId: String,
    val version: String? = null,
    val packageFormat: PluginPackageFormat,
    val fileExtension: String,
    val mimeType: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExportedPluginArtifact) return false
        return packageId == other.packageId &&
            version == other.version &&
            packageFormat == other.packageFormat &&
            fileExtension == other.fileExtension &&
            mimeType == other.mimeType &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = packageId.hashCode()
        result = 31 * result + (version?.hashCode() ?: 0)
        result = 31 * result + packageFormat.hashCode()
        result = 31 * result + fileExtension.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

internal interface InstalledPluginArtifactSource {
    suspend fun readInstalledArtifact(packageId: String): ExportedPluginArtifact?
    fun resolveInstalledMimeType(packageId: String): String?
}

/**
 * Streams the raw installed package artifact (`.wlxplugin` / `.zip` / `.js`) of a single plugin
 * directly over ADB `ContentProvider.openFile("r")` without touching runtime secrets.
 */
@Singleton
class AdbPluginExportStreamer internal constructor(
    private val artifactSource: InstalledPluginArtifactSource,
    private val sessionManager: AdbAutomationSessionManager,
) {
    @Inject
    constructor(
        optionalPluginManager: Optional<PluginManager>,
        pluginFileStore: PluginEncryptedFileStore,
        sessionManager: AdbAutomationSessionManager,
    ) : this(
        artifactSource = DiskInstalledPluginArtifactSource(
            pluginManager = optionalPluginManager.orElse(null),
            fileStore = pluginFileStore,
        ),
        sessionManager = sessionManager,
    )

    /**
     * Enforces active session, least-privilege plugin scope, and strict `packageId` validation
     * (rejecting any path traversal or illegal characters) before opening a read pipe.
     */
    fun validateExportRequest(
        rawPackageId: String?,
        sessionOverride: AdbSessionSnapshot? = null,
    ): String {
        val session = sessionOverride ?: sessionManager.currentSnapshot()
        if (!session.isActive) {
            throw SecurityException(
                "${AutomationErrorCodes.SESSION_INACTIVE}: ADB automation session is inactive or expired",
            )
        }
        if (ALLOWED_EXPORT_SCOPES.none { it in session.grantedScopes }) {
            throw SecurityException(
                "${AutomationErrorCodes.SCOPE_DENIED}: Missing required scope (plugin_install or plugin_test_read) for plugin export",
            )
        }
        return validatePackageId(rawPackageId)
    }

    /**
     * Resolves and validates the installed plugin package bytes for [rawPackageId].
     * Throws [FileNotFoundException] when the plugin package is not installed.
     */
    suspend fun resolveArtifact(
        rawPackageId: String?,
        sessionOverride: AdbSessionSnapshot? = null,
    ): ExportedPluginArtifact {
        val packageId = validateExportRequest(rawPackageId, sessionOverride)
        return resolveValidatedArtifact(packageId)
    }

    internal suspend fun resolveValidatedArtifact(packageId: String): ExportedPluginArtifact {
        val artifact = artifactSource.readInstalledArtifact(packageId)
            ?: throw FileNotFoundException("plugin_not_found: Installed plugin package '$packageId' not found")
        if (artifact.bytes.isEmpty()) {
            throw FileNotFoundException("plugin_artifact_empty: Installed plugin '$packageId' has no package bytes")
        }
        if (artifact.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
            require(PluginZipExtractor.isZipBytes(artifact.bytes)) {
                "plugin_artifact_corrupt: Exported package '$packageId' is not a valid ZIP archive"
            }
            require(artifact.bytes.size <= PluginZipExtractor.MAX_RAW_ZIP_BYTES) {
                "plugin_artifact_too_large: Exported package '$packageId' exceeds size limit"
            }
        } else {
            require(artifact.bytes.size <= MAX_SINGLE_JS_BYTES) {
                "plugin_artifact_too_large: Exported script '$packageId' exceeds size limit"
            }
        }
        return artifact
    }

    /**
     * Streams raw plugin artifact bytes directly to [outputStream] with zero framing.
     */
    fun writeArtifactToStream(
        artifact: ExportedPluginArtifact,
        outputStream: OutputStream,
    ): Int {
        var offset = 0
        while (offset < artifact.bytes.size) {
            val chunk = minOf(STREAM_CHUNK_BYTES, artifact.bytes.size - offset)
            outputStream.write(artifact.bytes, offset, chunk)
            offset += chunk
        }
        outputStream.flush()
        return artifact.bytes.size
    }

    fun resolveMimeType(rawPackageId: String?): String {
        val validId = runCatching { validatePackageId(rawPackageId) }.getOrNull()
            ?: return MIME_TYPE_OCTET_STREAM
        return artifactSource.resolveInstalledMimeType(validId) ?: MIME_TYPE_OCTET_STREAM
    }

    companion object {
        const val QUERY_PACKAGE_ID: String = "packageId"
        const val MIME_TYPE_ZIP: String = "application/zip"
        const val MIME_TYPE_JAVASCRIPT: String = "application/javascript"
        const val MIME_TYPE_OCTET_STREAM: String = "application/octet-stream"
        const val EXT_WLXPLUGIN: String = "wlxplugin"
        const val EXT_JS: String = "js"
        const val MAX_SINGLE_JS_BYTES: Int = 2 * 1024 * 1024

        val ALLOWED_EXPORT_SCOPES: Set<AdbAutomationScope> = setOf(
            AdbAutomationScope.PLUGIN_INSTALL,
            AdbAutomationScope.PLUGIN_TEST_READ,
        )

        private const val STREAM_CHUNK_BYTES: Int = 16 * 1024
        private val SAFE_PACKAGE_ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")

        /**
         * Validates `packageId` strictly against path traversal (`..`, `/`, `\`), instance
         * separators (`@`), URL encoding tricks (`%`), and control characters.
         */
        fun validatePackageId(rawPackageId: String?): String {
            val trimmed = rawPackageId?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("invalid_package_id: Missing required query parameter 'packageId'")
            }
            if (
                ".." in trimmed ||
                '/' in trimmed ||
                '\\' in trimmed ||
                '@' in trimmed ||
                '%' in trimmed ||
                trimmed.startsWith('.') ||
                trimmed.endsWith('.') ||
                !SAFE_PACKAGE_ID_REGEX.matches(trimmed)
            ) {
                throw IllegalArgumentException("invalid_package_id: Rejected unsafe packageId '$trimmed'")
            }
            return trimmed
        }
    }
}

internal class DiskInstalledPluginArtifactSource(
    private val pluginManager: PluginManager?,
    private val fileStore: PluginEncryptedFileStore,
) : InstalledPluginArtifactSource {

    private val lenientJson: Json = Json {
        ignoreUnknownKeys = true
    }

    override fun resolveInstalledMimeType(packageId: String): String? {
        val format = resolveInstalledFormat(packageId) ?: return null
        return mimeTypeFor(format)
    }

    override suspend fun readInstalledArtifact(packageId: String): ExportedPluginArtifact? {
        val manager = pluginManager ?: return null
        val pkgMeta = manager.installedPackages.value.firstOrNull { it.packageId == packageId }
        val pluginMeta = manager.installedPlugins.value.firstOrNull { it.packageId == packageId }
        if (pkgMeta == null && pluginMeta == null) return null

        val format = pkgMeta?.packageFormat ?: pluginMeta?.packageFormat ?: PluginPackageFormat.SINGLE_JS
        val version = pkgMeta?.version ?: pluginMeta?.version
        val registryInfo = readRegistryPackageInfo(packageId)
        val effectiveFormat = registryInfo?.packageFormat ?: format
        val activeRevision = registryInfo?.activeRevision?.takeIf { REVISION_TOKEN_REGEX.matches(it) }

        val diskBytes = when (effectiveFormat) {
            PluginPackageFormat.ZIP_PACKAGE -> readRepackedZipFromDisk(packageId, activeRevision)
            PluginPackageFormat.SINGLE_JS -> readScriptBytesFromDisk(packageId, activeRevision)
        }
        if (diskBytes != null && diskBytes.isNotEmpty()) {
            return buildArtifact(
                packageId = packageId,
                version = version ?: registryInfo?.version,
                format = effectiveFormat,
                bytes = diskBytes,
            )
        }

        // Fallback for in-memory PluginManager implementations without disk backing.
        val backupEntry = runSuspendCatching {
            manager.exportBackupManifest(includeLocalScripts = true)
        }.getOrNull()?.firstOrNull { entry ->
            val entryPkgId = entry.packageId?.takeIf { it.isNotBlank() }
                ?: entry.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            entryPkgId == packageId
        } ?: return null

        val fallbackBytes = when {
            !backupEntry.localPackageBase64.isNullOrBlank() -> runSuspendCatching {
                Base64.getDecoder().decode(backupEntry.localPackageBase64!!.trim())
            }.getOrNull()?.let { bytes ->
                return buildArtifact(
                    packageId = packageId,
                    version = version ?: backupEntry.version,
                    format = PluginPackageFormat.ZIP_PACKAGE,
                    bytes = bytes,
                )
            }
            !backupEntry.localScriptSource.isNullOrBlank() ->
                backupEntry.localScriptSource!!.toByteArray(Charsets.UTF_8)
            else -> null
        } ?: return null

        return buildArtifact(
            packageId = packageId,
            version = version ?: backupEntry.version,
            format = PluginPackageFormat.SINGLE_JS,
            bytes = fallbackBytes,
        )
    }

    private fun resolveInstalledFormat(packageId: String): PluginPackageFormat? {
        val manager = pluginManager ?: return null
        return manager.installedPackages.value.firstOrNull { it.packageId == packageId }?.packageFormat
            ?: manager.installedPlugins.value.firstOrNull { it.packageId == packageId }?.packageFormat
    }

    private fun readRegistryPackageInfo(packageId: String): RegistryPackageRef? {
        val raw = fileStore.readPlainText(REGISTRY_RELATIVE_PATH) ?: return null
        val registry = runCatching {
            lenientJson.decodeFromString(MinimalRegistryDto.serializer(), raw)
        }.getOrNull() ?: return null
        val fromPkg = registry.packages.firstOrNull { it.packageId == packageId }
        if (fromPkg != null) {
            return RegistryPackageRef(
                version = fromPkg.version,
                packageFormat = fromPkg.packageFormat,
                activeRevision = fromPkg.activeRevision,
            )
        }
        val fromPlugin = registry.plugins.firstOrNull { dto ->
            val resolved = dto.packageId?.takeIf { it.isNotBlank() }
                ?: dto.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            resolved == packageId
        } ?: return null
        return RegistryPackageRef(
            version = fromPlugin.version,
            packageFormat = fromPlugin.packageFormat,
            activeRevision = fromPlugin.activeRevision,
        )
    }

    private fun readScriptBytesFromDisk(packageId: String, activeRevision: String?): ByteArray? {
        val relPath = if (activeRevision != null) {
            "scripts/$packageId/$activeRevision.js"
        } else {
            "scripts/$packageId.js"
        }
        val scriptsRoot = fileStore.resolvePlainFile("scripts")
        val targetFile = fileStore.resolvePlainFile(relPath)
        if (!isConfinedWithin(targetFile, scriptsRoot)) return null
        val text = fileStore.readPlainText(relPath)
            ?: if (activeRevision != null) fileStore.readPlainText("scripts/$packageId.js") else null
        return text?.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8)
    }

    private fun readRepackedZipFromDisk(packageId: String, activeRevision: String?): ByteArray? {
        val baseDirRel = if (activeRevision != null) {
            "packages/$packageId/$activeRevision"
        } else {
            "packages/$packageId"
        }
        val packagesRoot = fileStore.resolvePlainFile("packages")
        val packageDir = fileStore.resolvePlainFile(baseDirRel)
        if (!isConfinedWithin(packageDir, packagesRoot)) return null

        val indexRaw = fileStore.readPlainText("$baseDirRel/$PACKAGE_INDEX_FILE_NAME") ?: return null
        val index = runCatching {
            lenientJson.decodeFromString(MinimalPackageIndexDto.serializer(), indexRaw)
        }.getOrNull() ?: return null
        if (index.modulePaths.isEmpty()) return null

        val modules = LinkedHashMap<String, String>(index.modulePaths.size)
        for (relPath in index.modulePaths) {
            if (!isSafeRelativeEntry(relPath)) return null
            val childRel = "$baseDirRel/$relPath"
            if (!isConfinedWithin(fileStore.resolvePlainFile(childRel), packageDir)) return null
            val content = fileStore.readPlainText(childRel) ?: return null
            modules[relPath] = content
        }
        val manifestRaw = modules[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: fileStore.readPlainText("$baseDirRel/${PluginPackageManifest.MANIFEST_FILE_NAME}")
            ?: return null
        val iconBytes = index.iconFileName?.takeIf(::isSafeRelativeEntry)?.let { fname ->
            val iconRel = "$baseDirRel/$fname"
            if (isConfinedWithin(fileStore.resolvePlainFile(iconRel), packageDir)) {
                fileStore.readPlainBytes(iconRel)
            } else {
                null
            }
        }
        val iconRelPath = index.iconRelativePath?.takeIf(::isSafeRelativeEntry)
            ?: index.iconFileName?.takeIf(::isSafeRelativeEntry)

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

    private fun isConfinedWithin(target: File, baseDir: File): Boolean {
        val canonicalBase = runCatching { baseDir.canonicalFile }.getOrNull() ?: return false
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return false
        val basePath = canonicalBase.path.trimEnd(File.separatorChar)
        val targetPath = canonicalTarget.path
        return targetPath.startsWith(basePath + File.separatorChar)
    }

    private fun isSafeRelativeEntry(raw: String): Boolean {
        val trimmed = raw.trim()
        return trimmed.isNotEmpty() &&
            !trimmed.startsWith('/') &&
            !trimmed.startsWith('\\') &&
            ".." !in trimmed &&
            '\\' !in trimmed
    }

    private fun buildArtifact(
        packageId: String,
        version: String?,
        format: PluginPackageFormat,
        bytes: ByteArray,
    ): ExportedPluginArtifact = ExportedPluginArtifact(
        packageId = packageId,
        version = version,
        packageFormat = format,
        fileExtension = if (format == PluginPackageFormat.ZIP_PACKAGE) {
            AdbPluginExportStreamer.EXT_WLXPLUGIN
        } else {
            AdbPluginExportStreamer.EXT_JS
        },
        mimeType = mimeTypeFor(format),
        bytes = bytes,
    )

    private fun mimeTypeFor(format: PluginPackageFormat): String = when (format) {
        PluginPackageFormat.ZIP_PACKAGE -> AdbPluginExportStreamer.MIME_TYPE_ZIP
        PluginPackageFormat.SINGLE_JS -> AdbPluginExportStreamer.MIME_TYPE_JAVASCRIPT
    }

    private data class RegistryPackageRef(
        val version: String?,
        val packageFormat: PluginPackageFormat,
        val activeRevision: String?,
    )

    @Serializable
    private data class MinimalRegistryDto(
        val packages: List<MinimalPackageDto> = emptyList(),
        val plugins: List<MinimalPluginDto> = emptyList(),
    )

    @Serializable
    private data class MinimalPackageDto(
        val packageId: String,
        val version: String? = null,
        val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
        val activeRevision: String? = null,
    )

    @Serializable
    private data class MinimalPluginDto(
        val pluginId: String,
        val packageId: String? = null,
        val version: String? = null,
        val packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
        val activeRevision: String? = null,
    )

    @Serializable
    private data class MinimalPackageIndexDto(
        val entryModulePath: String,
        val modulePaths: List<String> = emptyList(),
        val iconFileName: String? = null,
        val iconRelativePath: String? = null,
    )

    companion object {
        private const val REGISTRY_RELATIVE_PATH: String = "registry.json"
        private const val PACKAGE_INDEX_FILE_NAME: String = "package_index.json"
        private val REVISION_TOKEN_REGEX = Regex("^rev-[A-Za-z0-9_-]{1,64}$")
    }
}
