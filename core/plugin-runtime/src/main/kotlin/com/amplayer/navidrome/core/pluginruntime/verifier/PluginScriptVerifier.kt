package com.amplayer.navidrome.core.pluginruntime.verifier

import com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.source.HostAllowlistMatcher
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

/**
 * Structured audit report produced by [PluginScriptVerifier] after running real JVM QuickJS
 * inspection on a single-file `.js` script, `.zip`/`.wlxplugin` package, or unpacked directory.
 */
data class PluginVerificationReport(
    val passed: Boolean,
    val filePath: String? = null,
    val hostVersion: String = MusicFreePluginAdapter.DEFAULT_HOST_VERSION,
    val hostVersionCompatible: Boolean = true,
    val preview: PluginPreviewInfo? = null,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val enabledCapabilities: List<String> = emptyList(),
) {
    fun formatText(): String = buildString {
        appendLine("=== WeiloX Plugin Verifier ===")
        filePath?.let { appendLine("Target      : $it") }
        appendLine("Host Version: $hostVersion")
        val p = preview
        if (p != null) {
            appendLine("Plugin ID   : ${p.pluginId}")
            appendLine("Kind        : ${p.kind.name}")
            val formatLabel = if (p.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
                "ZIP_PACKAGE (${p.packageFileCount} files)"
            } else {
                "SINGLE_JS"
            }
            appendLine("Format      : $formatLabel")
            if (p.packageFormat == PluginPackageFormat.ZIP_PACKAGE) {
                appendLine("Icon        : ${if (!p.iconBase64.isNullOrBlank()) "bundled" else "(none)"}")
            }
            appendLine("Name        : ${p.name}")
            appendLine("Version     : ${p.version ?: "(unspecified)"}")
            appendLine("Author      : ${p.author ?: "(unspecified)"}")
            appendLine("Min Host    : ${p.minHostVersion ?: "(any)"} (${if (hostVersionCompatible) "COMPATIBLE" else "INCOMPATIBLE"})")
            appendLine("SHA-256     : ${p.sha256Digest}")
            appendLine(
                "Network     : allowedHosts=${p.networkPolicy.allowedHosts.ifEmpty { listOf("(unrestricted public)") }}, " +
                    "allowPrivateNetwork=${p.networkPolicy.allowPrivateNetwork}",
            )
            appendLine("Domains     : ${p.declaredDomains.ifEmpty { listOf("(none detected)") }}")
            appendLine(
                "ReqPolicy   : maxConcurrent=${p.requestPolicy.effectiveMaxConcurrentRequests}, " +
                    "minIntervalMs=${p.requestPolicy.effectiveMinRequestIntervalMs}, " +
                    "respectRetryAfter=${p.requestPolicy.respectRetryAfter}, " +
                    "allowPreload=${p.requestPolicy.allowPreload ?: "default"}, " +
                    "allowDownload=${p.requestPolicy.allowDownload ?: "default"}, " +
                    "audioByteCache=${p.defaultAudioByteCachePolicy.name}",
            )
            appendLine("ReqHeaders  : ${p.requestHeaders.size} validated rule(s)")
            for ((idx, rule) in p.requestHeaders.withIndex()) {
                appendLine("  [$idx] kinds=${rule.kinds.map { it.wireKey }} hosts=${rule.hosts} headers=${rule.headers.keys}")
            }
            appendLine(
                "Auth        : userVariables=${p.authSpec.userVariables.size} " +
                    "(types=${p.authSpec.userVariables.map { "${it.key}:${it.effectiveType.wireKey}" }}), " +
                    "webAuth=${p.authSpec.hasWebAuth}, qrAuth=${p.authSpec.hasQrAuth}, " +
                    "status=${p.authSpec.supportsAuthStatus}, logout=${p.authSpec.supportsLogout}",
            )
            if (p.kind == PluginKind.PRIMARY) {
                appendLine("SearchTypes : ${p.supportedSearchTypes.map { it.musicFreeKey }}")
                if (p.customSearchTabs.isNotEmpty()) {
                    appendLine("CustomSearch: ${p.customSearchTabs.map { "${it.id}(${it.itemType.wireValue})" }}")
                }
                if (p.librarySections.isNotEmpty()) {
                    appendLine("LibSections : ${p.librarySections.map { "${it.id}(${it.itemType.wireValue})" }}")
                }
                if (p.hiddenLibraryCategories.isNotEmpty()) {
                    appendLine("HiddenLib   : ${p.hiddenLibraryCategories}")
                }
                appendLine("Capabilities: ${enabledCapabilities.joinToString(", ").ifEmpty { "(none)" }}")
            } else {
                appendLine("LX Sources  : ${p.lxEnhancerInfo?.supportedSourceKeys.orEmpty()}")
            }
        }
        if (warnings.isNotEmpty()) {
            appendLine("Warnings (${warnings.size}):")
            warnings.forEach { appendLine("  [WARN] $it") }
        }
        if (errors.isNotEmpty()) {
            appendLine("Errors (${errors.size}):")
            errors.forEach { appendLine("  [ERR]  $it") }
        }
        appendLine("Result      : ${if (passed) "PASS" else "FAIL"}")
    }
}

