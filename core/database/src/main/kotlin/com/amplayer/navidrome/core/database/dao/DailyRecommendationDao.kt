package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationAffinityEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationFolderMembershipEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationItemEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationScopeStateEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSnapshotEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef

@Dao
interface DailyRecommendationDao {
    @Query("SELECT * FROM daily_reco_sources WHERE serverId = :serverId LIMIT 1")
    suspend fun source(serverId: String): DailyRecommendationSourceEntity?

    @Upsert
    suspend fun upsertSource(source: DailyRecommendationSourceEntity)

    @Query("UPDATE daily_reco_sources SET state = :state, lifecycleToken = :lifecycleToken WHERE serverId = :serverId")
    suspend fun revokeSource(serverId: String, state: String, lifecycleToken: String): Int

    @Query("UPDATE daily_reco_sources SET remoteNotBeforeMs = :notBeforeMs WHERE serverId = :serverId AND lifecycleToken = :token AND state = 'ACTIVE'")
    suspend fun setRemoteNotBefore(serverId: String, token: String, notBeforeMs: Long): Int

    @Query("DELETE FROM daily_reco_sources WHERE serverId = :serverId")
    suspend fun deleteSource(serverId: String)

    @Query("SELECT * FROM daily_reco_scope_state WHERE serverId = :serverId AND folderKey = :folderKey LIMIT 1")
    suspend fun scope(serverId: String, folderKey: String): DailyRecommendationScopeStateEntity?

    @Upsert
    suspend fun upsertScope(scope: DailyRecommendationScopeStateEntity)

    @Query(
        """
        UPDATE daily_reco_scope_state
        SET requestSeq = requestSeq + 1,
            lastAccessAtMs = :lastAccessAtMs,
            algorithmVersion = :algorithmVersion
        WHERE serverId = :serverId AND folderKey = :folderKey
        """,
    )
    suspend fun advanceScopeRequest(serverId: String, folderKey: String, lastAccessAtMs: Long, algorithmVersion: Int): Int

    @Query(
        """
        UPDATE daily_reco_scope_state
        SET catalogEpoch = catalogEpoch + 1,
            requestSeq = requestSeq + 1,
            samplingCursor = NULL
        WHERE serverId = :serverId
        """,
    )
    suspend fun invalidateCatalog(serverId: String): Int

    @Query("DELETE FROM daily_reco_folder_membership WHERE serverId = :serverId")
    suspend fun deleteFolderMembership(serverId: String)

