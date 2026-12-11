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
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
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
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginLyricsResolver
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginRawLyrics
import com.amplayer.navidrome.core.source.PluginRecommendTag
import com.amplayer.navidrome.core.source.PluginRecommendTagGroups
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginTopListGroup
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamUrlResolver
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import java.util.concurrent.ConcurrentHashMap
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val attachedEnhancerId: String? = null,
    val lxInfo: PersistedLxInfoDto? = null,
    val installedAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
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
    private val codeById = ConcurrentHashMap<String, String>()
    private val sourcesByServerId = ConcurrentHashMap<ServerId, MusicSource>()
    private val streamCache = ConcurrentHashMap<StreamCacheKey, ResolvedStreamMedia>()
    private val flightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streamFlights = ConcurrentHashMap<StreamFlightKey, Deferred<ResolvedStreamMedia?>>()
    private val lyricsFlights = ConcurrentHashMap<LyricsFlightKey, Deferred<PluginRawLyrics?>>()

    private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
    override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins.asStateFlow()

    private val _sources = MutableStateFlow<ImmutableList<MusicSource>>(persistentListOf())
    override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

    init {
        loadFromDisk()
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
        previewPluginFromSource(body, srcUrl = trimmedUrl).getOrThrow()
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
            val effectiveCapabilities = if (preview.kind == PluginKind.PRIMARY) {
                normalizedPolicy.applyTo(preview.capabilities)
            } else {
                preview.capabilities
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
                attachedEnhancerId = existing?.attachedEnhancerId,
                lxEnhancerInfo = preview.lxEnhancerInfo,
                installedAtEpochMs = existing?.installedAtEpochMs ?: now,
                updatedAtEpochMs = now,
            )

            fileStore.writePlainText(scriptRelativePath(installed.pluginId), preview.sourceCode)
            codeById[installed.pluginId] = preview.sourceCode
            recordsById[installed.pluginId] = installed
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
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
        mutationMutex.withLock {
            val removed = recordsById.remove(pluginId) ?: return@withLock
            jsEngine.cancelPluginTasks(pluginId)
            httpProxy.removePluginPolicy(pluginId)
            invalidateStreamsForServer(removed.serverId)
            cancelFlightsForServer(removed.serverId)
            codeById.remove(pluginId)
            fileStore.deletePlainFile(scriptRelativePath(pluginId))
            authCoordinator.clearAllAuthData(pluginId)
            fileStore.deletePluginDirectory(pluginId)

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
        updateAuthState(pluginId, state)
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
            updateAuthState(pluginId, updatedState)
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
        updateAuthState(pluginId, state)
        state
    }

    override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.refreshAuthStatus(pluginId, code, plugin.authSpec)
        updateAuthState(pluginId, state)
        state
    }

    override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = runCatching {
        val (plugin, code) = requirePluginAndCode(pluginId)
        val state = authCoordinator.logoutPlugin(pluginId, code, plugin.authSpec)
        invalidateStreamsForServer(plugin.serverId)
        updateAuthState(pluginId, state)
        state
    }

    override suspend fun exportBackupManifest(): List<PluginBackupEntry> = mutationMutex.withLock {
        recordsById.values.map { plugin ->
            // Metadata ONLY — strictly zero cookies, tokens, or userVariables.
            PluginBackupEntry(
                pluginId = plugin.pluginId,
                name = plugin.name,
                srcUrl = plugin.srcUrl,
                version = plugin.version,
                enabled = plugin.enabled,
                attachedEnhancerId = plugin.attachedEnhancerId,
                kind = plugin.kind,
            )
        }
    }

    override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = runCatching {
        var restored = 0
        // Install enhancers first so primary sources can re-attach them cleanly.
        val ordered = entries.sortedBy { if (it.kind == PluginKind.LX_ENHANCER) 0 else 1 }
        for (entry in ordered) {
            val existing = mutationMutex.withLock { recordsById[entry.pluginId] }
            if (existing == null && !entry.srcUrl.isNullOrBlank()) {
                val imported = previewPluginFromUrl(entry.srcUrl!!)
                    .mapCatching { preview -> confirmInstallPlugin(preview).getOrThrow() }
                    .getOrNull()
                if (imported != null) {
                    restored++
                    if (!entry.enabled) {
                        setPluginEnabled(imported.plugin.pluginId, enabled = false)
                    }
                }
            }
            if (!entry.attachedEnhancerId.isNullOrBlank() && entry.kind == PluginKind.PRIMARY) {
                runCatching { attachEnhancer(entry.pluginId, entry.attachedEnhancerId) }
            }
        }
        restored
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
        return musicFreeAdapter.resolveArtwork(coverArtId)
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

    private suspend fun updateAuthState(pluginId: String, state: PluginAuthState) {
        mutationMutex.withLock {
            val current = recordsById[pluginId] ?: return
            recordsById[pluginId] = current.copy(authState = state, updatedAtEpochMs = clockMs())
            rebuildPublishedStateLocked()
        }
    }

    private fun loadFromDisk() {
        val raw = fileStore.readPlainText(REGISTRY_RELATIVE_PATH) ?: return
        val fileDto = runCatching {
            json.decodeFromString(PluginRegistryFileDto.serializer(), raw)
        }.getOrNull() ?: return

        recordsById.clear()
        codeById.clear()
        for (dto in fileDto.plugins) {
            val code = fileStore.readPlainText(scriptRelativePath(dto.pluginId)) ?: continue
            val authState = authCoordinator.loadPersistedAuthState(dto.pluginId)
            val installed = dto.toDomain(authState)
            recordsById[installed.pluginId] = installed
            codeById[installed.pluginId] = code
            httpProxy.updatePluginPolicy(installed.pluginId, installed.requestPolicy)
        }
        rebuildPublishedStateLocked()
    }

    private fun persistRegistryLocked() {
        val dto = PluginRegistryFileDto(
            plugins = recordsById.values.map(InstalledPlugin::toDto),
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

    private fun resolveAttachedEnhancer(primaryPluginId: String): Pair<PluginLxEnhancerInfo, String>? {
        val primary = recordsById[primaryPluginId] ?: return null
        val enhancerId = primary.attachedEnhancerId ?: return null
        val enhancer = recordsById[enhancerId] ?: return null
        if (!enhancer.enabled || !enhancer.isLxEnhancer) return null
        val info = enhancer.lxEnhancerInfo ?: return null
        val code = codeById[enhancerId] ?: return null
        return info to code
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

        override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = runCatching {
            musicFreeAdapter.loadHomeFeed(
                pluginId = pluginSnapshot.pluginId,
                serverId = serverId,
                scriptCode = scriptCode,
                userVariables = vars(),
                capabilities = capabilities,
            )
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
            // 1. Optional attached LX Music v2.0+ high-quality stream enhancer takes precedence.
            resolveAttachedEnhancer(pluginSnapshot.pluginId)?.let { (enhancerInfo, enhancerCode) ->
                val enhanced = runCatching {
                    lxEnhancerAdapter.resolveStream(
                        enhancerInfo = enhancerInfo,
                        scriptCode = enhancerCode,
                        song = song,
                        qualityTier = qualityTier,
                    )
                }.getOrNull()
                if (enhanced != null) return enhanced
            }

            // 2. Primary MusicFree plugin `getMediaSource`.
            val cachePolicy = if (capabilities.supportsStreamCache) {
                StreamCachePolicy.ALLOW
            } else {
                StreamCachePolicy.NO_STORE
            }
            return runCatching {
                musicFreeAdapter.getMediaSource(
                    pluginId = pluginSnapshot.pluginId,
                    scriptCode = scriptCode,
                    userVariables = vars(),
                    song = song,
                    qualityTier = qualityTier,
                    cachePolicyDefault = cachePolicy,
                )
            }.getOrNull()
        }

        override suspend fun resolveArtwork(
            coverArtId: String,
            sizePx: Int?,
        ): ResolvedArtworkMedia? = musicFreeAdapter.resolveArtwork(coverArtId)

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
            resolveAttachedEnhancer(pluginSnapshot.pluginId)?.let { (enhancerInfo, enhancerCode) ->
                return runCatching {
                    lxEnhancerAdapter.fetchLyrics(enhancerInfo, enhancerCode, song)
                }.getOrNull()
            }
            return null
        }

        override fun cancelInFlightWork() {
            jsEngine.cancelPluginTasks(pluginSnapshot.pluginId)
        }
    }

    private companion object {
        const val REGISTRY_RELATIVE_PATH = "registry.json"

        fun scriptRelativePath(pluginId: String): String = "scripts/$pluginId.js"
    }
}

private fun InstalledPlugin.toDto(): PersistedPluginRecordDto = PersistedPluginRecordDto(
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
    ),
    supportedSearchTypes = supportedSearchTypes.map { it.name },
    declaredDomains = declaredDomains.toList(),
    authSpec = PersistedAuthSpecDto(
        userVariables = authSpec.userVariables.map {
            PersistedUserVarDto(it.key, it.name, it.hint, it.secret)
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
        ),
    )
    val domainAuthSpec = PluginAuthSpec(
        userVariables = authSpec.userVariables.map {
            PluginUserVariableSpec(it.key, it.name, it.hint, it.secret)
        }.toImmutableList(),
        webAuth = authSpec.webAuth?.let {
            PluginWebAuthSpec(
                loginUrl = it.loginUrl,
                userAgent = it.userAgent,
                cookieDomains = it.cookieDomains.toImmutableList(),
                requiredCookies = it.requiredCookies.toImmutableList(),
                captureCookies = it.captureCookies.toImmutableList(),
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
        attachedEnhancerId = attachedEnhancerId,
        lxEnhancerInfo = domainLxInfo,
        installedAtEpochMs = installedAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}
