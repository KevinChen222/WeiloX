package com.amplayer.navidrome.ui.browse

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistBiographySanitizer
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistActionCapabilities
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Route-scoped auxiliary artist data (Top Songs, sanitized biography, similar artists, hero artwork
 * candidates, biographical facts, curated highlights, and action capabilities).
 * Cached in a bounded LRU map (`<= 16` entries) inside [ArtistExtrasCoordinator].
 */
@Immutable
data class ArtistExtrasState(
    val topSongs: ImmutableList<Song> = persistentListOf(),
    val isLoadingTopSongs: Boolean = false,
    val biography: String? = null,
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val artistAvatarUrl: String? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
    val aliases: ImmutableList<String> = persistentListOf(),
    val region: String? = null,
    val genres: ImmutableList<String> = persistentListOf(),
    val origin: String? = null,
    val birthDate: String? = null,
    val externalUrl: String? = null,
    val latestRelease: Album? = null,
    val featuredRelease: Album? = null,
    val pluginInfoTopSongs: ImmutableList<Song> = persistentListOf(),
    val actionCapabilities: PluginArtistActionCapabilities? = null,
    val isLoadingInfo: Boolean = false,
    val hasLoaded: Boolean = false,
    internal val loadedArtistName: String? = null,
    internal val loadedOffline: Boolean = false,
    internal val loadedAtMs: Long = 0L,
)

/**
 * Coordinates concurrent fetching and bounded LRU caching (`<= 16`) for Artist Detail extras:
 * - **Top Songs**: Navidrome / Subsonic server-first (`getTopSongs`, count = 20) with automatic
 *   fallback to Room `getTopSongsByArtist` when the server returns empty, fails, or is offline;
 *   Local Folder reads Room directly (0 network); Plugin sources keep their paginated `pluginSongs`.
 * - **Biography & Similar Artists**: Subsonic `getArtistInfo2` (count = 16) concurrently alongside
 *   `getTopSongs` (max 2 requests, within the 4-slot Subsonic budget), or plugin `getArtistInfo`
 *   when `supportsArtistInfo` is true.
 * - **Appears On**: reactive Room `observeAppearsOnAlbumsByArtist` for Subsonic & Local Folder.
 */
