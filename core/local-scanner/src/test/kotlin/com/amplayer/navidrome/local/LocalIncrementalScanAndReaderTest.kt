package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalScanAudioCacheRecord
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.database.LocalScanIndexStore
import com.amplayer.navidrome.core.database.LocalScanLyricsCacheRecord
import com.amplayer.navidrome.core.database.LocalScanRootSnapshotState
import com.amplayer.navidrome.core.database.LocalScanSidecarCacheRecord
import com.amplayer.navidrome.core.database.LyricsCacheRepository
import com.amplayer.navidrome.core.lyrics.parser.LyricsParserRegistry
import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LocalIncrementalScanAndReaderTest {

    @get:Rule val temp = TemporaryFolder()

    private val serverId = ServerId("local:inc-test")
    private val folder = LocalFolderEntry("file:///music", "Music")

    @Test
    fun `cold start persistent index hit performs zero opens zero parses and zero writes`() = runTest {
        val store = InMemoryLocalScanIndexStore()
        val files = listOf(audioFile("a.flac", 1000, 100), audioFile("b.flac", 2000, 200))
        val discovered = LocalFolderDiscovery.DiscoveredFolder(files, emptyMap(), emptyList())
        val config = LocalScannerConfig()

        var reads = 0
        var publishes = 0
        fun makeScanner() = LocalRootScanner(
            workers = LocalScanWorkers(StandardTestDispatcher(testScheduler)),
            enumerate = { _, _ -> discovered },
            readAudio = { entry, _ -> reads++; metaOf(entry) },
            readSidecar = { _, _ -> error("no sidecar") },
        )

        // Scan #1 populates persistent index & snapshot hashes
        val first = makeScanner().scan(
            serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { catalog, _, _, delta ->
            publishes++
            store.applyRootIndexDelta(serverId, folder.rootId, delta)
            store.updateRootSnapshotHashes(
                serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash,
                pendingReconnect = false, lastScannedAtEpochMs = 1_000L,
            )
        }
        assertNotNull(first)
        assertTrue(first!!.changed)
        assertEquals(2, reads)
        assertEquals(1, publishes)
        assertEquals(2, first.parsedFiles)
        assertEquals(0, first.skippedFiles)

        // Scan #2 with brand-new scanner (cold start) -> 0 reads, 0 publishes!
        reads = 0
        publishes = 0
        val second = makeScanner().scan(
            serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { _, _, _, _ -> publishes++ }
        assertNotNull(second)
        assertFalse(second!!.changed)
        assertEquals(0, reads)
        assertEquals(0, publishes)
        assertEquals(0, second.parsedFiles)
        assertEquals(2, second.skippedFiles)
        assertEquals(0, second.removedFiles)
    }

    @Test
    fun `incremental delta parses only added or modified file and removes deleted file with zero parses`() = runTest {
        val store = InMemoryLocalScanIndexStore()
        val f1 = audioFile("a.flac", 1000, 100)
        val f2 = audioFile("b.flac", 2000, 200)
        val f3 = audioFile("c.flac", 3000, 300)
        var currentFiles = listOf(f1, f2)
        val config = LocalScannerConfig()
        val readNames = mutableListOf<String>()
        var lastDelta = LocalScanIndexDelta()

        suspend fun coldScan(mode: LocalScanMode = LocalScanMode.INCREMENTAL): LocalFolderScanSummary {
            readNames.clear()
            val scanner = LocalRootScanner(
                workers = LocalScanWorkers(StandardTestDispatcher(testScheduler)),
                enumerate = { _, _ -> LocalFolderDiscovery.DiscoveredFolder(currentFiles, emptyMap(), emptyList()) },
                readAudio = { entry, _ -> readNames += entry.displayName; metaOf(entry) },
                readSidecar = { _, _ -> error("no sidecar") },
            )
            return checkNotNull(
                scanner.scan(
                    serverId, folder, config, force = (mode == LocalScanMode.FULL), mode = mode,
                    persistedIndex = store.loadRootIndex(serverId, folder.rootId),
                ) { catalog, _, _, delta ->
                    lastDelta = delta
                    store.applyRootIndexDelta(serverId, folder.rootId, delta)
                    store.updateRootSnapshotHashes(
                        serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash,
                        pendingReconnect = false, lastScannedAtEpochMs = 2_000L,
                    )
                },
            )
        }

        // Initial scan
        assertEquals(2, coldScan().parsedFiles)

        // Add 1 file -> parse ONLY c.flac
        currentFiles = listOf(f1, f2, f3)
        val added = coldScan()
        assertEquals(listOf("c.flac"), readNames)
        assertEquals(1, added.parsedFiles)
        assertEquals(2, added.skippedFiles)
        assertEquals(listOf(f3.uriString), lastDelta.upsertAudio.map { it.uriString })
        assertTrue(lastDelta.deleteAudioUris.isEmpty())

        // Modify 1 file -> parse ONLY b.flac
        currentFiles = listOf(f1, f2.copy(lastModifiedMs = 999), f3)
        val modified = coldScan()
        assertEquals(listOf("b.flac"), readNames)
        assertEquals(1, modified.parsedFiles)
        assertEquals(2, modified.skippedFiles)
        assertEquals(listOf(f2.uriString), lastDelta.upsertAudio.map { it.uriString })

        // Delete 1 file -> 0 parses, 1 removed
        currentFiles = listOf(f1, f3)
        val deleted = coldScan()
        assertTrue(readNames.isEmpty())
        assertEquals(0, deleted.parsedFiles)
        assertEquals(2, deleted.skippedFiles)
        assertEquals(1, deleted.removedFiles)
        assertEquals(listOf(f2.uriString), lastDelta.deleteAudioUris)

        // FULL rescan ignores cache and re-reads all remaining files while keeping deterministic IDs
        val full = coldScan(mode = LocalScanMode.FULL)
        assertEquals(listOf("a.flac", "c.flac"), readNames.sorted())
        assertEquals(LocalScanMode.FULL, full.mode)
        assertEquals(2, full.parsedFiles)
        assertEquals(0, full.skippedFiles)
    }

    @Test
    fun `single zero-stamp file is isolated so valid-stamp siblings still hit persistent cache`() = runTest {
        val store = InMemoryLocalScanIndexStore()
        val good1 = audioFile("good1.flac", 1000, 100)
        val good2 = audioFile("good2.flac", 2000, 200)
        val zeroStamp = audioFile("zero.mp3", 0, 0)
        val discovered = LocalFolderDiscovery.DiscoveredFolder(listOf(good1, good2, zeroStamp), emptyMap(), emptyList())
        val config = LocalScannerConfig()
        val reads = mutableListOf<String>()
        var publishes = 0

        fun makeScanner() = LocalRootScanner(
            workers = LocalScanWorkers(StandardTestDispatcher(testScheduler)),
            enumerate = { _, _ -> discovered },
            readAudio = { entry, _ -> reads += entry.displayName; metaOf(entry) },
            readSidecar = { _, _ -> error("no sidecar") },
        )

        // Scan #1: all 3 read; 2 valid-stamp entries persisted
        val scanner1 = makeScanner()
        scanner1.scan(
            serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { catalog, _, _, delta ->
            publishes++
            store.applyRootIndexDelta(serverId, folder.rootId, delta)
            store.updateRootSnapshotHashes(
                serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash,
                pendingReconnect = false, lastScannedAtEpochMs = 1_000L,
            )
        }
        assertEquals(3, reads.size)
        assertEquals(2, store.loadRootIndex(serverId, folder.rootId).audioEntries.size)

        // Cold-start Scan #2 (new scanner): ONLY zero.mp3 is re-read, good1 & good2 hit Room index!
        reads.clear()
        val cold2 = makeScanner().scan(
            serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { catalog, _, _, delta ->
            publishes++
            store.applyRootIndexDelta(serverId, folder.rootId, delta)
            store.updateRootSnapshotHashes(
                serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash,
                pendingReconnect = false, lastScannedAtEpochMs = 2_000L,
            )
        }
        assertEquals(listOf("zero.mp3"), reads)
        assertEquals(1, cold2!!.parsedFiles)
        assertEquals(2, cold2.skippedFiles)

        // Warm Scan #3 on same scanner: zero.mp3 returns identical metadata -> skips Room publish!
        reads.clear()
        publishes = 0
        val warm3 = scanner1.scan(
            serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { _, _, _, _ -> publishes++ }
        assertEquals(listOf("zero.mp3"), reads)
        assertEquals(0, publishes)
        assertFalse(warm3!!.changed)
    }

    @Test
    fun `separator config change re-aggregates in memory with zero file opens`() = runTest {
        val store = InMemoryLocalScanIndexStore()
        val f1 = audioFile("duet.flac", 1500, 150)
        val discovered = LocalFolderDiscovery.DiscoveredFolder(listOf(f1), emptyMap(), emptyList())
        var reads = 0
        var publishedArtists: List<String> = emptyList()

        suspend fun coldScan(config: LocalScannerConfig): LocalFolderScanSummary {
            reads = 0
            val scanner = LocalRootScanner(
                workers = LocalScanWorkers(StandardTestDispatcher(testScheduler)),
                enumerate = { _, _ -> discovered },
                readAudio = { entry, _ -> reads++; metaOf(entry, artist = "Alice & Bob") },
                readSidecar = { _, _ -> error("no sidecar") },
            )
            return checkNotNull(
                scanner.scan(
                    serverId, folder, config, force = false, mode = LocalScanMode.INCREMENTAL,
                    persistedIndex = store.loadRootIndex(serverId, folder.rootId),
                ) { catalog, built, _, delta ->
                    publishedArtists = built.songs.single().artists.map { it.name }
                    store.applyRootIndexDelta(serverId, folder.rootId, delta)
                    store.updateRootSnapshotHashes(
                        serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash,
                        pendingReconnect = false, lastScannedAtEpochMs = 1_000L,
                    )
                },
            )
        }

        coldScan(LocalScannerConfig(artistSeparators = listOf("&")))
        assertEquals(1, reads)
        assertEquals(listOf("Alice", "Bob"), publishedArtists)

        // Change ONLY artistSeparators -> cold start re-aggregates from persisted index with 0 file opens!
        val rescan = coldScan(LocalScannerConfig(artistSeparators = emptyList()))
        assertEquals(0, reads)
        assertTrue(rescan.changed)
        assertEquals(0, rescan.parsedFiles)
        assertEquals(1, rescan.skippedFiles)
        assertEquals(listOf("Alice & Bob"), publishedArtists)
    }

    @Test
    fun `unreadable root returns null and keeps persisted scan index intact`() = runTest {
        val store = InMemoryLocalScanIndexStore()
        val f1 = audioFile("keep.flac", 1000, 100)
        var readable = true
        var publishes = 0

        fun makeScanner() = LocalRootScanner(
            workers = LocalScanWorkers(StandardTestDispatcher(testScheduler)),
            enumerate = { _, _ ->
                if (readable) LocalFolderDiscovery.DiscoveredFolder(listOf(f1), emptyMap(), emptyList()) else null
            },
            readAudio = { entry, _ -> metaOf(entry) },
            readSidecar = { _, _ -> error("no sidecar") },
        )

        makeScanner().scan(
            serverId, folder, LocalScannerConfig(), force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { catalog, _, _, delta ->
            publishes++
            store.applyRootIndexDelta(serverId, folder.rootId, delta)
            store.updateRootSnapshotHashes(serverId, folder.rootId, folder.uri, catalog.configHash, catalog.revisionHash, false, 1_000L)
        }
        assertEquals(1, publishes)
        assertEquals(1, store.loadRootIndex(serverId, folder.rootId).audioEntries.size)

        // Disconnected root -> null result, 0 publishes, cache untouched
        readable = false
        val failed = makeScanner().scan(
            serverId, folder, LocalScannerConfig(), force = false, mode = LocalScanMode.INCREMENTAL,
            persistedIndex = store.loadRootIndex(serverId, folder.rootId),
        ) { _, _, _, _ -> publishes++ }
        assertNull(failed)
        assertEquals(1, publishes)
        assertEquals(1, store.loadRootIndex(serverId, folder.rootId).audioEntries.size)
    }

    @Test
    fun `LocalAudioMetadataReader uses single open for FLAC and WAV and avoids embeddedPicture copy on MP3 and OGG`() {
        val flacFile = temp.newFile("hi.flac").apply { writeBytes(buildSyntheticFlacBytes()) }
        val wavFile = temp.newFile("hi.wav").apply { writeBytes(buildSyntheticWavBytes()) }
        val mp3File = temp.newFile("hi.mp3").apply { writeBytes(buildSyntheticId3Mp3Bytes()) }
        val oggFile = temp.newFile("hi.ogg").apply { writeBytes(buildSyntheticOggBytes()) }

        var opens = 0
        var retrieverCalls = 0
        var retrieverAskedForArt = false
        val reader = LocalAudioMetadataReader(
            context = null,
            onFileOpen = { opens++ },
            retrieverReader = { entry, _, _, readArt ->
                retrieverCalls++
                if (readArt) retrieverAskedForArt = true
                LocalAudioFileMetadata(
                    uriString = entry.uriString,
                    relativeKey = entry.relativeKey,
                    displayName = entry.displayName,
                    parentFolderName = entry.parentFolderName,
                    sizeBytes = entry.sizeBytes,
                    lastModifiedMs = entry.lastModifiedMs,
                    title = null, artist = null, album = null, albumArtist = null, genre = null,
                    year = null, trackNumber = null, discNumber = null,
                    durationMs = 12_000L, bitRateKbps = 320, samplingRateHz = 44_100,
                    mimeType = entry.mimeType, hasEmbeddedArtwork = false,
                )
            },
            extractorReader = { _, _ -> error("MediaExtractor should not be invoked when samplingRateHz is known") },
        )

        // 1. FLAC: 1 open, 0 retriever calls, 0 embeddedPicture copy!
        val flacMeta = reader.read(discoveredFor(flacFile, "audio/flac"), "AUTO")
        assertEquals(1, opens)
        assertEquals(0, retrieverCalls)
        assertFalse(retrieverAskedForArt)
        assertEquals("Flac Song", flacMeta.title)
        assertEquals(44_100, flacMeta.samplingRateHz)
        assertEquals(16, flacMeta.bitDepth)
        assertTrue(flacMeta.durationMs > 0L)
        assertTrue(flacMeta.hasEmbeddedArtwork)
        assertEquals("2025 Label", flacMeta.copyright)
        assertTrue(flacMeta.embeddedLyrics!!.contains("Flac Line"))

        // 2. WAV: 1 open, 0 retriever calls!
        opens = 0; retrieverCalls = 0
        val wavMeta = reader.read(discoveredFor(wavFile, "audio/wav"), "AUTO")
        assertEquals(1, opens)
        assertEquals(0, retrieverCalls)
        assertEquals(44_100, wavMeta.samplingRateHz)
        assertEquals(16, wavMeta.bitDepth)
        assertTrue(wavMeta.durationMs > 0L)
        assertEquals("Wav Title", wavMeta.title)

        // 3. MP3: 2 opens (1 container session + 1 retriever), retrieverReadEmbeddedArtwork == false!
        opens = 0; retrieverCalls = 0; retrieverAskedForArt = false
        val mp3Meta = reader.read(discoveredFor(mp3File, "audio/mpeg"), "AUTO")
        assertEquals(2, opens)
        assertEquals(1, retrieverCalls)
        assertFalse(retrieverAskedForArt)
        assertEquals("Mp3 Title", mp3Meta.title)
        assertTrue(mp3Meta.hasEmbeddedArtwork)
        assertTrue(mp3Meta.embeddedLyrics!!.contains("Hello MP3"))

        // 4. OGG: 2 opens (1 container session + 1 retriever), retrieverReadEmbeddedArtwork == false!
        opens = 0; retrieverCalls = 0; retrieverAskedForArt = false
        val oggMeta = reader.read(discoveredFor(oggFile, "audio/ogg"), "AUTO")
        assertEquals(2, opens)
        assertEquals(1, retrieverCalls)
        assertFalse(retrieverAskedForArt)
        assertEquals("Ogg Title", oggMeta.title)
        assertTrue(oggMeta.hasEmbeddedArtwork)
    }

    @Test
    fun `batched lyrics ingestion skips unchanged entries and prunes deleted lrc without touching user offsets`() = runTest {
        val repo = InMemoryLyricsCacheRepository()
        val songA = testSong("s-1", "file:///music/a.flac", "Song A")
        val songB = testSong("s-2", "file:///music/b.flac", "Song B")
        repo.seedOffset(serverId, songA.id, 450L)

        val lrcA = SidecarLyricsEntry("file:///music/a.lrc", 64, 100)
        var lrcReads = 0
        val lrcText = "[00:01.00]Hello World\n[00:05.00]Second Line"
        val workers = LocalScanWorkers(StandardTestDispatcher(testScheduler))
        val registry = LyricsParserRegistry()

        // 1. Initial ingest: sidecar on songA + embedded on songB
        val out1 = LocalScanLyricsAndDeltaSupport.ingestLyricsIncremental(
            serverId = serverId,
            songs = listOf(songA, songB),
            sidecarByAudioUri = mapOf(songA.path!! to lrcA),
            embeddedLyricsBySongId = mapOf(songB.id to "[00:02.00]Embedded Line"),
            previousLyrics = emptyMap(),
            mode = LocalScanMode.INCREMENTAL,
            workers = workers,
            parserRegistry = registry,
            readSidecarLyrics = { lrcReads++; lrcText },
            lyricsCacheRepository = repo,
            nowMs = 1_000L,
        )
        assertEquals(1, lrcReads)
        assertEquals(2, out1.upsertLyrics.size)
        assertTrue(out1.pruneCachedLyricsSongIds.isEmpty())
        assertEquals(450L, repo.getCachedLyrics(serverId, songA.id)!!.userOffsetMs)

        // 2. Unchanged rescan: 0 lrc reads, 0 saves, 0 prunes
        lrcReads = 0
        repo.saveCount = 0
        val out2 = LocalScanLyricsAndDeltaSupport.ingestLyricsIncremental(
            serverId = serverId,
            songs = listOf(songA, songB),
            sidecarByAudioUri = mapOf(songA.path!! to lrcA),
            embeddedLyricsBySongId = mapOf(songB.id to "[00:02.00]Embedded Line"),
            previousLyrics = out1.updatedEntries,
            mode = LocalScanMode.INCREMENTAL,
            workers = workers,
            parserRegistry = registry,
            readSidecarLyrics = { lrcReads++; lrcText },
            lyricsCacheRepository = repo,
            nowMs = 2_000L,
        )
        assertEquals(0, lrcReads)
        assertEquals(0, repo.saveCount)
        assertTrue(out2.upsertLyrics.isEmpty())
        assertTrue(out2.pruneCachedLyricsSongIds.isEmpty())

        // 3. Delete a.lrc AND delete songB audio -> both songA and songB pruned; userOffsetMs preserved!
        val out3 = LocalScanLyricsAndDeltaSupport.ingestLyricsIncremental(
            serverId = serverId,
            songs = listOf(songA),
            sidecarByAudioUri = emptyMap(),
            embeddedLyricsBySongId = emptyMap(),
            previousLyrics = out2.updatedEntries,
            mode = LocalScanMode.INCREMENTAL,
            workers = workers,
            parserRegistry = registry,
            readSidecarLyrics = { lrcReads++; lrcText },
            lyricsCacheRepository = repo,
            nowMs = 3_000L,
        )
        assertEquals(setOf(songA.id, songB.id), out3.pruneCachedLyricsSongIds.toSet())
        assertEquals(setOf(songA.id, songB.id), out3.deleteLyricsSongIds.toSet())
        assertEquals(450L, repo.offsets[songA.id])
    }

    private fun audioFile(name: String, size: Long, mod: Long) = DiscoveredAudioFile(
        uriString = "${folder.uri}/$name",
        relativeKey = "${folder.rootId}/$name",
        relativeDir = "",
        displayName = name,
        parentFolderName = "Music",
        mimeType = if (name.endsWith(".mp3")) "audio/mpeg" else "audio/flac",
        sizeBytes = size,
        lastModifiedMs = mod,
        folderCoverUri = null,
        sidecarCoverUri = null,
        sourceFolderUri = folder.uri,
    )

    private fun discoveredFor(file: File, mime: String) = DiscoveredAudioFile(
        uriString = file.toURI().toString(),
        relativeKey = "root/${file.name}",
        relativeDir = "",
        displayName = file.name,
        parentFolderName = file.parentFile?.name ?: "Music",
        mimeType = mime,
        sizeBytes = file.length(),
        lastModifiedMs = file.lastModified(),
        folderCoverUri = null,
        sidecarCoverUri = null,
        sourceFolderUri = file.parentFile!!.toURI().toString(),
    )

    private fun metaOf(entry: DiscoveredAudioFile, artist: String = "Artist") = LocalAudioFileMetadata(
        uriString = entry.uriString,
        relativeKey = entry.relativeKey,
        displayName = entry.displayName,
        parentFolderName = entry.parentFolderName,
        sizeBytes = entry.sizeBytes,
        lastModifiedMs = entry.lastModifiedMs,
        title = entry.displayName.substringBeforeLast('.'),
        artist = artist,
        album = "Album",
        albumArtist = null,
        genre = "Pop",
        year = 2025,
        trackNumber = 1,
        discNumber = 1,
        durationMs = 180_000L,
        bitRateKbps = 900,
        samplingRateHz = 44_100,
        mimeType = entry.mimeType,
        hasEmbeddedArtwork = false,
    )

    private fun testSong(id: String, path: String, title: String) = Song(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        albumTitle = "Album",
        albumId = "al-1",
        durationMs = 180_000L,
        path = path,
    )

    private fun buildSyntheticFlacBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))

        // Block 0: STREAMINFO (34 bytes) — 44100 Hz, 2 ch, 16-bit, 441000 samples (10s)
        val streamInfo = ByteArray(34)
        val sr = 44_100
        val chMinus1 = 1
        val bpsMinus1 = 15
        val totalSamples = 441_000L
        streamInfo[10] = ((sr ushr 12) and 0xFF).toByte()
        streamInfo[11] = ((sr ushr 4) and 0xFF).toByte()
        streamInfo[12] = (((sr and 0x0F) shl 4) or (chMinus1 shl 1) or ((bpsMinus1 ushr 4) and 1)).toByte()
        streamInfo[13] = (((bpsMinus1 and 0x0F) shl 4) or ((totalSamples ushr 32) and 0x0FL).toInt()).toByte()
        streamInfo[14] = ((totalSamples ushr 24) and 0xFF).toByte()
        streamInfo[15] = ((totalSamples ushr 16) and 0xFF).toByte()
        streamInfo[16] = ((totalSamples ushr 8) and 0xFF).toByte()
        streamInfo[17] = (totalSamples and 0xFF).toByte()
        writeFlacBlock(out, blockType = 0, isLast = false, payload = streamInfo)

        // Block 4: VORBIS_COMMENT
        val vc = buildVorbisCommentPayload(
            listOf(
                "TITLE=Flac Song",
                "ARTIST=Tester",
                "COPYRIGHT=2025 Label",
                "LYRICS=[00:01.00]Flac Line",
            ),
        )
        writeFlacBlock(out, blockType = 4, isLast = false, payload = vc)

        // Block 6: valid PICTURE block (type 3 = Front Cover, mime = image/jpeg, 4-byte JPEG payload)
        val mime = "image/jpeg".toByteArray(Charsets.ISO_8859_1)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val pic = ByteBuffer.allocate(32 + mime.size + jpeg.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(3) // front cover
            putInt(mime.size)
            put(mime)
            putInt(0) // description length
            putInt(1); putInt(1); putInt(24); putInt(0) // w, h, depth, colors
            putInt(jpeg.size)
            put(jpeg)
        }.array()
        writeFlacBlock(out, blockType = 6, isLast = true, payload = pic)
        return out.toByteArray()
    }

    private fun writeFlacBlock(out: ByteArrayOutputStream, blockType: Int, isLast: Boolean, payload: ByteArray) {
        val header = ((if (isLast) 0x80 else 0) or (blockType and 0x7F)).toByte()
        out.write(header.toInt())
        out.write((payload.size ushr 16) and 0xFF)
        out.write((payload.size ushr 8) and 0xFF)
        out.write(payload.size and 0xFF)
        out.write(payload)
    }

    private fun buildVorbisCommentPayload(comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeLe32(v: Int) {
            out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
        }
        val vendor = "test".toByteArray(Charsets.UTF_8)
        writeLe32(vendor.size); out.write(vendor)
        writeLe32(comments.size)
        for (c in comments) {
            val b = c.toByteArray(Charsets.UTF_8)
            writeLe32(b.size); out.write(b)
        }
        return out.toByteArray()
    }

    private fun buildSyntheticWavBytes(): ByteArray {
        val fmt = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(1) // PCM
            putShort(2) // 2 channels
            putInt(44_100) // sample rate
            putInt(44_100 * 4) // byte rate
            putShort(4) // block align
            putShort(16) // bits per sample
        }.array()
        val data = ByteArray(44_100 * 4) // 1 second PCM
        val inamText = "Wav Title\u0000".toByteArray(Charsets.UTF_8)
        val infoPayload = ByteArrayOutputStream().apply {
            write("INFO".toByteArray(Charsets.ISO_8859_1))
            write("INAM".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(inamText.size).array())
            write(inamText)
            if (inamText.size % 2 != 0) write(0)
        }.toByteArray()

        val body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.ISO_8859_1))
            write("fmt ".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(fmt.size).array())
            write(fmt)
            write("LIST".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(infoPayload.size).array())
            write(infoPayload)
            write("data".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
            write(data)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size).array())
            write(body)
        }.toByteArray()
    }

    private fun buildSyntheticId3Mp3Bytes(): ByteArray {
        val frames = ByteArrayOutputStream()
        fun writeFrame(id: String, payload: ByteArray) {
            frames.write(id.toByteArray(Charsets.ISO_8859_1))
            frames.write(ByteBuffer.allocate(4).putInt(payload.size).array())
            frames.write(byteArrayOf(0, 0))
            frames.write(payload)
        }
        writeFrame("TIT2", byteArrayOf(3) + "Mp3 Title".toByteArray(Charsets.UTF_8))
        writeFrame("USLT", byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + "[00:01.00]Hello MP3".toByteArray(Charsets.UTF_8))
        val jpegStub = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(28) { 0x11 }
        writeFrame("APIC", byteArrayOf(0) + "image/jpeg\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(3, 0) + jpegStub)
        val frameBytes = frames.toByteArray()
        val syncSafe = byteArrayOf(
            ((frameBytes.size ushr 21) and 0x7F).toByte(),
            ((frameBytes.size ushr 14) and 0x7F).toByte(),
            ((frameBytes.size ushr 7) and 0x7F).toByte(),
            (frameBytes.size and 0x7F).toByte(),
        )
        return ByteArrayOutputStream().apply {
            write("ID3".toByteArray(Charsets.ISO_8859_1))
            write(byteArrayOf(3, 0, 0))
            write(syncSafe)
            write(frameBytes)
            write(ByteArray(128))
        }.toByteArray()
    }

    private fun buildSyntheticOggBytes(): ByteArray {
        val pkt1 = ByteArray(16) { 0x01 }
        val vcPayload = buildVorbisCommentPayload(
            listOf("TITLE=Ogg Title", "METADATA_BLOCK_PICTURE=AAAA"),
        )
        val pkt2 = ByteArrayOutputStream().apply {
            write(3)
            write("vorbis".toByteArray(Charsets.ISO_8859_1))
            write(vcPayload)
        }.toByteArray()

        fun oggPage(packet: ByteArray): ByteArray {
            val segs = mutableListOf<Int>()
            var rem = packet.size
            while (rem >= 255) { segs += 255; rem -= 255 }
            segs += rem
            return ByteArrayOutputStream().apply {
                write("OggS".toByteArray(Charsets.ISO_8859_1))
                write(ByteArray(22))
                write(segs.size)
                segs.forEach { write(it) }
                write(packet)
            }.toByteArray()
        }
        return oggPage(pkt1) + oggPage(pkt2)
    }

    private class InMemoryLocalScanIndexStore : LocalScanIndexStore {
        private val snapshots = mutableMapOf<Pair<ServerId, String>, LocalScanRootSnapshotState>()
        private val audio = mutableMapOf<Pair<ServerId, String>, MutableMap<String, LocalScanAudioCacheRecord>>()
        private val sidecars = mutableMapOf<Pair<ServerId, String>, MutableMap<String, LocalScanSidecarCacheRecord>>()
        private val lyrics = mutableMapOf<Pair<ServerId, String>, MutableMap<String, LocalScanLyricsCacheRecord>>()

        override suspend fun loadRootIndex(serverId: ServerId, rootId: String): LocalRootScanIndexSnapshot {
            val key = serverId to rootId
            return LocalRootScanIndexSnapshot(
                rootSnapshot = snapshots[key],
                audioEntries = audio[key]?.toMap().orEmpty(),
                sidecarEntries = sidecars[key]?.toMap().orEmpty(),
                lyricsEntries = lyrics[key]?.toMap().orEmpty(),
            )
        }

        override suspend fun applyRootIndexDelta(serverId: ServerId, rootId: String, delta: LocalScanIndexDelta) {
            val key = serverId to rootId
            val a = audio.getOrPut(key) { mutableMapOf() }
            delta.deleteAudioUris.forEach { a.remove(it) }
            delta.upsertAudio.forEach { a[it.uriString] = it }
            val s = sidecars.getOrPut(key) { mutableMapOf() }
            delta.deleteSidecarUris.forEach { s.remove(it) }
            delta.upsertSidecars.forEach { s[it.uriString] = it }
            val l = lyrics.getOrPut(key) { mutableMapOf() }
            delta.deleteLyricsSongIds.forEach { l.remove(it) }
            delta.upsertLyrics.forEach { l[it.songId] = it }
        }

        override suspend fun updateRootSnapshotHashes(
            serverId: ServerId,
            rootId: String,
            uri: String,
            configHash: String,
            revisionHash: String,
            pendingReconnect: Boolean,
            lastScannedAtEpochMs: Long?,
        ) {
            snapshots[serverId to rootId] = LocalScanRootSnapshotState(
                rootId, uri, pendingReconnect, lastScannedAtEpochMs, configHash, revisionHash,
            )
        }

        override suspend fun pruneCachedLyrics(serverId: ServerId, songIds: List<String>) = Unit

        override suspend fun clearRootIndex(serverId: ServerId, rootId: String) {
            val key = serverId to rootId
            audio.remove(key); sidecars.remove(key); lyrics.remove(key)
        }

        override suspend fun clearServerIndex(serverId: ServerId) {
            audio.keys.removeAll { it.first == serverId }
            sidecars.keys.removeAll { it.first == serverId }
            lyrics.keys.removeAll { it.first == serverId }
        }
    }

    private class InMemoryLyricsCacheRepository : LyricsCacheRepository {
        val records = mutableMapOf<String, CachedLyricsRecord>()
        val offsets = mutableMapOf<String, Long>()
        var saveCount = 0

        fun seedOffset(serverId: ServerId, songId: String, offsetMs: Long) {
            offsets[songId] = offsetMs
            records[songId] = CachedLyricsRecord(
                serverId = serverId,
                songId = songId,
                source = LyricsSource.EMBEDDED_TAG,
                userOffsetMs = offsetMs,
                payloadJson = "{}",
                cachedAtEpochMs = 0L,
            )
        }

        override fun observeCachedLyrics(serverId: ServerId, songId: String): Flow<CachedLyricsRecord?> =
            MutableStateFlow(records[songId])

        override suspend fun getCachedLyrics(serverId: ServerId, songId: String): CachedLyricsRecord? =
            records[songId]

        override suspend fun saveCachedLyrics(record: CachedLyricsRecord) {
            saveCount++
            records[record.songId] = record
            offsets[record.songId] = record.userOffsetMs
        }

        override suspend fun updateUserOffsetMs(serverId: ServerId, songId: String, userOffsetMs: Long) {
            offsets[songId] = userOffsetMs
        }

        override suspend fun adjustUserOffsetMs(serverId: ServerId, songId: String, deltaMs: Long): Long {
            val next = (offsets[songId] ?: 0L) + deltaMs
            offsets[songId] = next
            return next
        }

        override suspend fun deleteCachedLyrics(serverId: ServerId, songId: String) {
            records.remove(songId)
        }
    }
}
