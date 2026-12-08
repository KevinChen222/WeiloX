package com.amplayer.navidrome.core.recommendations

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Pure-JVM offline evaluator runner and fixture test suite for `.json.gz` recommendation snapshots.
 *
 * Run against any exported snapshot in 1-3 seconds without compiling the APK:
 * ```
 * JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 bash ./gradlew :core:recommendations:test \
 *   --tests "com.amplayer.navidrome.core.recommendations.OfflineSnapshotEvaluatorTest.evaluateConfiguredSnapshot" \
 *   -PrecoSnapshot=/abs/path/to/snapshot.json.gz \
 *   -PrecoFullCatalog=false \
 *   --no-daemon
 * ```
 * `-PrecoMode=sampled|targeted|full` selects the candidate mode (overrides `-PrecoFullCatalog`);
 * `replayConfiguredSnapshot` additionally takes `-PrecoReplayDays=N` for a multi-day replay.
 */
class OfflineSnapshotEvaluatorTest {

    @Test
    fun evaluateConfiguredSnapshot() {
        val snapshotPath = System.getProperty("recoSnapshot")?.trim().orEmpty()
        Assume.assumeTrue(
            "Pass -PrecoSnapshot=/abs/path/to/snapshot.json.gz to evaluate an exported snapshot",
            snapshotPath.isNotEmpty(),
        )
        val path = Path.of(snapshotPath)
        assertTrue("Snapshot file does not exist: $snapshotPath", Files.isRegularFile(path))

        val fullCatalog = System.getProperty("recoFullCatalog")?.trim().equals("true", ignoreCase = true)
        val dayOverride = System.getProperty("recoDay")?.trim()?.takeIf(String::isNotEmpty)?.let(::parseDayOverride)
        val manualOrdinal = System.getProperty("recoManualOrdinal")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

        val snapshot = RecommendationDebugSnapshotCodec.readGzip(path)
        val report = OfflineRecommendationEvaluator.evaluate(
            snapshot = snapshot,
            options = OfflineEvaluationOptions(
                mode = configuredMode(),
                dayOverride = dayOverride,
                manualOrdinal = manualOrdinal,
            ),
        )
        println(OfflineRecommendationEvaluator.formatReport(report))

        assertEquals("Permanently disliked songs must never appear in ranked slate", 0, report.diversity.dislikedHitCount)
        if (snapshot.songs.isNotEmpty()) {
            assertTrue("Expected at least one ranked song from non-empty snapshot", report.ranking.items.isNotEmpty())
        }
    }

    @Test
    fun replayConfiguredSnapshot() {
        val snapshotPath = System.getProperty("recoSnapshot")?.trim().orEmpty()
        val days = System.getProperty("recoReplayDays")?.trim()?.toIntOrNull() ?: 0
        Assume.assumeTrue(
            "Pass -PrecoSnapshot=... and -PrecoReplayDays=N to replay an exported snapshot over N days",
            snapshotPath.isNotEmpty() && days > 0,
        )
        val prepared = OfflineRecommendationEvaluator.prepare(RecommendationDebugSnapshotCodec.readGzip(Path.of(snapshotPath)))
        val mode = configuredMode()
        val results = OfflineReplaySimulator.replay(prepared, days, OfflineEvaluationOptions(mode = mode))
        println(OfflineReplaySimulator.format(results, prepared.snapshot.userPlaylistSongIds.toSet()))
        assertTrue(results.all { it.report.diversity.dislikedHitCount == 0 })
    }

    private fun configuredMode(): OfflineCandidateMode {
        System.getProperty("recoMode")?.trim()?.takeIf(String::isNotEmpty)?.let { raw ->
            return when (raw.lowercase()) {
                "full", "full_catalog" -> OfflineCandidateMode.FULL_CATALOG
                "targeted", "targeted_recall" -> OfflineCandidateMode.TARGETED_RECALL
                else -> OfflineCandidateMode.PRODUCTION_SAMPLED
            }
        }
        val fullCatalog = System.getProperty("recoFullCatalog")?.trim().equals("true", ignoreCase = true)
        return if (fullCatalog) OfflineCandidateMode.FULL_CATALOG else OfflineCandidateMode.PRODUCTION_SAMPLED
    }

    @Test
    fun profileConfiguredSnapshot() {
        val snapshotPath = System.getProperty("recoSnapshot")?.trim().orEmpty()
        Assume.assumeTrue(
            "Pass -PrecoSnapshot=/abs/path/to/snapshot.json.gz to profile an exported snapshot",
            snapshotPath.isNotEmpty(),
        )
        val path = Path.of(snapshotPath)
        assertTrue("Snapshot file does not exist: $snapshotPath", Files.isRegularFile(path))
        println(OfflineRecommendationEvaluator.formatSignalProfile(RecommendationDebugSnapshotCodec.readGzip(path)))
    }

