package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.ManifestCustomSearchTab
import com.amplayer.navidrome.core.pluginruntime.pkg.ManifestLibrarySection
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginBundleDigest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginEndpointListSpec
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.net.URI
import java.util.Base64
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class PluginInspectionAudit(
    val preview: PluginPreviewInfo,
    val extensionSpecErrors: List<String> = emptyList(),
    val consoleLogs: List<String> = emptyList(),
)

/**
 * Unified sandbox inspector for both single-file `.js` scripts and multi-file `.zip`/`.wlxplugin`
 * packages (`schemaVersion = 1`), covering primary MusicFree sources and LX Music v2.0+ enhancers.
 */
internal class PluginInspector(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits,
    private val hostVersionProvider: () -> String,
    private val languageProvider: () -> String,
    private val json: Json,
) {
    suspend fun inspectScriptWithAudit(
        sourceCode: String,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginInspectionAudit {
        val trimmedCode = sourceCode.trim()
        require(trimmedCode.isNotEmpty()) { "Plugin source code is empty" }
        val sha256 = PluginPayloadCodec.sha256Hex(trimmedCode)
        val lxHeader = LxEnhancerAdapter.parseHeader(trimmedCode)
        val activeLanguage = languageProvider()

        val evalResult = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "inspect_${sha256.take(10)}",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = trimmedCode,
                language = activeLanguage,
                lxScriptInfoJson = encodeLxScriptMetaJson(
                    name = lxHeader.name.orEmpty(),
                    description = lxHeader.description.orEmpty(),
                    version = lxHeader.version.orEmpty(),
                    author = lxHeader.author.orEmpty(),
                    homepage = lxHeader.homepage.orEmpty(),
                ),
                limits = limits,
                codeSha256 = PluginBundleDigest.compute(trimmedCode, null, emptyMap()),
            ),
        )
        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            throw PluginScriptException(
                message = evalResult.errorMessage ?: "Failed to inspect plugin script",
                errorCode = evalResult.errorCode,
                consoleLogs = evalResult.consoleLogs,
            )
        }

        val root = json.parseToJsonElement(evalResult.resultJson).jsonObject
        val format = root.str("format") ?: "MUSICFREE"
        val extractedDomains = extractDeclaredDomains(trimmedCode, root)

        if (format == "LX_ENHANCER") {
            val name = lxHeader.name?.takeIf { it.isNotBlank() } ?: "LX Enhancer (${sha256.take(6)})"
            val pluginId = PluginPayloadCodec.buildDeterministicPluginId(prefix = "lx", rawName = name)
            val inited = root["lxInited"] as? JsonObject
            val minHostVersion = (inited?.str("minHostVersion") ?: inited?.str("minAppVersion") ?: lxHeader.minHostVersion)
                ?.trim()?.takeIf { it.isNotEmpty() }
            if (enforceMinHostVersion) {
                assertHostVersionCompatible(minHostVersion, activeLanguage)
            }
            return buildLxAudit(
                pluginId = pluginId,
                name = name,
                author = lxHeader.author,
                version = lxHeader.version,
                description = lxHeader.description,
                previewSrcUrl = srcUrl?.takeIf { it.isNotBlank() },
                lxInfoSrcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: lxHeader.homepage,
                minHostVersion = minHostVersion,
                sourceCode = trimmedCode,
                sha256 = sha256,
                extractedDomains = extractedDomains,
                root = root,
                inited = inited,
                requestPolicy = parseRequestPolicy(inited?.get("requestPolicy") as? JsonObject),
                networkPolicy = parseNetworkPolicy(inited?.get("networkPolicy") as? JsonObject),
                rawHeaderRules = parseRawRequestHeaders(inited?.get("requestHeaders") as? JsonArray),
                authSpec = PluginAuthSpec(),
                defaultAudioByteCachePolicy = resolveAudioByteCachePolicy(null, inited?.str("audioByteCachePolicy")),
                defaultUrlCachePolicy = resolveUrlCachePolicy(null, inited?.str("cacheControl")),
                existingPluginIds = existingPluginIds,
                activeLanguage = activeLanguage,
                consoleLogs = evalResult.consoleLogs,
            )
        }

        val platformName = root.str("platform")?.takeIf { it.isNotBlank() }
            ?: throw PluginScriptException(
                message = "Plugin script must export a non-empty 'platform' name",
                consoleLogs = evalResult.consoleLogs,
            )
        val displayName = root.str("displayName")?.takeIf { it.isNotBlank() } ?: platformName
        val minHostVersion = root.str("minHostVersion")?.trim()?.takeIf { it.isNotEmpty() }
        if (enforceMinHostVersion) {
            assertHostVersionCompatible(minHostVersion, activeLanguage)
        }
        val pluginId = PluginPayloadCodec.buildDeterministicPluginId(prefix = "mf", rawName = platformName)
        val methods = parseExportedMethods(root)
        val searchTypes = parseSearchTypes(manifestTypes = null, root = root, methods = methods)
        val authSpec = parseAuthSpec(root, methods)
        val requestPolicy = parseRequestPolicy(root["requestPolicy"] as? JsonObject)
        val scrobblePolicyParsed = PluginScrobblePolicyParser.parseFromJs(root["scrobblePolicy"] as? JsonObject)
        val networkPolicy = parseNetworkPolicy(root["networkPolicy"] as? JsonObject)
        val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
            rawRules = parseRawRequestHeaders(root["requestHeaders"] as? JsonArray),
            declaredDomains = extractedDomains,
            networkPolicy = networkPolicy,
            language = activeLanguage,
        )
        val defaultAudioByteCachePolicy = resolveAudioByteCachePolicy(null, root.str("audioByteCachePolicy"))
        val defaultUrlCachePolicy = resolveUrlCachePolicy(null, root.str("cacheControl"))
        val parsedExtensions = parseExtensionSpecs(
            rawLibrarySections = parseRawLibrarySections(root["librarySections"] as? JsonArray),
            rawHiddenCategories = root.strList("hiddenLibraryCategories"),
            rawCustomSearchTabs = parseRawCustomSearchTabs(root["customSearchTypes"] as? JsonArray),
        )
        val capabilities = PluginHookRegistry.synthesizePrimaryCapabilities(
            methods = methods,
            searchTypes = searchTypes,
            authSpec = authSpec,
            requestPolicy = requestPolicy,
            defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
            hasDeclarativeLibrarySections = parsedExtensions.librarySections.isNotEmpty(),
        )
        val warnings = buildPrimaryWarnings(
            methods = methods,
            headerWarnings = validatedRequestHeaders.warnings,
            extensionWarnings = parsedExtensions.warnings,
            language = activeLanguage,
        )

        return PluginInspectionAudit(
            preview = PluginPreviewInfo(
                pluginId = pluginId,
                name = displayName,
                author = root.str("author"),
                version = root.str("version"),
                description = root.str("description"),
                srcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: root.str("srcUrl"),
                kind = PluginKind.PRIMARY,
                capabilities = capabilities,
                supportedSearchTypes = searchTypes.toImmutableSet(),
                declaredDomains = extractedDomains.toImmutableList(),
                authSpec = authSpec,
                requestPolicy = requestPolicy, scrobblePolicy = scrobblePolicyParsed.policy,
                defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
                defaultUrlCachePolicy = defaultUrlCachePolicy,
                networkPolicy = networkPolicy,
                requestHeaders = validatedRequestHeaders.rules,
                minHostVersion = minHostVersion,
                sourceCode = trimmedCode,
                sha256Digest = sha256,
                warnings = warnings,
                replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
                librarySections = parsedExtensions.librarySections.toImmutableList(),
                hiddenLibraryCategories = parsedExtensions.hiddenLibraryCategories.toImmutableList(),
                customSearchTabs = parsedExtensions.customSearchTabs.toImmutableList(),
                supportsMultiInstance = root.bool("supportsMultiInstance") ?: false,
            ),
            extensionSpecErrors = parsedExtensions.errors + scrobblePolicyParsed.errors,
            consoleLogs = evalResult.consoleLogs,
        )
    }

    suspend fun inspectPackageWithAudit(
        pkg: ExtractedPluginPackage,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginInspectionAudit {
        val manifest = pkg.manifest
        val entryCode = pkg.modules[pkg.entryModulePath]?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw PluginScriptException("Package entry module '${pkg.entryModulePath}' is missing or empty")
        val sha256 = PluginPayloadCodec.sha256BytesHex(pkg.rawZipBytes)
        val activeLanguage = languageProvider()
        val effectiveHomepage = srcUrl?.takeIf { it.isNotBlank() } ?: manifest.srcUrl.orEmpty()

        val evalResult = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "inspect_${sha256.take(10)}",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = entryCode,
                language = activeLanguage,
                entryModulePath = pkg.entryModulePath,
                packageModules = pkg.modules,
                packageLocalesJson = PluginPayloadCodec.encodeLocalesJson(pkg.locales),
                lxScriptInfoJson = encodeLxScriptMetaJson(
                    name = manifest.name,
                    description = manifest.description.orEmpty(),
                    version = manifest.version.orEmpty(),
                    author = manifest.author.orEmpty(),
                    homepage = effectiveHomepage,
                ),
                limits = limits,
                codeSha256 = sha256,
            ),
        )
        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            throw PluginScriptException(
                message = evalResult.errorMessage ?: "Failed to inspect modular plugin package",
                errorCode = evalResult.errorCode,
                consoleLogs = evalResult.consoleLogs,
            )
        }

        val root = json.parseToJsonElement(evalResult.resultJson).jsonObject
        val jsFormat = root.str("format") ?: "MUSICFREE"
        val resolvedKind = if (manifest.resolvedKind() == PluginKind.LX_ENHANCER || jsFormat == "LX_ENHANCER") {
            PluginKind.LX_ENHANCER
        } else {
            PluginKind.PRIMARY
        }
        val prefix = if (resolvedKind == PluginKind.LX_ENHANCER) "lx" else "mf"
        val pluginId = manifest.normalizedId
            ?: PluginPayloadCodec.buildDeterministicPluginId(prefix = prefix, rawName = manifest.name)
        val extractedDomains = extractDeclaredDomainsFromPackage(pkg, root)
        val tr: (String?) -> String? = { raw ->
            PluginPayloadCodec.translateWithLocales(raw, pkg.locales, activeLanguage)
        }
        val localizedManifestName = tr(manifest.name)?.takeIf { it.isNotBlank() } ?: manifest.name.trim()
        val iconBase64 = pkg.iconBytes?.let { Base64.getEncoder().encodeToString(it) }
        val packageBytesBase64 = Base64.getEncoder().encodeToString(pkg.rawZipBytes)

        if (resolvedKind == PluginKind.LX_ENHANCER) {
            val inited = root["lxInited"] as? JsonObject
            val minHostVersion = manifest.effectiveMinHostVersion
                ?: inited?.str("minHostVersion")?.trim()?.takeIf { it.isNotEmpty() }
                ?: inited?.str("minAppVersion")?.trim()?.takeIf { it.isNotEmpty() }
            if (enforceMinHostVersion) {
                assertHostVersionCompatible(minHostVersion, activeLanguage)
            }
            val lxUserVariables = manifest.userVariables
                ?.mapNotNull { it.toDomain(tr) }
                ?.toImmutableList()
                ?: persistentListOf()
            val effectiveSrcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: manifest.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            return buildLxAudit(
                pluginId = pluginId,
                name = localizedManifestName,
                author = manifest.author?.trim()?.takeIf { it.isNotEmpty() },
                version = manifest.version?.trim()?.takeIf { it.isNotEmpty() },
                description = tr(manifest.description)?.takeIf { it.isNotBlank() },
                previewSrcUrl = effectiveSrcUrl,
                lxInfoSrcUrl = effectiveSrcUrl,
                minHostVersion = minHostVersion,
                sourceCode = entryCode,
                sha256 = sha256,
                extractedDomains = extractedDomains,
                root = root,
                inited = inited,
                requestPolicy = manifest.requestPolicy?.toDomain() ?: parseRequestPolicy(inited?.get("requestPolicy") as? JsonObject),
                networkPolicy = manifest.networkPolicy?.toDomain() ?: parseNetworkPolicy(inited?.get("networkPolicy") as? JsonObject),
                rawHeaderRules = manifest.requestHeaders?.map { it.toDomain() }
                    ?: parseRawRequestHeaders(inited?.get("requestHeaders") as? JsonArray),
                authSpec = PluginAuthSpec(userVariables = lxUserVariables),
                defaultAudioByteCachePolicy = resolveAudioByteCachePolicy(manifest.audioByteCachePolicy, inited?.str("audioByteCachePolicy")),
                defaultUrlCachePolicy = resolveUrlCachePolicy(manifest.cacheControl, inited?.str("cacheControl")),
                existingPluginIds = existingPluginIds,
                packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                iconBase64 = iconBase64,
                packageFileCount = pkg.fileCount,
                packageBytesBase64 = packageBytesBase64,
                activeLanguage = activeLanguage,
                consoleLogs = evalResult.consoleLogs,
            )
        }

        val minHostVersion = manifest.effectiveMinHostVersion
            ?: root.str("minHostVersion")?.trim()?.takeIf { it.isNotEmpty() }
        if (enforceMinHostVersion) {
            assertHostVersionCompatible(minHostVersion, activeLanguage)
        }
        val methods = parseExportedMethods(root)
        val searchTypes = parseSearchTypes(manifest.supportedSearchType, root, methods)

        val jsAuthSpec = parseAuthSpec(root, methods)
        val mergedUserVars = manifest.userVariables
            ?.mapNotNull { it.toDomain(tr) }
            ?.toImmutableList()
            ?: jsAuthSpec.userVariables
        val mergedWebAuth = manifest.webAuth?.toDomain(tr) ?: jsAuthSpec.webAuth
        val hasJsQrHandlers = root["qrAuth"] is JsonObject
        val mergedQrAuth = if (hasJsQrHandlers) {
            manifest.qrAuth?.toDomain(tr) ?: jsAuthSpec.qrAuth
        } else {
            null
        }
        val authSpec = PluginAuthSpec(
            userVariables = mergedUserVars,
            webAuth = mergedWebAuth,
            qrAuth = mergedQrAuth,
            supportsAuthStatus = PluginHookRegistry.GET_AUTH_STATUS in methods,
            supportsLogout = PluginHookRegistry.LOGOUT in methods,
        )

        val requestPolicy = manifest.requestPolicy?.toDomain()
            ?: parseRequestPolicy(root["requestPolicy"] as? JsonObject)
        val scrobblePolicyParsed = PluginScrobblePolicyParser.parseFromManifestOrJs(manifest.scrobblePolicy, root["scrobblePolicy"] as? JsonObject)
        val networkPolicy = manifest.networkPolicy?.toDomain()
            ?: parseNetworkPolicy(root["networkPolicy"] as? JsonObject)
        val rawHeaderRules = manifest.requestHeaders?.map { it.toDomain() }
            ?: parseRawRequestHeaders(root["requestHeaders"] as? JsonArray)
        val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
            rawRules = rawHeaderRules,
            declaredDomains = extractedDomains,
            networkPolicy = networkPolicy,
            language = activeLanguage,
        )
        val defaultAudioByteCachePolicy = resolveAudioByteCachePolicy(manifest.audioByteCachePolicy, root.str("audioByteCachePolicy"))
        val defaultUrlCachePolicy = resolveUrlCachePolicy(manifest.cacheControl, root.str("cacheControl"))

        val parsedExtensions = parseExtensionSpecs(
            rawLibrarySections = manifest.librarySections
                ?: parseRawLibrarySections(root["librarySections"] as? JsonArray),
            rawHiddenCategories = manifest.hiddenLibraryCategories
                ?: root.strList("hiddenLibraryCategories"),
            rawCustomSearchTabs = manifest.effectiveCustomSearchTabs
                ?: parseRawCustomSearchTabs(root["customSearchTypes"] as? JsonArray),
            translate = tr,
        )
        val capabilities = PluginHookRegistry.synthesizePrimaryCapabilities(
            methods = methods,
            searchTypes = searchTypes,
            authSpec = authSpec,
            requestPolicy = requestPolicy,
            defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
            hasDeclarativeLibrarySections = parsedExtensions.librarySections.isNotEmpty(),
        )
        val extraQrWarning = if (manifest.qrAuth != null && !hasJsQrHandlers) {
            if (activeLanguage.startsWith("zh", ignoreCase = true)) {
                "plugin.json 声明了 qrAuth，但入口模块未导出 qrAuth.createQr / pollQr"
            } else {
                "plugin.json declares qrAuth, but the entry module does not export qrAuth.createQr / pollQr"
            }
        } else {
            null
        }
        val warnings = buildPrimaryWarnings(
            methods = methods,
            headerWarnings = validatedRequestHeaders.warnings,
            extensionWarnings = parsedExtensions.warnings,
            extraWarning = extraQrWarning,
            language = activeLanguage,
        )

        return PluginInspectionAudit(
            preview = PluginPreviewInfo(
                pluginId = pluginId,
                name = localizedManifestName,
                author = manifest.author?.trim()?.takeIf { it.isNotEmpty() } ?: root.str("author"),
                version = manifest.version?.trim()?.takeIf { it.isNotEmpty() } ?: root.str("version"),
                description = tr(manifest.description)?.takeIf { it.isNotBlank() } ?: root.str("description"),
                srcUrl = srcUrl?.takeIf { it.isNotBlank() }
                    ?: manifest.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: root.str("srcUrl"),
                kind = PluginKind.PRIMARY,
                capabilities = capabilities,
                supportedSearchTypes = searchTypes.toImmutableSet(),
                declaredDomains = extractedDomains.toImmutableList(),
                authSpec = authSpec,
                requestPolicy = requestPolicy, scrobblePolicy = scrobblePolicyParsed.policy,
                defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
                defaultUrlCachePolicy = defaultUrlCachePolicy,
                networkPolicy = networkPolicy,
                requestHeaders = validatedRequestHeaders.rules,
                minHostVersion = minHostVersion,
                sourceCode = entryCode,
                sha256Digest = sha256,
                warnings = warnings,
                replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
                packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                iconBase64 = iconBase64,
                packageFileCount = pkg.fileCount,
                packageBytesBase64 = packageBytesBase64,
                librarySections = parsedExtensions.librarySections.toImmutableList(),
                hiddenLibraryCategories = parsedExtensions.hiddenLibraryCategories.toImmutableList(),
                customSearchTabs = parsedExtensions.customSearchTabs.toImmutableList(),
                supportsMultiInstance = manifest.supportsMultiInstance || (root.bool("supportsMultiInstance") == true),
            ),
            extensionSpecErrors = parsedExtensions.errors + scrobblePolicyParsed.errors,
            consoleLogs = evalResult.consoleLogs,
        )
    }

    /**
     * Re-resolves localized metadata fields for an already-installed `ZIP_PACKAGE` directly from
     * its persisted `plugin.json` + `locales/<lang>.json` without running JS or reinstalling.
     * Returns `null` when any localized field is sourced from the JS entry module rather than
     * `plugin.json`, signaling the caller to fall back to sandbox re-inspection.
     */
    fun relocalizePackageMetadata(
        current: InstalledPlugin,
        manifest: PluginPackageManifest,
        locales: Map<String, Map<String, String>>,
    ): InstalledPlugin? {
        val hasJsDefinedLocalizedFields =
            (manifest.description == null && current.description != null) ||
                (manifest.userVariables == null && current.authSpec.userVariables.isNotEmpty()) ||
                (manifest.webAuth == null && current.authSpec.webAuth != null) ||
                (manifest.qrAuth == null && current.authSpec.qrAuth != null) ||
                (manifest.librarySections == null && current.librarySections.isNotEmpty()) ||
                (manifest.effectiveCustomSearchTabs == null && current.customSearchTabs.isNotEmpty())
        if (hasJsDefinedLocalizedFields) return null

        val activeLanguage = languageProvider()
        val tr: (String?) -> String? = { raw ->
            PluginPayloadCodec.translateWithLocales(raw, locales, activeLanguage)
        }
        val localizedName = tr(manifest.name)?.takeIf { it.isNotBlank() } ?: manifest.name.trim()
        val localizedDescription = tr(manifest.description)?.takeIf { it.isNotBlank() }
        val localizedUserVars = manifest.userVariables
            ?.mapNotNull { it.toDomain(tr) }
            ?.toImmutableList()
            ?: current.authSpec.userVariables
        val localizedWebAuth = if (current.authSpec.webAuth != null) {
            manifest.webAuth?.toDomain(tr) ?: current.authSpec.webAuth
        } else {
            null
        }
        val localizedQrAuth = if (current.authSpec.qrAuth != null) {
            manifest.qrAuth?.toDomain(tr) ?: current.authSpec.qrAuth
        } else {
            null
        }
        val parsedExtensions = parseExtensionSpecs(
            rawLibrarySections = manifest.librarySections.orEmpty(),
            rawHiddenCategories = manifest.hiddenLibraryCategories ?: current.hiddenLibraryCategories,
            rawCustomSearchTabs = manifest.effectiveCustomSearchTabs.orEmpty(),
            translate = tr,
        )
        return current.copy(
            name = localizedName,
            description = localizedDescription,
            authSpec = current.authSpec.copy(
                userVariables = localizedUserVars,
                webAuth = localizedWebAuth,
                qrAuth = localizedQrAuth,
            ),
            librarySections = if (manifest.librarySections != null) {
                parsedExtensions.librarySections.toImmutableList()
            } else {
                current.librarySections
            },
            customSearchTabs = if (manifest.effectiveCustomSearchTabs != null) {
                parsedExtensions.customSearchTabs.toImmutableList()
            } else {
                current.customSearchTabs
            },
            lxEnhancerInfo = current.lxEnhancerInfo?.copy(
                name = localizedName,
                description = localizedDescription,
            ),
        )
    }

    private fun buildLxAudit(
        pluginId: String,
        name: String,
        author: String?,
        version: String?,
        description: String?,
        previewSrcUrl: String?,
        lxInfoSrcUrl: String?,
        minHostVersion: String?,
        sourceCode: String,
        sha256: String,
        extractedDomains: List<String>,
        root: JsonObject,
        inited: JsonObject?,
        requestPolicy: PluginRequestPolicy,
        networkPolicy: PluginNetworkPolicy,
        rawHeaderRules: List<PluginRequestHeaderRule>,
        authSpec: PluginAuthSpec,
        defaultAudioByteCachePolicy: StreamCachePolicy,
        defaultUrlCachePolicy: StreamCachePolicy,
        existingPluginIds: Set<String>,
        packageFormat: PluginPackageFormat = PluginPackageFormat.SINGLE_JS,
        iconBase64: String? = null,
        packageFileCount: Int = 1,
        packageBytesBase64: String? = null,
        activeLanguage: String = "en",
        consoleLogs: List<String>,
    ): PluginInspectionAudit {
        val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
            rawRules = rawHeaderRules,
            declaredDomains = extractedDomains,
            networkPolicy = networkPolicy,
            language = activeLanguage,
        )
        val (sourceKeys, qualitiesMap) = parseLxSourcesAndQualities(inited?.get("sources") as? JsonObject)
        val lxInfo = PluginLxEnhancerInfo(
            pluginId = pluginId,
            name = name,
            version = version,
            author = author,
            description = description,
            srcUrl = lxInfoSrcUrl,
            supportedSourceKeys = sourceKeys.toImmutableSet(),
            supportedQualitiesBySource = qualitiesMap.toImmutableMap(),
            enabled = true,
        )
        val isZh = activeLanguage.startsWith("zh", ignoreCase = true)
        val warnings = buildList {
            if (root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull != true) {
                add(
                    if (isZh) {
                        "脚本未注册 lx.on(EVENT_NAMES.request) 处理函数"
                    } else {
                        "Script did not register an lx.on(EVENT_NAMES.request) handler"
                    },
                )
            }
            addAll(validatedRequestHeaders.warnings)
        }.toImmutableList()

        return PluginInspectionAudit(
            preview = PluginPreviewInfo(
                pluginId = pluginId,
                name = name,
                author = author,
                version = version,
                description = description,
                srcUrl = previewSrcUrl,
                kind = PluginKind.LX_ENHANCER,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsSearch = false,
                    supportsHomeFeed = false,
                    supportsDownload = false,
                    supportsPreload = false,
                    supportsUserAuth = authSpec.hasAnyAuthMethod,
                ),
                declaredDomains = extractedDomains.toImmutableList(),
                authSpec = authSpec,
                lxEnhancerInfo = lxInfo,
                sourceCode = sourceCode,
                sha256Digest = sha256,
                warnings = warnings,
                replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
                requestPolicy = requestPolicy,
                defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
                defaultUrlCachePolicy = defaultUrlCachePolicy,
                networkPolicy = networkPolicy,
                requestHeaders = validatedRequestHeaders.rules,
                minHostVersion = minHostVersion,
                packageFormat = packageFormat,
                iconBase64 = iconBase64,
                packageFileCount = packageFileCount,
                packageBytesBase64 = packageBytesBase64,
            ),
            consoleLogs = consoleLogs,
        )
    }

    private fun parseLxSourcesAndQualities(
        sourcesObj: JsonObject?,
    ): Pair<Set<String>, Map<String, ImmutableList<AudioQualityTier>>> {
        val sourceKeys = LinkedHashSet<String>()
        val qualitiesMap = LinkedHashMap<String, ImmutableList<AudioQualityTier>>()
        if (sourcesObj != null) {
            for ((key, value) in sourcesObj) {
                val normKey = key.trim().lowercase(Locale.ROOT)
                if (normKey.isEmpty()) continue
                sourceKeys.add(normKey)
                val obj = value as? JsonObject
                val rawQuals = (obj?.get("qualitys") as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    .orEmpty()
                val tiers = rawQuals.mapNotNull { AudioQualityTier.fromWireKey(it) }.distinct()
                qualitiesMap[normKey] = tiers.toImmutableList()
            }
        }
        return sourceKeys to qualitiesMap
    }

    private fun encodeLxScriptMetaJson(
        name: String, description: String, version: String, author: String, homepage: String,
    ): String = json.encodeToString(
        buildJsonObject {
            put("name", JsonPrimitive(name)); put("description", JsonPrimitive(description))
            put("version", JsonPrimitive(version)); put("author", JsonPrimitive(author)); put("homepage", JsonPrimitive(homepage))
        },
    )

    private fun parseExportedMethods(root: JsonObject): Set<String> =
        (root["methods"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet().orEmpty()

    private fun parseSearchTypes(
        manifestTypes: List<String>?,
        root: JsonObject,
        methods: Set<String>,
    ): Set<PluginSearchType> = (
        manifestTypes?.mapNotNull { PluginSearchType.fromMusicFreeKey(it) }
            ?: (root["supportedSearchType"] as? JsonArray)
                ?.mapNotNull { PluginSearchType.fromMusicFreeKey(it.jsonPrimitive.contentOrNull) }
        )
        .orEmpty()
        .toSet()
        .ifEmpty {
            if (PluginHookRegistry.SEARCH in methods) setOf(PluginSearchType.SONG) else emptySet()
        }

    private fun buildPrimaryWarnings(
        methods: Set<String>,
        headerWarnings: List<String>,
        extensionWarnings: List<String>,
        extraWarning: String? = null,
        language: String = "en",
    ): ImmutableList<String> = buildList {
        val isZh = language.startsWith("zh", ignoreCase = true)
        if (PluginHookRegistry.GET_MEDIA_SOURCE !in methods) {
            add(
                if (isZh) {
                    "脚本未导出 getMediaSource，仅支持浏览或需配合 LX 增强器"
                } else {
                    "Script does not export getMediaSource; browsing only or requires an LX enhancer"
                },
            )
        }
        if (PluginHookRegistry.SEARCH !in methods) {
            add(if (isZh) "脚本未导出 search 方法" else "Script does not export a search method")
        }
        if (extraWarning != null) add(extraWarning)
        addAll(headerWarnings)
        addAll(extensionWarnings)
    }.toImmutableList()

    private fun assertHostVersionCompatible(minHostVersion: String?, language: String) {
        if (minHostVersion.isNullOrBlank()) return
        val currentHost = hostVersionProvider()
        if (!PluginHostVersionComparator.isHostCompatible(minHostVersion, currentHost)) {
            val message = if (language.startsWith("zh", ignoreCase = true)) {
                "该插件要求 WeiloX v$minHostVersion 及以上版本（当前宿主 v$currentHost），请先升级 WeiloX 后再安装。"
            } else {
                "This plugin requires WeiloX v$minHostVersion or newer (current host: v$currentHost). Please update WeiloX first."
            }
            throw PluginSourceException(code = PluginErrorCode.UNSUPPORTED, message = message)
        }
    }

    private fun parseAuthSpec(root: JsonObject, methods: Set<String>): PluginAuthSpec {
        val userVars = (root["userVariables"] as? JsonArray)?.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val key = o.str("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: key
            val rawSecret = o.bool("secret") ?: false
            val parsedType = PluginVariableType.fromWireKey(o.str("type"))
            val effectiveSecret = rawSecret || parsedType == PluginVariableType.PASSWORD
            val resolvedType = when {
                effectiveSecret -> PluginVariableType.PASSWORD
                parsedType != null -> parsedType
                else -> PluginVariableType.TEXT
            }
            val options = (o["options"] as? JsonArray)?.mapNotNull { optElem ->
                val optObj = optElem as? JsonObject ?: return@mapNotNull null
                val optVal = optObj.str("value") ?: return@mapNotNull null
                val optLabel = optObj.str("label")?.takeIf { it.isNotBlank() }
                    ?: optVal.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                PluginVariableOption(value = optVal, label = optLabel)
            }.orEmpty()
            val safeHelpUrl = o.str("helpUrl")?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) && it.length > 8 }
            val endpointSpec = (o["endpointListSpec"] as? JsonObject)?.let { s ->
                PluginEndpointListSpec(
                    maxEndpoints = s.int("maxEndpoints") ?: PluginEndpointListSpec.DEFAULT_MAX_ENDPOINTS,
                    allowInsecureHttp = s.bool("allowInsecureHttp") ?: true,
                    supportsTofuPinning = s.bool("supportsTofuPinning") ?: true,
                    defaultRouteMode = s.str("defaultRouteMode") ?: "AUTO",
                    defaultUrlPlaceholder = s.str("defaultUrlPlaceholder"),
                )
            }
            PluginUserVariableSpec(
                key = key, name = name, hint = o.str("hint"), secret = effectiveSecret,
                type = resolvedType, options = options, helpUrl = safeHelpUrl, endpointListSpec = endpointSpec,
            )
        }.orEmpty().toImmutableList()

        val webAuth = (root["webAuth"] as? JsonObject)?.let { w ->
            val loginUrl = w.str("loginUrl")?.takeIf { it.isNotBlank() } ?: return@let null
            PluginWebAuthSpec(
                loginUrl = loginUrl,
                userAgent = w.str("userAgent"),
                cookieDomains = w.strList("cookieDomains").toImmutableList(),
                requiredCookies = w.strList("requiredCookies").toImmutableList(),
                captureCookies = w.strList("captureCookies").toImmutableList(),
                targetCookieVariable = w.str("targetCookieVariable"),
                hint = w.str("hint"),
                successUrlPatterns = w.strList("successUrlPatterns").toImmutableList(),
                autoCapture = w.bool("autoCapture") ?: true,
            )
        }

        val qrAuth = (root["qrAuth"] as? JsonObject)?.let { q ->
            val interval = (q.long("pollIntervalMs") ?: PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS)
                .coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS)
            PluginQrAuthSpec(
                pollIntervalMs = interval,
                hint = q.str("hint"),
            )
        }

        return PluginAuthSpec(
            userVariables = userVars,
            webAuth = webAuth,
            qrAuth = qrAuth,
            supportsAuthStatus = PluginHookRegistry.GET_AUTH_STATUS in methods,
            supportsLogout = PluginHookRegistry.LOGOUT in methods,
        )
    }

    private fun parseRequestPolicy(obj: JsonObject?): PluginRequestPolicy {
        if (obj == null) return PluginRequestPolicy.DEFAULT
        return PluginRequestPolicy.createClamped(
            maxConcurrentRequests = obj.int("maxConcurrentRequests"), minRequestIntervalMs = obj.long("minRequestIntervalMs"),
            respectRetryAfter = obj.bool("respectRetryAfter"), allowPreload = obj.bool("allowPreload"),
            allowDownload = obj.bool("allowDownload"), maxPlaylistBatchSize = obj.int("maxPlaylistBatchSize"),
        )
    }

    private fun resolveAudioByteCachePolicy(manifestValue: String?, jsValue: String?): StreamCachePolicy =
        StreamCachePolicy.fromWireKey(manifestValue) ?: StreamCachePolicy.fromWireKey(jsValue) ?: StreamCachePolicy.ALLOW

    private fun resolveUrlCachePolicy(manifestValue: String?, jsValue: String?): StreamCachePolicy =
        StreamCachePolicy.fromWireKey(manifestValue) ?: StreamCachePolicy.fromWireKey(jsValue) ?: StreamCachePolicy.NO_STORE

    private fun parseNetworkPolicy(obj: JsonObject?): PluginNetworkPolicy {
        if (obj == null) return PluginNetworkPolicy.UNRESTRICTED
        return PluginNetworkPolicy(
            allowedHosts = obj.strList("allowedHosts"),
            allowPrivateNetwork = obj.bool("allowPrivateNetwork") ?: false,
            deriveHostsFromEndpointVariables = obj.bool("deriveHostsFromEndpointVariables") ?: false,
        ).normalized()
    }

    private fun parseRawRequestHeaders(array: JsonArray?): List<PluginRequestHeaderRule> {
        if (array == null || array.isEmpty()) return emptyList()
        return array.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            PluginRequestHeaderRule(
                hosts = obj.strList("hosts"),
                kinds = obj.strList("kinds").mapNotNull { PluginRequestHeaderKind.fromWireKey(it) }.toSet(),
                headers = PluginPayloadCodec.parseStringMap(obj["headers"] as? JsonObject),
            )
        }
    }

    private fun extractDeclaredDomains(sourceCode: String, inspectRoot: JsonObject): List<String> {
        val domains = LinkedHashSet<String>()
        collectWebAuthDomains(inspectRoot["webAuth"] as? JsonObject, domains)
        URL_REGEX.findAll(sourceCode).forEach { match ->
            extractHost(match.value)?.let { host ->
                if (domains.size < MAX_DECLARED_DOMAINS) domains.add(host)
            }
        }
        return domains.toList()
    }

    private fun extractDeclaredDomainsFromPackage(
        pkg: ExtractedPluginPackage,
        inspectRoot: JsonObject,
    ): List<String> {
        val domains = LinkedHashSet<String>()
        pkg.manifest.webAuth?.let { web ->
            web.cookieDomains.forEach { raw ->
                val normalized = extractHost(raw)
                    ?: raw.trim().substringAfter("://").substringBefore('/').substringBefore(':').trimStart('.').lowercase(Locale.ROOT)
                if (normalized.isNotEmpty()) domains.add(normalized)
            }
            extractHost(web.loginUrl)?.let(domains::add)
        }
        collectWebAuthDomains(inspectRoot["webAuth"] as? JsonObject, domains)
        for ((path, content) in pkg.modules) {
            if (path == PluginPackageManifest.MANIFEST_FILE_NAME || path.startsWith("locales/")) continue
            URL_REGEX.findAll(content).forEach { match ->
                extractHost(match.value)?.let { host ->
                    if (domains.size < MAX_DECLARED_DOMAINS) domains.add(host)
                }
            }
        }
        return domains.toList()
    }

    private fun collectWebAuthDomains(webObj: JsonObject?, dst: MutableSet<String>) {
        if (webObj == null) return
        webObj.strList("cookieDomains").forEach { raw ->
            val normalized = extractHost(raw)
                ?: raw.trim().substringAfter("://").substringBefore('/').substringBefore(':').trimStart('.').lowercase(Locale.ROOT)
            if (normalized.isNotEmpty()) dst.add(normalized)
        }
        webObj.str("loginUrl")?.let { extractHost(it)?.let(dst::add) }
    }

    private fun extractHost(url: String): String? = runCatching {
        URI(url.trim()).host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() && it.contains('.') }
    }.getOrNull()

    internal data class ParsedExtensionSpecs(
        val librarySections: List<PluginLibrarySectionSpec>,
        val hiddenLibraryCategories: List<String>,
        val customSearchTabs: List<PluginCustomSearchTab>,
        val warnings: List<String>,
        val errors: List<String>,
    )

    companion object {
        private const val MAX_DECLARED_DOMAINS: Int = 24
        private val URL_REGEX = Regex("""https?://[A-Za-z0-9._-]+(?::\d+)?(?:/[^\s"'`<>)]*)?""")

        fun parseRawLibrarySections(array: JsonArray?): List<ManifestLibrarySection> {
            if (array == null || array.isEmpty()) return emptyList()
            val out = ArrayList<ManifestLibrarySection>(array.size)
            for (elem in array) {
                val obj = elem as? JsonObject ?: continue
                out.add(
                    ManifestLibrarySection(
                        id = obj.str("id").orEmpty(),
                        title = obj.str("title").orEmpty(),
                        subtitle = obj.str("subtitle"),
                        icon = obj.str("icon"),
                        itemType = obj.str("itemType"),
                        requiresAuth = obj.bool("requiresAuth") ?: false,
                        showInFavorites = obj.bool("showInFavorites") ?: false,
                        supportsPlayAll = obj.bool("supportsPlayAll") ?: true,
                    ),
                )
            }
            return out
        }

        fun parseRawCustomSearchTabs(array: JsonArray?): List<ManifestCustomSearchTab> {
            if (array == null || array.isEmpty()) return emptyList()
            val out = ArrayList<ManifestCustomSearchTab>(array.size)
            for (elem in array) {
                val obj = elem as? JsonObject ?: continue
                out.add(
                    ManifestCustomSearchTab(
                        id = obj.str("id").orEmpty(),
                        title = obj.str("title").orEmpty(),
                        itemType = obj.str("itemType"),
                    ),
                )
            }
            return out
        }

        fun parseExtensionSpecs(
            rawLibrarySections: List<ManifestLibrarySection>,
            rawHiddenCategories: List<String>,
            rawCustomSearchTabs: List<ManifestCustomSearchTab>,
            translate: (String?) -> String? = { it },
        ): ParsedExtensionSpecs {
            val warnings = ArrayList<String>()
            val errors = ArrayList<String>()

            val validSections = ArrayList<PluginLibrarySectionSpec>()
            val seenSectionIds = HashSet<String>()
            if (rawLibrarySections.size > PluginLibrarySectionSpec.MAX_SECTIONS_PER_PLUGIN) {
                val msg = "librarySections count (${rawLibrarySections.size}) exceeds maximum of " +
                    "${PluginLibrarySectionSpec.MAX_SECTIONS_PER_PLUGIN}"
                errors.add(msg)
                warnings.add(msg)
            }
            for ((index, raw) in rawLibrarySections.withIndex()) {
                val cleanId = raw.id.trim()
                val translatedTitle = translate(raw.title)?.trim().orEmpty().ifEmpty { raw.title.trim() }
                if (cleanId.isEmpty() || translatedTitle.isEmpty()) {
                    val msg = "librarySections[$index] must declare non-blank 'id' and 'title'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                if (!seenSectionIds.add(cleanId)) {
                    val msg = "librarySections[$index] has duplicate id '$cleanId'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                val rawItemType = raw.itemType?.trim()?.takeIf { it.isNotEmpty() }
                val parsedItemType = if (rawItemType == null) {
                    PluginItemType.SONG
                } else {
                    PluginItemType.fromWireValue(rawItemType)
                }
                if (parsedItemType == null) {
                    val msg = "librarySections[$index] ('$cleanId') has unknown itemType '$rawItemType'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                val rawIcon = raw.icon?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                val normalizedIcon = PluginLibrarySectionSpec.normalizeIconToken(rawIcon)
                if (rawIcon != null && rawIcon !in PluginLibrarySectionSpec.ALLOWED_ICON_TOKENS) {
                    warnings.add(
                        "librarySections[$index] ('$cleanId') uses unsupported icon '$rawIcon'; falling back to '$normalizedIcon'",
                    )
                }
                if (validSections.size < PluginLibrarySectionSpec.MAX_SECTIONS_PER_PLUGIN) {
                    val translatedSubtitle = translate(raw.subtitle)?.trim()?.takeIf { it.isNotEmpty() }
                    validSections.add(
                        PluginLibrarySectionSpec(
                            id = cleanId,
                            title = translatedTitle,
                            subtitle = translatedSubtitle,
                            icon = normalizedIcon,
                            itemType = parsedItemType,
                            requiresAuth = raw.requiresAuth,
                            showInFavorites = raw.showInFavorites,
                            supportsPlayAll = raw.supportsPlayAll,
                        ),
                    )
                }
            }

            val validHiddenCategories = ArrayList<String>()
            val seenHidden = HashSet<String>()
            for (rawCat in rawHiddenCategories) {
                val normalized = rawCat.trim().lowercase(Locale.ROOT)
                if (normalized !in PluginLibrarySectionSpec.ALLOWED_HIDDEN_LIBRARY_CATEGORIES) {
                    val msg = "hiddenLibraryCategories contains unsupported category '$rawCat'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                if (seenHidden.add(normalized)) {
                    validHiddenCategories.add(normalized)
                }
            }

            val validCustomTabs = ArrayList<PluginCustomSearchTab>()
            val seenTabIds = HashSet<String>()
            if (rawCustomSearchTabs.size > PluginCustomSearchTab.MAX_CUSTOM_SEARCH_TABS) {
                val msg = "customSearchTypes count (${rawCustomSearchTabs.size}) exceeds maximum of " +
                    "${PluginCustomSearchTab.MAX_CUSTOM_SEARCH_TABS}"
                errors.add(msg)
                warnings.add(msg)
            }
            for ((index, raw) in rawCustomSearchTabs.withIndex()) {
                val cleanId = raw.id.trim()
                val translatedTitle = translate(raw.title)?.trim().orEmpty().ifEmpty { raw.title.trim() }
                if (cleanId.isEmpty() || translatedTitle.isEmpty()) {
                    val msg = "customSearchTypes[$index] must declare non-blank 'id' and 'title'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                if (PluginCustomSearchTab.isReservedBuiltInId(cleanId)) {
                    val msg = "customSearchTypes[$index] id '$cleanId' collides with a built-in search type"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                if (!seenTabIds.add(cleanId.lowercase(Locale.ROOT))) {
                    val msg = "customSearchTypes[$index] has duplicate id '$cleanId'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                val rawItemType = raw.itemType?.trim()?.takeIf { it.isNotEmpty() }
                val parsedItemType = if (rawItemType == null) {
                    PluginItemType.SONG
                } else {
                    PluginItemType.fromWireValue(rawItemType)
                }
                if (parsedItemType == null) {
                    val msg = "customSearchTypes[$index] ('$cleanId') has unknown itemType '$rawItemType'"
                    errors.add(msg)
                    warnings.add(msg)
                    continue
                }
                if (validCustomTabs.size < PluginCustomSearchTab.MAX_CUSTOM_SEARCH_TABS) {
                    validCustomTabs.add(
                        PluginCustomSearchTab(
                            id = cleanId,
                            title = translatedTitle,
                            itemType = parsedItemType,
                        ),
                    )
                }
            }

            return ParsedExtensionSpecs(
                librarySections = validSections,
                hiddenLibraryCategories = validHiddenCategories,
                customSearchTabs = validCustomTabs,
                warnings = warnings,
                errors = errors,
            )
        }
    }
}
