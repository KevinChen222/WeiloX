package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking

/**
 * Offline, hermetic verifier that executes a WeiloX single-file `.js` script, `.zip`/`.wlxplugin`
 * modular package, or unpacked plugin directory inside the real JVM QuickJS sandbox and audits its
 * manifest, files, capabilities, domains, `networkPolicy`, `requestHeaders`, `requestPolicy`,
 * `minHostVersion` compatibility, and captured `console.*` diagnostic logs.
 */
object PluginScriptVerifier {

    const val DEFAULT_HOST_VERSION: String = GeneratedPluginHostBuildInfo.HOST_VERSION_NAME
    private const val LARGE_SCRIPT_WARNING_BYTES = 2 * 1024 * 1024

    fun verifyFile(
        file: File,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginVerificationReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        if (!file.exists()) {
            return PluginVerificationReport(
                passed = false,
                filePath = file.absolutePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Plugin file or directory does not exist: ${file.absolutePath}"),
            )
        }
        if (file.isDirectory) {
            return verifyDirectory(
                dir = file,
                hostVersion = effectiveHostVersion,
                language = language,
            )
        }
        val rawBytes = runCatching { file.readBytes() }.getOrElse { err ->
            return PluginVerificationReport(
                passed = false,
                filePath = file.absolutePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Failed to read plugin file: ${err.message ?: err::class.java.simpleName}"),
            )
        }
        val lowerName = file.name.lowercase(Locale.ROOT)
        if (PluginZipExtractor.isZipBytes(rawBytes) ||
            lowerName.endsWith(".zip") ||
            lowerName.endsWith(".wlxplugin")
        ) {
            return verifyPackageBytes(
                rawZipBytes = rawBytes,
                hostVersion = effectiveHostVersion,
                language = language,
                filePath = file.absolutePath,
            )
        }
        return verifySource(
            sourceCode = rawBytes.toString(Charsets.UTF_8),
            hostVersion = effectiveHostVersion,
            language = language,
            filePath = file.absolutePath,
        )
    }

