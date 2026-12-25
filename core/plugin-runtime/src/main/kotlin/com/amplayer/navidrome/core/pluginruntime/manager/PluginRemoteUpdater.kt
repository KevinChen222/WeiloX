package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import java.net.URI
import java.util.Base64
import java.util.Locale

/**
 * Handles remote plugin URL previewing (`_installer`), 24h throttled ETag/Last-Modified update
 * checks (`_updater`) deduplicated by shared `packageId`, and [PluginPermissionDiff] confirmation.
 */
internal class PluginRemoteUpdater(
    private val registryStore: PluginRegistryStore,
    private val packageStorage: PluginPackageStorage,
    private val httpProxy: PluginHttpProxy,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val clockMs: () -> Long,
    private val previewFromBytes: suspend (bytes: ByteArray, fileName: String?, srcUrl: String?) -> Result<PluginPreviewInfo>,
    private val confirmInstall: suspend (PluginPreviewInfo) -> Result<PluginImportResult>,
) {
    suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = runSuspendCatching {
        val (preview, meta) = fetchRemotePreviewWithMeta(url)
        if (meta.etag != null || meta.lastModified != null) {
            registryStore.pendingUpdateMetaBySha[preview.sha256Digest] = meta
        }
        preview
    }

    suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = runSuspendCatching {
        val (_, srcUrl) = resolveTargetPackageAndUrl(pluginId)
        val preview = previewPluginFromUrl(srcUrl).getOrThrow()
        confirmInstall(preview).getOrThrow()
    }

    suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> = runSuspendCatching {
        val (current, packageId, srcUrl, currentDigest) = registryStore.withLock {
            val rec = resolveRepresentativeInstanceLocked(pluginId)
                ?: error("Plugin '$pluginId' is not installed")
            val pkgId = rec.packageId
            val url = (rec.srcUrl ?: registryStore.packagesById[pkgId]?.srcUrl)?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("Plugin '${rec.name}' has no update URL")
            Quad(rec, pkgId, url, resolveCurrentDigest(pkgId))
        }
        val (preview, remoteMeta) = fetchRemotePreviewWithMeta(srcUrl)
        val now = clockMs()

        if (preview.sha256Digest == currentDigest) {
            registryStore.withLock {
                if (registryStore.updatePackageCheckMetadataLocked(
                        packageId = packageId,
                        availableUpdateVersion = null,
                        lastUpdateCheckMs = now,
                        httpMeta = remoteMeta,
                    )
                ) {
                    registryStore.persistAndPublishLocked()
                }
            }
            return@runSuspendCatching PluginUpdateResult.UpToDate
        }

        val diff = PluginPermissionDiff.compute(current, preview)
        if (remoteMeta.etag != null || remoteMeta.lastModified != null) {
            registryStore.pendingUpdateMetaBySha[preview.sha256Digest] = remoteMeta
        }

        if (diff.requiresConfirmation) {
            val candidateVersion = preview.version?.takeIf { it.isNotBlank() } ?: preview.sha256Digest.take(8)
            registryStore.withLock {
                if (registryStore.updatePackageCheckMetadataLocked(
                        packageId = packageId,
                        availableUpdateVersion = candidateVersion,
                        lastUpdateCheckMs = now,
                    )
                ) {
                    registryStore.persistAndPublishLocked()
                }
            }
            PluginUpdateResult.RequiresConfirmation(preview = preview, diff = diff)
        } else {
            val imported = confirmInstall(preview).getOrThrow()
            PluginUpdateResult.Updated(imported.plugin)
        }
    }

    suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> =
        confirmInstall(preview)

    suspend fun checkPluginUpdates(force: Boolean): List<PluginUpdateAvailability> {
        val candidates = registryStore.withLock {
            registryStore.packagesById.values.filter { !it.srcUrl.isNullOrBlank() }
        }
        if (candidates.isEmpty()) return emptyList()

        val results = ArrayList<PluginUpdateAvailability>()
        var registryDirty = false

        for (pkg in candidates) {
            val now = clockMs()
            val packageId = pkg.packageId
            val srcUrl = pkg.srcUrl?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val siblingIds = registryStore.withLock {
                registryStore.recordsById.values
                    .filter { it.packageId == packageId }
                    .map { it.pluginId }
                    .ifEmpty { listOf(packageId) }
            }

            fun appendForSiblings(availableVersion: String?) {
                val hasUpdate = !availableVersion.isNullOrBlank()
                for (id in siblingIds) {
                    results.add(
                        PluginUpdateAvailability(
                            pluginId = id,
                            currentVersion = pkg.version,
                            availableVersion = availableVersion,
                            hasUpdate = hasUpdate,
                        ),
                    )
                }
            }

            if (!force && pkg.lastUpdateCheckMs > 0L && (now - pkg.lastUpdateCheckMs) < UPDATE_CHECK_INTERVAL_MS) {
                appendForSiblings(pkg.availableUpdateVersion)
                continue
            }

            val storedMeta = registryStore.updateHttpMetaById[packageId]
            val condHeaders = LinkedHashMap<String, String>()
            storedMeta?.etag?.let { condHeaders["If-None-Match"] = it }
            storedMeta?.lastModified?.let { condHeaders["If-Modified-Since"] = it }

            var notModified = false
            var shouldFetchBody = true
            if (condHeaders.isNotEmpty()) {
                val headResp = httpProxy.execute(
                    PluginHttpRequest(
                        pluginId = "_updater",
                        requestId = "upd_head_${packageId}_$now",
                        method = "HEAD",
                        url = srcUrl,
                        headers = condHeaders,
                        responseType = "text",
                        timeoutMs = 8_000L,
                        sendCookies = false,
                        saveResponseCookies = false,
                    ),
                )
                when {
                    headResp.status == 304 -> {
                        notModified = true
                        shouldFetchBody = false
                    }
                    headResp.status in 200..299 -> {
                        val respEtag = headResp.headers["etag"]?.trim()?.takeIf { it.isNotEmpty() }
                        val respLastMod = headResp.headers["last-modified"]?.trim()?.takeIf { it.isNotEmpty() }
                        val etagMatches = storedMeta?.etag != null && respEtag != null && storedMeta.etag == respEtag
                        val lastModMatches = storedMeta?.lastModified != null && respLastMod != null &&
                            storedMeta.lastModified == respLastMod
                        if (etagMatches || lastModMatches) {
                            notModified = true
                            shouldFetchBody = false
                        }
                    }
                    headResp.error != null && headResp.status == 0 -> {
                        appendForSiblings(pkg.availableUpdateVersion)
                        continue
                    }
                }
            }

            if (notModified) {
                registryStore.withLock {
                    if (registryStore.updatePackageCheckMetadataLocked(packageId, pkg.availableUpdateVersion, now)) {
                        registryDirty = true
                    }
                }
                appendForSiblings(pkg.availableUpdateVersion)
                continue
            }

            if (!shouldFetchBody) continue

            val getResp = httpProxy.execute(
                PluginHttpRequest(
                    pluginId = "_updater",
                    requestId = "upd_get_${packageId}_$now",
                    method = "GET",
                    url = srcUrl,
                    headers = condHeaders,
                    responseType = "arraybuffer",
                    timeoutMs = 10_000L,
                    sendCookies = false,
                    saveResponseCookies = false,
                ),
            )
            if (getResp.status == 304) {
                registryStore.withLock {
                    if (registryStore.updatePackageCheckMetadataLocked(packageId, pkg.availableUpdateVersion, now)) {
                        registryDirty = true
                    }
                }
                appendForSiblings(pkg.availableUpdateVersion)
                continue
            }
            val rawBytes = if (getResp.error == null && getResp.status in 200..299) {
                decodeResponseBytes(getResp)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            if (rawBytes == null) {
                appendForSiblings(pkg.availableUpdateVersion)
                continue
            }

            val isZipRemote = PluginZipExtractor.isZipBytes(rawBytes)
            if (!isZipRemote && rawBytes.size > MAX_REMOTE_SINGLE_JS_BYTES) {
                appendForSiblings(pkg.availableUpdateVersion)
                continue
            }
            val newSha = if (isZipRemote) {
                MusicFreePluginAdapter.sha256BytesHex(rawBytes)
            } else {
                MusicFreePluginAdapter.sha256Hex(rawBytes.toString(Charsets.UTF_8).trim())
            }
            val oldSha = resolveCurrentDigest(packageId)
            val respMeta = PluginUpdateHttpMeta(
                etag = getResp.headers["etag"]?.trim()?.takeIf { it.isNotEmpty() },
                lastModified = getResp.headers["last-modified"]?.trim()?.takeIf { it.isNotEmpty() },
            )

            val availableVersion: String?
            if (newSha == oldSha) {
                if (respMeta.etag != null || respMeta.lastModified != null) {
                    registryStore.updateHttpMetaById[packageId] = respMeta
                }
                availableVersion = null
            } else {
                val inspected = runSuspendCatching {
                    if (isZipRemote) {
                        val extracted = PluginZipExtractor.extractFromZipBytes(rawBytes)
                        musicFreeAdapter.inspectPackage(
                            pkg = extracted,
                            srcUrl = srcUrl,
                            enforceMinHostVersion = false,
                        )
                    } else {
                        musicFreeAdapter.inspectScript(
                            sourceCode = rawBytes.toString(Charsets.UTF_8),
                            srcUrl = srcUrl,
                            enforceMinHostVersion = false,
                        )
                    }
                }.getOrNull()
                val candidateVersion = inspected?.version?.trim()?.takeIf { it.isNotEmpty() }
                availableVersion = when {
                    candidateVersion != null -> {
                        if (PluginHostVersionComparator.isNewerVersion(candidateVersion, pkg.version)) {
                            candidateVersion
                        } else {
                            null
                        }
                    }
                    inspected != null -> newSha.take(8)
                    else -> null
                }
            }

            registryStore.withLock {
                if (registryStore.updatePackageCheckMetadataLocked(packageId, availableVersion, now)) {
                    registryDirty = true
                }
            }
            appendForSiblings(availableVersion)
        }

        if (registryDirty) {
            registryStore.withLock {
                registryStore.persistAndPublishLocked()
            }
        }
        return results
    }

    private suspend fun resolveTargetPackageAndUrl(pluginId: String): Pair<String, String> =
        registryStore.withLock {
            val rec = registryStore.recordsById[pluginId]
            val pkgId = rec?.packageId ?: pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
            val pkg = registryStore.packagesById[pkgId]
            if (rec == null && pkg == null) error("Plugin '$pluginId' is not installed")
            val srcUrl = (rec?.srcUrl ?: pkg?.srcUrl)?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("Plugin '${rec?.name ?: pkg?.name ?: pluginId}' has no update URL")
            pkgId to srcUrl
        }

    private fun resolveRepresentativeInstanceLocked(pluginId: String): InstalledPlugin? {
        registryStore.recordsById[pluginId]?.let { return it }
        val pkgId = pluginId.substringBefore(ServerId.INSTANCE_SEPARATOR)
        registryStore.recordsById.values.firstOrNull { it.packageId == pkgId }?.let { return it }
        val pkg = registryStore.packagesById[pkgId] ?: return null
        return pkg.createInstanceRecord(
            scopeKey = pkgId,
            serverId = ServerId.forPlugin(pkgId),
            instanceId = null,
            displayName = pkg.name,
        )
    }

    private suspend fun fetchRemotePreviewWithMeta(
        url: String,
    ): Pair<PluginPreviewInfo, PluginUpdateHttpMeta> {
        val trimmedUrl = url.trim()
        require(
            trimmedUrl.startsWith("https://", ignoreCase = true) ||
                trimmedUrl.startsWith("http://", ignoreCase = true),
        ) {
            "Plugin URL must start with http:// or https://"
        }
        val response = httpProxy.execute(
            PluginHttpRequest(
                pluginId = "_installer",
                requestId = "install_${clockMs()}",
                method = "GET",
                url = trimmedUrl,
                responseType = "arraybuffer",
                timeoutMs = 12_000L,
                sendCookies = false,
                saveResponseCookies = false,
            ),
        )
        if (response.error != null || response.status !in 200..299) {
            error("Failed to download plugin (HTTP ${response.status}): ${response.error ?: response.statusText}")
        }
        val rawBytes = decodeResponseBytes(response)
            ?.takeIf { it.isNotEmpty() }
            ?: error("Downloaded plugin payload is empty")
        val remoteFileName = extractFileNameFromUrl(trimmedUrl)
        val lowerRemoteName = remoteFileName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isZipPayload = PluginZipExtractor.isZipBytes(rawBytes) ||
            lowerRemoteName.endsWith(".zip") ||
            lowerRemoteName.endsWith(".wlxplugin")
        require(isZipPayload || rawBytes.size <= MAX_REMOTE_SINGLE_JS_BYTES) {
            "Remote single-file plugin script exceeds 2 MiB limit (${rawBytes.size} bytes)"
        }
        val preview = previewFromBytes(rawBytes, remoteFileName, trimmedUrl).getOrThrow()
        val meta = PluginUpdateHttpMeta(
            etag = response.headers["etag"]?.trim()?.takeIf { it.isNotEmpty() },
            lastModified = response.headers["last-modified"]?.trim()?.takeIf { it.isNotEmpty() },
        )
        return preview to meta
    }

    private fun resolveCurrentDigest(packageId: String): String =
        packageStorage.contentSha256(packageId)
            ?: MusicFreePluginAdapter.sha256Hex(packageStorage.loadBundle(packageId)?.entryCode.orEmpty().trim())

    private fun decodeResponseBytes(response: PluginHttpResponse): ByteArray? =
        when {
            !response.bodyBase64.isNullOrBlank() -> runCatching {
                Base64.getDecoder().decode(response.bodyBase64)
            }.getOrNull()
            !response.bodyText.isNullOrBlank() -> response.bodyText.toByteArray(Charsets.UTF_8)
            else -> null
        }

    private fun extractFileNameFromUrl(url: String): String? = runCatching {
        URI(url.trim()).path?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    companion object {
        const val MAX_REMOTE_SINGLE_JS_BYTES: Int = 2 * 1024 * 1024
        const val UPDATE_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1_000L
    }
}
