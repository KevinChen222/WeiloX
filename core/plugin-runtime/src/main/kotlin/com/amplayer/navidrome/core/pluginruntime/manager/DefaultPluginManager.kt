package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginRequestHeadersMatcher
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PlaybackBackendMode
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHostVersionComparator
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPermissionDiff
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.PluginUpdateAvailability
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginVariableOption
import com.amplayer.navidrome.core.source.PluginVariableType
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamUrlResolver
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
private data class PersistedUserVarDto(
    val key: String,
    val name: String,
    val hint: String? = null,
    val secret: Boolean = false,
    val type: String? = null,
    val options: List<PluginVariableOption> = emptyList(),
    val helpUrl: String? = null,
)

@Serializable
private data class PersistedWebAuthDto(
    val loginUrl: String,
    val userAgent: String? = null,
    val cookieDomains: List<String> = emptyList(),
    val requiredCookies: List<String> = emptyList(),
    val captureCookies: List<String> = emptyList(),
    val targetCookieVariable: String? = null,
    val hint: String? = null,
)

@Serializable
private data class PersistedQrAuthDto(
    val pollIntervalMs: Long = PluginQrAuthSpec.DEFAULT_POLL_INTERVAL_MS,
    val hint: String? = null,
)

@Serializable
private data class PersistedAuthSpecDto(
    val userVariables: List<PersistedUserVarDto> = emptyList(),
    val webAuth: PersistedWebAuthDto? = null,
    val qrAuth: PersistedQrAuthDto? = null,
    val supportsAuthStatus: Boolean = false,
    val supportsLogout: Boolean = false,
)

@Serializable
private data class PersistedCapabilitiesDto(
    val playbackBackendMode: String = PlaybackBackendMode.MEDIA3_URL.name,
    val supportsDownload: Boolean = true,
    val supportsStreamCache: Boolean = false,
    val supportsPreload: Boolean = true,
    val supportsDsp: Boolean = true,
    val supportsFullCatalogSync: Boolean = false,
    val supportsSearch: Boolean = true,
    val supportsLyrics: Boolean = false,
    val supportsHomeFeed: Boolean = false,
    val supportsTopLists: Boolean = false,
    val supportsRecommendSheets: Boolean = false,
    val supportsImportLink: Boolean = false,
    val supportsUserAuth: Boolean = false,
    val supportsBitPerfectOutput: Boolean = true,
    val supportsCrossfade: Boolean = true,
    val attributionBrandLabel: String? = null,
    val supportsUserPlaylists: Boolean = false,
    val supportsUserLikedSongs: Boolean = false,
    val supportsUserSavedAlbums: Boolean = false,
    val supportsUserFollowedArtists: Boolean = false,
    val supportsUserRecentSongs: Boolean = false,
    val supportsDailyRecommendSongs: Boolean = false,
    val supportsDailyRecommendPlaylists: Boolean = false,
    val supportsPersonalFm: Boolean = false,
    val supportsSongLikeMutation: Boolean = false,
    val supportsCollectionSaveMutation: Boolean = false,
    val supportsPlaylistCreate: Boolean = false,
    val supportsPlaylistEditTracks: Boolean = false,
    val supportsPlaylistDelete: Boolean = false,
    val supportsQualityCatalog: Boolean = false,
    val supportsSearchSuggestions: Boolean = false,
    val supportsPlaylistRename: Boolean = false,
    val supportsPlaylistReorder: Boolean = false,
)

@Serializable
private data class PersistedLxInfoDto(
    val supportedSourceKeys: List<String> = emptyList(),
    val supportedQualitiesBySource: Map<String, List<String>> = emptyMap(),
)

@Serializable
private data class PersistedPluginRecordDto(
    val pluginId: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
    val description: String? = null,
    val srcUrl: String? = null,
    val kind: PluginKind = PluginKind.PRIMARY,
    val enabled: Boolean = true,
    val capabilities: PersistedCapabilitiesDto = PersistedCapabilitiesDto(),
    val supportedSearchTypes: List<String> = emptyList(),
    val declaredDomains: List<String> = emptyList(),
    val authSpec: PersistedAuthSpecDto = PersistedAuthSpecDto(),
    val requestPolicy: PluginRequestPolicy = PluginRequestPolicy.DEFAULT,
    val defaultAudioByteCachePolicy: String = StreamCachePolicy.ALLOW.name,
    val networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy.UNRESTRICTED,
    val requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
    val minHostVersion: String? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastUpdateCheckMs: Long = 0L,
    val availableUpdateVersion: String? = null,
    val attachedEnhancerId: String? = null,
    val lxInfo: PersistedLxInfoDto? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
)

private data class PluginUpdateHttpMeta(
    val etag: String? = null,
    val lastModified: String? = null,
)

@Serializable
private data class PluginRegistryFileDto(
    val version: Int = 1,
    val plugins: List<PersistedPluginRecordDto> = emptyList(),
)

private data class StreamCacheKey(
    val serverId: ServerId,
    val songId: String,
    val qualityTier: AudioQualityTier,
)

private data class StreamFlightKey(
    val serverId: ServerId,
    val songId: String,
    val qualityTier: AudioQualityTier,
    val forceRefresh: Boolean,
)

private data class LyricsFlightKey(
    val serverId: ServerId,
    val songId: String,
)

/**
 * Central coordinator implementing [PluginManager], [SourceRegistry], [StreamUrlResolver],
 * [ArtworkUrlResolver], and [PluginLyricsResolver] for user-imported MusicFree primary plugins
 * and optional LX Music v2.0+ enhancers.
 *
 * Metadata and JS scripts live in `noBackupFilesDir/weilox_plugins/` (zero secrets in plaintext
 * registry); cookies, `userVariables`, and auth profiles live in Keystore AES-GCM encrypted files.
 */