    @Upsert
    suspend fun upsertFolderMembership(rows: List<DailyRecommendationFolderMembershipEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissingFolderMembership(rows: List<DailyRecommendationFolderMembershipEntity>)

    @Query(
        """
        SELECT h.* FROM daily_reco_snapshots AS h
        INNER JOIN daily_reco_sources AS r ON r.serverId = h.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p
          ON p.serverId = h.serverId AND p.folderKey = h.folderKey AND p.catalogEpoch = h.catalogEpoch
        WHERE h.serverId = :serverId AND h.folderKey = :folderKey AND h.day BETWEEN (:day - 7) AND :day
        ORDER BY h.day DESC LIMIT 1
        """,
    )
    suspend fun validSnapshot(serverId: String, folderKey: String, day: Long): DailyRecommendationSnapshotEntity?

    @Query(
        """
        SELECT i.position, i.songId, i.lane, i.reasonCode
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_sources AS r ON r.serverId = i.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p
          ON p.serverId = i.serverId AND p.folderKey = i.folderKey AND p.catalogEpoch = h.catalogEpoch
        INNER JOIN songs AS s ON s.serverId = i.serverId AND s.id = i.songId
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey AND i.day = :day
        ORDER BY i.position ASC
        """,
    )
    suspend fun allItemIds(serverId: String, folderKey: String, day: Long): List<DailyRecommendationItemKey>

    @Query(
        """
        SELECT i.position, i.songId, i.lane, i.reasonCode
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_sources AS r ON r.serverId = i.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p
          ON p.serverId = i.serverId AND p.folderKey = i.folderKey AND p.catalogEpoch = h.catalogEpoch
        INNER JOIN songs AS s ON s.serverId = i.serverId AND s.id = i.songId
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = i.serverId AND m.songId = i.songId AND m.folderId = :folderId
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey AND i.day = :day
        ORDER BY i.position ASC
        """,
    )
    suspend fun folderItemIds(serverId: String, folderKey: String, day: Long, folderId: String): List<DailyRecommendationItemKey>

    @Query(
        """
        SELECT i.position, i.songId, i.lane, i.reasonCode
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_sources AS r ON r.serverId = i.serverId AND r.state = 'ACTIVE'
        INNER JOIN daily_reco_scope_state AS p
          ON p.serverId = i.serverId AND p.folderKey = i.folderKey AND p.catalogEpoch = h.catalogEpoch
        INNER JOIN songs AS s ON s.serverId = i.serverId AND s.id = i.songId
        INNER JOIN local_root_entries AS e
          ON e.serverId = i.serverId AND e.itemId = i.songId AND e.kind = 'song'
        INNER JOIN local_root_snapshots AS rs
          ON rs.serverId = e.serverId AND rs.rootId = e.rootId
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey AND i.day = :day
          AND e.rootId IN (:enabledRootIds)
        GROUP BY i.position, i.songId, i.lane, i.reasonCode
        ORDER BY i.position ASC
        """,
    )
    suspend fun localItemIds(serverId: String, folderKey: String, day: Long, enabledRootIds: List<String>): List<DailyRecommendationItemKey>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        WHERE s.serverId = :serverId AND s.id > :after
        ORDER BY s.id ASC
        LIMIT :limit
        """,
    )
    suspend fun candidateIdsAll(serverId: String, after: String, limit: Int): List<String>

    @Query(
        """
        SELECT id FROM songs
        WHERE serverId = :serverId AND isStarred = 1
        ORDER BY COALESCE(starredAtEpochMs, 0) DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun starredCandidates(serverId: String, limit: Int): List<String>

    @Query("SELECT id FROM songs WHERE serverId = :serverId AND playCount > 0 ORDER BY playCount DESC, id DESC LIMIT :limit")
    suspend fun frequentCandidates(serverId: String, limit: Int): List<String>

    @Query("SELECT id FROM songs WHERE serverId = :serverId AND createdAtEpochMs IS NOT NULL ORDER BY createdAtEpochMs DESC, id DESC LIMIT :limit")
    suspend fun newestCandidates(serverId: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = :folderId
        WHERE s.serverId = :serverId AND s.isStarred = 1
        ORDER BY COALESCE(s.starredAtEpochMs, 0) DESC, s.id DESC
        LIMIT :limit
        """,
    )
    suspend fun starredCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = :folderId
        WHERE s.serverId = :serverId AND s.playCount > 0
        ORDER BY s.playCount DESC, s.id DESC
        LIMIT :limit
        """,
    )
    suspend fun frequentCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = s.serverId AND m.songId = s.id AND m.folderId = :folderId
        WHERE s.serverId = :serverId AND s.createdAtEpochMs IS NOT NULL
        ORDER BY s.createdAtEpochMs DESC, s.id DESC
        LIMIT :limit
        """,
    )
    suspend fun newestCandidatesFolder(serverId: String, folderId: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        WHERE s.serverId = :serverId AND s.isStarred = 1 AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        ORDER BY COALESCE(s.starredAtEpochMs, 0) DESC, s.id DESC
        LIMIT :limit
        """,
    )
    suspend fun starredCandidatesLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        WHERE s.serverId = :serverId AND s.createdAtEpochMs IS NOT NULL AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        ORDER BY s.createdAtEpochMs DESC, s.id DESC
        LIMIT :limit
        """,
    )
    suspend fun newestCandidatesLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String>

    @Query("SELECT * FROM songs WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun scopedSongs(serverId: String, ids: List<String>): List<SongEntity>

    @Query("SELECT * FROM song_artist_cross_ref WHERE serverId = :serverId AND songId IN (:ids)")
    suspend fun scopedArtists(serverId: String, ids: List<String>): List<SongArtistCrossRef>

    @Query("SELECT * FROM song_genre_cross_ref WHERE serverId = :serverId AND songId IN (:ids)")
    suspend fun scopedGenres(serverId: String, ids: List<String>): List<SongGenreCrossRef>

    @Query("SELECT * FROM albums WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun scopedAlbums(serverId: String, ids: List<String>): List<AlbumEntity>

    @Query("SELECT * FROM album_artist_cross_ref WHERE serverId = :serverId AND albumId IN (:ids)")
    suspend fun scopedAlbumArtists(serverId: String, ids: List<String>): List<AlbumArtistCrossRef>

    @Query("SELECT id, isStarred, playCount, year FROM albums WHERE serverId = :serverId AND id IN (:albumIds)")
    suspend fun scopedAlbumSignals(serverId: String, albumIds: List<String>): List<AlbumSignalRow>

    @Query("SELECT id FROM artists WHERE serverId = :serverId AND isStarred = 1")
    suspend fun starredArtistIds(serverId: String): List<String>

    @Query(
        """
        SELECT r.songId
        FROM playlist_song_cross_ref AS r
        INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId
        WHERE r.serverId = :serverId
          AND p.isSmart = 0
          AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐')
        GROUP BY r.songId
        ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun userPlaylistSongIdsAll(serverId: String, limit: Int): List<String>

