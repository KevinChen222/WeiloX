package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedArtworkMemorySlimmingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `warm cache and frozen frame capture enforce slimmed 6-poster and 540px memory bounds`() {
        assertEquals(6, AnimatedArtworkWarmCache.MAX_RAM_POSTERS)
        assertEquals(540, AnimatedArtworkWarmCache.MAX_POSTER_DIM_PX)
        assertEquals(540, DEFAULT_FROZEN_FRAME_MAX_DIM_PX)

        assertEquals(540 to 540, computeFrozenFrameCaptureSize(1080, 1440, videoAspectRatio = 1.0f))
        assertEquals(405 to 540, computeFrozenFrameCaptureSize(1080, 1440, videoAspectRatio = 0.75f))
        assertEquals(540 to 360, computeFrozenFrameCaptureSize(1440, 1080, videoAspectRatio = 1.5f))
    }

    @Test
    fun `warm cache RAM poster LRU evicts oldest entries past MAX_RAM_POSTERS of 6`() {
        val cacheDir = tempFolder.newFolder("warm_lru_root")
        val postersDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val serverId = ServerId("${ServerId.LOCAL_PREFIX}1")

        val stubImage = object : ImageBitmap {
            override val width: Int = 16
            override val height: Int = 16
            override val config = ImageBitmapConfig.Argb8888
            override val colorSpace = ColorSpaces.Srgb
            override val hasAlpha: Boolean = true
            override fun readPixels(
                buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int,
            ) = Unit
            override fun prepareToDraw() = Unit
        }

        val decodeCounts = HashMap<String, Int>()
        val warm = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { true },
            bitmapDecoder = { file ->
                decodeCounts[file.name] = (decodeCounts[file.name] ?: 0) + 1
                stubImage
            },
            persistAsync = false,
        )

        val albumsAndSongs = (1..8).map { idx ->
            val albumDir = tempFolder.newFolder("Album_$idx")
            val sidecar = File(albumDir, "animated_cover.mp4").apply { writeBytes(ByteArray(16)) }
            val track = File(albumDir, "01.flac").apply { writeBytes(ByteArray(8)) }
            val album = Album(id = "alb_$idx", serverId = serverId, title = "Album $idx", displayArtist = "Artist")
            val song = Song(id = "s_$idx", serverId = serverId, albumId = album.id, title = "Track", displayArtist = "Artist", path = track.absolutePath)
            val spec = PluginAnimatedArtworkSpec(
                squareVideoUrl = sidecar.toURI().toString(),
                mimeType = "video/mp4",
                sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
            )
            warm.recordWarmArtwork(album, listOf(song), prefs, spec, capturedBitmap = null)
            val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
            val hash = sha256Hex16(key)
            File(postersDir, "$hash.jpg").writeBytes(byteArrayOf(1, 2, 3))
            Triple(album, listOf(song), key to hash)
        }

        val indexFile = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME)
        var rawIndex = indexFile.readText()
        for ((_, _, keyHash) in albumsAndSongs) {
            rawIndex = rawIndex.replace("\"key\":\"${keyHash.first}\"", "\"key\":\"${keyHash.first}\",\"posterHash\":\"${keyHash.second}\"")
        }
        indexFile.writeText(rawIndex)

        val reloaded = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { true },
            bitmapDecoder = { file ->
                decodeCounts[file.name] = (decodeCounts[file.name] ?: 0) + 1
                stubImage
            },
            persistAsync = false,
        )

        // Load all 8 posters into RAM LRU (cap = 6 -> entries 1 & 2 get evicted)
        for ((album, songs, _) in albumsAndSongs) {
            assertNotNull(reloaded.lookupCachedSync(album, songs, prefs, includePoster = true)?.posterBitmap)
        }
        val firstHashFile = "${albumsAndSongs[0].third.second}.jpg"
        val lastHashFile = "${albumsAndSongs[7].third.second}.jpg"
        assertEquals(1, decodeCounts[firstHashFile])
        assertEquals(1, decodeCounts[lastHashFile])

        // Re-looking up #8 hits RAM (still 1 decode); re-looking up #1 misses RAM and re-decodes from disk (2 decodes)
        assertNotNull(reloaded.lookupCachedSync(albumsAndSongs[7].first, albumsAndSongs[7].second, prefs, includePoster = true)?.posterBitmap)
        assertEquals("Newest entry within 6-poster LRU must hit RAM", 1, decodeCounts[lastHashFile])

        assertNotNull(reloaded.lookupCachedSync(albumsAndSongs[0].first, albumsAndSongs[0].second, prefs, includePoster = true)?.posterBitmap)
        assertEquals("Oldest entry beyond 6-poster LRU must have been evicted", 2, decodeCounts[firstHashFile])
    }

    private fun sha256Hex16(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
}
