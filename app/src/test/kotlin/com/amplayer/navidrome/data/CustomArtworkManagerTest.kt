package com.amplayer.navidrome.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.ServerId
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomArtworkManagerTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `storage keys isolate serverId and entityId without delimiter ambiguity`() {
        val k1 = CustomArtworkKey.encode(ServerId("a:b"), "c")
        val k2 = CustomArtworkKey.encode(ServerId("a"), "b:c")
        assertNotEquals(k1, k2)
        assertEquals(ServerId("a:b") to "c", CustomArtworkKey.decode(k1))
        assertEquals(ServerId("a") to "b:c", CustomArtworkKey.decode(k2))

        val localKey = CustomArtworkKey.encode(ServerId("local:folder-1"), "device-playlist:uuid-1")
        assertEquals(ServerId("local:folder-1") to "device-playlist:uuid-1", CustomArtworkKey.decode(localKey))

        val srvShort = CustomArtworkKey.encode(ServerId("srv"), "pl-1")
        val srvLong = CustomArtworkKey.encode(ServerId("srv-2"), "pl-1")
        assertTrue(CustomArtworkKey.matchesServer(srvShort, ServerId("srv")))
        assertFalse(CustomArtworkKey.matchesServer(srvLong, ServerId("srv")))
        assertTrue(CustomArtworkKey.matchesServer(srvLong, ServerId("srv-2")))

        assertNull(CustomArtworkKey.decode(""))
        assertNull(CustomArtworkKey.decode("bad-key"))
        assertNull(CustomArtworkKey.decode("99:short:id"))
        assertNull(CustomArtworkKey.decode("0::id"))
        assertThrows(IllegalArgumentException::class.java) {
            CustomArtworkKey.encode(ServerId("srv-1"), "   ")
        }
    }

    @Test
    fun `validation center-crops without upscaling, enforces bounds, and caps stream at 32 MB`() {
        val landscape = CustomArtworkValidation.target(4000, 3000)
        val portrait = CustomArtworkValidation.target(3000, 4000)
        assertEquals(1024, landscape.side)
        assertEquals(170, landscape.left)
        assertEquals(0, landscape.top)
        assertEquals(1024, portrait.side)
        assertEquals(0, portrait.left)
        assertEquals(170, portrait.top)
        assertEquals(120, CustomArtworkValidation.target(120, 200).side)
        assertEquals(4096, CustomArtworkValidation.target(30_000, 100).width)

        for ((w, h) in listOf(0 to 1, 1 to -5, 40_000 to 20, 20_000 to 20_000, Int.MAX_VALUE to Int.MAX_VALUE)) {
            val err = assertThrows(InvalidCustomArtwork::class.java) {
                CustomArtworkValidation.target(w, h)
            }
            assertEquals(InvalidCustomArtworkReason.INVALID_DIMENSIONS, err.reason)
        }

        CustomArtworkValidation.requireContentScheme("content")
        for (scheme in listOf("file", "http", "https", "", null)) {
            val err = assertThrows(InvalidCustomArtwork::class.java) {
                CustomArtworkValidation.requireContentScheme(scheme)
            }
            assertEquals(InvalidCustomArtworkReason.UNSUPPORTED_URI, err.reason)
        }

        val out = ByteArrayOutputStream()
        val emptyErr = assertThrows(InvalidCustomArtwork::class.java) {
            runBlocking { CustomArtworkValidation.copyImage(byteArrayOf().inputStream(), out) }
        }
        assertEquals(InvalidCustomArtworkReason.EMPTY, emptyErr.reason)

        val payload = byteArrayOf(10, 20, 30, 40)
        runBlocking { CustomArtworkValidation.copyImage(payload.inputStream(), out) }
        assertArrayEquals(payload, out.toByteArray())

        val endlessSource = object : InputStream() {
            override fun read(): Int = error("Expected buffered read")
            override fun read(b: ByteArray, off: Int, len: Int): Int = len
        }
        var written = 0L
        val countingSink = object : OutputStream() {
            override fun write(b: Int) = error("Expected buffered write")
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        val tooLargeErr = assertThrows(InvalidCustomArtwork::class.java) {
            runBlocking { CustomArtworkValidation.copyImage(endlessSource, countingSink) }
        }
        assertEquals(InvalidCustomArtworkReason.TOO_LARGE, tooLargeErr.reason)
        assertEquals(CustomArtworkValidation.MAX_INPUT_BYTES, written)
    }

    @Test
    fun `preferences persist playlist covers and artist images across reopen and recover from malformed json`() = runBlocking {
        val prefFile = File(folder.root, "prefs.preferences_pb")
        val srvA = ServerId("srv-a")
        val srvB = ServerId("local:music")

        withRepository(prefFile) { repo ->
            repo.setCustomAvatarPath("/private/custom_avatars/avatar.png")
            repo.setCustomArtworkPath(CustomArtworkKind.PLAYLIST_COVER, srvA, "pl-1", "/files/pl1.jpg")
            repo.setCustomArtworkPath(CustomArtworkKind.PLAYLIST_COVER, srvB, "device-playlist:1", "/files/local_pl1.png")
            repo.setCustomArtworkPath(CustomArtworkKind.ARTIST_IMAGE, srvA, "ar-1", "/files/ar1.jpg")
        }

        withRepository(prefFile) { repo ->
            val snapshot = repo.preferences.first()
            assertEquals("/private/custom_avatars/avatar.png", snapshot.customAvatarPath)
            val state = snapshot.customArtworkState
            assertEquals("/files/pl1.jpg", state.playlistCoverPath(srvA, "pl-1"))
            assertEquals("/files/local_pl1.png", state.playlistCoverPath(srvB, "device-playlist:1"))
            assertNull(state.playlistCoverPath(srvB, "pl-1"))
            assertEquals("/files/ar1.jpg", state.artistImagePath(srvA, "ar-1"))
            assertNull(state.artistImagePath(srvB, "ar-1"))

            repo.clearCustomArtworkForServer(srvA)
        }

        withRepository(prefFile) { repo ->
            val state = repo.preferences.first().customArtworkState
            assertNull(state.playlistCoverPath(srvA, "pl-1"))
            assertNull(state.artistImagePath(srvA, "ar-1"))
            assertEquals("/files/local_pl1.png", state.playlistCoverPath(srvB, "device-playlist:1"))
        }

        // Corrupted JSON recovers cleanly to empty map
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { prefFile }
            store.edit { prefs ->
                prefs[stringPreferencesKey("custom_playlist_covers_json")] = "{not-valid-json"
                prefs[stringPreferencesKey("custom_artist_images_json")] = "[]"
            }
            val repo = AppUiPreferencesRepository(store, context = null)
            val state = repo.preferences.first().customArtworkState
            assertTrue(state.playlistCovers.isEmpty())
            assertTrue(state.artistImages.isEmpty())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `manager isolates directories and servers, replaces files atomically, rolls back failures, and cleans orphans`() = runBlocking {
        val prefFile = File(folder.root, "manager.preferences_pb")
        val filesDir = folder.newFolder("files")
        val srvA = ServerId("srv-a")
        val srvB = ServerId("srv-b")
        var failEncode = false

        val fakeEncoder = CustomArtworkImageEncoder { source, output, _ ->
            if (failEncode) throw InvalidCustomArtwork(InvalidCustomArtworkReason.DECODE_FAILED)
            val bytes = source.readBytes()
            output.outputStream().use { out ->
                out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
                out.write(bytes)
                out.fd.sync()
            }
            "png"
        }

        withRepository(prefFile) { repo ->
            val manager = CustomArtworkManager(
                baseFilesDir = filesDir,
                preferences = repo,
                openContentStream = { null },
                encoder = fakeEncoder,
            )

            // Import playlist cover for srvA (even with traversal-like entityId, file stays inside managed dir)
            val pl1File1 = manager.importFromStream(
                kind = CustomArtworkKind.PLAYLIST_COVER,
                serverId = srvA,
                entityId = "../../evil-pl",
            ) { "cover-v1".toByteArray().inputStream() }
            assertEquals("custom_playlist_covers", pl1File1.parentFile?.name)
            assertTrue(pl1File1.isFile)
            assertTrue(pl1File1.name.startsWith("playlist_cover_"))
            assertTrue(pl1File1.name.endsWith(".png"))

            // Same entityId on srvB gets its own isolated file and entry
            val pl1SrvB = manager.importFromStream(
                kind = CustomArtworkKind.PLAYLIST_COVER,
                serverId = srvB,
                entityId = "../../evil-pl",
            ) { "cover-srv-b".toByteArray().inputStream() }
            assertNotEquals(pl1File1.absolutePath, pl1SrvB.absolutePath)
            assertTrue(pl1File1.isFile)
            assertTrue(pl1SrvB.isFile)

            // Artist image stored in separate custom_artist_images directory
            val ar1File = manager.importFromStream(
                kind = CustomArtworkKind.ARTIST_IMAGE,
                serverId = srvA,
                entityId = "artist-42",
            ) { "artist-v1".toByteArray().inputStream() }
            assertEquals("custom_artist_images", ar1File.parentFile?.name)
            assertTrue(ar1File.isFile)

            // Replace srvA playlist cover -> new UUID path, old pl1File1 deleted, srvB file preserved!
            val pl1File2 = manager.importFromStream(
                kind = CustomArtworkKind.PLAYLIST_COVER,
                serverId = srvA,
                entityId = "../../evil-pl",
            ) { "cover-v2".toByteArray().inputStream() }
            assertNotEquals(pl1File1.absolutePath, pl1File2.absolutePath)
            assertFalse("Replaced playlist cover file must be cleaned up", pl1File1.exists())
            assertTrue("New playlist cover file must exist", pl1File2.isFile)
            assertTrue("Other server's cover file must remain intact", pl1SrvB.isFile)

            // Failed import leaves active file & mapping intact and leaves zero .tmp files behind
            failEncode = true
            val decodeErr = assertThrows(InvalidCustomArtwork::class.java) {
                runBlocking {
                    manager.importFromStream(
                        kind = CustomArtworkKind.PLAYLIST_COVER,
                        serverId = srvA,
                        entityId = "../../evil-pl",
                    ) { "corrupt".toByteArray().inputStream() }
                }
            }
            assertEquals(InvalidCustomArtworkReason.DECODE_FAILED, decodeErr.reason)
            assertTrue(pl1File2.isFile)
            assertEquals(
                pl1File2.absolutePath,
                repo.preferences.first().customArtworkState.playlistCoverPath(srvA, "../../evil-pl"),
            )
            val leftoverTmp = File(filesDir, "custom_playlist_covers")
                .listFiles().orEmpty()
                .filter { it.name.endsWith(".tmp") }
            assertTrue("No temp files may remain after failure", leftoverTmp.isEmpty())

            // Reset single artist image deletes its file and clears preference
            failEncode = false
            manager.clearArtistImage(srvA, "artist-42")
            assertFalse(ar1File.exists())
            assertNull(repo.preferences.first().customArtworkState.artistImagePath(srvA, "artist-42"))

            // clearServerArtwork removes srvA files & mappings while keeping srvB intact
            val arSrvB = manager.importFromStream(
                kind = CustomArtworkKind.ARTIST_IMAGE,
                serverId = srvB,
                entityId = "artist-42",
            ) { "artist-b".toByteArray().inputStream() }
            manager.clearServerArtwork(srvA)
            assertFalse(pl1File2.exists())
            assertTrue(pl1SrvB.isFile)
            assertTrue(arSrvB.isFile)
            val finalState = repo.preferences.first().customArtworkState
            assertNull(finalState.playlistCoverPath(srvA, "../../evil-pl"))
            assertEquals(pl1SrvB.absolutePath, finalState.playlistCoverPath(srvB, "../../evil-pl"))
            assertEquals(arSrvB.absolutePath, finalState.artistImagePath(srvB, "artist-42"))
        }
    }

    private suspend fun withRepository(file: File, block: suspend (AppUiPreferencesRepository) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(AppUiPreferencesRepository(store, context = null))
        } finally {
            job.cancelAndJoin()
        }
    }
}
