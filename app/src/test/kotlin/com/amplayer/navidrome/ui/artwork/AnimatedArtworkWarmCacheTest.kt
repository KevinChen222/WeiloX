package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedArtworkWarmCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeImageBitmap(): ImageBitmap = object : ImageBitmap {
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

    private fun sha256Hex16(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }

    @Test
    fun `lookupCachedSync with loadPosterFromRamOnly skips disk JPEG decode on RAM miss and reuses RAM hit`() {
        val cacheDir = tempFolder.newFolder("ram_only_root")
        val postersDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val albumDir = tempFolder.newFolder("LocalAlbum")
        val sidecar = File(albumDir, "animated_cover.mp4").apply { writeBytes(ByteArray(16)) }
        val track = File(albumDir, "01.flac").apply { writeBytes(ByteArray(8)) }
        val serverId = ServerId("${ServerId.LOCAL_PREFIX}1")
        val album = Album(id = "alb_1", serverId = serverId, title = "Album 1", displayArtist = "Artist")
        val song = Song(id = "s_1", serverId = serverId, albumId = album.id, title = "Track 1", displayArtist = "Artist", path = track.absolutePath)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val spec = PluginAnimatedArtworkSpec(
            squareVideoUrl = sidecar.toURI().toString(),
            mimeType = "video/mp4",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )

        val writer = AnimatedArtworkWarmCache(cacheRootDir = cacheDir, isVideoDiskCached = { true }, persistAsync = false)
        writer.recordWarmArtwork(album, listOf(song), prefs, spec, capturedBitmap = null)
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val hash = sha256Hex16(key)
        File(postersDir, "$hash.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val indexFile = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME)
        indexFile.writeText(indexFile.readText().replace("\"key\":\"$key\"", "\"key\":\"$key\",\"posterHash\":\"$hash\""))

        var diskDecodeCalls = 0
        val stubPoster = fakeImageBitmap()
        val coldCache = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { true },
            bitmapDecoder = { diskDecodeCalls++; stubPoster },
            persistAsync = false,
        )

        // Frame-0 RAM-only lookup returns metadata with 0 disk JPEG decodes
        val ramOnlyMiss = coldCache.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
        assertNotNull(ramOnlyMiss)
        assertNull(ramOnlyMiss!!.posterBitmap)
        assertEquals(0, diskDecodeCalls)

        // Full lookup decodes once from disk and populates RAM LRU
        val fullHit = coldCache.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = false)
        assertNotNull(fullHit?.posterBitmap)
        assertEquals(1, diskDecodeCalls)

        // Subsequent RAM-only lookup hits RAM with 0 additional disk decodes
        val ramOnlyHit = coldCache.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
        assertNotNull(ramOnlyHit?.posterBitmap)
        assertEquals(1, diskDecodeCalls)
    }

    @Test
    fun `peekHasCachedReadOnly is strictly zero-side-effect and accurately matches local sidecar and plugin albums`() {
        val cacheDir = tempFolder.newFolder("readonly_peek_root")
        val albumDir = tempFolder.newFolder("LocalSidecarAlbum")
        val sidecar = File(albumDir, "animated_cover.mp4").apply { writeBytes(ByteArray(16)) }
        val track = File(albumDir, "01.flac").apply { writeBytes(ByteArray(8)) }
        val localServer = ServerId("${ServerId.LOCAL_PREFIX}1")
        val pluginServer = ServerId("${ServerId.PLUGIN_PREFIX}weilox.navidrome@home")
        val localAlbum = Album(id = "loc_1", serverId = localServer, title = "Local", displayArtist = "Artist", coverArtId = "cov_loc")
        val localSong = Song(id = "ls_1", serverId = localServer, albumId = localAlbum.id, title = "T1", displayArtist = "Artist", path = track.absolutePath)
        val pluginAlbumA = Album(id = "plg_a", serverId = pluginServer, title = "Plugin A", displayArtist = "Artist")
        val pluginAlbumB = Album(id = "plg_b", serverId = pluginServer, title = "Plugin B", displayArtist = "Artist")
        val pluginAlbumPrefixCollision = Album(id = "plg_a0", serverId = pluginServer, title = "Plugin A0", displayArtist = "Artist")
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)

        var diskCacheProbeCalls = 0
        var bitmapDecodeCalls = 0
        val cache = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { diskCacheProbeCalls++; true },
            bitmapDecoder = { bitmapDecodeCalls++; fakeImageBitmap() },
            persistAsync = false,
        )

        // Before loadedFromDisk -> returns false with 0 disk/SimpleCache/decode side effects
        assertFalse(cache.peekHasCachedReadOnly(localAlbum, prefs))
        assertEquals(0, diskCacheProbeCalls)
        assertEquals(0, bitmapDecodeCalls)

        // Seed local sidecar (with song path) and two plugin albums
        cache.recordWarmArtwork(
            localAlbum, listOf(localSong), prefs,
            PluginAnimatedArtworkSpec(squareVideoUrl = sidecar.toURI().toString(), sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR),
            capturedBitmap = null,
        )
        cache.recordWarmArtwork(
            pluginAlbumA, emptyList(), prefs,
            PluginAnimatedArtworkSpec(tallVideoUrl = "https://cdn.example.com/a.mp4", sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER),
            capturedBitmap = null,
            pluginRevisionKey = "v1|sha1|100|true|true",
        )
        cache.recordWarmArtwork(
            pluginAlbumB, emptyList(), prefs,
            PluginAnimatedArtworkSpec(tallVideoUrl = "https://cdn.example.com/b.mp4", sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER),
            capturedBitmap = null,
            pluginRevisionKey = "v1|sha1|100|true|true",
        )

        val orderBefore = cache.snapshotEntryOrderForTest()
        assertEquals(3, orderBefore.size)

        // Read-only peek finds local sidecar (via prefix without songs) and plugin albums, rejects non-cached / prefix-collision / disabled prefs
        assertTrue(cache.peekHasCachedReadOnly(localAlbum, prefs))
        assertTrue(cache.peekHasCachedReadOnly(pluginAlbumA, prefs))
        assertTrue(cache.peekHasCachedReadOnly(pluginAlbumB, prefs))
        assertFalse(cache.peekHasCachedReadOnly(pluginAlbumPrefixCollision, prefs))
        assertFalse(cache.peekHasCachedReadOnly(pluginAlbumA, prefs.copy(enabled = false)))

        // Zero side effects: LRU access order, lastAccessMs, SimpleCache probe count, and decode count are completely unchanged
        assertEquals("peekHasCachedReadOnly must NOT mutate LinkedHashMap LRU order or lastAccessMs", orderBefore, cache.snapshotEntryOrderForTest())
        assertEquals("peekHasCachedReadOnly must NEVER invoke isVideoDiskCached / SimpleCache", 0, diskCacheProbeCalls)
        assertEquals("peekHasCachedReadOnly must NEVER decode posters", 0, bitmapDecodeCalls)

        // Stale plugin revision returns false read-only WITHOUT evicting or mutating entries
        val updatedPlugin = InstalledPlugin(
            pluginId = "weilox.navidrome@home",
            serverId = pluginServer,
            name = "Navidrome",
            version = "v2",
            contentSha256 = "sha2",
            updatedAtEpochMs = 200L,
            enabled = true,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsAnimatedArtwork = true),
        )
        cache.reconcileInstalledPlugins(listOf(updatedPlugin))
        val staleAlbum = Album(id = "plg_stale", serverId = pluginServer, title = "Stale", displayArtist = "Artist")
        cache.recordWarmArtwork(
            staleAlbum, emptyList(), prefs,
            PluginAnimatedArtworkSpec(tallVideoUrl = "https://cdn.example.com/stale.mp4", sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER),
            capturedBitmap = null,
            pluginRevisionKey = "v1|sha1|100|true|true",
        )
        val beforeStalePeek = cache.snapshotEntryOrderForTest()
        assertFalse(cache.peekHasCachedReadOnly(staleAlbum, prefs))
        assertEquals("Read-only peek must NOT evict mismatched revision entry", beforeStalePeek, cache.snapshotEntryOrderForTest())
        assertTrue("Local sidecar entry must survive plugin revision change", cache.peekHasCachedReadOnly(localAlbum, prefs))
    }

    @Test
    fun `posterCapturedAtFrameZero defaults false for legacy JSON, silently upgrades on true frame-0 capture, and blocks mid-playback overwrite`() {
        assertTrue(AnimatedArtworkWarmCache.shouldWriteWarmPoster(hasCapturedPoster = true, hasExistingPoster = false, isTrueFirstFrame = false))
        assertTrue(AnimatedArtworkWarmCache.shouldWriteWarmPoster(hasCapturedPoster = true, hasExistingPoster = false, isTrueFirstFrame = true))
        assertFalse(AnimatedArtworkWarmCache.shouldWriteWarmPoster(hasCapturedPoster = true, hasExistingPoster = true, isTrueFirstFrame = false))
        assertTrue(AnimatedArtworkWarmCache.shouldWriteWarmPoster(hasCapturedPoster = true, hasExistingPoster = true, isTrueFirstFrame = true))
        assertFalse(AnimatedArtworkWarmCache.shouldWriteWarmPoster(hasCapturedPoster = false, hasExistingPoster = false, isTrueFirstFrame = true))

        val cacheDir = tempFolder.newFolder("frame_zero_guard_root")
        val postersDir = File(cacheDir, AnimatedArtworkWarmCache.POSTERS_DIR_NAME).apply { mkdirs() }
        val albumDir = tempFolder.newFolder("FrameZeroAlbum")
        val sidecar = File(albumDir, "animated_cover.mp4").apply { writeBytes(ByteArray(16)) }
        val track = File(albumDir, "01.flac").apply { writeBytes(ByteArray(8)) }
        val serverId = ServerId("${ServerId.LOCAL_PREFIX}1")
        val album = Album(id = "alb_f0", serverId = serverId, title = "Lover", displayArtist = "Artist")
        val song = Song(id = "s_f0", serverId = serverId, albumId = album.id, title = "Track", displayArtist = "Artist", path = track.absolutePath)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val spec = PluginAnimatedArtworkSpec(
            tallVideoUrl = sidecar.toURI().toString(),
            mimeType = "video/mp4",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )

        // 1. Seed a legacy disk index WITHOUT the posterCapturedAtFrameZero JSON key
        val seedCache = AnimatedArtworkWarmCache(cacheRootDir = cacheDir, isVideoDiskCached = { true }, persistAsync = false)
        val legacyBytes = byteArrayOf(10, 20, 30)
        val legacyPoster = fakeImageBitmap()
        seedCache.recordWarmPosterForTest(album, listOf(song), prefs, spec, legacyPoster, legacyBytes, isTrueFirstFrame = false)
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val posterFile = File(postersDir, "${sha256Hex16(key)}.jpg")
        val indexFile = File(cacheDir, AnimatedArtworkWarmCache.INDEX_FILE_NAME)
        assertFalse("Default false flag should be omitted by encodeDefaults=false", indexFile.readText().contains("posterCapturedAtFrameZero"))
        assertTrue(posterFile.readBytes().contentEquals(legacyBytes))

        // 2. Cold-reload legacy cache -> posterCapturedAtFrameZero defaults cleanly to false
        val reloadedLegacy = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { true },
            bitmapDecoder = { legacyPoster },
            persistAsync = false,
        )
        val legacyHit = reloadedLegacy.lookupCachedSync(album, listOf(song), prefs, includePoster = true)
        assertNotNull(legacyHit)
        assertFalse(legacyHit!!.posterCapturedAtFrameZero)
        assertTrue(legacyHit.posterBitmap === legacyPoster)

        // 3. Another non-frame-0 capture must NOT overwrite the existing poster
        val midPausedPoster = fakeImageBitmap()
        val midPausedBytes = byteArrayOf(99, 98, 97)
        reloadedLegacy.recordWarmPosterForTest(album, listOf(song), prefs, spec, midPausedPoster, midPausedBytes, isTrueFirstFrame = false)
        val afterMidCapture = reloadedLegacy.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
        assertNotNull(afterMidCapture)
        assertFalse(afterMidCapture!!.posterCapturedAtFrameZero)
        assertTrue("Non-frame-0 capture must not overwrite existing RAM poster", afterMidCapture.posterBitmap === legacyPoster)
        assertTrue("Non-frame-0 capture must not overwrite existing disk poster", posterFile.readBytes().contentEquals(legacyBytes))

        // 4. Subsequent true frame-0 capture silently upgrades RAM, disk poster, and posterCapturedAtFrameZero = true
        val trueFrameZeroPoster = fakeImageBitmap()
        val trueFrameZeroBytes = byteArrayOf(1, 2, 3, 4)
        reloadedLegacy.recordWarmPosterForTest(album, listOf(song), prefs, spec, trueFrameZeroPoster, trueFrameZeroBytes, isTrueFirstFrame = true)
        val upgradedHit = reloadedLegacy.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
        assertNotNull(upgradedHit)
        assertTrue(upgradedHit!!.posterCapturedAtFrameZero)
        assertTrue(upgradedHit.posterBitmap === trueFrameZeroPoster)
        assertTrue(posterFile.readBytes().contentEquals(trueFrameZeroBytes))
        assertTrue(indexFile.readText().contains("\"posterCapturedAtFrameZero\":true"))

        // 5. Verified frame-0 poster survives mid-playback paused capture AND metadata-only updates without downgrade
        reloadedLegacy.recordWarmPosterForTest(album, listOf(song), prefs, spec, midPausedPoster, midPausedBytes, isTrueFirstFrame = false)
        reloadedLegacy.recordWarmArtwork(album, listOf(song), prefs, spec, capturedBitmap = null, videoAspectRatio = 0.75f, isTrueFirstFrame = false)
        val protectedHit = reloadedLegacy.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
        assertNotNull(protectedHit)
        assertTrue("Verified frame-0 flag must never downgrade on mid-playback capture", protectedHit!!.posterCapturedAtFrameZero)
        assertTrue("Verified frame-0 RAM poster must never be overwritten", protectedHit.posterBitmap === trueFrameZeroPoster)
        assertTrue("Verified frame-0 disk poster must never be overwritten", posterFile.readBytes().contentEquals(trueFrameZeroBytes))
        assertEquals(0.75f, protectedHit.videoAspectRatio!!, 1e-5f)

        // 6. Cold-reload verifies posterCapturedAtFrameZero == true persisted to disk index
        val reloadedVerified = AnimatedArtworkWarmCache(
            cacheRootDir = cacheDir,
            isVideoDiskCached = { true },
            bitmapDecoder = { trueFrameZeroPoster },
            persistAsync = false,
        )
        val persistedHit = reloadedVerified.lookupCachedSync(album, listOf(song), prefs, includePoster = true)
        assertNotNull(persistedHit)
        assertTrue(persistedHit!!.posterCapturedAtFrameZero)
        assertTrue(persistedHit.posterBitmap === trueFrameZeroPoster)
    }
}
