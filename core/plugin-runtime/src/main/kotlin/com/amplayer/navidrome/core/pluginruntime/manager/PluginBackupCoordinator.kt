package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import java.util.Base64

/**
 * Restores secret-free plugin backup manifests covering both legacy single-instance entries and
 * multi-instance packages whose `localPackageBase64` / `localScriptSource` is deduplicated across
 * sibling instances.
 */
internal class PluginBackupCoordinator(
    private val registryStore: PluginRegistryStore,
    private val previewFromUrl: suspend (String) -> Result<PluginPreviewInfo>,
    private val previewFromBytes: suspend (ByteArray, String?, String?) -> Result<PluginPreviewInfo>,
    private val previewFromSource: suspend (String, String?) -> Result<PluginPreviewInfo>,
    private val confirmInstall: suspend (PluginPreviewInfo) -> Result<PluginImportResult>,
    private val installPackageFromPreview: suspend (PluginPreviewInfo, Boolean) -> Result<InstalledPluginPackage>,
    private val createInstance: suspend (String, String, String?, Map<String, String>) -> Result<InstalledPlugin>,
    private val setPluginEnabled: suspend (String, Boolean) -> Result<Unit>,
    private val attachEnhancer: suspend (String, String?) -> Result<Unit>,
) {
    suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = runSuspendCatching {
        var restored = 0
        for (entry in entries.sortedBy { if (it.kind == PluginKind.LX_ENHANCER) 0 else 1 }) {
            val isMultiInstanceEntry = entry.supportsMultiInstance ||
                !entry.instanceId.isNullOrBlank() ||
                ServerId.INSTANCE_SEPARATOR in entry.pluginId
            val existing = registryStore.withLock { registryStore.recordsById[entry.pluginId] }
            var effectivePluginId = existing?.pluginId ?: entry.pluginId

            if (existing == null) {
                if (isMultiInstanceEntry) {
                    val created = restoreMultiInstanceEntry(entry)
                    if (created != null) {
                        effectivePluginId = created.pluginId
                        restored++
                        if (!entry.enabled) setPluginEnabled(effectivePluginId, false)
                    }
                } else {
                    val preview = loadPreviewForEntry(entry)
                    val imported = preview?.let { confirmInstall(it).getOrNull() }
                    if (imported != null) {
                        effectivePluginId = imported.plugin.pluginId
                        restored++
                        if (!entry.enabled) setPluginEnabled(effectivePluginId, false)
                    }
                }
            }
            if (!entry.attachedEnhancerId.isNullOrBlank() && entry.kind == PluginKind.PRIMARY) {
                runSuspendCatching { attachEnhancer(effectivePluginId, entry.attachedEnhancerId) }
            }
        }
        restored
    }

    private suspend fun restoreMultiInstanceEntry(entry: PluginBackupEntry): InstalledPlugin? {
        val packageId = entry.packageId?.trim()?.takeIf { it.isNotEmpty() }
            ?: entry.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
        val instanceId = entry.instanceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: entry.pluginId.substringAfter(ServerId.INSTANCE_SEPARATOR, "").takeIf { it.isNotEmpty() }
        val instanceName = entry.instanceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: entry.name.trim().ifEmpty { packageId }

        val pkgInstalled = registryStore.withLock { packageId in registryStore.packagesById }
        if (!pkgInstalled) {
            val preview = loadPreviewForEntry(entry) ?: return null
            val installedPkg = installPackageFromPreview(
                preview.copy(supportsMultiInstance = true),
                false,
            ).getOrNull() ?: return null
            if (installedPkg.packageId != packageId) {
                return createInstance(installedPkg.packageId, instanceName, instanceId, emptyMap()).getOrNull()
            }
        }
        return createInstance(packageId, instanceName, instanceId, emptyMap()).getOrNull()
    }

    private suspend fun loadPreviewForEntry(entry: PluginBackupEntry): PluginPreviewInfo? =
        entry.srcUrl?.takeIf { it.isNotBlank() }?.let { url ->
            previewFromUrl(url).getOrNull()
        } ?: entry.localPackageBase64?.takeIf { it.isNotBlank() }?.let { rawB64 ->
            runSuspendCatching {
                val decodedZip = Base64.getDecoder().decode(rawB64.trim())
                require(decodedZip.size <= PluginZipExtractor.MAX_BACKUP_ZIP_BYTES) {
                    "Backup localPackageBase64 exceeds 2 MiB limit"
                }
                val fileKey = entry.packageId?.takeIf { it.isNotBlank() }
                    ?: entry.pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
                previewFromBytes(decodedZip, "$fileKey.zip", entry.srcUrl?.takeIf { it.isNotBlank() }).getOrThrow()
            }.getOrNull()
        } ?: entry.localScriptSource?.takeIf { it.isNotBlank() }?.let { script ->
            previewFromSource(script, entry.srcUrl?.takeIf { it.isNotBlank() }).getOrNull()
        }
}
