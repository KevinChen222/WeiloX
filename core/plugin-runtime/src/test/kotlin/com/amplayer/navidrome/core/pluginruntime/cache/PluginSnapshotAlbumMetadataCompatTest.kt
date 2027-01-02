package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginSnapshotAlbumMetadataCompatTest {

    private lateinit var tempDir: File
    private val nowMs = AtomicLong(1_772_000_000_000L)
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_snapshot_album_compat").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `SnapshotAlbumDto round-trips rich metadata including tri-state explicit via disk snapshot store`() {
        val serverId = ServerId.forPlugin("online_stream_demo")
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_99"))
        val store = PluginSnapshotCacheStore(
            rootDir = File(tempDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
            zoneIdProvider = { ZoneId.of("UTC") },
        )

        val explicitAlbum = Album(
            id = "al_exp",
            serverId = serverId,
            title = "Glass Horizon",
            displayArtist = "Aurora Synth",
            year = 2026,
            originalReleaseDate = "2026-03-15",
            genres = persistentListOf("Electronic", "Ambient"),
            songCount = 4,
            durationSec = 870,
            isCompilation = false,
            copyright = "℗ 2026 Aurora Synth\n© 2026 Horizon Sound",
            recordLabel = "Aurora Synth Recordings",
            catalogNumber = "ASR-001",
            releaseVersion = "Deluxe Edition",
            releaseTypes = persistentListOf("album"),
            description = "Paragraph one.\n\nParagraph two.",
            isExplicit = true,
        )
        val cleanAlbum = explicitAlbum.copy(
            id = "al_clean",
            title = "Clean Edition",
            isCompilation = true,
            isExplicit = false,
        )
        val unknownAlbum = explicitAlbum.copy(
            id = "al_unknown",
            title = "Unknown Rating",
            isExplicit = null,
            description = null,
        )

        store.saveSavedAlbums(
            serverId = serverId,
            authState = auth,
            page = PluginCatalogPage(items = persistentListOf(explicitAlbum, cleanAlbum, unknownAlbum), page = 1, isEnd = true),
        )
        store.saveHomeFeed(
            serverId = serverId,
            authState = auth,
            feed = PluginHomeShelfFeed(
                sections = persistentListOf(
                    PluginHomeShelfSection(
                        id = "featured",
                        title = "Featured",
                        items = persistentListOf(
                            PluginShelfItem.AlbumItem(album = explicitAlbum, isExplicit = false),
                        ),
                    ),
                ),
            ),
        )

        val reloadedStore = PluginSnapshotCacheStore(
            rootDir = File(tempDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
            zoneIdProvider = { ZoneId.of("UTC") },
        )
        val loadedAlbums = reloadedStore.loadSavedAlbums(serverId, auth)?.value?.items
        assertNotNull(loadedAlbums)
        assertEquals(3, loadedAlbums!!.size)

        val first = loadedAlbums[0]
        assertEquals("Paragraph one.\n\nParagraph two.", first.description)
        assertEquals(true, first.isExplicit)
        assertEquals(listOf("Electronic", "Ambient"), first.genres)
        assertEquals("℗ 2026 Aurora Synth\n© 2026 Horizon Sound", first.copyright)
        assertEquals("Aurora Synth Recordings", first.recordLabel)
        assertEquals("ASR-001", first.catalogNumber)
        assertEquals("Deluxe Edition", first.releaseVersion)
        assertFalse(first.isCompilation)
        assertEquals(870, first.durationSec)

        assertEquals(false, loadedAlbums[1].isExplicit)
        assertTrue(loadedAlbums[1].isCompilation)
        assertNull(loadedAlbums[2].isExplicit)
        assertNull(loadedAlbums[2].description)

        val loadedHome = reloadedStore.loadHomeFeed(serverId, auth)?.value
        val shelfAlbum = loadedHome!!.sections.single().items.single() as PluginShelfItem.AlbumItem
        assertTrue("Shelf item derives explicit from first-class album.isExplicit", shelfAlbum.isExplicit)
    }

    @Test
    fun `legacy SnapshotAlbumDto JSON without new metadata keys deserializes cleanly with defaults`() {
        val legacyJson = """
            {
              "id": "legacy_al_1",
              "title": "Legacy Album",
              "displayArtist": "Classic Artist",
              "year": 2020,
              "songCount": 10,
              "isStarred": true,
              "releaseTypes": ["album"]
            }
        """.trimIndent()

        val dto = json.decodeFromString(SnapshotAlbumDto.serializer(), legacyJson)
        val domain = dto.toDomain(ServerId.forPlugin("legacy_plugin"))
        assertNotNull(domain)
        assertEquals("legacy_al_1", domain!!.id)
        assertEquals("Legacy Album", domain.title)
        assertEquals(listOf("album"), domain.releaseTypes)
        assertNull(domain.description)
        assertNull(domain.isExplicit)
        assertTrue(domain.genres.isEmpty())
        assertNull(domain.copyright)
        assertNull(domain.recordLabel)
        assertNull(domain.catalogNumber)
        assertNull(domain.releaseVersion)
        assertFalse(domain.isCompilation)
        assertEquals(0, domain.durationSec)
    }
}
