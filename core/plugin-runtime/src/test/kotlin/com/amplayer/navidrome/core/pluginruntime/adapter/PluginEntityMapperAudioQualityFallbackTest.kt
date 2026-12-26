package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEntityMapperAudioQualityFallbackTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mapper = PluginEntityMapper(PluginPayloadCodec(json))
    private val serverId = ServerId("plugin:quality_fallback_test")

    @Test
    fun `mapSong consumes qualities array for hi-res and lossless fallback`() {
        val hiResRaw = json.parseToJsonElement(
            """{"id":"s1","title":"Hi-Res Song","artist":"Artist","qualities":["hires","lossless","high","standard"]}""",
        ).jsonObject
        val hiResSong = mapper.mapSong(serverId, hiResRaw)!!
        assertTrue(hiResSong.isHiRes)
        assertEquals("flac", hiResSong.suffix)
        assertEquals(AudioQualityBadge.HiResLossless, hiResSong.sourceQualityBadge)
        assertFalse(hiResSong.hasSpatialAudio)

        val losslessRaw = json.parseToJsonElement(
            """{"id":"s2","title":"Lossless Song","artist":"Artist","qualities":["lossless","high"]}""",
        ).jsonObject
        val losslessSong = mapper.mapSong(serverId, losslessRaw)!!
        assertFalse(losslessSong.isHiRes)
        assertEquals("flac", losslessSong.suffix)
        assertEquals(AudioQualityBadge.Lossless, losslessSong.sourceQualityBadge)

        val lossyRaw = json.parseToJsonElement(
            """{"id":"s3","title":"Standard Song","artist":"Artist","qualities":["high","standard"]}""",
        ).jsonObject
        val lossySong = mapper.mapSong(serverId, lossyRaw)!!
        assertFalse(lossySong.isHiRes)
        assertNull(lossySong.suffix)
        assertFalse(lossySong.hasSpatialAudio)
    }

    @Test
    fun `mapSong consumes qualities object map including LX and MusicFree keys`() {
        val lxHiResRaw = json.parseToJsonElement(
            """{"id":"s4","title":"LX Hi-Res","artist":"Artist","qualities":{"flac24bit":{"size":90000000},"flac":{"size":40000000},"320k":{"size":10000000}}}""",
        ).jsonObject
        val lxHiResSong = mapper.mapSong(serverId, lxHiResRaw)!!
        assertTrue(lxHiResSong.isHiRes)
        assertEquals(AudioQualityBadge.HiResLossless, lxHiResSong.sourceQualityBadge)

        val musicFreeRaw = json.parseToJsonElement(
            """{"id":"s5","title":"MF Super","artist":"Artist","qualities":{"super":{"size":35000000},"hires":false,"high":{}}}""",
        ).jsonObject
        val musicFreeSong = mapper.mapSong(serverId, musicFreeRaw)!!
        assertFalse(musicFreeSong.isHiRes)
        assertEquals(AudioQualityBadge.Lossless, musicFreeSong.sourceQualityBadge)
    }

    @Test
    fun `mapSong consumes audioTraits for dual spatial plus lossless or hi-res and spatial-only tracks`() {
        val dualLosslessRaw = json.parseToJsonElement(
            """{"id":"s6","title":"Style (Taylor's Version)","artist":"Taylor Swift","audioTraits":["atmos","lossless","lossy-stereo"]}""",
        ).jsonObject
        val dualLossless = mapper.mapSong(serverId, dualLosslessRaw)!!
        assertFalse(dualLossless.isHiRes)
        assertEquals("flac", dualLossless.suffix)
        assertTrue(dualLossless.hasSpatialAudio)
        assertTrue(dualLossless.audioTraits.hasDolbyAtmos)
        assertTrue(dualLossless.audioTraits.hasLossless)
        assertEquals(AudioQualityBadge.Lossless, dualLossless.sourceQualityBadge)

        val dualHiResRaw = json.parseToJsonElement(
            """{"id":"s7","title":"Blank Space","artist":"Taylor Swift","audioTraits":["dolby-atmos","hi-res-lossless"]}""",
        ).jsonObject
        val dualHiRes = mapper.mapSong(serverId, dualHiResRaw)!!
        assertTrue(dualHiRes.isHiRes)
        assertTrue(dualHiRes.hasSpatialAudio)
        assertEquals(AudioQualityBadge.HiResLossless, dualHiRes.sourceQualityBadge)

        val spatialOnlyRaw = json.parseToJsonElement(
            """{"id":"s8","title":"Spatial Mix","artist":"Artist","audioTraits":["spatial"]}""",
        ).jsonObject
        val spatialOnly = mapper.mapSong(serverId, spatialOnlyRaw)!!
        assertFalse(spatialOnly.isHiRes)
        assertEquals("eac3joc", spatialOnly.suffix)
        assertTrue(spatialOnly.isDolbyAtmos)
        assertTrue(spatialOnly.hasSpatialAudio)
        assertEquals(AudioQualityBadge.DolbyAtmos, spatialOnly.sourceQualityBadge)
    }

    @Test
    fun `mapSong preserves explicit suffix contentType and explicit isHiRes false over fallbacks`() {
        val explicitRaw = json.parseToJsonElement(
            """{"id":"s9","title":"Explicit","artist":"Artist","suffix":"alac","isHiRes":false,"qualities":["hires","lossless"]}""",
        ).jsonObject
        val explicitSong = mapper.mapSong(serverId, explicitRaw)!!
        assertEquals("alac", explicitSong.suffix)
        assertFalse(explicitSong.isHiRes)
        assertEquals(AudioQualityBadge.Lossless, explicitSong.sourceQualityBadge)

        val explicitMimeRaw = json.parseToJsonElement(
            """{"id":"s10","title":"Explicit Mime","artist":"Artist","mimeType":"audio/mp4","audioTraits":["atmos","lossless"]}""",
        ).jsonObject
        val explicitMimeSong = mapper.mapSong(serverId, explicitMimeRaw)!!
        assertNull(explicitMimeSong.suffix)
        assertEquals("audio/mp4", explicitMimeSong.contentType)
        assertTrue(explicitMimeSong.hasSpatialAudio)
        assertEquals(AudioQualityBadge.Lossless, explicitMimeSong.sourceQualityBadge)
    }
}
