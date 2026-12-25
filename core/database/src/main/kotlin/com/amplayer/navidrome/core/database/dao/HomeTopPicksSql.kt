package com.amplayer.navidrome.core.database.dao

/**
 * Bounded, index-backed SQL queries for real-time Home "Top Picks for You" album selection.
 *
 * Caps the merged candidate pool at `maxCandidates` (default 200) in strict signal-priority order
 * (starred, played, rated/starred tracks, recent 30d history, newly added, deterministic daily
 * sample) so scoring stays bounded and fast even on 10,000+ album libraries.
 */
internal object HomeTopPicksSql {

    const val SELECT_CANDIDATE_ALBUM_IDS_SQL = """
        SELECT id FROM (
            SELECT id, 1 AS prio FROM (
                SELECT id FROM albums
                WHERE serverId = :serverId
                  AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
                  AND isStarred = 1
                ORDER BY COALESCE(starredAtEpochMs, 0) DESC, id ASC
                LIMIT 40
            )
            UNION ALL
            SELECT id, 2 AS prio FROM (
                SELECT id FROM albums
                WHERE serverId = :serverId
                  AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
                  AND playCount > 0
                ORDER BY playCount DESC, id ASC
                LIMIT 40
            )
            UNION ALL
            SELECT id, 3 AS prio FROM (
                SELECT albumId AS id FROM songs
                WHERE serverId = :serverId
                  AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
                  AND albumId IS NOT NULL
                  AND albumId != ''
                  AND (userRating >= 4 OR isStarred = 1 OR playCount > 0)
                GROUP BY albumId
                ORDER BY MAX(COALESCE(userRating, 0)) DESC, MAX(isStarred) DESC, SUM(playCount) DESC, albumId ASC
                LIMIT 60
            )
            UNION ALL
            SELECT id, 4 AS prio FROM (
                SELECT s.albumId AS id
                FROM listening_history AS h
                INNER JOIN songs AS s
                    ON s.serverId = h.serverId AND s.id = h.songId
                WHERE h.serverId = :serverId
                  AND h.playedAtEpochMs >= :since30dMs
                  AND (:musicFolderId IS NULL OR s.musicFolderId = :musicFolderId)
                  AND s.albumId IS NOT NULL
                  AND s.albumId != ''
                GROUP BY s.albumId
                ORDER BY COUNT(*) DESC, MAX(h.playedAtEpochMs) DESC, s.albumId ASC
                LIMIT 40
            )
            UNION ALL
            SELECT id, 5 AS prio FROM (
                SELECT id FROM albums
                WHERE serverId = :serverId
                  AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
                ORDER BY COALESCE(createdAtEpochMs, 0) DESC, id ASC
                LIMIT 40
            )
            UNION ALL
            SELECT id, 6 AS prio FROM (
                SELECT id FROM albums
                WHERE serverId = :serverId
                  AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
                ORDER BY
                  CASE WHEN coverArtId IS NOT NULL AND coverArtId != '' THEN 0 ELSE 1 END ASC,
                  ((:dailySeed + rowid * 2654435761) & 2147483647) ASC,
                  id ASC
                LIMIT 200
            )
        )
        GROUP BY id
        ORDER BY MIN(prio) ASC, id ASC
        LIMIT :maxCandidates
    """

    const val SELECT_SONG_AGGREGATES_BY_ALBUM_IDS_SQL = """
        SELECT
            albumId AS albumId,
            COUNT(*) AS trackedSongCount,
            SUM(CASE WHEN userRating BETWEEN 1 AND 5 THEN 1 ELSE 0 END) AS ratedSongCount,
            SUM(CASE WHEN userRating BETWEEN 1 AND 5 THEN userRating ELSE 0 END) AS ratingSum,
            SUM(CASE WHEN userRating >= 4 THEN 1 ELSE 0 END) AS highRatedSongCount,
            SUM(CASE WHEN userRating IN (1, 2) THEN 1 ELSE 0 END) AS lowRatedSongCount,
            SUM(CASE WHEN isStarred = 1 THEN 1 ELSE 0 END) AS starredSongCount,
            SUM(CASE WHEN playCount > 0 THEN playCount ELSE 0 END) AS songPlayCountSum,
            MAX(playedAtEpochMs) AS maxSongPlayedAtEpochMs
        FROM songs
        WHERE serverId = :serverId
          AND albumId IN (:albumIds)
        GROUP BY albumId
    """

    const val SELECT_HISTORY_AGGREGATES_BY_ALBUM_IDS_SQL = """
        SELECT
            s.albumId AS albumId,
            SUM(CASE WHEN h.playedAtEpochMs >= :since30dMs AND h.durationPlayedMs >= 30000 THEN 1 ELSE 0 END) AS recent30dEffectivePlays,
            SUM(CASE WHEN h.playedAtEpochMs >= :since24hMs THEN 1 ELSE 0 END) AS recent24hPlays,
            MAX(h.playedAtEpochMs) AS maxHistoryPlayedAtEpochMs
        FROM listening_history AS h
        INNER JOIN songs AS s
            ON s.serverId = h.serverId AND s.id = h.songId
        WHERE h.serverId = :serverId
          AND s.albumId IN (:albumIds)
        GROUP BY s.albumId
    """
}

data class TopPickAlbumSongAggregateRow(
    val albumId: String,
    val trackedSongCount: Int,
    val ratedSongCount: Int,
    val ratingSum: Int,
    val highRatedSongCount: Int,
    val lowRatedSongCount: Int,
    val starredSongCount: Int,
    val songPlayCountSum: Long,
    val maxSongPlayedAtEpochMs: Long?,
)

data class TopPickAlbumHistoryAggregateRow(
    val albumId: String,
    val recent30dEffectivePlays: Int,
    val recent24hPlays: Int,
    val maxHistoryPlayedAtEpochMs: Long?,
)
