package com.amplayer.navidrome.data.recommendations

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.DailyRecommendationStore
import com.amplayer.navidrome.core.database.recommendations.RecommendationSnapshotSignals
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.recommendations.RecommendationDebugSnapshotCodec
import com.amplayer.navidrome.core.recommendations.SnapshotAlbum
import com.amplayer.navidrome.core.recommendations.SnapshotListenEvent
import com.amplayer.navidrome.core.recommendations.toSnapshotSong
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.FilterOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Metadata returned after streaming a recommendation debug snapshot to a `.json.gz` destination. */
internal data class SnapshotExportSummary(
    val serverName: String,
    val folderKey: String,
    val songCount: Int,
    val albumCount: Int,
    val listenEventCount: Int,
    val dislikeCount: Int,
    val compressedBytes: Long,
)

/** Narrow read contract so [DailyRecommendationSnapshotExporter] can be unit-tested without Room. */
internal interface RecommendationSnapshotCorpusSource {
    suspend fun readSnapshotSignals(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        nowMs: Long,
        zoneId: ZoneId,
    ): RecommendationSnapshotSignals

    suspend fun forEachScopedSongBatch(
        serverId: ServerId,
        folderKey: String,
        folderId: String?,
        enabledRootIds: List<String>,
        batchSize: Int,
        consumer: suspend (List<Song>) -> Unit,
    ): Int

    suspend fun forEachAlbumSnapshotBatch(
        serverId: ServerId,
        batchSize: Int,
        consumer: suspend (List<AlbumSnapshotRow>) -> Unit,
    ): Int
}

/**
 * Streams the active server's locally synced recommendation catalog metadata, album/artist/playlist
 * signals, local 90-day + permanent `DISLIKE` listening events, and 45-day exposure history into a
 * user-chosen `.json.gz` file on `Dispatchers.IO`.
 *
 * Security invariant: never exports passwords, tokens, API keys, certificates, usernames, or server URLs.
 */