    fun verifyDirectory(
        dir: File,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): PluginVerificationReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val extracted = runCatching { PluginZipExtractor.extractFromDirectory(dir) }.getOrElse { err ->
            return PluginVerificationReport(
                passed = false,
                filePath = dir.absolutePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Package validation failed: ${err.message ?: err::class.java.simpleName}"),
            )
        }
        return verifyExtractedPackage(
            extracted = extracted,
            hostVersion = effectiveHostVersion,
            language = language,
            filePath = dir.absolutePath,
        )
    }

    fun verifyPackageBytes(
        rawZipBytes: ByteArray,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
        filePath: String? = null,
    ): PluginVerificationReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val extracted = runCatching { PluginZipExtractor.extractFromZipBytes(rawZipBytes) }.getOrElse { err ->
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Package extraction failed: ${err.message ?: err::class.java.simpleName}"),
            )
        }
        return verifyExtractedPackage(
            extracted = extracted,
            hostVersion = effectiveHostVersion,
            language = language,
            filePath = filePath,
        )
    }

    internal fun verifyExtractedPackage(
        extracted: ExtractedPluginPackage,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
        filePath: String? = null,
    ): PluginVerificationReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val extraWarnings = ArrayList<String>()
        if (extracted.rawZipBytes.size > PluginZipExtractor.MAX_BACKUP_ZIP_BYTES) {
            extraWarnings.add(
                "Packed ZIP size (${extracted.rawZipBytes.size / 1024} KiB) exceeds 2 MiB Backup v5 localPackageBase64 cap (runtime import still succeeds up to 4 MiB)",
            )
        }

        val offlineProxy = OfflineInspectHttpProxy()
        val engine = InProcessQuickJsEngine(offlineProxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            hostVersionProvider = { effectiveHostVersion },
            languageProvider = { language },
        )

        val audit = try {
            runBlocking {
                adapter.inspectPackageWithAudit(
                    pkg = extracted,
                    srcUrl = null,
                    enforceMinHostVersion = false,
                )
            }
        } catch (t: Throwable) {
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Sandbox inspection failed: ${t.message ?: t::class.java.simpleName}"),
                consoleLogs = (t as? PluginScriptException)?.consoleLogs.orEmpty(),
            )
        } finally {
            engine.close()
        }

        return evaluatePreviewReport(
            preview = audit.preview,
            hostVersion = effectiveHostVersion,
            filePath = filePath,
            attemptedUrls = offlineProxy.attemptedUrls,
            initialWarnings = extraWarnings,
            initialErrors = audit.extensionSpecErrors,
            consoleLogs = audit.consoleLogs,
        )
    }

    fun verifySource(
        sourceCode: String,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
        filePath: String? = null,
    ): PluginVerificationReport {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val extraWarnings = ArrayList<String>()

        if (sourceCode.isBlank()) {
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Plugin script source code is empty"),
            )
        }
        val sizeBytes = sourceCode.toByteArray(Charsets.UTF_8).size
        if (sizeBytes > LARGE_SCRIPT_WARNING_BYTES) {
            extraWarnings.add("Plugin script is large (${sizeBytes / 1024} KiB); consider keeping scripts compact for fast sandbox startup")
        }

        val offlineProxy = OfflineInspectHttpProxy()
        val engine = InProcessQuickJsEngine(offlineProxy)
        val adapter = MusicFreePluginAdapter(
            jsEngine = engine,
            hostVersionProvider = { effectiveHostVersion },
            languageProvider = { language },
        )

        val audit = try {
            runBlocking {
                adapter.inspectScriptWithAudit(
                    sourceCode = sourceCode,
                    srcUrl = null,
                    enforceMinHostVersion = false,
                )
            }
        } catch (t: Throwable) {
            return PluginVerificationReport(
                passed = false,
                filePath = filePath,
                hostVersion = effectiveHostVersion,
                errors = listOf("Sandbox inspection failed: ${t.message ?: t::class.java.simpleName}"),
                consoleLogs = (t as? PluginScriptException)?.consoleLogs.orEmpty(),
            )
        } finally {
            engine.close()
        }

        return evaluatePreviewReport(
            preview = audit.preview,
            hostVersion = effectiveHostVersion,
            filePath = filePath,
            attemptedUrls = offlineProxy.attemptedUrls,
            initialWarnings = extraWarnings,
            initialErrors = audit.extensionSpecErrors,
            consoleLogs = audit.consoleLogs,
        )
    }

    /**
     * Validates an unpacked plugin directory inside real JVM QuickJS and packs it cleanly into
     * [outputZip]. Throws an exception if validation fails so broken archives are never produced.
     */
    fun packDirectoryToZip(
        pluginDir: File,
        outputZip: File,
        hostVersion: String = DEFAULT_HOST_VERSION,
        language: String = "en",
    ): Pair<PluginVerificationReport, ExtractedPluginPackage> {
        val effectiveHostVersion = hostVersion.trim().ifEmpty { DEFAULT_HOST_VERSION }
        val extracted = PluginZipExtractor.extractFromDirectory(pluginDir)
        val report = verifyExtractedPackage(
            extracted = extracted,
            hostVersion = effectiveHostVersion,
            language = language,
            filePath = pluginDir.absolutePath,
        )
        if (!report.passed) {
            throw IllegalStateException(
                "Refusing to pack invalid plugin directory:\n${report.formatText()}",
            )
        }
        outputZip.parentFile?.let { if (!it.exists()) it.mkdirs() }
        outputZip.writeBytes(extracted.rawZipBytes)
        return report to extracted
    }

    private fun evaluatePreviewReport(
        preview: PluginPreviewInfo,
        hostVersion: String,
        filePath: String?,
        attemptedUrls: List<String>,
        initialWarnings: List<String>,
        initialErrors: List<String> = emptyList(),
        consoleLogs: List<String> = emptyList(),
    ): PluginVerificationReport {
        val errors = ArrayList<String>(initialErrors)
        val warnings = ArrayList<String>(initialWarnings)

        if (attemptedUrls.isNotEmpty()) {
            warnings.add(
                "Script attempted outbound HTTP during top-level inspection (blocked offline): " +
                    attemptedUrls.distinct().joinToString(", "),
            )
        }

        warnings.addAll(preview.warnings)

        val hostCompatible = PluginHostVersionComparator.isHostCompatible(preview.minHostVersion, hostVersion)
        if (!hostCompatible) {
            errors.add(
                "Incompatible minHostVersion: plugin requires WeiloX >= ${preview.minHostVersion}, current host is $hostVersion",
            )
        }

        if (preview.scrobblePolicy.isCustom && !preview.capabilities.supportsScrobble) {
            warnings.add("scrobblePolicy is declared, but the plugin does not export a 'scrobble' hook")
        }

        val netPolicy = preview.networkPolicy
        if (netPolicy.allowPrivateNetwork) {
            warnings.add("networkPolicy.allowPrivateNetwork is true (grants LAN/loopback access; user confirmation required on update)")
        }
        if (netPolicy.deriveHostsFromEndpointVariables) {
            val hasEndpointListVar = preview.authSpec.userVariables.any {
                it.effectiveType == PluginVariableType.ENDPOINT_LIST
            }
            if (!hasEndpointListVar) {
                warnings.add("networkPolicy.deriveHostsFromEndpointVariables is true, but no userVariables entry declares type 'endpoint_list'")
            }
            if (netPolicy.allowedHosts.any { it == "*" }) {
                warnings.add("networkPolicy.allowedHosts contains bare '*'; prefer explicit hostnames or '*.domain' patterns")
            }
        } else if (netPolicy.allowedHosts.isEmpty()) {
            warnings.add("networkPolicy.allowedHosts is not declared (runs in legacy public-internet compatibility mode; declaring explicit allowedHosts is recommended)")
        } else if (netPolicy.allowedHosts.any { it == "*" }) {
            warnings.add("networkPolicy.allowedHosts contains bare '*'; prefer explicit hostnames or '*.domain' patterns")
        } else {
            val uncoveredDomains = preview.declaredDomains.filterNot { domain ->
                HostAllowlistMatcher.matchesAnyPattern(domain, netPolicy.allowedHosts, allowWildcardAll = true)
            }
            if (uncoveredDomains.isNotEmpty()) {
                warnings.add(
                    "Declared domains not covered by networkPolicy.allowedHosts (requests to these hosts will be blocked at runtime): " +
                        uncoveredDomains.joinToString(", "),
                )
            }
        }

        return PluginVerificationReport(
            passed = errors.isEmpty(),
            filePath = filePath,
            hostVersion = hostVersion,
            hostVersionCompatible = hostCompatible,
            preview = preview,
            errors = errors,
            warnings = warnings.distinct(),
            enabledCapabilities = summarizeCapabilities(preview.capabilities),
            consoleLogs = consoleLogs,
        )
    }

    private fun summarizeCapabilities(caps: SourceCapabilities): List<String> = buildList {
        if (caps.supportsSearch) add("search")
        if (caps.supportsSearchSuggestions) add("searchSuggestions")
        if (caps.supportsHomeFeed) add("homeFeed")
        if (caps.supportsTopLists) add("topLists")
        if (caps.supportsRecommendSheets) add("recommendSheets")
        if (caps.supportsLyrics) add("lyrics")
        if (caps.supportsStreamCache) add("streamCache")
        if (caps.supportsPreload) add("preload")
        if (caps.supportsDownload) add("download")
        if (caps.supportsImportLink) add("importLink")
        if (caps.supportsUserAuth) add("userAuth")
        if (caps.supportsUserPlaylists) add("userPlaylists")
        if (caps.supportsUserLikedSongs) add("userLikedSongs")
        if (caps.supportsUserSavedAlbums) add("userSavedAlbums")
        if (caps.supportsUserFollowedArtists) add("userFollowedArtists")
        if (caps.supportsUserRecentSongs) add("userRecentSongs")
        if (caps.supportsDailyRecommendSongs) add("dailyRecommendSongs")
        if (caps.supportsDailyRecommendPlaylists) add("dailyRecommendPlaylists")
        if (caps.supportsPersonalFm) add("personalFm")
        if (caps.supportsSongLikeMutation) add("songLikeMutation")
        if (caps.supportsCollectionSaveMutation) add("collectionSaveMutation")
        if (caps.supportsPlaylistCreate) add("playlistCreate")
        if (caps.supportsPlaylistEditTracks) add("playlistEditTracks")
        if (caps.supportsPlaylistRename) add("playlistRename")
        if (caps.supportsPlaylistReorder) add("playlistReorder")
        if (caps.supportsPlaylistDelete) add("playlistDelete")
        if (caps.supportsQualityCatalog) add("qualityCatalog")
        if (caps.supportsPodcasts) add("podcasts")
        if (caps.supportsUserSubscribedPodcasts) add("userSubscribedPodcasts")
        if (caps.supportsRecommendPodcasts) add("recommendPodcasts")
        if (caps.supportsCustomLibrarySections) add("customLibrarySections")
        if (caps.supportsCustomHomeSections) add("customHomeSections")
        if (caps.supportsShareLink) add("shareLink")
        if (caps.supportsSongRating) add("songRating")
        if (caps.supportsRemotePlayQueue) add("remotePlayQueue")
        if (caps.supportsArtistInfo) add("artistInfo")
        if (caps.supportsArtistSections) add("artistSections")
        if (caps.supportsArtistSectionItems) add("artistSectionItems")
        if (caps.supportsFullCatalogSync) add("fullCatalogSync")
        if (caps.supportsCoverArtResolution) add("coverArtResolution")
        if (caps.supportsAnimatedArtwork) add("animatedArtwork")
        if (caps.supportsScrobble) add("scrobble")
        if (caps.supportsSimilarSongs) add("similarSongs")
        if (caps.supportsRandomSongs) add("randomSongs")
        if (caps.supportsPlaylistMetadataUpdate) add("playlistMetadataUpdate")
        if (caps.supportsPlaylistTrackReplacement) add("playlistTrackReplacement")
        if (caps.supportsShareManagement) add("shareManagement")
        if (caps.supportsMusicFolders) add("musicFolders")
        if (caps.supportsGenres) add("genres")
    }

    private class OfflineInspectHttpProxy : PluginHttpProxy {
        val attemptedUrls = java.util.Collections.synchronizedList(mutableListOf<String>())

        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
            attemptedUrls.add(request.url)
            return PluginHttpResponse(
                status = 0,
                url = request.url,
                error = "Outbound network requests are disabled during offline plugin verification",
            )
        }

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }
}
