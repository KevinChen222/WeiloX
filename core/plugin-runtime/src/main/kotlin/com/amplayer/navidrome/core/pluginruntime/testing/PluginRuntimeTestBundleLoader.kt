package com.amplayer.navidrome.core.pluginruntime.testing

import com.amplayer.navidrome.core.pluginruntime.adapter.PluginPayloadCodec
import com.amplayer.navidrome.core.pluginruntime.adapter.str
import com.amplayer.navidrome.core.pluginruntime.manager.PersistedPackageIndexDto
import com.amplayer.navidrome.core.pluginruntime.manager.PluginVersionedInstallTransaction
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginPackageFormat
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

internal data class LoadedTestPluginBundle(
    val bundle: PluginCodeBundle,
    val manifest: PluginPackageManifest? = null,
    val manifestErrors: List<String> = emptyList(),
)

/**
 * Read-only loader resolving an installed plugin's active revision script or modular ZIP package
 * directly from [PluginEncryptedFileStore].
 */
internal object PluginRuntimeTestBundleLoader {

    private const val REGISTRY_FILE_NAME: String = "registry.json"

    fun load(
        fileStore: PluginEncryptedFileStore,
        json: Json,
        plugin: InstalledPlugin,
    ): LoadedTestPluginBundle? {
        val revision = resolveActiveRevision(fileStore, json, plugin.pluginId, plugin.packageFormat)
        return if (plugin.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
            loadZipPackageBundle(fileStore, json, plugin.pluginId, revision)
        } else {
            val path = PluginVersionedInstallTransaction.scriptRelativePath(plugin.pluginId, revision)
            val code = fileStore.readPlainText(path)?.takeIf { it.isNotBlank() }
                ?: fileStore.readPlainText(PluginVersionedInstallTransaction.scriptRelativePath(plugin.pluginId, null))
                    ?.takeIf { it.isNotBlank() }
                ?: return null
            LoadedTestPluginBundle(
                bundle = PluginCodeBundle(
                    entryCode = code,
                    codeSha256 = PluginBundleDigest.compute(code, null, emptyMap()),
                ),
            )
        }
    }

    private fun loadZipPackageBundle(
        fileStore: PluginEncryptedFileStore,
        json: Json,
        pluginId: String,
        revision: String?,
    ): LoadedTestPluginBundle? {
        val revIndexPath = PluginVersionedInstallTransaction.packageIndexRelativePath(pluginId, revision)
        val hasRevIndex = revision != null && fileStore.resolvePlainFile(revIndexPath).isFile
        val effectiveRevision = if (hasRevIndex) revision else null
        val indexRaw = fileStore.readPlainText(
            PluginVersionedInstallTransaction.packageIndexRelativePath(pluginId, effectiveRevision),
        ) ?: return null
        val index = runCatching {
            json.decodeFromString(PersistedPackageIndexDto.serializer(), indexRaw)
        }.getOrNull() ?: return null

        val modules = LinkedHashMap<String, String>(index.modulePaths.size)
        for (relPath in index.modulePaths) {
            val text = fileStore.readPlainText(
                PluginVersionedInstallTransaction.packageFileRelativePath(pluginId, relPath, effectiveRevision),
            ) ?: return null
            modules[relPath] = text
        }
        val entryCode = modules[index.entryModulePath]?.takeIf { it.isNotBlank() } ?: return null

        val locales = LinkedHashMap<String, Map<String, String>>(index.localeLangs.size)
        for (lang in index.localeLangs) {
            val rawLocale = fileStore.readPlainText(
                PluginVersionedInstallTransaction.packageFileRelativePath(pluginId, "locales/$lang.json", effectiveRevision),
            ) ?: continue
            val obj = runCatching { json.parseToJsonElement(rawLocale).jsonObject }.getOrNull() ?: continue
            val dict = LinkedHashMap<String, String>(obj.size)
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive
                if (prim != null && prim.isString) dict[k] = prim.content
            }
            if (dict.isNotEmpty()) locales[lang] = dict
        }

        val manifestErrors = ArrayList<String>()
        val manifestRaw = modules[PluginPackageManifest.MANIFEST_FILE_NAME]
            ?: fileStore.readPlainText(
                PluginVersionedInstallTransaction.packageFileRelativePath(
                    pluginId,
                    PluginPackageManifest.MANIFEST_FILE_NAME,
                    effectiveRevision,
                ),
            )
        val manifest = if (manifestRaw != null) {
            runCatching { PluginPackageManifest.parseAndValidate(manifestRaw) }
                .onFailure { err -> manifestErrors += (err.message ?: err.javaClass.simpleName) }
                .getOrNull()
        } else {
            null
        }
        val bundle = PluginCodeBundle(
            entryCode = entryCode,
            entryModulePath = index.entryModulePath,
            packageModules = modules,
            packageLocalesJson = PluginPayloadCodec.encodeLocalesJson(locales),
            codeSha256 = PluginBundleDigest.compute(entryCode, index.entryModulePath, modules),
        )
        return LoadedTestPluginBundle(bundle = bundle, manifest = manifest, manifestErrors = manifestErrors)
    }

    private fun resolveActiveRevision(
        fileStore: PluginEncryptedFileStore,
        json: Json,
        pluginId: String,
        format: PluginPackageFormat,
    ): String? {
        val registryRaw = fileStore.readPlainText(REGISTRY_FILE_NAME)
        val registryRev = registryRaw?.let { raw ->
            runCatching {
                val plugins = json.parseToJsonElement(raw).jsonObject["plugins"]?.jsonArray.orEmpty()
                plugins.firstNotNullOfOrNull { elem ->
                    val obj = elem as? JsonObject ?: return@firstNotNullOfOrNull null
                    if (obj.str("pluginId") == pluginId) obj.str("activeRevision") else null
                }
            }.getOrNull()
        }?.takeIf(PluginVersionedInstallTransaction::isValidRevisionToken)
        if (registryRev != null) return registryRev

        return if (format == PluginPackageFormat.ZIP_PACKAGE) {
            findLatestRevisionChild(
                fileStore.resolvePlainFile(PluginVersionedInstallTransaction.packageDirRelativePath(pluginId, null)),
                isDirectory = true,
            )
        } else {
            findLatestRevisionChild(
                fileStore.resolvePlainFile(PluginVersionedInstallTransaction.versionedScriptDirRelativePath(pluginId)),
                isDirectory = false,
            )
        }
    }

    private fun findLatestRevisionChild(dir: File, isDirectory: Boolean): String? {
        if (!dir.isDirectory) return null
        return dir.listFiles().orEmpty()
            .asSequence()
            .filter { if (isDirectory) it.isDirectory else it.isFile && it.name.endsWith(".js") }
            .map { child -> (if (isDirectory) child.name else child.name.removeSuffix(".js")) to child.lastModified() }
            .filter { (token, _) -> PluginVersionedInstallTransaction.isValidRevisionToken(token) }
            .maxByOrNull { (_, modified) -> modified }
            ?.first
    }
}
