package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.di.CatalogueArtworkModule
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogueArtworkLookupTest {
    @Test
    fun `artwork-only requests recover the same album as the grid using server-scoped entity keys`() = runBlocking {
        val song = SongEntity(serverId = "library", id = "one", title = "Track", albumId = "record",
            displayArtist = "Artist", coverArtId = "mf-one_17000")
        val album = AlbumEntity(serverId = "library", id = "record", title = "Record", displayArtist = "Artist",
            coverArtId = "al-record_18000")
        val songs = dao<SongDao> { name, args ->
            check(name == "getSongsByIds")
            if (args[0] == song.serverId && song.id in args[1] as List<*>) {
                listOf(SongWithRelations(song, emptyList(), emptyList()))
            } else emptyList()
        }
        val albums = dao<AlbumDao> { name, args ->
            check(name == "getAlbum")
            if (args[0] == album.serverId && args[1] == album.id) AlbumWithRelations(album, emptyList()) else null
        }
        val lookup = CatalogueArtworkModule.albumLookup(songs, albums)
        val server = ServerId("library")
        assertEquals("record", lookup.find(server, "mf-one_17000")?.albumId)
        assertEquals("record", lookup.find(server, "al-record_18000")?.albumId)
        assertNull(lookup.find(server, "mf-one_obsolete"))
        assertNull(lookup.find(ServerId("other"), "al-record_18000"))
    }

    private inline fun <reified T> dao(crossinline query: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            query(method.name, args.orEmpty())
        } as T
}
