package com.amplayer.navidrome.data.recommendations

import com.amplayer.navidrome.core.database.dao.AlbumSnapshotRow
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.database.recommendations.RecommendationSnapshotSignals
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.recommendations.OfflineCandidateMode
import com.amplayer.navidrome.core.recommendations.OfflineEvaluationOptions
import com.amplayer.navidrome.core.recommendations.OfflineRecommendationEvaluator
import com.amplayer.navidrome.core.recommendations.RecommendationDebugSnapshotCodec
import com.amplayer.navidrome.core.subsonic.ServerBackupEntry
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationSnapshotExporterTest {

    @Test
    fun exportsStreamingGzipSnapshotWithoutSecretsAndEvaluatesCleanlyInPureJvm() = runBlocking {
        val secretUrl = "https://private-nas.example.internal:4533/subsonic"
        val secretUser = "secret_account_name"
        val secretPin = List(32) { "AB" }.joinToString(":")
        val nowMs = Instant.parse("2026-04-10T08:00:00Z").toEpochMilli()
        val zone = ZoneId.of("Asia/Shanghai")

        val server = ServerConfig(
            id = ServerId("srv-mefun-uuid"),
            name = "mefun",
            primaryUrl = secretUrl,
            username = secretUser,
            isActive = true,
            pinnedCertSha256 = secretPin,
        )
        val songs = List(40) { idx ->
            val id = "song-%03d".format(idx)
            val artistId = "art-%02d".format(idx % 15)
            Song(
                id = id,
                serverId = server.id,
                title = "Track $idx",
                albumId = "alb-%02d".format(idx % 12),
                albumTitle = "Album ${idx % 12}",
                displayArtist = "Artist ${idx % 15}",
                artistId = artistId,
                artists = persistentListOf(ArtistRef(artistId, "Artist ${idx % 15}")),
                genres = persistentListOf(if (idx % 2 == 0) "Jazz" else "City Pop"),
                year = 1995 + (idx % 25),
                durationMs = 220_000L,
                playCount = if (idx < 8) 10L else 0L,
                isStarred = idx < 5,
                starredAtEpochMs = if (idx < 5) nowMs - 10L * 86_400_000L else null,
                userRating = if (idx < 3) 5 else null,
                path = "/mnt/private/secret/audio/$id.flac",
                createdAtEpochMs = nowMs - (idx + 1L) * 86_400_000L,
                bpm = 112 + (idx % 10),
                recordLabel = "Blue Note",
                composers = persistentListOf("Bill Evans"),
                playedAtEpochMs = if (idx < 8) nowMs - 4L * 86_400_000L else null,
            )
        }
        val albums = List(12) { idx ->
            AlbumSnapshotRow(
                id = "alb-%02d".format(idx),
                title = "Album $idx",
                isStarred = idx < 3,
                playCount = (idx * 5).toLong(),
                year = 1995 + idx,
            )
        }
        val signals = RecommendationSnapshotSignals(
            samplingCursor = "song-010",
            starredArtistIds = listOf("art-00", "art-01"),
            userPlaylistSongIds = listOf("song-001", "song-003"),
            listenEvents = listOf(
                RecommendationListenEvent("ev-1", "song-000", nowMs - 3L * 86_400_000L, 210_000L, false, DailyRecommendationListenEventEntity.COMPLETED),
                RecommendationListenEvent("ev-dis", "song-002", nowMs - 200L * 86_400_000L, 0L, false, DailyRecommendationListenEventEntity.DISLIKE),
            ),
            legacyHistory = mapOf("song-004" to (nowMs - 20L * 86_400_000L)),
            recentExposureDaysAgo = mapOf("song-005" to 2),
        )

        val exporter = DailyRecommendationSnapshotExporter(
            servers = SingleServerRepository(server),
            corpusSource = FakeCorpusSource(songs, albums, signals),
            nowMsProvider = { nowMs },
            zoneProvider = { zone },
        )

        val suggested = exporter.suggestFileNameForActiveServer()
        assertEquals("WeiloX_reco_snapshot_mefun_20260410.json.gz", suggested)

        val bytes = ByteArrayOutputStream()
        val summary = exporter.exportActiveServerToStream(bytes)
        assertEquals("mefun", summary.serverName)
        assertEquals("all", summary.folderKey)
        assertEquals(40, summary.songCount)
        assertEquals(12, summary.albumCount)
        assertEquals(2, summary.listenEventCount)
        assertEquals(1, summary.dislikeCount)
        assertTrue(summary.compressedBytes > 0L)

        // Verify zero credentials, URLs, pins, usernames, or private file paths leak in the JSON
        val rawJson = GZIPInputStream(ByteArrayInputStream(bytes.toByteArray())).bufferedReader(StandardCharsets.UTF_8).readText()
        assertFalse("Server URL must never appear in diagnostic snapshot", rawJson.contains(secretUrl))
        assertFalse("Username must never appear in diagnostic snapshot", rawJson.contains(secretUser))
        assertFalse("Certificate pin must never appear in diagnostic snapshot", rawJson.contains(secretPin))
        assertFalse("Non-CUE filesystem path must not leak in diagnostic snapshot", rawJson.contains("/mnt/private/secret/"))

        // Verify round-trip read + pure-JVM offline evaluation
        val parsed = RecommendationDebugSnapshotCodec.readGzip(ByteArrayInputStream(bytes.toByteArray()))
        assertEquals("mefun", parsed.serverName)
        assertEquals("SUBSONIC", parsed.serverKind)
        assertEquals("all", parsed.folderKey)
        assertEquals("Asia/Shanghai", parsed.zoneId)
        assertEquals("song-010", parsed.samplingCursor)
        assertEquals(40, parsed.songs.size)
        assertEquals(12, parsed.albums.size)
        assertEquals(2, parsed.listenEvents.size)
        assertEquals(mapOf("song-005" to 2), parsed.recentExposureDaysAgo)

        val report = OfflineRecommendationEvaluator.evaluate(
            snapshot = parsed,
            options = OfflineEvaluationOptions(mode = OfflineCandidateMode.PRODUCTION_SAMPLED),
        )
        assertEquals(24, report.ranking.items.size)
        assertEquals(0, report.diversity.dislikedHitCount)
        assertTrue(report.ranking.items.none { it.song.id == "song-002" })
    }

    @Test
    fun suggestedFileNameSanitizesUnsafeCharacters() {
        val name = DailyRecommendationSnapshotExporter.suggestedFileName(
            serverName = "Home NAS / mefun:01 *?",
            nowMs = Instant.parse("2026-04-10T08:00:00Z").toEpochMilli(),
            zoneId = ZoneId.of("UTC"),
        )
        assertEquals("WeiloX_reco_snapshot_Home_NAS_mefun_01_20260410.json.gz", name)
    }

    @Test
    fun cuePlaybackPathSourceUriIsHashedToOpaqueTokenWithoutLeakingHostUri() = runBlocking {
        val nowMs = Instant.parse("2026-04-10T08:00:00Z").toEpochMilli()
        val rawSafUri = "content://com.android.externalstorage.documents/tree/primary%3APrivateMusic/document/Album.flac"
        val cuePathA = LocalCuePlaybackPath(sourceUri = rawSafUri, startMs = 0L, endMs = 180_000L).encode()
        val cuePathB = LocalCuePlaybackPath(sourceUri = rawSafUri, startMs = 180_000L, endMs = 360_000L).encode()

        val server = ServerConfig(
            id = ServerId("local:library"),
            name = "Local",
            primaryUrl = "local-folders-v1:[]",
            username = "local",
            kind = com.amplayer.navidrome.core.model.ServerKind.LOCAL_FOLDER,
            isActive = true,
        )
        val songs = listOf(
            Song(id = "cue-1", serverId = server.id, title = "Track 1", displayArtist = "Artist", path = cuePathA, durationMs = 180_000L),
            Song(id = "cue-2", serverId = server.id, title = "Track 2", displayArtist = "Artist", path = cuePathB, durationMs = 180_000L),
        )
        val exporter = DailyRecommendationSnapshotExporter(
            servers = SingleServerRepository(server),
            corpusSource = FakeCorpusSource(songs, emptyList(), RecommendationSnapshotSignals.EMPTY),
            nowMsProvider = { nowMs },
            zoneProvider = { ZoneId.of("UTC") },
        )

        val bytes = ByteArrayOutputStream()
        exporter.exportActiveServerToStream(bytes)
        val rawJson = GZIPInputStream(ByteArrayInputStream(bytes.toByteArray())).bufferedReader(StandardCharsets.UTF_8).readText()
        assertFalse("Raw SAF/host URI must never appear in exported JSON", rawJson.contains(rawSafUri))
        assertFalse("SAF authority must never appear in exported JSON", rawJson.contains("externalstorage.documents"))
        assertFalse("Private folder segment must never appear in exported JSON", rawJson.contains("PrivateMusic"))

        val parsed = RecommendationDebugSnapshotCodec.readGzip(ByteArrayInputStream(bytes.toByteArray()))
        val decodedA = requireNotNull(LocalCuePlaybackPath.decode(parsed.songs[0].cuePath))
        val decodedB = requireNotNull(LocalCuePlaybackPath.decode(parsed.songs[1].cuePath))
        assertTrue(decodedA.sourceUri.startsWith("opaque:"))
        assertEquals("Same CUE container URI must hash deterministically", decodedA.sourceUri, decodedB.sourceUri)
        assertEquals(0L, decodedA.startMs)
        assertEquals(180_000L, decodedA.endMs)
        assertEquals(180_000L, decodedB.startMs)
        assertEquals(360_000L, decodedB.endMs)
    }

    private class FakeCorpusSource(
        private val songs: List<Song>,
        private val albums: List<AlbumSnapshotRow>,
        private val signals: RecommendationSnapshotSignals,
    ) : RecommendationSnapshotCorpusSource {
        override suspend fun readSnapshotSignals(
            serverId: ServerId,
            folderKey: String,
            folderId: String?,
            enabledRootIds: List<String>,
            nowMs: Long,
            zoneId: ZoneId,
        ): RecommendationSnapshotSignals = signals

        override suspend fun forEachScopedSongBatch(
            serverId: ServerId,
            folderKey: String,
            folderId: String?,
            enabledRootIds: List<String>,
            batchSize: Int,
            consumer: suspend (List<Song>) -> Unit,
        ): Int {
            songs.chunked(10).forEach { consumer(it) }
            return songs.size
        }

        override suspend fun forEachAlbumSnapshotBatch(
            serverId: ServerId,
            batchSize: Int,
            consumer: suspend (List<AlbumSnapshotRow>) -> Unit,
        ): Int {
            albums.chunked(5).forEach { consumer(it) }
            return albums.size
        }
    }

    private class SingleServerRepository(server: ServerConfig) : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(listOf(server).toImmutableList())
        override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun setActiveServer(serverId: ServerId) = error("unused")
        override suspend fun deleteServer(serverId: ServerId) = error("unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = error("unused")
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = error("unused")
        override suspend fun exportBackupServers(): List<ServerBackupEntry> = error("unused")
        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) = error("unused")
    }
}
