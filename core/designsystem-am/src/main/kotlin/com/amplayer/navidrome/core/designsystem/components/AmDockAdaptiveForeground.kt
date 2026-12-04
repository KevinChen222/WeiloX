package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import com.amplayer.navidrome.core.designsystem.theme.AmTheme

/** Shares one palette calculation across the foreground draw nodes for a given darkness. */
@Composable
fun rememberDockAdaptiveForeground(
    backdropDarknessProvider: () -> Float?,
): () -> AmDockAdaptiveForegroundTokens {
    val colors = AmTheme.colors
    val readDarkness by rememberUpdatedState(backdropDarknessProvider)
    return remember(colors.isDark, colors.labelPrimary, colors.labelSecondary) {
        var lastDarkness: Float? = null
        fun resolve(darkness: Float?) = resolveDockAdaptiveForegroundTokens(
            isDarkTheme = colors.isDark,
            defaultPrimary = colors.labelPrimary,
            defaultSecondary = colors.labelSecondary,
            backdropDarkness = darkness,
        )
        var tokens = resolve(lastDarkness)
        val readTokens: () -> AmDockAdaptiveForegroundTokens = {
            val darkness = readDarkness()?.takeIf { it.isFinite() }
            if (lastDarkness != darkness) {
                lastDarkness = darkness
                tokens = resolve(darkness)
            }
            tokens
        }
        readTokens
    }
}

/** Keeps icon semantics and sizing while observing tint in draw, without an extra graphics layer. */
@Composable
internal fun AmTintedIcon(
    painter: Painter,
    contentDescription: String?,
    tint: ColorProducer?,
    modifier: Modifier = Modifier,
    staticTint: Color = Color.Unspecified,
) {
    if (tint == null) {
        Image(
            painter = painter,
            contentDescription = contentDescription,
            modifier = modifier,
            colorFilter = ColorFilter.tint(staticTint),
        )
        return
    }
    val readTint by rememberUpdatedState(tint)
    val tintedPainter = remember(painter) {
        object : Painter() {
            override val intrinsicSize get() = painter.intrinsicSize
            private var lastTint = Color.Unspecified
            private var tintFilter: ColorFilter? = null

            override fun DrawScope.onDraw() {
                val color = readTint()
                if (color != lastTint) {
                    lastTint = color
                    tintFilter = if (color == Color.Unspecified) null else ColorFilter.tint(color)
                }
                with(painter) { draw(size, colorFilter = tintFilter) }
            }
        }
    }
    Image(painter = tintedPainter, contentDescription = contentDescription, modifier = modifier)
}
