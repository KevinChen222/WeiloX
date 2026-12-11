package com.amplayer.navidrome.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ListenNowSectionOrderTest {

    @Test
    fun `recently played albums appear directly before recently added`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = true,
            hasRecentHistory = true,
            hasNewestAlbums = true,
            hasFrequentAlbums = true,
            hasStarredAlbums = true,
            hasRandomAlbums = true,
        )

        assertEquals(
            listOf(
                ListenNowSection.RECENT_ALBUMS,
                ListenNowSection.NEWEST,
                ListenNowSection.FREQUENT,
                ListenNowSection.STARRED,
                ListenNowSection.RANDOM,
            ),
            sections,
        )
    }

    @Test
    fun `recent song history fallback also appears before recently added`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = false,
            hasRecentHistory = true,
            hasNewestAlbums = true,
            hasFrequentAlbums = false,
            hasStarredAlbums = true,
            hasRandomAlbums = false,
        )

        assertEquals(
            listOf(
                ListenNowSection.RECENT_HISTORY,
                ListenNowSection.NEWEST,
                ListenNowSection.STARRED,
            ),
            sections,
        )
    }

    @Test
    fun `recently added stays first when no recent playback exists`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = false,
            hasRecentHistory = false,
            hasNewestAlbums = true,
            hasFrequentAlbums = true,
            hasStarredAlbums = false,
            hasRandomAlbums = true,
        )

        assertEquals(
            listOf(
                ListenNowSection.NEWEST,
                ListenNowSection.FREQUENT,
                ListenNowSection.RANDOM,
            ),
            sections,
        )
    }

    @Test
    fun `hero preview play button fades cleanly on lift and matches resting card at landing`() {
        assertEquals(272f / 320f, HERO_CARD_ASPECT_RATIO, 1e-4f)
        assertEquals(1f, computeHeroPreviewPlayButtonAlpha(0f), 1e-4f)
        assertEquals(1f, computeHeroPreviewPlayButtonAlpha(0.02f), 1e-4f)
        val mid = computeHeroPreviewPlayButtonAlpha(0.16f)
        assertEquals(0.5f, mid, 0.05f)
        assertEquals(0f, computeHeroPreviewPlayButtonAlpha(0.30f), 1e-4f)
        assertEquals(0f, computeHeroPreviewPlayButtonAlpha(1f), 1e-4f)
    }
}