class DefaultPluginManager(
    private val fileStore: PluginEncryptedFileStore,
    private val jsEngine: PluginJsEngine,
    private val httpProxy: PluginHttpProxy,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val lxEnhancerAdapter: LxEnhancerAdapter,
    private val authCoordinator: PluginAuthCoordinator,
    private val snapshotCacheStore: PluginSnapshotCacheStore? = null,
    private val encryptedStorage: PluginEncryptedStorage? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : PluginManager,
    SourceRegistry,
    StreamUrlResolver,
    ArtworkUrlResolver,
    PluginLyricsResolver {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val mutationMutex = Mutex()
    private val recordsById = LinkedHashMap<String, InstalledPlugin>()
    private val updateHttpMetaById = ConcurrentHashMap<String, PluginUpdateHttpMeta>()
    private val pendingUpdateMetaBySha = ConcurrentHashMap<String, PluginUpdateHttpMeta>()
    private val codeById = ConcurrentHashMap<String, String>()
    private val sourcesByServerId = ConcurrentHashMap<ServerId, MusicSource>()
    private val streamCache = ConcurrentHashMap<StreamCacheKey, ResolvedStreamMedia>()
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streamFlights = ConcurrentHashMap<StreamFlightKey, Deferred<ResolvedStreamMedia?>>()
    private val lyricsFlights = ConcurrentHashMap<LyricsFlightKey, Deferred<PluginRawLyrics?>>()
    private val uninstallCleanupListeners = CopyOnWriteArraySet<PluginUninstallCleanupListener>()

    private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
    override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins.asStateFlow()

    private val _authRevision = MutableStateFlow(0L)
    override val authRevision: StateFlow<Long> = _authRevision.asStateFlow()

    private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf())
    override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

    @Volatile
    private var registryMigrationJob: Job? = null

    init {
        loadFromDisk()
    }

    internal suspend fun awaitRegistryMigration() {
        registryMigrationJob?.join()
    }

    // ==================== PluginManager ====================

    override suspend fun previewPluginFromSource(
        sourceCode: String,
        srcUrl: String?,
    ): Result<PluginPreviewInfo> = runCatching {
        val existingIds = mutationMutex.withLock { recordsById.keys.toSet() }
        musicFreeAdapter.inspectScript(
            sourceCode = sourceCode,
            srcUrl = srcUrl,
            existingPluginIds = existingIds,
        )
    }

    override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = runCatching {
        val (preview, meta) = fetchRemotePreviewWithMeta(url)
        if (meta.etag != null || meta.lastModified != null) {
            pendingUpdateMetaBySha[preview.sha256Digest] = meta
        }
        preview
    }

    private suspend fun fetchRemotePreviewWithMeta(
        url: String,
    ): Pair<PluginPreviewInfo, PluginUpdateHttpMeta> {
        val trimmedUrl = url.trim()
        require(trimmedUrl.startsWith("https://", ignoreCase = true) || trimmedUrl.startsWith("http://", ignoreCase = true)) {
            "Plugin URL must start with http:// or https://"
        }
        val response = httpProxy.execute(
            PluginHttpRequest(
                pluginId = "_installer",
                requestId = "install_${clockMs()}",
                method = "GET",
                url = trimmedUrl,
                responseType = "text",
                timeoutMs = 12_000L,
            ),
        )
        if (response.error != null || response.status !in 200..299) {
            error("Failed to download plugin script (HTTP ${response.status}): ${response.error ?: response.statusText}")
        }
        val body = response.bodyText?.takeIf { it.isNotBlank() }
            ?: error("Downloaded plugin script is empty")
        val preview = previewPluginFromSource(body, srcUrl = trimmedUrl).getOrThrow()
        val meta = PluginUpdateHttpMeta(
            etag = response.headers["etag"]?.trim()?.takeIf { it.isNotEmpty() },
            lastModified = response.headers["last-modified"]?.trim()?.takeIf { it.isNotEmpty() },
        )
        return preview to meta
    }

    override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = runCatching {
        mutationMutex.withLock {
            val now = clockMs()
            val existing = recordsById[preview.pluginId]
            val persistedAuth = if (existing != null) {
                authCoordinator.loadPersistedAuthState(preview.pluginId)
            } else {
                PluginAuthState()
            }
            val normalizedPolicy = preview.requestPolicy.normalized()
            val normalizedNetworkPolicy = preview.networkPolicy.normalized()
            val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) {
                normalizedPolicy.applyTo(preview.capabilities)
            } else {
                preview.capabilities
            }
            val pendingMeta = pendingUpdateMetaBySha.remove(preview.sha256Digest)
            if (pendingMeta != null) {
                updateHttpMetaById[preview.pluginId] = pendingMeta
            }
            val installed = InstalledPlugin(
                pluginId = preview.pluginId,
                serverId = ServerId.forPlugin(preview.pluginId),
                name = preview.name,
                author = preview.author,
                version = preview.version,
                description = preview.description,
                srcUrl = preview.srcUrl ?: existing?.srcUrl,
                kind = preview.kind,
                enabled = existing?.enabled ?: true,
                capabilities = effectiveCapabilities,
                supportedSearchTypes = preview.supportedSearchTypes,
                declaredDomains = preview.declaredDomains,
                authSpec = preview.authSpec,
                authState = persistedAuth,
                requestPolicy = normalizedPolicy,
                defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
                networkPolicy = normalizedNetworkPolicy,
                requestHeaders = preview.requestHeaders,
                minHostVersion = preview.minHostVersion,
                availableUpdateVersion = null,
                lastUpdateCheckMs = if (existing != null && preview.srcUrl != null) now else (existing?.lastUpdateCheckMs ?: 0L),
                attachedEnhancerId = existing?.attachedEnhancerId,
                lxEnhancerInfo = preview.lxEnhancerInfo,
                installedAtEpochMs = existing?.installedAtEpochMs ?: now,
                updatedAtEpochMs = now,
            )

            fileStore.writePlainText(scriptRelativePath(installed.pluginId), preview.sourceCode)
            codeById[installed.pluginId] = preview.sourceCode
            recordsById[installed.pluginId] = installed
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
            httpProxy.updatePluginNetworkPolicy(installed.pluginId, installed.networkPolicy)
            invalidateStreamsForServer(installed.serverId)
            cancelFlightsForServer(installed.serverId)
            persistRegistryLocked()
            rebuildPublishedStateLocked()

            PluginImportResult(
                plugin = installed,
                replacedExisting = existing != null,
                warnings = preview.warnings,
            )
        }
    }

    override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = runCatching {
        val current = mutationMutex.withLock { recordsById[pluginId] }
            ?: error("Plugin '$pluginId' is not installed")
        val srcUrl = current.srcUrl?.takeIf { it.isNotBlank() }
            ?: error("Plugin '${current.name}' has no update URL")
        val preview = previewPluginFromUrl(srcUrl).getOrThrow()
        confirmInstallPlugin(preview).getOrThrow()
    }

    override suspend fun checkPluginUpdateFromUrl(pluginId: String): Result<PluginUpdateResult> = runCatching {
        val (current, currentCode) = mutationMutex.withLock {
            val rec = recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
            rec to codeById[pluginId].orEmpty()
        }
        val srcUrl = current.srcUrl?.takeIf { it.isNotBlank() }
            ?: error("Plugin '${current.name}' has no update URL")
        val (preview, remoteMeta) = fetchRemotePreviewWithMeta(srcUrl)
        val currentDigest = MusicFreePluginAdapter.sha256Hex(currentCode.trim())
        val now = clockMs()

        if (preview.sha256Digest == currentDigest) {
            mutationMutex.withLock {
                if (remoteMeta.etag != null || remoteMeta.lastModified != null) {
                    updateHttpMetaById[pluginId] = remoteMeta
                }
                recordsById[pluginId]?.let { latest ->
                    recordsById[pluginId] = latest.copy(
                        availableUpdateVersion = null,
                        lastUpdateCheckMs = now,
                    )
                    persistRegistryLocked()
                    rebuildPublishedStateLocked()
                }
            }
            return@runCatching PluginUpdateResult.UpToDate
        }

        val diff = PluginPermissionDiff.compute(current, preview)
        if (remoteMeta.etag != null || remoteMeta.lastModified != null) {
            pendingUpdateMetaBySha[preview.sha256Digest] = remoteMeta
        }

        if (diff.requiresConfirmation) {
            mutationMutex.withLock {
                recordsById[pluginId]?.let { latest ->
                    recordsById[pluginId] = latest.copy(
                        availableUpdateVersion = preview.version?.takeIf { it.isNotBlank() }
                            ?: preview.sha256Digest.take(8),
                        lastUpdateCheckMs = now,
                    )
                    persistRegistryLocked()
                    rebuildPublishedStateLocked()
                }
            }
            PluginUpdateResult.RequiresConfirmation(preview = preview, diff = diff)
        } else {
            val imported = confirmInstallPlugin(preview).getOrThrow()
            PluginUpdateResult.Updated(imported.plugin)
        }
    }

    override suspend fun confirmPluginUpdate(preview: PluginPreviewInfo): Result<PluginImportResult> =
        confirmInstallPlugin(preview)

    override suspend fun checkPluginUpdates(force: Boolean): List<PluginUpdateAvailability> {
        val candidates = mutationMutex.withLock {
            recordsById.values.filter { !it.srcUrl.isNullOrBlank() }
        }
        if (candidates.isEmpty()) return emptyList()

        val results = ArrayList<PluginUpdateAvailability>(candidates.size)
        var registryDirty = false

        for (plugin in candidates) {
            val now = clockMs()
            val srcUrl = plugin.srcUrl?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            if (!force && plugin.lastUpdateCheckMs > 0L && (now - plugin.lastUpdateCheckMs) < UPDATE_CHECK_INTERVAL_MS) {
                results.add(
                    PluginUpdateAvailability(
                        pluginId = plugin.pluginId,
                        currentVersion = plugin.version,
                        availableVersion = plugin.availableUpdateVersion,
                        hasUpdate = plugin.hasAvailableUpdate,
                    ),
                )
                continue
            }

            val storedMeta = updateHttpMetaById[plugin.pluginId]
            val condHeaders = LinkedHashMap<String, String>()
            storedMeta?.etag?.let { condHeaders["If-None-Match"] = it }
            storedMeta?.lastModified?.let { condHeaders["If-Modified-Since"] = it }

            var notModified = false
            var shouldFetchBody = true
            if (condHeaders.isNotEmpty()) {
                val headResp = httpProxy.execute(
                    PluginHttpRequest(
                        pluginId = "_updater",
                        requestId = "upd_head_${plugin.pluginId}_$now",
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
                        // Transient network error: preserve previous availability without overwriting timestamp.
                        results.add(
                            PluginUpdateAvailability(
                                pluginId = plugin.pluginId,
                                currentVersion = plugin.version,
                                availableVersion = plugin.availableUpdateVersion,
                                hasUpdate = plugin.hasAvailableUpdate,
                            ),
                        )
                        continue
                    }
                }
            }

            if (notModified) {
                mutationMutex.withLock {
                    recordsById[plugin.pluginId]?.let { latest ->
                        recordsById[plugin.pluginId] = latest.copy(lastUpdateCheckMs = now)
                        registryDirty = true
                    }
                }
                results.add(
                    PluginUpdateAvailability(
                        pluginId = plugin.pluginId,
                        currentVersion = plugin.version,
                        availableVersion = plugin.availableUpdateVersion,
                        hasUpdate = plugin.hasAvailableUpdate,
                    ),
                )
                continue
            }

            if (!shouldFetchBody) continue

            val getResp = httpProxy.execute(
                PluginHttpRequest(
                    pluginId = "_updater",
                    requestId = "upd_get_${plugin.pluginId}_$now",
                    method = "GET",
                    url = srcUrl,
                    headers = condHeaders,
                    responseType = "text",
                    timeoutMs = 10_000L,
                    sendCookies = false,
                    saveResponseCookies = false,
                ),
            )
            if (getResp.status == 304) {
                mutationMutex.withLock {
                    recordsById[plugin.pluginId]?.let { latest ->
                        recordsById[plugin.pluginId] = latest.copy(lastUpdateCheckMs = now)
                        registryDirty = true
                    }
                }
                results.add(
                    PluginUpdateAvailability(
                        pluginId = plugin.pluginId,
                        currentVersion = plugin.version,
                        availableVersion = plugin.availableUpdateVersion,
                        hasUpdate = plugin.hasAvailableUpdate,
                    ),
                )
                continue
            }
            if (getResp.error != null || getResp.status !in 200..299 || getResp.bodyText.isNullOrBlank()) {
                results.add(
                    PluginUpdateAvailability(
                        pluginId = plugin.pluginId,
                        currentVersion = plugin.version,
                        availableVersion = plugin.availableUpdateVersion,
                        hasUpdate = plugin.hasAvailableUpdate,
                    ),
                )
                continue
            }

            val body = getResp.bodyText
            val currentCode = codeById[plugin.pluginId].orEmpty()
            val newSha = MusicFreePluginAdapter.sha256Hex(body.trim())
            val oldSha = MusicFreePluginAdapter.sha256Hex(currentCode.trim())
            val respMeta = PluginUpdateHttpMeta(
                etag = getResp.headers["etag"]?.trim()?.takeIf { it.isNotEmpty() },
                lastModified = getResp.headers["last-modified"]?.trim()?.takeIf { it.isNotEmpty() },
            )

            val availableVersion: String?
            if (newSha == oldSha) {
                if (respMeta.etag != null || respMeta.lastModified != null) {
                    updateHttpMetaById[plugin.pluginId] = respMeta
                }
                availableVersion = null
            } else {
                val inspected = runCatching {
                    musicFreeAdapter.inspectScript(
                        sourceCode = body,
                        srcUrl = srcUrl,
                        enforceMinHostVersion = false,
                    )
                }.getOrNull()
                val candidateVersion = inspected?.version?.trim()?.takeIf { it.isNotEmpty() }
                availableVersion = when {
                    candidateVersion != null -> {
                        if (PluginHostVersionComparator.isNewerVersion(candidateVersion, plugin.version)) {
                            candidateVersion
                        } else {
                            null
                        }
                    }
                    inspected != null -> newSha.take(8)
                    else -> null
                }
            }

            mutationMutex.withLock {
                recordsById[plugin.pluginId]?.let { latest ->
                    recordsById[plugin.pluginId] = latest.copy(
                        availableUpdateVersion = availableVersion,
                        lastUpdateCheckMs = now,
                    )
                    registryDirty = true
                }
            }
            results.add(
                PluginUpdateAvailability(
                    pluginId = plugin.pluginId,
                    currentVersion = plugin.version,
                    availableVersion = availableVersion,
                    hasUpdate = !availableVersion.isNullOrBlank(),
                ),
            )
        }

        if (registryDirty) {
            mutationMutex.withLock {
                persistRegistryLocked()
                rebuildPublishedStateLocked()
            }
        }
        return results
    }

    override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = runCatching {
        mutationMutex.withLock {
            val current = recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
            if (current.enabled == enabled) return@withLock
            if (!enabled) {
                jsEngine.cancelPluginTasks(pluginId)
                invalidateStreamsForServer(current.serverId)
                cancelFlightsForServer(current.serverId)
            }
            recordsById[pluginId] = current.copy(
                enabled = enabled,
                lxEnhancerInfo = current.lxEnhancerInfo?.copy(enabled = enabled),
                updatedAtEpochMs = clockMs(),
            )
            persistRegistryLocked()
            rebuildPublishedStateLocked()
        }
    }

    override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = runCatching {
        val removedServerId = mutationMutex.withLock {
            val removed = recordsById.remove(pluginId) ?: return@withLock null
            jsEngine.cancelPluginTasks(pluginId)
            httpProxy.removePluginPolicy(pluginId)
            httpProxy.removePluginNetworkPolicy(pluginId)
            invalidateStreamsForServer(removed.serverId)
            cancelFlightsForServer(removed.serverId)
            codeById.remove(pluginId)
            updateHttpMetaById.remove(pluginId)
            fileStore.deletePlainFile(scriptRelativePath(pluginId))
            authCoordinator.clearAllAuthData(pluginId)
            encryptedStorage?.clear(pluginId)
            fileStore.deletePluginDirectory(pluginId)
            snapshotCacheStore?.clearPlugin(pluginId)

            // Detach from any primary plugin referencing this enhancer.
            if (removed.isLxEnhancer) {
                for ((id, plugin) in recordsById.entries.toList()) {
                    if (plugin.attachedEnhancerId == pluginId) {
                        recordsById[id] = plugin.copy(attachedEnhancerId = null, updatedAtEpochMs = clockMs())
                    }
                }
            }
            persistRegistryLocked()
            rebuildPublishedStateLocked()
            removed.serverId
        }
        if (removedServerId != null) {
            for (listener in uninstallCleanupListeners) {
                runCatching { listener.onPluginUninstalled(pluginId, removedServerId) }
            }
        }
    }

    override suspend fun attachEnhancer(
        primaryPluginId: String,
        enhancerPluginId: String?,
    ): Result<Unit> = runCatching {
        mutationMutex.withLock {
            val primary = recordsById[primaryPluginId]
                ?: error("Primary plugin '$primaryPluginId' is not installed")
            require(primary.isPrimarySource) { "Plugin '$primaryPluginId' is not a primary source" }
            if (enhancerPluginId != null) {
                val enhancer = recordsById[enhancerPluginId]
                    ?: error("LX enhancer '$enhancerPluginId' is not installed")
                require(enhancer.isLxEnhancer) { "Plugin '$enhancerPluginId' is not an LX enhancer" }
            }
            recordsById[primaryPluginId] = primary.copy(
                attachedEnhancerId = enhancerPluginId,
                updatedAtEpochMs = clockMs(),
            )
            invalidateStreamsForServer(primary.serverId)
            persistRegistryLocked()
            rebuildPublishedStateLocked()
        }
    }

    override suspend fun getUserVariables(pluginId: String): Map<String, String> =
        authCoordinator.getUserVariables(pluginId)

    override suspend fun saveUserVariables(
        pluginId: String,
        values: Map<String, String>,
    ): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.saveUserVariables(pluginId, code, plugin.authSpec, values)
        invalidateStreamsForServer(plugin.serverId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        require(plugin.authSpec.hasQrAuth) { "Plugin '${plugin.name}' does not support QR login" }
        authCoordinator.startQrLogin(pluginId, code)
    }

    override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val (pollResult, updatedState) = authCoordinator.pollQrLogin(pluginId, code, plugin.authSpec, key)
        if (updatedState != null) {
            invalidateStreamsForServer(plugin.serverId)
            updateAuthState(
                pluginId = pluginId,
                state = updatedState,
                forceBumpRevision = pollResult.status == PluginQrStatus.AUTHORIZED,
            )
        }
        pollResult
    }

    override suspend fun submitWebAuthCookies(
        pluginId: String,
        cookiesByDomain: Map<String, Map<String, String>>,
        rawCookieHeader: String?,
    ): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.submitWebAuthCookies(
            pluginId = pluginId,
            scriptCode = code,
            authSpec = plugin.authSpec,
            cookiesByDomain = cookiesByDomain,
            rawCookieHeader = rawCookieHeader,
        )
        invalidateStreamsForServer(plugin.serverId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.refreshAuthStatus(pluginId, code, plugin.authSpec)
        updateAuthState(pluginId, state, forceBumpRevision = false)
        state
    }

    override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.logoutPlugin(pluginId, code, plugin.authSpec)
        invalidateStreamsForServer(plugin.serverId)
        snapshotCacheStore?.clearPlugin(pluginId)
        updateAuthState(pluginId, state, forceBumpRevision = true)
        state
    }

    override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
        mutationMutex.withLock {
            recordsById.values.map { plugin ->
                val localScriptSource = if (includeLocalScripts && plugin.srcUrl.isNullOrBlank()) {
                    codeById[plugin.pluginId]?.takeIf { it.isNotBlank() }
                        ?: fileStore.readPlainText(scriptRelativePath(plugin.pluginId))?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                // Strictly ZERO cookies, tokens, or userVariables exported regardless of includeLocalScripts.
                PluginBackupEntry(
                    pluginId = plugin.pluginId,
                    name = plugin.name,
                    srcUrl = plugin.srcUrl,
                    version = plugin.version,
                    enabled = plugin.enabled,
                    attachedEnhancerId = plugin.attachedEnhancerId,
                    kind = plugin.kind,
                    localScriptSource = localScriptSource,
                )
            }
        }

    override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = runCatching {
        var restored = 0
        // Install enhancers first so primary sources can re-attach them cleanly.
        val ordered = entries.sortedBy { if (it.kind == PluginKind.LX_ENHANCER) 0 else 1 }
        for (entry in ordered) {
            val existing = mutationMutex.withLock { recordsById[entry.pluginId] }
            var effectivePluginId = existing?.pluginId ?: entry.pluginId
            if (existing == null) {
                val importedFromUrl = if (!entry.srcUrl.isNullOrBlank()) {
                    previewPluginFromUrl(entry.srcUrl!!)
                        .mapCatching { preview -> confirmInstallPlugin(preview).getOrThrow() }
                        .getOrNull()
                } else {
                    null
                }
                val imported = importedFromUrl ?: if (!entry.localScriptSource.isNullOrBlank()) {
                    previewPluginFromSource(
                        sourceCode = entry.localScriptSource!!,
                        srcUrl = entry.srcUrl?.takeIf { it.isNotBlank() },
                    )
                        .mapCatching { preview -> confirmInstallPlugin(preview).getOrThrow() }
                        .getOrNull()
                } else {
                    null
                }
                if (imported != null) {
                    effectivePluginId = imported.plugin.pluginId
                    restored++
                    if (!entry.enabled) {
                        setPluginEnabled(effectivePluginId, enabled = false)
                    }
                }
            }
            if (!entry.attachedEnhancerId.isNullOrBlank() && entry.kind == PluginKind.PRIMARY) {
                runCatching { attachEnhancer(effectivePluginId, entry.attachedEnhancerId) }
            }
        }
        restored
    }

    // ==================== PluginSnapshotStorageController ====================

    override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> =
        snapshotCacheStore?.getSnapshotCacheUsageByServer().orEmpty()

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
        snapshotCacheStore?.clearSnapshotCache(serverId) ?: 0L

    override fun registerPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.add(listener)
    }

    override fun unregisterPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.remove(listener)
    }

    override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadHomeFeed(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveHomeFeed(pluginId, scope, feed)
    }

    override suspend fun loadDailyRecommendSongsSnapshot(
        serverId: ServerId,
    ): PluginSnapshotEntry<PluginDailyRecommendSongs>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadDailyRecommendSongs(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveDailyRecommendSongsSnapshot(
        serverId: ServerId,
        daily: PluginDailyRecommendSongs,
    ) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveDailyRecommendSongs(pluginId, scope, daily)
    }

    override suspend fun loadUserPlaylistsSnapshot(
        serverId: ServerId,
    ): PluginSnapshotEntry<PluginUserPlaylistsPage>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadUserPlaylists(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveUserPlaylists(pluginId, scope, page)
    }

    override suspend fun loadUserSavedAlbumsSnapshot(
        serverId: ServerId,
    ): PluginSnapshotEntry<PluginCatalogPage<Album>>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadSavedAlbums(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveSavedAlbums(pluginId, scope, page)
    }

    override suspend fun loadUserFollowedArtistsSnapshot(
        serverId: ServerId,
    ): PluginSnapshotEntry<PluginCatalogPage<Artist>>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadFollowedArtists(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveFollowedArtists(pluginId, scope, page)
    }

    override suspend fun loadUserLikedSongsSnapshot(
        serverId: ServerId,
    ): PluginSnapshotEntry<PluginCatalogPage<Song>>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadLikedSongs(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveLikedSongs(pluginId, scope, page)
    }

    override suspend fun loadRecentlyPlayedItems(
        serverId: ServerId,
    ): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return null
        return snapshotCacheStore?.loadRecentCollectionsSnapshot(pluginId, scope)?.toSnapshotEntry()
    }

    override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.recordRecentCollection(pluginId, scope, item)
    }

    override suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {
        val (pluginId, scope) = resolvePluginAndAccountScope(serverId) ?: return
        snapshotCacheStore?.saveRecentCollections(pluginId, scope, items)
    }

    // ==================== PluginSessionIsolator ====================

    override fun onActiveSourceSwitched(nextServerId: ServerId?) {
        val keepPluginId = nextServerId?.pluginIdOrNull
        for (pluginId in codeById.keys.toList()) {
            if (pluginId != keepPluginId) {
                jsEngine.cancelPluginTasks(pluginId)
                cancelFlightsForServer(ServerId.forPlugin(pluginId))
            }
        }
    }

    // ==================== SourceRegistry ====================

    override fun getSource(serverId: ServerId): MusicSource? = sourcesByServerId[serverId]

    // ==================== StreamUrlResolver ====================

    override fun supports(serverId: ServerId): Boolean =
        serverId.isPluginId && sourcesByServerId.containsKey(serverId)

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
    ): ResolvedStreamMedia? {
        val source = sourcesByServerId[song.serverId] ?: return null
        val cacheKey = StreamCacheKey(song.serverId, song.id, qualityTier)
        if (!forceRefresh) {
            val cached = streamCache[cacheKey]
            if (cached != null && !cached.isExpiredAt(clockMs())) {
                return cached
            }
        } else {
            streamCache.remove(cacheKey)
        }

        val flightKey = StreamFlightKey(
            serverId = song.serverId,
            songId = song.id,
            qualityTier = qualityTier,
            forceRefresh = forceRefresh,
        )
        val flight = streamFlights.compute(flightKey) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                flightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        val resolved = source.resolveStream(
                            song = song,
                            qualityTier = qualityTier,
                            forceRefresh = forceRefresh,
                        )
                        if (resolved != null) {
                            streamCache[cacheKey] = resolved
                        }
                        resolved
                    } finally {
                        streamFlights.remove(flightKey)
                    }
                }
            }
        }!!
        return flight.await()
    }

    override fun invalidateCachedStream(serverId: ServerId, songId: String) {
        streamCache.keys.removeIf { it.serverId == serverId && it.songId == songId }
    }

    // ==================== ArtworkUrlResolver ====================

    override suspend fun resolveArtwork(
        serverId: ServerId,
        coverArtId: String,
        sizePx: Int?,
    ): ResolvedArtworkMedia? {
        val source = sourcesByServerId[serverId]
        if (source != null) {
            return source.resolveArtwork(coverArtId, sizePx)
        }
        // Fallback for direct plugin HTTPS artwork URLs even if plugin was disabled while browsing cache.
        return musicFreeAdapter.resolveArtwork(coverArtId, sizePx = sizePx)
    }

    // ==================== PluginLyricsResolver ====================

    override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? {
        if (!song.serverId.isPluginId) return null
        val source = sourcesByServerId[song.serverId] ?: return null
        val flightKey = LyricsFlightKey(song.serverId, song.id)
        val flight = lyricsFlights.compute(flightKey) { _, existing ->
            if (existing != null && existing.isActive) {
                existing
            } else {
                flightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        source.fetchRawLyrics(song)
                    } finally {
                        lyricsFlights.remove(flightKey)
                    }
                }
            }
        }!!
        return flight.await()
    }

    // ==================== Internal Helpers ====================

    private fun resolvePluginAndAccountScope(serverId: ServerId): Pair<String, String>? {
        val pluginId = serverId.pluginIdOrNull ?: return null
        val authState = _installedPlugins.value.firstOrNull { it.pluginId == pluginId }?.authState
            ?: authCoordinator.loadPersistedAuthState(pluginId)
        return pluginId to PluginSnapshotCacheStore.accountScopeKey(authState)
    }

    private fun invalidateStreamsForServer(serverId: ServerId) {
        streamCache.keys.removeIf { it.serverId == serverId }
    }

    private fun cancelFlightsForServer(serverId: ServerId) {
        for ((key, deferred) in streamFlights.entries.toList()) {
            if (key.serverId == serverId) {
                streamFlights.remove(key, deferred)
                deferred.cancel()
            }
        }
        for ((key, deferred) in lyricsFlights.entries.toList()) {
            if (key.serverId == serverId) {
                lyricsFlights.remove(key, deferred)
                deferred.cancel()
            }
        }
    }

    private suspend fun requirePluginAndCode(pluginId: String): Pair<InstalledPlugin, String> =
        mutationMutex.withLock {
            val plugin = recordsById[pluginId] ?: error("Plugin '$pluginId' is not installed")
            val code = codeById[pluginId] ?: error("Plugin script for '$pluginId' is missing")
            plugin to code
        }

    private suspend fun updateAuthState(
        pluginId: String,
        state: PluginAuthState,
        forceBumpRevision: Boolean = false,
    ) {
        mutationMutex.withLock {
            val current = recordsById[pluginId] ?: return
            val changed = current.authState.loggedIn != state.loggedIn ||
                current.authState.account != state.account
            recordsById[pluginId] = current.copy(authState = state, updatedAtEpochMs = clockMs())
            rebuildPublishedStateLocked()
            if (forceBumpRevision || changed) {
                _authRevision.value = _authRevision.value + 1L
            }
        }
    }

    private fun loadFromDisk() {
        val raw = fileStore.readPlainText(REGISTRY_RELATIVE_PATH) ?: return
        val fileDto = runCatching {
            json.decodeFromString(PluginRegistryFileDto.serializer(), raw)
        }.getOrNull() ?: return

        recordsById.clear()
        codeById.clear()
        updateHttpMetaById.clear()
        for (dto in fileDto.plugins) {
            val code = fileStore.readPlainText(scriptRelativePath(dto.pluginId)) ?: continue
            val authState = authCoordinator.loadPersistedAuthState(dto.pluginId)
            val installed = dto.toDomain(authState)
            recordsById[installed.pluginId] = installed
            codeById[installed.pluginId] = code
            if (dto.etag != null || dto.lastModified != null) {
                updateHttpMetaById[installed.pluginId] = PluginUpdateHttpMeta(
                    etag = dto.etag,
                    lastModified = dto.lastModified,
                )
            }
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
            httpProxy.updatePluginNetworkPolicy(installed.pluginId, installed.networkPolicy)
        }
        rebuildPublishedStateLocked()

        if (fileDto.version < CURRENT_REGISTRY_VERSION && recordsById.isNotEmpty()) {
            val candidates = recordsById.values.mapNotNull { plugin ->
                val script = codeById[plugin.pluginId] ?: return@mapNotNull null
                Triple(plugin.pluginId, plugin.srcUrl, script)
            }
            if (candidates.isNotEmpty()) {
                val previousVersion = fileDto.version.coerceAtMost(CURRENT_REGISTRY_VERSION - 1)
                registryMigrationJob = flightScope.launch {
                    silentlyReinspectLegacyPlugins(candidates, fallbackVersion = previousVersion)
                }
            }
        }
    }

    /**
     * Silently re-inspects installed scripts when migrating `registry.json` to [CURRENT_REGISTRY_VERSION]
     * so already-installed plugins discover newly added capability flags and decoupled
     * `defaultAudioByteCachePolicy` automatically without re-importing or touching Keystore-encrypted
     * cookies, `userVariables`, or auth state.
     */
    private suspend fun silentlyReinspectLegacyPlugins(
        candidates: List<Triple<String, String?, String>>,
        fallbackVersion: Int = LEGACY_REGISTRY_VERSION,
    ) {
        var allSucceeded = true
        var anyUpdated = false
        for ((pluginId, srcUrl, scriptCode) in candidates) {
            val preview = runCatching {
                musicFreeAdapter.inspectScript(
                    sourceCode = scriptCode,
                    srcUrl = srcUrl,
                    enforceMinHostVersion = false,
                )
            }.getOrNull()
            if (preview == null) {
                allSucceeded = false
                continue
            }
            mutationMutex.withLock {
                val latest = recordsById[pluginId] ?: return@withLock
                if (codeById[pluginId] != scriptCode) return@withLock
                val normalizedPolicy = preview.requestPolicy.normalized()
                val normalizedNetworkPolicy = preview.networkPolicy.normalized()
                val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) {
                    normalizedPolicy.applyTo(preview.capabilities)
                } else {
                    preview.capabilities
                }
                recordsById[pluginId] = latest.copy(
                    name = preview.name,
                    author = preview.author ?: latest.author,
                    version = preview.version ?: latest.version,
                    description = preview.description ?: latest.description,
                    srcUrl = preview.srcUrl ?: latest.srcUrl,
                    kind = preview.kind,
                    capabilities = effectiveCapabilities,
                    supportedSearchTypes = preview.supportedSearchTypes,
                    declaredDomains = preview.declaredDomains,
                    authSpec = preview.authSpec,
                    requestPolicy = normalizedPolicy,
                    defaultAudioByteCachePolicy = preview.defaultAudioByteCachePolicy,
                    networkPolicy = normalizedNetworkPolicy,
                    requestHeaders = preview.requestHeaders,
                    minHostVersion = preview.minHostVersion,
                    lxEnhancerInfo = preview.lxEnhancerInfo?.copy(
                        pluginId = latest.pluginId,
                        enabled = latest.enabled,
                    ),
                    updatedAtEpochMs = clockMs(),
                )
                httpProxy.updatePluginPolicy(pluginId, normalizedPolicy)
                httpProxy.updatePluginNetworkPolicy(pluginId, normalizedNetworkPolicy)
                anyUpdated = true
            }
        }
        mutationMutex.withLock {
            if (anyUpdated) {
                rebuildPublishedStateLocked()
            }
            if (allSucceeded) {
                persistRegistryLocked(version = CURRENT_REGISTRY_VERSION)
            } else if (anyUpdated) {
                persistRegistryLocked(version = fallbackVersion)
            }
        }
    }

    private fun persistRegistryLocked(version: Int = CURRENT_REGISTRY_VERSION) {
        val dto = PluginRegistryFileDto(
            version = version,
            plugins = recordsById.values.map { plugin ->
                plugin.toDto(updateHttpMetaById[plugin.pluginId])
            },
        )
        fileStore.writePlainText(
            REGISTRY_RELATIVE_PATH,
            json.encodeToString(PluginRegistryFileDto.serializer(), dto),
        )
    }

    private fun rebuildPublishedStateLocked() {
        val list = recordsById.values.toList()
        _installedPlugins.value = list.toImmutableList()

        val nextSources = LinkedHashMap<ServerId, MusicSource>()
        for (plugin in list) {
            if (!plugin.isPrimarySource || !plugin.enabled) continue
            val code = codeById[plugin.pluginId] ?: continue
            nextSources[plugin.serverId] = ManagedPluginMusicSource(
                pluginSnapshot = plugin,
                scriptCode = code,
            )
        }
        sourcesByServerId.clear()
        sourcesByServerId.putAll(nextSources)
        _sources.value = nextSources.values.toImmutableList()
    }

    private fun resolveAttachedEnhancer(
        primaryPluginId: String,
    ): Triple<PluginLxEnhancerInfo, String, StreamCachePolicy>? {
        val primary = recordsById[primaryPluginId] ?: return null
        val enhancerId = primary.attachedEnhancerId ?: return null
        val enhancer = recordsById[enhancerId] ?: return null
        if (!enhancer.enabled || !enhancer.isLxEnhancer) return null
        val info = enhancer.lxEnhancerInfo ?: return null
        val code = codeById[enhancerId] ?: return null
        return Triple(info, code, enhancer.defaultAudioByteCachePolicy)
    }

    private inner class ManagedPluginMusicSource(
        private val pluginSnapshot: InstalledPlugin,
        private val scriptCode: String,
    ) : MusicSource {
        override val serverId: ServerId = pluginSnapshot.serverId
        override val displayName: String = pluginSnapshot.name
        override val capabilities: SourceCapabilities = pluginSnapshot.capabilities
        override val supportedSearchTypes: ImmutableSet<PluginSearchType> = pluginSnapshot.supportedSearchTypes

        private fun vars(): Map<String, String> = authCoordinator.getUserVariables(pluginSnapshot.pluginId)

        private fun accountScope(): String = PluginSnapshotCacheStore.accountScopeKey(pluginSnapshot.authState)

        private fun isScopeStillActive(scopeBefore: String): Boolean =
            resolvePluginAndAccountScope(serverId)?.second == scopeBefore

        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.loadHomeFeed(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    capabilities = capabilities,
                    isLoggedIn = pluginSnapshot.authState.loggedIn,
                )
            }.onSuccess { feed ->
                if (!feed.isEmpty && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveHomeFeed(pluginSnapshot.pluginId, scopeBefore, feed)
                }
            }
        }

        override suspend fun search(
            query: String,
            type: PluginSearchType,
            page: Int,
        ): Result<PluginSearchResult> = runCatching {
            musicFreeAdapter.search(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                query = query,
                type = type,
                page = page,
            )
        }

        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> = runCatching {
            musicFreeAdapter.getAlbumInfo(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                album = album,
                page = page,
            )
        }

        override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> = runCatching {
            musicFreeAdapter.getAlbumSongs(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                album = album,
                page = page,
            )
        }

        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
            if (playlist.isSmart && capabilities.supportsTopLists) {
                getTopListDetail(playlist, page).recoverCatching {
                    musicFreeAdapter.getMusicSheetInfo(
                        pluginId = pluginSnapshot.pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = vars(),
                        playlist = playlist,
                        page = page,
                    )
                }
            } else {
                runCatching {
                    musicFreeAdapter.getMusicSheetInfo(
                        pluginId = pluginSnapshot.pluginId,
                        serverId = serverId,
                        scriptCode = scriptCode,
                        userVariables = vars(),
                        playlist = playlist,
                        page = page,
                    )
                }
            }

        override suspend fun getPlaylistSongs(playlist: Playlist, page: Int): Result<PluginCatalogPage<Song>> =
            getPlaylistDetail(playlist = playlist, page = page).map { detail ->
                PluginCatalogPage(
                    items = detail.songs,
                    page = detail.page.page,
                    isEnd = detail.songsIsEnd,
                )
            }

        override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> = runCatching {
            musicFreeAdapter.getArtistDetail(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                artist = artist,
                page = page,
            )
        }

        override suspend fun getArtistWorks(
            artist: Artist,
            type: PluginSearchType,
            page: Int,
        ): Result<PluginSearchResult> = runCatching {
            musicFreeAdapter.getArtistWorks(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                artist = artist,
                type = type,
                page = page,
            )
        }

        override suspend fun getArtistAlbums(
            artist: Artist,
            page: Int,
        ): Result<PluginCatalogPage<Album>> = runCatching {
            musicFreeAdapter.getArtistAlbums(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                artist = artist,
                page = page,
            )
        }

        override suspend fun getArtistSongs(
            artist: Artist,
            page: Int,
        ): Result<PluginCatalogPage<Song>> = runCatching {
            musicFreeAdapter.getArtistSongs(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                artist = artist,
                page = page,
            )
        }

        override suspend fun getSearchSuggestions(query: String): Result<ImmutableList<String>> {
            if (!capabilities.supportsSearchSuggestions) return super.getSearchSuggestions(query)
            return runCatching {
                musicFreeAdapter.getSearchSuggestions(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    query = query,
                )
            }
        }

        override suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> = runCatching {
            musicFreeAdapter.getRecommendSheetTags(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = scriptCode,
                userVariables = vars(),
            )
        }

        override suspend fun getRecommendSheetsByTag(
            tag: PluginRecommendTag?,
            page: Int,
        ): Result<PluginCatalogPage<Playlist>> = runCatching {
            musicFreeAdapter.getRecommendSheetsByTag(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                tag = tag,
                page = page,
            )
        }

        override suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> = runCatching {
            musicFreeAdapter.getTopLists(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
            )
        }

        override suspend fun getTopListDetail(topList: Playlist, page: Int): Result<PluginPlaylistDetail> = runCatching {
            musicFreeAdapter.getTopListDetail(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                topList = topList,
                page = page,
            )
        }

        override suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> = runCatching {
            musicFreeAdapter.importMusicSheet(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                urlLike = urlLike,
            )
        }

        override suspend fun importMusicItem(urlLike: String): Result<Song> = runCatching {
            musicFreeAdapter.importMusicItem(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                urlLike = urlLike,
            )
        }

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? {
            val primaryBytePolicy = if (capabilities.supportsStreamCache &&
                pluginSnapshot.defaultAudioByteCachePolicy == StreamCachePolicy.ALLOW
            ) {
                StreamCachePolicy.ALLOW
            } else {
                StreamCachePolicy.NO_STORE
            }

            // 1. Optional attached LX Music v2.0+ high-quality stream enhancer takes precedence.
            resolveAttachedEnhancer(pluginSnapshot.pluginId)?.let { (enhancerInfo, enhancerCode, enhancerBytePolicy) ->
                val effectiveLxBytePolicy = if (primaryBytePolicy == StreamCachePolicy.NO_STORE ||
                    enhancerBytePolicy == StreamCachePolicy.NO_STORE
                ) {
                    StreamCachePolicy.NO_STORE
                } else {
                    StreamCachePolicy.ALLOW
                }
                val enhanced = runCatching {
                    lxEnhancerAdapter.resolveStream(
                        enhancerInfo = enhancerInfo,
                        scriptCode = enhancerCode,
                        song = song,
                        qualityTier = qualityTier,
                        defaultAudioByteCachePolicy = effectiveLxBytePolicy,
                    )
                }.getOrNull()
                if (enhanced != null) {
                    val enhancerRules = recordsById[enhancerInfo.pluginId]?.requestHeaders.orEmpty()
                    val combinedRules = if (enhancerRules.isNotEmpty()) {
                        pluginSnapshot.requestHeaders + enhancerRules
                    } else {
                        pluginSnapshot.requestHeaders
                    }
                    return mergeStreamRequestHeaders(enhanced, combinedRules)
                }
            }

            // 2. Primary MusicFree plugin `getMediaSource`.
            val primaryStream = runCatching {
                musicFreeAdapter.getMediaSource(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    song = song,
                    qualityTier = qualityTier,
                    cachePolicyDefault = StreamCachePolicy.NO_STORE,
                    audioByteCachePolicyDefault = primaryBytePolicy,
                )
            }.getOrNull()
            return primaryStream?.let { mergeStreamRequestHeaders(it, pluginSnapshot.requestHeaders) }
        }

        private fun mergeStreamRequestHeaders(
            stream: ResolvedStreamMedia,
            rules: List<PluginRequestHeaderRule>,
        ): ResolvedStreamMedia {
            if (rules.isEmpty()) return stream
            val declarative = PluginRequestHeadersMatcher.resolveHeaders(
                url = stream.uri,
                kind = PluginRequestHeaderKind.AUDIO,
                rules = rules,
                userVariables = vars(),
                storageLookup = { key -> encryptedStorage?.getString(pluginSnapshot.pluginId, key) },
            )
            if (declarative.isEmpty()) return stream
            val merged = PluginRequestHeadersMatcher.mergeHeaders(
                defaults = declarative,
                overrides = stream.headers,
            )
            return stream.copy(headers = merged)
        }

        override suspend fun resolveArtwork(
            coverArtId: String,
            sizePx: Int?,
        ): ResolvedArtworkMedia? = musicFreeAdapter.resolveArtwork(
            coverArtId = coverArtId,
            sizePx = sizePx,
            requestHeaders = pluginSnapshot.requestHeaders,
            userVariables = vars(),
            storageLookup = { key -> encryptedStorage?.getString(pluginSnapshot.pluginId, key) },
        )

        override suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? {
            if (capabilities.supportsLyrics) {
                val primary = runCatching {
                    musicFreeAdapter.getLyric(
                        pluginId = pluginSnapshot.pluginId,
                        scriptCode = scriptCode,
                        userVariables = vars(),
                        song = song,
                        sourceLabel = pluginSnapshot.name,
                    )
                }.getOrNull()
                if (primary != null && !primary.isEmpty) return primary
            }
            resolveAttachedEnhancer(pluginSnapshot.pluginId)?.let { (enhancerInfo, enhancerCode, _) ->
                return runCatching {
                    lxEnhancerAdapter.fetchLyrics(enhancerInfo, enhancerCode, song)
                }.getOrNull()
            }
            return null
        }

        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
            if (!capabilities.supportsUserPlaylists) return super.getUserPlaylists(page)
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getUserPlaylists(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    capabilities = capabilities,
                    page = page,
                )
            }.onSuccess { resultPage ->
                if (page == 1 && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveUserPlaylists(pluginSnapshot.pluginId, scopeBefore, resultPage)
                }
            }
        }

        override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
            if (!capabilities.supportsUserLikedSongs) return super.getUserLikedSongs(page)
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getUserLikedSongs(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    page = page,
                )
            }.onSuccess { resultPage ->
                if (page == 1 && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveLikedSongs(pluginSnapshot.pluginId, scopeBefore, resultPage)
                }
            }
        }

        override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> {
            if (!capabilities.supportsUserLikedSongs) return super.getUserLikedSongIds()
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getUserLikedSongIds(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                )
            }.onSuccess { ids ->
                if (isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveLikedSongIds(pluginSnapshot.pluginId, scopeBefore, ids)
                }
            }
        }

        override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
            if (!capabilities.supportsUserSavedAlbums) return super.getUserSavedAlbums(page)
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getUserSavedAlbums(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    page = page,
                )
            }.onSuccess { resultPage ->
                if (page == 1 && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveSavedAlbums(pluginSnapshot.pluginId, scopeBefore, resultPage)
                }
            }
        }

        override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
            if (!capabilities.supportsUserFollowedArtists) return super.getUserFollowedArtists(page)
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getUserFollowedArtists(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    page = page,
                )
            }.onSuccess { resultPage ->
                if (page == 1 && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveFollowedArtists(pluginSnapshot.pluginId, scopeBefore, resultPage)
                }
            }
        }

        override suspend fun getUserRecentSongs(limit: Int): Result<ImmutableList<Song>> {
            if (!capabilities.supportsUserRecentSongs) return super.getUserRecentSongs(limit)
            return runCatching {
                musicFreeAdapter.getUserRecentSongs(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    limit = limit,
                )
            }
        }

        override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
            if (!capabilities.supportsDailyRecommendSongs) return super.getDailyRecommendSongs()
            val scopeBefore = accountScope()
            return runCatching {
                musicFreeAdapter.getDailyRecommendSongs(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                )
            }.onSuccess { daily ->
                if (!daily.isEmpty && isScopeStillActive(scopeBefore)) {
                    snapshotCacheStore?.saveDailyRecommendSongs(pluginSnapshot.pluginId, scopeBefore, daily)
                }
            }
        }

        override suspend fun getDailyRecommendPlaylists(): Result<ImmutableList<Playlist>> {
            if (!capabilities.supportsDailyRecommendPlaylists) return super.getDailyRecommendPlaylists()
            return runCatching {
                musicFreeAdapter.getDailyRecommendPlaylists(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                )
            }
        }

        override suspend fun getPersonalFm(): Result<ImmutableList<Song>> {
            if (!capabilities.supportsPersonalFm) return super.getPersonalFm()
            return runCatching {
                musicFreeAdapter.getPersonalFm(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                )
            }
        }

        override suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> {
            if (!capabilities.supportsSongLikeMutation) return super.setSongLiked(song, liked)
            return runCatching {
                musicFreeAdapter.setSongLiked(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    song = song,
                    liked = liked,
                )
            }
        }

        override suspend fun checkCollectionSaved(type: PluginCollectionType, targetId: String): Result<Boolean> {
            if (!capabilities.supportsCollectionSaveMutation) return super.checkCollectionSaved(type, targetId)
            return runCatching {
                musicFreeAdapter.checkCollectionSaved(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    type = type,
                    targetId = targetId,
                )
            }
        }

        override suspend fun setCollectionSaved(
            type: PluginCollectionType,
            targetId: String,
            saved: Boolean,
        ): Result<Boolean> {
            if (!capabilities.supportsCollectionSaveMutation) return super.setCollectionSaved(type, targetId, saved)
            return runCatching {
                musicFreeAdapter.setCollectionSaved(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    type = type,
                    targetId = targetId,
                    saved = saved,
                )
            }
        }

        override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> {
            if (!capabilities.supportsPlaylistCreate) return super.createPlaylist(request)
            return runCatching {
                musicFreeAdapter.createPlaylist(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    request = request,
                    capabilities = capabilities,
                )
            }
        }

        override suspend fun deletePlaylist(playlist: Playlist): Result<Unit> {
            if (!capabilities.supportsPlaylistDelete) return super.deletePlaylist(playlist)
            return runCatching {
                musicFreeAdapter.deletePlaylist(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    playlist = playlist,
                )
            }
        }

        override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
            if (!capabilities.supportsPlaylistEditTracks) return super.addSongsToPlaylist(playlist, songs)
            return runCatching {
                musicFreeAdapter.addSongsToPlaylist(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    playlist = playlist,
                    songs = songs,
                )
            }
        }

        override suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> {
            if (!capabilities.supportsPlaylistEditTracks) return super.removeSongsFromPlaylist(playlist, songs)
            return runCatching {
                musicFreeAdapter.removeSongsFromPlaylist(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    playlist = playlist,
                    songs = songs,
                )
            }
        }

        override suspend fun renamePlaylist(playlist: Playlist, newTitle: String): Result<Playlist> {
            if (!capabilities.supportsPlaylistRename) return super.renamePlaylist(playlist, newTitle)
            return runCatching {
                musicFreeAdapter.renamePlaylist(
                    pluginId = pluginSnapshot.pluginId,
                    serverId = serverId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    playlist = playlist,
                    newTitle = newTitle,
                )
            }
        }

        override suspend fun reorderPlaylistTracks(
            playlist: Playlist,
            fromIndex: Int,
            toIndex: Int,
        ): Result<Unit> {
            if (!capabilities.supportsPlaylistReorder) {
                return super.reorderPlaylistTracks(playlist, fromIndex, toIndex)
            }
            return runCatching {
                musicFreeAdapter.reorderPlaylistTracks(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    playlist = playlist,
                    fromIndex = fromIndex,
                    toIndex = toIndex,
                )
            }
        }

        override suspend fun getAvailableQualities(song: Song): Result<ImmutableList<AudioQualityTier>> = runCatching {
            musicFreeAdapter.getAvailableQualities(
                pluginId = pluginSnapshot.pluginId,
                scriptCode = scriptCode,
                userVariables = vars(),
                song = song,
                supportsQualityCatalog = capabilities.supportsQualityCatalog,
            )
        }

        override fun cancelInFlightWork() {
            jsEngine.cancelPluginTasks(pluginSnapshot.pluginId)
        }
    }

    private companion object {
        const val LEGACY_REGISTRY_VERSION = 1
        const val CURRENT_REGISTRY_VERSION = 4
        const val UPDATE_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1_000L
        const val REGISTRY_RELATIVE_PATH = "registry.json"

        fun scriptRelativePath(pluginId: String): String = "scripts/$pluginId.js"
    }
}

