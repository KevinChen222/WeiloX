package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLooseSingleAndCoverFallbackTest {

    private val serverId = ServerId("local:loose-test")

    private fun sampleFile(
        uriString: String,
        relativeKey: String,
        displayName: String = relativeKey.substringAfterLast('/'),
        parentFolderName: String? = relativeKey.substringBeforeLast('/', "").substringAfterLast('/').ifEmpty { "Music" },
        relativeDir: String = relativeKey.substringBeforeLast('/', missingDelimiterValue = ""),
        title: String? = null,
        artist: String? = null,
        album: String? = null,
        albumArtist: String? = null,
        trackNumber: Int? = null,
        hasEmbeddedArtwork: Boolean = false,
        sidecarCoverUri: String? = null,
        folderCoverUri: String? = null,
        sourceFolderUri: String? = "file:///music",
    ): LocalAudioFileMetadata = LocalAudioFileMetadata(
        uriString = uriString,
        relativeKey = relativeKey,
        displayName = displayName,
        parentFolderName = parentFolderName,
        sizeBytes = 10_000_000L,
        lastModifiedMs = 1_700_000_000_000L,
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        genre = null,
        year = 2024,
        trackNumber = trackNumber,
        discNumber = 1,
        durationMs = 200_000L,
        bitRateKbps = 900,
        samplingRateHz = 44_100,
        mimeType = "audio/flac",
        hasEmbeddedArtwork = hasEmbeddedArtwork,
        folderCoverUri = folderCoverUri,
        relativeDir = relativeDir,
        sidecarCoverUri = sidecarCoverUri,
        sourceFolderUri = sourceFolderUri,
    )

    @Test
    fun `loose tracks directly under root folder become standalone singles with individual artwork`() {
        val files = listOf(
            sampleFile(
                uriString = "file:///music/Lemon.flac",
                relativeKey = "Lemon.flac",
                parentFolderName = "Music",
                relativeDir = "",
                title = "Lemon",
                artist = "米津玄師",
                album = null,
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/Yoru.mp3",
                relativeKey = "Yoru.mp3",
                parentFolderName = "Music",
                relativeDir = "",
                title = "夜に駆ける",
                artist = "YOASOBI",
                album = "Unknown Album", // placeholder album tag
                hasEmbeddedArtwork = false,
                sidecarCoverUri = "file:///music/Yoru.jpg",
            ),
            sampleFile(
                uriString = "file:///music/Demo.wav",
                relativeKey = "Demo.wav",
                parentFolderName = "Music",
                relativeDir = "",
                title = null,
                artist = null,
                album = "未知专辑", // placeholder album tag
                hasEmbeddedArtwork = false,
                sidecarCoverUri = null,
                folderCoverUri = null,
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)

        // Must NOT merge all 3 into one broken "Music" or "未知专辑" bucket
        assertEquals(3, result.songs.size)
        assertEquals(3, result.albums.size)

        val lemonSong = result.songs.first { it.title == "Lemon" }
        val yoruSong = result.songs.first { it.title == "夜に駆ける" }
        val demoSong = result.songs.first { it.title == "Demo" }

        assertNotEquals(lemonSong.albumId, yoruSong.albumId)
        assertNotEquals(yoruSong.albumId, demoSong.albumId)
        assertEquals("Lemon", lemonSong.albumTitle)
        assertEquals("夜に駆ける", yoruSong.albumTitle)
        assertEquals("Demo", demoSong.albumTitle)

        val lemonAlbum = result.albums.first { it.id == lemonSong.albumId }
        val yoruAlbum = result.albums.first { it.id == yoruSong.albumId }
        val demoAlbum = result.albums.first { it.id == demoSong.albumId }

        assertEquals("${LocalAudioTagParser.LOCAL_AUDIO_ART_PREFIX}file:///music/Lemon.flac", lemonAlbum.coverArtId)
        assertEquals("${LocalAudioTagParser.LOCAL_IMAGE_ART_PREFIX}file:///music/Yoru.jpg", yoruAlbum.coverArtId)
        assertNull(demoAlbum.coverArtId)
    }

    @Test
    fun `untagged tracks inside generic download or artist folders become standalone singles`() {
        val files = listOf(
            // Generic download container folder
            sampleFile(
                uriString = "file:///music/CloudMusic/TrackA.mp3",
                relativeKey = "CloudMusic/TrackA.mp3",
                parentFolderName = "CloudMusic",
                relativeDir = "CloudMusic",
                title = "Track A",
                artist = "Artist 1",
                album = null,
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/CloudMusic/TrackB.mp3",
                relativeKey = "CloudMusic/TrackB.mp3",
                parentFolderName = "CloudMusic",
                relativeDir = "CloudMusic",
                title = "Track B",
                artist = "Artist 1",
                album = null,
                hasEmbeddedArtwork = true,
            ),
            // Artist folder (parent folder name == artist)
            sampleFile(
                uriString = "file:///music/周杰伦/晴天.flac",
                relativeKey = "周杰伦/晴天.flac",
                parentFolderName = "周杰伦",
                relativeDir = "周杰伦",
                title = "晴天",
                artist = "周杰伦",
                album = null,
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/周杰伦/夜曲.flac",
                relativeKey = "周杰伦/夜曲.flac",
                parentFolderName = "周杰伦",
                relativeDir = "周杰伦",
                title = "夜曲",
                artist = "周杰伦",
                album = null,
                sidecarCoverUri = "file:///music/周杰伦/夜曲.png",
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)

        assertEquals(4, result.songs.size)
        assertEquals(4, result.albums.size)
        assertTrue(result.albums.none { it.title == "CloudMusic" })
        assertTrue(result.albums.none { it.title == "周杰伦" })

        val qingtianAlbum = result.albums.first { it.title == "晴天" }
        val yequAlbum = result.albums.first { it.title == "夜曲" }
        assertEquals("${LocalAudioTagParser.LOCAL_AUDIO_ART_PREFIX}file:///music/周杰伦/晴天.flac", qingtianAlbum.coverArtId)
        assertEquals("${LocalAudioTagParser.LOCAL_IMAGE_ART_PREFIX}file:///music/周杰伦/夜曲.png", yequAlbum.coverArtId)
    }

    @Test
    fun `untagged files in a mixed directory with tagged albums stay separate as singles`() {
        val files = listOf(
            sampleFile(
                uriString = "file:///music/Favorites/01.flac",
                relativeKey = "Favorites/01.flac",
                parentFolderName = "Favorites",
                relativeDir = "Favorites",
                title = "From Album One",
                artist = "Artist A",
                album = "Album One",
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/Favorites/02.flac",
                relativeKey = "Favorites/02.flac",
                parentFolderName = "Favorites",
                relativeDir = "Favorites",
                title = "From Album Two",
                artist = "Artist B",
                album = "Album Two",
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/Favorites/Loose1.mp3",
                relativeKey = "Favorites/Loose1.mp3",
                parentFolderName = "Favorites",
                relativeDir = "Favorites",
                title = "Loose One",
                artist = "Artist C",
                album = null,
                hasEmbeddedArtwork = true,
            ),
            sampleFile(
                uriString = "file:///music/Favorites/Loose2.mp3",
                relativeKey = "Favorites/Loose2.mp3",
                parentFolderName = "Favorites",
                relativeDir = "Favorites",
                title = "Loose Two",
                artist = "Artist C",
                album = null,
                sidecarCoverUri = "file:///music/Favorites/Loose2.webp",
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)
        assertEquals(4, result.albums.size)
        assertTrue(result.albums.any { it.title == "Album One" })
        assertTrue(result.albums.any { it.title == "Album Two" })
        assertTrue(result.albums.any { it.title == "Loose One" })
        assertTrue(result.albums.any { it.title == "Loose Two" })
        assertTrue(result.albums.none { it.title == "Favorites" })
    }

    @Test
    fun `dedicated untagged album subfolder groups cleanly and propagates cover art to sibling tracks`() {
        val files = listOf(
            sampleFile(
                uriString = "file:///music/Aimer/Live 2024/01.wav",
                relativeKey = "Aimer/Live 2024/01.wav",
                parentFolderName = "Live 2024",
                relativeDir = "Aimer/Live 2024",
                title = "Overture",
                artist = "Aimer",
                album = null,
                trackNumber = 1,
                hasEmbeddedArtwork = false,
                folderCoverUri = null,
            ),
            sampleFile(
                uriString = "file:///music/Aimer/Live 2024/02.wav",
                relativeKey = "Aimer/Live 2024/02.wav",
                parentFolderName = "Live 2024",
                relativeDir = "Aimer/Live 2024",
                title = "Ref:rain",
                artist = "Aimer",
                album = null,
                trackNumber = 2,
                hasEmbeddedArtwork = true,
                folderCoverUri = null,
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)

        assertEquals(1, result.albums.size)
        val album = result.albums.single()
        assertEquals("Live 2024", album.title)
        assertEquals("Aimer", album.displayArtist)
        assertEquals(2, album.songCount)

        val expectedCover = "${LocalAudioTagParser.LOCAL_AUDIO_ART_PREFIX}file:///music/Aimer/Live 2024/02.wav"
        assertEquals(expectedCover, album.coverArtId)
        // Sibling track 01 without embedded artwork inherits the resolved album cover
        assertTrue(result.songs.all { it.coverArtId == expectedCover })
        assertEquals(expectedCover, result.artists.single().coverArtId)
    }

    @Test
    fun `dedicated untagged compilation subfolder with folder cover groups under Various Artists`() {
        val files = listOf(
            sampleFile(
                uriString = "file:///music/Anime OST/01.flac",
                relativeKey = "Anime OST/01.flac",
                parentFolderName = "Anime OST",
                relativeDir = "Anime OST",
                title = "Opening",
                artist = "Singer A",
                album = null,
                trackNumber = 1,
                folderCoverUri = "file:///music/Anime OST/cover.jpg",
            ),
            sampleFile(
                uriString = "file:///music/Anime OST/02.flac",
                relativeKey = "Anime OST/02.flac",
                parentFolderName = "Anime OST",
                relativeDir = "Anime OST",
                title = "Ending",
                artist = "Singer B",
                album = null,
                trackNumber = 2,
                folderCoverUri = "file:///music/Anime OST/cover.jpg",
            ),
        )

        val result = LocalAudioTagParser.buildLibrary(serverId, files)
        assertEquals(1, result.albums.size)
        val album = result.albums.single()
        assertEquals("Anime OST", album.title)
        assertEquals("群星", album.displayArtist)
        assertEquals("${LocalAudioTagParser.LOCAL_IMAGE_ART_PREFIX}file:///music/Anime OST/cover.jpg", album.coverArtId)
        assertEquals(setOf("Singer A", "Singer B"), result.songs.map { it.displayArtist }.toSet())
    }

    @Test
    fun `resolveDirectoryCovers matches song sidecar images without leaking them as root folder art`() {
        val rootCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = listOf(
                "SongA.jpg" to "file:///music/SongA.jpg",
                "RandomNote.png" to "file:///music/RandomNote.png",
            ),
            audioBaseNames = setOf("songa", "songb"),
            allowFallbackNonStandardCover = false,
        )
        assertNull(rootCovers.folderCoverUri)
        assertEquals("file:///music/SongA.jpg", rootCovers.sidecarByBaseName["songa"])
        assertNull(rootCovers.sidecarByBaseName["songb"])

        val albumDirCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = listOf(
                "front.png" to "file:///music/Album/front.png",
                "cover.jpg" to "file:///music/Album/cover.jpg",
                "01.jpg" to "file:///music/Album/01.jpg",
            ),
            audioBaseNames = setOf("01", "02"),
            allowFallbackNonStandardCover = true,
        )
        // Standard priority: cover.jpg wins over front.png
        assertEquals("file:///music/Album/cover.jpg", albumDirCovers.folderCoverUri)
        assertEquals("file:///music/Album/01.jpg", albumDirCovers.sidecarByBaseName["01"])

        val fallbackAlbumCovers = LocalFolderLibraryManager.resolveDirectoryCovers(
            images = listOf(
                "BookletScan.webp" to "file:///music/Album/BookletScan.webp",
            ),
            audioBaseNames = setOf("01", "02"),
            allowFallbackNonStandardCover = true,
        )
        assertEquals("file:///music/Album/BookletScan.webp", fallbackAlbumCovers.folderCoverUri)
    }
}
