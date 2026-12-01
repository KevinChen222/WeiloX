package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalPlaylistCatalogTest {
    private val server = ServerId("local:playlists")
    private fun audio(root: String) = LocalAudioFileMetadata(
        uriString = "$root/disc.flac", relativeKey = "disc.flac", displayName = "disc.flac",
        parentFolderName = "Music", sizeBytes = 1, lastModifiedMs = 1, title = null,
        artist = null, album = null, albumArtist = null, genre = null, year = null,
        trackNumber = null, discNumber = null, durationMs = 3000, bitRateKbps = null,
        samplingRateHz = null, mimeType = "audio/flac", hasEmbeddedArtwork = false,
        sourceFolderUri = root,
    )

    @Test fun repeatedWholeDiscEntriesExpandToOrderedTracksWithinTheSameRoot() {
        val one = audio("file:///one")
        val two = audio("file:///two")
        val physical = listOf(one, two.copy(relativeKey = "two/disc.flac", relativeDir = "", title = "other"))
        val sheet = LocalCueParser.parse("""
            FILE "disc.flac" WAVE
            TRACK 01 AUDIO
              TITLE "a"
              INDEX 01 00:00:00
            TRACK 02 AUDIO
              TITLE "b"
              INDEX 01 00:01:00
        """.trimIndent())
        val expansion = LocalCueExpander.expand(physical, listOf(LocalCueInput("disc.cue", "", one.sourceFolderUri, sheet)))
        val songs = expansion.applyPlaybackPaths(LocalAudioTagParser.buildLibrary(server, expansion.files)).songs
        fun playlist(root: String) = LocalPlaylistFile(
            "$root/favorites.m3u", "favorites.m3u", "", root,
            LocalM3uParser.parse("disc.flac\nmissing.flac\ndisc.flac"),
        )
        val (first, second) = LocalPlaylistCatalog.build(server,
            listOf(playlist("file:///one"), playlist("file:///two")), physical, songs, expansion)
        assertEquals(listOf("a", "b", "a", "b"), first.songs.map { it.title })
        assertEquals(4, first.playlist.songCount)
        assertEquals(6, first.playlist.durationSec)
        assertEquals(listOf("other", "other"), second.songs.map { it.title })
        assertNotEquals(first.playlist.id, second.playlist.id)
    }
}
