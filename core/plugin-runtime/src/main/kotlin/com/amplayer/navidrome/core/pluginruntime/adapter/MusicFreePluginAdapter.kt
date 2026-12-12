package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_ID_PREFIX
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.pkg.ExtractedPluginPackage
import com.amplayer.navidrome.core.pluginruntime.pkg.ManifestCustomSearchTab
import com.amplayer.navidrome.core.pluginruntime.pkg.ManifestLibrarySection
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginCustomSearchTab
import com.amplayer.navidrome.core.source.PluginCustomSectionPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLibrarySectionSpec
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroup
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginStructuredLyricLine
import com.amplayer.navidrome.core.source.PluginStructuredLyricWord
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class PluginInspectionAudit(
    val preview: PluginPreviewInfo,
    val extensionSpecErrors: List<String> = emptyList(),
)

/**
 * Adapter executing MusicFree `IPluginDefine` CommonJS scripts inside [PluginJsEngine],
 * mapping results into WeiloX domain models while losslessly preserving all plugin-private
 * properties in `sourcePayloadJson`.
 */
class MusicFreePluginAdapter(
    private val jsEngine: PluginJsEngine,
    private val limits: PluginWatchdogLimits = PluginWatchdogLimits(),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val encryptedStorage: PluginEncryptedStorage? = null,
    private val hostVersionProvider: () -> String = { DEFAULT_HOST_VERSION },
    private val languageProvider: () -> String = { currentHostLanguageTag() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Inspects a candidate plugin script (MusicFree primary source OR LX Music v2.0+ enhancer)
     * inside the sandbox and produces a [PluginPreviewInfo] for user confirmation.
     */
    suspend fun inspectScript(
        sourceCode: String,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginPreviewInfo = inspectScriptWithAudit(
        sourceCode = sourceCode,
        srcUrl = srcUrl,
        existingPluginIds = existingPluginIds,
        enforceMinHostVersion = enforceMinHostVersion,
    ).preview

    internal suspend fun inspectScriptWithAudit(
        sourceCode: String,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginInspectionAudit {
        val trimmedCode = sourceCode.trim()
        require(trimmedCode.isNotEmpty()) { "Plugin source code is empty" }
        val sha256 = sha256Hex(trimmedCode)
        val lxHeader = LxEnhancerAdapter.parseHeader(trimmedCode)
        val activeLanguage = languageProvider()

        val evalResult = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "inspect_${sha256.take(10)}",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = trimmedCode,
                language = activeLanguage,
                lxScriptInfoJson = json.encodeToString(
                    buildJsonObject {
                        put("name", JsonPrimitive(lxHeader.name.orEmpty()))
                        put("description", JsonPrimitive(lxHeader.description.orEmpty()))
                        put("version", JsonPrimitive(lxHeader.version.orEmpty()))
                        put("author", JsonPrimitive(lxHeader.author.orEmpty()))
                        put("homepage", JsonPrimitive(lxHeader.homepage.orEmpty()))
                        put("rawScript", JsonPrimitive(trimmedCode))
                    },
                ),
                limits = limits,
            ),
        )
        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            throw PluginScriptException(
                message = evalResult.errorMessage ?: "Failed to inspect plugin script",
                errorCode = evalResult.errorCode,
            )
        }

        val root = json.parseToJsonElement(evalResult.resultJson).jsonObject
        val format = root.str("format") ?: "MUSICFREE"
        val extractedDomains = extractDeclaredDomains(trimmedCode, root)

        if (format == "LX_ENHANCER") {
            val name = lxHeader.name?.takeIf { it.isNotBlank() } ?: "LX Enhancer (${sha256.take(6)})"
            val pluginId = buildDeterministicPluginId(prefix = "lx", rawName = name)
            val inited = root["lxInited"] as? JsonObject
            val minHostVersion = (inited?.str("minHostVersion")
                ?: inited?.str("minAppVersion")
                ?: lxHeader.minHostVersion)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (enforceMinHostVersion) {
                assertHostVersionCompatible(minHostVersion, activeLanguage)
            }
            val requestPolicy = parseRequestPolicy(inited?.get("requestPolicy") as? JsonObject)
            val networkPolicy = parseNetworkPolicy(inited?.get("networkPolicy") as? JsonObject)
            val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
                rawRules = parseRawRequestHeaders(inited?.get("requestHeaders") as? JsonArray),
                declaredDomains = extractedDomains,
                networkPolicy = networkPolicy,
            )
            val sourcesObj = inited?.get("sources") as? JsonObject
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
            val lxInfo = PluginLxEnhancerInfo(
                pluginId = pluginId,
                name = name,
                version = lxHeader.version,
                author = lxHeader.author,
                description = lxHeader.description,
                srcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: lxHeader.homepage,
                supportedSourceKeys = sourceKeys.toImmutableSet(),
                supportedQualitiesBySource = qualitiesMap.toImmutableMap(),
                enabled = true,
            )
            val warnings = buildList {
                if (root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull != true) {
                    add("脚本未注册 lx.on(EVENT_NAMES.request) 处理函数")
                }
                addAll(validatedRequestHeaders.warnings)
            }.toImmutableList()

            val lxDefaultByteCachePolicy = StreamCachePolicy.fromWireKey(
                inited?.str("audioByteCachePolicy"),
            ) ?: StreamCachePolicy.ALLOW
            return PluginInspectionAudit(
                preview = PluginPreviewInfo(
                    pluginId = pluginId,
                    name = name,
                    author = lxHeader.author,
                    version = lxHeader.version,
                    description = lxHeader.description,
                    srcUrl = srcUrl?.takeIf { it.isNotBlank() },
                    kind = PluginKind.LX_ENHANCER,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsSearch = false,
                        supportsHomeFeed = false,
                        supportsDownload = false,
                        supportsPreload = false,
                    ),
                    declaredDomains = extractedDomains.toImmutableList(),
                    lxEnhancerInfo = lxInfo,
                    sourceCode = trimmedCode,
                    sha256Digest = sha256,
                    warnings = warnings,
                    replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
                    requestPolicy = requestPolicy,
                    defaultAudioByteCachePolicy = lxDefaultByteCachePolicy,
                    networkPolicy = networkPolicy,
                    requestHeaders = validatedRequestHeaders.rules,
                    minHostVersion = minHostVersion,
                ),
            )
        }

        val platformName = root.str("platform")?.takeIf { it.isNotBlank() }
            ?: throw PluginScriptException("Plugin script must export a non-empty 'platform' name")
        val minHostVersion = root.str("minHostVersion")?.trim()?.takeIf { it.isNotEmpty() }
        if (enforceMinHostVersion) {
            assertHostVersionCompatible(minHostVersion, activeLanguage)
        }
        val pluginId = buildDeterministicPluginId(prefix = "mf", rawName = platformName)
        val methods = (root["methods"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            .orEmpty()

        val searchTypes = (root["supportedSearchType"] as? JsonArray)
            ?.mapNotNull { PluginSearchType.fromMusicFreeKey(it.jsonPrimitive.contentOrNull) }
            ?.toSet()
            .orEmpty()
            .ifEmpty {
                if ("search" in methods) setOf(PluginSearchType.SONG) else emptySet()
            }

        val authSpec = parseAuthSpec(root, methods)
        val requestPolicy = parseRequestPolicy(root["requestPolicy"] as? JsonObject)
        val networkPolicy = parseNetworkPolicy(root["networkPolicy"] as? JsonObject)
        val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
            rawRules = parseRawRequestHeaders(root["requestHeaders"] as? JsonArray),
            declaredDomains = extractedDomains,
            networkPolicy = networkPolicy,
        )
        val defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(
            root.str("audioByteCachePolicy"),
        ) ?: StreamCachePolicy.ALLOW
        val parsedExtensions = parseExtensionSpecs(
            rawLibrarySections = parseRawLibrarySections(root["librarySections"] as? JsonArray),
            rawHiddenCategories = root.strList("hiddenLibraryCategories"),
            rawCustomSearchTabs = parseRawCustomSearchTabs(root["customSearchTypes"] as? JsonArray),
        )
        val supportsStream = "getMediaSource" in methods
        val supportsTopLists = "getTopLists" in methods
        val supportsRecommend = "getRecommendSheetsByTag" in methods
        val supportsDailyRecommendPlaylists = "getDailyRecommendPlaylists" in methods
        val supportsUserSubscribedPodcasts = "getUserSubscribedPodcasts" in methods
        val supportsRecommendPodcasts = "getRecommendPodcasts" in methods
        val supportsPodcasts = searchTypes.any {
            it == PluginSearchType.PODCAST || it == PluginSearchType.PODCAST_EPISODE
        } ||
            "getPodcastInfo" in methods ||
            "getPodcastEpisodes" in methods ||
            supportsUserSubscribedPodcasts ||
            supportsRecommendPodcasts
        val supportsCustomLibrarySections = "getLibrarySectionItems" in methods &&
            (parsedExtensions.librarySections.isNotEmpty() || "getLibrarySections" in methods)
        val supportsCustomHomeSections = "getHomeSections" in methods
        val baseCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsDownload = supportsStream,
            // Decoupled from ephemeral URL `cacheControl`: audio byte caching defaults to ALLOW
            // unless the plugin explicitly declares `audioByteCachePolicy: "no-store"`.
            supportsStreamCache = supportsStream && defaultAudioByteCachePolicy == StreamCachePolicy.ALLOW,
            supportsPreload = supportsStream,
            supportsFullCatalogSync = false,
            supportsSearch = "search" in methods,
            supportsLyrics = "getLyric" in methods,
            supportsHomeFeed = supportsTopLists ||
                supportsRecommend ||
                supportsDailyRecommendPlaylists ||
                supportsRecommendPodcasts ||
                supportsCustomHomeSections,
            supportsTopLists = supportsTopLists,
            supportsRecommendSheets = supportsRecommend,
            supportsImportLink = "importMusicSheet" in methods || "importMusicItem" in methods,
            supportsUserAuth = authSpec.hasAnyAuthMethod,
            supportsUserPlaylists = "getUserPlaylists" in methods,
            supportsUserLikedSongs = "getUserLikedSongs" in methods || "getUserLikedSongIds" in methods,
            supportsUserSavedAlbums = "getUserSavedAlbums" in methods,
            supportsUserFollowedArtists = "getUserFollowedArtists" in methods,
            supportsUserRecentSongs = "getUserRecentSongs" in methods,
            supportsDailyRecommendSongs = "getDailyRecommendSongs" in methods,
            supportsDailyRecommendPlaylists = supportsDailyRecommendPlaylists,
            supportsPersonalFm = "getPersonalFm" in methods,
            supportsSongLikeMutation = "setSongLiked" in methods,
            supportsCollectionSaveMutation = "setCollectionSaved" in methods,
            supportsPlaylistCreate = "createPlaylist" in methods,
            supportsPlaylistEditTracks = "addSongsToPlaylist" in methods || "removeSongsFromPlaylist" in methods,
            supportsPlaylistDelete = "deletePlaylist" in methods,
            supportsQualityCatalog = "getAvailableQualities" in methods,
            supportsSearchSuggestions = "getSearchSuggestions" in methods,
            supportsPlaylistRename = "renamePlaylist" in methods,
            supportsPlaylistReorder = "reorderPlaylistTracks" in methods,
            supportsPodcasts = supportsPodcasts,
            supportsUserSubscribedPodcasts = supportsUserSubscribedPodcasts,
            supportsRecommendPodcasts = supportsRecommendPodcasts,
            supportsCustomLibrarySections = supportsCustomLibrarySections,
            supportsCustomHomeSections = supportsCustomHomeSections,
        )
        val capabilities = requestPolicy.applyTo(baseCapabilities).let { merged ->
            if (supportsStream) merged else merged.copy(supportsDownload = false, supportsPreload = false)
        }

        val warnings = buildList {
            if (!supportsStream) add("脚本未导出 getMediaSource，仅支持浏览或需配合 LX 增强器")
            if ("search" !in methods) add("脚本未导出 search 方法")
            addAll(validatedRequestHeaders.warnings)
            addAll(parsedExtensions.warnings)
        }.toImmutableList()

        return PluginInspectionAudit(
            preview = PluginPreviewInfo(
                pluginId = pluginId,
                name = platformName,
                author = root.str("author"),
                version = root.str("version"),
                description = root.str("description"),
                srcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: root.str("srcUrl"),
                kind = PluginKind.PRIMARY,
                capabilities = capabilities,
                supportedSearchTypes = searchTypes.toImmutableSet(),
                declaredDomains = extractedDomains.toImmutableList(),
                authSpec = authSpec,
                requestPolicy = requestPolicy,
                defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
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
            ),
            extensionSpecErrors = parsedExtensions.errors,
        )
    }

    /**
     * Inspects an extracted `.zip` / `.wlxplugin` multi-file modular plugin package inside the
     * sandbox, merging declarative `plugin.json` metadata/policies/auth specs with runtime functions
     * exported by the entry module and external `locales/<lang>.json` dictionaries.
     */
    suspend fun inspectPackage(
        pkg: ExtractedPluginPackage,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginPreviewInfo = inspectPackageWithAudit(
        pkg = pkg,
        srcUrl = srcUrl,
        existingPluginIds = existingPluginIds,
        enforceMinHostVersion = enforceMinHostVersion,
    ).preview

    internal suspend fun inspectPackageWithAudit(
        pkg: ExtractedPluginPackage,
        srcUrl: String? = null,
        existingPluginIds: Set<String> = emptySet(),
        enforceMinHostVersion: Boolean = true,
    ): PluginInspectionAudit {
        val manifest = pkg.manifest
        val entryCode = pkg.modules[pkg.entryModulePath]?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw PluginScriptException("Package entry module '${pkg.entryModulePath}' is missing or empty")
        val sha256 = sha256BytesHex(pkg.rawZipBytes)
        val activeLanguage = languageProvider()
        val localesJson = encodeLocalesJson(pkg.locales)
        val effectiveHomepage = srcUrl?.takeIf { it.isNotBlank() } ?: manifest.srcUrl.orEmpty()

        val evalResult = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = "inspect_${sha256.take(10)}",
                mode = PluginEvalMode.INSPECT_PLUGIN,
                scriptCode = entryCode,
                language = activeLanguage,
                entryModulePath = pkg.entryModulePath,
                packageModules = pkg.modules,
                packageLocalesJson = localesJson,
                lxScriptInfoJson = json.encodeToString(
                    buildJsonObject {
                        put("name", JsonPrimitive(manifest.name))
                        put("description", JsonPrimitive(manifest.description.orEmpty()))
                        put("version", JsonPrimitive(manifest.version.orEmpty()))
                        put("author", JsonPrimitive(manifest.author.orEmpty()))
                        put("homepage", JsonPrimitive(effectiveHomepage))
                        put("rawScript", JsonPrimitive(entryCode))
                    },
                ),
                limits = limits,
            ),
        )
        if (!evalResult.ok || evalResult.resultJson.isNullOrBlank()) {
            throw PluginScriptException(
                message = evalResult.errorMessage ?: "Failed to inspect modular plugin package",
                errorCode = evalResult.errorCode,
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
            ?: buildDeterministicPluginId(prefix = prefix, rawName = manifest.name)
        val extractedDomains = extractDeclaredDomainsFromPackage(pkg, root)
        val tr: (String?) -> String? = { raw -> translateWithLocales(raw, pkg.locales, activeLanguage) }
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
            val requestPolicy = manifest.requestPolicy?.toDomain()
                ?: parseRequestPolicy(inited?.get("requestPolicy") as? JsonObject)
            val networkPolicy = manifest.networkPolicy?.toDomain()
                ?: parseNetworkPolicy(inited?.get("networkPolicy") as? JsonObject)
            val rawHeaderRules = manifest.requestHeaders?.map { it.toDomain() }
                ?: parseRawRequestHeaders(inited?.get("requestHeaders") as? JsonArray)
            val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
                rawRules = rawHeaderRules,
                declaredDomains = extractedDomains,
                networkPolicy = networkPolicy,
            )
            val lxUserVariables = manifest.userVariables
                ?.mapNotNull { it.toDomain(tr) }
                ?.toImmutableList()
                ?: persistentListOf()
            val lxAuthSpec = PluginAuthSpec(
                userVariables = lxUserVariables,
            )
            val sourcesObj = inited?.get("sources") as? JsonObject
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
            val description = tr(manifest.description)?.takeIf { it.isNotBlank() }
            val effectiveSrcUrl = srcUrl?.takeIf { it.isNotBlank() } ?: manifest.srcUrl?.trim()?.takeIf { it.isNotEmpty() }
            val lxInfo = PluginLxEnhancerInfo(
                pluginId = pluginId,
                name = manifest.name.trim(),
                version = manifest.version?.trim()?.takeIf { it.isNotEmpty() },
                author = manifest.author?.trim()?.takeIf { it.isNotEmpty() },
                description = description,
                srcUrl = effectiveSrcUrl,
                supportedSourceKeys = sourceKeys.toImmutableSet(),
                supportedQualitiesBySource = qualitiesMap.toImmutableMap(),
                enabled = true,
            )
            val warnings = buildList {
                if (root["hasRequestHandler"]?.jsonPrimitive?.booleanOrNull != true) {
                    add("脚本未注册 lx.on(EVENT_NAMES.request) 处理函数")
                }
                addAll(validatedRequestHeaders.warnings)
            }.toImmutableList()
            val lxDefaultByteCachePolicy = StreamCachePolicy.fromWireKey(manifest.audioByteCachePolicy)
                ?: StreamCachePolicy.fromWireKey(inited?.str("audioByteCachePolicy"))
                ?: StreamCachePolicy.ALLOW
            return PluginInspectionAudit(
                preview = PluginPreviewInfo(
                    pluginId = pluginId,
                    name = manifest.name.trim(),
                    author = manifest.author?.trim()?.takeIf { it.isNotEmpty() },
                    version = manifest.version?.trim()?.takeIf { it.isNotEmpty() },
                    description = description,
                    srcUrl = effectiveSrcUrl,
                    kind = PluginKind.LX_ENHANCER,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsSearch = false,
                        supportsHomeFeed = false,
                        supportsDownload = false,
                        supportsPreload = false,
                        supportsUserAuth = lxAuthSpec.hasAnyAuthMethod,
                    ),
                    declaredDomains = extractedDomains.toImmutableList(),
                    authSpec = lxAuthSpec,
                    lxEnhancerInfo = lxInfo,
                    sourceCode = entryCode,
                    sha256Digest = sha256,
                    warnings = warnings,
                    replacesExistingPluginId = pluginId.takeIf { it in existingPluginIds },
                    requestPolicy = requestPolicy,
                    defaultAudioByteCachePolicy = lxDefaultByteCachePolicy,
                    networkPolicy = networkPolicy,
                    requestHeaders = validatedRequestHeaders.rules,
                    minHostVersion = minHostVersion,
                    packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                    iconBase64 = iconBase64,
                    packageFileCount = pkg.fileCount,
                    packageBytesBase64 = packageBytesBase64,
                ),
            )
        }

        val minHostVersion = manifest.effectiveMinHostVersion
            ?: root.str("minHostVersion")?.trim()?.takeIf { it.isNotEmpty() }
        if (enforceMinHostVersion) {
            assertHostVersionCompatible(minHostVersion, activeLanguage)
        }
        val methods = (root["methods"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?.toSet()
            .orEmpty()

        val searchTypes = (
            manifest.supportedSearchType?.mapNotNull { PluginSearchType.fromMusicFreeKey(it) }
                ?: (root["supportedSearchType"] as? JsonArray)
                    ?.mapNotNull { PluginSearchType.fromMusicFreeKey(it.jsonPrimitive.contentOrNull) }
            )
            .orEmpty()
            .toSet()
            .ifEmpty {
                if ("search" in methods) setOf(PluginSearchType.SONG) else emptySet()
            }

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
            supportsAuthStatus = "getAuthStatus" in methods,
            supportsLogout = "logout" in methods,
        )

        val requestPolicy = manifest.requestPolicy?.toDomain()
            ?: parseRequestPolicy(root["requestPolicy"] as? JsonObject)
        val networkPolicy = manifest.networkPolicy?.toDomain()
            ?: parseNetworkPolicy(root["networkPolicy"] as? JsonObject)
        val rawHeaderRules = manifest.requestHeaders?.map { it.toDomain() }
            ?: parseRawRequestHeaders(root["requestHeaders"] as? JsonArray)
        val validatedRequestHeaders = PluginRequestHeadersMatcher.validateRules(
            rawRules = rawHeaderRules,
            declaredDomains = extractedDomains,
            networkPolicy = networkPolicy,
        )
        val defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(manifest.audioByteCachePolicy)
            ?: StreamCachePolicy.fromWireKey(root.str("audioByteCachePolicy"))
            ?: StreamCachePolicy.ALLOW

        val parsedExtensions = parseExtensionSpecs(
            rawLibrarySections = manifest.librarySections
                ?: parseRawLibrarySections(root["librarySections"] as? JsonArray),
            rawHiddenCategories = manifest.hiddenLibraryCategories
                ?: root.strList("hiddenLibraryCategories"),
            rawCustomSearchTabs = manifest.effectiveCustomSearchTabs
                ?: parseRawCustomSearchTabs(root["customSearchTypes"] as? JsonArray),
            translate = tr,
        )

        val supportsStream = "getMediaSource" in methods
        val supportsTopLists = "getTopLists" in methods
        val supportsRecommend = "getRecommendSheetsByTag" in methods
        val supportsDailyRecommendPlaylists = "getDailyRecommendPlaylists" in methods
        val supportsUserSubscribedPodcasts = "getUserSubscribedPodcasts" in methods
        val supportsRecommendPodcasts = "getRecommendPodcasts" in methods
        val supportsPodcasts = searchTypes.any {
            it == PluginSearchType.PODCAST || it == PluginSearchType.PODCAST_EPISODE
        } ||
            "getPodcastInfo" in methods ||
            "getPodcastEpisodes" in methods ||
            supportsUserSubscribedPodcasts ||
            supportsRecommendPodcasts
        val supportsCustomLibrarySections = "getLibrarySectionItems" in methods &&
            (parsedExtensions.librarySections.isNotEmpty() || "getLibrarySections" in methods)
        val supportsCustomHomeSections = "getHomeSections" in methods
        val baseCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsDownload = supportsStream,
            supportsStreamCache = supportsStream && defaultAudioByteCachePolicy == StreamCachePolicy.ALLOW,
            supportsPreload = supportsStream,
            supportsFullCatalogSync = false,
            supportsSearch = "search" in methods,
            supportsLyrics = "getLyric" in methods,
            supportsHomeFeed = supportsTopLists ||
                supportsRecommend ||
                supportsDailyRecommendPlaylists ||
                supportsRecommendPodcasts ||
                supportsCustomHomeSections,
            supportsTopLists = supportsTopLists,
            supportsRecommendSheets = supportsRecommend,
            supportsImportLink = "importMusicSheet" in methods || "importMusicItem" in methods,
            supportsUserAuth = authSpec.hasAnyAuthMethod,
            supportsUserPlaylists = "getUserPlaylists" in methods,
            supportsUserLikedSongs = "getUserLikedSongs" in methods || "getUserLikedSongIds" in methods,
            supportsUserSavedAlbums = "getUserSavedAlbums" in methods,
            supportsUserFollowedArtists = "getUserFollowedArtists" in methods,
            supportsUserRecentSongs = "getUserRecentSongs" in methods,
            supportsDailyRecommendSongs = "getDailyRecommendSongs" in methods,
            supportsDailyRecommendPlaylists = supportsDailyRecommendPlaylists,
            supportsPersonalFm = "getPersonalFm" in methods,
            supportsSongLikeMutation = "setSongLiked" in methods,
            supportsCollectionSaveMutation = "setCollectionSaved" in methods,
            supportsPlaylistCreate = "createPlaylist" in methods,
            supportsPlaylistEditTracks = "addSongsToPlaylist" in methods || "removeSongsFromPlaylist" in methods,
            supportsPlaylistDelete = "deletePlaylist" in methods,
            supportsQualityCatalog = "getAvailableQualities" in methods,
            supportsSearchSuggestions = "getSearchSuggestions" in methods,
            supportsPlaylistRename = "renamePlaylist" in methods,
            supportsPlaylistReorder = "reorderPlaylistTracks" in methods,
            supportsPodcasts = supportsPodcasts,
            supportsUserSubscribedPodcasts = supportsUserSubscribedPodcasts,
            supportsRecommendPodcasts = supportsRecommendPodcasts,
            supportsCustomLibrarySections = supportsCustomLibrarySections,
            supportsCustomHomeSections = supportsCustomHomeSections,
        )
        val capabilities = requestPolicy.applyTo(baseCapabilities).let { merged ->
            if (supportsStream) merged else merged.copy(supportsDownload = false, supportsPreload = false)
        }

        val warnings = buildList {
            if (!supportsStream) add("脚本未导出 getMediaSource，仅支持浏览或需配合 LX 增强器")
            if ("search" !in methods) add("脚本未导出 search 方法")
            if (manifest.qrAuth != null && !hasJsQrHandlers) {
                add("plugin.json 声明了 qrAuth，但入口模块未导出 qrAuth.createQr / pollQr")
            }
            addAll(validatedRequestHeaders.warnings)
            addAll(parsedExtensions.warnings)
        }.toImmutableList()

        return PluginInspectionAudit(
            preview = PluginPreviewInfo(
                pluginId = pluginId,
                name = manifest.name.trim(),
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
                requestPolicy = requestPolicy,
                defaultAudioByteCachePolicy = defaultAudioByteCachePolicy,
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
            ),
            extensionSpecErrors = parsedExtensions.errors,
        )
    }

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

    suspend fun search(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        query: String,
        type: PluginSearchType,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "search",
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(type.musicFreeKey))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginSearchResult(query = query, type = type, page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())

        return when (type) {
            PluginSearchType.SONG -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapSong(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
            PluginSearchType.ALBUM -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    albums = mapped.toImmutableList(),
                )
            }
            PluginSearchType.ARTIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapArtist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    artists = mapped.toImmutableList(),
                )
            }
            PluginSearchType.PLAYLIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    playlists = mapped.toImmutableList(),
                )
            }
            PluginSearchType.PODCAST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPodcast(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    podcasts = mapped.toImmutableList(),
                )
            }
            PluginSearchType.PODCAST_EPISODE -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPodcastEpisode(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
        }
    }

    suspend fun searchCustomTab(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        tab: PluginCustomSearchTab,
        query: String,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "search",
            args = buildJsonArray {
                add(JsonPrimitive(query))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(tab.id))
            },
            codeBundle = codeBundle,
        )
        val resultType = tab.itemType.toSearchType()
        val obj = raw as? JsonObject
            ?: return PluginSearchResult(query = query, type = resultType, page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())

        return when (tab.itemType) {
            PluginItemType.SONG -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapSong(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
            PluginItemType.ALBUM -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    albums = mapped.toImmutableList(),
                )
            }
            PluginItemType.ARTIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapArtist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    artists = mapped.toImmutableList(),
                )
            }
            PluginItemType.PLAYLIST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    playlists = mapped.toImmutableList(),
                )
            }
            PluginItemType.PODCAST -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPodcast(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    podcasts = mapped.toImmutableList(),
                )
            }
            PluginItemType.PODCAST_EPISODE -> {
                val mapped = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapPodcastEpisode(serverId, item) } }
                PluginSearchResult(
                    query = query,
                    type = resultType,
                    page = safePage,
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    songs = mapped.toImmutableList(),
                )
            }
        }
    }

    suspend fun getMediaSource(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        qualityTier: AudioQualityTier,
        cachePolicyDefault: StreamCachePolicy = StreamCachePolicy.NO_STORE,
        audioByteCachePolicyDefault: StreamCachePolicy = StreamCachePolicy.ALLOW,
        codeBundle: PluginCodeBundle? = null,
    ): ResolvedStreamMedia? {
        val itemJson = restoreSongPayload(song)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getMediaSource",
            args = buildJsonArray {
                add(itemJson)
                add(JsonPrimitive(qualityTier.musicFreeKey))
                add(
                    buildJsonObject {
                        put("qualityTier", JsonPrimitive(qualityTier.wireKey))
                        put("maxTier", JsonPrimitive(qualityTier.wireKey))
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val url = normalizeHttpUrl(obj.str("url")) ?: return null
        val headers = parseStringMap(obj["headers"] as? JsonObject)
        val isPreview = obj.bool("isPreview") ?: false
        val expiresInSec = obj.long("expiresInSec") ?: obj.long("expires")
        val expiresAtMs = if (expiresInSec != null && expiresInSec > 0L) {
            clockMs() + expiresInSec * 1_000L
        } else {
            clockMs() + DEFAULT_STREAM_TTL_MS
        }
        val actualQuality = AudioQualityTier.fromWireKey(obj.str("quality")) ?: qualityTier
        val mimeType = obj.str("mimeType") ?: obj.str("contentType")
        val bitrateBps = (obj.int("bitrateBps") ?: obj.int("bitrate") ?: obj.int("br")
            ?: obj.int("bitrateKbps")?.takeIf { it > 0 }?.times(1_000))
            ?.takeIf { it > 0 }
        val sampleRateHz = (obj.int("sampleRateHz") ?: obj.int("sampleRate") ?: obj.int("sr"))
            ?.takeIf { it > 0 }
        val bitDepth = (obj.int("bitDepth") ?: obj.int("bitsPerSample"))
            ?.takeIf { it > 0 }
        val parsedUrlPolicy = StreamCachePolicy.fromWireKey(
            obj.str("cacheControl") ?: obj.str("urlCachePolicy"),
        ) ?: cachePolicyDefault
        val effectiveUrlCachePolicy = if (isPreview) StreamCachePolicy.NO_STORE else parsedUrlPolicy
        val parsedBytePolicy = StreamCachePolicy.fromWireKey(
            obj.str("audioByteCachePolicy"),
        ) ?: audioByteCachePolicyDefault
        val effectiveAudioByteCachePolicy = if (isPreview) StreamCachePolicy.NO_STORE else parsedBytePolicy

        return ResolvedStreamMedia(
            uri = url,
            headers = headers,
            expiresAtMs = expiresAtMs,
            actualQuality = actualQuality,
            isPreview = isPreview,
            cachePolicy = effectiveUrlCachePolicy,
            mimeType = mimeType,
            bitrateBps = bitrateBps,
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            audioByteCachePolicy = effectiveAudioByteCachePolicy,
        )
    }

    suspend fun getLyric(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        sourceLabel: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRawLyrics? {
        val itemJson = restoreSongPayload(song)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getLyric",
            args = buildJsonArray { add(itemJson) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return null
        val rawLrc = obj.str("rawLrc") ?: obj.str("lrc")
        val translation = obj.str("translation") ?: obj.str("tlyric")
        val rawYrc = obj.str("rawYrc") ?: obj.str("yrc")
        val structuredLines = parseStructuredLyricLines(obj["lines"])
        val result = PluginRawLyrics(
            rawLrc = rawLrc,
            translation = translation,
            rawYrc = rawYrc,
            sourceLabel = sourceLabel,
            lines = structuredLines,
        )
        return result.takeUnless { it.isEmpty }
    }

    suspend fun getAlbumInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        album: Album,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginAlbumDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getAlbumInfo",
            args = buildJsonArray {
                add(restoreAlbumPayload(album))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginAlbumDetail(
                album = album,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedAlbum = (obj["albumItem"] as? JsonObject)?.let { mapAlbum(serverId, it, fallback = album) } ?: album
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultAlbum = updatedAlbum,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginAlbumDetail(
            album = updatedAlbum.copy(songCount = maxOf(updatedAlbum.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    suspend fun getAlbumSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        album: Album,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = getAlbumInfo(
        pluginId = pluginId,
        serverId = serverId,
        scriptCode = scriptCode,
        userVariables = userVariables,
        album = album,
        page = page,
        codeBundle = codeBundle,
    ).page

    suspend fun getMusicSheetInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getMusicSheetInfo",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(
                playlist = playlist,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updatedPlaylist = (obj["sheetItem"] as? JsonObject)?.let {
            mapPlaylist(
                serverId = serverId,
                raw = it,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = playlist,
            )
        } ?: playlist
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginPlaylistDetail(
            playlist = updatedPlaylist.copy(songCount = maxOf(updatedPlaylist.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    suspend fun getPlaylistSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> = getMusicSheetInfo(
        pluginId = pluginId,
        serverId = serverId,
        scriptCode = scriptCode,
        userVariables = userVariables,
        playlist = playlist,
        page = page,
        codeBundle = codeBundle,
    ).page

    suspend fun getTopLists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginTopListGroup> {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getTopLists",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val groupsArr = raw as? JsonArray ?: return persistentListOf()
        val groups = ArrayList<PluginTopListGroup>()
        for (entry in groupsArr) {
            val gObj = entry as? JsonObject ?: continue
            val title = gObj.str("title")?.takeIf { it.isNotBlank() } ?: "排行榜"
            val itemsArr = (gObj["data"] as? JsonArray) ?: continue
            val playlists = itemsArr.mapNotNull { elem ->
                (elem as? JsonObject)?.let { mapPlaylist(serverId, it, isTopList = true) }
            }
            if (playlists.isNotEmpty()) {
                groups.add(PluginTopListGroup(title = title, items = playlists.toImmutableList()))
            }
        }
        return groups.toImmutableList()
    }

    suspend fun getTopListDetail(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        topList: Playlist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPlaylistDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getTopListDetail",
            args = buildJsonArray {
                add(restorePlaylistPayload(topList))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginPlaylistDetail(
                playlist = topList,
                page = PluginCatalogPage(page = safePage, isEnd = true),
                songsIsEnd = true,
                songsNextPage = null,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val trackArray = (obj["musicList"] as? JsonArray) ?: (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        val updated = (obj["topListItem"] as? JsonObject)?.let {
            mapPlaylist(serverId, it, isTopList = true, fallback = topList)
        } ?: topList
        val songs = trackArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapSong(
                    serverId = serverId,
                    raw = it,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val songsIsEnd = declaredIsEnd || songs.isEmpty()
        val songsNextPage = if (songsIsEnd) null else safePage + 1
        val declaredTotal = (obj.int("total") ?: obj.int("worksNum") ?: obj.int("songCount") ?: 0).coerceAtLeast(0)
        return PluginPlaylistDetail(
            playlist = updated.copy(songCount = maxOf(updated.songCount, declaredTotal, songs.size)),
            page = PluginCatalogPage(items = songs.toImmutableList(), page = safePage, isEnd = songsIsEnd),
            songsIsEnd = songsIsEnd,
            songsNextPage = songsNextPage,
        )
    }

    suspend fun getArtistWorks(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        type: PluginSearchType,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginSearchResult {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getArtistWorks",
            args = buildJsonArray {
                add(restoreArtistPayload(artist))
                add(JsonPrimitive(safePage))
                add(JsonPrimitive(type.musicFreeKey))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: return PluginSearchResult(query = artist.name, type = type, page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val dataArray = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        return when (type) {
            PluginSearchType.ALBUM -> {
                val mappedAlbums = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }
                PluginSearchResult(
                    query = artist.name,
                    type = type,
                    page = safePage,
                    isEnd = declaredIsEnd || mappedAlbums.isEmpty(),
                    albums = mappedAlbums.toImmutableList(),
                )
            }
            else -> {
                val mappedSongs = dataArray.mapNotNull { (it as? JsonObject)?.let { item -> mapSong(serverId, item) } }
                PluginSearchResult(
                    query = artist.name,
                    type = PluginSearchType.SONG,
                    page = safePage,
                    isEnd = declaredIsEnd || mappedSongs.isEmpty(),
                    songs = mappedSongs.toImmutableList(),
                )
            }
        }
    }

    suspend fun getArtistAlbums(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> {
        val safePage = page.coerceAtLeast(1)
        val result = getArtistWorks(
            pluginId = pluginId,
            serverId = serverId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            artist = artist,
            type = PluginSearchType.ALBUM,
            page = safePage,
            codeBundle = codeBundle,
        )
        return PluginCatalogPage(
            items = result.albums,
            page = safePage,
            isEnd = result.isEnd,
        )
    }

    suspend fun getArtistSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val result = getArtistWorks(
            pluginId = pluginId,
            serverId = serverId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            artist = artist,
            type = PluginSearchType.SONG,
            page = safePage,
            codeBundle = codeBundle,
        )
        return PluginCatalogPage(
            items = result.songs,
            page = safePage,
            isEnd = result.isEnd,
        )
    }

    suspend fun getArtistDetail(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        artist: Artist,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginArtistDetail {
        val safePage = page.coerceAtLeast(1)
        val songsPage = runCatching {
            getArtistSongs(pluginId, serverId, scriptCode, userVariables, artist, safePage, codeBundle = codeBundle)
        }.getOrDefault(PluginCatalogPage(page = safePage, isEnd = true))
        val albumsPage = if (safePage == 1) {
            runCatching {
                getArtistAlbums(pluginId, serverId, scriptCode, userVariables, artist, 1, codeBundle = codeBundle)
            }.getOrDefault(PluginCatalogPage(page = 1, isEnd = true))
        } else {
            PluginCatalogPage(page = 1, isEnd = true)
        }
        val albumsIsEnd = albumsPage.isEnd
        val songsIsEnd = songsPage.isEnd
        return PluginArtistDetail(
            artist = artist,
            songs = songsPage,
            albums = albumsPage,
            albumsIsEnd = albumsIsEnd,
            songsIsEnd = songsIsEnd,
            albumsNextPage = if (albumsIsEnd) null else albumsPage.page + 1,
            songsNextPage = if (songsIsEnd) null else songsPage.page + 1,
        )
    }

    suspend fun getSearchSuggestions(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        query: String,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return persistentListOf()
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getSearchSuggestions",
            args = buildJsonArray { add(JsonPrimitive(trimmed)) },
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["suggestions"] as? JsonArray)
                ?: (raw["items"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        val out = LinkedHashSet<String>()
        for (elem in arr) {
            val candidate = when (elem) {
                is JsonPrimitive -> elem.contentOrNull
                is JsonObject -> elem.str("keyword") ?: elem.str("text") ?: elem.str("title") ?: elem.str("name")
                else -> null
            }?.trim()
            if (!candidate.isNullOrEmpty() && candidate != "null" && candidate != "undefined") {
                out.add(candidate)
                if (out.size >= MAX_SEARCH_SUGGESTIONS) break
            }
        }
        return out.toImmutableList()
    }

    suspend fun renamePlaylist(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        newTitle: String,
        codeBundle: PluginCodeBundle? = null,
    ): Playlist {
        val trimmedTitle = newTitle.trim()
        require(trimmedTitle.isNotEmpty()) { "New playlist title must not be blank" }
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "renamePlaylist",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(JsonPrimitive(trimmedTitle))
            },
            codeBundle = codeBundle,
        )
        assertMutationSucceeded(raw, methodName = "renamePlaylist")
        val updatedFallback = playlist.copy(name = trimmedTitle)
        val obj = raw as? JsonObject ?: return updatedFallback
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        return if (sheetObj.str("id") != null || sheetObj.str("title") != null || sheetObj.str("name") != null) {
            mapPlaylist(
                serverId = serverId,
                raw = sheetObj,
                isTopList = playlist.isSmart,
                isReadOnly = playlist.isReadOnly,
                fallback = updatedFallback,
            )?.copy(name = sheetObj.str("title") ?: sheetObj.str("name") ?: trimmedTitle)
                ?: updatedFallback
        } else {
            updatedFallback
        }
    }

    suspend fun reorderPlaylistTracks(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
        codeBundle: PluginCodeBundle? = null,
    ) {
        require(fromIndex >= 0 && toIndex >= 0) { "Track reorder indices must be >= 0" }
        if (fromIndex == toIndex) return
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "reorderPlaylistTracks",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(JsonPrimitive(fromIndex))
                add(JsonPrimitive(toIndex))
            },
            codeBundle = codeBundle,
        )
        assertMutationSucceeded(raw, methodName = "reorderPlaylistTracks")
    }

    suspend fun getRecommendSheetTags(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginRecommendTagGroups {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getRecommendSheetTags",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return PluginRecommendTagGroups()
        val pinned = (obj["pinned"] as? JsonArray)
            ?.mapNotNull { parseRecommendTag(it as? JsonObject) }
            .orEmpty()
            .toImmutableList()
        val groups = (obj["data"] as? JsonArray)
            ?.mapNotNull { elem ->
                val g = elem as? JsonObject ?: return@mapNotNull null
                val title = g.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val tags = (g["data"] as? JsonArray)
                    ?.mapNotNull { parseRecommendTag(it as? JsonObject) }
                    .orEmpty()
                if (tags.isEmpty()) null else PluginRecommendTagGroup(title = title, tags = tags.toImmutableList())
            }
            .orEmpty()
            .toImmutableList()
        return PluginRecommendTagGroups(pinned = pinned, groups = groups)
    }

    suspend fun getRecommendSheetsByTag(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        tag: PluginRecommendTag?,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Playlist> {
        val safePage = page.coerceAtLeast(1)
        val tagArg: JsonElement = if (tag != null) {
            buildJsonObject {
                put("id", JsonPrimitive(tag.id))
                put("title", JsonPrimitive(tag.title))
            }
        } else {
            buildJsonObject {
                put("id", JsonPrimitive(""))
                put("title", JsonPrimitive("默认"))
            }
        }
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getRecommendSheetsByTag",
            args = buildJsonArray {
                add(tagArg)
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject ?: return PluginCatalogPage(page = safePage, isEnd = true)
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val playlists = (obj["data"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }
            .orEmpty()
            .toImmutableList()
        return PluginCatalogPage(
            items = playlists,
            page = safePage,
            isEnd = declaredIsEnd || playlists.isEmpty(),
        )
    }

    suspend fun importMusicSheet(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        urlLike: String,
        codeBundle: PluginCodeBundle? = null,
    ): PlaylistWithSongs {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "importMusicSheet",
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
            codeBundle = codeBundle,
        )
        val songs: List<Song>
        val playlist: Playlist
        when (raw) {
            is JsonArray -> {
                songs = raw.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                playlist = Playlist(
                    id = "import_${sha256Hex(urlLike).take(12)}",
                    serverId = serverId,
                    name = "导入歌单",
                    songCount = songs.size,
                    coverArtId = songs.firstOrNull()?.coverArtId,
                    isReadOnly = true,
                )
            }
            is JsonObject -> {
                val trackArr = (raw["musicList"] as? JsonArray) ?: (raw["data"] as? JsonArray) ?: JsonArray(emptyList())
                songs = trackArr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let { mapSong(serverId, it, defaultTrackNumber = idx + 1) }
                }
                val sheetObj = raw["sheetItem"] as? JsonObject
                playlist = sheetObj?.let { mapPlaylist(serverId, it) }
                    ?: Playlist(
                        id = raw.str("id") ?: "import_${sha256Hex(urlLike).take(12)}",
                        serverId = serverId,
                        name = raw.str("title") ?: raw.str("name") ?: "导入歌单",
                        songCount = songs.size,
                        coverArtId = normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork")) ?: songs.firstOrNull()?.coverArtId,
                        isReadOnly = true,
                    )
            }
            else -> throw PluginScriptException("importMusicSheet returned empty result")
        }
        return PlaylistWithSongs(
            playlist = playlist.copy(songCount = maxOf(playlist.songCount, songs.size)),
            songs = songs.toImmutableList(),
        )
    }

    suspend fun importMusicItem(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        urlLike: String,
        codeBundle: PluginCodeBundle? = null,
    ): Song {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "importMusicItem",
            args = buildJsonArray { add(JsonPrimitive(urlLike)) },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("importMusicItem returned empty result")
        return mapSong(serverId, obj)
            ?: throw PluginScriptException("importMusicItem returned invalid track payload")
    }

    // ==================== Account Library, Official Daily Reco & Mutations ====================

    suspend fun getUserPlaylists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginUserPlaylistsPage {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserPlaylists",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val createdEditable = capabilities.supportsPlaylistEditTracks

        if (raw is JsonArray) {
            return splitFlatUserPlaylists(
                serverId = serverId,
                items = raw,
                page = safePage,
                isEnd = true,
                createdEditable = createdEditable,
            )
        }
        val obj = raw as? JsonObject ?: return PluginUserPlaylistsPage(page = safePage, isEnd = true)
        val isEnd = obj.bool("isEnd") ?: true

        val hasGroupedFields = obj.containsKey("likedPlaylist") ||
            obj.containsKey("liked") ||
            obj.containsKey("created") ||
            obj.containsKey("subscribed")

        if (hasGroupedFields) {
            val likedObj = (obj["likedPlaylist"] as? JsonObject) ?: (obj["liked"] as? JsonObject)
            val likedPlaylist = likedObj?.let { mapPlaylist(serverId, it, isReadOnly = true) }
            val createdList = (obj["created"] as? JsonArray)
                ?.mapNotNull { elem ->
                    (elem as? JsonObject)?.let { item ->
                        mapPlaylist(serverId, item, isReadOnly = !createdEditable)
                    }
                }
                ?.filter { it.id != likedPlaylist?.id }
                .orEmpty()
            val seenIds = HashSet<String>().apply {
                likedPlaylist?.id?.let(::add)
                createdList.forEach { add(it.id) }
            }
            val subscribedList = (obj["subscribed"] as? JsonArray)
                ?.mapNotNull { elem ->
                    (elem as? JsonObject)?.let { item ->
                        mapPlaylist(serverId, item, isReadOnly = true)
                    }
                }
                ?.filter { it.id !in seenIds }
                .orEmpty()
            val isEmptyPage = likedPlaylist == null && createdList.isEmpty() && subscribedList.isEmpty()
            return PluginUserPlaylistsPage(
                likedPlaylist = likedPlaylist,
                created = createdList.toImmutableList(),
                subscribed = subscribedList.toImmutableList(),
                page = safePage,
                isEnd = isEnd || isEmptyPage,
            )
        }

        val dataArr = (obj["data"] as? JsonArray) ?: JsonArray(emptyList())
        return splitFlatUserPlaylists(
            serverId = serverId,
            items = dataArr,
            page = safePage,
            isEnd = isEnd,
            createdEditable = createdEditable,
        )
    }

    private fun splitFlatUserPlaylists(
        serverId: ServerId,
        items: JsonArray,
        page: Int,
        isEnd: Boolean,
        createdEditable: Boolean,
    ): PluginUserPlaylistsPage {
        var liked: Playlist? = null
        val created = ArrayList<Playlist>()
        val subscribed = ArrayList<Playlist>()
        for (elem in items) {
            val item = elem as? JsonObject ?: continue
            val groupHint = item.str("group")?.trim()?.lowercase(Locale.ROOT)
            val isLiked = item.bool("isLiked") == true || groupHint == "liked" || groupHint == "liked_songs"
            val isSubscribed = item.bool("subscribed") == true ||
                item.bool("isSubscribed") == true ||
                item.bool("isCreated") == false ||
                groupHint == "subscribed"
            when {
                isLiked && liked == null -> {
                    liked = mapPlaylist(serverId, item, isReadOnly = true)
                }
                isSubscribed -> {
                    mapPlaylist(serverId, item, isReadOnly = true)?.let(subscribed::add)
                }
                else -> {
                    mapPlaylist(serverId, item, isReadOnly = !createdEditable)?.let(created::add)
                }
            }
        }
        val filteredCreated = created.filter { it.id != liked?.id }.toImmutableList()
        val filteredSubscribed = subscribed.filter { it.id != liked?.id }.toImmutableList()
        val isEmptyPage = liked == null && filteredCreated.isEmpty() && filteredSubscribed.isEmpty()
        return PluginUserPlaylistsPage(
            likedPlaylist = liked,
            created = filteredCreated,
            subscribed = filteredSubscribed,
            page = page,
            isEnd = isEnd || isEmptyPage,
        )
    }

    suspend fun getUserLikedSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserLikedSongs",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val songs = arr.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { item ->
                mapSong(
                    serverId = serverId,
                    raw = item,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )?.copy(isStarred = true)
            }
        }
        return PluginCatalogPage(
            items = songs.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || songs.isEmpty(),
        )
    }

    suspend fun getUserLikedSongIds(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableSet<String> {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserLikedSongIds",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["ids"] as? JsonArray) ?: (raw["data"] as? JsonArray)
            else -> null
        } ?: return persistentSetOf()
        val ids = LinkedHashSet<String>()
        for (elem in arr) {
            val id = (elem as? JsonPrimitive)?.contentOrNull?.trim()
            if (!id.isNullOrEmpty() && id != "null" && id != "undefined") {
                ids.add(id)
            }
        }
        return ids.toImmutableSet()
    }

    suspend fun getUserSavedAlbums(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Album> {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserSavedAlbums",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val albums = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapAlbum(serverId, it)?.copy(isStarred = true) }
        }
        return PluginCatalogPage(
            items = albums.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || albums.isEmpty(),
        )
    }

    suspend fun getUserFollowedArtists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Artist> {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserFollowedArtists",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val artists = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapArtist(serverId, it)?.copy(isStarred = true) }
        }
        return PluginCatalogPage(
            items = artists.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || artists.isEmpty(),
        )
    }

    suspend fun getUserRecentSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        limit: Int,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> {
        val safeLimit = limit.coerceIn(1, 500)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserRecentSongs",
            args = buildJsonArray { add(JsonPrimitive(safeLimit)) },
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["list"] as? JsonArray)
                ?: (raw["songs"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapSong(serverId, it) }
        }.take(safeLimit).toImmutableList()
    }

    suspend fun getDailyRecommendSongs(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): PluginDailyRecommendSongs {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getDailyRecommendSongs",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["songs"] as? JsonArray)
                ?: (raw["musicList"] as? JsonArray)
            else -> null
        } ?: return PluginDailyRecommendSongs()

        val reasons = LinkedHashMap<String, String>()
        (obj?.get("reasonBySongId") as? JsonObject)?.let { mapObj ->
            for ((k, v) in mapObj) {
                val text = (v as? JsonPrimitive)?.contentOrNull?.trim()
                if (k.isNotBlank() && !text.isNullOrEmpty()) {
                    reasons[k] = text
                }
            }
        }
        val songs = ArrayList<Song>(arr.size)
        arr.forEachIndexed { idx, elem ->
            val itemObj = elem as? JsonObject ?: return@forEachIndexed
            val song = mapSong(serverId, itemObj, defaultTrackNumber = idx + 1) ?: return@forEachIndexed
            songs.add(song)
            val reason = (itemObj.str("recommendReason") ?: itemObj.str("reason"))?.trim()
            if (!reason.isNullOrEmpty() && song.id !in reasons) {
                reasons[song.id] = reason
            }
        }
        return PluginDailyRecommendSongs(
            songs = songs.toImmutableList(),
            title = obj?.str("title")?.takeIf { it.isNotBlank() },
            subtitle = obj?.str("subtitle")?.takeIf { it.isNotBlank() },
            dateLabel = obj?.str("dateLabel")?.takeIf { it.isNotBlank() },
            reasonBySongId = if (reasons.isEmpty()) persistentMapOf() else reasons.toImmutableMap(),
        )
    }

    suspend fun getDailyRecommendPlaylists(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Playlist> {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getDailyRecommendPlaylists",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray) ?: (raw["playlists"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapPlaylist(serverId, it) }
        }.toImmutableList()
    }

    suspend fun getPersonalFm(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<Song> {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getPersonalFm",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray) ?: (raw["songs"] as? JsonArray)
            else -> null
        } ?: return persistentListOf()
        return arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapSong(serverId, it) }
        }.toImmutableList()
    }

    suspend fun setSongLiked(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        liked: Boolean,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "setSongLiked",
            args = buildJsonArray {
                add(restoreSongPayload(song))
                add(JsonPrimitive(liked))
            },
            codeBundle = codeBundle,
        )
        return parseMutationBooleanResult(raw, defaultValue = liked, methodName = "setSongLiked", valueKey = "liked")
    }

    suspend fun checkCollectionSaved(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        type: PluginCollectionType,
        targetId: String,
        targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "checkCollectionSaved",
            args = buildJsonArray {
                add(JsonPrimitive(type.wireKey))
                add(restoreCollectionTargetPayload(targetId = targetId, targetPayloadJson = targetPayloadJson))
            },
            codeBundle = codeBundle,
        )
        return when (raw) {
            is JsonPrimitive -> raw.booleanOrNull ?: false
            is JsonObject -> raw.bool("saved")
                ?: raw.bool("isSub")
                ?: raw.bool("followed")
                ?: raw.bool("subscribed")
                ?: raw.bool("subed")
                ?: false
            else -> false
        }
    }

    suspend fun setCollectionSaved(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        type: PluginCollectionType,
        targetId: String,
        saved: Boolean,
        targetPayloadJson: String? = null,
        codeBundle: PluginCodeBundle? = null,
    ): Boolean {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "setCollectionSaved",
            args = buildJsonArray {
                add(JsonPrimitive(type.wireKey))
                add(restoreCollectionTargetPayload(targetId = targetId, targetPayloadJson = targetPayloadJson))
                add(JsonPrimitive(saved))
            },
            codeBundle = codeBundle,
        )
        return parseMutationBooleanResult(
            raw = raw,
            defaultValue = saved,
            methodName = "setCollectionSaved",
            valueKey = "saved",
        )
    }

    // ==================== Podcasts ====================

    suspend fun getPodcastInfo(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
        codeBundle: PluginCodeBundle? = null,
    ): PluginPodcastDetail {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getPodcastInfo",
            args = buildJsonArray {
                add(restorePodcastPayload(podcast))
                add(JsonPrimitive(safePage))
                add(buildJsonObject { put("sortOrder", JsonPrimitive(sortOrder.wireValue)) })
            },
            codeBundle = codeBundle,
        )
        val fallbackWithServer = podcast.copy(serverId = podcast.serverId ?: serverId)
        val obj = raw as? JsonObject
            ?: return PluginPodcastDetail(
                podcast = fallbackWithServer,
                episodes = persistentListOf(),
                isEnd = true,
                totalEpisodeCount = fallbackWithServer.episodeCount.takeIf { it > 0 },
                page = safePage,
            )
        val declaredIsEnd = obj.bool("isEnd") ?: true
        val podcastObj = (obj["podcastItem"] as? JsonObject) ?: (obj["podcast"] as? JsonObject)
        val updatedPodcast = podcastObj?.let { mapPodcast(serverId, it, fallback = fallbackWithServer) }
            ?: fallbackWithServer
        val episodeArray = (obj["data"] as? JsonArray)
            ?: (obj["episodes"] as? JsonArray)
            ?: (obj["musicList"] as? JsonArray)
            ?: JsonArray(emptyList())
        val episodes = episodeArray.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapPodcastEpisode(
                    serverId = serverId,
                    raw = it,
                    defaultPodcast = updatedPodcast,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        val declaredTotal = (
            obj.int("totalCount")
                ?: obj.int("totalEpisodeCount")
                ?: obj.int("total")
                ?: obj.int("episodeCount")
                ?: obj.int("programCount")
            )?.takeIf { it >= 0 }
        val effectiveCount = maxOf(updatedPodcast.episodeCount, declaredTotal ?: 0, episodes.size)
        val isEnd = declaredIsEnd || episodes.isEmpty()
        return PluginPodcastDetail(
            podcast = updatedPodcast.copy(episodeCount = effectiveCount),
            episodes = episodes.toImmutableList(),
            isEnd = isEnd,
            totalEpisodeCount = declaredTotal ?: effectiveCount.takeIf { it > 0 },
            page = safePage,
        )
    }

    suspend fun getPodcastEpisodes(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        podcast: Podcast,
        page: Int = 1,
        sortOrder: PodcastEpisodeSortOrder = PodcastEpisodeSortOrder.NEWEST_FIRST,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Song> {
        val safePage = page.coerceAtLeast(1)
        val raw = try {
            callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = "getPodcastEpisodes",
                args = buildJsonArray {
                    add(restorePodcastPayload(podcast))
                    add(JsonPrimitive(safePage))
                    add(buildJsonObject { put("sortOrder", JsonPrimitive(sortOrder.wireValue)) })
                },
                codeBundle = codeBundle,
            )
        } catch (err: PluginScriptException) {
            if (err.message?.contains("Plugin method not found: getPodcastEpisodes", ignoreCase = true) == true) {
                val detail = getPodcastInfo(
                    pluginId = pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    podcast = podcast,
                    page = safePage,
                    sortOrder = sortOrder,
                    codeBundle = codeBundle,
                )
                return PluginCatalogPage(
                    items = detail.episodes,
                    page = safePage,
                    isEnd = detail.isEnd,
                )
            }
            throw err
        }
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val episodes = arr.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let {
                mapPodcastEpisode(
                    serverId = serverId,
                    raw = it,
                    defaultPodcast = podcast,
                    defaultTrackNumber = if (safePage == 1) idx + 1 else null,
                )
            }
        }
        return PluginCatalogPage(
            items = episodes.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || episodes.isEmpty(),
        )
    }

    suspend fun getUserSubscribedPodcasts(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getUserSubscribedPodcasts",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val podcasts = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapPodcast(serverId, it)?.copy(subscribed = true) }
        }
        return PluginCatalogPage(
            items = podcasts.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || podcasts.isEmpty(),
        )
    }

    suspend fun getRecommendPodcasts(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCatalogPage<Podcast> {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getRecommendPodcasts",
            args = buildJsonArray { add(JsonPrimitive(safePage)) },
            codeBundle = codeBundle,
        )
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val podcasts = arr.mapNotNull { elem ->
            (elem as? JsonObject)?.let { mapPodcast(serverId, it) }
        }
        return PluginCatalogPage(
            items = podcasts.toImmutableList(),
            page = safePage,
            isEnd = declaredIsEnd || podcasts.isEmpty(),
        )
    }

    // ==================== Flexible Declarative Extensions ====================

    suspend fun getLibrarySections(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        fallbackSections: ImmutableList<PluginLibrarySectionSpec>,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<PluginLibrarySectionSpec> {
        val raw = try {
            callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = "getLibrarySections",
                args = JsonArray(emptyList()),
                codeBundle = codeBundle,
            )
        } catch (err: PluginScriptException) {
            if (err.message?.contains("Plugin method not found: getLibrarySections", ignoreCase = true) == true) {
                return fallbackSections
            }
            throw err
        }
        val arr = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["data"] as? JsonArray)
                ?: (raw["sections"] as? JsonArray)
                ?: (raw["librarySections"] as? JsonArray)
            else -> null
        } ?: return fallbackSections
        val parsed = parseExtensionSpecs(
            rawLibrarySections = parseRawLibrarySections(arr),
            rawHiddenCategories = emptyList(),
            rawCustomSearchTabs = emptyList(),
        )
        return parsed.librarySections.toImmutableList()
    }

    suspend fun getLibrarySectionItems(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        section: PluginLibrarySectionSpec,
        page: Int = 1,
        codeBundle: PluginCodeBundle? = null,
    ): PluginCustomSectionPage {
        val safePage = page.coerceAtLeast(1)
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getLibrarySectionItems",
            args = buildJsonArray {
                add(JsonPrimitive(section.id))
                add(JsonPrimitive(safePage))
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val (arr, declaredIsEnd) = extractArrayAndIsEnd(raw)
        val totalCount = (obj?.int("totalCount") ?: obj?.int("total"))?.takeIf { it >= 0 }
        return when (section.itemType) {
            PluginItemType.SONG -> {
                val mapped = arr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let {
                        mapSong(serverId, it, defaultTrackNumber = if (safePage == 1) idx + 1 else null)
                    }
                }
                PluginCustomSectionPage(
                    songs = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.ALBUM -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapAlbum(serverId, item) } }
                PluginCustomSectionPage(
                    albums = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.ARTIST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapArtist(serverId, item) } }
                PluginCustomSectionPage(
                    artists = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PLAYLIST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapPlaylist(serverId, item) } }
                PluginCustomSectionPage(
                    playlists = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PODCAST -> {
                val mapped = arr.mapNotNull { (it as? JsonObject)?.let { item -> mapPodcast(serverId, item) } }
                PluginCustomSectionPage(
                    podcasts = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
            PluginItemType.PODCAST_EPISODE -> {
                val mapped = arr.mapIndexedNotNull { idx, elem ->
                    (elem as? JsonObject)?.let {
                        mapPodcastEpisode(serverId, it, defaultTrackNumber = if (safePage == 1) idx + 1 else null)
                    }
                }
                PluginCustomSectionPage(
                    songs = mapped.toImmutableList(),
                    isEnd = declaredIsEnd || mapped.isEmpty(),
                    totalCount = totalCount,
                    page = safePage,
                )
            }
        }
    }

    private data class CustomHomeSectionsPayload(
        val replaceDefault: Boolean = false,
        val heroItems: List<PluginShelfItem> = emptyList(),
        val sections: List<PluginHomeShelfSection> = emptyList(),
    )

    private suspend fun fetchCustomHomeSections(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        codeBundle: PluginCodeBundle? = null,
    ): CustomHomeSectionsPayload {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "getHomeSections",
            args = JsonArray(emptyList()),
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
        val replaceDefault = obj?.bool("replaceDefault") ?: false
        val rawSections = when (raw) {
            is JsonArray -> raw
            is JsonObject -> (raw["sections"] as? JsonArray) ?: (raw["data"] as? JsonArray)
            else -> null
        } ?: JsonArray(emptyList())

        val heroItems = (obj?.get("heroItems") as? JsonArray)?.mapNotNull { elem ->
            val itemObj = elem as? JsonObject ?: return@mapNotNull null
            val itemType = PluginItemType.fromWireValue(itemObj.str("itemType") ?: itemObj.str("type"))
                ?: PluginItemType.PLAYLIST
            mapHomeShelfItem(serverId = serverId, itemObj = itemObj, defaultType = itemType)
        }.orEmpty()

        val sections = ArrayList<PluginHomeShelfSection>(rawSections.size)
        for ((idx, secElem) in rawSections.withIndex()) {
            val secObj = secElem as? JsonObject ?: continue
            val secId = secObj.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: "plugin_custom_home_$idx"
            val secTitle = secObj.str("title")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val secSubtitle = secObj.str("subtitle")?.trim()?.takeIf { it.isNotEmpty() }
            val sectionItemType = PluginItemType.fromWireValue(secObj.str("itemType")) ?: PluginItemType.PLAYLIST
            val itemsArr = (secObj["items"] as? JsonArray) ?: (secObj["data"] as? JsonArray) ?: continue
            val shelfItems = itemsArr.take(SHELF_ITEM_LIMIT).mapNotNull { itemElem ->
                val itemObj = itemElem as? JsonObject ?: return@mapNotNull null
                val resolvedType = PluginItemType.fromWireValue(itemObj.str("itemType") ?: itemObj.str("type"))
                    ?: sectionItemType
                mapHomeShelfItem(serverId = serverId, itemObj = itemObj, defaultType = resolvedType)
            }
            if (shelfItems.isNotEmpty()) {
                sections.add(
                    PluginHomeShelfSection(
                        id = secId,
                        title = secTitle,
                        items = shelfItems.toImmutableList(),
                        subtitle = secSubtitle,
                    ),
                )
            }
        }
        return CustomHomeSectionsPayload(
            replaceDefault = replaceDefault,
            heroItems = heroItems,
            sections = sections,
        )
    }

    private fun mapHomeShelfItem(
        serverId: ServerId,
        itemObj: JsonObject,
        defaultType: PluginItemType,
    ): PluginShelfItem? {
        val eyebrow = itemObj.str("eyebrow")?.trim()?.takeIf { it.isNotEmpty() }
        val subtitleOverride = itemObj.str("subtitleOverride")?.trim()?.takeIf { it.isNotEmpty() }
        return when (defaultType) {
            PluginItemType.PLAYLIST -> mapPlaylist(serverId, itemObj)?.let { playlist ->
                PluginShelfItem.PlaylistItem(
                    playlist = playlist,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride
                        ?: playlist.comment?.takeIf { it.isNotBlank() }
                        ?: playlist.owner?.takeIf { it.isNotBlank() },
                )
            }
            PluginItemType.ALBUM -> mapAlbum(serverId, itemObj)?.let { album ->
                PluginShelfItem.AlbumItem(album = album, eyebrow = eyebrow)
            }
            PluginItemType.PODCAST -> mapPodcast(serverId, itemObj)?.let { podcast ->
                PluginShelfItem.PodcastItem(
                    podcast = podcast,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride
                        ?: podcast.host.takeIf { it.isNotBlank() }
                        ?: podcast.category.takeIf { it.isNotBlank() },
                )
            }
            PluginItemType.SONG -> mapSong(serverId, itemObj)?.let { song ->
                PluginShelfItem.SongItem(
                    song = song,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride ?: song.displayArtist.takeIf { it.isNotBlank() },
                )
            }
            PluginItemType.PODCAST_EPISODE -> mapPodcastEpisode(serverId, itemObj)?.let { episode ->
                PluginShelfItem.SongItem(
                    song = episode,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride
                        ?: episode.albumTitle?.takeIf { it.isNotBlank() }
                        ?: episode.displayArtist.takeIf { it.isNotBlank() },
                )
            }
            PluginItemType.ARTIST -> mapArtist(serverId, itemObj)?.let { artist ->
                PluginShelfItem.ArtistItem(
                    artist = artist,
                    eyebrow = eyebrow,
                    subtitleOverride = subtitleOverride,
                )
            }
        }
    }

    suspend fun createPlaylist(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        request: PluginPlaylistCreateRequest,
        capabilities: SourceCapabilities,
        codeBundle: PluginCodeBundle? = null,
    ): Playlist {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "createPlaylist",
            args = buildJsonArray {
                add(
                    buildJsonObject {
                        put("title", JsonPrimitive(request.title))
                        request.description?.let { put("description", JsonPrimitive(it)) }
                        put("isPrivate", JsonPrimitive(request.isPrivate))
                    },
                )
            },
            codeBundle = codeBundle,
        )
        val obj = raw as? JsonObject
            ?: throw PluginScriptException("createPlaylist returned empty result")
        if (obj.bool("ok") == false) {
            throw PluginScriptException(obj.str("message") ?: "createPlaylist failed")
        }
        val sheetObj = (obj["playlist"] as? JsonObject) ?: (obj["sheetItem"] as? JsonObject) ?: obj
        val fallback = Playlist(
            id = sheetObj.str("id")?.takeIf { it.isNotBlank() } ?: "pl_${clockMs()}",
            serverId = serverId,
            name = request.title,
            comment = request.description,
            isPublic = !request.isPrivate,
            songCount = 0,
            isReadOnly = !capabilities.supportsPlaylistEditTracks,
        )
        return mapPlaylist(
            serverId = serverId,
            raw = sheetObj,
            isReadOnly = !capabilities.supportsPlaylistEditTracks,
            fallback = fallback,
        ) ?: fallback
    }

    suspend fun deletePlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        codeBundle: PluginCodeBundle? = null,
    ) {
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "deletePlaylist",
            args = buildJsonArray { add(restorePlaylistPayload(playlist)) },
            codeBundle = codeBundle,
        )
        assertMutationSucceeded(raw, methodName = "deletePlaylist")
    }

    suspend fun addSongsToPlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        codeBundle: PluginCodeBundle? = null,
    ) {
        if (songs.isEmpty()) return
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "addSongsToPlaylist",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(restoreSongPayload(it)) } })
            },
            codeBundle = codeBundle,
        )
        assertMutationSucceeded(raw, methodName = "addSongsToPlaylist")
    }

    suspend fun removeSongsFromPlaylist(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        playlist: Playlist,
        songs: List<Song>,
        codeBundle: PluginCodeBundle? = null,
    ) {
        if (songs.isEmpty()) return
        val raw = callMethod(
            pluginId = pluginId,
            scriptCode = scriptCode,
            userVariables = userVariables,
            methodPath = "removeSongsFromPlaylist",
            args = buildJsonArray {
                add(restorePlaylistPayload(playlist))
                add(buildJsonArray { songs.forEach { add(restoreSongPayload(it)) } })
            },
            codeBundle = codeBundle,
        )
        assertMutationSucceeded(raw, methodName = "removeSongsFromPlaylist")
    }

    suspend fun getAvailableQualities(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        song: Song,
        supportsQualityCatalog: Boolean,
        codeBundle: PluginCodeBundle? = null,
    ): ImmutableList<AudioQualityTier> {
        if (supportsQualityCatalog) {
            val raw = callMethod(
                pluginId = pluginId,
                scriptCode = scriptCode,
                userVariables = userVariables,
                methodPath = "getAvailableQualities",
                args = buildJsonArray { add(restoreSongPayload(song)) },
                codeBundle = codeBundle,
            )
            val parsed = parseQualityTierList(raw)
            if (parsed.isNotEmpty()) {
                return parsed.toImmutableList()
            }
        }
        return extractQualitiesFromPayload(song.sourcePayloadJson).toImmutableList()
    }

    private fun extractArrayAndIsEnd(raw: JsonElement): Pair<JsonArray, Boolean> = when (raw) {
        is JsonArray -> raw to true
        is JsonObject -> {
            val arr = (raw["data"] as? JsonArray)
                ?: (raw["episodes"] as? JsonArray)
                ?: (raw["podcasts"] as? JsonArray)
                ?: (raw["musicList"] as? JsonArray)
                ?: (raw["items"] as? JsonArray)
                ?: (raw["list"] as? JsonArray)
                ?: JsonArray(emptyList())
            val isEnd = raw.bool("isEnd") ?: true
            arr to isEnd
        }
        else -> JsonArray(emptyList()) to true
    }

    private fun parseMutationBooleanResult(
        raw: JsonElement,
        defaultValue: Boolean,
        methodName: String,
        valueKey: String,
    ): Boolean = when (raw) {
        is JsonPrimitive -> raw.booleanOrNull ?: defaultValue
        is JsonObject -> {
            if (raw.bool("ok") == false) {
                throw PluginScriptException(raw.str("message") ?: "$methodName failed")
            }
            raw.bool(valueKey)
                ?: if (valueKey == "saved") {
                    raw.bool("subscribed") ?: raw.bool("subed") ?: raw.bool("followed")
                } else {
                    null
                }
                ?: defaultValue
        }
        else -> defaultValue
    }

    private fun assertMutationSucceeded(raw: JsonElement, methodName: String) {
        when (raw) {
            is JsonPrimitive -> {
                if (raw.booleanOrNull == false) {
                    throw PluginScriptException("$methodName returned false")
                }
            }
            is JsonObject -> {
                if (raw.bool("ok") == false) {
                    throw PluginScriptException(raw.str("message") ?: "$methodName failed")
                }
            }
            else -> Unit
        }
    }

    private fun parseQualityTierList(element: JsonElement?): List<AudioQualityTier> {
        val rawKeys: List<String> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            is JsonObject -> {
                val nested = (element["qualities"] as? JsonArray) ?: (element["data"] as? JsonArray)
                if (nested != null) {
                    nested.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                } else {
                    element.entries.mapNotNull { (k, v) ->
                        if (v is JsonNull) null else k
                    }
                }
            }
            else -> emptyList()
        }
        val matched = rawKeys.mapNotNull { AudioQualityTier.fromWireKey(it) }.toSet()
        return AudioQualityTier.CEILING_ORDER.filter { it in matched }
    }

    internal fun extractQualitiesFromPayload(payloadJson: String?): List<AudioQualityTier> {
        val obj = parsePayloadObject(payloadJson)
        val elem = obj["qualities"] ?: obj["qualitys"] ?: return emptyList()
        return parseQualityTierList(elem)
    }

    /**
     * Synthesizes a native Listen Now Home feed (`heroItems` + `sections`) from optional
     * `getDailyRecommendPlaylists` (prepended when logged in) plus standard MusicFree
     * `getRecommendSheetsByTag` and `getTopLists` hooks without changing Listen Now UI.
     */
    suspend fun loadHomeFeed(
        pluginId: String,
        serverId: ServerId,
        scriptCode: String,
        userVariables: Map<String, String>,
        capabilities: SourceCapabilities,
        isLoggedIn: Boolean = false,
        codeBundle: PluginCodeBundle? = null,
    ): PluginHomeShelfFeed {
        val dailyPlaylists = if (capabilities.supportsDailyRecommendPlaylists &&
            (isLoggedIn || !capabilities.supportsUserAuth)
        ) {
            runCatching {
                getDailyRecommendPlaylists(pluginId, serverId, scriptCode, userVariables, codeBundle = codeBundle)
            }.getOrDefault(persistentListOf())
        } else {
            persistentListOf()
        }

        var recommendPlaylists = if (capabilities.supportsRecommendSheets) {
            runCatching {
                getRecommendSheetsByTag(
                    pluginId,
                    serverId,
                    scriptCode,
                    userVariables,
                    tag = null,
                    page = 1,
                    codeBundle = codeBundle,
                ).items
            }.getOrDefault(persistentListOf())
        } else {
            persistentListOf()
        }
        if (recommendPlaylists.isEmpty() && capabilities.supportsRecommendSheets) {
            val firstTag = runCatching {
                getRecommendSheetTags(pluginId, scriptCode, userVariables, codeBundle = codeBundle).pinned.firstOrNull()
            }.getOrNull()
            if (firstTag != null) {
                recommendPlaylists = runCatching {
                    getRecommendSheetsByTag(
                        pluginId,
                        serverId,
                        scriptCode,
                        userVariables,
                        tag = firstTag,
                        page = 1,
                        codeBundle = codeBundle,
                    ).items
                }.getOrDefault(persistentListOf())
            }
        }

        val topListGroups = if (capabilities.supportsTopLists) {
            runCatching {
                getTopLists(pluginId, serverId, scriptCode, userVariables, codeBundle = codeBundle)
            }.getOrDefault(persistentListOf())
        } else {
            persistentListOf()
        }

        val heroItems = ArrayList<PluginShelfItem>()
        val sections = ArrayList<PluginHomeShelfSection>()
        val dailyPlaylistIds = HashSet<String>()

        if (dailyPlaylists.isNotEmpty()) {
            dailyPlaylists.forEach { dailyPlaylistIds.add(it.id) }
            for (sheet in dailyPlaylists.take(HERO_CARD_LIMIT)) {
                heroItems.add(
                    PluginShelfItem.PlaylistItem(
                        playlist = sheet,
                        eyebrow = null,
                        subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                            ?: sheet.owner?.takeIf { it.isNotBlank() },
                    ),
                )
            }
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_daily_playlists",
                    title = "每日推荐歌单",
                    items = dailyPlaylists.take(SHELF_ITEM_LIMIT).map { sheet ->
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                                ?: sheet.owner?.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        }

        val dedupedRecommend = recommendPlaylists.filter { it.id !in dailyPlaylistIds }
        if (dedupedRecommend.isNotEmpty()) {
            val remainingHeroSlots = (HERO_CARD_LIMIT - heroItems.size).coerceAtLeast(0)
            if (remainingHeroSlots > 0) {
                for (sheet in dedupedRecommend.take(remainingHeroSlots)) {
                    heroItems.add(
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            eyebrow = "精选推荐",
                            subtitleOverride = sheet.comment?.takeIf { it.isNotBlank() }
                                ?: sheet.owner?.takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
            val shelfSheets = dedupedRecommend.take(SHELF_ITEM_LIMIT)
            sections.add(
                PluginHomeShelfSection(
                    id = "plugin_recommend_sheets",
                    title = "推荐歌单",
                    items = shelfSheets.map { sheet ->
                        PluginShelfItem.PlaylistItem(
                            playlist = sheet,
                            subtitleOverride = sheet.owner?.takeIf { it.isNotBlank() },
                        )
                    }.toImmutableList(),
                ),
            )
        } else if (heroItems.isEmpty() && topListGroups.isNotEmpty()) {
            val heroCharts = topListGroups.first().items.take(HERO_CARD_LIMIT)
            for (chart in heroCharts) {
                heroItems.add(
                    PluginShelfItem.PlaylistItem(
                        playlist = chart,
                        eyebrow = topListGroups.first().title,
                        subtitleOverride = chart.comment?.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }

        topListGroups.forEachIndexed { idx, group ->
            val items = group.items.take(SHELF_ITEM_LIMIT)
            if (items.isNotEmpty()) {
                sections.add(
                    PluginHomeShelfSection(
                        id = "plugin_toplist_$idx",
                        title = group.title,
                        items = items.map { chart ->
                            PluginShelfItem.PlaylistItem(
                                playlist = chart,
                                subtitleOverride = chart.comment?.takeIf { it.isNotBlank() },
                            )
                        }.toImmutableList(),
                    ),
                )
            }
        }

        if (capabilities.supportsRecommendPodcasts) {
            val recommendPodcasts = runCatching {
                getRecommendPodcasts(
                    pluginId = pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    page = 1,
                    codeBundle = codeBundle,
                ).items
            }.getOrDefault(persistentListOf())
            if (recommendPodcasts.isNotEmpty()) {
                sections.add(
                    PluginHomeShelfSection(
                        id = "plugin_recommend_podcasts",
                        title = "推荐播客",
                        items = recommendPodcasts.take(SHELF_ITEM_LIMIT).map { podcast ->
                            PluginShelfItem.PodcastItem(
                                podcast = podcast,
                                subtitleOverride = podcast.host.takeIf { it.isNotBlank() }
                                    ?: podcast.category.takeIf { it.isNotBlank() },
                            )
                        }.toImmutableList(),
                    ),
                )
            }
        }

        if (capabilities.supportsCustomHomeSections) {
            val customHome = runCatching {
                fetchCustomHomeSections(
                    pluginId = pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = userVariables,
                    codeBundle = codeBundle,
                )
            }.getOrNull()
            if (customHome != null && (customHome.sections.isNotEmpty() || customHome.heroItems.isNotEmpty())) {
                if (customHome.replaceDefault) {
                    val effectiveHero = customHome.heroItems.take(HERO_CARD_LIMIT).ifEmpty { heroItems }
                    return PluginHomeShelfFeed(
                        heroItems = effectiveHero.toImmutableList(),
                        sections = customHome.sections.toImmutableList(),
                        dailyRecommendPlaylists = dailyPlaylists,
                    )
                }
                if (heroItems.isEmpty() && customHome.heroItems.isNotEmpty()) {
                    heroItems.addAll(customHome.heroItems.take(HERO_CARD_LIMIT))
                }
                val existingIndexById = HashMap<String, Int>(sections.size)
                sections.forEachIndexed { idx, sec -> existingIndexById[sec.id] = idx }
                for (customSection in customHome.sections) {
                    val existingIdx = existingIndexById[customSection.id]
                    if (existingIdx != null) {
                        sections[existingIdx] = customSection
                    } else {
                        existingIndexById[customSection.id] = sections.size
                        sections.add(customSection)
                    }
                }
            }
        }

        return PluginHomeShelfFeed(
            heroItems = heroItems.toImmutableList(),
            sections = sections.toImmutableList(),
            dailyRecommendPlaylists = dailyPlaylists,
        )
    }

    fun resolveArtwork(
        coverArtId: String,
        sizePx: Int? = null,
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        userVariables: Map<String, String> = emptyMap(),
        storageLookup: (String) -> String? = { null },
    ): ResolvedArtworkMedia? {
        val normalizedUrl = normalizeHttpUrl(coverArtId) ?: return null
        val sizedUrl = PluginRequestHeadersMatcher.substituteArtworkSize(normalizedUrl, sizePx)
        val matchedHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = sizedUrl,
            kind = PluginRequestHeaderKind.IMAGE,
            rules = requestHeaders,
            userVariables = userVariables,
            storageLookup = storageLookup,
        )
        return ResolvedArtworkMedia(url = sizedUrl, headers = matchedHeaders)
    }

    suspend fun callMethod(
        pluginId: String,
        scriptCode: String,
        userVariables: Map<String, String>,
        methodPath: String,
        args: JsonArray,
        codeBundle: PluginCodeBundle? = null,
    ): JsonElement {
        val varsJson = json.encodeToString(userVariables)
        val storageJson = encryptedStorage?.getSnapshotJson(pluginId) ?: "{}"
        val eval = jsEngine.evaluate(
            PluginJsEvalRequest(
                pluginId = pluginId,
                mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                scriptCode = codeBundle?.entryCode ?: scriptCode,
                methodPath = methodPath,
                argsJson = json.encodeToString(JsonArray.serializer(), args),
                userVariablesJson = varsJson,
                storageJson = storageJson,
                language = languageProvider(),
                entryModulePath = codeBundle?.entryModulePath,
                packageModules = codeBundle?.packageModules.orEmpty(),
                packageLocalesJson = codeBundle?.packageLocalesJson,
                limits = limits,
            ),
        )
        if (!eval.storagePatchJson.isNullOrBlank()) {
            try {
                encryptedStorage?.applyPatchJson(pluginId, eval.storagePatchJson)
            } catch (quotaErr: IllegalArgumentException) {
                if (eval.ok) {
                    throw PluginScriptException(
                        message = quotaErr.message ?: "Plugin storage quota exceeded",
                        errorCode = "STORAGE_QUOTA_EXCEEDED",
                        cause = quotaErr,
                    )
                }
            }
        }
        if (!eval.ok) {
            val msg = eval.errorMessage ?: "Plugin method '$methodPath' failed"
            val structuredCode = PluginErrorCode.fromWireKey(eval.errorCode)
            if (structuredCode != null) {
                throw PluginSourceException(code = structuredCode, message = msg)
            }
            throw PluginScriptException(
                message = msg,
                errorCode = eval.errorCode,
            )
        }
        val rawText = eval.resultJson?.takeIf { it.isNotBlank() } ?: return JsonNull
        return runCatching { json.parseToJsonElement(rawText) }.getOrDefault(JsonNull)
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
                val optLabel = optObj.str("label")?.takeIf { it.isNotBlank() } ?: optVal.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                PluginVariableOption(value = optVal, label = optLabel)
            }.orEmpty()
            val safeHelpUrl = o.str("helpUrl")?.trim()?.takeIf { url ->
                url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
            }
            PluginUserVariableSpec(
                key = key,
                name = name,
                hint = o.str("hint"),
                secret = effectiveSecret,
                type = resolvedType,
                options = options,
                helpUrl = safeHelpUrl,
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
            supportsAuthStatus = "getAuthStatus" in methods,
            supportsLogout = "logout" in methods,
        )
    }

    private fun parseRequestPolicy(obj: JsonObject?): PluginRequestPolicy {
        if (obj == null) return PluginRequestPolicy.DEFAULT
        return PluginRequestPolicy.createClamped(
            maxConcurrentRequests = obj.int("maxConcurrentRequests"),
            minRequestIntervalMs = obj.long("minRequestIntervalMs"),
            respectRetryAfter = obj.bool("respectRetryAfter"),
            allowPreload = obj.bool("allowPreload"),
            allowDownload = obj.bool("allowDownload"),
        )
    }

    private fun parseNetworkPolicy(obj: JsonObject?): PluginNetworkPolicy {
        if (obj == null) return PluginNetworkPolicy.UNRESTRICTED
        return PluginNetworkPolicy(
            allowedHosts = obj.strList("allowedHosts"),
            allowPrivateNetwork = obj.bool("allowPrivateNetwork") ?: false,
        ).normalized()
    }

    private data class ParsedExtensionSpecs(
        val librarySections: List<PluginLibrarySectionSpec>,
        val hiddenLibraryCategories: List<String>,
        val customSearchTabs: List<PluginCustomSearchTab>,
        val warnings: List<String>,
        val errors: List<String>,
    )

    private fun parseRawLibrarySections(array: JsonArray?): List<ManifestLibrarySection> {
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

    private fun parseRawCustomSearchTabs(array: JsonArray?): List<ManifestCustomSearchTab> {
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

    private fun parseExtensionSpecs(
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

    private fun parseRawRequestHeaders(array: JsonArray?): List<PluginRequestHeaderRule> {
        if (array == null || array.isEmpty()) return emptyList()
        val out = ArrayList<PluginRequestHeaderRule>(array.size)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val hosts = obj.strList("hosts")
            val kinds = obj.strList("kinds")
                .mapNotNull { PluginRequestHeaderKind.fromWireKey(it) }
                .toSet()
            val headers = parseStringMap(obj["headers"] as? JsonObject)
            out.add(PluginRequestHeaderRule(hosts = hosts, kinds = kinds, headers = headers))
        }
        return out
    }

    internal fun mapSong(
        serverId: ServerId,
        raw: JsonObject,
        defaultAlbum: Album? = null,
        defaultTrackNumber: Int? = null,
    ): Song? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val parsedArtists = parseArtistRefs(raw["artists"] as? JsonArray)
        val artistName = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: parsedArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
            ?: defaultAlbum?.displayArtist
            ?: "Unknown Artist"
        val artistId = raw.str("artistId") ?: parsedArtists.firstOrNull()?.id ?: defaultAlbum?.artistId
        val albumTitle = raw.str("album") ?: defaultAlbum?.title
        val albumId = raw.str("albumId") ?: defaultAlbum?.id
        val artwork = normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: defaultAlbum?.coverArtId
        val rawDuration = raw.double("duration")
        val durationMs = when {
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > 36_000.0 -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }
        val artists = when {
            parsedArtists.isNotEmpty() -> parsedArtists.toImmutableList()
            !artistId.isNullOrBlank() -> persistentListOf(ArtistRef(id = artistId, name = artistName))
            else -> persistentListOf()
        }

        return Song(
            id = id,
            serverId = serverId,
            title = title,
            albumId = albumId,
            albumTitle = albumTitle,
            displayArtist = artistName,
            artistId = artistId,
            artists = artists,
            coverArtId = artwork,
            trackNumber = raw.int("trackNumber") ?: defaultTrackNumber,
            durationMs = durationMs.coerceAtLeast(0L),
            year = raw.int("year"),
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun mapAlbum(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Album? = null,
    ): Album? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.title ?: return null
        val parsedArtists = parseArtistRefs(raw["artists"] as? JsonArray)
        val artist = (raw.str("artist") ?: raw.str("singer"))?.takeIf { it.isNotBlank() }
            ?: parsedArtists.takeIf { it.isNotEmpty() }?.joinToString(" / ") { it.name }
            ?: fallback?.displayArtist
            ?: ""
        val artistId = raw.str("artistId") ?: parsedArtists.firstOrNull()?.id ?: fallback?.artistId
        val artists = when {
            parsedArtists.isNotEmpty() -> parsedArtists.toImmutableList()
            fallback != null && fallback.artists.isNotEmpty() -> fallback.artists
            !artistId.isNullOrBlank() && artist.isNotBlank() ->
                persistentListOf(ArtistRef(id = artistId, name = artist))
            else -> persistentListOf()
        }
        val artwork = normalizeHttpUrl(raw.str("artwork") ?: raw.str("coverImg") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val year = raw.str("date")?.take(4)?.toIntOrNull() ?: raw.int("year") ?: fallback?.year
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)

        return Album(
            id = id,
            serverId = serverId,
            title = title,
            displayArtist = artist,
            artistId = artistId,
            artists = artists,
            coverArtId = artwork,
            year = year,
            songCount = songCount,
            sourcePayloadJson = mergePayloadJson(raw, fallback?.sourcePayloadJson),
        )
    }

    private fun parseArtistRefs(array: JsonArray?): List<ArtistRef> {
        if (array == null || array.isEmpty()) return emptyList()
        val seenIds = HashSet<String>()
        val out = ArrayList<ArtistRef>(array.size)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            val id = (obj.str("id") ?: obj.str("artistId"))?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val name = (obj.str("name") ?: obj.str("title") ?: obj.str("artist"))?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            if (seenIds.add(id)) {
                out.add(ArtistRef(id = id, name = name))
            }
        }
        return out
    }

    internal fun mapArtist(
        serverId: ServerId,
        raw: JsonObject,
    ): Artist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = (raw.str("name") ?: raw.str("title"))?.takeIf { it.isNotBlank() } ?: return null
        val artwork = normalizeHttpUrl(raw.str("avatar") ?: raw.str("artwork") ?: raw.str("picUrl"))
        val albumCount = (raw.int("albumNum") ?: raw.int("albumCount") ?: raw.int("worksNum") ?: 0).coerceAtLeast(0)
        return Artist(
            id = id,
            serverId = serverId,
            name = name,
            albumCount = albumCount,
            coverArtId = artwork,
            artistImageUrl = artwork,
            sourcePayloadJson = encodePayloadSafely(raw),
        )
    }

    internal fun mapPlaylist(
        serverId: ServerId,
        raw: JsonObject,
        isTopList: Boolean = false,
        isReadOnly: Boolean = true,
        fallback: Playlist? = null,
    ): Playlist? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val name = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: fallback?.name ?: return null
        val artwork = normalizeHttpUrl(raw.str("coverImg") ?: raw.str("artwork") ?: raw.str("picUrl"))
            ?: fallback?.coverArtId
        val comment = raw.str("description") ?: raw.str("copywriter") ?: fallback?.comment
        val owner = raw.str("artist") ?: raw.str("createUserName") ?: fallback?.owner
        val songCount = (raw.int("worksNum") ?: raw.int("songCount") ?: raw.int("trackCount") ?: fallback?.songCount ?: 0)
            .coerceAtLeast(0)

        return Playlist(
            id = id,
            serverId = serverId,
            name = name,
            comment = comment,
            owner = owner,
            isPublic = raw.bool("isPrivate")?.let { !it } ?: fallback?.isPublic ?: true,
            songCount = songCount,
            coverArtId = artwork,
            isSmart = isTopList,
            isReadOnly = isReadOnly,
            sourcePayloadJson = mergePayloadJson(raw, fallback?.sourcePayloadJson),
        )
    }

    internal fun mapPodcast(
        serverId: ServerId,
        raw: JsonObject,
        fallback: Podcast? = null,
    ): Podcast? {
        val id = raw.str("id")?.takeIf { it.isNotBlank() } ?: fallback?.id ?: return null
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() }
            ?: fallback?.title
            ?: return null
        val djObj = raw["dj"] as? JsonObject
        val host = (
            raw.str("host")
                ?: raw.str("author")
                ?: raw.str("artist")
                ?: djObj?.let { it.str("nickname") ?: it.str("name") }
                ?: raw.str("dj")
            )?.takeIf { it.isNotBlank() }
            ?: fallback?.host
            ?: ""
        val hostId = raw.str("hostId")
            ?: djObj?.let { it.str("userId") ?: it.str("id") }
            ?: fallback?.hostId
        val description = (
            raw.str("description")
                ?: raw.str("desc")
                ?: raw.str("summary")
            ) ?: fallback?.description ?: ""
        val category = raw.str("category") ?: fallback?.category ?: ""
        val coverArt = normalizeCoverUrl(
            raw.str("artwork")
                ?: raw.str("coverImg")
                ?: raw.str("picUrl")
                ?: raw.str("coverUrl"),
        ) ?: fallback?.coverArt
        val episodeCount = (
            raw.int("episodeCount")
                ?: raw.int("programCount")
                ?: raw.int("worksNum")
                ?: fallback?.episodeCount
                ?: 0
            ).coerceAtLeast(0)
        val subscriberCount = (
            raw.long("subscriberCount")
                ?: raw.long("subCount")
                ?: fallback?.subscriberCount
                ?: 0L
            ).coerceAtLeast(0L)
        val playCount = (raw.long("playCount") ?: fallback?.playCount ?: 0L).coerceAtLeast(0L)
        val latestEpisodeTimeMs = (
            raw.long("latestEpisodeTimeMs")
                ?: raw.long("lastUpdateTime")
                ?: raw.long("lastProgramCreateTime")
            )?.takeIf { it > 0L } ?: fallback?.latestEpisodeTimeMs
        val subscribed = raw.bool("subscribed") ?: raw.bool("subed") ?: fallback?.subscribed ?: false

        return Podcast(
            id = id,
            title = title,
            host = host,
            hostId = hostId,
            description = description,
            category = category,
            coverArt = coverArt,
            episodeCount = episodeCount,
            subscriberCount = subscriberCount,
            playCount = playCount,
            latestEpisodeTimeMs = latestEpisodeTimeMs,
            subscribed = subscribed,
            sourcePayloadJson = mergePayloadJson(raw, fallback?.sourcePayloadJson),
            serverId = serverId,
        )
    }

    internal fun mapPodcastEpisode(
        serverId: ServerId,
        raw: JsonObject,
        defaultPodcast: Podcast? = null,
        defaultTrackNumber: Int? = null,
    ): Song? {
        val rawIdField = raw.str("id")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitEpisodeId = raw.str("episodeId")?.trim()?.takeIf { it.isNotEmpty() }
        val canonicalEpisodeId = explicitEpisodeId
            ?: rawIdField?.removePrefix(PODCAST_EPISODE_ID_PREFIX)?.takeIf { it.isNotEmpty() }
            ?: return null
        val songId = when {
            rawIdField != null && rawIdField.startsWith(PODCAST_EPISODE_ID_PREFIX) -> rawIdField
            rawIdField != null -> "$PODCAST_EPISODE_ID_PREFIX$rawIdField"
            canonicalEpisodeId.startsWith(PODCAST_EPISODE_ID_PREFIX) -> canonicalEpisodeId
            else -> "$PODCAST_EPISODE_ID_PREFIX$canonicalEpisodeId"
        }
        val title = (raw.str("title") ?: raw.str("name"))?.takeIf { it.isNotBlank() } ?: return null
        val djObj = raw["dj"] as? JsonObject
        val host = (
            raw.str("artist")
                ?: raw.str("host")
                ?: raw.str("author")
                ?: djObj?.let { it.str("nickname") ?: it.str("name") }
                ?: raw.str("dj")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.host?.takeIf { it.isNotBlank() }
            ?: ""
        val hostId = raw.str("hostId")
            ?: raw.str("artistId")
            ?: djObj?.let { it.str("userId") ?: it.str("id") }
            ?: defaultPodcast?.hostId
        val podcastId = (
            raw.str("podcastId")
                ?: raw.str("radioId")
                ?: raw.str("albumId")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.id
        val podcastTitle = (
            raw.str("podcastTitle")
                ?: raw.str("podcastName")
                ?: raw.str("album")
            )?.takeIf { it.isNotBlank() }
            ?: defaultPodcast?.title
        val artwork = normalizeCoverUrl(
            raw.str("artwork")
                ?: raw.str("coverUrl")
                ?: raw.str("coverImg")
                ?: raw.str("picUrl"),
        ) ?: defaultPodcast?.coverArt

        val explicitDurationMs = raw.long("durationMs")?.takeIf { it > 0L }
        val rawDuration = raw.double("duration")
        val durationMs = when {
            explicitDurationMs != null -> explicitDurationMs
            rawDuration == null || rawDuration <= 0.0 -> 0L
            rawDuration > MAX_PODCAST_DURATION_SECONDS -> rawDuration.roundToLong()
            else -> (rawDuration * 1_000.0).roundToLong()
        }.coerceAtLeast(0L)

        val episodeDescription = (
            raw.str("episodeDescription")
                ?: raw.str("description")
                ?: raw.str("desc")
            )?.trim().orEmpty()
        val publishedAtEpochMs = (
            raw.long("publishedAtEpochMs")
                ?: raw.long("publishedAt")
                ?: raw.long("scheduledPublishTime")
                ?: raw.long("createTime")
            )?.takeIf { it > 0L }
        val episodeNumber = (raw.int("episodeNumber") ?: raw.int("serialNum"))
            ?.takeIf { it in 1 until MAX_VALID_EPISODE_NUMBER }
        val playCount = (raw.long("playCount") ?: raw.long("listenerCount"))?.takeIf { it >= 0L }

        val mergedPayload = LinkedHashMap<String, JsonElement>(raw.size + 10)
        mergedPayload.putAll(raw)
        mergedPayload["__weiloxMediaType"] = JsonPrimitive(PODCAST_EPISODE_MEDIA_TYPE)
        mergedPayload["mediaType"] = JsonPrimitive(PODCAST_EPISODE_MEDIA_TYPE)
        mergedPayload["id"] = JsonPrimitive(songId)
        mergedPayload["episodeId"] = JsonPrimitive(canonicalEpisodeId)
        podcastId?.let { mergedPayload["podcastId"] = JsonPrimitive(it) }
        podcastTitle?.let { mergedPayload["podcastTitle"] = JsonPrimitive(it) }
        if (episodeDescription.isNotEmpty()) {
            mergedPayload["episodeDescription"] = JsonPrimitive(episodeDescription)
        }
        publishedAtEpochMs?.let { mergedPayload["publishedAtEpochMs"] = JsonPrimitive(it) }
        episodeNumber?.let { mergedPayload["episodeNumber"] = JsonPrimitive(it) }
        playCount?.let { mergedPayload["playCount"] = JsonPrimitive(it) }

        val artists = if (!hostId.isNullOrBlank() && host.isNotBlank()) {
            persistentListOf(ArtistRef(id = hostId, name = host))
        } else {
            persistentListOf()
        }

        return Song(
            id = songId,
            serverId = serverId,
            title = title,
            albumId = podcastId,
            albumTitle = podcastTitle,
            displayArtist = host,
            artistId = hostId,
            artists = artists,
            coverArtId = artwork,
            trackNumber = episodeNumber ?: raw.int("trackNumber") ?: defaultTrackNumber,
            durationMs = durationMs,
            playCount = playCount ?: 0L,
            createdAtEpochMs = publishedAtEpochMs,
            sourcePayloadJson = encodePayloadSafely(JsonObject(mergedPayload)),
        )
    }

    internal fun restorePodcastPayload(podcast: Podcast): JsonObject {
        val base = parsePayloadObject(podcast.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(podcast.id))
        merged.putIfAbsent("title", JsonPrimitive(podcast.title))
        if (podcast.host.isNotBlank()) merged.putIfAbsent("host", JsonPrimitive(podcast.host))
        podcast.hostId?.let { merged.putIfAbsent("hostId", JsonPrimitive(it)) }
        if (podcast.description.isNotBlank()) merged.putIfAbsent("description", JsonPrimitive(podcast.description))
        if (podcast.category.isNotBlank()) merged.putIfAbsent("category", JsonPrimitive(podcast.category))
        podcast.coverArt?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    private fun restoreCollectionTargetPayload(
        targetId: String,
        targetPayloadJson: String?,
    ): JsonObject {
        val base = parsePayloadObject(targetPayloadJson)
        if (base.isEmpty()) {
            return buildJsonObject { put("id", JsonPrimitive(targetId)) }
        }
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(targetId))
        return JsonObject(merged)
    }

    private fun normalizeCoverUrl(raw: String?): String? =
        normalizeHttpUrl(raw)?.let { PluginRequestHeadersMatcher.substituteArtworkSize(it, null) }

    internal fun restoreSongPayload(song: Song): JsonObject {
        val base = parsePayloadObject(song.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(song.id))
        merged.putIfAbsent("title", JsonPrimitive(song.title))
        merged.putIfAbsent("artist", JsonPrimitive(song.displayArtist))
        song.albumTitle?.let { merged.putIfAbsent("album", JsonPrimitive(it)) }
        song.albumId?.let { merged.putIfAbsent("albumId", JsonPrimitive(it)) }
        song.artistId?.let { merged.putIfAbsent("artistId", JsonPrimitive(it)) }
        song.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        if (song.durationMs > 0L) {
            merged.putIfAbsent("duration", JsonPrimitive(song.durationMs / 1_000.0))
        }
        return JsonObject(merged)
    }

    internal fun restoreAlbumPayload(album: Album): JsonObject {
        val base = parsePayloadObject(album.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(album.id))
        merged.putIfAbsent("title", JsonPrimitive(album.title))
        merged.putIfAbsent("artist", JsonPrimitive(album.displayArtist))
        album.coverArtId?.let { merged.putIfAbsent("artwork", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    internal fun restoreArtistPayload(artist: Artist): JsonObject {
        val base = parsePayloadObject(artist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(artist.id))
        merged.putIfAbsent("name", JsonPrimitive(artist.name))
        artist.coverArtId?.let { merged.putIfAbsent("avatar", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    internal fun restorePlaylistPayload(playlist: Playlist): JsonObject {
        val base = parsePayloadObject(playlist.sourcePayloadJson)
        val merged = LinkedHashMap<String, JsonElement>(base)
        merged.putIfAbsent("id", JsonPrimitive(playlist.id))
        merged.putIfAbsent("title", JsonPrimitive(playlist.name))
        playlist.coverArtId?.let {
            merged.putIfAbsent("coverImg", JsonPrimitive(it))
            merged.putIfAbsent("artwork", JsonPrimitive(it))
        }
        playlist.comment?.let { merged.putIfAbsent("description", JsonPrimitive(it)) }
        return JsonObject(merged)
    }

    private fun parsePayloadObject(payloadJson: String?): Map<String, JsonElement> {
        if (payloadJson.isNullOrBlank()) return emptyMap()
        return runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrDefault(emptyMap())
    }

    private fun mergePayloadJson(raw: JsonObject, fallbackPayloadJson: String?): String {
        val fallbackMap = parsePayloadObject(fallbackPayloadJson)
        if (fallbackMap.isEmpty()) return encodePayloadSafely(raw)
        val merged = LinkedHashMap<String, JsonElement>(fallbackMap.size + raw.size)
        merged.putAll(fallbackMap)
        for ((key, value) in raw) {
            if (value !is JsonNull) {
                merged[key] = value
            }
        }
        return encodePayloadSafely(JsonObject(merged))
    }

    internal fun encodePayloadSafely(raw: JsonObject): String {
        val direct = json.encodeToString(JsonObject.serializer(), raw)
        if (direct.length <= MAX_SOURCE_PAYLOAD_CHARS) return direct

        // 1. Strip bulky nested track lists (> 16 items) while keeping scalars and small objects.
        val working = LinkedHashMap<String, JsonElement>(raw.size)
        for ((key, value) in raw) {
            if (value !is JsonArray || value.size <= 16) {
                working[key] = value
            }
        }
        var encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded

        // 2. Truncate oversized non-essential string fields (e.g. huge HTML Show Notes) in-place
        // so useful prefixes remain intact as valid JSON strings before dropping fields completely.
        var truncatedStrings = false
        for (key in working.keys.toList()) {
            if (key in PROTECTED_PAYLOAD_KEYS) continue
            val prim = working[key] as? JsonPrimitive ?: continue
            if (prim.isString && prim.content.length > TRUNCATED_NON_ESSENTIAL_STRING_CHARS) {
                working[key] = JsonPrimitive(prim.content.take(TRUNCATED_NON_ESSENTIAL_STRING_CHARS))
                truncatedStrings = true
            }
        }
        if (truncatedStrings) {
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }

        // 3. Iteratively drop non-protected keys from largest to smallest while strictly keeping
        // valid JSON syntax and all identity/routing/podcast keys.
        val removableBySizeDesc = working.entries
            .filter { (key, _) -> key !in PROTECTED_PAYLOAD_KEYS }
            .map { (key, value) ->
                val approxChars = json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(key)).length +
                    json.encodeToString(JsonElement.serializer(), value).length + 2
                key to approxChars
            }
            .sortedByDescending { it.second }

        var estimatedLength = encoded.length
        for ((key, approxChars) in removableBySizeDesc) {
            if (estimatedLength <= MAX_SOURCE_PAYLOAD_CHARS) break
            working.remove(key)
            estimatedLength -= approxChars
        }
        encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
        if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded

        for ((key, _) in removableBySizeDesc) {
            if (!working.containsKey(key)) continue
            working.remove(key)
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }

        // 4. Pathological fallback: clamp oversized protected values while keeping valid JSON syntax.
        for (cap in intArrayOf(2_048, 256)) {
            for (key in working.keys.toList()) {
                val value = working[key] ?: continue
                val prim = value as? JsonPrimitive
                working[key] = if (prim != null && prim.isString) {
                    if (prim.content.length > cap) JsonPrimitive(prim.content.take(cap)) else prim
                } else if (prim != null) {
                    prim
                } else {
                    val str = json.encodeToString(JsonElement.serializer(), value)
                    if (str.length > cap) JsonPrimitive(str.take(cap)) else value
                }
            }
            encoded = json.encodeToString(JsonObject.serializer(), JsonObject(working))
            if (encoded.length <= MAX_SOURCE_PAYLOAD_CHARS) return encoded
        }
        return "{}"
    }

    private fun parseRecommendTag(obj: JsonObject?): PluginRecommendTag? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: id
        return PluginRecommendTag(id = id, title = title)
    }

    private fun extractDeclaredDomains(sourceCode: String, inspectRoot: JsonObject): List<String> {
        val domains = LinkedHashSet<String>()
        (inspectRoot["webAuth"] as? JsonObject)?.let { web ->
            web.strList("cookieDomains").forEach { raw ->
                val normalized = extractHost(raw)
                    ?: raw.trim().substringAfter("://").substringBefore('/').substringBefore(':').trimStart('.').lowercase(Locale.ROOT)
                if (normalized.isNotEmpty()) domains.add(normalized)
            }
            web.str("loginUrl")?.let { extractHost(it)?.let(domains::add) }
        }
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
        (inspectRoot["webAuth"] as? JsonObject)?.let { web ->
            web.strList("cookieDomains").forEach { raw ->
                val normalized = extractHost(raw)
                    ?: raw.trim().substringAfter("://").substringBefore('/').substringBefore(':').trimStart('.').lowercase(Locale.ROOT)
                if (normalized.isNotEmpty()) domains.add(normalized)
            }
            web.str("loginUrl")?.let { extractHost(it)?.let(domains::add) }
        }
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

    private fun extractHost(url: String): String? = runCatching {
        URI(url.trim()).host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() && it.contains('.') }
    }.getOrNull()

    companion object {
        const val DEFAULT_HOST_VERSION: String = GeneratedPluginHostBuildInfo.HOST_VERSION_NAME
        private const val DEFAULT_STREAM_TTL_MS: Long = 10 * 60 * 1000L
        private const val MAX_SOURCE_PAYLOAD_CHARS: Int = 65_536
        private const val TRUNCATED_NON_ESSENTIAL_STRING_CHARS: Int = 4_096
        private val PROTECTED_PAYLOAD_KEYS: Set<String> = setOf(
            "__weiloxMediaType",
            "mediaType",
            "episodeId",
            "podcastId",
            "podcastTitle",
            "id",
            "songmid",
            "hash",
            "copyrightId",
            "mediaKey",
            "lxSource",
            "source",
            "platform",
        )
        private const val MAX_DECLARED_DOMAINS: Int = 24
        private const val MAX_SEARCH_SUGGESTIONS: Int = 20
        private const val HERO_CARD_LIMIT: Int = 6
        private const val SHELF_ITEM_LIMIT: Int = 20
        private const val MAX_PODCAST_DURATION_SECONDS: Double = 86_400.0
        private const val MAX_VALID_EPISODE_NUMBER: Int = 1_000_000_000
        private val URL_REGEX = Regex("""https?://[A-Za-z0-9._-]+(?::\d+)?(?:/[^\s"'`<>)]*)?""")

        fun currentHostLanguageTag(locale: Locale = Locale.getDefault()): String {
            val lang = locale.language.lowercase(Locale.ROOT)
            val country = locale.country.uppercase(Locale.ROOT)
            return when {
                lang == "zh" && (country == "TW" || country == "HK" || country == "MO") -> "zh-TW"
                lang == "zh" -> "zh-CN"
                lang == "en" -> "en"
                lang.isNotEmpty() && country.isNotEmpty() -> "$lang-$country"
                lang.isNotEmpty() -> lang
                else -> "en"
            }
        }

        internal fun parseStructuredLyricLines(element: JsonElement?): List<PluginStructuredLyricLine> {
            val array = element as? JsonArray ?: return emptyList()
            val out = ArrayList<PluginStructuredLyricLine>(array.size)
            for (elem in array) {
                val obj = elem as? JsonObject ?: continue
                val startMs = (obj.long("startMs") ?: obj.long("start") ?: obj.long("time") ?: continue)
                    .coerceAtLeast(0L)
                val rawWords = obj["words"] as? JsonArray
                val parsedWords = ArrayList<PluginStructuredLyricWord>()
                if (rawWords != null) {
                    for (wElem in rawWords) {
                        val wObj = wElem as? JsonObject ?: continue
                        val wText = wObj.str("text") ?: wObj.str("word") ?: continue
                        val wStart = (wObj.long("startMs") ?: wObj.long("start") ?: startMs).coerceAtLeast(0L)
                        val wEnd = (
                            wObj.long("endMs")
                                ?: wObj.long("end")
                                ?: wObj.long("duration")?.let { wStart + it }
                                ?: wStart
                            ).coerceAtLeast(wStart)
                        parsedWords.add(PluginStructuredLyricWord(startMs = wStart, endMs = wEnd, text = wText))
                    }
                }
                val explicitText = obj.str("text").orEmpty()
                val effectiveText = explicitText.ifEmpty { parsedWords.joinToString("") { it.text } }
                if (effectiveText.isBlank() && parsedWords.isEmpty()) continue
                val endMs = (
                    obj.long("endMs")
                        ?: obj.long("end")
                        ?: obj.long("duration")?.let { startMs + it }
                        ?: parsedWords.lastOrNull()?.endMs
                        ?: startMs
                    ).coerceAtLeast(startMs)
                val translation = (obj.str("translation") ?: obj.str("tlyric"))?.takeIf { it.isNotBlank() }
                out.add(
                    PluginStructuredLyricLine(
                        startMs = startMs,
                        endMs = endMs,
                        text = effectiveText,
                        translation = translation,
                        words = parsedWords,
                    ),
                )
            }
            return out
        }

        internal fun buildDeterministicPluginId(prefix: String, rawName: String): String {
            val normalized = rawName.trim().lowercase(Locale.ROOT)
            val asciiSlug = normalized
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(24)
            return if (asciiSlug.length >= 3) {
                "${prefix}_$asciiSlug"
            } else {
                "${prefix}_${sha256Hex(normalized).take(12)}"
            }
        }

        internal fun sha256Hex(text: String): String = sha256BytesHex(text.toByteArray(Charsets.UTF_8))

        internal fun sha256BytesHex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        internal fun encodeLocalesJson(locales: Map<String, Map<String, String>>): String? {
            if (locales.isEmpty()) return null
            val root = buildJsonObject {
                for ((lang, dict) in locales) {
                    put(
                        lang,
                        buildJsonObject {
                            for ((k, v) in dict) {
                                put(k, JsonPrimitive(v))
                            }
                        },
                    )
                }
            }
            return Json.encodeToString(JsonObject.serializer(), root)
        }

        internal fun translateWithLocales(
            raw: String?,
            locales: Map<String, Map<String, String>>,
            language: String,
        ): String? {
            val text = raw?.takeIf { it.isNotEmpty() } ?: return null
            if (locales.isEmpty()) return text
            val normTarget = normalizeLocaleTag(language).lowercase(Locale.ROOT)
            val baseTarget = normTarget.substringBefore('-')
            var prefixMatch: Map<String, String>? = null
            var exactMatch: Map<String, String>? = null
            for ((lang, dict) in locales) {
                val normKey = lang.trim().lowercase(Locale.ROOT).replace('_', '-')
                if (normKey == normTarget) {
                    exactMatch = dict
                    break
                }
                if (normKey == baseTarget || normKey.substringBefore('-') == baseTarget) {
                    if (prefixMatch == null) prefixMatch = dict
                }
            }
            val selected = exactMatch ?: prefixMatch ?: return text
            return selected[text] ?: text
        }

        private fun normalizeLocaleTag(raw: String): String {
            val s = raw.trim().replace('_', '-')
            if (s.isEmpty()) return "en"
            val lower = s.lowercase(Locale.ROOT)
            return when {
                lower == "zh" || lower.startsWith("zh-") -> {
                    if ("tw" in lower || "hk" in lower || "hant" in lower) "zh-TW" else "zh-CN"
                }
                lower == "en" || lower.startsWith("en-") -> "en"
                else -> s
            }
        }

        internal fun normalizeHttpUrl(raw: String?): String? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return when {
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
                trimmed.startsWith("//") -> "https:$trimmed"
                else -> null
            }
        }

        internal fun parseStringMap(obj: JsonObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for ((k, v) in obj) {
                val prim = v as? JsonPrimitive ?: continue
                prim.contentOrNull?.let { out[k] = it }
            }
            return out
        }
    }
}

internal fun JsonObject.str(key: String): String? {
    val elem = this[key] ?: return null
    if (elem is JsonNull) return null
    val prim = elem as? JsonPrimitive ?: return null
    return prim.contentOrNull?.takeIf { it != "null" && it != "undefined" }
}

internal fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.intOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toInt()

internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.longOrNull ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toLong()

internal fun JsonObject.double(key: String): Double? =
    (this[key] as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.bool(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.orEmpty()
