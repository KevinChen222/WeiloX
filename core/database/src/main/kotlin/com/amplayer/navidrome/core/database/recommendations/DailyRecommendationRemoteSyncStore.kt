package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.DailyRecommendationDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.database.mapper.toGenreCrossRefs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId

/**
 * Remote sync collaborator for [DailyRecommendationStore]: supplemental song admission,
 * cross-device snapshot adoption, remote dislike merging, and remote deferral timestamps.
 */
internal class DailyRecommendationRemoteSyncStore(
    private val daoProvider: () -> DailyRecommendationDao,
    private val songDaoProvider: () -> SongDao,
    private val transactionRunner: suspend (suspend () -> Any?) -> Any?,
    private val guardedWrite: suspend (isCurrent: () -> Boolean, write: suspend () -> Boolean) -> Boolean,
    private val isCurrentClaim: suspend (RecommendationClaim) -> Boolean,
    private val ensureToken: suspend (ServerId) -> String?,
    private val prepareClaim: suspend (ServerId, String, Long, String) -> RecommendationClaim?,
    private val readSnapshot: suspend (ServerId, String, Long, String?, List<String>) -> RecommendationSnapshot?,
    private val sourceRow: (ServerId, String, String) -> DailyRecommendationSourceEntity,
    private val newToken: () -> String,
) {
    private val dao by lazy { daoProvider() }
    private val songs by lazy { songDaoProvider() }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> inTransaction(block: suspend () -> T): T = transactionRunner { block() } as T

    suspend fun admitSupplement(
        claim: RecommendationClaim,
        songs: List<Song>,
        isCurrent: () -> Boolean,
    ): Boolean {
        if (songs.isEmpty() || songs.size > MAX_SUPPLEMENT || claim.serverId.isLocalFolderId) return false
        val folderId = claim.folderKey.folderIdOrNull()
        if (folderId != null && songs.any { it.serverId != claim.serverId || it.musicFolderId != folderId }) return false
        if (!claim.serverId.matchesScope(claim.folderKey, folderId) ||
            songs.any { it.serverId != claim.serverId || it.id.isBlank() }
        ) return false
        if (!isCurrent()) return false
        return guardedWrite(isCurrent) {
            if (!isCurrentClaim(claim)) return@guardedWrite false
            val entities = songs.distinctBy { it.id }
            this@DailyRecommendationRemoteSyncStore.songs.insertMissingSongsWithRefs(
                serverId = claim.serverId.value,
                songs = entities.map { it.toEntity() },
                artistRefs = entities.flatMap { it.toArtistCrossRefs() },
                genreRefs = entities.flatMap { it.toGenreCrossRefs() },
            )
            val membership = entities.mapNotNull { song ->
                song.musicFolderId?.takeIf(String::isNotBlank)?.let {
                    DailyRecommendationFolderMembershipEntity(claim.serverId.value, song.id, it)
                }
            }
            // A supplemental list must not overwrite a newer catalog membership.
            if (membership.isNotEmpty()) dao.insertMissingFolderMembership(membership)
            true
        }
    }

    suspend fun adoptRemoteSnapshot(
        serverId: ServerId,
        folderKey: String,
        calendarDay: Int,
        manualOrdinal: Int,
        algorithmVersion: Int,
        songs: List<Song>,
        nowMs: Long,
        zoneId: ZoneId,
    ): RecommendationSnapshot? {
        if (serverId.isLocalFolderId || songs.isEmpty() ||
            manualOrdinal !in 0..DailyRecommendationStore.MAX_MANUAL_ORDINAL || algorithmVersion < 1
        ) {
            return null
        }
        val day = normalizeCalendarDayToEpochDay(calendarDay) ?: return null
        val folderId = folderKey.folderIdOrNull()
        if (!isValidFolderKey(folderKey) || !serverId.matchesScope(folderKey, folderId)) return null
        val scopedSongs = songs.asSequence()
            .filter { it.serverId == serverId && it.id.isNotBlank() }
            .distinctBy { it.id }
            .take(DailyRecommendationStore.MAX_SNAPSHOT_SONGS)
            .map { song ->
                if (folderId != null && song.musicFolderId.isNullOrBlank()) {
                    song.copy(musicFolderId = folderId)
                } else {
                    song
                }
            }
            .toList()
        if (scopedSongs.isEmpty()) return null

        val token = ensureToken(serverId) ?: return null
        val claim = prepareClaim(serverId, folderKey, day, token) ?: return null
        if (!admitSupplement(claim, scopedSongs, isCurrent = { true })) return null

        val committed = inTransaction {
            if (!isCurrentClaim(claim)) return@inTransaction false
            val server = serverId.value
            val eligible = scopedSongs.all { song ->
                if (folderId == null) {
                    dao.songExists(server, song.id)
                } else {
                    dao.folderMembershipExists(server, song.id, folderId)
                }
            }
            if (!eligible) return@inTransaction false
            val previous = dao.snapshotForDay(server, folderKey, day)
            if (previous != null && previous.revision >= claim.revision) return@inTransaction false
            val previousOrdinal = previous?.manualOrdinal ?: 0
            if (manualOrdinal < previousOrdinal) return@inTransaction false
            val state = DailyRecommendationSnapshotEntity.READY
            val updated = dao.updateSnapshot(
                serverId = server,
                folderKey = folderKey,
                day = day,
                revision = claim.revision,
                state = state,
                algorithmVersion = algorithmVersion,
                generatedAtMs = nowMs,
                zoneId = zoneId.id,
                manualOrdinal = manualOrdinal,
                itemCount = scopedSongs.size,
                coldUpgradeUsed = previous?.coldUpgradeUsed == true,
                repairUsed = previous?.repairUsed == true,
                catalogEpoch = claim.catalogEpoch,
            )
            if (updated == 0) {
                dao.insertSnapshot(
                    DailyRecommendationSnapshotEntity(
                        serverId = server,
                        folderKey = folderKey,
                        day = day,
                        revision = claim.revision,
                        state = state,
                        algorithmVersion = algorithmVersion,
                        generatedAtMs = nowMs,
                        zoneId = zoneId.id,
                        manualOrdinal = manualOrdinal,
                        itemCount = scopedSongs.size,
                        coldUpgradeUsed = false,
                        repairUsed = false,
                        catalogEpoch = claim.catalogEpoch,
                    ),
                )
            }
            dao.deleteItems(server, folderKey, day)
            dao.insertItems(
                scopedSongs.mapIndexed { position, song ->
                    DailyRecommendationItemEntity(
                        serverId = server,
                        folderKey = folderKey,
                        day = day,
                        position = position,
                        songId = song.id,
                        lane = "REMOTE",
                        reasonCode = null,
                    )
                },
            )
            dao.updateAfterPublish(
                serverId = server,
                folderKey = folderKey,
                cursor = null,
                now = nowMs,
                manual = manualOrdinal > previousOrdinal,
                algorithmVersion = algorithmVersion,
            )
            true
        }
        if (!committed) return null
        return readSnapshot(serverId, folderKey, day, folderId, emptyList())
    }

    suspend fun mergeRemoteDislikes(
        serverId: ServerId,
        songIds: Collection<String>,
        nowMs: Long,
    ): Int {
        if (nowMs < 0L) return 0
        val normalized = songIds.asSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
            .toList()
        if (normalized.isEmpty()) return 0
        return inTransaction {
            val server = serverId.value
            val existingSource = dao.source(server)
            if (existingSource == null) {
                dao.upsertSource(sourceRow(serverId, newToken(), DailyRecommendationSourceEntity.ACTIVE))
            } else if (existingSource.state != DailyRecommendationSourceEntity.ACTIVE) {
                return@inTransaction 0
            }
            val existingDislikes = dao.allDislikedSongIds(server).toHashSet()
            var inserted = 0
            for (songId in normalized) {
                if (existingDislikes.add(songId)) {
                    dao.upsertListenEvent(
                        DailyRecommendationListenEventEntity(
                            serverId = server,
                            eventId = "$REMOTE_DISLIKE_EVENT_PREFIX$songId",
                            songId = songId,
                            occurredAtMs = nowMs,
                            outcome = DailyRecommendationListenEventEntity.DISLIKE,
                            heardMs = 0L,
                        ),
                    )
                    inserted++
                }
            }
            inserted
        }
    }

    suspend fun listDislikedSongIds(serverId: ServerId): Set<String> =
        dao.allDislikedSongIds(serverId.value).toSet()

    suspend fun remoteNotBefore(serverId: ServerId): Long? = dao.source(serverId.value)?.remoteNotBeforeMs

    suspend fun deferRemote(serverId: ServerId, token: String, notBeforeMs: Long): Boolean =
        dao.setRemoteNotBefore(serverId.value, token, notBeforeMs) > 0

    private fun normalizeCalendarDayToEpochDay(calendarDay: Int): Long? = when {
        calendarDay >= 19_000_000 -> {
            val year = calendarDay / 10_000
            val month = (calendarDay / 100) % 100
            val dayOfMonth = calendarDay % 100
            try {
                LocalDate.of(year, month, dayOfMonth).toEpochDay()
            } catch (_: DateTimeException) {
                null
            }
        }
        calendarDay >= 0 -> calendarDay.toLong()
        else -> null
    }

    private companion object {
        const val REMOTE_DISLIKE_EVENT_PREFIX = "remote-dislike:"
        const val MAX_SUPPLEMENT = 40
    }
}
