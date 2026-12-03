package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.SongTechFacetRow
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.database.migration.DatabaseMigrations
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalFolderBrowseAndTechFilterTest {

    private val serverId = ServerId("local:hifi")

    @Test
    fun `buildNodes materializes multi-level folder hierarchy with intermediate directories and cover propagation`() {
        val songs = listOf(
            song(
                id = "sg-root",
                title = "Root Single",
                dir = "",
                fileName = "00 Root.flac",
                coverArtId = null,
            ),
            song(
                id = "sg-kob-1",
                title = "So What",
                dir = "Jazz/Miles Davis/Kind of Blue",
                fileName = "01 So What.flac",
                trackNumber = 1,
                coverArtId = "local-art:audio:1",
            ),
            song(
                id = "sg-kob-2",
                title = "Freddie Freeloader",
                dir = "Jazz/Miles Davis/Kind of Blue",
                fileName = "02 Freddie Freeloader.flac",
                trackNumber = 2,
                coverArtId = null,
            ),
            song(
                id = "sg-bb-1",
                title = "Pharaoh's Dance",
                dir = "Jazz/Miles Davis/Bitches Brew",
                fileName = "01 Pharaoh's Dance.dsf",
                trackNumber = 1,
                coverArtId = "local-art:img:cover.jpg",
            ),
        )

        val nodes = LocalFolderNodeBuilder.buildNodes(
            serverId = serverId.value,
            rootId = "dir-jazz",
            rootDisplayName = "Lossless Archive",
            rootUri = "file:///storage/Lossless",
            songs = songs,
            updatedAtEpochMs = 1_700_000_000_000L,
        ).associateBy { it.relativePath }

        assertEquals(
            setOf(
                "",
                "Jazz",
                "Jazz/Miles Davis",
                "Jazz/Miles Davis/Kind of Blue",
                "Jazz/Miles Davis/Bitches Brew",
            ),
            nodes.keys,
        )

        val root = nodes.getValue("")
        assertEquals(LocalFolderNodeEntity.ROOT_PARENT_PATH, root.parentPath)
        assertEquals("Lossless Archive", root.name)
        assertEquals(4, root.songCount)
        assertEquals(1, root.subfolderCount)
        assertEquals("sg-bb-1", root.coverSongId)

        val jazz = nodes.getValue("Jazz")
        assertEquals("", jazz.parentPath)
        assertEquals("Jazz", jazz.name)
        assertEquals(3, jazz.songCount)
        assertEquals(1, jazz.subfolderCount)
        assertEquals("sg-bb-1", nodes.getValue("Jazz/Miles Davis/Bitches Brew").coverSongId)

        val miles = nodes.getValue("Jazz/Miles Davis")
        assertEquals("Jazz", miles.parentPath)
        assertEquals(3, miles.songCount)
        assertEquals(2, miles.subfolderCount)

        val kob = nodes.getValue("Jazz/Miles Davis/Kind of Blue")
        assertEquals("Jazz/Miles Davis", kob.parentPath)
        assertEquals(2, kob.songCount)
        assertEquals(0, kob.subfolderCount)
        assertEquals("sg-kob-1", kob.coverSongId)
    }

    @Test
    fun `prefixLikePattern escapes SQL wildcard characters safely`() {
        assertEquals("100\\%\\_Hits\\_2025/%", LocalFolderNodeBuilder.prefixLikePattern("100%_Hits_2025"))
        assertEquals("%", LocalFolderNodeBuilder.prefixLikePattern(""))
    }

    @Test
    fun `LibraryTechFilter and buildTechFacets classify PCM, ALAC, DSD, Hi-Res, and lossy tracks`() {
        val flacHiRes = song(
            id = "s1",
            title = "HiRes FLAC",
            suffix = "flac",
            samplingRateHz = 96_000,
            bitDepth = 24,
            channelCount = 2,
            isHiRes = true,
        )
        val alacCd = song(
            id = "s2",
            title = "CD ALAC",
            suffix = "m4a",
            contentType = "audio/alac",
            samplingRateHz = 44_100,
            bitDepth = 16,
            channelCount = 2,
        )
        val dsd64 = song(
            id = "s3",
            title = "DSD64",
            suffix = "dsf",
            contentType = "audio/dsf",
            samplingRateHz = 2_822_400,
            bitDepth = 1,
            channelCount = 2,
            isHiRes = true,
        )
        val mp3 = song(
            id = "s4",
            title = "MP3",
            suffix = "mp3",
            contentType = "audio/mpeg",
            samplingRateHz = 44_100,
            bitDepth = null,
            channelCount = 2,
        )
        val all = listOf(flacHiRes, alacCd, dsd64, mp3)

        assertEquals(listOf("s1", "s2", "s3"), all.filter { LibraryTechFilter(losslessOnly = true).matches(it) }.map { it.id })
        assertEquals(listOf("s1", "s3"), all.filter { LibraryTechFilter(hiResOnly = true).matches(it) }.map { it.id })
        assertEquals(listOf("s2"), all.filter { LibraryTechFilter(codec = "ALAC").matches(it) }.map { it.id })
        assertEquals(listOf("s3"), all.filter { LibraryTechFilter(codec = "DSD").matches(it) }.map { it.id })
        assertEquals(listOf("s1", "s3"), all.filter { LibraryTechFilter(minSampleRateHz = 96_000).matches(it) }.map { it.id })
        assertEquals(listOf("s1"), all.filter { LibraryTechFilter(minBitDepth = 24).matches(it) }.map { it.id })
        assertFalse(LibraryTechFilter().isActive)
        assertTrue(LibraryTechFilter(hiResOnly = true).isActive)

        val facets = LocalFolderNodeBuilder.buildTechFacets(
            all.map {
                SongTechFacetRow(
                    suffix = it.suffix,
                    contentType = it.contentType,
                    samplingRateHz = it.samplingRateHz,
                    bitDepth = it.bitDepth,
                    channelCount = it.channelCount,
                    isHiRes = it.isHiRes,
                )
            },
        )
        assertTrue(facets.hasLossless)
        assertTrue(facets.hasHiRes)
        assertEquals(listOf("FLAC", "ALAC", "DSD", "MP3"), facets.codecs)
        assertEquals(listOf(44_100, 96_000, 2_822_400), facets.sampleRatesHz)
        assertEquals(listOf(1, 16, 24), facets.bitDepths)
        assertEquals(listOf(2), facets.channelCounts)
    }

    @Test
    fun `v10 SQL queries support multi-root folder listing, recursive wildcard-safe lookup, and song location`() {
        openV10Sqlite().use { conn ->
            val srv = serverId.value
            val rootA = "dir-a"
            val rootB = "dir-b"

            fun insertSong(id: String, rootId: String, dir: String, file: String, track: Int, cover: String?) {
                conn.prepareStatement(
                    """
                    INSERT INTO songs (
                        serverId, id, title, displayArtist, discNumber, trackNumber, durationMs, sizeBytes,
                        coverArtId, playCount, isStarred, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes
                    ) VALUES (?, ?, ?, 'Artist', 1, ?, 180000, 1000, ?, 0, 0, 0, '[]', ?, ?, 1)
                    """.trimIndent(),
                ).use { st ->
                    st.setString(1, srv)
                    st.setString(2, id)
                    st.setString(3, file)
                    st.setInt(4, track)
                    st.setString(5, cover)
                    st.setString(6, dir)
                    st.setString(7, file)
                    st.executeUpdate()
                }
                conn.prepareStatement(
                    "INSERT INTO local_root_entries (serverId, rootId, kind, scanId, itemId) VALUES (?, ?, 'song', ?, ?)",
                ).use { st ->
                    st.setString(1, srv)
                    st.setString(2, rootId)
                    st.setString(3, id)
                    st.setString(4, id)
                    st.executeUpdate()
                }
            }

            insertSong("s-a1", rootA, "100%_Hits", "01.flac", 1, "local-art:audio:1")
            insertSong("s-a2", rootA, "100%_Hits/Disc 1", "02.flac", 2, null)
            insertSong("s-b1", rootB, "100%_Hits", "03.dsf", 1, null)

            val nodesA = LocalFolderNodeBuilder.buildNodes(
                serverId = srv,
                rootId = rootA,
                rootDisplayName = "FLAC Root",
                rootUri = "file:///flac",
                songs = listOf(
                    song("s-a1", "01.flac", dir = "100%_Hits", fileName = "01.flac", coverArtId = "local-art:audio:1"),
                    song("s-a2", "02.flac", dir = "100%_Hits/Disc 1", fileName = "02.flac"),
                ),
                updatedAtEpochMs = 1000L,
            )
            val nodesB = LocalFolderNodeBuilder.buildNodes(
                serverId = srv,
                rootId = rootB,
                rootDisplayName = "DSD Root",
                rootUri = "file:///dsd",
                songs = listOf(
                    song("s-b1", "03.dsf", dir = "100%_Hits", fileName = "03.dsf"),
                ),
                updatedAtEpochMs = 1000L,
            )
            for (node in nodesA + nodesB) {
                conn.prepareStatement(
                    """
                    INSERT INTO local_folder_nodes (
                        serverId, rootId, relativePath, parentPath, name, songCount, subfolderCount, coverSongId, updatedAtEpochMs
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { st ->
                    st.setString(1, node.serverId)
                    st.setString(2, node.rootId)
                    st.setString(3, node.relativePath)
                    st.setString(4, node.parentPath)
                    st.setString(5, node.name)
                    st.setInt(6, node.songCount)
                    st.setInt(7, node.subfolderCount)
                    st.setString(8, node.coverSongId)
                    st.setLong(9, node.updatedAtEpochMs)
                    st.executeUpdate()
                }
            }

            // Root listing returns both roots with joined coverArtId
            val rootNames = buildList {
                conn.prepareStatement(
                    """
                    SELECT n.name, s.coverArtId
                    FROM local_folder_nodes AS n
                    LEFT JOIN songs AS s ON s.serverId = n.serverId AND s.id = n.coverSongId
                    WHERE n.serverId = ? AND n.parentPath = '${LocalFolderNodeEntity.ROOT_PARENT_PATH}'
                    ORDER BY n.name COLLATE NOCASE ASC
                    """.trimIndent(),
                ).use { st ->
                    st.setString(1, srv)
                    st.executeQuery().use { rs ->
                        while (rs.next()) add(rs.getString(1) to rs.getString(2))
                    }
                }
            }
            assertEquals(listOf("DSD Root" to null, "FLAC Root" to "local-art:audio:1"), rootNames)

            // Recursive query scoped to rootA with escaped LIKE pattern finds only rootA subtree songs
            val prefixPattern = LocalFolderNodeBuilder.prefixLikePattern("100%_Hits")
            val recursiveIds = buildList {
                conn.prepareStatement(
                    """
                    SELECT id FROM songs
                    WHERE serverId = ?
                      AND EXISTS (
                          SELECT 1 FROM local_root_entries AS e
                          WHERE e.serverId = songs.serverId AND e.rootId = ? AND e.kind = 'song' AND e.itemId = songs.id
                      )
                      AND (relativeDirectoryPath = ? OR relativeDirectoryPath LIKE ? ESCAPE '\')
                    ORDER BY relativeDirectoryPath ASC, trackNumber ASC
                    """.trimIndent(),
                ).use { st ->
                    st.setString(1, srv)
                    st.setString(2, rootA)
                    st.setString(3, "100%_Hits")
                    st.setString(4, prefixPattern)
                    st.executeQuery().use { rs ->
                        while (rs.next()) add(rs.getString(1))
                    }
                }
            }
            assertEquals(listOf("s-a1", "s-a2"), recursiveIds)

            // Locate song returns (rootId, relativeDirectoryPath)
            conn.prepareStatement(
                """
                SELECT (
                    SELECT e.rootId FROM local_root_entries AS e
                    WHERE e.serverId = songs.serverId AND e.kind = 'song' AND e.itemId = songs.id
                    LIMIT 1
                ) AS rootId, songs.relativeDirectoryPath
                FROM songs WHERE serverId = ? AND id = ?
                """.trimIndent(),
            ).use { st ->
                st.setString(1, srv)
                st.setString(2, "s-a2")
                st.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals(rootA, rs.getString(1))
                    assertEquals("100%_Hits/Disc 1", rs.getString(2))
                }
            }
        }
    }

    private fun openV10Sqlite(): Connection {
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        val v9Path = "com.amplayer.navidrome.core.database.AmPlayerDatabase/9.json"
        val raw = LocalFolderBrowseAndTechFilterTest::class.java.getResource("/$v9Path")?.readText()
            ?: listOf(File("schemas/$v9Path"), File("core/database/schemas/$v9Path")).first { it.isFile }.readText()
        val v9 = Json.parseToJsonElement(raw).jsonObject
        val db = v9.getValue("database").jsonObject
        for (item in db.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            conn.createStatement().use {
                it.execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                conn.createStatement().use {
                    it.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
        }
        val supportDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL") {
                conn.createStatement().use { it.execute(args[0] as String) }
                Unit
            } else {
                error("Unexpected call: ${method.name}")
            }
        } as SupportSQLiteDatabase
        DatabaseMigrations.MIGRATION_9_10.migrate(supportDb)
        return conn
    }

    private fun song(
        id: String,
        title: String,
        dir: String = "",
        fileName: String = "$id.flac",
        trackNumber: Int? = null,
        coverArtId: String? = null,
        suffix: String? = "flac",
        contentType: String? = "audio/flac",
        samplingRateHz: Int? = 44_100,
        bitDepth: Int? = 16,
        channelCount: Int? = 2,
        isHiRes: Boolean = false,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        trackNumber = trackNumber,
        coverArtId = coverArtId,
        suffix = suffix,
        contentType = contentType,
        samplingRateHz = samplingRateHz,
        bitDepth = bitDepth,
        channelCount = channelCount,
        relativeDirectoryPath = dir,
        fileName = fileName,
        isHiRes = isHiRes,
    )
}
