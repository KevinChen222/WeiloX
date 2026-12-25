package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Refreshes server-side recommendation signals (`playCount`, `playedAtEpochMs`, `userRating`)
 * from recent/frequent album details with per-server cooldown gating, and records recommendation
 * folder membership rows from raw remote responses.
 */
internal class RecommendationSignalSyncDelegate(
    private val database: AmPlayerDatabase,
    private val sourceRegistry: SourceRegistry?,
    private val canMirrorRemoteCatalog: (ServerId) -> Boolean,
    private val catalogGeneration: (ServerId) -> Long,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val nowMsProvider: () -> Long,
    private val persistAlbums: suspend (ServerId, List<Album>, Boolean) -> Unit,
    private val persistSongs: suspend (ServerId, List<Song>, Boolean) -> Unit,
) {
    private val recoSignalRefreshLocks = ConcurrentHashMap<ServerId, Mutex>()
    private val recoSignalLastRefreshedAtMs = ConcurrentHashMap<ServerId, Long>()

    fun invalidate(serverId: ServerId) {
        recoSignalLastRefreshedAtMs.remove(serverId)
    }

    suspend fun persistRecommendationMembership(serverId: ServerId, rawSongs: List<Song>) {
        if (!canMirrorRemoteCatalog(serverId)) return
        // Use the raw response, never the catalog copy with a synthesized request folder.
        val membership = rawSongs.asSequence().filter { it.serverId == serverId }.mapNotNull { song ->
            song.musicFolderId?.takeIf(String::isNotBlank)?.let {
                DailyRecommendationFolderMembershipEntity(serverId.value, song.id, it)
            }
        }.distinctBy { it.songId }.toList()
        if (membership.isNotEmpty()) database.dailyRecommendationDao().upsertFolderMembership(membership)
    }

    suspend fun refreshRecommendationServerSignals(
        serverId: ServerId,
        force: Boolean,
    ): Int {
        val registry = sourceRegistry ?: return 0
        if (!canMirrorRemoteCatalog(serverId)) return 0
        val lock = recoSignalRefreshLocks.computeIfAbsent(serverId) { Mutex() }
        return lock.withLock {
            val nowMs = nowMsProvider()
            val lastRefreshedAt = recoSignalLastRefreshedAtMs[serverId]
            if (!force && lastRefreshedAt != null && nowMs - lastRefreshedAt < RECO_SIGNAL_REFRESH_COOLDOWN_MS) {
                return@withLock 0
            }
            val startCatalogGen = catalogGeneration(serverId)
            val recentResult = runSuspendCatching {
                registry.syncCatalogPage(
                    serverId = serverId,
                    request = CatalogSyncPageRequest(
                        scope = CatalogSyncScope.ALBUM_LIST,
                        cursor = "0",
                        limit = RECO_SIGNAL_ALBUM_LIST_SIZE,
                        albumListType = AlbumListType.RECENT,
                        background = true,
                    ),
                ).getOrThrow().albums
            }
            val frequentResult = runSuspendCatching {
                registry.syncCatalogPage(
                    serverId = serverId,
                    request = CatalogSyncPageRequest(
                        scope = CatalogSyncScope.ALBUM_LIST,
                        cursor = "0",
                        limit = RECO_SIGNAL_ALBUM_LIST_SIZE,
                        albumListType = AlbumListType.FREQUENT,
                        background = true,
                    ),
                ).getOrThrow().albums
            }
            if (recentResult.isFailure && frequentResult.isFailure) {
                return@withLock 0
            }
            val candidateAlbumIds = LinkedHashSet<String>()
            for (album in recentResult.getOrNull().orEmpty()) {
                if (album.serverId == serverId && album.id.isNotBlank()) {
                    candidateAlbumIds.add(album.id)
                }
            }
            for (album in frequentResult.getOrNull().orEmpty()) {
                if (album.serverId == serverId && album.id.isNotBlank()) {
                    candidateAlbumIds.add(album.id)
                }
            }
            val targetAlbumIds = candidateAlbumIds.take(RECO_SIGNAL_MAX_ALBUMS)
            if (targetAlbumIds.isEmpty()) {
                recoSignalLastRefreshedAtMs[serverId] = nowMsProvider()
                return@withLock 0
            }
            val albumsById = LinkedHashMap<String, Album>(targetAlbumIds.size)
            val songsById = LinkedHashMap<String, Song>()
            var succeededAlbums = 0
            for (albumId in targetAlbumIds) {
                currentCoroutineContext().ensureActive()
                val detail = try {
                    registry.getAlbumDetail(
                        serverId = serverId,
                        album = Album(id = albumId, serverId = serverId, title = albumId, displayArtist = ""),
                        page = 1,
                    ).getOrThrow().toAlbumWithSongs()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    continue
                }
                if (detail.album.serverId != serverId) continue
                succeededAlbums++
                val normalizedSongs = detail.songs
                    .filter { it.serverId == serverId && it.id.isNotBlank() }
                    .map { song ->
                        val resolvedTitle = song.albumTitle ?: detail.album.title
                        if (song.albumId == albumId && song.albumTitle == resolvedTitle) {
                            song
                        } else {
                            song.copy(albumId = albumId, albumTitle = resolvedTitle)
                        }
                    }
                albumsById[albumId] = detail.album.copy(
                    id = albumId,
                    songCount = maxOf(detail.album.songCount, normalizedSongs.size),
                )
                for (song in normalizedSongs) {
                    songsById[song.id] = song
                }
            }
            if (succeededAlbums == 0) {
                return@withLock 0
            }
            val fetchedSongs = songsById.values.toList()
            val fetchedAlbums = albumsById.values.toList()
            var committedCount = 0
            if (fetchedSongs.isNotEmpty() || fetchedAlbums.isNotEmpty()) {
                runInTransaction {
                    if (catalogGeneration(serverId) != startCatalogGen) return@runInTransaction
                    if (fetchedAlbums.isNotEmpty()) {
                        persistAlbums(serverId, fetchedAlbums, true)
                    }
                    if (fetchedSongs.isNotEmpty()) {
                        // Server values overwrite playCount / playedAtEpochMs / userRating directly without max().
                        persistSongs(serverId, fetchedSongs, true)
                        persistRecommendationMembership(serverId, fetchedSongs)
                        committedCount = fetchedSongs.size
                    }
                }
            }
            if (catalogGeneration(serverId) == startCatalogGen) {
                recoSignalLastRefreshedAtMs[serverId] = nowMsProvider()
            }
            committedCount
        }
    }

    private companion object {
        const val RECO_SIGNAL_REFRESH_COOLDOWN_MS = 6L * 60L * 60L * 1_000L
        const val RECO_SIGNAL_ALBUM_LIST_SIZE = 20
        const val RECO_SIGNAL_MAX_ALBUMS = 16
    }
}
