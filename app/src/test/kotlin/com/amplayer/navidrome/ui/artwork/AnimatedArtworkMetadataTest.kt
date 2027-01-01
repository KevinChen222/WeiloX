package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimatedArtworkMetadataTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val square = "https://cdn.example.com/square.mp4"
    private val tall = "https://cdn.example.com/portrait.m3u8"

    @Test
    fun `portrait stages select url_tall and infer its MIME type while retaining the square stream`() {
        val spec = requireNotNull(AnimatedArtworkResolver.parseExternalMetadataResponse("""{"url":"$square","url_tall":"$tall"}"""))
        assertEquals(tall, spec.preferredVideoUrl(preferTall = true))
        assertEquals(square, spec.preferredVideoUrl(preferTall = false))
        assertEquals("application/x-mpegURL", spec.mimeType)
    }

    @Test
    fun `external aliases use the first valid URL and reject unsafe schemes`() {
        val spec = requireNotNull(AnimatedArtworkResolver.parseExternalMetadataResponse(
            """{"square_url":"$square","url":"$tall","url_tall":"file:///invalid","tall_url":" $tall "}""",
        ))
        assertEquals(square, spec.squareVideoUrl)
        assertEquals(tall, spec.tallVideoUrl)
        val canonical = requireNotNull(AnimatedArtworkResolver.parseExternalMetadataResponse(
            """{"squareVideoUrl":"$square","square_url":"$tall","tallVideoUrl":"$tall","url_tall":"$square"}""",
        ))
        assertEquals(square, canonical.squareVideoUrl)
        assertEquals(tall, canonical.tallVideoUrl)
        assertNull(AnimatedArtworkResolver.parseExternalMetadataResponse("""{"square_url":"file:///invalid","url_tall":"data:video/mp4"}"""))
    }

    @Test
    fun `live and cached video sizes take priority over the square-only fallback`() {
        val squareOnly = requireNotNull(AnimatedArtworkResolver.parseExternalMetadataResponse("""{"url":"$square"}"""))
        assertEquals(1f, resolveStageVideoAspectRatio(squareOnly, null, null))
        val explicit = squareOnly.copy(aspectRatio = 0.8f)
        assertEquals(0.8f, resolveStageVideoAspectRatio(explicit, null, null))
        assertEquals(0.75f, resolveStageVideoAspectRatio(explicit, null, 0.75f))
        assertEquals(0.72f, resolveStageVideoAspectRatio(explicit, 0.72f, 0.75f))
        assertNull(resolveStageVideoAspectRatio(squareOnly.copy(tallVideoUrl = tall), null, null))
        assertNull(resolveStageVideoAspectRatio(squareOnly.copy(squareVideoUrl = "content://artwork/clip"), null, null))
    }

    @Test
    fun `a legacy index keeps portrait streams and local sidecars`() {
        val remote = Album(id = "remote", serverId = ServerId("plugin:demo@home"), title = "Album", displayArtist = "Artist")
        val local = remote.copy(id = "local", serverId = ServerId("${ServerId.LOCAL_PREFIX}1"))
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        fun key(album: Album) = AnimatedArtworkWarmCache.buildCacheKey(album, emptyList(), prefs)
        val dir = tempFolder.newFolder()
        val sidecar = "content://artwork/local.mp4"
        File(dir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(
            """{"version":1,"entries":[
                {"key":"${key(remote)}","spec":{"squareVideoUrl":"$square","tallVideoUrl":"$tall"}},
                {"key":"${key(local)}","spec":{"squareVideoUrl":"$sidecar","sourceKind":"LOCAL_SIDECAR"}}
            ]}""",
        )
        val cache = AnimatedArtworkWarmCache(dir, isVideoDiskCached = { true }, persistAsync = false)
        assertEquals(tall, cache.lookupCachedSync(remote, emptyList(), prefs)?.spec?.preferredVideoUrl(true))
        assertEquals(sidecar, cache.lookupCachedSync(local, emptyList(), prefs)?.spec?.preferredVideoUrl(true))
    }

    @Test
    fun `a legacy square-only external hit is resolved again but a newly confirmed square stream stays cached`() = runTest {
        val album = Album(id = "album", serverId = ServerId("plugin:demo@home"), title = "Album", displayArtist = "Artist")
        val prefs = AnimatedArtworkPrefsSnapshot(
            enabled = true, externalSourceEnabled = true, externalEndpointUrl = "https://art.example.com/search",
        )
        val key = AnimatedArtworkWarmCache.buildCacheKey(album, emptyList(), prefs)
        val dir = tempFolder.newFolder()
        File(dir, AnimatedArtworkWarmCache.INDEX_FILE_NAME).writeText(
            """{"entries":[{"key":"$key","spec":{"squareVideoUrl":"$square","sourceKind":"PLUGIN_EXTERNAL"}}]}""",
        )
        fun openCache() = AnimatedArtworkWarmCache(dir, isVideoDiskCached = { true }, persistAsync = false)
        val cache = openCache()
        val resolver = AnimatedArtworkResolver(
            sourceRegistryProvider = { null },
            externalHttpFetcher = { """{"url":"$square","url_tall":"$tall"}""" },
            warmCache = cache,
        )
        val spec = resolver.resolve(album, emptyList(), prefs, isWifiConnected = true)
        assertEquals(tall, spec?.preferredVideoUrl(preferTall = true))

        val squareOnly = requireNotNull(AnimatedArtworkResolver.parseExternalMetadataResponse("""{"url":"$square"}"""))
        cache.recordWarmArtwork(album, emptyList(), prefs, squareOnly, capturedBitmap = null)
        assertEquals(square, openCache().lookupCachedSync(album, emptyList(), prefs)?.spec?.preferredVideoUrl(preferTall = true))
    }
}
