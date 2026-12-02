package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Album metadata for remote encoded artwork reuse. The artwork key remains the request identity. */
data class CoverArtworkAlbum(
    val albumId: String? = null,
    val albumTitle: String? = null,
    val albumArtist: String? = null,
) {
    companion object {
        fun from(album: Album): CoverArtworkAlbum? = if (album.serverId.isLocalFolderId) null else {
            CoverArtworkAlbum(album.id, album.title, album.albumArtists.displayNames() ?: album.displayArtist)
        }

        fun from(song: Song): CoverArtworkAlbum? = if (song.serverId.isLocalFolderId) null else {
            CoverArtworkAlbum(
                albumId = song.albumId,
                albumTitle = song.albumTitle,
                albumArtist = song.displayAlbumArtist?.takeIf { it.isNotBlank() }
                    ?: song.albumArtists.displayNames()
                    ?: song.displayArtist,
            )
        }
    }
}

/** Opaque IDs and inferred names occupy separate namespaces on each remote server. */
internal data class CoverArtworkAlbumKey(val serverId: ServerId, val hash: String)

internal fun CoverArtworkAlbum.keyFor(serverId: ServerId): CoverArtworkAlbumKey? {
    if (serverId.isLocalFolderId) return null
    if (!albumId.isNullOrBlank()) return albumKey(serverId, "id:$albumId")
    return tagKeyFor(serverId)
}

internal fun CoverArtworkAlbum.tagKeyFor(serverId: ServerId): CoverArtworkAlbumKey? {
    if (serverId.isLocalFolderId) return null
    val title = normalizeAlbumTag(albumTitle)
    val artist = normalizeAlbumTag(albumArtist)
    if (title == null || title in placeholderAlbums || artist == null || artist in placeholderArtists) return null
    return albumKey(serverId, "tags:${title.length}:$title:$artist")
}

private fun albumKey(serverId: ServerId, identity: String): CoverArtworkAlbumKey =
    CoverArtworkAlbumKey(serverId, coverArtworkHash("${serverId.value.length}:${serverId.value}:$identity"))

internal sealed interface CoverArtworkAlbumAlias {
    data class Unique(val album: CoverArtworkAlbumKey) : CoverArtworkAlbumAlias
    data object Ambiguous : CoverArtworkAlbumAlias
}

internal fun mergeAlbumAliases(
    first: CoverArtworkAlbumAlias?,
    second: CoverArtworkAlbumAlias?,
): CoverArtworkAlbumAlias? = when {
    first == null -> second
    second == null || first == second -> first
    else -> CoverArtworkAlbumAlias.Ambiguous
}

internal fun coverArtworkHash(identity: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val value = byte.toInt() and 0xff
            append(hexDigits[value ushr 4])
            append(hexDigits[value and 0x0f])
        }
    }
}

private const val hexDigits = "0123456789abcdef"

private fun Iterable<ArtistRef>.displayNames(): String? =
    joinToString(", ") { it.name }.takeIf { it.isNotBlank() }

private fun normalizeAlbumTag(value: String?): String? = value?.let {
    Normalizer.normalize(it, Normalizer.Form.NFKC)
        .split(albumWhitespace)
        .filter { word -> word.isNotEmpty() }
        .joinToString(" ")
        .lowercase(Locale.ROOT)
        .takeIf { tag -> tag.isNotEmpty() }
}

private val albumWhitespace = Regex("[\\p{Z}\\s]+")
private val placeholderTags = setOf("<unknown>", "unknown", "未知", "none", "null", "n/a")
private val placeholderAlbums = placeholderTags + setOf("unknown album", "未知专辑", "默认专辑", "未分类", "散曲")
private val placeholderArtists = placeholderTags + setOf("unknown artist", "未知艺人", "未知艺术家")
