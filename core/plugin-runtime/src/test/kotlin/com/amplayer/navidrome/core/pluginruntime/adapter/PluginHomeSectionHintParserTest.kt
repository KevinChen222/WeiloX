package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import com.amplayer.navidrome.core.source.PluginShelfItem
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginHomeSectionHintParserTest {

    private lateinit var tempDir: File
    private val nowMs = AtomicLong(1_765_000_000_000L)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_home_hint_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `parses displayStyle attribution hasMore seeAllTargetId and explicit flags defensively`() {
        val obj = Json.parseToJsonElement(
            """
            {
              "id": "similar_voicenotes",
              "title": "More Like Voicenotes",
              "displayStyle": "portrait_editorial",
              "seeAllTargetId": "cat_similar_vn",
              "attribution": {
                "label": "More Like",
                "title": "Voicenotes",
                "coverArtId": "opaque_cover_vn",
                "targetType": "album",
                "targetId": "alb_vn"
              }
            }
            """.trimIndent(),
        ).jsonObject

        assertEquals(
            PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL,
            PluginHomeSectionHintParser.parseDisplayStyle(obj),
        )
        val seeAll = PluginHomeSectionHintParser.parseSeeAllTargetId(obj)
        assertEquals("cat_similar_vn", seeAll)
        assertTrue(PluginHomeSectionHintParser.parseHasMore(obj, seeAll))

        val attr = PluginHomeSectionHintParser.parseAttribution(obj, allowOpaqueCoverArtId = true)
        assertNotNull(attr)
        assertEquals("More Like", attr?.label)
        assertEquals("Voicenotes", attr?.title)
        assertEquals("opaque_cover_vn", attr?.coverArtId)
        assertEquals(PluginItemType.ALBUM, attr?.targetType)
        assertEquals("alb_vn", attr?.targetId)

        val unknownObj = Json.parseToJsonElement(
            """
            {
              "displayStyle": "unsupported_future_layout",
              "attribution": { "label": "Missing Title Only" },
              "explicit": true
            }
            """.trimIndent(),
        ).jsonObject
        assertEquals(PluginHomeSectionDisplayStyle.AUTO, PluginHomeSectionHintParser.parseDisplayStyle(unknownObj))
        assertNull(PluginHomeSectionHintParser.parseAttribution(unknownObj, allowOpaqueCoverArtId = true))
        assertFalse(PluginHomeSectionHintParser.parseHasMore(unknownObj, seeAllTargetId = null))
        assertTrue(PluginHomeSectionHintParser.parseItemExplicit(unknownObj))
    }

    @Test
    fun `snapshot cache round-trips new home section hints and stays compatible with legacy snapshots`() {
        val pluginId = "demo_home_hints"
        val serverId = ServerId.forPlugin(pluginId)
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u1", nickname = "Test"))
        val store = PluginSnapshotCacheStore(
            rootDir = File(tempDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
            zoneIdProvider = { ZoneId.of("UTC") },
        )

        val feed = PluginHomeShelfFeed(
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "editorial_mix",
                    title = "Curated Mix",
                    items = persistentListOf(
                        PluginShelfItem.AlbumItem(
                            album = Album(
                                id = "alb_1",
                                serverId = serverId,
                                title = "Voicenotes",
                                displayArtist = "Charlie Puth",
                                coverArtId = "https://example.invalid/vn.jpg",
                            ),
                            isExplicit = true,
                        ),
                    ),
                    displayStyle = PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL,
                    attribution = PluginSectionAttribution(
                        label = "More Like",
                        title = "Voicenotes",
                        coverArtId = "https://example.invalid/vn.jpg",
                        targetType = PluginItemType.ALBUM,
                        targetId = "alb_1",
                    ),
                    hasMore = true,
                    seeAllTargetId = "see_all_1",
                ),
            ),
        )

        store.saveHomeFeed(serverId, auth, feed)
        val reloaded = store.loadHomeFeed(serverId, auth)?.value
        assertNotNull(reloaded)
        val section = reloaded!!.sections.first()
        assertEquals(PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL, section.displayStyle)
        assertEquals("More Like", section.attribution?.label)
        assertEquals("Voicenotes", section.attribution?.title)
        assertEquals(PluginItemType.ALBUM, section.attribution?.targetType)
        assertEquals("alb_1", section.attribution?.targetId)
        assertTrue(section.hasMore)
        assertEquals("see_all_1", section.seeAllTargetId)
        assertTrue((section.items.first() as PluginShelfItem.AlbumItem).isExplicit)
    }
}
