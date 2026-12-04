package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tokens.GlassSurfaceRole
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import org.junit.Assert.assertEquals
import org.junit.Test

class ContextMenuSurfaceTokensTest {

    @Test
    fun surfaceTokensReuseDynamicGlassTintPolarityForAllLabelsAndDividers() {
        val sourPurplePalette = LiquidGlassPalette(
            anchorColor = Color(0xFF9C7CE0),
            accentColorDark = Color(0xFFD5B8FF),
            accentColorLight = Color(0xFF5A3DA6),
        )

        for (isDark in listOf(false, true)) {
            for (palette in listOf(null, sourPurplePalette)) {
                val dynamic = DynamicGlassTint.resolve(
                    role = GlassSurfaceRole.CONTEXT_MENU,
                    palette = palette,
                    isDarkSurface = isDark,
                )
                val resolved = resolveAmContextMenuSurfaceTokens(
                    isDarkSurface = isDark,
                    glassPalette = palette,
                )

                assertEquals(dynamic.primaryFill, resolved.cardTopFill)
                assertEquals(dynamic.secondaryFill, resolved.cardBottomFill)
                assertEquals(dynamic.labelPrimary, resolved.labelPrimary)
                assertEquals(dynamic.labelSecondary, resolved.labelSecondary)
                assertEquals(dynamic.labelTertiary, resolved.labelTertiary)
                assertEquals(dynamic.dividerColor, resolved.dividerColor)
                assertEquals(dynamic.destructive, resolved.destructive)
            }
        }
    }
}
