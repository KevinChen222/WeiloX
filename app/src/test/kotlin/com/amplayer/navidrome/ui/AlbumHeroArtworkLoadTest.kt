package com.amplayer.navidrome.ui

import android.graphics.Canvas
import coil3.Image
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AlbumHeroArtworkLoadTest {
    @Test
    fun `cold direct navigation tries 640 after original fails`() = runBlocking {
        val requested = mutableListOf<CoverArtTier>()
        val image = loadAlbumHeroArtwork(hasPreviewOrZoomRequest = { false }) { tier ->
            requested += tier
            if (tier == CoverArtTier.DETAIL_640) TestImage else null
        }

        assertEquals(listOf(CoverArtTier.ORIGINAL, CoverArtTier.DETAIL_640), requested)
        assertSame(TestImage, image)
    }

    @Test
    fun `original failure reuses a preview that becomes available during the load`() = runBlocking {
        var hasPreview = false
        val requested = mutableListOf<CoverArtTier>()
        val image = loadAlbumHeroArtwork(hasPreviewOrZoomRequest = { hasPreview }) { tier ->
            requested += tier
            hasPreview = true
            null
        }

        assertEquals(listOf(CoverArtTier.ORIGINAL), requested)
        assertNull(image)
    }

    @Test
    fun `zoom host owns the 640 request even before its preview is available`() = runBlocking {
        val requested = mutableListOf<CoverArtTier>()
        val image = loadAlbumHeroArtwork(hasPreviewOrZoomRequest = { true }) { tier ->
            requested += tier
            null
        }

        assertEquals(listOf(CoverArtTier.ORIGINAL), requested)
        assertNull(image)
    }

    @Test
    fun `original success skips the 640 fallback`() = runBlocking {
        val requested = mutableListOf<CoverArtTier>()
        val image = loadAlbumHeroArtwork(hasPreviewOrZoomRequest = { false }) { tier ->
            requested += tier
            TestImage
        }

        assertEquals(listOf(CoverArtTier.ORIGINAL), requested)
        assertSame(TestImage, image)
    }

    private object TestImage : Image {
        override val size = 4L
        override val width = 1
        override val height = 1
        override val shareable = true
        override fun draw(canvas: Canvas) = Unit
    }
}