/**
 * Offline, hermetic verifier that executes a WeiloX single-file `.js` script, `.zip`/`.wlxplugin`
 * modular package, or unpacked plugin directory inside the real JVM QuickJS sandbox and audits its
 * manifest, files, capabilities, domains, `networkPolicy`, `requestHeaders`, `requestPolicy`, and
 * `minHostVersion` compatibility.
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

        val netPolicy = preview.networkPolicy
        if (netPolicy.allowPrivateNetwork) {
            warnings.add("networkPolicy.allowPrivateNetwork is true (grants LAN/loopback access; user confirmation required on update)")
        }
        if (netPolicy.allowedHosts.isEmpty()) {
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

        val enabledCaps = summarizeCapabilities(preview.capabilities)
        return PluginVerificationReport(
            passed = errors.isEmpty(),
            filePath = filePath,
            hostVersion = hostVersion,
            hostVersionCompatible = hostCompatible,
            preview = preview,
            errors = errors,
            warnings = warnings.distinct(),
            enabledCapabilities = enabledCaps,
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
        if (caps.supportsPodcasts) add("播客")
        if (caps.supportsUserSubscribedPodcasts) add("订阅播客")
        if (caps.supportsRecommendPodcasts) add("推荐播客")
        if (caps.supportsCustomLibrarySections) add("自定义资料库栏目")
        if (caps.supportsCustomHomeSections) add("自定义主页栏目")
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

/**
 * CLI entry point invoked by `./gradlew :core:plugin-runtime:verifyPluginScript -PpluginFile=<path>`.
 * Accepts `.js`, `.zip`, `.wlxplugin`, or an unpacked modular plugin directory.
 */
object PluginScriptVerifierCli {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println(
                "Usage: PluginScriptVerifierCli <plugin.js|plugin.zip|plugin-dir> [--host-version <ver>] [--lang <lang>]",
            )
            exitProcess(2)
        }
        var pluginPath: String? = null
        var hostVersion = PluginScriptVerifier.DEFAULT_HOST_VERSION
        var language = "en"
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1) ?: language
                    i += 2
                }
                else -> {
                    if (pluginPath == null) pluginPath = args[i]
                    i++
                }
            }
        }
        val targetPath = pluginPath ?: run {
            System.err.println("Missing plugin file or directory argument")
            exitProcess(2)
        }
        val report = PluginScriptVerifier.verifyFile(
            file = File(targetPath),
            hostVersion = hostVersion,
            language = language,
        )
        println(report.formatText())
        if (!report.passed) {
            exitProcess(1)
        }
    }
}

/**
 * CLI entry point invoked by
 * `./gradlew :core:plugin-runtime:packPluginZip -PpluginDir=<dir> -PoutputZip=<zip>`.
 */
object PluginZipPackerCli {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) {
            System.err.println(
                "Usage: PluginZipPackerCli <plugin-dir> <output.zip> [--host-version <ver>] [--lang <lang>]",
            )
            exitProcess(2)
        }
        val positional = ArrayList<String>(2)
        var hostVersion = PluginScriptVerifier.DEFAULT_HOST_VERSION
        var language = "en"
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "--host-version" -> {
                    hostVersion = args.getOrNull(i + 1)?.trim()?.takeIf { it.isNotEmpty() } ?: hostVersion
                    i += 2
                }
                "--lang" -> {
                    language = args.getOrNull(i + 1) ?: language
                    i += 2
                }
                else -> {
                    positional.add(args[i])
                    i++
                }
            }
        }
        if (positional.size < 2) {
            System.err.println("Missing <plugin-dir> or <output.zip> argument")
            exitProcess(2)
        }
        val pluginDir = File(positional[0])
        val outputZip = File(positional[1])
        try {
            val (report, extracted) = PluginScriptVerifier.packDirectoryToZip(
                pluginDir = pluginDir,
                outputZip = outputZip,
                hostVersion = hostVersion,
                language = language,
            )
            println(report.formatText())
            println("Packed ZIP  : ${outputZip.absolutePath}")
            println("Archive Size: ${extracted.rawZipBytes.size} bytes (${extracted.fileCount} files)")
        } catch (t: Throwable) {
            System.err.println("Failed to pack plugin ZIP: ${t.message ?: t::class.java.simpleName}")
            exitProcess(1)
        }
    }
}
