package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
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
import com.amplayer.navidrome.core.source.PluginSearchType
import java.io.File
import java.nio.file.Files
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginArtistInfoAndReleaseTypesContractTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_artist_info_test").toFile()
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
    fun `getArtistInfo hook and AlbumItem releaseTypes round-trip cleanly in QuickJS sandbox`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ArtistInfoAndTypesDemo",
              version: "1.0.0",
              supportedSearchType: ["music", "album", "artist"],
              async search(query, page, type) {
                if (type === "album") {
                  return {
                    isEnd: true,
                    data: [
                      {
                        id: "al_live",
                        title: "Live at Red Rocks",
                        artist: "Aurora Synth",
                        artistId: "ar_1",
                        releaseTypes: [" Album ", "LIVE", "album", "  "]
                      },
                      {
                        id: "al_ep",
                        title: "Night EP",
                        artist: "Aurora Synth",
                        artistId: "ar_1",
                        releaseTypes: ["EP"]
                      },
                      {
                        id: "al_plain",
                        title: "Untagged Album",
                        artist: "Aurora Synth",
                        artistId: "ar_1"
                      }
                    ]
                  };
                }
                return { isEnd: true, data: [] };
              },
              async getArtistWorks(artist, page, type) {
                if (type === "album") {
                  return {
                    isEnd: true,
                    data: [
                      {
                        id: "al_remix",
                        title: "Remixed",
                        artist: artist.name,
                        artistId: artist.id,
                        releaseTypes: ["Album", "Remix"]
                      }
                    ]
                  };
                }
                return { isEnd: true, data: [] };
              },
              async getAlbumInfo(album, page) {
                return {
                  isEnd: true,
                  albumItem: { id: album.id, title: album.title },
                  musicList: []
                };
              },
              async getArtistInfo(artist) {
                if (artist.id === "ar_full") {
                  return {
                    biography: "<p>Pioneer &amp; innovator from " + (artist.originCity || "Paris") + ".</p><a href=\"https://last.fm/music/x\">Read more on Last.fm</a>",
                    similarArtists: [
                      { id: "ar_sim_1", name: "Justice", avatar: "//img.example.com/j.jpg", albumNum: 4 },
                      { id: "ar_sim_1", name: "Justice Dup", albumNum: 4 },
                      { id: "ar_sim_2", name: "Air", albumNum: 7 }
                    ],
                    musicBrainzId: " 056e4f3e-d505-4dad-8ec1-d04f521cbb56 ",
                    externalUrl: "https://music.example.com/artist/ar_full"
                  };
                }
                if (artist.id === "ar_aliases") {
                  return {
                    bio: "Short bio &quot;alias&quot;",
                    lastFmUrl: "https://www.last.fm/music/AliasArtist"
                  };
                }
                if (artist.id === "ar_unsafe_url") {
                  return {
                    biography: "Safe text only",
                    externalUrl: "javascript:alert(1)"
                  };
                }
                return null;
              }
            };
        """.trimIndent()

        assertEquals(49, PluginHookRegistry.ALL_HOOKS.size)
        assertTrue(PluginHookRegistry.GET_ARTIST_INFO in PluginHookRegistry.ALL_HOOKS)

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue("Expected verifier pass, errors=${report.errors}", report.passed)
        assertTrue("Expected artistInfo capability", "artistInfo" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsArtistInfo)
        assertFalse(preview.capabilities.supportsArtistAppearsOn)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        // 1. AlbumItem.releaseTypes via search & getArtistWorks & fallback preservation in getAlbumInfo
        val searchAlbums = manager.search(installed.serverId, "aurora", PluginSearchType.ALBUM, 1).getOrThrow().albums
        assertEquals(3, searchAlbums.size)
        assertEquals(listOf("album", "live"), searchAlbums[0].releaseTypes)
        assertEquals(listOf("ep"), searchAlbums[1].releaseTypes)
        assertEquals(persistentListOf<String>(), searchAlbums[2].releaseTypes)

        // When getAlbumInfo omits releaseTypes in albumItem, fallback album.releaseTypes is preserved
        val albumDetail = manager.getAlbumDetail(installed.serverId, searchAlbums[0], page = 1).getOrThrow()
        assertEquals(listOf("album", "live"), albumDetail.album.releaseTypes)

        val baseArtist = Artist(
            id = "ar_full",
            serverId = installed.serverId,
            name = "Daft Punk",
            sourcePayloadJson = """{"id":"ar_full","name":"Daft Punk","originCity":"Versailles"}""",
        )
        val worksAlbums = manager.getArtistAlbums(installed.serverId, baseArtist, page = 1).getOrThrow().items
        assertEquals(listOf("album", "remix"), worksAlbums.single().releaseTypes)

        // 2. Full getArtistInfo with sourcePayloadJson restoration, bio sanitization, deduped similarArtists
        val fullInfo = manager.getArtistInfo(installed.serverId, baseArtist).getOrThrow()
        assertNotNull(fullInfo)
        fullInfo!!
        assertEquals("Pioneer & innovator from Versailles.", fullInfo.biography)
        assertEquals(listOf("ar_sim_1", "ar_sim_2"), fullInfo.similarArtists.map(Artist::id))
        assertEquals("https://img.example.com/j.jpg", fullInfo.similarArtists[0].artistImageUrl)
        assertEquals(4, fullInfo.similarArtists[0].albumCount)
        assertEquals("056e4f3e-d505-4dad-8ec1-d04f521cbb56", fullInfo.musicBrainzId)
        assertEquals("https://music.example.com/artist/ar_full", fullInfo.externalUrl)

        // 3. Alias fields bio + lastFmUrl
        val aliasInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_aliases", serverId = installed.serverId, name = "Alias"),
        ).getOrThrow()
        assertNotNull(aliasInfo)
        assertEquals("Short bio \"alias\"", aliasInfo?.biography)
        assertEquals("https://www.last.fm/music/AliasArtist", aliasInfo?.externalUrl)
        assertTrue(aliasInfo?.similarArtists.orEmpty().isEmpty())

        // 4. Unsafe externalUrl scheme rejected while valid biography preserved
        val unsafeInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_unsafe_url", serverId = installed.serverId, name = "Unsafe"),
        ).getOrThrow()
        assertEquals("Safe text only", unsafeInfo?.biography)
        assertNull(unsafeInfo?.externalUrl)

        // 5. Null return from hook yields Result.success(null)
        val nullInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_unknown", serverId = installed.serverId, name = "Unknown"),
        ).getOrThrow()
        assertNull(nullInfo)
    }

    @Test
    fun `plugin without getArtistInfo reports supportsArtistInfo false and returns success null`() = runBlocking {
        val script = """
            module.exports = {
              platform: "NoArtistInfoDemo",
              version: "1.0.0",
              async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue(report.passed)
        assertFalse("artistInfo" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertFalse(preview.capabilities.supportsArtistInfo)
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        val infoResult = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_1", serverId = installed.serverId, name = "Artist"),
        )
        assertTrue(infoResult.isSuccess)
        assertNull(infoResult.getOrThrow())
    }

    @Test
    fun `getArtistWorks artistItem and getArtistInfo avatar hydrate plugin artist photo`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ArtistPhotoHydrationDemo",
              version: "1.0.0",
              supportedSearchType: ["music", "album", "artist"],
              async search() { return { isEnd: true, data: [] }; },
              async getArtistWorks(artist, page, type) {
                if (artist.id === "ar_hydrate" && type === "album") {
                  return {
                    isEnd: true,
                    artistItem: {
                      id: "ar_hydrate",
                      name: "Oasis",
                      avatar: "//cdn.example.com/oasis_portrait.jpg",
                      albumNum: 12,
                      briefTag: "britpop"
                    },
                    data: [
                      { id: "al_latest", title: "Live 2026", artist: "Oasis", artistId: "ar_hydrate", artwork: "https://cdn.example.com/album.jpg", year: 2026 }
                    ]
                  };
                }
                if (artist.id === "ar_preserve_seed" && type === "album") {
                  return {
                    isEnd: true,
                    artist: { id: "ar_preserve_seed", name: "Adele", albumNum: 4 },
                    data: []
                  };
                }
                return { isEnd: true, data: [] };
              },
              async getArtistInfo(artist) {
                if (artist.id === "ar_top_avatar") {
                  return {
                    avatar: "",
                    artwork: "//cdn.example.com/top_artwork.jpg"
                  };
                }
                if (artist.id === "ar_nested_item") {
                  return {
                    biography: "Nested artist bio",
                    artistItem: { id: "ar_nested_item", name: "Nested", picUrl: "https://cdn.example.com/nested_pic.jpg" }
                  };
                }
                if (artist.id === "ar_nested_artist") {
                  return {
                    artist: { id: "ar_nested_artist", name: "Alias", avatar: "https://cdn.example.com/alias_avatar.jpg" }
                  };
                }
                return null;
              }
            };
        """.trimIndent()

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        // 1. Bare ArtistRef seed gets hydrated from getArtistWorks(album).artistItem
        val bareSeed = Artist(id = "ar_hydrate", serverId = installed.serverId, name = "Oasis")
        val detail = manager.getArtistDetail(installed.serverId, bareSeed, page = 1).getOrThrow()
        assertEquals("https://cdn.example.com/oasis_portrait.jpg", detail.artist.coverArtId)
        assertEquals("https://cdn.example.com/oasis_portrait.jpg", detail.artist.artistImageUrl)
        assertEquals(12, detail.artist.albumCount)
        assertTrue(detail.artist.sourcePayloadJson.orEmpty().contains("britpop"))
        assertEquals(listOf("al_latest"), detail.albums.items.map(Album::id))

        // 2. Existing seed avatar is preserved when artistItem/artist omits avatar
        val seedWithPhoto = Artist(
            id = "ar_preserve_seed",
            serverId = installed.serverId,
            name = "Adele",
            coverArtId = "https://cdn.example.com/existing_adele.jpg",
            artistImageUrl = "https://cdn.example.com/existing_adele.jpg",
        )
        val preservedDetail = manager.getArtistDetail(installed.serverId, seedWithPhoto, page = 1).getOrThrow()
        assertEquals("https://cdn.example.com/existing_adele.jpg", preservedDetail.artist.coverArtId)
        assertEquals("https://cdn.example.com/existing_adele.jpg", preservedDetail.artist.artistImageUrl)
        assertEquals(4, preservedDetail.artist.albumCount)

        // 3. getArtistInfo with avatar-only (empty avatar falls through to // artwork) is non-null & normalized
        val topAvatarInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_top_avatar", serverId = installed.serverId, name = "Top"),
        ).getOrThrow()
        assertNotNull(topAvatarInfo)
        assertEquals("https://cdn.example.com/top_artwork.jpg", topAvatarInfo?.avatarUrl)

        // 4. getArtistInfo falls back to nested artistItem.picUrl and artist.avatar
        val nestedItemInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_nested_item", serverId = installed.serverId, name = "Nested"),
        ).getOrThrow()
        assertEquals("Nested artist bio", nestedItemInfo?.biography)
        assertEquals("https://cdn.example.com/nested_pic.jpg", nestedItemInfo?.avatarUrl)

        val nestedArtistInfo = manager.getArtistInfo(
            installed.serverId,
            Artist(id = "ar_nested_artist", serverId = installed.serverId, name = "Alias"),
        ).getOrThrow()
        assertNotNull(nestedArtistInfo)
        assertEquals("https://cdn.example.com/alias_avatar.jpg", nestedArtistInfo?.avatarUrl)
    }
}
