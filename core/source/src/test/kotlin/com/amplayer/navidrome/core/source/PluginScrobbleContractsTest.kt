package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginScrobbleContractsTest {

    @Test
    fun `default scrobble policy matches legacy Navidrome and Subsonic behavior`() {
        val policy = PluginScrobblePolicy.DEFAULT
        assertTrue(policy.supportsNowPlaying)
        assertEquals(ScrobbleSubmissionTiming.THRESHOLD, policy.submissionTiming)
        assertEquals(50, policy.effectiveMaxBatchSize)
        assertEquals(30, policy.effectiveMinListenSeconds)
        assertEquals(0.5, policy.effectiveMinListenRatio, 1e-6)
        assertFalse(policy.supportsPodcastProgress)
        assertEquals(60, policy.effectivePodcastProgressIntervalSec)
        assertTrue(policy.requiresAuth)
    }

    @Test
    fun `validateRaw rejects illegal policy values and createClamped enforces safe host bounds`() {
        val validErrors = PluginScrobblePolicy.validateRaw(
            submissionTimingRaw = "track_end",
            maxBatchSize = 25,
            minListenSeconds = 30,
            minListenRatio = 0.5,
            podcastProgressIntervalSec = 60,
        )
        assertTrue(validErrors.isEmpty())

        val invalidErrors = PluginScrobblePolicy.validateRaw(
            submissionTimingRaw = "immediately",
            maxBatchSize = 0,
            minListenSeconds = 1,
            minListenRatio = 1.5,
            podcastProgressIntervalSec = 5,
        )
        assertEquals(5, invalidErrors.size)
        assertTrue(invalidErrors.any { it.contains("submissionTiming") })
        assertTrue(invalidErrors.any { it.contains("maxBatchSize") })
        assertTrue(invalidErrors.any { it.contains("minListenSeconds") })
        assertTrue(invalidErrors.any { it.contains("minListenRatio") })
        assertTrue(invalidErrors.any { it.contains("podcastProgressIntervalSec") })

        val upperInvalidErrors = PluginScrobblePolicy.validateRaw(
            submissionTimingRaw = "threshold",
            maxBatchSize = 51,
            minListenSeconds = 241,
            minListenRatio = -0.1,
            podcastProgressIntervalSec = 601,
        )
        assertEquals(4, upperInvalidErrors.size)

        val clampedLow = PluginScrobblePolicy.createClamped(
            supportsNowPlaying = false,
            submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
            maxBatchSize = -10,
            minListenSeconds = 1,
            minListenRatio = -2.0,
            supportsPodcastProgress = true,
            podcastProgressIntervalSec = 2,
            requiresAuth = false,
        )
        assertFalse(clampedLow.supportsNowPlaying)
        assertEquals(ScrobbleSubmissionTiming.TRACK_END, clampedLow.submissionTiming)
        assertEquals(1, clampedLow.effectiveMaxBatchSize)
        assertEquals(5, clampedLow.effectiveMinListenSeconds)
        assertEquals(0.0, clampedLow.effectiveMinListenRatio, 1e-6)
        assertTrue(clampedLow.supportsPodcastProgress)
        assertEquals(15, clampedLow.effectivePodcastProgressIntervalSec)
        assertFalse(clampedLow.requiresAuth)

        val clampedHigh = PluginScrobblePolicy.createClamped(
            maxBatchSize = 999,
            minListenSeconds = 999,
            minListenRatio = 9.0,
            podcastProgressIntervalSec = 9999,
        )
        assertEquals(50, clampedHigh.effectiveMaxBatchSize)
        assertEquals(240, clampedHigh.effectiveMinListenSeconds)
        assertEquals(1.0, clampedHigh.effectiveMinListenRatio, 1e-6)
        assertEquals(600, clampedHigh.effectivePodcastProgressIntervalSec)
    }

    @Test
    fun `song snapshot codec preserves full metadata and sourcePayloadJson and caps oversized payloads safely`() {
        val serverId = ServerId.forPlugin("demo.streaming@main")
        val richPayload = """{"trackMid":"mid_001","vendorId":98765,"mediaType":"song","token":"abc"}"""
        val song = Song(
            id = "tr_42",
            serverId = serverId,
            title = "Digital Love",
            albumId = "alb_1",
            albumTitle = "Discovery",
            displayArtist = "Daft Punk",
            artistId = "art_1",
            trackNumber = 3,
            discNumber = 1,
            durationMs = 298_000L,
            year = 2001,
            coverArtId = "cov_1",
            musicBrainzId = "mbid-1",
            sourcePayloadJson = richPayload,
        )

        val encoded = ScrobbleSongSnapshotCodec.encodeSongSnapshot(song)
        assertTrue(encoded.toByteArray(Charsets.UTF_8).size <= ScrobbleSongSnapshotCodec.MAX_SNAPSHOT_TOTAL_BYTES)
        val decoded = ScrobbleSongSnapshotCodec.decodeSongSnapshot(serverId, "fallback", encoded)
        assertEquals(song.id, decoded.id)
        assertEquals(song.title, decoded.title)
        assertEquals(song.albumId, decoded.albumId)
        assertEquals(song.albumTitle, decoded.albumTitle)
        assertEquals(song.displayArtist, decoded.displayArtist)
        assertEquals(song.artistId, decoded.artistId)
        assertEquals(song.trackNumber, decoded.trackNumber)
        assertEquals(song.discNumber, decoded.discNumber)
        assertEquals(song.durationMs, decoded.durationMs)
        assertEquals(song.year, decoded.year)
        assertEquals(song.coverArtId, decoded.coverArtId)
        assertEquals(song.musicBrainzId, decoded.musicBrainzId)
        assertEquals(richPayload, decoded.sourcePayloadJson)

        // Huge sourcePayloadJson with a 20 KiB blob must be pruned cleanly while retaining key IDs and valid JSON.
        val hugeBlob = "x".repeat(20_000)
        val hugePayload = """{"trackMid":"keep_me","vendorId":42,"hugeBlob":"$hugeBlob","keepFlag":true}"""
        val hugeEncoded = ScrobbleSongSnapshotCodec.encodeSongSnapshot(song.copy(sourcePayloadJson = hugePayload))
        assertTrue(
            "Snapshot must stay within MAX_SNAPSHOT_TOTAL_BYTES",
            hugeEncoded.toByteArray(Charsets.UTF_8).size <= ScrobbleSongSnapshotCodec.MAX_SNAPSHOT_TOTAL_BYTES,
        )
        val hugeDecoded = ScrobbleSongSnapshotCodec.decodeSongSnapshot(serverId, song.id, hugeEncoded)
        assertEquals("Digital Love", hugeDecoded.title)
        assertNotNull(hugeDecoded.sourcePayloadJson)
        val parsedPayload = Json.parseToJsonElement(hugeDecoded.sourcePayloadJson!!).jsonObject
        assertEquals("keep_me", parsedPayload["trackMid"]?.jsonPrimitive?.content)
        assertEquals("42", parsedPayload["vendorId"]?.jsonPrimitive?.content)
        assertTrue(
            "Oversized string field must be truncated or dropped",
            (parsedPayload["hugeBlob"]?.jsonPrimitive?.content?.length ?: 0) <= 512,
        )

        // Payload with many large fields exceeding 8 KiB even after string truncation drops largest non-protected fields.
        val multiLarge = buildString {
            append("""{"id":"keep_id","mediaType":"song"""")
            for (i in 1..25) {
                append(""","extra_$i":"${"y".repeat(600)}"""")
            }
            append("}")
        }
        val prunedMulti = ScrobbleSongSnapshotCodec.pruneSourcePayloadJson(multiLarge)
        assertNotNull(prunedMulti)
        assertTrue(prunedMulti!!.toByteArray(Charsets.UTF_8).size <= ScrobbleSongSnapshotCodec.MAX_SNAPSHOT_SOURCE_PAYLOAD_BYTES)
        val parsedMulti = Json.parseToJsonElement(prunedMulti).jsonObject
        assertEquals("keep_id", parsedMulti["id"]?.jsonPrimitive?.content)
        assertTrue("Some non-protected fields must be dropped to respect 8 KiB cap", parsedMulti.size < 27)

        // Legacy fallback when snapshot is null returns minimal Song shell with fallbackSongId.
        val legacy = ScrobbleSongSnapshotCodec.decodeSongSnapshot(serverId, "legacy_99", null)
        assertEquals("legacy_99", legacy.id)
        assertEquals(serverId, legacy.serverId)
    }

    @Test
    fun `source context codec round-trips all 11 source types`() {
        for (type in ScrobbleSourceType.entries) {
            val ctx = ScrobbleSourceContext(
                type = type,
                sourceId = "src_${type.wireKey}",
                title = "Title ${type.wireKey}",
            )
            val json = ScrobbleSongSnapshotCodec.encodeSourceContext(ctx)
            val decoded = ScrobbleSongSnapshotCodec.decodeSourceContext(json)
            assertEquals(ctx, decoded)
            assertEquals(type, ScrobbleSourceType.fromWireKey(type.wireKey))
        }
        assertNull(ScrobbleSongSnapshotCodec.encodeSourceContext(null))
        assertNull(ScrobbleSongSnapshotCodec.decodeSourceContext(null))
        assertNull(ScrobbleSongSnapshotCodec.decodeSourceContext("{invalid"))
    }
}
