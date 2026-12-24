package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.PluginArtistFollowCapability
import com.amplayer.navidrome.core.source.PluginArtistPaginationMode
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginArtistSectionsContractTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_artist_sections_test").toFile()
        val cipher = AesGcmJvmPluginSecretCipher()
        val fileStore = PluginEncryptedFileStore(tempDir, cipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val varsStore = PluginUserVariablesStore(fileStore)
        val httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(engine)
        val lxAdapter = LxEnhancerAdapter(engine)
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
        )
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
        )
    }

    @After
    fun tearDown() {
        engine.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `extended getArtistInfo getArtistSections and getArtistSectionItems parse cleanly and skip malformed fields`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ArtistSectionsFullDemo",
              version: "1.0.0",
              supportedSearchType: ["music", "album", "artist"],
              async getArtistInfo(artist) {
                return {
                  biography: "<p>Full profile bio</p>",
                  portraitUrl: "//img.example.com/portrait.jpg",
                  heroImages: [
                    {
                      url: "//img.example.com/hero-wide.jpg",
                      width: 1600,
                      height: 900,
                      focalPoint: { x: 0.5, y: 0.25 },
                      safeBox: { left: 0.1, top: 0.1, right: 0.9, bottom: 0.8 }
                    },
                    {
                      url: "https://img.example.com/hero-bad-box.jpg",
                      focalPoint: { x: 2.5, y: -1 },
                      safeBox: { left: 0.9, top: 0.1, right: 0.2, bottom: 0.8 }
                    },
                    { url: "javascript:alert(1)" }
                  ],
                  aliases: ["Alias One", "Alias One", "  "],
                  region: "JP",
                  genres: ["Rock", "J-Rock"],
                  origin: "Tokyo",
                  birthDate: "2022-04-29",
                  latestRelease: { id: "al_latest", title: "Latest Single", artist: artist.name, date: "2026-03-15", worksNum: 2 },
                  featuredRelease: { id: "al_feat", title: "Essential Live", artist: artist.name, date: "2025-11", worksNum: 12 },
                  topSongs: [
                    { id: "s1", title: "Track One", artist: artist.name, date: "2026-03-15" },
                    { id: "s2", title: "Track Two", artist: artist.name, year: 2025 }
                  ],
                  actions: {
                    canPlay: true,
                    canShare: true,
                    followCapability: "readOnly",
                    isFollowed: true,
                    requiresAuthToFollow: false
                  }
                };
              },
              async getArtistSections(artist) {
                if (artist.id === "ar_empty") {
                  return {
                    sections: [
                      { id: "empty_done", kind: "editorial", title: "Empty Done", itemType: "playlist", items: [], isEnd: true }
                    ]
                  };
                }
                return {
                  latestRelease: { id: "al_sec_latest", title: "Section Latest", artist: artist.name, date: "2026-04-01" },
                  heroImages: ["https://img.example.com/sec-hero.jpg"],
                  sections: [
                    {
                      id: "top",
                      kind: "topSongs",
                      title: "Top Songs",
                      itemType: "song",
                      items: [
                        { id: "s1", title: "Hit 1", artist: artist.name, date: "2026-03" },
                        { id: "s2", title: "Hit 2", artist: artist.name }
                      ],
                      nextCursor: "cur_2"
                    },
                    {
                      id: "unknown_kind_items",
                      kind: "custom",
                      title: "Unsupported Type",
                      itemType: "video_clip_v99",
                      items: [{ id: "v1", title: "Clip" }],
                      isEnd: true
                    },
                    {
                      id: "picks",
                      kind: "editorial",
                      title: "Artist Picks",
                      itemType: "playlist",
                      items: [
                        { id: "p1", title: "Curated Mix", artist: "Editorial" },
                        { id: "bad_item", title: "Bad", itemType: "unknown_item_kind" }
                      ],
                      isEnd: true
                    },
                    {
                      id: "paged_albums",
                      kind: "albums",
                      title: "Albums",
                      itemType: "album",
                      items: [{ id: "al1", title: "First LP", artist: artist.name, date: "2026-03-15" }],
                      hasMore: true,
                      paginationMode: "page",
                      nextPage: 2
                    }
                  ]
                };
              },
              async getArtistSectionItems(artist, sectionId, pageOrCursor) {
                if (sectionId === "top" && pageOrCursor === "cur_2") {
                  return {
                    itemType: "song",
                    items: [{ id: "s3", title: "Hit 3", artist: artist.name }],
                    nextCursor: "cur_2",
                    isEnd: false
                  };
                }
                if (sectionId === "paged_albums" && pageOrCursor === 2) {
                  return {
                    itemType: "album",
                    items: [{ id: "al2", title: "Second LP", artist: artist.name, releaseDate: "2025-09" }],
                    isEnd: true
                  };
                }
                return { items: [], isEnd: true };
              }
            };
        """.trimIndent()

        assertTrue(PluginHookRegistry.GET_ARTIST_SECTIONS in PluginHookRegistry.ALL_HOOKS)
        assertTrue(PluginHookRegistry.GET_ARTIST_SECTION_ITEMS in PluginHookRegistry.ALL_HOOKS)

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue("Expected verifier pass: ${report.errors}", report.passed)
        assertTrue("artistSections" in report.enabledCapabilities)
        assertTrue("artistSectionItems" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsArtistSections)
        assertTrue(preview.capabilities.supportsArtistSectionItems)
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        val artist = Artist(id = "ar_1", serverId = installed.serverId, name = "MyGO!!!!!")

        // 1. Extended getArtistInfo
        val info = requireNotNull(manager.getArtistInfo(installed.serverId, artist).getOrThrow())
        assertEquals("https://img.example.com/portrait.jpg", info.avatarUrl)
        assertEquals(2, info.heroImages.size)
        assertEquals("https://img.example.com/hero-wide.jpg", info.heroImages[0].url)
        assertEquals(0.5f, info.heroImages[0].focalPoint?.x)
        assertEquals(0.25f, info.heroImages[0].focalPoint?.y)
        assertEquals(0.1f, info.heroImages[0].safeBox?.left)
        // Malformed focalPoint/safeBox on second hero image are dropped safely without throwing.
        assertNull(info.heroImages[1].focalPoint)
        assertNull(info.heroImages[1].safeBox)
        assertEquals(listOf("Alias One"), info.aliases)
        assertEquals("JP", info.region)
        assertEquals(listOf("Rock", "J-Rock"), info.genres)
        assertEquals("Tokyo", info.origin)
        assertEquals("2022-04-29", info.birthDate)
        assertEquals("2026-03-15", info.latestRelease?.originalReleaseDate)
        assertEquals("2025-11", info.featuredRelease?.originalReleaseDate)
        assertEquals(2, info.topSongs.size)
        assertEquals("2026-03-15", info.topSongs[0].originalReleaseDate)
        assertEquals(PluginArtistFollowCapability.READ_ONLY, info.actions?.followCapability)
        assertEquals(true, info.actions?.isFollowed)

        // 2. getArtistSections skips unknown itemType & invalid child itemType cleanly
        val sectionsResult = requireNotNull(manager.getArtistSections(installed.serverId, artist).getOrThrow())
        assertEquals("al_sec_latest", sectionsResult.latestRelease?.id)
        assertEquals("2026-04-01", sectionsResult.latestRelease?.originalReleaseDate)
        assertEquals(1, sectionsResult.heroImages.size)
        assertEquals(listOf("top", "picks", "paged_albums"), sectionsResult.sections.map { it.id })

        val topSec = sectionsResult.sections[0]
        assertEquals(PluginArtistSectionKind.TOP_SONGS, topSec.kind)
        assertEquals(PluginArtistPaginationMode.CURSOR, topSec.paginationMode)
        assertEquals("cur_2", topSec.nextCursor)
        assertFalse(topSec.isEnd)

        val picksSec = sectionsResult.sections[1]
        assertEquals(PluginArtistSectionKind.EDITORIAL, picksSec.kind)
        assertEquals(1, picksSec.items.size)
        assertTrue(picksSec.items[0] is PluginShelfItem.PlaylistItem)

        val albumsSec = sectionsResult.sections[2]
        assertEquals(PluginArtistPaginationMode.PAGE, albumsSec.paginationMode)
        assertEquals(2, albumsSec.nextPage)
        assertEquals("2026-03-15", (albumsSec.items[0] as PluginShelfItem.AlbumItem).album.originalReleaseDate)

        // 3. Empty terminal sections collapse -> result.sections is empty
        val emptyArtist = Artist(id = "ar_empty", serverId = installed.serverId, name = "Empty Artist")
        val emptyRes = requireNotNull(manager.getArtistSections(installed.serverId, emptyArtist).getOrThrow())
        assertTrue(emptyRes.sections.isEmpty())

        // 4. getArtistSectionItems works with both cursor and numeric page
        val cursorPage = manager.getArtistSectionItems(
            serverId = installed.serverId,
            artist = artist,
            sectionId = "top",
            itemType = PluginItemType.SONG,
            cursor = "cur_2",
        ).getOrThrow()
        assertEquals(1, cursorPage.items.size)
        assertEquals("s3", (cursorPage.items[0] as PluginShelfItem.SongItem).song.id)
        assertEquals("cur_2", cursorPage.nextCursor)

        val numericPage = manager.getArtistSectionItems(
            serverId = installed.serverId,
            artist = artist,
            sectionId = "paged_albums",
            itemType = PluginItemType.ALBUM,
            page = 2,
        ).getOrThrow()
        assertEquals(1, numericPage.items.size)
        assertEquals("2025-09", (numericPage.items[0] as PluginShelfItem.AlbumItem).album.originalReleaseDate)
        assertTrue(numericPage.isEnd)
    }

    @Test
    fun `legacy plugin without artist section hooks keeps full backwards compatibility`() = runBlocking {
        val legacyScript = """
            module.exports = {
              platform: "LegacyArtistOnly",
              version: "1.0.0",
              supportedSearchType: ["music", "album"],
              async getArtistWorks(artist, page, type) {
                if (type === "album") {
                  return { isEnd: true, data: [{ id: "al_legacy", title: "Legacy LP", artist: artist.name, date: "2024-06" }] };
                }
                return { isEnd: true, data: [{ id: "s_legacy", title: "Legacy Song", artist: artist.name }] };
              }
            };
        """.trimIndent()

        val preview = manager.previewPluginFromSource(legacyScript).getOrThrow()
        assertFalse(preview.capabilities.supportsArtistInfo)
        assertFalse(preview.capabilities.supportsArtistSections)
        assertFalse(preview.capabilities.supportsArtistSectionItems)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val artist = Artist(id = "ar_leg", serverId = installed.serverId, name = "Legacy")

        assertNull(manager.getArtistInfo(installed.serverId, artist).getOrThrow())
        assertNull(manager.getArtistSections(installed.serverId, artist).getOrThrow())
        val emptyPage = manager.getArtistSectionItems(installed.serverId, artist, "top").getOrThrow()
        assertTrue(emptyPage.items.isEmpty())
        assertTrue(emptyPage.isEnd)

        val albums = manager.getArtistAlbums(installed.serverId, artist, page = 1).getOrThrow().items
        assertEquals("2024-06", albums.single().originalReleaseDate)
    }
}