    @Query(
        """
        SELECT r.songId
        FROM playlist_song_cross_ref AS r
        INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = r.serverId AND m.songId = r.songId AND m.folderId = :folderId
        WHERE r.serverId = :serverId
          AND p.isSmart = 0
          AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐')
        GROUP BY r.songId
        ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun userPlaylistSongIdsFolder(serverId: String, folderId: String, limit: Int): List<String>

    @Query(
        """
        SELECT r.songId
        FROM playlist_song_cross_ref AS r
        INNER JOIN playlists AS p ON p.serverId = r.serverId AND p.id = r.playlistId
        WHERE r.serverId = :serverId
          AND p.isSmart = 0
          AND p.name NOT IN ('WeiloX·每日推荐', 'WeiloX·不推荐')
          AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = r.serverId AND e.itemId = r.songId AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        GROUP BY r.songId
        ORDER BY MAX(COALESCE(p.changedAtEpochMs, p.createdAtEpochMs, 0)) DESC, r.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun userPlaylistSongIdsLocal(serverId: String, enabledRootIds: List<String>, limit: Int): List<String>

    @Query(
        """
        SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs
        FROM listening_history AS h
        INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId
        WHERE h.serverId = :serverId AND h.playedAtEpochMs BETWEEN :cutoffMs AND :nowMs
        GROUP BY h.songId
        ORDER BY playedAtEpochMs DESC, h.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun legacyHistoryAll(serverId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow>

    @Query(
        """
        SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs
        FROM listening_history AS h
        INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = h.serverId AND m.songId = h.songId AND m.folderId = :folderId
        WHERE h.serverId = :serverId AND h.playedAtEpochMs BETWEEN :cutoffMs AND :nowMs
        GROUP BY h.songId
        ORDER BY playedAtEpochMs DESC, h.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun legacyHistoryFolder(serverId: String, folderId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow>

    @Query(
        """
        SELECT h.songId, MAX(h.playedAtEpochMs) AS playedAtEpochMs
        FROM listening_history AS h
        INNER JOIN songs AS s ON s.serverId = h.serverId AND s.id = h.songId
        WHERE h.serverId = :serverId AND h.playedAtEpochMs BETWEEN :cutoffMs AND :nowMs AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = h.serverId AND e.itemId = h.songId AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        GROUP BY h.songId
        ORDER BY playedAtEpochMs DESC, h.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun legacyHistoryLocal(serverId: String, enabledRootIds: List<String>, cutoffMs: Long, nowMs: Long, limit: Int): List<LegacyHistoryRow>

    @Query("""
        UPDATE daily_reco_scope_state
        SET samplingCursor = COALESCE(:cursor, samplingCursor), lastAccessAtMs = :now,
            lastManualAtMs = CASE WHEN :manual THEN :now ELSE lastManualAtMs END,
            algorithmVersion = :algorithmVersion
        WHERE serverId = :serverId AND folderKey = :folderKey
    """)
    suspend fun updateAfterPublish(serverId: String, folderKey: String, cursor: String?, now: Long, manual: Boolean, algorithmVersion: Int)

    @Query(
        """
        SELECT songId FROM daily_reco_folder_membership
        WHERE serverId = :serverId AND folderId = :folderId AND songId > :after
        ORDER BY songId ASC LIMIT :limit
        """,
    )
    suspend fun candidateIdsFolder(serverId: String, folderId: String, after: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        WHERE s.serverId = :serverId AND s.id > :after AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        ORDER BY s.id ASC
        LIMIT :limit
        """,
    )
    suspend fun candidateIdsLocal(serverId: String, enabledRootIds: List<String>, after: String, limit: Int): List<String>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        WHERE e.serverId = :serverId AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN :cutoffMs AND :nowMs
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        LIMIT :limit
        """,
    )
    suspend fun listenEvents(serverId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = e.serverId AND m.songId = e.songId AND m.folderId = :folderId
        WHERE e.serverId = :serverId AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN :cutoffMs AND :nowMs
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        LIMIT :limit
        """,
    )
    suspend fun listenEventsFolder(serverId: String, folderId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        WHERE e.serverId = :serverId AND e.outcome != 'DISLIKE' AND e.occurredAtMs BETWEEN :cutoffMs AND :nowMs AND EXISTS (
            SELECT 1 FROM local_root_entries AS re
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = re.serverId AND rs.rootId = re.rootId AND rs.pendingReconnect = 0
            WHERE re.serverId = e.serverId AND re.itemId = e.songId AND re.kind = 'song'
              AND re.rootId IN (:enabledRootIds)
        )
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        LIMIT :limit
        """,
    )
    suspend fun listenEventsLocal(serverId: String, enabledRootIds: List<String>, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        WHERE e.serverId = :serverId AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= :nowMs
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        """,
    )
    suspend fun dislikeEvents(serverId: String, nowMs: Long): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = e.serverId AND m.songId = e.songId AND m.folderId = :folderId
        WHERE e.serverId = :serverId AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= :nowMs
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        """,
    )
    suspend fun dislikeEventsFolder(serverId: String, folderId: String, nowMs: Long): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT e.eventId, e.songId, e.occurredAtMs, e.heardMs, e.outcome
        FROM daily_reco_listen_events AS e
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.songId
        WHERE e.serverId = :serverId AND e.outcome = 'DISLIKE' AND e.occurredAtMs <= :nowMs AND EXISTS (
            SELECT 1 FROM local_root_entries AS re
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = re.serverId AND rs.rootId = re.rootId AND rs.pendingReconnect = 0
            WHERE re.serverId = e.serverId AND re.itemId = e.songId AND re.kind = 'song'
              AND re.rootId IN (:enabledRootIds)
        )
        ORDER BY e.occurredAtMs DESC, e.eventId DESC
        """,
    )
    suspend fun dislikeEventsLocal(serverId: String, enabledRootIds: List<String>, nowMs: Long): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT eventId, songId, occurredAtMs, heardMs, outcome
        FROM daily_reco_listen_events
        WHERE serverId = :serverId AND outcome != 'DISLIKE' AND occurredAtMs BETWEEN :cutoffMs AND :nowMs
        ORDER BY occurredAtMs DESC, eventId DESC
        LIMIT :limit
        """,
    )
    suspend fun exportNonDislikeEvents(serverId: String, cutoffMs: Long, nowMs: Long, limit: Int): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT eventId, songId, occurredAtMs, heardMs, outcome
        FROM daily_reco_listen_events
        WHERE serverId = :serverId AND outcome = 'DISLIKE'
        ORDER BY occurredAtMs DESC, eventId DESC
        """,
    )
    suspend fun exportDislikeEvents(serverId: String): List<DailyRecommendationEventRow>

