package com.amplayer.navidrome.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSelectFrame
import com.amplayer.navidrome.core.designsystem.theme.AmColors
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmOledBlackColors
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import ui.feice.mochi.basic.MochiMiniature
import ui.feice.mochi.basic.Text
import ui.feice.mochi.shape.MochiCapsule
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.utils.MochiPrerendered

private class ThemeCardRevealAnchor {
    var coordinates: LayoutCoordinates? = null
    var lastPressLocal: Offset? = null

    fun resolveOriginInRoot(): Offset? {
        val coords = coordinates?.takeIf { it.isAttached } ?: return null
        val local = lastPressLocal
        lastPressLocal = null
        return if (local != null) coords.localToRoot(local) else coords.boundsInRoot().center
    }
}

private data class ThemeMiniatureCacheKey(
    val mode: AmThemeMode,
    val density: Float,
    val fontScale: Float,
    val screenWidthDp: Int,
    val customFontFamily: FontFamily?,
    val localeTag: String,
)

private val ThemeMiniatureBitmapCache: MutableMap<Any, ImageBitmap> =
    object : LinkedHashMap<Any, ImageBitmap>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, ImageBitmap>?): Boolean = size > 8
    }

@Composable
internal fun ThemeModeMiniatureSelector(
    selectedMode: AmThemeMode,
    onSelectMode: (AmThemeMode, Offset?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AmTheme.colors
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenWidthDp = configuration.screenWidthDp
    val localeTag = configuration.locales.toLanguageTags()
    val customFontFamily = AmTheme.customFontFamily

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_theme_mode_title),
            style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.Medium),
            color = colors.labelPrimary,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .automationTarget(
                    id = "settings.appearance.theme_mode",
                    type = AutomationTargetType.BUTTON,
                    value = selectedMode.name.lowercase(),
                    onClick = {
                        val all = AmThemeMode.entries
                        val next = all[(all.indexOf(selectedMode) + 1) % all.size]
                        onSelectMode(next, null)
                    },
                )
                .testTag("theme_mode_segmented"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AmThemeMode.entries.chunked(2).forEachIndexed { rowIdx, rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    rowModes.forEachIndexed { colIdx, option ->
                        val cardIndex = rowIdx * 2 + colIdx
                        val isSelected = option == selectedMode
                        val anchor = remember(option) { ThemeCardRevealAnchor() }
                        val previewKey = remember(
                            option,
                            density.density,
                            density.fontScale,
                            screenWidthDp,
                            customFontFamily,
                            localeTag,
                        ) {
                            ThemeMiniatureCacheKey(
                                mode = option,
                                density = density.density,
                                fontScale = density.fontScale,
                                screenWidthDp = screenWidthDp,
                                customFontFamily = customFontFamily,
                                localeTag = localeTag,
                            )
                        }
                        WeiloMochiSelectFrame(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) {
                                    onSelectMode(option, anchor.resolveOriginInRoot())
                                }
                            },
                            modifier = Modifier.weight(1f),
                            label = stringResource(themeModeLabelRes(option)),
                            showCheck = true,
                            cornerRadius = 18.dp,
                            frameModifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1.48f)
                                .onGloballyPositioned { anchor.coordinates = it }
                                .pointerInput(option) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            if (event.type == PointerEventType.Press) {
                                                anchor.lastPressLocal = event.changes.firstOrNull()?.position
                                            }
                                        }
                                    }
                                }
                                .testTag("settings_theme_mode_${option.name}"),
                        ) {
                            MochiPrerendered(
                                key = previewKey,
                                modifier = Modifier.fillMaxSize(),
                                // Stagger cold-open captures past the initial sheet spring and across separate frames.
                                settleMillis = 140L + cardIndex * 60L,
                                bitmapCache = ThemeMiniatureBitmapCache,
                            ) {
                                MochiMiniature(scale = 0.36f) {
                                    ThemeModeMiniaturePreview(mode = option)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeModeMiniaturePreview(mode: AmThemeMode) {
    when (mode) {
        AmThemeMode.SYSTEM -> {
            Box(modifier = Modifier.fillMaxSize()) {
                ThemeModeMiniatureCanvas(palette = AmLightColors)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            clipRect(left = size.width * 0.5f) {
                                this@drawWithContent.drawContent()
                            }
                        },
                ) {
                    ThemeModeMiniatureCanvas(palette = AmDarkColors)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .background(Color.White.copy(alpha = 0.28f)),
                )
            }
        }
        AmThemeMode.LIGHT -> ThemeModeMiniatureCanvas(palette = AmLightColors)
        AmThemeMode.DARK -> ThemeModeMiniatureCanvas(palette = AmDarkColors)
        AmThemeMode.OLED_BLACK -> ThemeModeMiniatureCanvas(palette = AmOledBlackColors)
    }
}

@Composable
private fun ThemeModeMiniatureCanvas(palette: AmColors) {
    val cardShape = remember { MochiRoundedRectangle(18.dp) }
    val artworkShape = remember { MochiRoundedRectangle(12.dp) }
    val miniCoverShape = remember { MochiRoundedRectangle(8.dp) }
    val lineShape = remember { MochiCapsule }
    val cardBorderColor = if (palette.isOled) {
        Color.White.copy(alpha = 0.16f)
    } else {
        palette.separatorHairline.copy(alpha = 0.22f)
    }
    val heroBrush = remember(palette.brandPrimary) {
        Brush.linearGradient(
            colors = listOf(
                palette.brandPrimary,
                palette.brandPrimary.copy(alpha = 0.62f),
            ),
        )
    }
    val secondaryCoverBrush = remember(palette.surfaceElevated, palette.artworkPlaceholder) {
        Brush.linearGradient(
            colors = listOf(
                palette.artworkPlaceholder,
                palette.surfaceElevated,
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.bgGroupedPrimary)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = stringResource(R.string.settings_theme_preview_listen_now),
                style = AmTheme.typography.largeTitle.copy(
                    color = palette.labelPrimary,
                    fontSize = 26.sp,
                    lineHeight = 30.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(palette.brandContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(palette.brandPrimary, CircleShape),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.surfaceCard, cardShape)
                .border(width = 1.dp, color = cardBorderColor, shape = cardShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(artworkShape)
                            .background(heroBrush),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.76f)
                            .height(7.dp)
                            .background(palette.labelPrimary.copy(alpha = 0.82f), lineShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.48f)
                            .height(6.dp)
                            .background(palette.labelSecondary.copy(alpha = 0.50f), lineShape),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(artworkShape)
                            .background(secondaryCoverBrush)
                            .border(width = 0.75.dp, color = palette.artworkBorder, shape = artworkShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.72f)
                            .height(7.dp)
                            .background(palette.labelPrimary.copy(alpha = 0.76f), lineShape),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.54f)
                            .height(6.dp)
                            .background(palette.labelSecondary.copy(alpha = 0.45f), lineShape),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(palette.surfaceElevated, MochiCapsule)
                .border(width = 1.dp, color = palette.glassBorderHighlight, shape = MochiCapsule)
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(miniCoverShape)
                    .background(heroBrush),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.58f)
                        .height(7.dp)
                        .background(palette.labelPrimary.copy(alpha = 0.86f), lineShape),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.36f)
                        .height(5.dp)
                        .background(palette.labelSecondary.copy(alpha = 0.48f), lineShape),
                )
            }
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .background(palette.brandPrimary, CircleShape),
            )
        }
    }
}
