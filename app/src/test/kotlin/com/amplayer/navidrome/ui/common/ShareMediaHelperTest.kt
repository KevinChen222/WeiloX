package com.amplayer.navidrome.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareMediaHelperTest {

    @Test
    fun `formatSongShareText includes song, artist, and distinct album`() {
        assertEquals(
            "可爱 - 蔡健雅 (说到爱)",
            ShareMediaHelper.formatSongShareText(
                songTitle = "可爱",
                artist = "蔡健雅",
                albumTitle = "说到爱",
            ),
        )
    }

    @Test
    fun `formatSongShareText omits album when blank or null`() {
        assertEquals(
            "可爱 - 蔡健雅",
            ShareMediaHelper.formatSongShareText(
                songTitle = "可爱",
                artist = "蔡健雅",
                albumTitle = null,
            ),
        )
        assertEquals(
            "可爱 - 蔡健雅",
            ShareMediaHelper.formatSongShareText(
                songTitle = "可爱",
                artist = "蔡健雅",
                albumTitle = "   ",
            ),
        )
    }

    @Test
    fun `formatSongShareText omits album when identical to song title ignoring case and whitespace`() {
        assertEquals(
            "说到爱 - 蔡健雅",
            ShareMediaHelper.formatSongShareText(
                songTitle = "说到爱",
                artist = "蔡健雅",
                albumTitle = "说到爱",
            ),
        )
        assertEquals(
            "Starlight - Muse",
            ShareMediaHelper.formatSongShareText(
                songTitle = " Starlight ",
                artist = " Muse ",
                albumTitle = " starlight ",
            ),
        )
    }

    @Test
    fun `formatSongShareText handles blank artist gracefully`() {
        assertEquals(
            "可爱 (说到爱)",
            ShareMediaHelper.formatSongShareText(
                songTitle = "可爱",
                artist = "",
                albumTitle = "说到爱",
            ),
        )
        assertEquals(
            "可爱",
            ShareMediaHelper.formatSongShareText(
                songTitle = "可爱",
                artist = "   ",
                albumTitle = null,
            ),
        )
    }

    @Test
    fun `formatAlbumShareText includes artist when present and omits when blank`() {
        assertEquals(
            "说到爱 - 蔡健雅",
            ShareMediaHelper.formatAlbumShareText(
                albumTitle = "说到爱",
                artist = "蔡健雅",
            ),
        )
        assertEquals(
            "说到爱",
            ShareMediaHelper.formatAlbumShareText(
                albumTitle = " 说到爱 ",
                artist = "  ",
            ),
        )
    }

    @Test
    fun `formatPlaylistShareText includes owner when present and omits when blank`() {
        assertEquals(
            "Road Trip - Alice",
            ShareMediaHelper.formatPlaylistShareText(
                playlistName = "Road Trip",
                owner = "Alice",
            ),
        )
        assertEquals(
            "Road Trip",
            ShareMediaHelper.formatPlaylistShareText(
                playlistName = " Road Trip ",
                owner = "  ",
            ),
        )
    }

    @Test
    fun `formatLinkShareText pairs prefix and URL cleanly without duplicating URL`() {
        assertEquals(
            "Night Drive - Synthwave\nhttps://music.example.com/share/1",
            ShareMediaHelper.formatLinkShareText(
                url = "https://music.example.com/share/1",
                title = "Night Drive",
                fallbackText = "Night Drive - Synthwave",
            ),
        )
        assertEquals(
            "https://music.example.com/share/1",
            ShareMediaHelper.formatLinkShareText(
                url = "https://music.example.com/share/1",
                title = null,
                fallbackText = null,
            ),
        )
        assertEquals(
            "Listen: https://music.example.com/share/1",
            ShareMediaHelper.formatLinkShareText(
                url = "https://music.example.com/share/1",
                title = "Night Drive",
                fallbackText = "Listen: https://music.example.com/share/1",
            ),
        )
    }
}