private fun InstalledPlugin.toDto(httpMeta: PluginUpdateHttpMeta? = null): PersistedPluginRecordDto = PersistedPluginRecordDto(
    pluginId = pluginId,
    name = name,
    author = author,
    version = version,
    description = description,
    srcUrl = srcUrl,
    kind = kind,
    enabled = enabled,
    capabilities = PersistedCapabilitiesDto(
        playbackBackendMode = capabilities.playbackBackendMode.name,
        supportsDownload = capabilities.supportsDownload,
        supportsStreamCache = capabilities.supportsStreamCache,
        supportsPreload = capabilities.supportsPreload,
        supportsDsp = capabilities.supportsDsp,
        supportsFullCatalogSync = capabilities.supportsFullCatalogSync,
        supportsSearch = capabilities.supportsSearch,
        supportsLyrics = capabilities.supportsLyrics,
        supportsHomeFeed = capabilities.supportsHomeFeed,
        supportsTopLists = capabilities.supportsTopLists,
        supportsRecommendSheets = capabilities.supportsRecommendSheets,
        supportsImportLink = capabilities.supportsImportLink,
        supportsUserAuth = capabilities.supportsUserAuth,
        supportsBitPerfectOutput = capabilities.supportsBitPerfectOutput,
        supportsCrossfade = capabilities.supportsCrossfade,
        attributionBrandLabel = capabilities.attributionBrandLabel,
        supportsUserPlaylists = capabilities.supportsUserPlaylists,
        supportsUserLikedSongs = capabilities.supportsUserLikedSongs,
        supportsUserSavedAlbums = capabilities.supportsUserSavedAlbums,
        supportsUserFollowedArtists = capabilities.supportsUserFollowedArtists,
        supportsUserRecentSongs = capabilities.supportsUserRecentSongs,
        supportsDailyRecommendSongs = capabilities.supportsDailyRecommendSongs,
        supportsDailyRecommendPlaylists = capabilities.supportsDailyRecommendPlaylists,
        supportsPersonalFm = capabilities.supportsPersonalFm,
        supportsSongLikeMutation = capabilities.supportsSongLikeMutation,
        supportsCollectionSaveMutation = capabilities.supportsCollectionSaveMutation,
        supportsPlaylistCreate = capabilities.supportsPlaylistCreate,
        supportsPlaylistEditTracks = capabilities.supportsPlaylistEditTracks,
        supportsPlaylistDelete = capabilities.supportsPlaylistDelete,
        supportsQualityCatalog = capabilities.supportsQualityCatalog,
        supportsSearchSuggestions = capabilities.supportsSearchSuggestions,
        supportsPlaylistRename = capabilities.supportsPlaylistRename,
        supportsPlaylistReorder = capabilities.supportsPlaylistReorder,
    ),
    supportedSearchTypes = supportedSearchTypes.map { it.name },
    declaredDomains = declaredDomains.toList(),
    authSpec = PersistedAuthSpecDto(
        userVariables = authSpec.userVariables.map {
            PersistedUserVarDto(
                key = it.key,
                name = it.name,
                hint = it.hint,
                secret = it.secret,
                type = it.type.wireKey,
                options = it.options,
                helpUrl = it.safeHelpUrl,
            )
        },
        webAuth = authSpec.webAuth?.let {
            PersistedWebAuthDto(
                loginUrl = it.loginUrl,
                userAgent = it.userAgent,
                cookieDomains = it.cookieDomains.toList(),
                requiredCookies = it.requiredCookies.toList(),
                captureCookies = it.captureCookies.toList(),
                targetCookieVariable = it.targetCookieVariable,
                hint = it.hint,
            )
        },
        qrAuth = authSpec.qrAuth?.let {
            PersistedQrAuthDto(pollIntervalMs = it.pollIntervalMs, hint = it.hint)
        },
        supportsAuthStatus = authSpec.supportsAuthStatus,
        supportsLogout = authSpec.supportsLogout,
    ),
    requestPolicy = requestPolicy.normalized(),
    defaultAudioByteCachePolicy = defaultAudioByteCachePolicy.name,
    networkPolicy = networkPolicy.normalized(),
    requestHeaders = requestHeaders,
    minHostVersion = minHostVersion,
    etag = httpMeta?.etag,
    lastModified = httpMeta?.lastModified,
    lastUpdateCheckMs = lastUpdateCheckMs,
    availableUpdateVersion = availableUpdateVersion,
    attachedEnhancerId = attachedEnhancerId,
    lxInfo = lxEnhancerInfo?.let { info ->
        PersistedLxInfoDto(
            supportedSourceKeys = info.supportedSourceKeys.toList(),
            supportedQualitiesBySource = info.supportedQualitiesBySource.mapValues { (_, list) ->
                list.map { it.wireKey }
            },
        )
    },
    installedAtEpochMs = installedAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs,
)

