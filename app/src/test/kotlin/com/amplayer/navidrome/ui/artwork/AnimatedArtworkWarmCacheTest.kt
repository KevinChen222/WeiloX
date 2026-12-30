package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.ArtworkContentBounds
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedArtworkWarmCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun stubPosterImage(): ImageBitmap = object : ImageBitmap {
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

    @Test
    fun `v1 cache index clears stale edgeSample while preserving spec posterHash and videoAspectRatio then upgrades to v2`() {
        val cacheDir = tempFolder.newFolder("warm_v1_to_v2_explicit")
        val postersDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val server = ServerId("plugin:weilox.navidrome@home")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val album = Album(id = "alb_lover", serverId = server, title = "Lover", displayArtist = "Taylor Swift")
        val song = Song(id = "song_lover_1", serverId = server, albumId = album.id, title = "Cruel Summer", displayArtist = "Taylor Swift")
        val videoUrl = "https://cdn.example.com/lover-3x4.mp4"
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val posterHash = "a1b2c3d4e5f60718"
        File(postersDir, "$posterHash.jpg").writeBytes(byteArrayOf(1, 2, 3, 4))

        val staleColor = Color(0xFF888888).toArgb()
        val legacyV1Json = """
            {
              "version": 1,
              "entries": [
                {
                  "key": "$key",
                  "spec": {
                    "tallVideoUrl": "$videoUrl",
                    "mimeType": "video/mp4",
                    "sourceKind": "NATIVE_SERVER"
                  },
                  "edgeSample": {
                    "bL": 0, "bT": 0, "bR": 64, "bB": 64,
                    "top": $staleColor, "bot": $staleColor, "botL": $staleColor, "botR": $staleColor,
                    "l": $staleColor, "r": $staleColor, "mood": $staleColor,
                    "split": false, "achromatic": true, "botLum": 0.25, "topLum": 0.25
                  },
                  "trimTop": 0.02,
                  "posterHash": "$posterHash",
                  "lastAccessMs": 1000,
                  "videoAspectRatio": 0.75
                }
              ]
            }
        """.trimIndent()
        File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(legacyV1Json)

        val stubImage = stubPosterImage()
        val warmAfterUpgrade = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it == videoUrl },
            bitmapDecoder = { file -> if (file.name == "$posterHash.jpg") stubImage else null },
            persistAsync = false,
        )

        val migratedHit = warmAfterUpgrade.lookupCachedSync(album, listOf(song), prefs, includePoster = true)
        assertNotNull("v1 cache entry must remain readable after upgrade", migratedHit)
        assertNull("v1 persisted edgeSample must be cleared to force 3:4 re-sampling", migratedHit!!.edgeSample)
        assertEquals(videoUrl, migratedHit.spec.tallVideoUrl)
        assertEquals(stubImage, migratedHit.posterBitmap)
        assertEquals(0.75f, migratedHit.videoAspectRatio!!, 1e-5f)
        assertEquals(0.02f, migratedHit.edgeMargins.trimTopFraction, 1e-4f)

        // Fresh 3:4 video frame sampling writes v2 index and survives subsequent cold restarts
        val freshPink = Color(0xFFF4B6D2)
        val freshSample = AnimatedArtworkEdgeSample(
            contentBounds = ArtworkContentBounds(0, 0, 64, 85),
            topEdgeColor = freshPink,
            bottomEdgeColor = freshPink,
            bottomLeftColor = freshPink,
            bottomRightColor = freshPink,
            leftEdgeColor = freshPink,
            rightEdgeColor = freshPink,
            overallMoodColor = freshPink,
            hasHorizontalHueSplit = false,
            isAchromatic = false,
            bottomLuminance = 0.58f,
            topLuminance = 0.58f,
        )
        warmAfterUpgrade.recordWarmArtwork(
            album = album,
            songs = listOf(song),
            prefs = prefs,
            spec = migratedHit.spec,
            capturedBitmap = null,
            edgeSample = freshSample,
            videoAspectRatio = 0.75f,
        )

        val persistedJson = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).readText()
        assertTrue("Persisted warm index must encode version 2", persistedJson.contains("\"version\":2"))
        assertTrue("Persisted warm index must retain posterHash", persistedJson.contains(posterHash))

        val warmV2Restart = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it == videoUrl },
            bitmapDecoder = { file -> if (file.name == "$posterHash.jpg") stubImage else null },
            persistAsync = false,
        )
        val v2Hit = warmV2Restart.lookupCachedSync(album, listOf(song), prefs, includePoster = true)
        assertNotNull("v2 entry must hit after cold restart", v2Hit)
        assertNotNull("v2 entry must retain re-sampled edgeSample", v2Hit!!.edgeSample)
        assertEquals(freshPink, v2Hit.edgeSample!!.bottomEdgeColor)
        assertEquals(stubImage, v2Hit.posterBitmap)
        assertEquals(0.75f, v2Hit.videoAspectRatio!!, 1e-5f)
    }

    @Test
    fun `legacy v1 index omitting default version field also clears stale edgeSample while preserving metadata`() {
        val cacheDir = tempFolder.newFolder("warm_v1_omitted_version")
        val postersDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val server = ServerId("plugin:weilox.navidrome@home")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val album = Album(id = "alb_sos", serverId = server, title = "SOS", displayArtist = "SZA")
        val song = Song(id = "song_sos_1", serverId = server, albumId = album.id, title = "Kill Bill", displayArtist = "SZA")
        val videoUrl = "https://cdn.example.com/sos-3x4.mp4"
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val posterHash = "1122334455667788"
        File(postersDir, "$posterHash.jpg").writeBytes(byteArrayOf(5, 6, 7))

        val staleColor = Color(0xFF6E7580).toArgb()
        // Legacy v1 files written with encodeDefaults=false omitted "version":1 on disk
        val legacyOmittedVersionJson = """
            {
              "entries": [
                {
                  "key": "$key",
                  "spec": {
                    "tallVideoUrl": "$videoUrl",
                    "mimeType": "video/mp4",
                    "sourceKind": "NATIVE_SERVER"
                  },
                  "edgeSample": {
                    "bL": 0, "bT": 0, "bR": 64, "bB": 64,
                    "top": $staleColor, "bot": $staleColor, "botL": $staleColor, "botR": $staleColor,
                    "l": $staleColor, "r": $staleColor, "mood": $staleColor,
                    "split": false, "achromatic": false, "botLum": 0.18, "topLum": 0.18
                  },
                  "posterHash": "$posterHash",
                  "lastAccessMs": 2000,
                  "videoAspectRatio": 0.748
                }
              ]
            }
        """.trimIndent()
        File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(legacyOmittedVersionJson)

        val stubImage = stubPosterImage()
        val warm = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { it == videoUrl },
            bitmapDecoder = { file -> if (file.name == "$posterHash.jpg") stubImage else null },
            persistAsync = false,
        )

        val hit = warm.lookupCachedSync(album, listOf(song), prefs, includePoster = true)
        assertNotNull(hit)
        assertNull("Legacy v1 entry without explicit version field must still null out stale edgeSample", hit!!.edgeSample)
        assertEquals(videoUrl, hit.spec.tallVideoUrl)
        assertEquals(stubImage, hit.posterBitmap)
        assertEquals(0.748f, hit.videoAspectRatio!!, 1e-5f)
    }
}
