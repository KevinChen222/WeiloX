package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Coordinates starred songs, albums, and artists observation and server reconciliation while
 * respecting pending optimistic star mutations and cache freshness generations.
 */
internal class StarredReconciliationCoordinator(
    private val songDao: SongDao,
    private val albumDao: AlbumDao,
    private val artistDao: ArtistDao,
    private val syncMutationDao: SyncMutationDao,
    private val sourceRegistry: SourceRegistry?,
    private val canMirrorRemoteCatalog: (ServerId) -> Boolean,
    private val otherCacheRepository: OtherCacheRepository,
    private val effectiveFolder: suspend (ServerId, String?) -> String?,
    private val catalogGeneration: (ServerId) -> Long,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val persistAlbums: suspend (ServerId, List<Album>, Boolean) -> Unit,
    private val persistSongs: suspend (ServerId, List<Song>, Boolean) -> Unit,
    private val persistRecommendationMembership: suspend (ServerId, List<Song>) -> Unit,
) {
    private class StarReconciliationDeferred : Exception()

    private val starredRefreshes = FreshRequestCache<LibraryBrowseScope, Unit>(ttlMs = 0L)

    fun observeStarred(serverId: ServerId): Flow<StarredItems> = combine(
        observeStarredArtists(serverId),
        observeStarredAlbums(serverId),
        observeStarredSongs(serverId),
    ) { artists, albums, songs ->
        StarredItems(
            artists = artists,
            albums = albums,
            songs = songs,
        )
    }

    fun observeStarredSongs(serverId: ServerId): Flow<ImmutableList<Song>> =
        songDao.observeStarredSongs(serverId.value)
            .map { songs -> songs.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    fun observeStarredAlbums(serverId: ServerId): Flow<ImmutableList<Album>> =
        albumDao.observeStarredAlbums(serverId.value)
            .map { albums -> albums.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        artistDao.observeStarredArtists(serverId.value)
            .map { artists -> artists.map { it.toDomain() }.toImmutableList() }
            .distinctUntilChanged()

    fun observeStarredCount(serverId: ServerId): Flow<Int> = combine(
        artistDao.observeStarredCountByServer(serverId.value),
        albumDao.observeStarredCountByServer(serverId.value),
        songDao.observeStarredCountByServer(serverId.value),
    ) { artists, albums, songs -> artists + albums + songs }.distinctUntilChanged()

    suspend fun refreshStarred(
        serverId: ServerId,
        musicFolderId: String?,
    ): Result<Unit> = runStarReconciliation(
        serverId = serverId,
        musicFolderId = musicFolderId,
        force = true,
        afterQueueDrain = false,
    )

    suspend fun reconcileStarred(
        serverId: ServerId,
        musicFolderId: String?,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runStarReconciliation(
        serverId = serverId,
        musicFolderId = musicFolderId,
        force = afterQueueDrain,
        afterQueueDrain = afterQueueDrain,
    )

    fun invalidate(serverId: ServerId) {
        starredRefreshes.invalidate { it.serverId == serverId }
    }

    private suspend fun runStarReconciliation(
        serverId: ServerId,
        musicFolderId: String?,
        force: Boolean,
        afterQueueDrain: Boolean,
    ): Result<Unit> = runSuspendCatching {
        if (!canMirrorRemoteCatalog(serverId) || sourceRegistry == null) return@runSuspendCatching
        val folder = effectiveFolder(serverId, musicFolderId)
        val folderScope = folder.orEmpty()
        val scope = LibraryBrowseScope(serverId, folder)
        if (afterQueueDrain) {
            starredRefreshes.invalidateInFlight(scope)
            otherCacheRepository.invalidate(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
            )
        } else if (!force &&
            otherCacheRepository.isFresh(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = folderScope,
            )
        ) {
            otherCacheRepository.touchAccessed(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = folderScope,
            )
            return@runSuspendCatching
        }
        try {
            starredRefreshes.loadChecked(scope, force = true) { isCurrent ->
                reconcileStarredInRoom(serverId, folder, isCurrent)
            }
        } catch (_: StarReconciliationDeferred) {
            // Pending optimistic mutations take precedence; this attempt earns no freshness.
        }
    }

    private suspend fun reconcileStarredInRoom(
        serverId: ServerId,
        musicFolderId: String?,
        isCurrent: () -> Boolean,
    ) {
        if (syncMutationDao.getPendingStarMutations(serverId.value, limit = 1).isNotEmpty()) {
            throw StarReconciliationDeferred()
        }
        val startGen = otherCacheRepository.currentGeneration()
        val startCatalogGen = catalogGeneration(serverId)
        val registry = checkNotNull(sourceRegistry)
        val starred = registry.syncCatalogPage(
            serverId = serverId,
            request = CatalogSyncPageRequest(
                scope = CatalogSyncScope.STARRED,
                musicFolderId = musicFolderId.orEmpty(),
            ),
        ).getOrThrow().starred ?: StarredItems()
        currentCoroutineContext().ensureActive()
        check(
            starred.artists.all { it.serverId == serverId } &&
                starred.albums.all { it.serverId == serverId } &&
                starred.songs.all { it.serverId == serverId },
        ) { "Favorites belong to a different server" }
        runInTransaction {
            if (syncMutationDao.getPendingStarMutations(serverId.value, limit = 1).isNotEmpty() || !isCurrent()) {
                throw StarReconciliationDeferred()
            }
            if (otherCacheRepository.currentGeneration() != startGen ||
                catalogGeneration(serverId) != startCatalogGen
            ) {
                return@runInTransaction
            }
            val existingArtistsById = if (starred.artists.isNotEmpty()) {
                HashMap<String, ArtistEntity>(starred.artists.size).apply {
                    starred.artists.map { it.id }.chunked(SQLITE_SAFE_IN_CLAUSE_LIMIT).forEach { chunk ->
                        artistDao.getArtistsByIds(serverId.value, chunk).forEach { existing ->
                            put(existing.id, existing)
                        }
                    }
                }
            } else {
                emptyMap()
            }
            if (musicFolderId == null) {
                artistDao.clearStarredFlags(serverId.value)
                albumDao.clearStarredFlags(serverId.value)
                songDao.clearStarredFlags(serverId.value)
            } else {
                albumDao.clearStarredFlagsForFolder(serverId.value, musicFolderId)
                songDao.clearStarredFlagsForFolder(serverId.value, musicFolderId)
            }
            if (starred.artists.isNotEmpty()) {
                val mergedStarredArtists = starred.artists.map { incoming ->
                    val entity = incoming.copy(isStarred = true).toEntity()
                    val existing = existingArtistsById[entity.id] ?: return@map entity
                    entity.copy(
                        sortName = entity.sortName?.takeIf { it.isNotBlank() } ?: existing.sortName,
                        coverArtId = entity.coverArtId?.takeIf { it.isNotBlank() } ?: existing.coverArtId,
                        artistImageUrl = entity.artistImageUrl?.takeIf { it.isNotBlank() } ?: existing.artistImageUrl,
                        albumCount = if (entity.albumCount > 0) entity.albumCount else existing.albumCount,
                        starredAtEpochMs = entity.starredAtEpochMs ?: existing.starredAtEpochMs,
                        sourcePayloadJson = entity.sourcePayloadJson?.takeIf { it.isNotBlank() }
                            ?: existing.sourcePayloadJson,
                    )
                }
                artistDao.upsertArtists(mergedStarredArtists)
            }
            if (starred.albums.isNotEmpty()) {
                val starredAlbums = normalizeAlbumsFolder(
                    starred.albums.map { it.copy(isStarred = true) },
                    musicFolderId,
                )
                persistAlbums(serverId, starredAlbums, true)
            }
            if (starred.songs.isNotEmpty()) {
                val starredSongs = normalizeSongsFolder(
                    starred.songs.map { it.copy(isStarred = true) },
                    musicFolderId,
                )
                persistSongs(serverId, starredSongs, true)
                persistRecommendationMembership(serverId, starred.songs)
            }
            if (!isCurrent()) throw StarReconciliationDeferred()
            otherCacheRepository.markValidated(
                serverId = serverId,
                kind = CacheResourceKind.FAVORITES_AND_PLAYLISTS,
                resourceId = STARRED_RESOURCE_ID,
                folderScope = musicFolderId.orEmpty(),
                completeness = CacheCompleteness.FULL,
                expectedGeneration = startGen,
            )
        }
    }

    private companion object {
        const val STARRED_RESOURCE_ID = "starred"
    }
}
