package com.amplayer.navidrome.ui.common

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song

/**
 * Shared text formatting, clipboard copy, and Android system share sheet helpers for songs and
 * albums.
 */
object ShareMediaHelper {

    fun formatSongShareText(
        songTitle: String,
        artist: String,
        albumTitle: String? = null,
    ): String {
        val cleanTitle = songTitle.trim()
        val cleanArtist = artist.trim()
        val cleanAlbum = albumTitle
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(cleanTitle, ignoreCase = true) }

        val base = when {
            cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() -> "$cleanTitle - $cleanArtist"
            cleanTitle.isNotEmpty() -> cleanTitle
            else -> cleanArtist
        }
        return when {
            cleanAlbum != null && base.isNotEmpty() -> "$base ($cleanAlbum)"
            cleanAlbum != null -> cleanAlbum
            else -> base
        }
    }

    fun formatAlbumShareText(
        albumTitle: String,
        artist: String,
    ): String {
        val cleanTitle = albumTitle.trim()
        val cleanArtist = artist.trim()
        return when {
            cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty() -> "$cleanTitle - $cleanArtist"
            cleanTitle.isNotEmpty() -> cleanTitle
            else -> cleanArtist
        }
    }

    /**
     * Copies [text] to the system clipboard and opens the Android share chooser.
     * Returns `true` if the share chooser activity was launched.
     */
    fun shareMediaText(
        context: Context,
        text: String,
        chooserTitle: String,
        subject: String? = null,
    ): Boolean {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return false

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching {
            clipboard?.setPrimaryClip(ClipData.newPlainText(chooserTitle, cleanText))
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            subject?.trim()?.takeIf { it.isNotEmpty() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
            putExtra(Intent.EXTRA_TEXT, cleanText)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return try {
            context.startActivity(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun shareSong(
        context: Context,
        song: Song,
        chooserTitle: String = context.getString(R.string.bm_share_song_chooser),
    ): Boolean {
        val text = formatSongShareText(
            songTitle = song.title,
            artist = song.displayArtist,
            albumTitle = song.albumTitle,
        )
        return shareMediaText(
            context = context,
            text = text,
            chooserTitle = chooserTitle,
            subject = song.title,
        )
    }

    fun shareAlbum(
        context: Context,
        album: Album,
        chooserTitle: String = context.getString(R.string.bm_share_album_chooser),
    ): Boolean {
        val text = formatAlbumShareText(
            albumTitle = album.title,
            artist = album.displayArtist,
        )
        return shareMediaText(
            context = context,
            text = text,
            chooserTitle = chooserTitle,
            subject = album.title,
        )
    }
}
