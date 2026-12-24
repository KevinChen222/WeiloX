package com.amplayer.navidrome.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter

/**
 * Draws a vector icon with a draw-phase [tintProvider] so icon tint stays frame-synced with
 * continuous glass fill/contour interpolation without extra graphics layers or scroll recomposition.
 */
@Composable
internal fun DrawPhaseTintedVectorIcon(
    vector: ImageVector,
    tintProvider: () -> Color,
    modifier: Modifier = Modifier,
) {
    val painter = rememberVectorPainter(vector)
    val currentTintProvider by rememberUpdatedState(tintProvider)
    Spacer(
        modifier = modifier.drawBehind {
            with(painter) {
                draw(
                    size = size,
                    colorFilter = ColorFilter.tint(currentTintProvider()),
                )
            }
        },
    )
}