private fun PersistedPluginRecordDto.toDomain(authState: PluginAuthState): InstalledPlugin {
    val backendMode = runCatching { PlaybackBackendMode.valueOf(capabilities.playbackBackendMode) }
        .getOrDefault(PlaybackBackendMode.MEDIA3_URL)
    val normalizedPolicy = requestPolicy.normalized()
    val domainCaps = normalizedPolicy.applyTo(
        SourceCapabilities(
            playbackBackendMode = backendMode,
            supportsDownload = capabilities.supportsDownload,
            supportsStreamCache = capabilities.supportsStreamCache,
            supportsPreload = capabilities.supportsPreload,
            supportsDsp = capabilities.supportsDsp,
            supportsFullCatalogSync = capabilities.supportsFullCatalogSync,
            supportsSearch = capabilities.supportsSearch,
            supportsLyrics = capabilities.supportsLyrics,
            supportsHomeFeed = capabilities.supportsHomeFeed,
            supportsTopLists = capabilities.supportsTopLists,
            supportsRecommendSheets = capabilities.supportsRecommendSheets,
            supportsImportLink = capabilities.supportsImportLink,
            supportsUserAuth = capabilities.supportsUserAuth,
            supportsBitPerfectOutput = capabilities.supportsBitPerfectOutput,
            supportsCrossfade = capabilities.supportsCrossfade,
            attributionBrandLabel = capabilities.attributionBrandLabel,
            supportsUserPlaylists = capabilities.supportsUserPlaylists,
            supportsUserLikedSongs = capabilities.supportsUserLikedSongs,
            supportsUserSavedAlbums = capabilities.supportsUserSavedAlbums,
            supportsUserFollowedArtists = capabilities.supportsUserFollowedArtists,
            supportsUserRecentSongs = capabilities.supportsUserRecentSongs,
            supportsDailyRecommendSongs = capabilities.supportsDailyRecommendSongs,
            supportsDailyRecommendPlaylists = capabilities.supportsDailyRecommendPlaylists,
            supportsPersonalFm = capabilities.supportsPersonalFm,
            supportsSongLikeMutation = capabilities.supportsSongLikeMutation,
            supportsCollectionSaveMutation = capabilities.supportsCollectionSaveMutation,
            supportsPlaylistCreate = capabilities.supportsPlaylistCreate,
            supportsPlaylistEditTracks = capabilities.supportsPlaylistEditTracks,
            supportsPlaylistDelete = capabilities.supportsPlaylistDelete,
            supportsQualityCatalog = capabilities.supportsQualityCatalog,
            supportsSearchSuggestions = capabilities.supportsSearchSuggestions,
            supportsPlaylistRename = capabilities.supportsPlaylistRename,
            supportsPlaylistReorder = capabilities.supportsPlaylistReorder,
        ),
    )
    val domainAuthSpec = PluginAuthSpec(
        userVariables = authSpec.userVariables.map {
            val parsedType = PluginVariableType.fromWireKey(it.type)
            val effectiveSecret = it.secret || parsedType == PluginVariableType.PASSWORD
            val resolvedType = when {
                effectiveSecret -> PluginVariableType.PASSWORD
                parsedType != null -> parsedType
                else -> PluginVariableType.TEXT
            }
            PluginUserVariableSpec(
                key = it.key,
                name = it.name,
                hint = it.hint,
                secret = effectiveSecret,
                type = resolvedType,
                options = it.options,
                helpUrl = it.helpUrl?.trim()?.takeIf { url ->
                    url.startsWith("https://", ignoreCase = true) && url.length > "https://".length
                },
            )
        }.toImmutableList(),
        webAuth = authSpec.webAuth?.let {
            PluginWebAuthSpec(
                loginUrl = it.loginUrl,
                userAgent = it.userAgent,
                cookieDomains = it.cookieDomains.toImmutableList(),
                requiredCookies = it.requiredCookies.toImmutableList(),
                captureCookies = it.captureCookies.toList().toImmutableList(),
                targetCookieVariable = it.targetCookieVariable,
                hint = it.hint,
            )
        },
        qrAuth = authSpec.qrAuth?.let {
            PluginQrAuthSpec(
                pollIntervalMs = it.pollIntervalMs.coerceAtLeast(PluginQrAuthSpec.MIN_POLL_INTERVAL_MS),
                hint = it.hint,
            )
        },
        supportsAuthStatus = authSpec.supportsAuthStatus,
        supportsLogout = authSpec.supportsLogout,
    )
    val domainLxInfo = if (kind == PluginKind.LX_ENHANCER) {
        PluginLxEnhancerInfo(
            pluginId = pluginId,
            name = name,
            version = version,
            author = author,
            description = description,
            srcUrl = srcUrl,
            supportedSourceKeys = lxInfo?.supportedSourceKeys.orEmpty().toImmutableSet(),
            supportedQualitiesBySource = lxInfo?.supportedQualitiesBySource.orEmpty().mapValues { (_, list) ->
                list.mapNotNull { AudioQualityTier.fromWireKey(it) }.toImmutableList()
            }.toImmutableMap(),
            enabled = enabled,
        )
    } else {
        null
    }

    return InstalledPlugin(
        pluginId = pluginId,
        serverId = ServerId.forPlugin(pluginId),
        name = name,
        author = author,
        version = version,
        description = description,
        srcUrl = srcUrl,
        kind = kind,
        enabled = enabled,
        capabilities = domainCaps,
        supportedSearchTypes = supportedSearchTypes.mapNotNull {
            runCatching { PluginSearchType.valueOf(it) }.getOrNull()
        }.toImmutableSet(),
        declaredDomains = declaredDomains.toImmutableList(),
        authSpec = domainAuthSpec,
        authState = authState,
        requestPolicy = normalizedPolicy,
        defaultAudioByteCachePolicy = StreamCachePolicy.fromWireKey(defaultAudioByteCachePolicy)
            ?: StreamCachePolicy.ALLOW,
        networkPolicy = networkPolicy.normalized(),
        requestHeaders = requestHeaders,
        minHostVersion = minHostVersion,
        availableUpdateVersion = availableUpdateVersion,
        lastUpdateCheckMs = lastUpdateCheckMs,
        attachedEnhancerId = attachedEnhancerId,
        lxEnhancerInfo = domainLxInfo,
        installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}