    @Query(
        """
        SELECT id, title, isStarred, playCount, year
        FROM albums
        WHERE serverId = :serverId AND id > :after
        ORDER BY id ASC
        LIMIT :limit
        """,
    )
    suspend fun albumSnapshotBatch(serverId: String, after: String, limit: Int): List<AlbumSnapshotRow>

    @Query(
        """
        SELECT DISTINCT songId
        FROM daily_reco_listen_events
        WHERE serverId = :serverId AND outcome = 'DISLIKE'
        """,
    )
    suspend fun allDislikedSongIds(serverId: String): List<String>

    @Query(
        """
        SELECT DISTINCT i.songId
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay
        ORDER BY i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedIdsAll(serverId: String, folderKey: String, day: Long, firstDay: Long, limit: Int): List<String>

    @Query(
        """
        SELECT DISTINCT i.songId
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = i.serverId AND m.songId = i.songId AND m.folderId = :folderId
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay
        ORDER BY i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedIdsFolder(serverId: String, folderKey: String, folderId: String, day: Long, firstDay: Long, limit: Int): List<String>

    @Query(
        """
        SELECT DISTINCT i.songId
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN local_root_entries AS e
          ON e.serverId = i.serverId AND e.itemId = i.songId AND e.kind = 'song'
        INNER JOIN local_root_snapshots AS rs
          ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay AND e.rootId IN (:enabledRootIds)
        ORDER BY i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedIdsLocal(serverId: String, folderKey: String, enabledRootIds: List<String>, day: Long, firstDay: Long, limit: Int): List<String>

    @Query(
        """
        SELECT i.songId AS songId, MAX(i.day) AS lastDay
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay
        GROUP BY i.songId
        ORDER BY lastDay DESC, i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedSongDaysAll(serverId: String, folderKey: String, day: Long, firstDay: Long, limit: Int): List<ExposedSongDayRow>

    @Query(
        """
        SELECT i.songId AS songId, MAX(i.day) AS lastDay
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = i.serverId AND m.songId = i.songId AND m.folderId = :folderId
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay
        GROUP BY i.songId
        ORDER BY lastDay DESC, i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedSongDaysFolder(
        serverId: String,
        folderKey: String,
        folderId: String,
        day: Long,
        firstDay: Long,
        limit: Int,
    ): List<ExposedSongDayRow>

    @Query(
        """
        SELECT i.songId AS songId, MAX(i.day) AS lastDay
        FROM daily_reco_items AS i
        INNER JOIN daily_reco_snapshots AS h
          ON h.serverId = i.serverId AND h.folderKey = i.folderKey AND h.day = i.day
        INNER JOIN local_root_entries AS e
          ON e.serverId = i.serverId AND e.itemId = i.songId AND e.kind = 'song'
        INNER JOIN local_root_snapshots AS rs
          ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
        WHERE i.serverId = :serverId AND i.folderKey = :folderKey
          AND i.day < :day AND i.day >= :firstDay AND e.rootId IN (:enabledRootIds)
        GROUP BY i.songId
        ORDER BY lastDay DESC, i.songId ASC
        LIMIT :limit
        """,
    )
    suspend fun exposedSongDaysLocal(
        serverId: String,
        folderKey: String,
        enabledRootIds: List<String>,
        day: Long,
        firstDay: Long,
        limit: Int,
    ): List<ExposedSongDayRow>

    @Upsert
    suspend fun upsertListenEvent(event: DailyRecommendationListenEventEntity)

    @Upsert
    suspend fun upsertListenEvents(events: List<DailyRecommendationListenEventEntity>)

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM songs AS s
            WHERE s.serverId = :serverId AND s.id = :songId
        )
        """,
    )
    suspend fun songExists(serverId: String, songId: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM daily_reco_folder_membership
            WHERE serverId = :serverId AND songId = :songId AND folderId = :folderId
        )
        """,
    )
    suspend fun folderMembershipExists(serverId: String, songId: String, folderId: String): Boolean

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.itemId
            WHERE e.serverId = :serverId AND e.itemId = :songId AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        """,
    )
    suspend fun localMembershipExists(serverId: String, songId: String, enabledRootIds: List<String>): Boolean

    @Query(
        """
        SELECT COUNT(DISTINCT s.id)
        FROM songs AS s
        WHERE s.serverId = :serverId
          AND s.id IN (:songIds)
        """,
    )
    suspend fun countExistingSongs(serverId: String, songIds: List<String>): Int

    @Query(
        """
        SELECT COUNT(DISTINCT songId)
        FROM daily_reco_folder_membership
        WHERE serverId = :serverId
          AND folderId = :folderId
          AND songId IN (:songIds)
        """,
    )
    suspend fun countExistingFolderMemberships(
        serverId: String,
        folderId: String,
        songIds: List<String>,
    ): Int

    @Query(
        """
        SELECT COUNT(DISTINCT e.itemId)
        FROM local_root_entries AS e
        INNER JOIN local_root_snapshots AS rs
          ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
        INNER JOIN songs AS s ON s.serverId = e.serverId AND s.id = e.itemId
        WHERE e.serverId = :serverId
          AND e.kind = 'song'
          AND e.itemId IN (:songIds)
          AND e.rootId IN (:enabledRootIds)
        """,
    )
    suspend fun countExistingLocalMemberships(
        serverId: String,
        songIds: List<String>,
        enabledRootIds: List<String>,
    ): Int

    @Query("SELECT * FROM daily_reco_snapshots WHERE serverId = :serverId AND folderKey = :folderKey AND day = :day")
    suspend fun snapshotForDay(serverId: String, folderKey: String, day: Long): DailyRecommendationSnapshotEntity?

    @Query(
        """
        UPDATE daily_reco_snapshots
        SET revision = :revision, state = :state, algorithmVersion = :algorithmVersion,
            generatedAtMs = :generatedAtMs, zoneId = :zoneId, manualOrdinal = :manualOrdinal,
            itemCount = :itemCount, coldUpgradeUsed = :coldUpgradeUsed,
            repairUsed = :repairUsed, catalogEpoch = :catalogEpoch
        WHERE serverId = :serverId AND folderKey = :folderKey AND day = :day
        """,
    )
    suspend fun updateSnapshot(
        serverId: String,
        folderKey: String,
        day: Long,
        revision: Long,
        state: String,
        algorithmVersion: Int,
        generatedAtMs: Long,
        zoneId: String,
        manualOrdinal: Int,
        itemCount: Int,
        coldUpgradeUsed: Boolean,
        repairUsed: Boolean,
        catalogEpoch: Long,
    ): Int

    @Query(
        """
        UPDATE daily_reco_snapshots
        SET revision = :revision, itemCount = :itemCount
        WHERE serverId = :serverId AND folderKey = :folderKey AND day = :day
        """,
    )
    suspend fun updateSnapshotRevisionAndCount(
        serverId: String,
        folderKey: String,
        day: Long,
        revision: Long,
        itemCount: Int,
    ): Int

    @Insert
    suspend fun insertSnapshot(snapshot: DailyRecommendationSnapshotEntity)

    @Query("SELECT * FROM daily_reco_items WHERE serverId = :serverId AND folderKey = :folderKey AND day = :day ORDER BY position ASC")
    suspend fun rawSnapshotItems(serverId: String, folderKey: String, day: Long): List<DailyRecommendationItemEntity>

    @Query("DELETE FROM daily_reco_items WHERE serverId = :serverId AND folderKey = :folderKey AND day = :day")
    suspend fun deleteItems(serverId: String, folderKey: String, day: Long)

    @Insert
    suspend fun insertItems(items: List<DailyRecommendationItemEntity>)

    @Query(
        """
        DELETE FROM daily_reco_snapshots
        WHERE serverId = :serverId AND day < :oldestDay AND generatedAtMs < :cutoffMs
        """,
    )
    suspend fun deleteOldSnapshots(serverId: String, oldestDay: Long, cutoffMs: Long): Int

    @Query("SELECT folderKey FROM daily_reco_scope_state WHERE serverId = :serverId")
    suspend fun folderKeys(serverId: String): List<String>

    @Query("""
        DELETE FROM daily_reco_snapshots WHERE serverId = :serverId AND folderKey = :folderKey AND day IN (
            SELECT day FROM daily_reco_snapshots WHERE serverId = :serverId AND folderKey = :folderKey
            ORDER BY CASE WHEN day <= :day THEN day END DESC, day ASC
            LIMIT -1 OFFSET :maxSnapshots
        )
    """)
    suspend fun trimSnapshots(serverId: String, folderKey: String, day: Long, maxSnapshots: Int): Int

    @Query("""
        DELETE FROM daily_reco_listen_events WHERE serverId = :serverId AND eventId IN (
            SELECT eventId FROM daily_reco_listen_events
            WHERE serverId = :serverId AND outcome != 'DISLIKE' AND occurredAtMs < :cutoffMs
            ORDER BY occurredAtMs ASC, eventId ASC LIMIT :batchSize
        )
    """)
    suspend fun deleteExpiredListenEvents(serverId: String, cutoffMs: Long, batchSize: Int): Int

    @Query("""
        DELETE FROM daily_reco_listen_events WHERE serverId = :serverId AND eventId IN (
            SELECT eventId FROM daily_reco_listen_events
            WHERE serverId = :serverId AND outcome != 'DISLIKE'
            ORDER BY occurredAtMs DESC, eventId DESC LIMIT :batchSize OFFSET :maxEvents
        )
    """)
    suspend fun trimListenEvents(serverId: String, maxEvents: Int, batchSize: Int): Int

    @Insert
    suspend fun insertAffinities(rows: List<DailyRecommendationAffinityEntity>)

    @Query("DELETE FROM daily_reco_affinity WHERE serverId = :serverId AND folderKey = :folderKey")
    suspend fun clearScopeAffinity(serverId: String, folderKey: String)

    @Query("DELETE FROM daily_reco_affinity WHERE serverId = :serverId")
    suspend fun deleteAffinity(serverId: String)

    @Query(
        """
        SELECT affinityKey
        FROM daily_reco_affinity
        WHERE serverId = :serverId AND folderKey = :folderKey AND dimension = 'genre' AND weight > 0
        ORDER BY weight DESC, affinityKey ASC
        LIMIT :limit
        """,
    )
    suspend fun topAffinityGenreKeys(serverId: String, folderKey: String, limit: Int): List<String>

    @Query(
        """
        SELECT genreName
        FROM song_genre_cross_ref
        WHERE serverId = :serverId AND LOWER(genreName) = :lowerName
        LIMIT 1
        """,
    )
    suspend fun canonicalGenreName(serverId: String, lowerName: String): String?

    @Query(
        """
        SELECT genreName
        FROM song_genre_cross_ref
        WHERE serverId = :serverId
        GROUP BY genreName
        ORDER BY COUNT(*) DESC, genreName ASC
        LIMIT :limit
        """,
    )
    suspend fun topFallbackGenresAll(serverId: String, limit: Int): List<String>

    @Query(
        """
        SELECT g.genreName
        FROM song_genre_cross_ref AS g
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = g.serverId AND m.songId = g.songId AND m.folderId = :folderId
        WHERE g.serverId = :serverId
        GROUP BY g.genreName
        ORDER BY COUNT(*) DESC, g.genreName ASC
        LIMIT :limit
        """,
    )
    suspend fun topFallbackGenresFolder(serverId: String, folderId: String, limit: Int): List<String>

    @Query(
        """
        SELECT s.id
        FROM songs AS s
        INNER JOIN local_root_entries AS e
          ON e.serverId = s.serverId AND e.itemId = s.id AND e.kind = 'song'
        INNER JOIN local_root_snapshots AS rs
          ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
        WHERE s.serverId = :serverId AND s.id IN (:songIds) AND e.rootId IN (:enabledRootIds)
        GROUP BY s.id
        """,
    )
    suspend fun playableLocalIds(serverId: String, enabledRootIds: List<String>, songIds: List<String>): List<String>

    // Targeted recall reads short windows from the (serverId, genreName) and (serverId, artistId)
    // indexes; rowid bounds locate day-seeded window starts without scanning the whole key range.
    @Query("SELECT MIN(rowid) AS minRowId, MAX(rowid) AS maxRowId FROM song_genre_cross_ref WHERE serverId = :serverId AND genreName = :genreName")
    suspend fun genreRowIdRange(serverId: String, genreName: String): RowIdRange

    @Query(
        """
        SELECT MIN(rowid) AS minRowId, MAX(rowid) AS maxRowId FROM song_artist_cross_ref
        WHERE serverId = :serverId AND artistId = :artistId AND role = 'ARTIST'
        """,
    )
    suspend fun artistRowIdRange(serverId: String, artistId: String): RowIdRange

    @Query(
        """
        SELECT x.songId FROM song_genre_cross_ref AS x
        WHERE x.serverId = :serverId AND x.genreName = :genreName AND x.rowid >= :fromRowId
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun genreWindowAll(serverId: String, genreName: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT x.songId FROM song_genre_cross_ref AS x
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = x.serverId AND m.songId = x.songId AND m.folderId = :folderId
        WHERE x.serverId = :serverId AND x.genreName = :genreName AND x.rowid >= :fromRowId
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun genreWindowFolder(serverId: String, folderId: String, genreName: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT x.songId FROM song_genre_cross_ref AS x
        WHERE x.serverId = :serverId AND x.genreName = :genreName AND x.rowid >= :fromRowId AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = x.serverId AND e.itemId = x.songId AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun genreWindowLocal(serverId: String, enabledRootIds: List<String>, genreName: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT x.songId FROM song_artist_cross_ref AS x
        WHERE x.serverId = :serverId AND x.artistId = :artistId AND x.role = 'ARTIST' AND x.rowid >= :fromRowId
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun artistWindowAll(serverId: String, artistId: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT x.songId FROM song_artist_cross_ref AS x
        INNER JOIN daily_reco_folder_membership AS m
          ON m.serverId = x.serverId AND m.songId = x.songId AND m.folderId = :folderId
        WHERE x.serverId = :serverId AND x.artistId = :artistId AND x.role = 'ARTIST' AND x.rowid >= :fromRowId
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun artistWindowFolder(serverId: String, folderId: String, artistId: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT x.songId FROM song_artist_cross_ref AS x
        WHERE x.serverId = :serverId AND x.artistId = :artistId AND x.role = 'ARTIST' AND x.rowid >= :fromRowId AND EXISTS (
            SELECT 1 FROM local_root_entries AS e
            INNER JOIN local_root_snapshots AS rs
              ON rs.serverId = e.serverId AND rs.rootId = e.rootId AND rs.pendingReconnect = 0
            WHERE e.serverId = x.serverId AND e.itemId = x.songId AND e.kind = 'song'
              AND e.rootId IN (:enabledRootIds)
        )
        ORDER BY x.rowid ASC
        LIMIT :limit
        """,
    )
    suspend fun artistWindowLocal(serverId: String, enabledRootIds: List<String>, artistId: String, fromRowId: Long, limit: Int): List<String>

    @Query(
        """
        SELECT genreName, COUNT(*) AS songCount FROM song_genre_cross_ref
        WHERE serverId = :serverId AND genreName IN (:genreNames)
        GROUP BY genreName
        """,
    )
    suspend fun genreSongCounts(serverId: String, genreNames: List<String>): List<GenreSongCountRow>

    @Query("SELECT COUNT(*) FROM songs WHERE serverId = :serverId")
    suspend fun songCount(serverId: String): Int

    @Query("SELECT * FROM songs WHERE serverId = :serverId AND id > :after ORDER BY id ASC LIMIT :limit")
    suspend fun songPageAll(serverId: String, after: String, limit: Int): List<SongEntity>

    @Query("SELECT * FROM song_artist_cross_ref WHERE serverId = :serverId AND songId > :after AND songId <= :last")
    suspend fun artistRefsInRange(serverId: String, after: String, last: String): List<SongArtistCrossRef>

    @Query("SELECT * FROM song_genre_cross_ref WHERE serverId = :serverId AND songId > :after AND songId <= :last")
    suspend fun genreRefsInRange(serverId: String, after: String, last: String): List<SongGenreCrossRef>
}

data class RowIdRange(
    val minRowId: Long?,
    val maxRowId: Long?,
)

data class GenreSongCountRow(
    val genreName: String,
    val songCount: Int,
)


data class DailyRecommendationItemKey(
    val position: Int,
    val songId: String,
    val lane: String = "",
    val reasonCode: String? = null,
)

data class DailyRecommendationEventRow(
    val eventId: String,
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val outcome: String,
)

data class AlbumSignalRow(
    val id: String,
    val isStarred: Boolean,
    val playCount: Long,
    val year: Int?,
)

data class LegacyHistoryRow(
    val songId: String,
    val playedAtEpochMs: Long,
)

data class ExposedSongDayRow(
    val songId: String,
    val lastDay: Long,
)

data class AlbumSnapshotRow(
    val id: String,
    val title: String,
    val isStarred: Boolean,
    val playCount: Long,
    val year: Int?,
)
