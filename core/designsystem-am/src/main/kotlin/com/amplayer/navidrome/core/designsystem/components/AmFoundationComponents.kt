package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiSegmentedControl
import com.amplayer.navidrome.core.designsystem.mochi.weiloCardPressFeedback
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.toHardwareClipShape
import kotlinx.collections.immutable.ImmutableList
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiButtonColors
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.effect.glow.MochiGlowDefaults
import ui.feice.mochi.effect.glow.mochiLazyPressGlow

/**
 * Apple Music card surface using G2 continuous `MochiRoundedRectangle` corners
 * (`AmShapes.ArtworkCard` by default) and a 0.5dp subtle hairline border.
 *
 * When [onClick] is provided, attaches zero-layer-at-rest Mochi press deformation and fingertip
 * glow respecting [ui.feice.mochi.anim.LocalMochiReduceMotion].
 */
@Composable
fun AmCard(
    modifier: Modifier = Modifier,
    shape: Shape = AmShapes.ArtworkCard,
    containerColor: Color = AmTheme.colors.surfaceCard,
    borderColor: Color = AmTheme.colors.glassBorderHighlight,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val reduceMotion = mochiReduceMotion()
    val clipShape = remember(shape) { shape.toHardwareClipShape() }
    val deformModifier = if (onClick != null) {
        Modifier.weiloCardPressFeedback(
            shape = clipShape,
            scale = 0.98f,
            enableGlow = false,
        )
    } else {
        Modifier
    }
    val glowModifier = if (onClick != null && !reduceMotion) {
        Modifier.mochiLazyPressGlow(shape = clipShape, spec = MochiGlowDefaults.spec())
    } else {
        Modifier
    }

    val clickableModifier = if (onClick != null) {
        val interactionSource = remember { MutableInteractionSource() }
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .then(deformModifier)
            .clip(clipShape)
            .background(containerColor, clipShape)
            .then(glowModifier)
            .border(0.5.dp, borderColor, clipShape)
            .then(clickableModifier),
        content = content,
    )
}

/**
 * Solid Apple Music brand-red pill button backed by [WeiloMochiButton] (`MochiCapsule` G2
 * curvature, elastic press deformation, fingertip glow, and scroll-safe click yield).
 */
@Composable
fun AmPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    containerColor: Color = AmTheme.colors.brandPrimary,
    contentColor: Color = AmTheme.colors.onBrandPrimary,
    enabled: Boolean = true,
    height: Dp = 48.dp,
) {
    AmPillButtonBase(
        text = text,
        onClick = onClick,
        modifier = modifier,
        leadingIcon = leadingIcon,
        style = MochiButtonStyle.Filled,
        containerColor = containerColor,
        contentColor = contentColor,
        disabledContainerColor = containerColor.copy(alpha = 0.45f),
        disabledContentColor = contentColor.copy(alpha = 0.65f),
        enabled = enabled,
        height = height,
    )
}

/**
 * Tinted 12% (Light) / 16% (Dark/OLED) brand-red pill button backed by [WeiloMochiButton]
 * (`APPLE_MUSIC_UI_SPEC.md` §1.1 `brandContainer`).
 */
@Composable
fun AmTintedPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    accentColor: Color = AmTheme.colors.brandText,
    containerColor: Color = if (accentColor == AmTheme.colors.brandText || accentColor == AmTheme.colors.brandPrimary) {
        AmTheme.colors.brandContainer
    } else {
        accentColor.copy(alpha = if (AmTheme.colors.isDark) 0.16f else 0.12f)
    },
    enabled: Boolean = true,
    height: Dp = 48.dp,
) {
    AmPillButtonBase(
        text = text,
        onClick = onClick,
        modifier = modifier,
        leadingIcon = leadingIcon,
        style = MochiButtonStyle.Tonal,
        containerColor = containerColor,
        contentColor = accentColor,
        disabledContainerColor = containerColor.copy(alpha = 0.50f),
        disabledContentColor = accentColor.copy(alpha = 0.45f),
        enabled = enabled,
        height = height,
    )
}

@Composable
private fun AmPillButtonBase(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    leadingIcon: ImageVector?,
    style: MochiButtonStyle,
    containerColor: Color,
    contentColor: Color,
    disabledContainerColor: Color,
    disabledContentColor: Color,
    enabled: Boolean,
    height: Dp,
) {
    val isDark = AmTheme.colors.isDark
    val effectiveContentColor = if (enabled) contentColor else disabledContentColor
    val buttonColors = remember(
        containerColor,
        contentColor,
        disabledContainerColor,
        disabledContentColor,
        isDark,
    ) {
        MochiButtonColors(
            container = containerColor,
            content = contentColor,
            outline = Color.Transparent,
            pressedContainer = Color.Transparent,
            glow = Color.White.copy(alpha = if (isDark) 0.20f else 0.28f),
            disabledContainer = disabledContainerColor,
            disabledContent = disabledContentColor,
        )
    }

    WeiloMochiButton(
        onClick = onClick,
        modifier = modifier.height(height),
        enabled = enabled,
        style = style,
        yieldToScroll = true,
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 4.dp),
        minHeight = height,
        colors = buttonColors,
    ) {
        if (leadingIcon != null) {
            Image(
                painter = rememberVectorPainter(leadingIcon),
                contentDescription = null,
                colorFilter = ColorFilter.tint(effectiveContentColor),
                modifier = Modifier.size(18.dp),
            )
        }
        BasicText(
            text = text,
            style = AmTheme.typography.headline.copy(color = effectiveContentColor),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Shared geometry and visual constants for [AmSegmentedControl].
 * Keeps a compact 38dp visual track while exposing a 44dp vertical touch target per segment.
 */
object AmSegmentedControlDefaults {
    val VisualTrackHeight: Dp = 38.dp
    val MinTouchHeight: Dp = 44.dp
    val TrackInset: Dp = 3.dp
    val FocusOutlineWidth: Dp = 1.5.dp
    const val DisabledAlpha: Float = 0.55f
}

/**
 * iOS 26 segmented control powered by [WeiloMochiSegmentedControl] (`MochiCapsule` track & thumb,
 * dual-spring trailing stretch, press-hold drag-scrub, endpoint rubberband, haptic ticks, and
 * full `SelectableGroup` / `optionTestTag` / keyboard focus compatibility).
 */
@Composable
fun AmSegmentedControl(
    options: ImmutableList<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    optionTestTag: ((Int) -> String)? = null,
    role: Role = Role.Tab,
) {
    if (options.isEmpty()) return
    WeiloMochiSegmentedControl(
        items = options,
        selectedIndex = selectedIndex,
        onSelect = onSelectIndex,
        modifier = modifier,
        enabled = enabled,
        height = AmSegmentedControlDefaults.VisualTrackHeight,
        optionTestTag = optionTestTag,
        role = role,
    )
}

/**
 * 0.5dp physical hairline divider supporting Apple Music track-row left [startIndent].
 */
@Composable
fun AmHairlineDivider(
    modifier: Modifier = Modifier,
    startIndent: Dp = 0.dp,
    endIndent: Dp = 0.dp,
    color: Color = AmTheme.colors.separatorHairline,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = startIndent, end = endIndent)
            .height(0.5.dp)
            .background(color),
    )
}
