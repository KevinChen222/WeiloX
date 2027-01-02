package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LocalFolderScanPipelineTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `unchanged and forced scans reuse reads while config and sidecars rebuild the library`() = runTest {
        val pipeline = LocalFolderScanPipeline(LocalScanWorkers(StandardTestDispatcher(testScheduler)))
        val reader = LocalSidecarReader { error("expected direct file") }
        val cueFile = temporaryFolder.newFile("album.cue").apply {
            writeText(
                """
                TITLE "Album"
                FILE "album.wav" WAVE
                TRACK 01 AUDIO
                TITLE "Opening"
                INDEX 01 00:00:00
                TRACK 02 AUDIO
                TITLE "Closing"
                INDEX 01 00:01:00
                """.trimIndent(),
            )
        }
        val m3uFile = temporaryFolder.newFile("mix.m3u").apply { writeText("album.wav\n") }
        val root = "file://${temporaryFolder.root.absolutePath}"
        val audio = DiscoveredAudioFile(
            "$root/album.wav", "album.wav", "", "album.wav", "Music", "audio/wav", 200, 1,
            null, null, root,
        )
        val cue = LocalLibrarySidecar(
            "$root/${cueFile.name}", cueFile.name, "", root, LocalLibrarySidecarKind.CUE,
            LocalFileStamp(cueFile.length(), 1),
        )
        val m3u = LocalLibrarySidecar(
            "$root/${m3uFile.name}", m3uFile.name, "", root, LocalLibrarySidecarKind.M3U,
            LocalFileStamp(m3uFile.length(), 1),
        )
        val base = LocalScanRevision(LocalScannerConfig(), emptyList(), listOf(audio), emptyMap(), listOf(cue, m3u))
        var audioReads = 0
        val sidecarReads = mutableListOf<String>()
        var publications = 0
        lateinit var published: LocalLibraryBuildResult
        var playlists = emptyList<PlaylistWithSongs>()
        suspend fun scan(revision: LocalScanRevision = base, force: Boolean = false) = pipeline.scan(
            serverId = ServerId("local:test"),
            revision = revision,
            force = force,
            readAudio = { file, _ ->
                audioReads++
                metadataOf(file)
            },
            readSidecar = { file, config ->
                sidecarReads += file.displayName
                reader.readLibrarySidecar(file, config)
            },
        ) { result, importedPlaylists ->
            publications++
            published = result
            playlists = importedPlaylists
        }

        val initial = scan()
        assertEquals(2, initial.songCount)
        assertEquals(1, initial.albumCount)
        assertEquals(listOf("Opening", "Closing"), playlists.single().songs.map { it.title })
        assertEquals(listOf(0L, 1_000L), playlists.single().songs.map { LocalCuePlaybackPath.decode(it.path)?.startMs })
        val unchanged = scan()
        assertEquals(initial.songCount, unchanged.songCount)
        assertEquals(initial.albumCount, unchanged.albumCount)
        assertEquals(initial.artistCount, unchanged.artistCount)
        assertFalse(unchanged.changed)
        assertEquals(0, unchanged.parsedFiles)
        assertEquals(3, unchanged.skippedFiles)
        assertTrue(scan(force = true).changed)
        assertEquals(2, publications)
        assertEquals(1, audioReads)
        assertEquals(listOf("album.cue", "mix.m3u"), sidecarReads)

        val relaxed = base.copy(config = base.config.copy(artistSeparators = emptyList()))
        assertTrue(scan(relaxed).changed)
        assertEquals(listOf("A & B"), published.songs.first().artists.map { it.name })
        assertEquals(1, audioReads)
        assertEquals(2, sidecarReads.size)

        m3uFile.writeText("album.wav\nalbum.wav\n")
        val edited = m3u.copy(fileStamp = LocalFileStamp(m3uFile.length(), 2))
        val editedRevision = relaxed.copy(sidecarFiles = listOf(cue, edited))
        assertTrue(scan(editedRevision).changed)
        assertEquals(listOf("Opening", "Closing", "Opening", "Closing"), playlists.single().songs.map { it.title })
        assertEquals(1, audioReads)
        assertEquals(listOf("album.cue", "mix.m3u", "mix.m3u"), sidecarReads)

        // Discovery omits .cue when disabled, and omits M3U files deleted since the previous scan.
        val disabled = editedRevision.copy(config = relaxed.config.copy(parseCue = false), sidecarFiles = listOf(edited))
        assertEquals(1, scan(disabled).songCount)
        assertEquals(listOf("Whole", "Whole"), playlists.single().songs.map { it.title })
        assertEquals(audio.uriString, published.songs.single().path)
        assertTrue(scan(disabled.copy(sidecarFiles = emptyList())).changed)
        assertTrue(playlists.isEmpty())
        assertEquals(1, audioReads)
        assertEquals(3, sidecarReads.size)
    }

    @Test
    fun `encoding changes reread WAV and MP3 by extension or MIME while reusing FLAC`() = runTest {
        val pipeline = LocalFolderScanPipeline(LocalScanWorkers(StandardTestDispatcher(testScheduler)))
        val root = "content://test/tree/music"
        val files = listOf(
            "first.wav" to "application/octet-stream",
            "second.mp3" to null,
            "third.audio" to "audio/wav",
            "fourth.audio" to "audio/mpeg",
            "fifth.flac" to "audio/flac",
        ).map { (name, mimeType) ->
            DiscoveredAudioFile("$root/$name", name, "", name, "Music", mimeType, 200, 1, null, null, root)
        }
        val initial = LocalScanRevision(LocalScannerConfig(), emptyList(), files, emptyMap(), emptyList())
        val reads = mutableListOf<String>()
        suspend fun scan(revision: LocalScanRevision) = pipeline.scan(
            serverId = ServerId("local:test"),
            revision = revision,
            force = false,
            readAudio = { entry, _ ->
                reads += entry.displayName
                metadataOf(entry)
            },
            readSidecar = { _, _ -> error("no sidecar") },
            publish = { _, _ -> },
        )

        assertTrue(scan(initial).changed)
        assertEquals(files.map { it.displayName }, reads)
        reads.clear()
        assertTrue(scan(initial.copy(config = initial.config.copy(tagEncoding = "GB18030"))).changed)
        assertEquals(files.dropLast(1).map { it.displayName }, reads)
    }

    @Test
    fun `sidecar decode stamps follow only the relevant settings and cue ids include the root`() {
        val cue = LocalLibrarySidecar(
            "content://first/cue", "album.cue", "disc", "content://first", LocalLibrarySidecarKind.CUE,
            LocalFileStamp(200, 1),
        )
        val regrantedCue = cue.copy(uri = "content://second/cue", sourceFolderUri = "content://second")
        assertEquals(cue.relativeKey, regrantedCue.relativeKey)
        assertNotEquals(cue.relativeKey, regrantedCue.copy(rootId = "another-root").relativeKey)
        assertEquals(cue.relativeKey, cue.copy(fileStamp = LocalFileStamp(201, 2)).relativeKey)
        val m3u = cue.copy(displayName = "playlist.m3u", kind = LocalLibrarySidecarKind.M3U)
        val m3u8 = m3u.copy(displayName = "playlist.m3u8", kind = LocalLibrarySidecarKind.M3U8)
        val defaults = LocalScannerConfig()
        val manual = defaults.copy(tagEncoding = "GB18030")
        assertNotEquals(cue.cacheInput(defaults), cue.cacheInput(manual))
        assertEquals(m3u.cacheInput(defaults), m3u.cacheInput(manual))
        assertNotEquals(m3u.cacheInput(manual), m3u.cacheInput(manual.copy(m3uAlwaysUtf8 = false)))
        assertEquals(m3u8.cacheInput(defaults), m3u8.cacheInput(manual.copy(m3uAlwaysUtf8 = false)))
        assertFalse(LocalFileStamp(200, 0).takeIfKnown() != null)
    }

    @Test
    fun `single root publishes empty only after complete enumeration and retries unreadable sidecars`() = runTest {
        val folder = LocalFolderEntry("file:///music", "Music")
        val sidecar = LocalLibrarySidecar(
            "file:///music/mix.m3u", "mix.m3u", "", folder.uri, LocalLibrarySidecarKind.M3U, LocalFileStamp(20, 1),
        )
        val empty = LocalFolderDiscovery.DiscoveredFolder(emptyList(), emptyMap(), emptyList())
        var discovered: LocalFolderDiscovery.DiscoveredFolder? = null
        var readable = false
        val scanner = LocalRootScanner(
            LocalScanWorkers(StandardTestDispatcher(testScheduler)),
            enumerate = { _, _ -> discovered },
            readAudio = { _, _ -> error("no audio") },
            readSidecar = { _, _ -> ParsedLibrarySidecar.Playlist(emptyList()).takeIf { readable } },
        )
        var publications = 0
        suspend fun scan() = scanner.scan(ServerId("local:test"), folder, LocalScannerConfig(), force = false) { _, _, _ ->
            publications++
        }
        assertEquals(null, scan())
        discovered = empty.copy(librarySidecars = listOf(sidecar))
        assertEquals(null, scan())
        assertEquals(0, publications)
        readable = true
        assertEquals(true, scan()?.changed)
        assertEquals(false, scan()?.changed)
        discovered = empty
        assertEquals(0, scan()?.songCount)
        assertEquals(2, publications)
    }

    private fun metadataOf(file: DiscoveredAudioFile) = LocalAudioFileMetadata(
        uriString = file.uriString,
        relativeKey = file.relativeKey,
        displayName = file.displayName,
        parentFolderName = file.parentFolderName,
        sizeBytes = file.sizeBytes,
        lastModifiedMs = file.lastModifiedMs,
        title = "Whole",
        artist = "A & B",
        album = "Album",
        albumArtist = null,
        genre = null,
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = 4_000,
        bitRateKbps = null,
        samplingRateHz = null,
        mimeType = file.mimeType,
        hasEmbeddedArtwork = false,
    )
}
