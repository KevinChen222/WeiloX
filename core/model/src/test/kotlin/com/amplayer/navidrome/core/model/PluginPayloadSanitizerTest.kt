package com.amplayer.navidrome.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginPayloadSanitizerTest {

    private val strictJson = Json

    @Test
    fun `strips ephemeral stream URLs and secret keys at root and nested levels while preserving routing keys`() {
        val raw = """
            {
              "id": "trk_100",
              "mediaKey": "mk_100",
              "lxSource": "wy",
              "source": "musicfree_demo",
              "platform": "DemoPlatform",
              "qualities": ["standard", "flac24bit"],
              "url": "https://cdn.example.invalid/signed.flac",
              "playUrl": "https://cdn.example.invalid/play.mp3",
              "streamUrl": "https://cdn.example.invalid/stream.mp3",
              "audioUrl": "https://cdn.example.invalid/audio.m4a",
              "hqAudioUrl": "https://cdn.example.invalid/hq.m4a",
              "sessionCookie": "SID=secret_cookie",
              "refresh_token": "tok_secret_1",
              "clientSecretKey": "sec_999",
              "apiKey": "plain_api_key_secret",
              "subsonic_api_key": "prefixed_api_key_secret",
              "Authorization": "Bearer super_secret",
              "headers": {"Cookie": "A=B", "Referer": "https://ref.example.invalid"},
              "nested": {
                "keepField": "safe_value",
                "authToken": "nested_secret_token",
                "api_key": "nested_api_key_secret",
                "cdnPlayUrl": "https://cdn.example.invalid/nested.mp3"
              }
            }
        """.trimIndent()

        val sanitized = PluginPayloadSanitizer.sanitize(raw)
        assertNotNull(sanitized)
        val parsed = strictJson.parseToJsonElement(sanitized!!) as JsonObject

        assertEquals("trk_100", parsed["id"]?.jsonPrimitive?.content)
        assertEquals("mk_100", parsed["mediaKey"]?.jsonPrimitive?.content)
        assertEquals("wy", parsed["lxSource"]?.jsonPrimitive?.content)
        assertEquals("musicfree_demo", parsed["source"]?.jsonPrimitive?.content)
        assertEquals("DemoPlatform", parsed["platform"]?.jsonPrimitive?.content)
        assertEquals(
            "safe_value",
            (parsed["nested"] as? JsonObject)?.get("keepField")?.jsonPrimitive?.content,
        )

        val forbiddenFragments = listOf(
            "signed.flac",
            "play.mp3",
            "stream.mp3",
            "audio.m4a",
            "hq.m4a",
            "secret_cookie",
            "tok_secret_1",
            "sec_999",
            "plain_api_key_secret",
            "prefixed_api_key_secret",
            "nested_api_key_secret",
            "super_secret",
            "nested_secret_token",
            "nested.mp3",
        )
        for (fragment in forbiddenFragments) {
            assertFalse("Sanitized JSON must not leak '$fragment': $sanitized", sanitized.contains(fragment))
        }
    }

    @Test
    fun `prunes oversized non-essential strings while keeping 100 percent valid JSON and preserving podcast keys`() {
        val hugeDescription = "ShowNotesParagraph ".repeat(2_000) // ~38,000 chars
        val hugeExtraDump = "RawHtmlDump ".repeat(2_500) // ~30,000 chars
        val raw = buildString {
            append('{')
            append(""""__weiloxMediaType":"podcast_episode",""")
            append(""""mediaType":"podcast_episode",""")
            append(""""episodeId":"ep_7788",""")
            append(""""podcastId":"pod_42",""")
            append(""""podcastTitle":"Deep Tech Radio",""")
            append(""""id":"ep_7788",""")
            append(""""mediaKey":"mk_ep_7788",""")
            append(""""lxSource":"pod",""")
            append(""""source":"pod_src",""")
            append(""""platform":"PodPlatform",""")
            append(""""audioUrl":"https://ephemeral.example.invalid/ep.m4a",""")
            append(""""rawTranscriptDump":"$hugeExtraDump",""")
            append(""""episodeDescription":"$hugeDescription"""")
            append('}')
        }
        assertTrue(raw.length > 60_000)

        val sanitized = PluginPayloadSanitizer.sanitize(raw, maxChars = 4_096)
        assertNotNull(sanitized)
        assertTrue(
            "Sanitized JSON length (${sanitized!!.length}) must be <= 4096",
            sanitized.length <= 4_096,
        )

        // Must parse cleanly with strict kotlinx.serialization Json (never sliced mid-JSON).
        val parsed = strictJson.parseToJsonElement(sanitized) as JsonObject
        assertEquals("podcast_episode", parsed["__weiloxMediaType"]?.jsonPrimitive?.content)
        assertEquals("podcast_episode", parsed["mediaType"]?.jsonPrimitive?.content)
        assertEquals("ep_7788", parsed["episodeId"]?.jsonPrimitive?.content)
        assertEquals("pod_42", parsed["podcastId"]?.jsonPrimitive?.content)
        assertEquals("Deep Tech Radio", parsed["podcastTitle"]?.jsonPrimitive?.content)
        assertEquals("ep_7788", parsed["id"]?.jsonPrimitive?.content)
        assertEquals("mk_ep_7788", parsed["mediaKey"]?.jsonPrimitive?.content)
        assertEquals("pod", parsed["lxSource"]?.jsonPrimitive?.content)
        assertEquals("pod_src", parsed["source"]?.jsonPrimitive?.content)
        assertEquals("PodPlatform", parsed["platform"]?.jsonPrimitive?.content)
        assertNull(parsed["audioUrl"])
        assertNull(parsed["rawTranscriptDump"])

        // Reloaded Song from sanitized stub MUST still be recognized as a podcast episode!
        val song = Song(
            id = "ep_7788",
            serverId = ServerId.forPlugin("pod_plugin"),
            title = "Episode 7788",
            displayArtist = "Host",
            sourcePayloadJson = sanitized,
        )
        assertTrue(song.isPodcastEpisode)
        assertEquals("pod_42", song.podcastEpisodeMeta?.podcastId)
    }

    @Test
    fun `sanitizePluginSongStub leaves non-plugin songs untouched and sanitizes plugin songs`() {
        val subsonicSong = Song(
            id = "sub_1",
            serverId = ServerId("navidrome-main"),
            title = "Subsonic Track",
            displayArtist = "Artist",
            sourcePayloadJson = """{"url":"keep-for-non-plugin"}""",
        )
        assertSame(subsonicSong, PluginPayloadSanitizer.sanitizePluginSongStub(subsonicSong))

        val pluginSong = Song(
            id = "plg_1",
            serverId = ServerId.forPlugin("demo"),
            title = "Plugin Track",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"plg_1","streamUrl":"https://strip.example.invalid/a.mp3","secretToken":"abc"}""",
        )
        val cleaned = PluginPayloadSanitizer.sanitizePluginSongStub(pluginSong)
        assertEquals("""{"id":"plg_1"}""", cleaned.sourcePayloadJson)
    }
}
