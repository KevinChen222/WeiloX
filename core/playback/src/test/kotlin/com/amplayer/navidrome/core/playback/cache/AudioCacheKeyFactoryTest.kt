package com.amplayer.navidrome.core.playback.cache

import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class AudioCacheKeyFactoryTest {

    @Test
    fun subsonicStreamUrlsWithRotatingSaltAndToken_produceIdenticalStableCacheKey() {
        val urlFirstPlay =
            "https://music.example.com/rest/stream?id=song-42&format=opus&maxBitRate=160&u=alice&s=saltAAA111&t=deadbeef111&v=1.16.1&c=WeiloX&f=json"
        val urlSecondPlay =
            "https://music.example.com/rest/stream?id=song-42&format=opus&maxBitRate=160&u=alice&s=saltZZZ999&t=cafebabe999&v=1.16.1&c=WeiloX&f=json"
        val urlApiKeyAuth =
            "https://music.example.com/rest/stream?id=song-42&format=opus&maxBitRate=160&apiKey=secret-rotated-key&v=1.16.1&c=WeiloX&f=json"

        val key1 = AudioCacheKeyFactory.buildCacheKeyFromUri(urlFirstPlay, fallbackServerId = "srv-home")
        val key2 = AudioCacheKeyFactory.buildCacheKeyFromUri(urlSecondPlay, fallbackServerId = "srv-home")
        val key3 = AudioCacheKeyFactory.buildCacheKeyFromUri(urlApiKeyAuth, fallbackServerId = "srv-home")

        assertEquals("audio:srv-home:song-42:opus:160", key1)
        assertEquals(key1, key2)
        assertEquals(key1, key3)
    }

    @Test
    fun distinctProfilesAndServers_produceDistinctCacheKeys() {
        val wifiKey = AudioCacheKeyFactory.createKey(
            serverId = ServerId("srv-1"),
            songId = "song-9",
            profile = TranscodeProfile.WiFiDefault,
        )
        val cellularDefaultKey = AudioCacheKeyFactory.createKey(
            serverId = ServerId("srv-1"),
            songId = "song-9",
            profile = TranscodeProfile.CellularDefault,
        )
        val opusTranscodeKey = AudioCacheKeyFactory.createKey(
            serverId = ServerId("srv-1"),
            songId = "song-9",
            profile = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 160),
        )
        val otherServerKey = AudioCacheKeyFactory.createKey(
            serverId = ServerId("srv-2"),
            songId = "song-9",
            profile = TranscodeProfile.WiFiDefault,
        )

        assertEquals("audio:srv-1:song-9:raw:0", wifiKey)
        assertEquals("audio:srv-1:song-9:raw:0", cellularDefaultKey)
        assertEquals("audio:srv-1:song-9:opus:160", opusTranscodeKey)
        assertEquals("audio:srv-2:song-9:raw:0", otherServerKey)
        assertEquals(wifiKey, cellularDefaultKey)
        assertNotEquals(wifiKey, opusTranscodeKey)
        assertNotEquals(wifiKey, otherServerKey)
    }

    @Test
    fun playbackStreamUri_roundTripsAndProducesCanonicalKey() {
        val request = PlaybackStreamRequest(
            serverId = ServerId("srv-main"),
            songId = "trk-100",
            transcodeProfile = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 128),
            timeOffsetSec = 45,
            estimateContentLength = true,
            durationMs = 215_000L,
        )

        val encoded = PlaybackStreamUri.encode(request)
        val decoded = PlaybackStreamUri.decode(encoded)

        assertNotNull(decoded)
        assertEquals(request, decoded)
        assertEquals(
            "audio:srv-main:trk-100:opus:128",
            AudioCacheKeyFactory.buildCacheKeyFromUri(encoded),
        )
    }
}
