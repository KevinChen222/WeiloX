package com.amplayer.navidrome.ui.artwork

import android.view.TextureView
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import java.util.concurrent.FutureTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeatheredAnimatedArtworkViewTest {

    @Test
    fun lateVideoSizeAndStageResizeCropTheTextureWithoutResizingTheFeatherOrOverlay() {
        val check = FutureTask { verifyLayout() }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(check)
        check.get()
    }

    private fun verifyLayout() {
        val host = FeatheredAnimatedArtworkView(ApplicationProvider.getApplicationContext())
        val stage = host.getChildAt(0) as FrameLayout
        val texture = stage.getChildAt(0) as TextureView
        val overlay = stage.getChildAt(1)

        fun layout(width: Int, height: Int, ratio: Float?, margins: VideoEdgeMargins = VideoEdgeMargins()) {
            host.configure(ratio, FeatheredAnimatedArtworkView.DEFAULT_FEATHER_BOTTOM_FRACTION, {}, {}, margins)
            host.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
            host.layout(0, 0, width, height)
            assertTrue(stage.clipChildren)
            assertEquals(width, stage.width)
            assertEquals(height, stage.height)
            assertEquals(width, overlay.width)
            assertEquals(height, overlay.height)
            assertTrue(texture.getTransform(null).isIdentity)
        }

        layout(1280, 1680, null)
        layout(1280, 1680, 1f)
        assertEquals(1680, texture.width)
        assertEquals(1680, texture.height)
        assertEquals(-200f, texture.x, 0f)
        assertEquals(0f, texture.y, 0f)

        layout(1280, 1680, 1078f / 1438f)
        assertEquals(1280, texture.width)
        assertEquals(1707, texture.height)
        assertEquals(-13.5f, texture.y, 0.001f)

        layout(1280, 1647, 1f, VideoEdgeMargins(trimTopFraction = 0.024f))
        assertEquals(1688, texture.width)
        assertEquals(texture.width, texture.height)

        layout(1080, 1440, 1f, VideoEdgeMargins(trimTopFraction = 0.1f))
        assertEquals(1600, texture.width)
        assertEquals(1600, texture.height)
        assertEquals(-260f, texture.x, 0.001f)
        assertEquals(-160f, texture.y, 0.001f)

        layout(1080, 1440, 1f)
        assertEquals(1440, texture.width)
        assertEquals(0f, texture.y, 0f)
        layout(1080, 1080, 1f)
        assertEquals(1080, texture.width)
        assertEquals(1080, texture.height)
        assertEquals(0f, texture.x, 0f)
    }
}
