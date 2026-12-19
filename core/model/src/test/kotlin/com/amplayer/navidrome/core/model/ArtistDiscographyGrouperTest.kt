package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistDiscographyGrouperTest {

    private val serverId = ServerId("srv-discography")

    private fun album(
        id: String,
        title: String = "Album $id",
        year: Int? = 2024,
        releaseTypes: List<String> = emptyList(),
    ): Album = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        year = year,
        releaseTypes = releaseTypes.toImmutableList(),
    )

    @Test
    fun `empty primary and appearsOn returns empty sections`() {
        assertTrue(ArtistDiscographyGrouper.group(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun `priority bucketing assigns each multi-tag album to one highest-priority category in canonical order`() {
        val studioAlbum = album("a-album", releaseTypes = listOf("Album"))
        val ep = album("a-ep", releaseTypes = listOf("EP"))
        val single = album("a-single", releaseTypes = listOf("single"))
        val live = album("a-live", releaseTypes = listOf("album", "LIVE"))
        val compilation = album("a-comp", releaseTypes = listOf("album", "Compilation"))
        val remix = album("a-remix", releaseTypes = listOf("album", "remix"))
        val mixtape1 = album("a-mix1", releaseTypes = listOf("mixtape"))
        val mixtape2 = album("a-mix2", releaseTypes = listOf("Album", "mixtape/street"))
        val other = album("a-other", releaseTypes = listOf("soundtrack"))
        val appearsOn = album("a-guest", releaseTypes = listOf("album"))

        val sections = ArtistDiscographyGrouper.group(
            primaryAlbums = listOf(
                other,
                mixtape2,
                remix,
                compilation,
                live,
                single,
                ep,
                studioAlbum,
                mixtape1,
            ),
            appearsOnAlbums = listOf(appearsOn),
        )

        assertEquals(
            listOf(
                ArtistReleaseCategory.ALBUM,
                ArtistReleaseCategory.EP,
                ArtistReleaseCategory.SINGLE,
                ArtistReleaseCategory.LIVE,
                ArtistReleaseCategory.COMPILATION,
                ArtistReleaseCategory.REMIX,
                ArtistReleaseCategory.MIXTAPE,
                ArtistReleaseCategory.APPEARS_ON,
                ArtistReleaseCategory.OTHER,
            ),
            sections.map { it.category },
        )

        val byCategory = sections.associate { it.category to it.albums.map(Album::id) }
        assertEquals(listOf("a-album"), byCategory[ArtistReleaseCategory.ALBUM])
        assertEquals(listOf("a-ep"), byCategory[ArtistReleaseCategory.EP])
        assertEquals(listOf("a-single"), byCategory[ArtistReleaseCategory.SINGLE])
        assertEquals(listOf("a-live"), byCategory[ArtistReleaseCategory.LIVE])
        assertEquals(listOf("a-comp"), byCategory[ArtistReleaseCategory.COMPILATION])
        assertEquals(listOf("a-remix"), byCategory[ArtistReleaseCategory.REMIX])
        assertEquals(listOf("a-mix2", "a-mix1"), byCategory[ArtistReleaseCategory.MIXTAPE])
        assertEquals(listOf("a-guest"), byCategory[ArtistReleaseCategory.APPEARS_ON])
        assertEquals(listOf("a-other"), byCategory[ArtistReleaseCategory.OTHER])

        // No album appears in more than one bucket.
        val allIds = sections.flatMap { section -> section.albums.map(Album::id) }
        assertEquals(allIds.distinct().size, allIds.size)
    }

    @Test
    fun `when all primary albums have empty releaseTypes, groups primary under ALBUM and still appends APPEARS_ON`() {
        val p1 = album("p1", releaseTypes = emptyList())
        val p2 = album("p2", releaseTypes = listOf("  "))
        val g1 = album("g1", releaseTypes = emptyList())

        val sections = ArtistDiscographyGrouper.group(
            primaryAlbums = listOf(p1, p2),
            appearsOnAlbums = listOf(g1),
        )

        assertEquals(
            listOf(ArtistReleaseCategory.ALBUM, ArtistReleaseCategory.APPEARS_ON),
            sections.map { it.category },
        )
        assertEquals(listOf("p1", "p2"), sections[0].albums.map(Album::id))
        assertEquals(listOf("g1"), sections[1].albums.map(Album::id))
    }

    @Test
    fun `when all primary albums are untagged and appearsOn is empty, emits single ALBUM section`() {
        val p1 = album("p1")
        val p2 = album("p2")

        val sections = ArtistDiscographyGrouper.group(listOf(p1, p2), emptyList())

        assertEquals(1, sections.size)
        assertEquals(ArtistReleaseCategory.ALBUM, sections[0].category)
        assertEquals(listOf("p1", "p2"), sections[0].albums.map(Album::id))
    }

    @Test
    fun `only appearsOn albums with empty primary still renders APPEARS_ON section`() {
        val guest = album("guest-1", releaseTypes = listOf("compilation"))

        val sections = ArtistDiscographyGrouper.group(emptyList(), listOf(guest))

        assertEquals(1, sections.size)
        assertEquals(ArtistReleaseCategory.APPEARS_ON, sections[0].category)
        assertEquals(listOf("guest-1"), sections[0].albums.map(Album::id))
    }

    @Test
    fun `deduplicates appearsOn against primary albums and duplicate ids within each input list`() {
        val primary1 = album("dup-id", title = "Primary Copy", releaseTypes = listOf("ep"))
        val primary1Dup = album("dup-id", title = "Duplicate Primary", releaseTypes = listOf("album"))
        val primary2 = album("p2", releaseTypes = listOf("album"))
        val appearsOnDupPrimary = album("dup-id", title = "Guest Copy", releaseTypes = listOf("album"))
        val appearsOnUnique = album("guest-only", releaseTypes = listOf("album"))
        val appearsOnDuplicate = album("guest-only", title = "Guest Duplicate", releaseTypes = listOf("album"))

        val sections = ArtistDiscographyGrouper.group(
            primaryAlbums = listOf(primary1, primary1Dup, primary2),
            appearsOnAlbums = listOf(appearsOnDupPrimary, appearsOnUnique, appearsOnDuplicate),
        )

        val byCategory = sections.associate { it.category to it.albums }
        assertEquals(listOf("p2"), byCategory[ArtistReleaseCategory.ALBUM]?.map(Album::id))
        assertEquals(listOf("dup-id"), byCategory[ArtistReleaseCategory.EP]?.map(Album::id))
        assertEquals("Primary Copy", byCategory[ArtistReleaseCategory.EP]?.single()?.title)
        assertEquals(listOf("guest-only"), byCategory[ArtistReleaseCategory.APPEARS_ON]?.map(Album::id))
        assertEquals("Album guest-only", byCategory[ArtistReleaseCategory.APPEARS_ON]?.single()?.title)
    }

    @Test
    fun `mixed tagged and untagged primary albums place untagged albums under ALBUM without losing tagged buckets`() {
        val untagged = album("untagged", releaseTypes = emptyList())
        val single = album("single-1", releaseTypes = listOf("Single"))
        val unknown = album("unknown-1", releaseTypes = listOf("audiobook"))

        val sections = ArtistDiscographyGrouper.group(
            primaryAlbums = listOf(untagged, single, unknown),
            appearsOnAlbums = emptyList(),
        )

        assertEquals(
            listOf(
                ArtistReleaseCategory.ALBUM,
                ArtistReleaseCategory.SINGLE,
                ArtistReleaseCategory.OTHER,
            ),
            sections.map { it.category },
        )
        assertEquals(listOf("untagged"), sections[0].albums.map(Album::id))
        assertEquals(listOf("single-1"), sections[1].albums.map(Album::id))
        assertEquals(listOf("unknown-1"), sections[2].albums.map(Album::id))
    }

    @Test
    fun `Album defaults releaseTypes to empty persistentList`() {
        val defaultAlbum = Album(
            id = "al-default",
            serverId = serverId,
            title = "Default",
            displayArtist = "Artist",
        )
        assertEquals(persistentListOf<String>(), defaultAlbum.releaseTypes)
    }
}