@Singleton
internal class DailyRecommendationSnapshotExporter internal constructor(
    private val servers: ServerRepository,
    private val corpusSource: RecommendationSnapshotCorpusSource,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    @Inject
    constructor(
        servers: ServerRepository,
        store: DailyRecommendationStore,
    ) : this(
        servers = servers,
        corpusSource = object : RecommendationSnapshotCorpusSource {
            override suspend fun readSnapshotSignals(
                serverId: ServerId,
                folderKey: String,
                folderId: String?,
                enabledRootIds: List<String>,
                nowMs: Long,
                zoneId: ZoneId,
            ): RecommendationSnapshotSignals = store.readSnapshotSignals(
                serverId = serverId,
                folderKey = folderKey,
                folderId = folderId,
                enabledRootIds = enabledRootIds,
                nowMs = nowMs,
                zoneId = zoneId,
            )

            override suspend fun forEachScopedSongBatch(
                serverId: ServerId,
                folderKey: String,
                folderId: String?,
                enabledRootIds: List<String>,
                batchSize: Int,
                consumer: suspend (List<Song>) -> Unit,
            ): Int = store.forEachScopedSongBatch(
                serverId = serverId,
                folderKey = folderKey,
                folderId = folderId,
                enabledRootIds = enabledRootIds,
                batchSize = batchSize,
                consumer = consumer,
            )

            override suspend fun forEachAlbumSnapshotBatch(
                serverId: ServerId,
                batchSize: Int,
                consumer: suspend (List<AlbumSnapshotRow>) -> Unit,
            ): Int = store.forEachAlbumSnapshotBatch(
                serverId = serverId,
                batchSize = batchSize,
                consumer = consumer,
            )
        },
    )

    suspend fun suggestFileNameForActiveServer(): String? {
        val active = servers.activeServer.first() ?: return null
        return suggestedFileName(active.name, nowMsProvider(), zoneProvider())
    }

    /** [onProgress] receives the running count of exported songs after each batch. */
    suspend fun exportActiveServerToUri(
        context: Context,
        uri: Uri,
        onProgress: (songsWritten: Int) -> Unit = {},
    ): SnapshotExportSummary = withContext(Dispatchers.IO) {
        val server = servers.activeServer.first()
            ?: throw IllegalStateException("No active server available for recommendation snapshot export")
        val output = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IllegalStateException("Unable to open snapshot output stream")
        output.use { stream ->
            exportServerToStream(server, stream, onProgress)
        }
    }

    suspend fun exportActiveServerToStream(
        outputStream: OutputStream,
    ): SnapshotExportSummary = withContext(Dispatchers.IO) {
        val server = servers.activeServer.first()
            ?: throw IllegalStateException("No active server available for recommendation snapshot export")
        exportServerToStream(server, outputStream)
    }

    internal suspend fun exportServerToStream(
        server: ServerConfig,
        outputStream: OutputStream,
        onProgress: (songsWritten: Int) -> Unit = {},
    ): SnapshotExportSummary = withContext(Dispatchers.IO) {
        val nowMs = nowMsProvider()
        val zoneId = zoneProvider()
        val scope = DailyScope.from(server)
        val signals = corpusSource.readSnapshotSignals(
            serverId = server.id,
            folderKey = scope.folderKey,
            folderId = scope.folderId,
            enabledRootIds = scope.roots,
            nowMs = nowMs,
            zoneId = zoneId,
        )
        val snapshotEvents = signals.listenEvents.map { ev ->
            SnapshotListenEvent(
                eventId = ev.eventId,
                songId = ev.songId,
                occurredAtMs = ev.occurredAtMs,
                heardMs = ev.heardMs,
                outcome = ev.outcome,
            )
        }
        val dislikeCount = snapshotEvents.count {
            it.outcome == DailyRecommendationListenEventEntity.DISLIKE
        }

        val counting = CountingOutputStream(outputStream)
        var songCount = 0
        var albumCount = 0
        var written = 0
        RecommendationDebugSnapshotCodec.writeStreamingGzip(
            outputStream = counting,
            serverName = server.name,
            serverKind = server.kind.name,
            folderKey = scope.folderKey,
            exportedAtEpochMs = nowMs,
            zoneId = zoneId.id,
            samplingCursor = signals.samplingCursor,
            starredArtistIds = signals.starredArtistIds,
            userPlaylistSongIds = signals.userPlaylistSongIds,
            listenEvents = snapshotEvents,
            legacyHistory = signals.legacyHistory,
            recentExposureDaysAgo = signals.recentExposureDaysAgo,
            writeSongs = { emit ->
                songCount = corpusSource.forEachScopedSongBatch(
                    serverId = server.id,
                    folderKey = scope.folderKey,
                    folderId = scope.folderId,
                    enabledRootIds = scope.roots,
                    batchSize = EXPORT_BATCH_SIZE,
                ) { batch ->
                    for (song in batch) {
                        emit(song.toSnapshotSong())
                    }
                    written += batch.size
                    onProgress(written)
                }
            },
            writeAlbums = { emit ->
                albumCount = corpusSource.forEachAlbumSnapshotBatch(
                    serverId = server.id,
                    batchSize = EXPORT_BATCH_SIZE,
                ) { batch ->
                    for (row in batch) {
                        emit(
                            SnapshotAlbum(
                                id = row.id,
                                title = row.title,
                                isStarred = row.isStarred,
                                playCount = row.playCount,
                                year = row.year,
                            ),
                        )
                    }
                }
            },
        )
        SnapshotExportSummary(
            serverName = server.name,
            folderKey = scope.folderKey,
            songCount = songCount,
            albumCount = albumCount,
            listenEventCount = snapshotEvents.size,
            dislikeCount = dislikeCount,
            compressedBytes = counting.bytesWritten,
        )
    }

    private class CountingOutputStream(delegate: OutputStream) : FilterOutputStream(delegate) {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            bytesWritten += 1L
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            bytesWritten += len.toLong()
        }
    }

    companion object {
        private const val EXPORT_BATCH_SIZE = 1000
        private val FILE_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
        private val SAFE_FILENAME_CHARS = Regex("[^A-Za-z0-9._-]+")

        internal fun suggestedFileName(
            serverName: String,
            nowMs: Long,
            zoneId: ZoneId,
        ): String {
            val sanitized = serverName.trim()
                .replace(SAFE_FILENAME_CHARS, "_")
                .trim('_')
                .take(32)
                .ifEmpty { "server" }
            val dateTag = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate().format(FILE_DATE_FORMATTER)
            return "WeiloX_reco_snapshot_${sanitized}_${dateTag}.json.gz"
        }
    }
}
