package com.amplayer.navidrome.ui.browse

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistBiographySanitizer
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.util.runCatchingCancellable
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
 * Route-scoped auxiliary artist data (Top Songs, sanitized biography, and similar artists).
 * Cached in a bounded LRU map (`<= 16` entries) inside [ArtistExtrasCoordinator].
 */
@Immutable
data class ArtistExtrasState(
    val topSongs: ImmutableList<Song> = persistentListOf(),
    val isLoadingTopSongs: Boolean = false,
    val biography: String? = null,
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val artistAvatarUrl: String? = null,
    val isLoadingInfo: Boolean = false,
    val hasLoaded: Boolean = false,
    internal val loadedArtistName: String? = null,
    internal val loadedOffline: Boolean = false,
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
    private val subsonicApiClient: SubsonicApiClient,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val sourceRegistry: SourceRegistry?,
    private val isOfflineMode: () -> Boolean,
    private val cacheLimit: Int = BROWSE_DETAIL_CACHE_LIMIT,
    private val onPluginArtistAvatarResolved: (ServerId, String, String) -> Unit = { _, _, _ -> },
) {
    private data class InFlightRequest(
        val job: Job,
        val artistName: String,
        val offline: Boolean,
    )

    private val extrasStates = MutableStateFlow<Map<DetailRouteKey, ArtistExtrasState>>(emptyMap())
    private val inFlightJobs = mutableMapOf<DetailRouteKey, InFlightRequest>()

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
        if (serverId.isPluginId || artistId.isBlank()) {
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
                if (!upgradedName && !cameOnline) {
                    if (serverId.isPluginId) {
                        existing.artistAvatarUrl?.takeUnless(String::isBlank)?.let { cachedAvatar ->
                            onPluginArtistAvatarResolved(serverId, artistId, cachedAvatar)
                        }
                    }
                    return
                }
            }
        }

        inFlightJobs.remove(key)?.job?.cancel()

        val job = scope.launch {
            try {
                when {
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
                        offlineNow = offlineNow,
                    )

                    serverId.isLocalFolderId -> loadLocalFolderTopSongs(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistName = normalizedName,
                        epoch = epoch,
                    )

                    else -> loadSubsonicArtistExtras(
                        key = key,
                        serverId = serverId,
                        artistId = artistId,
                        artistName = normalizedName,
                        offlineNow = offlineNow,
                        epoch = epoch,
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
    ) {
        updateState(key) { it.copy(isLoadingTopSongs = true, isLoadingInfo = false) }
        val localTopSongs = runCatchingCancellable {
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
            )
        }
    }

    private suspend fun loadPluginArtistInfo(
        key: DetailRouteKey,
        serverId: ServerId,
        artistId: String,
        artistSeed: Artist,
        epoch: Long,
        offlineNow: Boolean,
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
                )
            }
            return
        }

        updateState(key) { it.copy(isLoadingInfo = true) }
        val info = runCatchingCancellable {
            registry.getArtistInfo(serverId, artistSeed).getOrNull()
        }.getOrNull()
        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return

        val sanitizedBio = ArtistBiographySanitizer.sanitize(info?.biography)
        val resolvedAvatarUrl = info?.avatarUrl?.trim()?.takeIf { it.isNotEmpty() }
        val filteredSimilar = info?.similarArtists
            .orEmpty()
            .asSequence()
            .filter { candidate -> candidate.id.isNotBlank() && candidate.id != artistId }
            .distinctBy { it.id }
            .take(SIMILAR_ARTISTS_LIMIT)
            .toImmutableList()

        updateState(key) { existing ->
            existing.copy(
                biography = sanitizedBio ?: existing.biography,
                similarArtists = if (filteredSimilar.isNotEmpty()) filteredSimilar else existing.similarArtists,
                artistAvatarUrl = resolvedAvatarUrl ?: existing.artistAvatarUrl,
                isLoadingInfo = false,
                hasLoaded = true,
                loadedArtistName = artistSeed.name,
                loadedOffline = false,
            )
        }
        if (resolvedAvatarUrl != null) {
            onPluginArtistAvatarResolved(serverId, artistId, resolvedAvatarUrl)
        }
    }

    private suspend fun loadSubsonicArtistExtras(
        key: DetailRouteKey,
        serverId: ServerId,
        artistId: String,
        artistName: String,
        offlineNow: Boolean,
        epoch: Long,
    ) {
        if (offlineNow) {
            updateState(key) { it.copy(isLoadingTopSongs = true, isLoadingInfo = false) }
            val fallbackSongs = runCatchingCancellable {
                libraryRepository.getTopSongsByArtist(serverId, artistId, limit = TOP_SONGS_LIMIT)
            }.getOrDefault(persistentListOf())
            if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return
            updateState(key) { existing ->
                existing.copy(
                    topSongs = fallbackSongs.distinctBy { it.id }.toImmutableList(),
                    isLoadingTopSongs = false,
                    isLoadingInfo = false,
                    hasLoaded = true,
                    loadedArtistName = artistName.ifEmpty { null },
                    loadedOffline = true,
                )
            }
            return
        }

        updateState(key) { it.copy(isLoadingTopSongs = true, isLoadingInfo = true) }

        // Strictly bounded to 2 concurrent Subsonic requests (well within the 4-slot server budget).
        val (resolvedTopSongs, resolvedBio, resolvedSimilar) = coroutineScope {
            val topSongsDeferred = async {
                val remoteSongs = if (artistName.isNotEmpty()) {
                    runCatchingCancellable {
                        subsonicApiClient.getTopSongs(
                            serverId = serverId,
                            artistName = artistName,
                            count = TOP_SONGS_LIMIT,
                        )
                    }.getOrNull().orEmpty()
                } else {
                    emptyList()
                }
                if (remoteSongs.isNotEmpty()) {
                    remoteSongs.distinctBy { it.id }.toImmutableList()
                } else {
                    runCatchingCancellable {
                        libraryRepository.getTopSongsByArtist(
                            serverId = serverId,
                            artistId = artistId,
                            limit = TOP_SONGS_LIMIT,
                        )
                    }.getOrDefault(persistentListOf())
                        .distinctBy { it.id }
                        .toImmutableList()
                }
            }

            val artistInfoDeferred = async {
                runCatchingCancellable {
                    subsonicApiClient.getArtistInfo2(
                        serverId = serverId,
                        artistId = artistId,
                        count = SIMILAR_ARTISTS_LIMIT,
                    )
                }.getOrNull()
            }

            val topSongs = topSongsDeferred.await()
            val info = artistInfoDeferred.await()
            val bio = ArtistBiographySanitizer.sanitize(info?.biography)
            val similar = info?.similarArtists
                .orEmpty()
                .asSequence()
                .filter { candidate -> candidate.id.isNotBlank() && candidate.id != artistId }
                .distinctBy { it.id }
                .take(SIMILAR_ARTISTS_LIMIT)
                .toImmutableList()
            Triple(topSongs, bio, similar)
        }

        if (!sessionCoordinator.isSessionCurrent(epoch, serverId)) return

        updateState(key) { existing ->
            existing.copy(
                topSongs = resolvedTopSongs,
                isLoadingTopSongs = false,
                biography = resolvedBio ?: existing.biography,
                similarArtists = if (resolvedSimilar.isNotEmpty()) resolvedSimilar else existing.similarArtists,
                isLoadingInfo = false,
                hasLoaded = true,
                loadedArtistName = artistName.ifEmpty { null },
                loadedOffline = false,
            )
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

    fun cancelAll() {
        inFlightJobs.values.forEach { it.job.cancel() }
        inFlightJobs.clear()
    }

    fun clearAll() {
        cancelAll()
        extrasStates.value = emptyMap()
    }

    companion object {
        const val TOP_SONGS_LIMIT: Int = 20
        const val SIMILAR_ARTISTS_LIMIT: Int = 16
    }
}
