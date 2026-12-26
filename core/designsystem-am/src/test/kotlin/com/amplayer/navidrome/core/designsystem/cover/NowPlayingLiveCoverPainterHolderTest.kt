package com.amplayer.navidrome.core.designsystem.cover

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NowPlayingLiveCoverPainterHolderTest {

    private class StubPainter(val label: String) : Painter() {
        override val intrinsicSize: Size = Size(512f, 512f)
        override fun DrawScope.onDraw() = Unit
    }

    @Test
    fun `retains live painter across empty Coil memoryCache keyed by source-agnostic artworkIdentityKey`() {
        val holder = NowPlayingLiveCoverPainterHolder(maxEntries = 3)
        val pluginReqHero = SubsonicCoverRequest(
            serverId = ServerId("plugin:com.example.navidrome@home"),
            coverArtId = "al-42",
            tier = CoverArtTier.ORIGINAL,
        )
        val pluginReqThumb = pluginReqHero.copy(tier = CoverArtTier.THUMBNAIL_240)
        val localReqHero = SubsonicCoverRequest(
            serverId = ServerId("local:music"),
            coverArtId = "local-art:track-9",
            tier = CoverArtTier.ORIGINAL,
            localRevisionMs = 1_700_000_000_000L,
        )
        val localReqThumb = localReqHero.copy(tier = CoverArtTier.THUMBNAIL_240)

        assertEquals(pluginReqHero.artworkIdentityKey, pluginReqThumb.artworkIdentityKey)
        assertEquals(localReqHero.artworkIdentityKey, localReqThumb.artworkIdentityKey)

        val pluginHeroPainter = StubPainter("plugin-hero")
        val localHeroPainter = StubPainter("local-hero")
        holder.publish(pluginReqHero.artworkIdentityKey, pluginHeroPainter, NowPlayingLiveCoverPainterHolder.PRIORITY_HERO, 1.5f)
        holder.publish(localReqHero.artworkIdentityKey, localHeroPainter, NowPlayingLiveCoverPainterHolder.PRIORITY_HERO, 0.75f)

        // Even when Coil MemoryCache is completely absent/empty, morph & MiniPlayer lookup hits synchronously.
        assertNull(pluginReqHero.cachedHeroPreview(memoryCache = null))
        assertSame(pluginHeroPainter, holder.painterFor(pluginReqThumb.artworkIdentityKey))
        assertEquals(1.5f, holder.aspectRatioFor(pluginReqThumb.artworkIdentityKey)!!, 1e-4f)

        assertNull(localReqHero.cachedHeroPreview(memoryCache = null))
        assertSame(localHeroPainter, holder.painterFor(localReqThumb.artworkIdentityKey))
        assertEquals(0.75f, holder.aspectRatioFor(localReqThumb.artworkIdentityKey)!!, 1e-4f)
    }

    @Test
    fun `respects resolution priority so thumbnails never downgrade hero painters`() {
        val holder = NowPlayingLiveCoverPainterHolder()
        val key = "cover:plugin:demo@1:al-7"
        val thumb = StubPainter("thumb")
        val preview = StubPainter("preview")
        val hero = StubPainter("hero")

        holder.publish(key, thumb, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
        assertSame(thumb, holder.peekPainter(key))

        holder.publish(key, preview, NowPlayingLiveCoverPainterHolder.PRIORITY_PREVIEW)
        assertSame(preview, holder.peekPainter(key))

        holder.publish(key, hero, NowPlayingLiveCoverPainterHolder.PRIORITY_HERO, 1.25f)
        assertSame(hero, holder.peekPainter(key))

        // Lower-priority publish from MiniPlayerBar must not overwrite the full-res hero painter.
        holder.publish(key, thumb, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL, 1.0f)
        assertSame(hero, holder.peekPainter(key))
        assertEquals(1.25f, holder.aspectRatioFor(key)!!, 1e-4f)
    }

    @Test
    fun `evicts least-recently-used entry beyond bounded capacity and ignores invalid keys`() {
        val holder = NowPlayingLiveCoverPainterHolder(maxEntries = 2)
        val p1 = StubPainter("p1")
        val p2 = StubPainter("p2")
        val p3 = StubPainter("p3")

        holder.publish(null, p1)
        holder.publish("   ", p1)
        holder.publish("k1", null)
        assertEquals(0, holder.size())

        holder.publish("k1", p1)
        holder.publish("k2", p2)
        // Touch k1 so k2 becomes LRU
        assertSame(p1, holder.painterFor("k1"))

        holder.publish("k3", p3)
        assertEquals(2, holder.size())
        assertSame(p1, holder.peekPainter("k1"))
        assertNull(holder.peekPainter("k2"))
        assertSame(p3, holder.peekPainter("k3"))

        holder.clear()
        assertEquals(0, holder.size())
        assertNull(holder.painterFor("k1"))
    }
}