internal class ArtistExtrasCoordinator(
    private val scope: CoroutineScope,
    private val libraryRepository: LibraryRepository,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val isOfflineMode: () -> Boolean,
    private val cacheLimit: Int = BROWSE_DETAIL_CACHE_LIMIT,
    private val onPluginArtistAvatarResolved: (ServerId, String, String) -> Unit = { _, _, _ -> },
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class InFlightRequest(
        val job: Job,
        val artistName: String,
        val offline: Boolean,
    )

    private val extrasStates = MutableStateFlow<Map<DetailRouteKey, ArtistExtrasState>>(emptyMap())
    private val inFlightJobs = mutableMapOf<DetailRouteKey, InFlightRequest>()
    private val authRevisions = mutableMapOf<ServerId, Long>()

    internal val cacheSizeForTest: Int
        get() = extrasStates.value.size

    fun observeArtistExtras(
        serverId: ServerId,
        artistId: String,
    ): StateFlow<ArtistExtrasState> {
        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        return extrasStates.mapBrowseState { it[key] ?: ArtistExtrasState() }
    }

    fun observeAppearsOnAlbums(
        serverId: ServerId,
        artistId: String,
    ): Flow<ImmutableList<Album>> {
        if (artistId.isBlank()) return flowOf(persistentListOf())
        val supportsFullSync = sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true
        if (serverId.isPluginId && !supportsFullSync) {
            return flowOf(persistentListOf())
        }
        return libraryRepository.observeAppearsOnAlbumsByArtist(serverId, artistId)
    }

    fun ensureLoaded(
        serverId: ServerId,
        artistId: String,
        artistName: String?,
        artistSeed: Artist? = null,
        force: Boolean = false,
    ) {
        if (artistId.isBlank()) return
        val epoch = sessionCoordinator.currentEpoch()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return

        val key = DetailRouteKey(serverId = serverId, entityId = artistId)
        val normalizedName = artistName?.trim().orEmpty()
        val offlineNow = isOfflineMode()
        val authRevision = authRevisions[serverId] ?: 0L
        val supportsFullSync = sourceRegistry?.capabilitiesFor(serverId)?.supportsFullCatalogSync == true

        if (!force) {
            val existingFlight = inFlightJobs[key]
            if (existingFlight != null && existingFlight.job.isActive) {
                val upgradedName = normalizedName.isNotEmpty() &&
                    normalizedName != artistId &&
                    (existingFlight.artistName.isEmpty() || existingFlight.artistName == artistId)
                val cameOnline = existingFlight.offline && !offlineNow && !serverId.isLocalFolderId
                if (!upgradedName && !cameOnline) {
                    return
                }
            }

            val existing = extrasStates.value[key]
            if (existing != null && existing.hasLoaded) {
                val upgradedName = normalizedName.isNotEmpty() &&
                    normalizedName != artistId &&
                    (existing.loadedArtistName.isNullOrBlank() || existing.loadedArtistName == artistId)
                val cameOnline = existing.loadedOffline && !offlineNow && !serverId.isLocalFolderId
                val ageMs = clockMs() - existing.loadedAtMs
                val isFresh = existing.loadedAtMs > 0L && ageMs in 0L until RouteDetailStateCache.FRESH_TTL_MS
                if (!upgradedName && !cameOnline && isFresh) {
                    if (serverId.isPluginId && !supportsFullSync) {
                        existing.artistAvatarUrl?.takeUnless(String::isBlank)?.let { cachedAvatar ->
                            onPluginArtistAvatarResolved(serverId, artistId, cachedAvatar)
                        }
                    }
                    return
                }
            }
        }

        val silentRevalidate = !force && extrasStates.value[key]?.hasLoaded == true
        inFlightJobs.remove(key)?.job?.cancel()

        val job = scope.launch {
            try {
                when {
                    serverId.isLocalFolderId -> loadLocalFolderTopSongs(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistName = normalizedName,
                        epoch = epoch,
                        silentRevalidate = silentRevalidate,
                    )

                    supportsFullSync -> loadCatalogArtistExtras(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistName = normalizedName,
                        artistSeed = artistSeed,
                        offlineNow = offlineNow,
                        epoch = epoch,
                        silentRevalidate = silentRevalidate,
                    )

                    serverId.isPluginId -> loadPluginArtistInfo(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistSeed = artistSeed ?: Artist(
                            id = artistId,
                            serverId = serverId,
                            name = normalizedName.ifEmpty { artistId },
                        ),
                        epoch = epoch,
                        authRevision = authRevision,
                        offlineNow = offlineNow,
                        silentRevalidate = silentRevalidate,
                    )

                    else -> loadCatalogArtistExtras(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistName = normalizedName,
                        artistSeed = artistSeed,
                        offlineNow = offlineNow,
                        epoch = epoch,
                        silentRevalidate = silentRevalidate,
                    )
                }
            } finally {
                val currentFlight = inFlightJobs[key]
                if (currentFlight?.job === coroutineContext[Job]) {
                    inFlightJobs.remove(key)
                }
            }
        }

        inFlightJobs[key] = InFlightRequest(
            job = job,
            artistName = normalizedName,
            offline = offlineNow,
        )
    }

    private suspend fun loadLocalFolderTopSongs(
        key: DetailRouteKey,
        serverId: ServerId,
        artistId: String,
        artistName: String,
        epoch: Long,
        silentRevalidate: Boolean = false,
    ) {
        if (!silentRevalidate) {
            updateState(key) { it.copy(isLoadingTopSongs = true, isLoadingInfo = false) }
        }
        val localTopSongs = runSuspendCatching {
            libraryRepository.getTopSongsByArtist(serverId, artistId, limit = TOP_SONGS_LIMIT)
        }.getOrDefault(persistentListOf())
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        updateState(key) {
            it.copy(
                topSongs = localTopSongs.distinctBy { s -> s.id }.toImmutableList(),
                isLoadingTopSongs = false,
                biography = null,
                similarArtists = persistentListOf(),
                isLoadingInfo = false,
                hasLoaded = true,
                loadedArtistName = artistName.ifEmpty { null },
                loadedOffline = false,
                loadedAtMs = clockMs(),
            )
        }
    }

    private suspend fun loadPluginArtistInfo(
        key: DetailRouteKey,
        serverId: ServerId,
        artistId: String,
        artistSeed: Artist,
        epoch: Long,
        authRevision: Long,
        offlineNow: Boolean,
        silentRevalidate: Boolean = false,
    ) {
        val registry = sourceRegistry
        val supportsArtistInfo = registry?.getSource(serverId)?.capabilities?.supportsArtistInfo == true
        if (!supportsArtistInfo || offlineNow) {
            updateState(key) {
                it.copy(
                    isLoadingTopSongs = false,
                    isLoadingInfo = false,
                    hasLoaded = true,
                    loadedArtistName = artistSeed.name,
                    loadedOffline = offlineNow,
                    loadedAtMs = clockMs(),
                )
            }
            return
        }

        if (!silentRevalidate) {
            updateState(key) { it.copy(isLoadingInfo = true) }
        }
        val info = runSuspendCatching {
            registry.getArtistInfo(serverId, artistSeed).getOrNull()
        }.getOrNull()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId) || (authRevisions[serverId] ?: 0L) != authRevision) {
            return
        }

        val sanitizedBio = ArtistBiographySanitizer.sanitize(info?.biography)
        val resolvedAvatarUrl = info?.avatarUrl?.trim()?.takeIf { it.isNotEmpty() }
        val filteredSimilar = info?.similarArtists
            .orEmpty()
            .asSequence()
            .filter { candidate -> candidate.id.isNotBlank() && candidate.id != artistId }
            .distinctBy { it.id }
            .take(SIMILAR_ARTISTS_LIMIT)
            .toImmutableList()
        val resolvedTopSongs = info?.topSongs.orEmpty().distinctBy { it.id }.toImmutableList()

        updateState(key) { existing ->
            existing.copy(
                biography = sanitizedBio ?: existing.biography,
                similarArtists = if (filteredSimilar.isNotEmpty()) filteredSimilar else existing.similarArtists,
                artistAvatarUrl = resolvedAvatarUrl ?: existing.artistAvatarUrl,
                heroImages = if (!info?.heroImages.isNullOrEmpty()) info!!.heroImages else existing.heroImages,
                aliases = if (!info?.aliases.isNullOrEmpty()) info!!.aliases else existing.aliases,
                region = info?.region?.trim()?.takeIf { it.isNotEmpty() } ?: existing.region,
                genres = if (!info?.genres.isNullOrEmpty()) info!!.genres else existing.genres,
                origin = info?.origin?.trim()?.takeIf { it.isNotEmpty() } ?: existing.origin,
                birthDate = info?.birthDate?.trim()?.takeIf { it.isNotEmpty() } ?: existing.birthDate,
                externalUrl = info?.externalUrl?.trim()?.takeIf { it.isNotEmpty() } ?: existing.externalUrl,
                latestRelease = info?.latestRelease ?: existing.latestRelease,
                featuredRelease = info?.featuredRelease ?: existing.featuredRelease,
                pluginInfoTopSongs = if (resolvedTopSongs.isNotEmpty()) resolvedTopSongs else existing.pluginInfoTopSongs,
                actionCapabilities = info?.actions ?: existing.actionCapabilities,
                isLoadingInfo = false,
                hasLoaded = true,
                loadedArtistName = artistSeed.name,
                loadedOffline = false,
                loadedAtMs = clockMs(),
            )
        }
        if (resolvedAvatarUrl != null) {
            onPluginArtistAvatarResolved(serverId, artistId, resolvedAvatarUrl)
        }
    }

    private suspend fun loadCatalogArtistExtras(
        key: DetailRouteKey,
        serverId: ServerId,
        artistId: String,
        artistName: String,
        artistSeed: Artist?,
        offlineNow: Boolean,
        epoch: Long,
        silentRevalidate: Boolean = false,
    ) {
        if (!silentRevalidate) {
            updateState(key) { it.copy(isLoadingTopSongs = true, isLoadingInfo = !offlineNow) }
        }
        val registry = sourceRegistry
        val canFetchInfo = !offlineNow &&
            registry != null &&
            registry.getSource(serverId) != null &&
            registry.capabilitiesFor(serverId)?.supportsArtistInfo == true
        val (localTopSongs, resolvedInfo) = coroutineScope {
            val topDeferred = async {
                runSuspendCatching {
                    libraryRepository.getTopSongsByArtist(serverId, artistId, limit = TOP_SONGS_LIMIT)
                }.getOrDefault(persistentListOf())
            }
            val infoDeferred = async {
                if (canFetchInfo) {
                    val seed = artistSeed ?: Artist(
                        id = artistId,
                        serverId = serverId,
                        name = artistName.ifEmpty { artistId },
                    )
                    runSuspendCatching {
                        registry.getArtistInfo(serverId, seed).getOrNull()
                    }.getOrNull()
                } else {
                    null
                }
            }
            topDeferred.await() to infoDeferred.await()
        }
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
        val remoteTopSongs = resolvedInfo?.topSongs.orEmpty().distinctBy { it.id }.toImmutableList()
        val resolvedTopSongs = remoteTopSongs.ifEmpty {
            localTopSongs.distinctBy { it.id }.toImmutableList()
        }
        val resolvedBio = ArtistBiographySanitizer.sanitize(resolvedInfo?.biography)
        val resolvedAvatarUrl = resolvedInfo?.avatarUrl?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedExternalUrl = resolvedInfo?.externalUrl?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedSimilar = resolvedInfo?.similarArtists
            .orEmpty()
            .asSequence()
            .filter { candidate -> candidate.id.isNotBlank() && candidate.id != artistId }
            .distinctBy { it.id }
            .take(SIMILAR_ARTISTS_LIMIT)
            .toImmutableList()

        updateState(key) { existing ->
            existing.copy(
                topSongs = resolvedTopSongs,
                isLoadingTopSongs = false,
                biography = resolvedBio ?: existing.biography,
                similarArtists = if (resolvedSimilar.isNotEmpty()) resolvedSimilar else existing.similarArtists,
                artistAvatarUrl = resolvedAvatarUrl ?: existing.artistAvatarUrl,
                heroImages = if (!resolvedInfo?.heroImages.isNullOrEmpty()) resolvedInfo!!.heroImages else existing.heroImages,
                aliases = if (!resolvedInfo?.aliases.isNullOrEmpty()) resolvedInfo!!.aliases else existing.aliases,
                region = resolvedInfo?.region?.trim()?.takeIf { it.isNotEmpty() } ?: existing.region,
                genres = if (!resolvedInfo?.genres.isNullOrEmpty()) resolvedInfo!!.genres else existing.genres,
                origin = resolvedInfo?.origin?.trim()?.takeIf { it.isNotEmpty() } ?: existing.origin,
                birthDate = resolvedInfo?.birthDate?.trim()?.takeIf { it.isNotEmpty() } ?: existing.birthDate,
                externalUrl = resolvedExternalUrl ?: existing.externalUrl,
                latestRelease = resolvedInfo?.latestRelease ?: existing.latestRelease,
                featuredRelease = resolvedInfo?.featuredRelease ?: existing.featuredRelease,
                actionCapabilities = resolvedInfo?.actions ?: existing.actionCapabilities,
                isLoadingInfo = false,
                hasLoaded = true,
                loadedArtistName = artistName.ifEmpty { null },
                loadedOffline = offlineNow,
                loadedAtMs = clockMs(),
            )
        }
        if (serverId.isPluginId && resolvedAvatarUrl != null) {
            onPluginArtistAvatarResolved(serverId, artistId, resolvedAvatarUrl)
        }
    }

    private fun updateState(
        key: DetailRouteKey,
        transform: (ArtistExtrasState) -> ArtistExtrasState,
    ) {
        extrasStates.update { map ->
            val current = map[key] ?: ArtistExtrasState()
            RouteDetailStateCache.putBounded(map, key, transform(current), cacheLimit)
        }
    }

    suspend fun awaitPendingForTest() {
        inFlightJobs.values.map { it.job }.forEach { it.join() }
    }

    fun onAuthStateChanged(serverId: ServerId) {
        authRevisions[serverId] = (authRevisions[serverId] ?: 0L) + 1L
        val keysToCancel = inFlightJobs.keys.filter { it.serverId == serverId }
        keysToCancel.forEach { key -> inFlightJobs.remove(key)?.job?.cancel() }
        extrasStates.update { map -> map.filterKeys { it.serverId != serverId } }
    }

    fun cancelAll() {
        inFlightJobs.values.forEach { it.job.cancel() }
        inFlightJobs.clear()
    }

    fun clearAll() {
        cancelAll()
        authRevisions.clear()
        extrasStates.value = emptyMap()
    }

    companion object {
        const val TOP_SONGS_LIMIT: Int = 20
        const val SIMILAR_ARTISTS_LIMIT: Int = 16
    }
}
