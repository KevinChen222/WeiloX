package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.CacheFreshnessLedgerDao
import com.amplayer.navidrome.core.database.dao.LyricsCacheDao
import com.amplayer.navidrome.core.database.dao.RemoteTrackProbeDao
import com.amplayer.navidrome.core.database.entity.CacheFreshnessLedgerEntity
import com.amplayer.navidrome.core.database.isDevicePlaylistId
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomOtherCacheRepository internal constructor(
    private val ledgerDao: CacheFreshnessLedgerDao,
    private val lyricsCacheDao: LyricsCacheDao,
    private val probeDao: RemoteTrackProbeDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val ttlProvider: (CacheResourceKind) -> Long = CacheRuntimePolicy::ttlMs,
) : OtherCacheRepository {

    @Inject
    constructor(
        database: AmPlayerDatabase,
    ) : this(
        ledgerDao = database.cacheFreshnessLedgerDao(),
        lyricsCacheDao = database.lyricsCacheDao(),
        probeDao = database.remoteTrackProbeDao(),
        runInTransaction = { block -> database.withTransaction { block() } },
        clockMs = System::currentTimeMillis,
        ttlProvider = CacheRuntimePolicy::ttlMs,
    )

    private val _clearGeneration = MutableStateFlow(0L)
    override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()

    // Single-flight coalescing so concurrent callers share one estimation query instead of
    // piling up on SQLiteConnectionPool; maintenanceLock serializes clear/evict mutations.
    private val estimateCoalescer = FreshRequestCache<String, DatabaseOtherCacheBytes>(ttlMs = 0L)
    private val maintenanceLock = Mutex()

    override fun currentGeneration(): Long = _clearGeneration.value

    override suspend fun isFresh(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String,
        folderScope: String,
        variant: String,
    ): Boolean {
        val entry = ledgerDao.getEntry(
            serverId = serverId.value,
            folderScope = folderScope,
            resourceKind = kind.name,
            resourceId = resourceId,
            variant = variant,
        ) ?: return false
        val completeness = CacheCompleteness.fromNameOrDefault(entry.completeness)
        if (!completeness.isAuthoritative) return false
        return isCacheTimestampFresh(
            validatedAtEpochMs = entry.lastValidatedAtEpochMs,
            nowEpochMs = clockMs(),
            ttlMs = ttlProvider(kind),
        )
    }

    override suspend fun markValidated(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String,
        folderScope: String,
        variant: String,
        completeness: CacheCompleteness,
        etag: String?,
        approxBytes: Long,
        expectedGeneration: Long?,
    ) {
        if (expectedGeneration != null && expectedGeneration != currentGeneration()) return
        val now = clockMs()
        runInTransaction {
            val activeGen = currentGeneration()
            if (expectedGeneration != null && expectedGeneration != activeGen) return@runInTransaction
            ledgerDao.upsert(
                CacheFreshnessLedgerEntity(
                    serverId = serverId.value,
                    folderScope = folderScope,
                    resourceKind = kind.name,
                    resourceId = resourceId,
                    variant = variant,
                    lastValidatedAtEpochMs = now,
                    lastAccessedAtEpochMs = now,
                    lastAttemptAtEpochMs = now,
                    retryNotBeforeEpochMs = 0L,
                    completeness = completeness.name,
                    etag = etag,
                    approxBytes = approxBytes.coerceAtLeast(0L),
                    generation = activeGen,
                ),
            )
        }
    }

    override suspend fun markAttemptFailed(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String,
        folderScope: String,
        variant: String,
        retryAfterMs: Long,
    ) {
        val now = clockMs()
        val retryNotBefore = if (retryAfterMs > 0L) now + retryAfterMs else 0L
        runInTransaction {
            val existing = ledgerDao.getEntry(
                serverId = serverId.value,
                folderScope = folderScope,
                resourceKind = kind.name,
                resourceId = resourceId,
                variant = variant,
            )
            ledgerDao.upsert(
                CacheFreshnessLedgerEntity(
                    serverId = serverId.value,
                    folderScope = folderScope,
                    resourceKind = kind.name,
                    resourceId = resourceId,
                    variant = variant,
                    lastValidatedAtEpochMs = existing?.lastValidatedAtEpochMs ?: 0L,
                    lastAccessedAtEpochMs = maxOf(existing?.lastAccessedAtEpochMs ?: 0L, now),
                    lastAttemptAtEpochMs = now,
                    retryNotBeforeEpochMs = retryNotBefore,
                    completeness = existing?.completeness ?: CacheCompleteness.UNKNOWN.name,
                    etag = existing?.etag,
                    approxBytes = existing?.approxBytes ?: 0L,
                    generation = existing?.generation ?: currentGeneration(),
                ),
            )
        }
    }

    override suspend fun touchAccessed(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String,
        folderScope: String,
        variant: String,
    ) {
        ledgerDao.touchAccessed(
            serverId = serverId.value,
            folderScope = folderScope,
            resourceKind = kind.name,
            resourceId = resourceId,
            variant = variant,
            accessedAtEpochMs = clockMs(),
        )
    }

    override suspend fun invalidate(
        serverId: ServerId,
        kind: CacheResourceKind?,
        resourceId: String?,
    ) {
        val srv = serverId.value
        when {
            kind == null && resourceId == null -> ledgerDao.deleteByServer(srv)
            kind != null && resourceId == null -> ledgerDao.deleteByServerAndKind(srv, kind.name)
            kind != null && resourceId != null -> ledgerDao.deleteByServerKindAndResource(srv, kind.name, resourceId)
            else -> ledgerDao.deleteByServerAndResource(srv, resourceId!!)
        }
    }

    override suspend fun estimateDatabaseOtherCacheBytes(
        serverId: ServerId?,
    ): DatabaseOtherCacheBytes {
        if (serverId != null && serverId.isLocalFolderId) {
            return DatabaseOtherCacheBytes()
        }
        val key = serverId?.value ?: ALL_SERVERS_ESTIMATE_KEY
        return estimateCoalescer.load(key, force = true) {
            estimateBytesInternal(serverId?.value)
        }
    }

    override suspend fun clearRemoteOtherCache(
        serverId: ServerId?,
    ): Long {
        if (serverId != null && serverId.isLocalFolderId) return 0L
        val targetServer = serverId?.value
        return maintenanceLock.withLock {
            // Increment generation atomically BEFORE entering the Room transaction so any in-flight
            // remote write that started before this clear rejects committing stale data back to Room.
            _clearGeneration.update { it + 1L }
            var freedBytes = 0L
            runInTransaction {
                val before = estimateBytesInternal(targetServer)
                ledgerDao.deleteRemote(targetServer)
                probeDao.deleteRemote(targetServer)
                ledgerDao.deleteRemoteLyricsCache(targetServer)
                ledgerDao.deleteRemoteKeys(targetServer)
                ledgerDao.deleteRemoteAlbumListEntries(targetServer)
                ledgerDao.deleteRemoteGenres(targetServer)
                ledgerDao.deleteRemoteMusicFolders(targetServer)
                ledgerDao.deleteRemoteNonDevicePlaylists(targetServer)
                ledgerDao.deleteUnprotectedRemoteSongs(targetServer)
                ledgerDao.deleteUnprotectedRemoteAlbums(targetServer)
                ledgerDao.deleteUnprotectedRemoteArtists(targetServer)
                val after = estimateBytesInternal(targetServer)
                freedBytes = (before.totalBytes - after.totalBytes).coerceAtLeast(0L)
            }
            estimateCoalescer.invalidateAll()
            freedBytes
        }
    }

    override suspend fun evictToQuota(
        allocation: OtherCacheQuotaAllocation,
    ): Long = maintenanceLock.withLock {
        var freedBytes = 0L
        runInTransaction {
            val before = estimateBytesInternal(null)
            evictProbesToQuota(before.probeBytes, allocation.probeBytes)
            evictLyricsToQuota(before.lyricsBytes, allocation.lyricsBytes)
            evictMetadataToQuota(before.metadataBytes, allocation.metadataBytes)
            val after = estimateBytesInternal(null)
            freedBytes = (before.totalBytes - after.totalBytes).coerceAtLeast(0L)
        }
        estimateCoalescer.invalidateAll()
        freedBytes
    }

    private suspend fun evictProbesToQuota(currentBytes: Long, limitBytes: Long) {
        if (limitBytes < 0L || currentBytes <= limitBytes) return
        val targetBytes = (limitBytes * EVICT_TARGET_PERCENT) / 100L
        var remaining = currentBytes
        repeat(MAX_EVICTION_PASSES) {
            if (remaining <= targetBytes) return
            val batch = probeDao.getOldestRemoteProbes(EVICT_BATCH_SIZE)
            if (batch.isEmpty()) return
            for (probe in batch) {
                if (remaining <= targetBytes) return
                probeDao.deleteBySongId(probe.serverId, probe.songId)
                ledgerDao.deleteByServerKindAndResource(
                    serverId = probe.serverId,
                    resourceKind = CacheResourceKind.REMOTE_TRACK_PROBE.name,
                    resourceId = probe.songId,
                )
                ledgerDao.deleteByServerKindAndResource(
                    serverId = probe.serverId,
                    resourceKind = CacheResourceKind.REMOTE_TRACK_PROBE_UNSUPPORTED.name,
                    resourceId = probe.songId,
                )
                val probeSize = if (probe.approxBytes > 0L) {
                    probe.approxBytes
                } else {
                    (probe.payloadJson.toByteArray(Charsets.UTF_8).size +
                        probe.sourceFingerprint.toByteArray(Charsets.UTF_8).size + 128).toLong()
                }
                remaining = (remaining - probeSize).coerceAtLeast(0L)
            }
            remaining = probeDao.estimateRemoteBytes(null)
        }
    }

    private suspend fun evictLyricsToQuota(currentBytes: Long, limitBytes: Long) {
        if (limitBytes < 0L || currentBytes <= limitBytes) return
        val targetBytes = (limitBytes * EVICT_TARGET_PERCENT) / 100L
        var remaining = currentBytes
        repeat(MAX_EVICTION_PASSES) {
            if (remaining <= targetBytes) return
            val batch = ledgerDao.getOldestRemoteLyricsForEviction(EVICT_BATCH_SIZE)
            if (batch.isEmpty()) return
            for (row in batch) {
                if (remaining <= targetBytes) return
                // Deletes only volatile cached lyrics; song_lyrics_user_offsets is never touched.
                lyricsCacheDao.deleteBySongId(row.serverId, row.songId)
                ledgerDao.deleteByServerKindAndResource(
                    serverId = row.serverId,
                    resourceKind = CacheResourceKind.REMOTE_LYRICS.name,
                    resourceId = row.songId,
                )
                remaining = (remaining - row.approxBytes).coerceAtLeast(0L)
            }
            remaining = ledgerDao.estimateRemoteLyricsBytes(null)
        }
    }

    private suspend fun evictMetadataToQuota(currentBytes: Long, limitBytes: Long) {
        if (limitBytes < 0L || currentBytes <= limitBytes) return
        val targetBytes = (limitBytes * EVICT_TARGET_PERCENT) / 100L
        var remaining = currentBytes

        // Phase 1: LRU eviction driven by cache_freshness_ledger.lastAccessedAtEpochMs.
        var phase1Pass = 0
        while (phase1Pass++ < MAX_EVICTION_PASSES && remaining > targetBytes) {
            val entries = ledgerDao.getOldestRemoteEntries(METADATA_LEDGER_KINDS, EVICT_BATCH_SIZE)
            if (entries.isEmpty()) break
            for (entry in entries) {
                if (remaining <= targetBytes) return
                when (entry.resourceKind) {
                    CacheResourceKind.ALBUM_TRACKS.name -> if (entry.resourceId.isNotBlank()) {
                        ledgerDao.deleteUnprotectedSongsForAlbum(entry.serverId, entry.resourceId)
                        ledgerDao.deleteUnprotectedAlbumById(entry.serverId, entry.resourceId)
                    }

                    CacheResourceKind.FAVORITES_AND_PLAYLISTS.name -> {
                        val id = entry.resourceId
                        if (id.isNotBlank() &&
                            !id.isDevicePlaylistId() &&
                            !id.startsWith("directory:") &&
                            id != "starred" &&
                            !id.startsWith("home:")
                        ) {
                            ledgerDao.deleteRemoteNonDevicePlaylistById(entry.serverId, id)
                        }
                    }

                    CacheResourceKind.HOME_DYNAMIC_FEED.name,
                    CacheResourceKind.CATALOG_PAGED_LIST.name -> {
                        ledgerDao.deleteRemoteAlbumListEntries(entry.serverId)
                        ledgerDao.deleteRemoteKeys(entry.serverId)
                    }
                }
                ledgerDao.deleteEntry(
                    serverId = entry.serverId,
                    folderScope = entry.folderScope,
                    resourceKind = entry.resourceKind,
                    resourceId = entry.resourceId,
                    variant = entry.variant,
                )
                remaining = estimateMetadataBytesInternal(null)
            }
        }

        // Phase 2: If still above target, sweep remaining oldest unprotected remote catalog rows.
        repeat(MAX_EVICTION_PASSES) {
            if (remaining <= targetBytes) return
            var progressed = false

            val playlists = ledgerDao.getOldestRemoteNonDevicePlaylists(EVICT_BATCH_SIZE)
            if (playlists.isNotEmpty()) {
                playlists.forEach { ledgerDao.deleteRemoteNonDevicePlaylistById(it.serverId, it.id) }
                progressed = true
                remaining = estimateMetadataBytesInternal(null)
                if (remaining <= targetBytes) return
            }

            val songs = ledgerDao.getOldestUnprotectedRemoteSongs(EVICT_BATCH_SIZE)
            if (songs.isNotEmpty()) {
                songs.groupBy { it.serverId }.forEach { (srv, rows) ->
                    rows.map { it.id }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                        ledgerDao.deleteUnprotectedSongsByIds(srv, chunk)
                    }
                }
                progressed = true
                remaining = estimateMetadataBytesInternal(null)
                if (remaining <= targetBytes) return
            }

            val albums = ledgerDao.getOldestUnprotectedRemoteAlbums(EVICT_BATCH_SIZE)
            if (albums.isNotEmpty()) {
                albums.forEach { ledgerDao.deleteUnprotectedAlbumById(it.serverId, it.id) }
                progressed = true
                remaining = estimateMetadataBytesInternal(null)
                if (remaining <= targetBytes) return
            }

            if (!progressed) {
                ledgerDao.deleteRemoteAlbumListEntries(null)
                ledgerDao.deleteRemoteKeys(null)
                ledgerDao.deleteRemoteGenres(null)
                ledgerDao.deleteRemoteMusicFolders(null)
                ledgerDao.deleteUnprotectedRemoteArtists(null)
                return
            }
        }
    }

    private suspend fun estimateBytesInternal(serverId: String?): DatabaseOtherCacheBytes {
        val metadataBytes = estimateMetadataBytesInternal(serverId)
        val lyricsBytes = ledgerDao.estimateRemoteLyricsBytes(serverId).coerceAtLeast(0L)
        val probeBytes = probeDao.estimateRemoteBytes(serverId).coerceAtLeast(0L)
        return DatabaseOtherCacheBytes(
            metadataBytes = metadataBytes,
            lyricsBytes = lyricsBytes,
            probeBytes = probeBytes,
        )
    }

    private suspend fun estimateMetadataBytesInternal(serverId: String?): Long = (
        ledgerDao.estimateClearableSongsBytes(serverId) +
            ledgerDao.estimateClearableAlbumsBytes(serverId) +
            ledgerDao.estimateClearableArtistsBytes(serverId) +
            ledgerDao.estimateClearablePlaylistsBytes(serverId) +
            ledgerDao.estimateClearablePlaylistRefsBytes(serverId) +
            ledgerDao.estimateRemoteListEntriesBytes(serverId) +
            ledgerDao.estimateRemoteKeysBytes(serverId) +
            ledgerDao.estimateRemoteGenresBytes(serverId) +
            ledgerDao.estimateRemoteMusicFoldersBytes(serverId) +
            ledgerDao.estimateRemoteMetadataLedgerBytes(serverId)
        ).coerceAtLeast(0L)

    private companion object {
        const val ALL_SERVERS_ESTIMATE_KEY = "__all__"
        const val EVICT_TARGET_PERCENT = 90L
        const val EVICT_BATCH_SIZE = 64
        const val MAX_EVICTION_PASSES = 32
        const val SQLITE_BIND_CHUNK_SIZE = 500

        val METADATA_LEDGER_KINDS = listOf(
            CacheResourceKind.ALBUM_TRACKS.name,
            CacheResourceKind.ARTIST_ALBUMS.name,
            CacheResourceKind.FAVORITES_AND_PLAYLISTS.name,
            CacheResourceKind.HOME_DYNAMIC_FEED.name,
            CacheResourceKind.CATALOG_PAGED_LIST.name,
            CacheResourceKind.STATIC_DETAILS.name,
            CacheResourceKind.SEARCH_SNAPSHOT.name,
        )
    }
}