    @Test
    fun evaluateSyntheticGzipSnapshotInBothProductionAndFullCatalogModes() {
        val nowMs = Instant.parse("2026-04-01T12:00:00Z").toEpochMilli()
        val dayMs = 86_400_000L
        val genres = listOf("Jazz", "City Pop", "Post-Rock", "Electronic", "Ambient", "Indie Folk", "Classical", "Soul")
        val labels = listOf("Blue Note", "Warp", "ECM", "4AD", "Sub Pop", "Kranky")
        val composers = listOf("Bill Evans", "Ryuichi Sakamoto", "Brian Eno", "Joe Hisaishi")

        val albums = mutableListOf<SnapshotAlbum>()
        val songs = mutableListOf<SnapshotSong>()
        val starredArtistIds = mutableListOf<String>()
        val playlistSongIds = mutableListOf<String>()
        val events = mutableListOf<SnapshotListenEvent>()

        // Build 360 songs across 8 genres, 48 artists, 90 albums (> 256 cursor sample size).
        for (artistIdx in 0 until 48) {
            val genre = genres[artistIdx % genres.size]
            val label = labels[artistIdx % labels.size]
            val composer = composers[artistIdx % composers.size]
            val artistId = "art-%03d".format(artistIdx)
            val artistName = "Artist %02d".format(artistIdx)
            if (artistIdx < 3) starredArtistIds += artistId

            for (albumOffset in 0 until 2) {
                val albumIdx = artistIdx * 2 + albumOffset
                val albumId = "alb-%03d".format(albumIdx)
                val year = 1980 + ((artistIdx * 3 + albumOffset * 7) % 45)
                albums += SnapshotAlbum(
                    id = albumId,
                    title = "Album %03d".format(albumIdx),
                    isStarred = artistIdx < 4 && albumOffset == 0,
                    playCount = if (artistIdx < 6) 25L else 0L,
                    year = year,
                )
                for (track in 1..4) {
                    val songId = "s-%04d".format(albumIdx * 4 + track)
                    val isFavGenre = genre == "Jazz" || genre == "City Pop"
                    val isStarred = isFavGenre && track == 1 && artistIdx < 16
                    if (isFavGenre && track == 2 && artistIdx < 10) {
                        playlistSongIds += songId
                    }
                    songs += SnapshotSong(
                        id = songId,
                        title = "Track $songId",
                        albumId = albumId,
                        albumTitle = "Album %03d".format(albumIdx),
                        displayArtist = artistName,
                        artistId = artistId,
                        artists = listOf(SnapshotArtistRef(id = artistId, name = artistName)),
                        genres = listOf(genre),
                        composers = listOf(composer),
                        trackNumber = track,
                        discNumber = 1,
                        year = year,
                        durationMs = 215_000L + (track * 11_000L),
                        playCount = if (isFavGenre && track <= 2) 12L else 0L,
                        playedAtEpochMs = if (isFavGenre && track <= 2) nowMs - (track + 3) * dayMs else null,
                        isStarred = isStarred,
                        starredAtEpochMs = if (isStarred) nowMs - 20L * dayMs else null,
                        userRating = if (isStarred) 5 else null,
                        createdAtEpochMs = nowMs - (albumIdx + 1L) * dayMs,
                        bpm = if (isFavGenre) 108 + (track * 3) else 142 + (track * 4),
                        recordLabel = label,
                        originalReleaseDate = "$year-05-01",
                    )
                }
            }
        }

        // Seed 18 positive events (warm start) + 3 permanent DISLIKE records (including one older than 90 days).
        for (i in 0 until 18) {
            val targetSong = songs[i * 4]
            events += SnapshotListenEvent(
                eventId = "ev-pos-$i",
                songId = targetSong.id,
                occurredAtMs = nowMs - (i + 3L) * dayMs,
                heardMs = 210_000L,
                outcome = if (i % 3 == 0) "REPLAY" else "COMPLETED",
            )
        }
        val dislikedIds = setOf(songs[1].id, songs[5].id, songs[9].id)
        dislikedIds.forEachIndexed { idx, songId ->
            events += SnapshotListenEvent(
                eventId = "ev-dislike-$idx",
                songId = songId,
                occurredAtMs = nowMs - (120L + idx * 10L) * dayMs,
                heardMs = 0L,
                outcome = "DISLIKE",
            )
        }
        val exposed = mapOf(
            songs[2].id to 1,
            songs[3].id to 5,
            songs[6].id to 14,
        )

        val tempFile = Files.createTempFile("reco-snapshot-test-", ".json.gz")
        try {
            // Stream-write via production streaming writer (runs synchronously in this test via inline suspend helper).
            kotlinx.serialization.json.Json // ensure serialization classes loaded
            val originalSnapshot = RecommendationDebugSnapshot(
                serverName = "mefun-fixture",
                serverKind = "SUBSONIC",
                folderKey = "all",
                exportedAtEpochMs = nowMs,
                zoneId = "Asia/Shanghai",
                samplingCursor = "s-0100",
                songs = songs,
                albums = albums,
                starredArtistIds = starredArtistIds,
                userPlaylistSongIds = playlistSongIds,
                listenEvents = events,
                legacyHistory = mapOf(songs[20].id to (nowMs - 40L * dayMs)),
                recentExposureDaysAgo = exposed,
            )
            Files.newOutputStream(tempFile).use { out ->
                RecommendationDebugSnapshotCodec.writeGzip(out, originalSnapshot)
            }

            val loaded = RecommendationDebugSnapshotCodec.readGzip(tempFile)
            assertEquals("mefun-fixture", loaded.serverName)
            assertEquals(songs.size, loaded.songs.size)
            assertEquals(albums.size, loaded.albums.size)
            assertEquals(events.size, loaded.listenEvents.size)

            val prodReport = OfflineRecommendationEvaluator.evaluate(
                snapshot = loaded,
                options = OfflineEvaluationOptions(mode = OfflineCandidateMode.PRODUCTION_SAMPLED),
            )
            val prodReportRepeat = OfflineRecommendationEvaluator.evaluate(
                snapshot = loaded,
                options = OfflineEvaluationOptions(mode = OfflineCandidateMode.PRODUCTION_SAMPLED),
            )
            val fullReport = OfflineRecommendationEvaluator.evaluate(
                snapshot = loaded,
                options = OfflineEvaluationOptions(mode = OfflineCandidateMode.FULL_CATALOG),
            )

            // Determinism check
            assertEquals(
                prodReport.ranking.items.map { it.song.id },
                prodReportRepeat.ranking.items.map { it.song.id },
            )

            // Production mode bounds candidate pool while full-catalog mode feeds every song
            assertTrue(prodReport.stats.candidateSongs < loaded.songs.size)
            assertEquals(loaded.songs.size, fullReport.stats.candidateSongs)
            assertFalse(prodReport.stats.coldStart)
            assertEquals(0, prodReport.stats.legacyHistoryUsed)

            for (report in listOf(prodReport, fullReport)) {
                assertEquals(24, report.ranking.items.size)
                assertEquals(0, report.diversity.dislikedHitCount)
                assertTrue(report.ranking.items.none { it.song.id in dislikedIds })
                assertTrue(report.diversity.maxSongsPerArtist <= 3)
                assertTrue(report.diversity.maxSongsPerAlbum <= 2)
                assertTrue(report.diversity.maxSongsPerGenre <= 6)
                assertEquals(0, report.diversity.adjacentSameArtistCount)
                assertTrue("Artist affinity must be populated", report.ranking.artistAffinity.isNotEmpty())
                assertTrue("Genre affinity must be populated", report.ranking.genreAffinity.isNotEmpty())
                assertTrue("Decade affinity must be populated", report.ranking.decadeAffinity.isNotEmpty())
                assertTrue("Composer affinity must be populated", report.ranking.composerAffinity.isNotEmpty())
                assertTrue("Label affinity must be populated", report.ranking.labelAffinity.isNotEmpty())
                assertTrue("BPM peaks must be populated", report.ranking.bpmPeaks.isNotEmpty())

                val rendered = OfflineRecommendationEvaluator.formatReport(report)
                assertTrue(rendered.contains("1. Dataset & Signal Stats"))
                assertTrue(rendered.contains("2. Computed User Affinity Profile"))
                assertTrue(rendered.contains("3. Ranked Slate (24 tracks)"))
                assertTrue(rendered.contains("4. Diversity & Safety Metrics"))
                assertTrue(rendered.contains("Top Artists"))
                assertTrue(rendered.contains("Top Genres"))
                assertTrue(rendered.contains("Top Decades"))
                assertTrue(rendered.contains("Top Composers"))
                assertTrue(rendered.contains("Top Labels"))
                assertTrue(rendered.contains("BPM Peaks"))
            }
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    private fun parseDayOverride(raw: String): Long =
        raw.toLongOrNull() ?: LocalDate.parse(raw).toEpochDay()
}
